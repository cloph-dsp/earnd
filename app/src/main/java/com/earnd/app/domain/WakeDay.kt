package com.earnd.app.domain

import com.earnd.app.data.Settings
import java.time.LocalDate

/**
 * The day begins when the user says so, not at a clock time. A [key] carries a 04:00 boundary, so
 * starting the day at 01:00 (still last night) does not start the new one.
 */
object WakeDay {
    /** Before this minute the gate still belongs to the previous date. */
    const val GATE_FROM_MIN = 4 * 60

    /** Raw-key prefix for the per-day started-at history (`<prefix><epochDay>`). */
    const val AT_PREFIX = "wake.at."

    fun keyOf(date: LocalDate, minuteOfDay: Int): Long =
        if (minuteOfDay < GATE_FROM_MIN) date.toEpochDay() - 1 else date.toEpochDay()

    fun key(clock: Clock, now: Long = clock.now()): Long {
        val local = java.time.Instant.ofEpochMilli(now).atZone(clock.zone()).toLocalTime()
        return keyOf(clock.localDate(now), local.hour * 60 + local.minute)
    }

    /** The instant the wake day named by [key] began: 04:00 of its date, so the small hours still belong to last night. */
    fun startOfWakeDay(clock: Clock, now: Long = clock.now()): Long {
        val date = clock.localDate(now).minusDays(if (clock.minuteOfDay(now) < GATE_FROM_MIN) 1 else 0)
        return clock.startOfDay(date) + GATE_FROM_MIN * 60_000L
    }

    /** True once today's key has been started. */
    fun started(s: Settings, clock: Clock, now: Long = clock.now()): Boolean = s.wakeStartDay == key(clock, now)

    /** When today's day was started, or null when it has not been started yet. */
    fun startedAt(s: Settings, clock: Clock, now: Long = clock.now()): Long? =
        s.wakeStartedAt?.takeIf { started(s, clock, now) }

    /** Marks the day as started; returning a new [Settings] keeps it reactive and backed up. */
    fun start(s: Settings, clock: Clock, now: Long = clock.now()): Settings =
        // A second tap (gate and banner) must not move the anchor the reminders hang from.
        if (started(s, clock, now)) s else s.copy(wakeStartDay = key(clock, now), wakeStartedAt = now)
}
