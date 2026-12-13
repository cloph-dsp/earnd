package com.earnd.app.ui.stats

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * How regularly the day starts, from per-day instants (wake taps, or a habit's check-ins).
 *
 * Each value is the wake tap's **minute of day** in [zone]. A day whose taps straddle midnight is
 * unwrapped before the statistics: when `max - min > 720`, every minute more than 12 h after the
 * earliest is moved back a day (`m - 1440`), so the cluster stays contiguous; the reported median
 * is then taken modulo 1440 (floorMod, so a negative unwrapped minute still reads as a clock time).
 *
 * Quartiles are Tukey's median-of-halves on the unwrapped sorted minutes (the median is excluded
 * from both halves for an odd count). Spread is half the inter-quartile range, integer division.
 * The median of an even count is the **lower** of the two middle values — one fixed rule.
 *
 * Only the days present in the map are counted; a missing day is not 00:00. Fewer than five days
 * says nothing, so it returns null.
 */
object Regularity {
    data class Summary(val medianMinuteOfDay: Int, val spreadMin: Int, val days: Int)

    fun summary(wakeAtByDay: Map<Long, Long>, zone: ZoneId, today: LocalDate, days: Int = 14): Summary? {
        val from = today.minusDays((days - 1).toLong()).toEpochDay()
        val to = today.toEpochDay()
        val sorted = wakeAtByDay.filterKeys { it in from..to }.values
            .map { at -> Instant.ofEpochMilli(at).atZone(zone).let { it.hour * 60 + it.minute } }
            .sorted()
        if (sorted.size < 5) return null
        val earliest = sorted.first()
        val minutes = if (sorted.last() - earliest > 720) {
            sorted.map { if (it - earliest > 720) it - 1440 else it }.sorted()
        } else sorted
        val median = middle(minutes)
        val half = minutes.size / 2
        val q1 = middle(minutes.subList(0, half))
        val q3 = middle(minutes.subList(minutes.size - half, minutes.size))
        return Summary(Math.floorMod(median, 1440), (q3 - q1) / 2, minutes.size)
    }

    /** Lower-middle for an even count. */
    private fun middle(sorted: List<Int>): Int = sorted[(sorted.size - 1) / 2]
}
