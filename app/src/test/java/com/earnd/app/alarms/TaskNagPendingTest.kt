package com.earnd.app.alarms

import com.earnd.app.FakeClock
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ScheduleKind
import com.earnd.app.data.entity.TaskEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/** F1: a task's pending nag survives reconcile only while the alarm is still on and the item still owes it. */
class TaskNagPendingTest {
    private val clock = FakeClock(0, ZoneOffset.UTC)
    private val day = LocalDate.of(2026, 5, 4)
    private val due = AlarmTimes.at(day, 9 * 60, clock)
    private val now = due
    private val task = TaskEntity(title = "pill", dueEpochDay = day.toEpochDay(), dueMinuteOfDay = 9 * 60, createdAt = 0)
    private val on = AlarmConfigEntity(OwnerKind.TASK, 1, atDue = true)
    private val s = Settings()

    private fun pending(
        t: TaskEntity = task, cfg: AlarmConfigEntity? = on, nagDueAt: Long = due, settings: Settings = s,
    ) = AlarmTimes.taskNagPending(t, cfg, settings, clock, now, nagDueAt)

    @Test fun noConfigRowMeansNothingIsPending() = assertFalse(pending(cfg = null))

    @Test fun configWithNoDueAndNoOffsetsMeansNothingIsPending() =
        assertFalse(pending(cfg = on.copy(atDue = false, offsetsBeforeMin = "")))

    @Test fun openTaskAtItsDueIsPending() = assertTrue(pending())

    @Test fun completedTaskIsNotPending() =
        assertFalse(pending(t = task.copy(completedAt = LocalDateTime.of(2026, 5, 4, 8, 0).toInstant(ZoneOffset.UTC).toEpochMilli())))

    @Test fun taskOnVacationOnItsDueDayIsNotPending() = assertFalse(
        pending(settings = s.copy(vacationFromDay = day.toEpochDay(), vacationToDay = day.toEpochDay()))
    )

    @Test fun staleNagDueFromAnEarlierReminderIsNotPending() =
        assertFalse(pending(nagDueAt = due - AlarmTimes.minutes(60)))

    // Habit predicate (C24 F2): weekday / vacation edits must resolve a stale nag instead of prompting once.
    private val habit = HabitEntity(
        name = "brush", iconKey = "", colorArgb = 0, scheduleKind = ScheduleKind.DAILY,
        anchorEpochDay = day.toEpochDay(), createdAt = 0,
    )
    private fun habitPending(
        h: HabitEntity? = habit,
        today: LocalDate = day,
        dueAt: Long = due,
        settings: Settings = s,
        doneToday: Boolean = false,
        quotaOpenToday: Boolean = true,
        answered: Boolean = false,
    ) = AlarmTimes.habitNagPending(h, today, dueAt, settings, doneToday, quotaOpenToday, answered, clock)

    @Test fun habitAllClearIsPending() = assertTrue(habitPending())

    @Test fun habitWeekdayRemovedIsNotPending() {
        // 2026-05-04 is a Monday (bit0); a WEEKDAYS habit whose mask lost Monday is not scheduled -> remindsOn false.
        assertFalse(habitPending(h = habit.copy(scheduleKind = ScheduleKind.WEEKDAYS, weekdayMask = 0b1111110)))
    }

    @Test fun habitReminderDayRemovedIsNotPending() =
        assertFalse(habitPending(h = habit.copy(reminderDays = 0b0000010))) // Tuesday only, due Monday

    @Test fun habitVacationTodayIsNotPending() = assertFalse(
        habitPending(settings = s.copy(vacationFromDay = day.toEpochDay(), vacationToDay = day.toEpochDay()))
    )

    @Test fun habitArchivedOrMissingIsNotPending() {
        assertFalse(habitPending(h = habit.copy(archived = true)))
        assertFalse(habitPending(h = null))
    }

    @Test fun habitDoneQuotaClosedAnsweredOrStaleDayIsNotPending() {
        assertFalse(habitPending(doneToday = true))
        assertFalse(habitPending(quotaOpenToday = false))
        assertFalse(habitPending(answered = true))
        assertFalse(habitPending(dueAt = due - 24 * 60 * 60_000L))
    }
}
