package com.earnd.app.alarms

import com.earnd.app.FakeClock
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.OwnerKind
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

    private fun pending(t: TaskEntity = task, cfg: AlarmConfigEntity? = on, nagDueAt: Long = due) =
        AlarmTimes.taskNagPending(t, cfg, s, clock, now, nagDueAt)

    @Test fun noConfigRowMeansNothingIsPending() = assertFalse(pending(cfg = null))

    @Test fun configWithNoDueAndNoOffsetsMeansNothingIsPending() =
        assertFalse(pending(cfg = on.copy(atDue = false, offsetsBeforeMin = "")))

    @Test fun openTaskAtItsDueIsPending() = assertTrue(pending())

    @Test fun completedTaskIsNotPending() =
        assertFalse(pending(t = task.copy(completedAt = LocalDateTime.of(2026, 5, 4, 8, 0).toInstant(ZoneOffset.UTC).toEpochMilli())))

    @Test fun staleNagDueFromAnEarlierReminderIsNotPending() =
        assertFalse(pending(nagDueAt = due - AlarmTimes.minutes(60)))
}
