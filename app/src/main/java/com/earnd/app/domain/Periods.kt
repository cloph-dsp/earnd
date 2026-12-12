package com.earnd.app.domain

import com.earnd.app.data.entity.ResetPeriod
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** Pure helpers for balance reset periods. */
object Periods {
    fun start(day: LocalDate, period: ResetPeriod, weekStartsOn: DayOfWeek): LocalDate = when (period) {
        ResetPeriod.DAILY, ResetPeriod.ROLLING -> day
        ResetPeriod.WEEKLY -> day.with(TemporalAdjusters.previousOrSame(weekStartsOn))
    }

    fun nextStart(day: LocalDate, period: ResetPeriod, weekStartsOn: DayOfWeek): LocalDate = when (period) {
        ResetPeriod.DAILY, ResetPeriod.ROLLING -> day.plusDays(1)
        ResetPeriod.WEEKLY -> start(day, period, weekStartsOn).plusWeeks(1)
    }

    /** Days left in the user's week, counting today: a MONDAY week gives Monday 7, Sunday 1. */
    fun daysLeftInWeek(day: LocalDate, weekStartsOn: DayOfWeek): Int =
        7 - ((day.dayOfWeek.value - weekStartsOn.value + 7) % 7)
}
