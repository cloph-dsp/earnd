package com.earnd.app.alarms

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.TaskEntity
import com.earnd.app.domain.Clock
import com.earnd.app.domain.HabitSchedule
import com.earnd.app.domain.localDate
import java.time.LocalDate

/** Small pure helpers for turning items into instants. */
internal object AlarmTimes {
    private const val MINUTE = 60_000L

    /** All-day tasks are treated as due when quiet hours end. */
    fun taskDueAt(t: TaskEntity, settings: Settings, clock: Clock): Long? {
        val day = t.dueEpochDay ?: return null
        val date = LocalDate.ofEpochDay(day)
        val min = t.dueMinuteOfDay ?: DayStart.quietEndMin(settings, date)
        return at(date, min, clock)
    }

    /**
     * Local wall-clock time on [day]. Built from the local date-time (not start of day + offset)
     * so DST days keep e.g. 09:00 at 09:00; a time inside a spring-forward gap moves later.
     */
    fun at(day: LocalDate, minuteOfDay: Int, clock: Clock): Long =
        day.atStartOfDay().plusMinutes(minuteOfDay.toLong()).atZone(clock.zone()).toInstant().toEpochMilli()

    /**
     * Every reminder minute-of-day of a habit: the stored (latest) time plus each "minutes before"
     * offset, ascending. Each is a first-class due occurrence.
     */
    fun habitMinutes(cfg: AlarmConfigEntity): List<Int> {
        val main = cfg.habitReminderMinuteOfDay ?: return emptyList()
        return (offsets(cfg).map { main - it }.filter { it >= 0 } + main).distinct().sorted()
    }

    /** All reminder instants of a habit on [day], ascending; [shift] adjusts a minute (e.g. day-start rules). */
    fun habitInstants(cfg: AlarmConfigEntity, day: LocalDate, clock: Clock, shift: (Int) -> Int = { it }): List<Long> =
        habitMinutes(cfg).map { at(day, shift(it), clock) }.distinct().sorted()

    /**
     * A habit's "minutes after the day starts" reminder, honoured only while [wakeGate] is on.
     * With the gate off nothing starts the day, so a relative reminder could never ring; the habit
     * falls back to its clock time ([AlarmConfigEntity.habitReminderMinuteOfDay]).
     */
    fun wakeOffset(cfg: AlarmConfigEntity, wakeGate: Boolean): Int? = cfg.wakeOffsetMin.takeIf { wakeGate }

    fun offsets(cfg: AlarmConfigEntity): List<Int> =
        cfg.offsetsBeforeMin.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }.distinct()

    /** A task's nag state still describes a ring the user owes: alarm on, open, due, and the same due. */
    fun taskNagPending(t: TaskEntity, cfg: AlarmConfigEntity?, s: Settings, clock: Clock, now: Long, nagDueAt: Long): Boolean {
        if (cfg == null || (!cfg.atDue && offsets(cfg).isEmpty())) return false   // no row, no alarm (cycle 11 D1)
        val day = t.dueEpochDay ?: return false
        val due = taskDueAt(t, s, clock) ?: return false
        return t.completedAt == null && due <= now && due == nagDueAt && !s.onVacation(day)
    }

    /**
     * A habit's nag state still describes today's unanswered reminder; weekday/vacation edits
     * resolve it instead of letting it prompt once. The three booleans are planner-computed
     * (suspend DAO reads); [clock] only resolves [dueAt]'s local day.
     */
    fun habitNagPending(
        h: HabitEntity?, today: LocalDate, dueAt: Long, s: Settings,
        doneToday: Boolean, quotaOpenToday: Boolean, answered: Boolean, clock: Clock,
    ): Boolean =
        h != null && !h.archived && clock.localDate(dueAt) == today &&
            HabitSchedule.remindsOn(h, today) && !s.onVacation(today.toEpochDay()) &&
            !doneToday && quotaOpenToday && !answered

    fun minutes(n: Int) = n * MINUTE
}
