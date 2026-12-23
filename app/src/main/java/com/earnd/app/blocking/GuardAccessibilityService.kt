package com.earnd.app.blocking

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.telephony.TelephonyManager
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import com.earnd.app.ServiceLocator
import com.earnd.app.alarms.AlarmsModule
import com.earnd.app.alarms.GuardReminder
import com.earnd.app.alarms.NagTrigger
import com.earnd.app.domain.BlockCause
import com.earnd.app.domain.BlockDecision
import com.earnd.app.domain.BlockRules
import com.earnd.app.domain.ChangeKind
import com.earnd.app.domain.Charging
import com.earnd.app.domain.CountRules
import com.earnd.app.domain.Counted
import com.earnd.app.domain.ForegroundRules
import com.earnd.app.data.entity.SessionReason
import com.earnd.app.domain.MeterIdle
import com.earnd.app.domain.OverlayMath
import com.earnd.app.domain.PassIdle
import com.earnd.app.domain.ScreenOff
import com.earnd.app.domain.meterActiveFor
import com.earnd.app.domain.meterBalance
import com.earnd.app.domain.streakDelta
import com.earnd.app.domain.WinInfo
import com.earnd.app.ui.apps.PendingRuleChanges
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Watches which app (and, in browsers, which site) is in front. Shows the lock screen when
 * [com.earnd.app.domain.BlockPolicy] says so, the confirmation gate when a metered leisure app is opened without a
 * counting grant, and charges the balance while a leisure app is actually in use (see
 * [com.earnd.app.domain.MeterEngine]), with a small counter overlay.
 */
class GuardAccessibilityService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // Every assignment goes through the setter, so the alarm ring knows what it would interrupt.
    private var foregroundPkg: String? = null
        set(v) { field = v; ForegroundTracker.set(v) }
    /** Monotonic time of the last touch, scroll or typing; null until the first one is seen. */
    private var lastTouch: Long? = null
    private var lastUrl: String? = null
    private var lastCheckKey: String? = null
    private var lastCheckAt = SystemClock.elapsedRealtime()
    private var lastUrlScanAt = SystemClock.elapsedRealtime()
    private var lastWinAt = SystemClock.elapsedRealtime()
    private var pending: Job? = null
    private var running = false
    private var pendingForce = false
    /** Interactive state seen by the previous pass: the interval just ended was charged under it. */
    private var prevAllowed = true
    /** When the shade was seen open over a counting app (5 s grace, then counting pauses). */
    private var shadeSince: Long? = null
    /** When a non-application surface (recents, a system dialog) covered the app (short grace, then pause). */
    private var nonAppSince: Long? = null

    private var overlay: MeterOverlay? = null
    private var ticker: Job? = null
    private var zeroJob: Job? = null
    /** Fires at idle-grace expiry to end an idling SPEND pass; non-null only while armed (see [scheduleIdleEnd]). */
    private var idleJob: Job? = null
    /** A SPEND session was confirmed at the last recheck: touches re-arm [idleJob] without another DB read. */
    private var idleEndArmed = false
    /** Monotonic time [idleJob] was last launched; re-arms within a second of it are skipped. Reset by [cancelIdleEnd]. */
    private var lastIdleArmMs = 0L
    /** Rule key of the leisure target in front (its grant stops running down while it is). */
    private var grantKey: String? = null
    /** A leisure target is in front (counting, or paused by a call). */
    private var armed = false
    private var label = ""
    private var expiryAt: Long? = null
    private var prevRemaining: Long? = null
    private var prevKey: String? = null
    private var prevElapsed: Long? = null
    private var lastTickAdvance = 0L
    private var lastExtraLockAt = elapsedNow()
    private var screenReceiver: BroadcastReceiver? = null
    private var lastAppSwitchAt = SystemClock.elapsedRealtime()

    private class Env(val screenUsable: Boolean, val inCall: Boolean) {
        val allowed get() = screenUsable && !inCall
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    override fun onServiceConnected() {
        super.onServiceConnected()
        GuardWatch.setRunning(true)
        ServiceLocator.init(applicationContext)
        GuardWatch.clear(this)
        overlay = MeterOverlay(this, getSystemService(WindowManager::class.java))
        // Without this a rebind would count forever with no touch: null means "just opened".
        lastTouch = elapsedNow()
        registerScreenReceiver()
        // After a rebind (process killed, service toggled) no window event has arrived yet: read the app in front now.
        val root = runCatching { rootInActiveWindow }.getOrNull()
        try {
            root?.packageName?.toString()?.takeIf { !ForegroundRules.isTransientSystemUi(it) }?.let { pkg ->
                foregroundPkg = pkg
                if (BrowserUrls.isBrowser(pkg)) lastUrl = runCatching { BrowserUrls.extract(root, pkg) }.getOrNull()
            }
        } finally {
            @Suppress("DEPRECATION")
            runCatching { root?.recycle() }
        }
        schedule(force = true)
        // Queued rule loosenings must land even if the app is never opened; until applied the DB rules still enforce.
        scope.launch {
            runCatching { PendingRuleChanges.applyDue(ServiceLocator.clock.now()) }
                .onFailure { Log.e("Earnd", "PendingRuleChanges.applyDue failed", it) }
        }
        scope.launch {
            ServiceLocator.changeBus.events.collect { kind ->
                // BALANCE and BLOCKLIST are debounced below (bursts of meter ticks / rule writes);
                // the rest of RECHECK_ON stays immediate so a session/settings change re-locks now.
                if (kind in RECHECK_ON && kind != ChangeKind.BLOCKLIST) recheck(force = true)
            }
        }
        scope.launch {
            ServiceLocator.changeBus.events
                .filter { it == ChangeKind.BALANCE || it == ChangeKind.BLOCKLIST }
                .debounce(300)
                .collect { kind ->
                    if (kind == ChangeKind.BLOCKLIST) {
                        ServiceLocator.essentialApps.refresh()
                        recheck(force = true)
                    }
                    if (kind == ChangeKind.BALANCE && armed) attempt {
                        val now = System.currentTimeMillis()
                        syncBalance(now)
                        scheduleZero(now, elapsedNow())
                    }
                }
        }
        // Sessions expire silently; tick so an expired session re-locks the current app.
        scope.launch {
            while (isActive) {
                delay(TICK_MS)
                attempt { ServiceLocator.focus.completeIfDue() } // backstop if the end alarm was late
                attempt { recheck(force = true) }
            }
        }
    }

    /** Like runCatching for suspend code, but a cancelled job stays cancelled instead of carrying on with stale state. */
    private suspend inline fun <T> attempt(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.e("Earnd", "Guard operation failed", e)
        Result.failure(e)
    }

    private fun registerScreenReceiver() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) scope.launch {
                    WakeGate.setShowing(false)
                    ServiceLocator.nagEngine.ambient = ServiceLocator.nagEngine.ambient.copy(interactive = false)
                    // A bought SPEND pass cannot run with the screen dark: end it (refunding unused minutes).
                    val reason = attempt { ServiceLocator.timeBank.activeSession() }.getOrNull()?.reason
                    if (ScreenOff.shouldEnd(reason)) attempt { ServiceLocator.timeBank.endSession() }
                    pauseCounting(System.currentTimeMillis(), elapsedNow())
                    // Screen off counts as freshness: a stale lastTouch must not idle-end a pass on wake.
                    lastTouch = elapsedNow()
                }
                else {
                    if (intent.action == Intent.ACTION_USER_PRESENT) scope.launch { WakeGate.maybeShow(this@GuardAccessibilityService) }
                    if (intent.action == Intent.ACTION_SCREEN_ON || intent.action == Intent.ACTION_USER_PRESENT) {
                        lastTouch = elapsedNow() // waking is a fresh start; never inherit the pre-sleep touch
                        scope.launch {
                            ServiceLocator.nagEngine.ambient = ServiceLocator.nagEngine.ambient.copy(interactive = true)
                            AlarmsModule.actions.nagPass(NagTrigger.SCREEN_ON)
                        }
                    }
                    scope.launch { recheck(force = true) }
                }
            }
        }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, r, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenReceiver = r
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            // A picture-in-picture or split-screen window may have appeared or gone.
            val now = elapsedNow()
            if (now - lastWinAt >= WINDOWS_MS) { lastWinAt = now; schedule(force = true) }
            return
        }
        val pkgName = event.packageName?.toString()
        // Typing in a field is a touch; a self-updating TextView and an auto-focused field are not.
        val provesTouch = event.eventType in TOUCH_EVENTS ||
            (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && isTyping(event))
        if (provesTouch) {
            val elapsed = elapsedNow()
            val counting = MeterIdle.counting(elapsed, lastTouch, MeterIdle.passive(foregroundPkg))
            val wasIdle = !counting
            lastTouch = elapsed
            if (wasIdle) {
                // The pause just ended: a bought SPEND pass left idling ends now and refunds its unused minutes.
                scope.launch {
                    val active = attempt { ServiceLocator.timeBank.activeSession() }.getOrNull()
                    if (PassIdle.shouldEnd(active?.reason == SessionReason.SPEND, counting)) {
                        attempt { ServiceLocator.timeBank.endSession() }
                    }
                }
                // A pause ended: resume at once instead of waiting for the next tick.
                schedule(force = true)
            } else if (idleEndArmed) {
                // Still counting: push the idle deadline out to this touch.
                scheduleIdleEnd()
            }
            return
        }
        val pkg = pkgName ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (ForegroundRules.isTransientSystemUi(pkg)) return
                // Opening or switching to an app is itself a touch: a fresh app gets its full grace.
                // A repeat state change for the app already in front is not a touch and must not reset the idle clock.
                if (pkg != foregroundPkg) { foregroundPkg = pkg; lastUrl = null; lastTouch = elapsedNow() }
                if (idleEndArmed) scheduleIdleEnd()
                if (BrowserUrls.isBrowser(pkg)) lastUrl = BrowserUrls.extract(rootInActiveWindow, pkg)
                schedule()
                val t = elapsedNow()
                if (t - lastAppSwitchAt >= SAME_KEY_MS) {
                    lastAppSwitchAt = t
                    scope.launch { AlarmsModule.actions.nagPass(NagTrigger.APP_SWITCH) }
                }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (pkg != foregroundPkg || !BrowserUrls.isBrowser(pkg)) return
                val now = elapsedNow()
                if (now - lastUrlScanAt < URL_SCAN_MS) return
                lastUrlScanAt = now
                val url = BrowserUrls.extract(rootInActiveWindow, pkg)
                // No readable address bar: do not keep charging the previous host; fall back to the package rule.
                if (url != lastUrl) { lastUrl = url; schedule() }
            }
        }
    }

    /**
     * Nobody is using the phone: no touch for the grace window and the app is not a video player.
     * The meter then charges nothing, so an app left open costs no minutes.
     */
    private fun idleNow(): Boolean =
        !MeterIdle.counting(elapsedNow(), lastTouch, MeterIdle.passive(foregroundPkg))

    /** Monotonic time for metering intervals: an NTP correction must never look like app usage. */
    private fun elapsedNow(): Long = SystemClock.elapsedRealtime()

    private fun schedule(force: Boolean = false) {
        pendingForce = pendingForce || force
        // A pass already in flight is never cancelled (it may be inside a charge): it runs once more after it.
        if (running || pending?.isActive == true) return
        pending = scope.launch {
            delay(DEBOUNCE_MS)
            do {
                val f = pendingForce
                pendingForce = false
                running = true
                try { attempt { recheck(f) } } finally { running = false }
            } while (pendingForce)
        }
    }

    private fun env(): Env {
        val pm = getSystemService(PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        val usable = pm?.isInteractive != false && km?.isKeyguardLocked != true
        @Suppress("DEPRECATION")
        val call = runCatching { getSystemService(TelephonyManager::class.java)?.callState }.getOrNull()
        val mode = runCatching { getSystemService(AudioManager::class.java)?.mode }.getOrNull()
        return Env(usable, CountRules.inCall(call, mode))
    }

    private data class ActiveWin(val kind: ForegroundRules.Kind, val pkg: String?)

    /** The focused window classified for metering, or null when the system reports no active window. */
    private fun activeWindow(): ActiveWin? = runCatching {
        windows.firstOrNull { it.isActive }?.let { w ->
            val shade = shadeOpen()
            val p = w.root?.let { r ->
                val pkg = r.packageName?.toString()
                @Suppress("DEPRECATION")
                runCatching { r.recycle() }
                pkg
            }
            ActiveWin(ForegroundRules.activeWindowKind(w.type, p, shade), p)
        }
    }.getOrNull()

    private suspend fun recheck(force: Boolean) {
        val now = System.currentTimeMillis()
        val elapsed = elapsedNow()
        // A dialog, chooser or bubble from another package can take the last window event and leave the app that is
        // really in front forgotten: trust the focused window over the last event.
        val active = activeWindow()
        val envNow = env()
        val engine = ServiceLocator.nagEngine
        engine.ambient = engine.ambient.copy(
            foregroundKind = active?.kind,
            interactive = envNow.screenUsable,
            inCall = envNow.inCall,
            selfForeground = foregroundPkg == packageName,
        )
        when (active?.kind) {
            ForegroundRules.Kind.APP -> active.pkg?.let { p ->
                if (!ForegroundRules.keepTargetOnTransient(foregroundPkg, p)) { foregroundPkg = p; lastUrl = null }
                nonAppSince = null
            }
            ForegroundRules.Kind.TRANSIENT -> nonAppSince = null
            ForegroundRules.Kind.COVERING -> {
                // Recents/overview or a system dialog: a fast peek is fine, but the stale app is not being used.
                val since = nonAppSince ?: elapsed
                nonAppSince = since
                if (ForegroundRules.shouldPause(since, elapsed, NON_APP_GRACE_MS)) { pauseCounting(now, elapsed); return }
            }
            null -> nonAppSince = null
        }
        val pkg = foregroundPkg
        if (pkg == null || pkg == packageName) {
            if (pkg == packageName) engine.ambient = engine.ambient.copy(selfForeground = true)
            pauseCounting(now, elapsed); return
        }
        val url = lastUrl
        val key = "$pkg|${url?.let { BrowserUrls.hostOf(it) }}"
        if (!force && key == lastCheckKey && elapsed - lastCheckAt < SAME_KEY_MS) return
        lastCheckKey = key
        lastCheckAt = elapsed
        // A cancelled pass applied nothing, so the next one must not be skipped as a duplicate of it.
        try {
            val env = envNow
            if (!env.screenUsable) { pauseCounting(now, elapsed); return }
            // The state before this pass owns the interval just ended: a call starting now must not erase the time used before it.
            attempt { ServiceLocator.meterEngine.advance(elapsed, prevAllowed && !idleNow()) }
            if (ServiceLocator.meterEngine.degraded()) {
                pauseCounting(now, elapsed)
                if (foregroundPkg == pkg) showLock(pkg, url, BlockDecision.Block(BlockCause.METER_DEGRADED, null))
                return
            }
            prevAllowed = env.allowed
            // A broken DB must not silently turn the guard off: fail closed.
            val decision = attempt { ServiceLocator.blockPolicy.decide(pkg, url, now) }
                .getOrDefault(BlockDecision.Block(BlockCause.METER_DEGRADED, null))
            val ruleKey = (decision as? BlockDecision.Metered)?.key
            grantKey?.let { if (it != ruleKey) ServiceLocator.grants.leave(it, now) }
            grantKey = ruleKey
            // Arm the proactive idle-end only for a confirmed SPEND session; anything else cancels it.
            // A SPEND pass decides Allow above, so this cannot hang off the counting ticker.
            val passSession = attempt { ServiceLocator.timeBank.activeSession(now) }.getOrNull()
            if (passSession?.reason == SessionReason.SPEND && !MeterIdle.passive(foregroundPkg)) {
                idleEndArmed = true
                scheduleIdleEnd()
            } else {
                cancelIdleEnd()
            }
            var primary: Counted? = null
            when (decision) {
                is BlockDecision.Block -> {
                    pauseCounting(now, elapsed)
                    if (foregroundPkg == pkg) showLock(pkg, url, decision)
                    return
                }
                is BlockDecision.Metered -> {
                    // Without passes there is nothing to confirm: leisure counts as it is used, and the lock
                    // screen appears at zero. With passes, the gate offers a block to buy first.
                    val mayCount = ServiceLocator.grants.active(decision.key, now) ||
                        !ServiceLocator.settings.current().passes
                    if (mayCount) {
                        ServiceLocator.grants.enter(decision.key)
                        primary = Counted(decision.key, pkg, decision.ratePct, primary = true)
                    } else {
                        pauseCounting(now, elapsed)
                        if (foregroundPkg == pkg) showGate(pkg, url, decision)
                        return
                    }
                }
                BlockDecision.Allow -> Unit
            }
            // A failing look at the windows beside the app must not stop the app in front from being counted.
            val extras = attempt { extraTargets(pkg, now) }.getOrDefault(emptyList())
            val pick = CountRules.pick(primary, extras)
            // A peek at the shade is free; staying in the shade is not using the app. Count a short grace, then pause.
            if (pick != null && shadeOpen()) {
                val from = shadeSince ?: elapsed
                shadeSince = from
                if (elapsed - from >= SHADE_GRACE_MS) {
                    attempt { ServiceLocator.meterEngine.advance(elapsed, env.allowed && !idleNow()) }
                    applyCounting(null, env, now, elapsed)
                    return
                }
            } else {
                shadeSince = null
            }
            applyCounting(pick, env, now, elapsed)
        } catch (e: kotlinx.coroutines.CancellationException) {
            lastCheckKey = null
            throw e
        }
    }

    /** Leisure apps visible beside the foreground one (picture-in-picture, split-screen); exhausted ones get the lock. */
    private suspend fun extraTargets(pkg: String, now: Long): List<Counted> {
        val wins = visibleWindows().filter { it.pkg != pkg && it.pkg != packageName }
        if (wins.isEmpty()) return emptyList()
        val rules = ServiceLocator.db.appRuleDao().all()
        val cand = CountRules.visibleLeisure(wins) { p ->
            BlockRules.leisureRule(rules, p, null)?.let { it.key to Charging.effective(it.meterPct) }
        }
        val out = ArrayList<Counted>()
        for (c in cand) {
            when (val d = ServiceLocator.blockPolicy.decide(c.pkg, null, now)) {
                is BlockDecision.Metered -> out += c.copy(ratePct = d.ratePct)
                is BlockDecision.Block -> if (elapsedNow() - lastExtraLockAt > EXTRA_LOCK_MS) {
                    lastExtraLockAt = elapsedNow()
                    showLock(c.pkg, null, d)
                }
                BlockDecision.Allow -> Unit
            }
        }
        return out
    }

    /**
     * True when the window has an area on screen. AccessibilityWindowInfo has no isVisibleToUser (that is on
     * AccessibilityNodeInfo), so an empty frame is the closest a hidden surface reports.
     */
    private fun shown(w: AccessibilityWindowInfo): Boolean = runCatching {
        val b = android.graphics.Rect()
        w.getBoundsInScreen(b)
        !b.isEmpty
    }.getOrDefault(true)

    private fun visibleWindows(): List<WinInfo> = runCatching {
        windows.mapNotNull { w ->
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@mapNotNull null
            // A reported but hidden window (covered surface, no area on screen) is not being looked at.
            if (!shown(w)) return@mapNotNull null
            val root = w.root ?: return@mapNotNull null
            val p = root.packageName?.toString()
            @Suppress("DEPRECATION")
            runCatching { root.recycle() }
            p?.let { WinInfo(it, w.isInPictureInPictureMode) }
        }
    }.getOrDefault(emptyList())

    /** Notification shade or quick settings open: a tall system window owned by SystemUI (status and nav bars are thin). */
    private fun shadeOpen(): Boolean = runCatching {
        val screenH = resources.displayMetrics.heightPixels
        val bounds = android.graphics.Rect()
        windows.any { w ->
            if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM || w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                w.getBoundsInScreen(bounds)
                bounds.height() > screenH / 2 && runCatching {
                    w.root?.let { r ->
                        val p = r.packageName?.toString()
                        @Suppress("DEPRECATION")
                        runCatching { r.recycle() }
                        p == ForegroundRules.SYSTEM_UI
                    } == true
                }.getOrDefault(false)
            } else false
        }
    }.getOrDefault(false)

    private suspend fun applyCounting(pick: Counted?, env: Env, now: Long, elapsed: Long) {
        val engine = ServiceLocator.meterEngine
        // since is exposed over remote status() as an epoch timestamp, so it stays wall time;
        // the engine's lastAt uses elapsed. Do not pass elapsed here.
        val active = pick?.takeIf { env.allowed }?.let { meterActiveFor(it, now, elapsed) }
        attempt { engine.switchTo(active, elapsed) }
        armed = pick != null
        if (pick == null) { stopTicker(); hideOverlay(); return }
        label = if (pick.key == pick.pkg) labelOf(pick.pkg) else pick.key
        attempt { syncBalance(now) }
        startTicker()
        renderOverlay(elapsed)
        scheduleZero(now, elapsed)
    }

    private suspend fun syncBalance(now: Long) {
        val b = ServiceLocator.timeBank.balance(now)
        // The meter may only count what the bank will debit: a locked reserve is not spendable.
        ServiceLocator.meterEngine.syncBalance(meterBalance(b))
        expiryAt = b.nextExpiryAt
    }

    /** Predicted moment the balance reaches zero (or a lot expires): re-check exactly then, no polling lag. */
    private fun scheduleZero(now: Long, elapsed: Long) {
        zeroJob?.cancel()
        val rem = ServiceLocator.meterEngine.remainingMs(elapsed) ?: return
        val wait = minOf(rem, expiryAt?.let { it - now } ?: Long.MAX_VALUE).coerceAtLeast(0) + 50
        zeroJob = scope.launch {
            delay(wait)
            val t = elapsedNow()
            attempt { ServiceLocator.meterEngine.advance(t, env().allowed && !idleNow()) }
            // Separate jobs: the re-check cancels and re-creates this one.
            scope.launch { recheck(force = true) }
            scope.launch { AlarmsModule.actions.nagPass(NagTrigger.BALANCE_ZERO) }
        }
    }

    /**
     * Proactive idle-end for a bought pass. A timer is needed because no accessibility event arrives while
     * the phone sits idle, so nothing would evaluate at grace expiry and the pass would burn by the clock.
     * Re-armed on every touch (throttled by [MeterIdle.armDue]); when it fires it re-verifies idleness and
     * that the session is still SPEND, and re-arms while the pass is still counting.
     * Invariant: while a timer is pending the pass is armed, and a timer that fires neither ends nor
     * silently disarms a pass that is still counting — it re-arms until the pass ends.
     */
    private fun scheduleIdleEnd() {
        val now = elapsedNow()
        // Re-arming on every touch within the same second just cancels and relaunches the timer: keep the one running.
        if (!MeterIdle.armDue(lastIdleArmMs, now)) return
        idleJob?.cancel()
        if (MeterIdle.passive(foregroundPkg)) return
        val wait = PassIdle.waitMs(lastTouch, now, MeterIdle.GRACE_MS) ?: return
        lastIdleArmMs = now
        idleEndArmed = true
        idleJob = scope.launch {
            delay(wait + 50)
            idleJob = null
            val active = attempt { ServiceLocator.timeBank.activeSession() }.getOrNull()
            when (PassIdle.next(fired = true, isSpend = active?.reason == SessionReason.SPEND, counting = !idleNow())) {
                PassIdle.Next.End -> {
                    idleEndArmed = false
                    attempt { ServiceLocator.timeBank.endSession() }
                }
                // Still counting: the timer fired on a stale touch. Keep the pass armed instead of
                // waiting for the 30 s tick to notice.
                PassIdle.Next.Rearm -> scheduleIdleEnd()
                PassIdle.Next.Disarm -> cancelIdleEnd()
            }
        }
    }

    private fun cancelIdleEnd() {
        idleJob?.cancel(); idleJob = null; idleEndArmed = false; lastIdleArmMs = 0L
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            var wasAllowed = env().allowed
            lastTickAdvance = elapsedNow()
            while (isActive) {
                delay(1_000)
                val elapsed = elapsedNow()
                val e = env()
                // Both graces need a pass to expire: keep re-checking while one is pending (the loop stops with counting).
                if (shadeSince != null || nonAppSince != null || e.allowed != wasAllowed || !e.screenUsable) {
                    wasAllowed = e.allowed
                    scope.launch { recheck(force = true) }
                    continue
                }
                if (elapsed - lastTickAdvance >= TICK_MS) {
                    lastTickAdvance = elapsed
                    attempt { ServiceLocator.meterEngine.advance(elapsed, e.allowed && !idleNow()) }
                    if (ServiceLocator.meterEngine.degraded()) scope.launch { recheck(force = true) }
                }
                renderOverlay(elapsed)
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel(); ticker = null
        zeroJob?.cancel(); zeroJob = null
    }

    private fun renderOverlay(elapsed: Long) {
        val a = ServiceLocator.meterEngine.current()
        val rem = ServiceLocator.meterEngine.remainingMs(elapsed)
        if (a == null || rem == null || a.ratePct == 0) { hideOverlay(); return }
        if (idleNow()) {
            // Nothing is being spent: say so where the countdown was, and let no streak note fire.
            overlay?.show(a.pkg, label, OverlayMath.PAUSED_MS, a.ratePct)
            return
        }
        if (OverlayMath.crossedVibrate(prevRemaining, rem)) vibrate()
        prevRemaining = rem
        overlay?.show(a.pkg, label, rem, a.ratePct)
        // Unbroken use of the same app: a gentle buzz and a note every 20 minutes.
        val streakMs = streakDelta(elapsed, a)
        OverlayMath.crossedStreak(prevElapsed.takeIf { prevKey == a.key }, streakMs)?.let { min ->
            vibrate()
            overlay?.nudge(getString(com.earnd.app.R.string.meter_streak_note, min))
        }
        prevKey = a.key
        prevElapsed = streakMs
    }

    private fun hideOverlay() { overlay?.hide(); prevRemaining = null; prevKey = null; prevElapsed = null }

    private fun vibrate() {
        runCatching {
            getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(250, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    /** Stops counting (charging up to [elapsed]) and removes the overlay: leaving the app, screen off, lock/gate shown. */
    private suspend fun pauseCounting(now: Long, elapsed: Long) {
        attempt { ServiceLocator.meterEngine.stop(elapsed) }
        armed = false
        cancelIdleEnd()
        stopTicker()
        hideOverlay()
        grantKey?.let { ServiceLocator.grants.leave(it, now) }
        grantKey = null
        AlarmsModule.actions.nagPass(NagTrigger.BLOCK_END)
    }

    private fun labelOf(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun showLock(pkg: String, url: String?, d: BlockDecision.Block) {
        // Never over a call. The target stays remembered, so the next tick after the call locks it.
        if (CallGuard.busy(this)) return
        val i = if (d.cause == com.earnd.app.domain.BlockCause.FOCUS) com.earnd.app.focus.FocusActivity.intent(this)
        else LockedActivity.intent(this, pkg, url?.let { BrowserUrls.hostOf(it) }, d.cause, d.until)
        runCatching { startActivity(i) }.onFailure { performGlobalAction(GLOBAL_ACTION_HOME) }
        // The lock screen now covers the blocked app; forget it until it is opened again.
        foregroundPkg = null
        lastCheckKey = null
    }

    private suspend fun showGate(pkg: String, url: String?, d: BlockDecision.Metered) {
        if (CallGuard.busy(this)) { lastCheckKey = null; return }
        val host = url?.let { BrowserUrls.hostOf(it) }
        val i = LockedActivity.gateIntent(this, pkg, host, d.key, d.ratePct)
        runCatching { startActivity(i) }.onFailure { performGlobalAction(GLOBAL_ACTION_HOME) }
        foregroundPkg = null
        lastCheckKey = null
    }

    override fun onInterrupt() = Unit

    private fun teardown() {
        GuardWatch.setRunning(false)
        ForegroundTracker.set(null) // tracker must not outlive the service
        runCatching { screenReceiver?.let { unregisterReceiver(it) } }
        screenReceiver = null
        overlay?.hide()
        val elapsed = elapsedNow()
        CoroutineScope(Dispatchers.Default).launch { runCatching { ServiceLocator.meterEngine.stop(elapsed) } }
        scope.cancel()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        // Switched off: let the safeguard re-check shortly, once the system setting has settled.
        runCatching { GuardReminder.schedule(this, System.currentTimeMillis() + 5_000L, replace = true) }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    /** Someone typed: the changed view is an editable field, not a read-only label refreshing itself. */
    private fun isTyping(event: AccessibilityEvent): Boolean {
        // Most text changes are not typing at all; skip the source clone unless the class looks editable.
        if (event.className?.contains("Edit") != true) return false
        return event.source?.let { src ->
            val editable = runCatching { src.isEditable }.getOrDefault(false)
            runCatching { src.recycle() }
            editable
        } == true
    }

    private companion object {
        const val DEBOUNCE_MS = 250L
        const val SAME_KEY_MS = 1_500L
        const val URL_SCAN_MS = 700L
        const val TICK_MS = 30_000L

    /**
     * Accessibility events that prove a person touched the phone. TEXT_CHANGED is handled at the
     * call site because only an editable view proves typing; FOCUSED is programmatic-only.
     * The mask in blocking_accessibility_service.xml must always list the same types: an
     * unsubscribed type looks identical to a working rule.
     */
    private val TOUCH_EVENTS = setOf(
        AccessibilityEvent.TYPE_VIEW_CLICKED,
        AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
        AccessibilityEvent.TYPE_VIEW_SCROLLED,
        AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
        AccessibilityEvent.TYPE_TOUCH_INTERACTION_END,
        AccessibilityEvent.TYPE_GESTURE_DETECTION_START,
        AccessibilityEvent.TYPE_GESTURE_DETECTION_END,
        AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_START,
        AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_END,
    )
        const val WINDOWS_MS = 1_500L
        const val EXTRA_LOCK_MS = 60_000L
        const val SHADE_GRACE_MS = 5_000L
        /** A brief peek at recents is free, but a stale app is not charged indefinitely. */
        const val NON_APP_GRACE_MS = 1_000L
        val RECHECK_ON = setOf(ChangeKind.SESSION, ChangeKind.BLOCKLIST, ChangeKind.SETTINGS, ChangeKind.FOCUS)
    }
}
