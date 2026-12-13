package com.earnd.app.domain

import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * A nightly-style window in local minutes-of-day, e.g. 23:00-07:00. When [startMin] > [endMin]
 * it wraps midnight. Equal bounds mean an empty window. Used for bedtime and quiet hours.
 */
data class DailyWindow(val startMin: Int, val endMin: Int) {
    fun contains(minuteOfDay: Int): Boolean = when {
        startMin == endMin -> false
        startMin < endMin -> minuteOfDay in startMin until endMin
        else -> minuteOfDay >= startMin || minuteOfDay < endMin
    }

    fun contains(at: Long, zone: ZoneId): Boolean = contains(minuteOfDay(at, zone))

    /** Start of the window occurrence containing [at] (epoch ms), or null if outside.
     *  On a fall-back overlap this is the occurrence's first pass (earlier instant),
     *  so once-per-occurrence checks keyed on it hold across both passes. */
    fun startOf(at: Long, zone: ZoneId): Long? {
        if (!contains(at, zone)) return null
        val z = Instant.ofEpochMilli(at).atZone(zone)
        val day = if (startMin > endMin && minuteOfDay(at, zone) < endMin) z.toLocalDate().minusDays(1) else z.toLocalDate()
        return boundInstant(day.atTime(LocalTime.of(startMin / 60, startMin % 60)), zone, Long.MIN_VALUE)
    }

    /** End of the window occurrence containing [at] (epoch ms), or null if outside. */
    fun endOf(at: Long, zone: ZoneId): Long? {
        if (!contains(at, zone)) return null
        val z = Instant.ofEpochMilli(at).atZone(zone)
        val day = if (startMin > endMin && minuteOfDay(at, zone) >= startMin) z.toLocalDate().plusDays(1) else z.toLocalDate()
        return boundInstant(day.atTime(LocalTime.of(endMin / 60, endMin % 60)), zone, at)
    }

    companion object {
        /** Wall bound -> instant. Gap bounds land on the transition instant (first valid minute);
         *  ambiguous bounds pick the pass containing [at] (later offset in the second pass). */
        fun boundInstant(local: LocalDateTime, zone: ZoneId, at: Long): Long {
            val resolved = local.atZone(zone)
            val tr = zone.rules.getTransition(local) ?: return resolved.toInstant().toEpochMilli()
            return when {
                tr.isGap -> tr.instant.toEpochMilli()
                resolved.toInstant().toEpochMilli() <= at -> local.atOffset(tr.offsetAfter).toInstant().toEpochMilli()
                else -> resolved.toInstant().toEpochMilli()
            }
        }

        fun minuteOfDay(at: Long, zone: ZoneId): Int =
            Instant.ofEpochMilli(at).atZone(zone).let { it.hour * 60 + it.minute }
    }
}
