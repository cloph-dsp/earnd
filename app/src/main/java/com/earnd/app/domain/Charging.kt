package com.earnd.app.domain

import android.os.SystemClock
import com.earnd.app.R
import com.earnd.app.i18n.Str
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Default charging model: every leisure app/site is metered at 0/25/50/75/100 percent of its foreground time
 * (default 100). A null stored rate (old FULL rows) means [DEFAULT_RATE].
 */
object Charging {
    val RATES = listOf(0, 25, 50, 75, 100)
    const val DEFAULT_RATE = 100

    /** Rate actually applied for a stored value. */
    fun effective(pct: Int?): Int = pct ?: DEFAULT_RATE

    /** Higher = stricter. */
    fun strictness(pct: Int?): Int = effective(pct)

    /** True when going from [old] to [new] makes the app cheaper to use (a lower rate). */
    fun loosens(old: Int?, new: Int?): Boolean = strictness(new) < strictness(old)

    fun label(pct: Int?): String = Str.get(R.string.habits_charging_metered, effective(pct))

    /** "TIDAL · 50%" */
    fun note(name: String, pct: Int): String = "$name · $pct%"

    /** Wrapper so that a null result of [parse] means invalid input. */
    data class Rate(val pct: Int?)

    /** One of [RATES] (with an optional `%`); `full` is the legacy name of 100. Null when invalid. */
    fun parse(v: String): Rate? {
        val t = v.trim().lowercase().removeSuffix("%")
        if (t == "full") return Rate(DEFAULT_RATE)
        val n = t.toIntOrNull() ?: return null
        return if (n in RATES) Rate(n) else null
    }
}

/** Pure foreground-time arithmetic. Charge is accumulated as elapsed ms x rate (ms-percent) so nothing is lost to rounding. */
object MeterMath {
    /** A debit is made per whole minute of charged time. */
    const val UNIT_MS = 60_000L
    private const val UNIT = UNIT_MS * 100
    /** One interval is never charged for more than this; guards against a stalled service or a long sleep. */
    const val MAX_STEP_MS = 120_000L

    data class Step(val units: Int, val carry: Long)

    /** Adds [elapsedMs] at [ratePct] to [carry]; returns whole minutes to debit and the new carry. */
    fun accrue(carry: Long, elapsedMs: Long, ratePct: Int): Step {
        val total = carry + elapsedMs.coerceIn(0, MAX_STEP_MS) * ratePct.coerceIn(0, 100)
        return Step((total / UNIT).toInt(), total % UNIT)
    }

    /** Seconds of charged time already accumulated toward the next minute. */
    fun carrySeconds(carry: Long): Int = (carry / 100 / 1000).toInt()

    /**
     * Real milliseconds until [balanceMin] whole minutes (minus the already accrued [carry]) are used up at
     * [ratePct]; null when nothing is charged (rate 0).
     */
    fun msUntilZero(balanceMin: Int, carry: Long, ratePct: Int): Long? {
        val r = ratePct.coerceIn(0, 100)
        if (r == 0) return null
        val left = balanceMin.coerceAtLeast(0).toLong() * UNIT - carry
        if (left <= 0) return 0
        return (left + r - 1) / r
    }
}

/** What the meter is charging: rule [key] (package or site host), the [pkg] in front, its [ratePct], and when counting began. */
data class MeterActive(
    val key: String, val pkg: String, val ratePct: Int,
    /** Wall-clock start, exposed over remote status(). */
    val since: Long,
    /** Monotonic start, for streak maths; defaults to [since] for callers that don't track both. */
    val sinceElapsed: Long = since,
)

/** The guard's construction site: wall for [MeterActive.since], monotonic for [MeterActive.sinceElapsed]. */
fun meterActiveFor(pick: Counted, wallNow: Long, elapsedNow: Long): MeterActive =
    MeterActive(pick.key, pick.pkg, pick.ratePct, wallNow, elapsedNow)

/** Unbroken foreground time: only the monotonic clock, never the wall one. */
fun streakDelta(elapsedNow: Long, active: MeterActive): Long = elapsedNow - active.sinceElapsed

/**
 * Debits the bank for foreground time of the leisure app being counted. The guard calls [advance] on every event
 * (window change, screen on/off, user present) and tick, charging the time since the last call at the previous
 * rate, then [switchTo] with what now counts (null: nothing).
 *
 * Every [now] argument is a monotonic elapsed timestamp: a wall-clock correction must never charge extra time.
 * The debit transaction owns the timestamp, the meter record and the carry persistence (D9).
 */
class MeterEngine(
    /** Debits whole minutes from the bank (with the meter record and carry in the same tx); returns how many it could take. */
    private val debit: suspend (minutes: Int, key: String, rawMs: Long, carry: Long) -> Int,
    private val loadCarry: suspend () -> Long,
    /** Monotonic clock for intervals; injectable so JVM tests can fake elapsed time. */
    private val elapsedNow: () -> Long = { SystemClock.elapsedRealtime() },
    /** Persisted meter snapshot `key|rate|lastAtElapsed|carry|rawPending`; null when nothing stored. */
    private val loadState: suspend () -> String? = { null },
    private val saveState: suspend (String) -> Unit = {},
) {
    private val mutex = Mutex()
    @Volatile private var lastAt: Long? = null
    @Volatile private var active: MeterActive? = null
    @Volatile private var carry: Long? = null
    @Volatile private var balance = 0
    /** Raw ms seen since the last charge, recorded with the minutes those ms produced. */
    private var rawPending = 0L
    @Volatile private var consecutiveFailures = 0
    private var restoreTried = false

    private data class RestoredState(val key: String, val rate: Int, val lastAt: Long, val carry: Long, val rawPending: Long)

    /** One-shot restore of the persisted snapshot; discarded when its lastAt is ahead of the monotonic
     *  clock (post-reboot: elapsedRealtime restarted, so stored stamps belong to a dead boot). */
    private suspend fun restoreLocked(now: Long): RestoredState? {
        if (restoreTried) return null
        restoreTried = true
        val p = loadState()?.split("|") ?: return null
        if (p.size != 5) return null
        val rate = p[1].toIntOrNull() ?: return null
        val last = p[2].toLongOrNull() ?: return null
        val c = p[3].toLongOrNull() ?: return null
        val rp = p[4].toLongOrNull() ?: return null
        if (now < last) return null
        return RestoredState(p[0], rate, last, c, rp)
    }

    private suspend fun persistLocked() {
        val a = active ?: return
        val c = carry ?: return
        saveState("${a.key}|${a.ratePct}|${lastAt ?: 0L}|$c|$rawPending")
    }

    /** True after 3 straight debit failures: metering is not charging — the guard locks. */
    fun degraded(): Boolean = consecutiveFailures >= 3

    /** What is being counted now, or null. */
    fun current(): MeterActive? = active

    /** Latest known balance in minutes (kept in step with debits between [syncBalance] calls). */
    fun knownBalance(): Int = balance

    fun syncBalance(minutes: Int) { balance = minutes }

    fun carryNow(): Long = carry ?: 0L

    /** Elapsed ms left at the current rate as of [now] (not yet committed); null when nothing counts or the rate is 0. */
    fun remainingMs(now: Long = elapsedNow()): Long? {
        val a = active ?: return null
        val from = lastAt ?: now
        val virtual = (carry ?: 0L) + (now - from).coerceIn(0, MeterMath.MAX_STEP_MS) * a.ratePct.coerceIn(0, 100)
        return MeterMath.msUntilZero(balance, virtual, a.ratePct)
    }

    /** Whole minutes debited. [interactive] false (screen off, call, locked) charges nothing. */
    suspend fun advance(now: Long = elapsedNow(), interactive: Boolean = true): Int = mutex.withLock { advanceLocked(now, interactive) }

    private suspend fun advanceLocked(now: Long, interactive: Boolean): Int {
        var a = active
        if (a == null) {
            val restored = restoreLocked(now) ?: run { lastAt = now; return 0 }
            a = MeterActive(restored.key, restored.key, restored.rate, restored.lastAt, restored.lastAt)
            active = a
            carry = restored.carry
            rawPending = restored.rawPending
            lastAt = restored.lastAt
        }
        val from = lastAt
        val r = a.ratePct
        if (from == null || r == 0 || !interactive || now <= from) { lastAt = now; persistLocked(); return 0 }
        val c = carry ?: loadCarry()
        val step = MeterMath.accrue(c, now - from, r)
        // Beyond the cap the service wasn't verifying, so it isn't usage.
        val raw = rawPending + (now - from).coerceIn(0, MeterMath.MAX_STEP_MS)
        // Debit first: lastAt, carry and rawPending commit only once the tx returns, so a throw/cancellation
        // loses nothing and the next tick recomputes this interval.
        // The snapshot persists on every tick below, so process death mid-minute
        // resumes carry/lastAt/rawPending instead of forgiving <1 virtual minute.
        val taken = try {
            if (step.units <= 0) 0 else debit(step.units, a.key, raw, step.carry).also { consecutiveFailures = 0 }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (e: Throwable) { consecutiveFailures++; throw e }
        lastAt = now
        carry = step.carry
        rawPending = if (taken > 0) 0L else raw
        if (taken > 0) balance = (balance - taken).coerceAtLeast(0)
        persistLocked()
        return taken
    }

    /** Starts/keeps counting [target] (null = nothing counts). Keeps the original start when the target is unchanged. */
    suspend fun switchTo(target: MeterActive?, now: Long = elapsedNow()) = mutex.withLock {
        val cur = active
        // Fresh engine (post-death): resume the persisted snapshot when it names this target,
        // keeping its lastAt so the interval across death is charged (capped by MAX_STEP_MS).
        val restored = if (cur == null && target != null)
            restoreLocked(now)?.takeIf { it.key == target.key && it.rate == target.ratePct } else null
        // Raw belongs to the app it was seen in.
        if (target?.key != cur?.key) rawPending = 0L
        active = if (target != null && cur != null && cur.key == target.key && cur.ratePct == target.ratePct) cur else target
        if (restored != null) {
            carry = restored.carry
            rawPending = restored.rawPending
            lastAt = restored.lastAt
        } else {
            lastAt = now
            if (target != null && carry == null) carry = loadCarry()
        }
        persistLocked()
    }

    /** Charge up to [now] and stop metering (service stopped, screen off, lock shown). */
    suspend fun stop(now: Long = elapsedNow()): Int = mutex.withLock {
        val wasActive = active
        try { advanceLocked(now, true) } finally {
            active = null; lastAt = now; rawPending = 0L
            if (wasActive != null) runCatching {
                saveState("${wasActive.key}|${wasActive.ratePct}|$now|${carry ?: 0L}|0")
            }
        }
    }

    /** Forgets the cached carry (e.g. after a restore rewrote the persisted value); next advance/switchTo reloads it. */
    suspend fun invalidateCarry() = mutex.withLock { carry = null }
}

/**
 * Pure classification of the accessibility window in front, so the guard's decision can be unit-tested without
 * Android. A modal or system surface briefly taking focus does not mean the user left the app they were in.
 */
object ForegroundRules {
    /** Mirrors AccessibilityWindowInfo.TYPE_* (kept as plain ints so the rules stay usable on the JVM). */
    const val WINDOW_TYPE_APPLICATION = 1
    const val WINDOW_TYPE_INPUT_METHOD = 2
    const val SYSTEM_UI = "com.android.systemui"

    /** Share sheet, sign-in/billing plumbing: the user is still in the app behind them. */
    private val MODALS = listOf(
        "com.android.intentresolver", "com.google.android.gms", "com.android.vending",
        "com.google.android.gsf", "com.android.keyguard",
    )
    // AccessibilityWindowInfo exposes no reliable modal/opaque flag; size or class heuristics misread legitimate small
    // windows (PiP, split screen), so only system/provider packages are added: a missed modal keeps the old behaviour.

    enum class Kind { APP, TRANSIENT, COVERING }

    fun isIme(pkg: String): Boolean = pkg.contains("inputmethod") || pkg.endsWith(".ime")

    fun isModal(pkg: String): Boolean = MODALS.any { pkg == it || pkg.startsWith("$it.") }

    /** Windows that take focus without changing the foreground app (shade, keyboard, modals). */
    fun isTransientSystemUi(pkg: String): Boolean = pkg == SYSTEM_UI || isIme(pkg) || isModal(pkg)

    /** True once a COVERING surface has stayed over the app for [graceMs]; null means no cover was seen. */
    fun shouldPause(nonAppSince: Long?, now: Long, graceMs: Long): Boolean =
        nonAppSince != null && now - nonAppSince >= graceMs

    /** True when a candidate package must not replace the metered target (absent, unchanged or transient/modal). */
    fun keepTargetOnTransient(current: String?, candidate: String?): Boolean =
        candidate == null || candidate == current || isTransientSystemUi(candidate)

    /**
     * [COVERING] is a non-application surface (recents, overview, a system dialog) over the app: after a short grace
     * the stale foreground package must stop being charged. The shade and IME have their own handling ([TRANSIENT]).
     */
    fun activeWindowKind(type: Int, pkg: String?, shadeOpen: Boolean): Kind = when {
        shadeOpen -> Kind.TRANSIENT
        type == WINDOW_TYPE_INPUT_METHOD || (pkg != null && isIme(pkg)) -> Kind.TRANSIENT
        pkg != null && isModal(pkg) -> Kind.TRANSIENT
        type == WINDOW_TYPE_APPLICATION && pkg != null && pkg != SYSTEM_UI -> Kind.APP
        else -> Kind.COVERING
    }
}
