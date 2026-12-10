package com.earnd.app.domain

import com.earnd.app.data.entity.HabitEntity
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
        return done to scheduled
    }
}
