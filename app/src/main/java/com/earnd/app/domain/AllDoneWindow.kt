package com.earnd.app.domain

import com.earnd.app.data.Settings

/**
 * The "all done" unlock buys a bounded window, not the rest of the day: it opens at the instant the
 * day's habits were completed and closes [capMin] minutes later, or at midnight when that comes first.
 */
object AllDoneWindow {
    /** Cap used when the user set none: finishing the day buys an hour, not the evening. */
    const val DEFAULT_CAP_MIN = 60

    fun capFor(s: Settings): Int = s.unlockCapMin ?: DEFAULT_CAP_MIN

    fun open(since: Long?, now: Long, capMin: Int, dayEndMs: Long): Boolean {
        if (since == null || capMin <= 0) return false
        return now >= since && now < minOf(dayEndMs, since + capMin * MINUTE_MS)
    }

    private const val MINUTE_MS = 60_000L
}
