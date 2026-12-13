package com.earnd.app.domain

import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.ScheduleKind
import java.time.LocalDate
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Loop-style decaying strength for HabitDetail only. Purely informational: never feeds
 * rewards or minutes. [countsByDay] holds comparable units per epoch day (check-ins, or
 * `HabitProgress.doneUnits` from the caller); a day is done at `timesPerDay` units.
 */
object ScoreMath {
    /** `0.5^(sqrt(f)/13)` for a scheduled fraction [f] of calendar days. */
    fun multiplier(f: Double): Double = 0.5.pow(sqrt(f.coerceIn(0.0, 1.0)) / 13.0)

    /**
     * Strength over window = max(anchor, today-365d)..today. f = scheduled non-skip days /
     * calendar days in the window (f=0 -> 0.0); ascending, unscheduled and skip days freeze.
     */
    fun strength(
        h: HabitEntity,
        today: LocalDate,
        countsByDay: Map<Long, Int>,
        skip: (LocalDate) -> Boolean = { false },
    ): Double {
        val startEpoch = maxOf(HabitSchedule.anchorOf(h), today.minusDays(365).toEpochDay())
        if (today.toEpochDay() < startEpoch) return 0.0
        if (h.scheduleKind == ScheduleKind.TIMES_PER_WEEK) return strengthTpw(h, today, countsByDay, skip, startEpoch)
        val calendarDays = today.toEpochDay() - startEpoch + 1
        var scheduledNonSkip = 0
        var day = LocalDate.ofEpochDay(startEpoch)
        while (!day.isAfter(today)) {
            if (HabitSchedule.isScheduled(h, day) && !skip(day)) scheduledNonSkip++
            day = day.plusDays(1)
        }
        if (scheduledNonSkip == 0) return 0.0
        val f = scheduledNonSkip.toDouble() / calendarDays.toDouble()
        if (f == 0.0) return 0.0
        val mult = multiplier(f)
        val required = h.timesPerDay.coerceAtLeast(1)
        var score = 0.0
        day = LocalDate.ofEpochDay(startEpoch)
        while (!day.isAfter(today)) {
            if (HabitSchedule.isScheduled(h, day) && !skip(day)) {
                val check = if ((countsByDay[day.toEpochDay()] ?: 0) >= required) 1.0 else 0.0
                score = score * mult + check * (1.0 - mult)
            }
            day = day.plusDays(1)
        }
        return score
    }

    /**
     * TPW strength in Mon–Sun week-blocks: one recurrence step per block with any eligible
     * (≥window start, scheduled, non-skip) day — skip/vacation-only weeks freeze (no step).
     * A block checks 1.0 when its complete eligible days reach the quota capped at its
     * eligible-day count (partial first/last blocks). f = elapsed (non-frozen) blocks /
     * total blocks in the window; the weekly multiplier is the daily one to the seventh
     * power, so a block decays like the seven days it stands for and a perfect 3×/week
     * habit tends to ~100% in the same calendar time as a perfect daily one.
     */
    private fun strengthTpw(
        h: HabitEntity,
        today: LocalDate,
        countsByDay: Map<Long, Int>,
        skip: (LocalDate) -> Boolean,
        startEpoch: Long,
    ): Double {
        val required = h.timesPerDay.coerceAtLeast(1)
        val quota = h.timesPerWeek.coerceAtLeast(1)
        var totalBlocks = 0
        var elapsedBlocks = 0
        val checks = mutableListOf<Double>()
        var block = HabitSchedule.weekStart(LocalDate.ofEpochDay(startEpoch))
        while (!block.isAfter(today)) {
            totalBlocks++
            var eligible = 0
            var done = 0
            for (i in 0L..6L) {
                val day = block.plusDays(i)
                if (day.toEpochDay() in startEpoch..today.toEpochDay() &&
                    HabitSchedule.isScheduled(h, day) && !skip(day)
                ) {
                    eligible++
                    if ((countsByDay[day.toEpochDay()] ?: 0) >= required) done++
                }
            }
            // The block containing today is unfinished: count it in totalBlocks but don't
            // step yet, or a back-loaded quota (e.g. Thu–Sat) dips Mon–Wed before its days arrive.
            val current = today.isBefore(block.plusDays(7))
            if (eligible > 0 && !current) {
                elapsedBlocks++
                checks += if (done >= minOf(quota, eligible)) 1.0 else 0.0
            }
            block = block.plusWeeks(1)
        }
        if (elapsedBlocks == 0 || totalBlocks == 0) return 0.0
        val f = elapsedBlocks.toDouble() / totalBlocks.toDouble()
        val mult = multiplier(f).pow(7.0)
        var score = 0.0
        for (check in checks) score = score * mult + check * (1.0 - mult)
        return score
    }

    /** (done, scheduled non-skip) in the last 7 calendar days, bounded by the anchor. */
    fun last7(
        h: HabitEntity,
        today: LocalDate,
        countsByDay: Map<Long, Int>,
        skip: (LocalDate) -> Boolean = { false },
    ): Pair<Int, Int> {
        val required = h.timesPerDay.coerceAtLeast(1)
        val anchorEpoch = HabitSchedule.anchorOf(h)
        var done = 0
        var scheduled = 0
        var day = today.minusDays(6)
        while (!day.isAfter(today)) {
            if (day.toEpochDay() >= anchorEpoch && HabitSchedule.isScheduled(h, day) && !skip(day)) {
                scheduled++
                if ((countsByDay[day.toEpochDay()] ?: 0) >= required) done++
            }
            day = day.plusDays(1)
        }
        // TPW: denominator is the weekly quota capped at eligible days, never the 7 calendar days.
        if (h.scheduleKind == ScheduleKind.TIMES_PER_WEEK) {
            val denominator = minOf(h.timesPerWeek.coerceAtLeast(1), scheduled)
            return minOf(done, denominator) to denominator
        }
        return done to scheduled
    }
}
