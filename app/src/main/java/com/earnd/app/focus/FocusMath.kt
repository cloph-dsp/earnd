package com.earnd.app.focus

import com.earnd.app.data.entity.FocusSessionEntity
import com.earnd.app.data.entity.FocusState

/** Pure timer math for a focus session. All times are epoch millis. */
object FocusMath {
    val MINUTES_RANGE = 1..240

    fun endAt(s: FocusSessionEntity): Long = s.startedAt + s.durationMs

    /** Time left, never negative; a non-active session has none. */
    fun remainingMs(s: FocusSessionEntity, now: Long): Long =
        if (s.state != FocusState.ACTIVE || s.stopwatch) 0L else (endAt(s) - now).coerceIn(0L, s.durationMs)

    /** Active and the full duration has elapsed: ready to be credited. */
    fun isDue(s: FocusSessionEntity, now: Long): Boolean = s.state == FocusState.ACTIVE && !s.stopwatch && now >= endAt(s)

    /** Time a session has run (a finished stopwatch keeps its recorded length). */
    fun elapsedMs(s: FocusSessionEntity, now: Long): Long =
        if (s.stopwatch && s.state != FocusState.ACTIVE) s.durationMs else (now - s.startedAt).coerceAtLeast(0L)

    /** Active and still counting down. */
    fun isRunning(s: FocusSessionEntity?, now: Long): Boolean =
        s != null && s.state == FocusState.ACTIVE && (s.stopwatch || now < endAt(s))

    /** 0..1 elapsed fraction, for the progress ring. */
    fun progress(s: FocusSessionEntity, now: Long): Float =
        if (s.stopwatch) ((elapsedMs(s, now) % 3_600_000L) / 3_600_000f)
        else if (s.durationMs <= 0) 1f else (1f - remainingMs(s, now).toFloat() / s.durationMs).coerceIn(0f, 1f)

    /** Whole minutes of progress that a cancel would throw away (no partial credit). */
    fun minutesLost(s: FocusSessionEntity, now: Long): Int =
        ((if (s.stopwatch) elapsedMs(s, now) else s.durationMs - remainingMs(s, now)) / 60_000L).toInt()

    /**
     * Displayed elapsed: the smaller of wall and monotonic progress, so a wall-clock jump
     * cannot run the dial ahead of (or behind) the monotonic payout.
     */
    fun displayElapsed(startWallMs: Long, startElapsedMs: Long, wallNowMs: Long, elapsedNowMs: Long): Long {
        val wall = (wallNowMs - startWallMs).coerceAtLeast(0L)
        // legacy restored session without monotonic anchor: wall only
        if (startElapsedMs <= 0L) return wall
        return minOf(wall, (elapsedNowMs - startElapsedMs).coerceAtLeast(0L))
    }

    /** Dial font size by rendered length: the 260dp ring at 52sp holds ~6 chars. */
    fun dialSpFor(text: String): Int = when { text.length >= 8 -> 40; text.length == 7 -> 44; else -> 52 }

    /** Re-arm instant: wall end, but never before the monotonic pair ages out. */
    fun rearmAt(s: FocusSessionEntity, wallNow: Long, pairElapsed: Long?, elapsedNow: Long): Long {
        val pair = pairElapsed ?: return endAt(s)
        return maxOf(endAt(s), wallNow + (pair + s.durationMs - elapsedNow).coerceAtLeast(0L))
    }

    private fun clockOf(totalSeconds: Long): String {
        val h = totalSeconds / 3600; val m = (totalSeconds % 3600) / 60; val sec = totalSeconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
    }

    /** Countdown clock: rounds up so the last second shows 00:01, not 00:00. */
    fun clockCeil(ms: Long): String = clockOf((ms + 999) / 1000)

    /** Stopwatch clock: floors, so 0.2s elapsed still reads 00:00. */
    fun clockFloor(ms: Long): String = clockOf(ms / 1000)

    /** mm:ss, or h:mm:ss from one hour up. Rounds up (countdown behaviour, kept for existing callers). */
    fun clock(ms: Long): String = clockCeil(ms)
}

/** What may stay in front while a focus session runs; everything else goes back to the timer. */
object FocusRules {
    /** Essential system packages that still redirect during focus (they are escape hatches, not needs). */
    val REDIRECT_ANYWAY = setOf(
        "com.android.settings",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    /**
     * Allowed: Earnd itself, the user's always-open apps, and essentials (dialer and in-call UI, SMS,
     * emergency, maps, system UI) except the home launcher and [REDIRECT_ANYWAY].
     */
    fun allowed(pkg: String, ownPkg: String, essential: Boolean, launcher: Boolean, userAllowed: Boolean): Boolean = when {
        pkg == ownPkg -> true
        userAllowed -> true
        launcher || pkg in REDIRECT_ANYWAY -> false
        else -> essential
    }
}
