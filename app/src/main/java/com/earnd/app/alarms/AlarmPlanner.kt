package com.earnd.app.alarms

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.earnd.app.alarms.AlarmKeys.putOwner
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.AlarmConfigDao
import com.earnd.app.data.dao.CheckInDao
import com.earnd.app.data.dao.HabitDao
import com.earnd.app.data.dao.NagStateDao
import com.earnd.app.data.dao.TaskDao
import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.AlarmStyle
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ScheduleKind
import com.earnd.app.domain.Clock
import com.earnd.app.domain.HabitProgress
import com.earnd.app.domain.HabitSchedule
import com.earnd.app.domain.WakeDay
import com.earnd.app.domain.localDate
import com.earnd.app.domain.today
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Computes every upcoming alarm (due, offsets before, next nag) and arms them as exact alarms.
 * Also reconciles nag state with the data: finished items stop nagging, missed due times start.
 */
class AlarmPlanner(
    private val context: Context,
    private val tasks: TaskDao,
    private val habits: HabitDao,
    private val checkIns: CheckInDao,
    private val configs: AlarmConfigDao,
    private val nagStates: NagStateDao,
    private val nag: NagEngine,
    private val settings: SettingsRepository,
    private val clock: Clock,
) {
    private val lock = Mutex()

    suspend fun plan(now: Long): List<PlannedAlarm> {
        val s = settings.current()
        val cfgs = configs.all().associateBy { it.ownerKind to it.ownerId }
        val out = mutableListOf<PlannedAlarm>()
        val dayStarted = WakeDay.started(s, clock, now)

        for (t in tasks.open()) {
            val due = AlarmTimes.taskDueAt(t, s, clock) ?: continue
            if (t.dueEpochDay?.let { s.onVacation(it) } == true) continue
            val cfg = cfgs[OwnerKind.TASK to t.id] ?: continue
            addItem(out, cfg, due, now)
        }
        for (h in habits.active()) {
            val cfg = cfgs[OwnerKind.HABIT to h.id] ?: continue
            val (at, minute) = nextHabitReminder(h, cfg, now, s, dayStarted) ?: continue
            out += PlannedAlarm(OwnerKind.HABIT, h.id, at, cfg.style, PlannedAlarm.habitReminder(minute))
        }
        // A pre-wake gated habit nag waits for the start instead of blocking every later nag.
        NagSchedule.firstArmableNag(nagStates.all(), s.wakeGate, dayStarted)?.let { state ->
            val at = state.nextNagAt!!
            val style = cfgs[state.ownerKind to state.ownerId]?.style ?: AlarmStyle.NOTIFICATION
            out += PlannedAlarm(state.ownerKind, state.ownerId, maxOf(at, now + 1000), style, PlannedAlarm.SLOT_NAG)
        }
        return out
    }

    private fun addItem(out: MutableList<PlannedAlarm>, cfg: AlarmConfigEntity, due: Long, now: Long) {
        if (cfg.atDue && due > now) out += PlannedAlarm(cfg.ownerKind, cfg.ownerId, due, cfg.style)
        for (off in AlarmTimes.offsets(cfg)) {
            val at = due - AlarmTimes.minutes(off)
            if (at > now) out += PlannedAlarm(cfg.ownerKind, cfg.ownerId, at, cfg.style, PlannedAlarm.pre(off))
        }
    }

    /**
     * Next reminder (instant, stored minute) on a scheduled, non-vacation day. Every reminder time
     * is its own due occurrence; today's are skipped once the habit is complete.
     */
    private suspend fun nextHabitReminder(
        h: HabitEntity,
        cfg: AlarmConfigEntity,
        now: Long,
        s: com.earnd.app.data.Settings,
        dayStarted: Boolean,
    ): Pair<Long, Int>? {
        AlarmTimes.wakeOffset(cfg, s.wakeGate)?.let { return nextWakeReminder(h, cfg, it, now, s) }
        // A clock-time reminder stays quiet until the day is started, so a 07:00 habit cannot ring over an alarm clock.
        if (s.wakeGate && !dayStarted) return null
        val minutes = AlarmTimes.habitMinutes(cfg)
        if (minutes.isEmpty()) return null
        val today = clock.today()
        for (i in 0..14L) {
            val day = today.plusDays(i)
            if (!HabitSchedule.remindsOn(h, day) || s.onVacation(day.toEpochDay())) continue
            if (i == 0L && habitDone(h, day)) continue
            if (!quotaOpen(h, day)) continue
            val todayCount = if (i == 0L && !HabitProgress.isQuantity(h)) checkIns.forHabitDay(h.id, day.toEpochDay()).size else 0
            val slots = minutes.map { m -> AlarmTimes.at(day, DayStart.habitMinute(s, day, m), clock) to m }.sortedBy { it.first }
            for ((k, slot) in slots.withIndex()) {
                // Reminder k+1 of the day is already answered once that many check-ins exist (2 brushings = 2nd reminder done).
                if (todayCount >= k + 1) continue
                if (slot.first > now) return slot
            }
        }
        return null
    }

    /**
     * Reminder counted from the moment the day was started: [off] minutes after, plus the usual
     * "minutes before" offsets. Only today's start exists, so this never looks past midnight.
     */
    private suspend fun nextWakeReminder(
        h: HabitEntity,
        cfg: AlarmConfigEntity,
        off: Int,
        now: Long,
        s: com.earnd.app.data.Settings,
    ): Pair<Long, Int>? {
        val wakeAt = WakeDay.startedAt(s, clock, now) ?: return null
        val today = clock.today()
        if (habitDone(h, today) || !quotaOpen(h, today)) return null
        val slots = (AlarmTimes.offsets(cfg).map { off - it } + off).filter { it >= 0 }.distinct().sorted()
        val todayCount = if (!HabitProgress.isQuantity(h)) checkIns.forHabitDay(h.id, today.toEpochDay()).size else 0
        for ((k, m) in slots.withIndex()) {
            if (todayCount >= k + 1) continue
            val at = wakeAt + AlarmTimes.minutes(m)
            if (at <= now) continue
            // A late start can push the reminder past midnight: the habit's schedule belongs to the day it fires on.
            val fireDay = clock.localDate(at)
            if (!HabitSchedule.remindsOn(h, fireDay) || s.onVacation(fireDay.toEpochDay())) continue
            return at to m
        }
        return null
    }

    /** Brings nag state in line with tasks and habits, then cancels and re-arms everything. */
    suspend fun rearmAll() = lock.withLock {
        val now = clock.now()
        reconcile(now)
        val planned = plan(now)
        cancelArmed()
        // Persist only successes, after arming: a failed arm must not be remembered as armed.
        val armed = mutableListOf<String>()
        planned.forEach { p ->
            runCatching { armed += arm(p) }.onFailure { Log.e("Earnd", "Alarm arm failed", it) }
        }
        settings.rawPut(KEY_ARMED, armed.joinToString("\n"))
        // Done elsewhere (app, widget, notification) while it is ringing: stop the ring and close the alarm screen.
        AlarmRingService.ringingOwner()?.let { (k, id) ->
            if (nagStates.get(k, id) == null) Ringing.stopAll(context)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun rearm(ownerKind: OwnerKind, ownerId: Long) = rearmAll()

    private suspend fun reconcile(now: Long) {
        val s = settings.current()
        val today = clock.today()
        val cfgs = configs.all().associateBy { it.ownerKind to it.ownerId }
        for (st in nagStates.all()) {
            val stillPending = when (st.ownerKind) {
                OwnerKind.TASK -> tasks.get(st.ownerId)?.let { t ->
                    AlarmTimes.taskNagPending(t, cfgs[OwnerKind.TASK to st.ownerId], s, clock, now, st.dueAt)
                } ?: false
                OwnerKind.HABIT -> {
                    val h = habits.get(st.ownerId)
                    h != null && AlarmTimes.habitNagPending(
                        h, today, st.dueAt, s, habitDone(h, today), quotaOpen(h, today),
                        answeredByCount(h, st.dueAt, today, s), clock,
                    )
                }
            }
            if (!stillPending) { nag.resolve(st.ownerKind, st.ownerId); continue }
            nag.adjustNext(st.ownerKind, st.ownerId, now)
            if (st.ownerKind == OwnerKind.HABIT) {
                val latest = checkIns.forHabitDay(st.ownerId, today.toEpochDay()).maxOfOrNull { it.at }
                if (NagSchedule.progressedSinceLastNag(st, latest)) nag.restart(st.ownerKind, st.ownerId, latest!!)
            }
        }
        val tracked = nagStates.all().associateBy { it.ownerKind to it.ownerId }
        for (t in tasks.open()) {
            val due = AlarmTimes.taskDueAt(t, s, clock) ?: continue
            if (t.dueEpochDay?.let { s.onVacation(it) } == true) continue
            val cfg = cfgs[OwnerKind.TASK to t.id] ?: continue
            if (!cfg.atDue && AlarmTimes.offsets(cfg).isEmpty()) continue
            val known = tracked[OwnerKind.TASK to t.id]
            if (due <= now && (known == null || known.dueAt != due)) nag.onDue(OwnerKind.TASK, t.id, due)
        }
        if (s.onVacation(today.toEpochDay())) return
        val dayStarted = WakeDay.started(s, clock, now)
        for (h in habits.active()) {
            val cfg = cfgs[OwnerKind.HABIT to h.id] ?: continue
            AlarmTimes.wakeOffset(cfg, s.wakeGate)?.let { off ->
                val wakeAt = WakeDay.startedAt(s, clock, now) ?: return@let
                val due = (AlarmTimes.offsets(cfg).map { off - it } + off).filter { it >= 0 }.maxOrNull()
                    ?.let { wakeAt + AlarmTimes.minutes(it) } ?: return@let
                if (now < due) return@let
                if (!HabitSchedule.remindsOn(h, clock.localDate(due))) return@let
                if (tracked[OwnerKind.HABIT to h.id]?.dueAt == due) return@let
                if (habitDone(h, today) || !quotaOpen(h, today)) return@let
                if (checkIns.forHabitDay(h.id, today.toEpochDay()).any { it.at >= due }) return@let
                nag.onDue(OwnerKind.HABIT, h.id, due)
                return@let
            }
            // Clock-time reminders come after the wake branch on purpose: a wake-anchored one must be
            // reconciled on a day the gate has not started yet.
            if (!HabitSchedule.remindsOn(h, today)) continue
            // Nothing rings for a habit before the user has begun the day.
            if (s.wakeGate && !dayStarted) continue
            val due = AlarmTimes.habitInstants(cfg, today, clock) { DayStart.habitMinute(s, today, it) }
                .lastOrNull { it <= now } ?: continue
            // A newer reminder time replaces an older pending one (fresh counts, rings again).
            if (tracked[OwnerKind.HABIT to h.id]?.dueAt == due) continue
            if (habitDone(h, today) || !quotaOpen(h, today) || answeredByCount(h, due, today, s)) continue
            // A check-in after this reminder answered it; the next reminder time re-triggers.
            if (checkIns.forHabitDay(h.id, today.toEpochDay()).any { it.at >= due }) continue
            nag.onDue(OwnerKind.HABIT, h.id, due)
        }
    }

    /**
     * False for an "N times a week" habit whose weekly quota was already met on the days before [day]: it is not due
     * (the Today list hides it), so it must not remind or nag either.
     */
    private suspend fun quotaOpen(h: HabitEntity, day: java.time.LocalDate): Boolean {
        if (h.scheduleKind != ScheduleKind.TIMES_PER_WEEK) return true
        val mon = HabitSchedule.weekStart(day)
        val before = if (mon == day) 0 else checkIns.forHabitBetween(h.id, mon.toEpochDay(), day.toEpochDay() - 1)
            .groupBy { it.epochDay }.count { (_, cs) -> HabitProgress.isComplete(h, cs) }
        return HabitSchedule.isDueOn(h, day, before)
    }

    /**
     * A counted habit with several reminders a day: reminder number k is answered once k check-ins exist today, even if
     * they were made before it rang. Quantity habits are answered only by reaching their target.
     */
    private suspend fun answeredByCount(h: HabitEntity, dueAt: Long, day: java.time.LocalDate, s: com.earnd.app.data.Settings): Boolean {
        if (HabitProgress.isQuantity(h)) return false
        val cfg = configs.get(OwnerKind.HABIT, h.id) ?: return false
        val k = AlarmTimes.habitInstants(cfg, day, clock) { DayStart.habitMinute(s, day, it) }.count { it <= dueAt }
        return k > 0 && checkIns.forHabitDay(h.id, day.toEpochDay()).size >= k
    }

    private suspend fun habitDone(h: HabitEntity, day: java.time.LocalDate): Boolean =
        HabitProgress.isComplete(h, checkIns.forHabitDay(h.id, day.toEpochDay()))

    private fun alarmManager() = context.getSystemService(AlarmManager::class.java)

    private fun fireIntent(uri: Uri) =
        Intent(context, AlarmReceiver::class.java).setAction(AlarmKeys.ACTION_FIRE).setData(uri)

    private suspend fun cancelArmed() {
        val previous = settings.rawGet(KEY_ARMED).orEmpty().lines().filter { it.isNotBlank() }
        for (uri in previous) {
            val pi = PendingIntent.getBroadcast(context, 0, fireIntent(Uri.parse(uri)),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE) ?: continue
            alarmManager().cancel(pi)
            pi.cancel()
        }
    }

    private fun arm(p: PlannedAlarm): String {
        val uri = AlarmKeys.uri(p.ownerKind, p.ownerId, p.slot)
        val intent = fireIntent(uri).putOwner(p.ownerKind, p.ownerId)
            .putExtra(AlarmKeys.EXTRA_SLOT, p.slot).putExtra(AlarmKeys.EXTRA_AT, p.at)
        val pi = PendingIntent.getBroadcast(context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val am = alarmManager()
        try {
            when {
                // setAlarmClock needs no exact-alarm permission, so FULL_SCREEN wins over that check.
                p.style == AlarmStyle.FULL_SCREEN ->
                    am.setAlarmClock(AlarmManager.AlarmClockInfo(p.at, openAppIntent()), pi)
                !AlarmPermissions.canScheduleExact(context) ->
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, p.at, pi)
                else -> am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, p.at, pi)
            }
        } catch (e: SecurityException) {
            // The grant can race the check above; an inexact alarm beats no alarm.
            Log.e("Earnd", "Exact alarm denied; arming inexact", e)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, p.at, pi)
        }
        return uri.toString()
    }

    private fun openAppIntent(): PendingIntent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 1, it, PendingIntent.FLAG_IMMUTABLE)
        }

    private companion object {
        const val KEY_ARMED = "alarms.armed"
    }
}
