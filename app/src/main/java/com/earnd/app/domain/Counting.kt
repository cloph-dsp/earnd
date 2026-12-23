package com.earnd.app.domain

import com.earnd.app.data.entity.SessionReason

/** A window on screen as the guard sees it (accessibility windows, reduced to what the rules need). */
data class WinInfo(val pkg: String, val pip: Boolean, val application: Boolean = true)

/** A leisure target that would count: rule [key], package in front, [ratePct]. */
data class Counted(val key: String, val pkg: String, val ratePct: Int, val pip: Boolean = false, val primary: Boolean = false)

/** Pure rules for what counts as "using" a leisure app. */
object CountRules {
    const val MODE_RINGTONE = 1
    const val MODE_IN_CALL = 2
    const val MODE_IN_COMMUNICATION = 3

    /** Phone call in progress: telephony state not idle (0), or the audio mode is a call/VoIP mode. */
    fun inCall(callState: Int?, audioMode: Int?): Boolean =
        (callState != null && callState != 0) || audioMode == MODE_IN_CALL || audioMode == MODE_IN_COMMUNICATION

    /**
     * Ringing or in a call: nothing of Earnd's may take the screen or make noise. Wider than [inCall], which
     * only decides what is charged. The audio mode is what answers in practice: [callState] is null without
     * READ_PHONE_STATE, which Earnd does not ask for.
     */
    fun callBusy(callState: Int?, audioMode: Int?): Boolean =
        inCall(callState, audioMode) || audioMode == MODE_RINGTONE

    /** Time only counts while the screen is on and unlocked and no call is going on. */
    fun active(interactive: Boolean, keyguardLocked: Boolean, inCall: Boolean): Boolean =
        interactive && !keyguardLocked && !inCall

    /**
     * Leisure windows that are visible besides (or including) the foreground app: a picture-in-picture window of a
     * leisure package counts, and so does any leisure application window in split-screen. System windows (shade,
     * keyboard) are not application windows and never matter. [rateOf] returns the rule for a package or null.
     */
    fun visibleLeisure(wins: List<WinInfo>, rateOf: (String) -> Pair<String, Int>?): List<Counted> =
        wins.filter { it.application }.mapNotNull { w ->
            rateOf(w.pkg)?.let { (key, rate) -> Counted(key, w.pkg, rate, pip = w.pip) }
        }.distinctBy { it.key }

    /** One thing is charged at a time: the highest rate wins, a tie goes to the primary (foreground) target. */
    fun pick(primary: Counted?, extras: List<Counted>): Counted? =
        (listOfNotNull(primary?.copy(primary = true)) + extras.filter { e -> primary == null || e.key != primary.key })
            .maxWithOrNull(compareBy<Counted>({ it.ratePct }, { it.primary }))
}

/**
 * Counting grants: the user accepted the gate for a rule key; leaving the app keeps the grant for [graceMs], so
 * returning inside the window needs no new confirmation.
 */
class Grants(private val graceMs: Long = GRACE_MS) {
    /** key -> time the user left it (null while it is in front). */
    private val left = HashMap<String, Long?>()

    @Synchronized fun grant(key: String, now: Long) { left[key] = now }

    /** True when [key] holds a grant that has not run out at [now]. */
    @Synchronized fun active(key: String, now: Long): Boolean {
        if (!left.containsKey(key)) return false
        val at = left[key] ?: return true
        if (now - at <= graceMs) return true
        left.remove(key)
        return false
    }

    /** The key is in front: while it is, the grant does not run down. */
    @Synchronized fun enter(key: String) { if (left.containsKey(key)) left[key] = null }

    /** The key left the foreground (other app, screen off). Starts the grace window. */
    @Synchronized fun leave(key: String, now: Long) { if (left.containsKey(key) && left[key] == null) left[key] = now }

    @Synchronized fun clear() = left.clear()

    @Synchronized fun describe(now: Long): String =
        left.entries.joinToString { (k, at) -> "$k=" + if (at == null) "front" else "left ${(now - at) / 1000}s ago" }

    companion object { const val GRACE_MS = 120_000L }
}

/** Pure helpers for the on-screen counter. */
/**
 * A metered app counts while it is being used. Watching a video is use without touch, so video players keep
 * counting; everything else pauses after [GRACE_MS] with no touch, so an app left open on a table costs nothing.
 */
object MeterIdle {
    /** No touch, scroll or typing for this long: the phone is not being used. */
    const val GRACE_MS = 2 * 60_000L

    /** Video players: a video that plays by itself is being watched, touch or not. */
    private val VIDEO = setOf(
        "com.google.android.youtube",
        "com.google.android.apps.youtube.music",
        "com.zhiliaoapp.musically", // TikTok
        "com.ss.android.ugc.trill", // TikTok, other build
        "com.netflix.mediaclient",
        "com.amazon.avod.thirdpartyclient",
        "com.disney.disneyplus",
        "com.wbd.stream",
        "com.hbo.hbonow",
        "tv.twitch.android.app",
        "com.google.android.videos",
        "org.videolan.vlc",
        "com.plexapp.android",
        "com.mxtech.videoplayer.ad",
    )

    fun passive(pkg: String?): Boolean = pkg != null && pkg in VIDEO

    /** [lastTouch] null means the app was only just opened, which is itself the touch. */
    fun counting(now: Long, lastTouch: Long?, passive: Boolean, graceMs: Long = GRACE_MS): Boolean =
        passive || lastTouch == null || now - lastTouch < graceMs

    /** True once at least a second has passed since the idle timer was last armed: re-arming more often just churns it. */
    fun armDue(lastArm: Long, now: Long): Boolean = now - lastArm >= 1_000L
}

/** Pure rule for OPEN-1: a bought SPEND pass idling on the table ends (refunding unused minutes); ALL_DONE and counting sessions never end this way. */
object PassIdle {
    /** What the idle timer does when it looks at the session now: end it, re-arm, or stop watching. */
    enum class Next { End, Rearm, Disarm }

    fun shouldEnd(isSpend: Boolean, counting: Boolean): Boolean = isSpend && !counting

    /**
     * The idle-end decision. A pass that is still counting keeps its timer armed instead of
     * dropping it (a touch may have been throttled by [MeterIdle.armDue], and a disarmed timer
     * would only come back on the next 30 s tick); a pass that stopped counting ends; anything
     * that is not a SPEND pass — or a timer that has not fired yet — only keeps or drops the watch.
     */
    fun next(fired: Boolean, isSpend: Boolean, counting: Boolean): Next = when {
        !isSpend -> Next.Disarm
        !fired || counting -> Next.Rearm
        else -> Next.End
    }

    /**
     * Milliseconds until the idle grace expires, or null when no touch has been seen yet (just-opened counts,
     * with no deadline to schedule). Zero once the grace has already passed.
     */
    fun waitMs(lastTouch: Long?, now: Long, graceMs: Long): Long? =
        lastTouch?.let { (it + graceMs - now).coerceAtLeast(0) }
}

/** Pure rule for screen-off: a bought SPEND pass cannot be used with the screen dark, so it ends and refunds instead of burning. Bedtime grace and ALL_DONE sessions survive. */
object ScreenOff {
    fun shouldEnd(reason: String?): Boolean = reason == SessionReason.SPEND
}

object OverlayMath {
    const val LOW_MS = 120_000L

    /** [text] sentinel: the meter is paused for lack of touch. */
    const val PAUSED_MS = -1L
    const val VIBRATE_AT_MS = 60_000L

    /** "23:41" (minutes:seconds, rounded up to the second), or "1:05:00" from an hour up. */
    fun format(ms: Long): String {
        val total = (ms.coerceAtLeast(0) + 999) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    /** Short rate mark: nothing at 100 %, a vulgar fraction at 75/50/25. */
    fun rateMark(pct: Int): String = when (pct) {
        100 -> ""
        75 -> "¾"
        50 -> "½"
        25 -> "¼"
        else -> "$pct%"
    }

    fun text(ms: Long, pct: Int): String = format(ms) + rateMark(pct).let { if (it.isEmpty()) "" else " $it" }

    /** The paused sentinel ([PAUSED_MS]) is not a countdown, so it is not low. */
    fun isLow(ms: Long): Boolean = ms >= 0 && ms <= LOW_MS

    /** Minutes of unbroken use between nudges. */
    const val STREAK_NUDGE_MIN = 20

    /** Minutes of unbroken use when [elapsedMs] has just crossed a multiple of [STREAK_NUDGE_MIN] since [prevMs], else null. */
    fun crossedStreak(prevMs: Long?, elapsedMs: Long): Int? {
        if (prevMs == null || elapsedMs <= 0) return null
        val step = STREAK_NUDGE_MIN * 60_000L
        val k = elapsedMs / step
        return if (k > prevMs / step) (k * STREAK_NUDGE_MIN).toInt() else null
    }

    /** True once as the countdown crosses the last minute. */
    fun crossedVibrate(prevMs: Long?, ms: Long): Boolean = prevMs != null && prevMs > VIBRATE_AT_MS && ms <= VIBRATE_AT_MS

    /** Edge the overlay snaps to: true = left. */
    fun snapLeft(centerX: Int, screenW: Int): Boolean = centerX < screenW / 2

    fun clampY(y: Int, viewH: Int, screenH: Int): Int = y.coerceIn(0, (screenH - viewH).coerceAtLeast(0))
}
