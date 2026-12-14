package com.earnd.app.alarms

import android.content.Context
import android.util.Log
import com.earnd.app.ServiceLocator
import com.earnd.app.data.entity.AlarmStyle
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.domain.DailyWindow
import com.earnd.app.domain.HabitProgress
import com.earnd.app.domain.localDate
import com.earnd.app.domain.today
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What happens when alarms fire or the user acts on them. Shared by receivers, worker and activity. */
class AlarmActions(private val context: Context) {
    private val db get() = ServiceLocator.db
    private val nag get() = ServiceLocator.nagEngine
    private val clock get() = ServiceLocator.clock
    @Volatile private var lastEventPassAt = 0L

    /** An item's due time arrived. */
    suspend fun onDue(kind: OwnerKind, id: Long) {
        // Reconcile marks it pending if it is still open. If it fails, ring anyway: a late alarm beats a silent one.
        // A nag needs no gate of its own here: rearmAll() reconciles first and returns when the state is gone,
        // and a deleted config makes styleOf NOTIFICATION, so the fallback cannot full-screen ring.
        val reconciled = runCatching { AlarmsModule.planner.rearmAll() }
            .onFailure { android.util.Log.e("Earnd", "Re-arm before ringing failed", it) }.isSuccess
        if (reconciled && db.nagStateDao().get(kind, id) == null) return
        val style = styleOf(kind, id)
        if (style == AlarmStyle.FULL_SCREEN) Ringing.show(context, kind, id)
        AlarmsModule.notifier.refresh(alert = style != AlarmStyle.SILENT && !inQuiet(), quiet = inQuiet())
    }

    /** A reminder ahead of the due time. */
    suspend fun onUpcoming(kind: OwnerKind, id: Long, dueAt: Long) {
        val label = labelOf(kind, id)
        if (label.isNotBlank()) {
            UpcomingNotifier.show(context, kind, id, label, dueAt,
                silent = styleOf(kind, id) == AlarmStyle.SILENT || offDay(), needsApp = needsApp(kind, id),
                nagCount = db.nagStateDao().get(kind, id)?.nagCount ?: 0)
        }
        AlarmsModule.planner.rearmAll()
        nagPass(NagTrigger.DUE_NEAR)
    }

    /** Nag alarm or a contextual event: bump due items, refresh the notification; only a timer may ring full-screen. */
    suspend fun nagPass(trigger: NagTrigger = NagTrigger.TIMER) = passLock.withLock {
        val now = clock.now()
        // Events can arrive several times a second; a full pass is expensive and may churn ChangeBus. Timers always pass.
        if (trigger != NagTrigger.TIMER) {
            if (now - lastEventPassAt < 30_000L) return@withLock
            lastEventPassAt = now
        }
        housekeeping()
        // Reconcile first: anything finished elsewhere must not be bumped (and rung) one last time.
        runCatching { AlarmsModule.planner.rearmAll() }.onFailure { Log.e("Earnd", "nagPass rearmAll failed", it) }
        // Cold start: this pass may run before the guard binds, so read the real screen/call state
        // (Guard.env() pattern) instead of deciding on the NagAmbient defaults.
        val interactiveNow = context.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
        @Suppress("DEPRECATION")
        val callState = runCatching { context.getSystemService(android.telephony.TelephonyManager::class.java)?.callState }.getOrNull()
        val audioMode = runCatching { context.getSystemService(android.media.AudioManager::class.java)?.mode }.getOrNull()
        nag.ambient = nag.ambient.refreshedFromEnv(
            interactiveNow, com.earnd.app.domain.CountRules.inCall(callState, audioMode),
        ).copy(
            trigger = trigger,
            focusRunning = runCatching { com.earnd.app.focus.FocusMath.isRunning(db.focusDao().get(), now) }.getOrDefault(false),
            // Same figure blocking uses: a locked reserve is not spendable minutes (M5).
            balanceZero = runCatching { ServiceLocator.timeBank.balance(now).spendable <= 0 }.getOrDefault(false),
        )
        val before = db.nagStateDao().all().associate { (it.ownerKind to it.ownerId) to it.nagCount }
        nag.onFired(now, trigger)
        val bumped = db.nagStateDao().all().filter { it.nagCount > (before[it.ownerKind to it.ownerId] ?: 0) }
        AlarmsModule.planner.rearmAll()
        val styles = bumped.map { styleOf(it.ownerKind, it.ownerId) }
        if (trigger == NagTrigger.TIMER) {
            bumped.zip(styles).firstOrNull { it.second == AlarmStyle.FULL_SCREEN }?.let { (s, _) ->
                Ringing.show(context, s.ownerKind, s.ownerId)
            }
        }
        val alert = styles.any { it != AlarmStyle.SILENT } && !inQuiet()
        AlarmsModule.notifier.refresh(alert = alert, quiet = inQuiet())
    }

    /** UI-independent upkeep: period reset and recurring roll-forward, before nags and widgets refresh. */
    suspend fun housekeeping() {
        runCatching { ServiceLocator.timeBank.resetIfPeriodRolled() }.onFailure { Log.e("Earnd", "resetIfPeriodRolled failed", it) }
        runCatching { ServiceLocator.taskService.rollForward(clock.today()) }.onFailure { Log.e("Earnd", "rollForward failed", it) }
        runCatching { com.earnd.app.blocking.GuardWatch.check(context) }.onFailure { Log.e("Earnd", "GuardWatch.check failed", it) }
    }

    /** True when "Done" for this item must go through the app (photo, focus timer or amount) instead of a plain tap. */
    suspend fun needsApp(kind: OwnerKind, id: Long): Boolean {
        if (kind != OwnerKind.HABIT) return false
        val h = runCatching { db.habitDao().get(id) }.getOrNull() ?: return false
        val s = runCatching { ServiceLocator.settings.current() }.getOrNull() ?: return false
        return ServiceLocator.habitService.checkInKind(h, s) != com.earnd.app.domain.HabitService.CheckInKind.TAP
    }

    /**
     * "Done" from the notification or the ringing screen. Completes only what a plain tap can complete: a habit that
     * needs a photo, a focus session or an amount returns false (the caller opens the app) and keeps nagging, and a
     * failed save keeps nagging too instead of looking done.
     */
    /** Serialised process-wide (companion [doneLock]): receiver and activity cannot double-complete. [doneWithAmount] is not locked. */
    suspend fun done(kind: OwnerKind, id: Long): Boolean = doneLock.withLock { doneLocked(kind, id) }

    private suspend fun doneLocked(kind: OwnerKind, id: Long): Boolean {
        // An item that no longer exists (or is already done) is resolved without a save, as before.
        val gone = runCatching {
            when (kind) {
                OwnerKind.HABIT -> db.habitDao().get(id).let { it == null || it.archived }
                OwnerKind.TASK -> ServiceLocator.taskService.get(id).let { it == null || it.completedAt != null }
            }
        }.getOrDefault(false)
        if (kind == OwnerKind.HABIT) {
            val summary = runCatching { ServiceLocator.habitService.daySummary(clock.today()) }.getOrNull()
            if (summary != null) {
                val entry = summary.firstOrNull { it.habit.id == id }
                if (!HabitProgress.tapAllowed(entry, false)) return finishDone(kind, id)
            }
        }
        if (!gone && needsApp(kind, id)) return refreshed(false)
        val saved = gone || runCatching {
            when (kind) {
                OwnerKind.TASK -> ServiceLocator.taskService.complete(id)
                OwnerKind.HABIT -> ServiceLocator.habitService.checkIn(id)
            }
        }.isSuccess
        if (!saved) return refreshed(false)
        return finishDone(kind, id)
    }

    /**
     * "Done" for a habit that asks for a number: an amount in its unit, or the minutes spent for a timed one (the
     * reward follows the minutes, as a focus session would). Returns false when the save failed.
     */
    suspend fun doneWithAmount(id: Long, amount: Double): Boolean {
        val h = runCatching { db.habitDao().get(id) }.getOrNull()?.takeIf { !it.archived } ?: return false
        val s = runCatching { ServiceLocator.settings.current() }.getOrNull() ?: return false
        val saved = runCatching {
            if (com.earnd.app.domain.TimedHabit.isTimed(h)) {
                val min = amount.toInt().coerceIn(1, 1440)
                val reward = if (h.stopwatch) com.earnd.app.domain.TimedHabit.stopwatchReward(h, min * 60_000L) ?: 0
                else com.earnd.app.domain.TimedHabit.linearReward(h, s, min)
                ServiceLocator.habitService.checkInWithBonus(id, quantity = min.toDouble(), rewardOverride = reward)
            } else ServiceLocator.habitService.checkIn(id, quantity = amount)
        }.onFailure { android.util.Log.e("Earnd", "Done with amount failed", it) }.isSuccess
        if (!saved) return refreshed(false)
        return finishDone(OwnerKind.HABIT, id)
    }

    private suspend fun finishDone(kind: OwnerKind, id: Long): Boolean {
        // Only an explicit Done after a real prompt counts as an answer. Read before resolve deletes the state.
        val state = db.nagStateDao().get(kind, id)
        if (state != null && state.nagCount > 0) NagHistory.recordResponse(clock.now())
        nag.resolve(kind, id)
        Ringing.dismiss(context, kind, id)
        UpcomingNotifier.cancel(context, kind, id)
        AlarmsModule.planner.rearmAll()
        AlarmsModule.notifier.refresh(alert = false)
        return true
    }

    /** Rebuilds the pending notification (an action may now need the app) and rearms, then returns [result]. */
    private suspend fun refreshed(result: Boolean): Boolean {
        runCatching { AlarmsModule.planner.rearmAll() }.onFailure { Log.e("Earnd", "refreshed rearmAll failed", it) }
        runCatching { AlarmsModule.notifier.refresh(alert = false) }.onFailure { Log.e("Earnd", "refreshed refresh failed", it) }
        return result
    }

    /** Stop: silence this occurrence without completing it; the next reminder time rings again. */
    suspend fun stop(kind: OwnerKind, id: Long) {
        nag.silence(kind, id)
        Ringing.dismiss(context, kind, id)
        AlarmsModule.planner.rearmAll()
        AlarmsModule.notifier.refresh(alert = false, quiet = inQuiet())
    }

    /** Snooze from the ringing screen only. Returns false when no snoozes are left. */
    suspend fun snooze(kind: OwnerKind, id: Long, minutes: Int = NagSchedule.SNOOZE_MIN): Boolean {
        val at = nag.snooze(kind, id, clock.now(), minutes) ?: return false
        Ringing.dismiss(context, kind, id)
        AlarmsModule.planner.rearmAll()
        return at > 0
    }

    suspend fun snoozesLeft(kind: OwnerKind, id: Long): Int {
        val s = db.nagStateDao().get(kind, id) ?: return 0
        return RingPolicy.snoozesLeft(db.alarmConfigDao().get(kind, id)?.snoozeMaxCount, s.snoozeCount)
    }

    suspend fun labelOf(kind: OwnerKind, id: Long): String = when (kind) {
        OwnerKind.TASK -> db.taskDao().get(id)?.title
        OwnerKind.HABIT -> db.habitDao().get(id)?.let { h -> h.reminderMessage?.takeIf { it.isNotBlank() } ?: h.name }
    }.orEmpty()

    suspend fun styleOf(kind: OwnerKind, id: Long): AlarmStyle =
        db.alarmConfigDao().get(kind, id)?.style ?: AlarmStyle.NOTIFICATION

    private suspend fun inQuiet(): Boolean {
        val s = ServiceLocator.settings.current()
        val now = clock.now()
        return DayStart.quietWindow(s, clock.localDate(now)).contains(now, clock.zone())
    }

    /** True when today is an off day: alarms vibrate instead of playing a sound. */
    private suspend fun offDay(): Boolean =
        ServiceLocator.settings.current().onOffDay(clock.today().toEpochDay())

    private companion object {
        /** Process-wide: receivers, ticker and worker may all run a pass at once. */
        val passLock = Mutex()
        /** Process-wide: a Done tap from receiver and activity at once must complete only once. */
        val doneLock = Mutex()
    }
}
