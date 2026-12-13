package com.earnd.app.focus

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.earnd.app.R
import com.earnd.app.alarms.AlarmPermissions
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.FocusDao
import com.earnd.app.data.dao.HabitDao
import com.earnd.app.data.dao.TaskDao
import com.earnd.app.data.entity.FocusSessionEntity
import com.earnd.app.data.entity.FocusState
import com.earnd.app.domain.ChangeBus
import com.earnd.app.domain.ChangeKind
import com.earnd.app.domain.Clock
import com.earnd.app.domain.FocusOption
import com.earnd.app.domain.HabitService
import com.earnd.app.domain.TaskService
import com.earnd.app.domain.TimedHabit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface FocusStart {
    data class Started(val session: FocusSessionEntity) : FocusStart
    data class Busy(val habitId: Long, val taskId: Long? = null) : FocusStart
    /** Several durations are offered: ask which one, then call start again with its minutes. */
    data class Choose(val habitId: Long, val options: List<FocusOption>) : FocusStart
    data object NotTimed : FocusStart
}

/** Outcome of finishing a stopwatch session: [earned] is null when it was too short to count. */
data class StopwatchResult(val minutes: Int, val earned: Int?, val bonus: Int)

enum class FocusOutcomeKind { PAID, FAILED, TOO_SHORT }

/** Honest receipt of a finished session, held in memory (the manager outlives rotation). */
data class FocusOutcome(
    val startedAt: Long, val kind: FocusOutcomeKind,
    val earned: Int = 0, val bonus: Int = 0, val dayBonus: Int = 0,
)

/**
 * Runs timed focus habits. The session lives in Room, so the timer survives process death:
 * an exact alarm fires at the end ([FocusReceiver]) and [restore] re-arms after boot or restart.
 * Completing credits one ordinary check-in through [HabitService]; cancelling credits nothing.
 * Stopwatch sessions count up with no alarm and are credited by [finishStopwatch].
 */
class FocusManager(
    private val context: Context?,
    private val dao: FocusDao,
    private val habitDao: HabitDao,
    private val habits: HabitService,
    private val clock: Clock,
    private val bus: ChangeBus,
    private val settings: SettingsRepository,
    private val taskDao: TaskDao,
    private val tasks: TaskService,
    private val failureLog: (String, Throwable) -> Unit = { msg, e -> runCatching { Log.e("Earnd", msg, e) } },
    /** Monotonic clock paired with wall [FocusSessionEntity.startedAt] at start; injectable so JVM tests can fake elapsed time. */
    private val elapsedNow: () -> Long = { SystemClock.elapsedRealtime() },
) {
    // Serialises every mutator: a start's check-then-put must not race another start (manager mutex is outer, Tx/settings inside).
    private val mutex = Mutex()
    // In-memory monotonic start of the live session: pair present ⟹ same boot (a reboot kills this
    // field), so no elapsed-base-reset hazard. Absent after process death → wall endAt fallback,
    // exactly as before (a forward jump spanning death still credits; the v17 lane owns that residue).
    private var startedPair: Pair<Long, Long>? = null // (session startedAt, elapsedRealtime at start)

    private val _outcome = MutableStateFlow<FocusOutcome?>(null)
    val outcome: StateFlow<FocusOutcome?> = _outcome.asStateFlow()

    private fun livePair(s: FocusSessionEntity): Long? {
        val p = startedPair ?: return null
        if (p.first != s.startedAt) { startedPair = null; return null }
        return p.second
    }

    fun observe(): Flow<FocusSessionEntity?> = dao.observe()

    suspend fun running(): FocusSessionEntity? = dao.get()?.takeIf { it.state == FocusState.ACTIVE }

    /** Starts [habitId]'s session; [minutes] picks a duration option (required when several are offered). */
    suspend fun start(habitId: Long, minutes: Int? = null): FocusStart =
        mutex.withLock { startLocked(habitId, minutes) }

    private suspend fun startLocked(habitId: Long, minutes: Int? = null): FocusStart {
        completeIfDueLocked()
        running()?.let { return FocusStart.Busy(it.habitId, it.taskId) }
        val h = habitDao.get(habitId)?.takeIf { !it.archived } ?: return FocusStart.NotTimed
        val s = if (h.stopwatch) {
            FocusSessionEntity(habitId = habitId, startedAt = clock.now(), durationMs = 0, stopwatch = true)
        } else {
            val opts = TimedHabit.options(h, settings.current())
            val opt = when {
                opts.isEmpty() -> return FocusStart.NotTimed
                minutes != null -> opts.firstOrNull { it.minutes == minutes } ?: return FocusStart.NotTimed
                opts.size > 1 -> return FocusStart.Choose(habitId, opts)
                else -> opts.single()
            }
            FocusSessionEntity(habitId = habitId, startedAt = clock.now(), durationMs = opt.minutes * 60_000L, rewardMinutes = opt.reward)
        }
        dao.put(s)
        startedPair = s.startedAt to elapsedNow()
        _outcome.value = null
        if (!s.stopwatch) armAlarm(FocusMath.endAt(s))
        context?.let { FocusNotifier.showOngoing(it, s, h.name) }
        bus.emit(ChangeKind.FOCUS)
        return FocusStart.Started(s)
    }

    /** Starts a fixed countdown on [taskId]; finishes pay at most one minute per focused minute, without completing it. */
    suspend fun startTask(taskId: Long, minutes: Int): FocusStart =
        mutex.withLock { startTaskLocked(taskId, minutes) }

    private suspend fun startTaskLocked(taskId: Long, minutes: Int): FocusStart {
        completeIfDueLocked()
        running()?.let { return FocusStart.Busy(it.habitId, it.taskId) }
        val t = taskDao.get(taskId) ?: return FocusStart.NotTimed
        if (t.completedAt != null) return FocusStart.NotTimed
        // Task-owned session row: habitId=0 sentinel (habit ids start at 1).
        val s = FocusSessionEntity(
            habitId = 0,
            taskId = taskId,
            startedAt = clock.now(),
            durationMs = minutes * 60_000L,
            // A short timer must not pay a task's whole reward: 1 focused minute buys 1 minute.
            rewardMinutes = minOf(t.rewardMinutes ?: 0, minutes).coerceAtLeast(0),
        )
        dao.put(s)
        startedPair = s.startedAt to elapsedNow()
        _outcome.value = null
        armAlarm(FocusMath.endAt(s))
        context?.let { FocusNotifier.showOngoing(it, s, t.title) }
        bus.emit(ChangeKind.FOCUS)
        return FocusStart.Started(s)
    }
    /** Discards the running session: no check-in, no minutes. */
    suspend fun cancel(): Boolean = mutex.withLock { cancelLocked() }

    private suspend fun cancelLocked(): Boolean {
        val s = running() ?: return false
        if (dao.finish(s.startedAt, FocusState.CANCELLED) == 0) return false
        startedPair = null
        _outcome.value = null
        cancelAlarm()
        context?.let { FocusNotifier.clearOngoing(it) }
        bus.emit(ChangeKind.FOCUS)
        return true
    }

    /**
     * Credits the session if its time is up. Safe to call from several places; only one wins.
     *
     * The habit is paid even if it was archived while the timer ran: the time was spent, the habit
     * list already hides archived rows ([HabitDao.active]), and the check-in stays undoable from
     * the ledger. Known residual: a DB failure or cancellation between the DONE claim and the pay
     * below still drops the minutes (no retry, because [running] ignores DONE) — accepted; paying
     * before claiming would need a claim state to avoid a double payment.
     */
    suspend fun completeIfDue(): Boolean = mutex.withLock { completeIfDueLocked() }

    private suspend fun completeIfDueLocked(): Boolean {
        val s = running() ?: return false
        if (!FocusMath.isDue(s, clock.now())) return false
        val pair = livePair(s)
        if (pair != null && elapsedNow() - pair < s.durationMs) return false
        if (dao.finish(s.startedAt, FocusState.DONE) == 0) return false
        startedPair = null
        cancelAlarm()
        context?.let { FocusNotifier.clearOngoing(it) }
        val minutes = (s.durationMs / 60_000L).toInt()
        val ctx = context
        // DONE is already claimed; a failed save must not be reported as a check-in.
        val ok = if (s.taskId != null) {
            val t = taskDao.get(s.taskId)
            val reward = s.rewardMinutes ?: t?.rewardMinutes?.coerceAtLeast(0) ?: 0
            val name = t?.title ?: ctx?.getString(R.string.focus_fallback_name) ?: ""
            val paid = runCatching { tasks.focusEarn(s.taskId, reward) }.onFailure { failureLog("Focus pay failed", it) }.getOrNull()
            if (paid != null) {
                _outcome.value = FocusOutcome(s.startedAt, FocusOutcomeKind.PAID, earned = paid)
                ctx?.let { FocusNotifier.showDone(it, name, minutes, paid.takeIf { p -> p > 0 }, 0) }
            } else {
                _outcome.value = FocusOutcome(s.startedAt, FocusOutcomeKind.FAILED)
                ctx?.let { FocusNotifier.showFailed(it, name, minutes) }
            }
            paid != null
        } else {
            val h = habitDao.get(s.habitId)
            val name = h?.name ?: ctx?.getString(R.string.focus_fallback_name) ?: ""
            val r = if (h != null) runCatching { habits.checkInWithBonus(h.id, rewardOverride = s.rewardMinutes) }.onFailure { failureLog("Focus pay failed", it) }.getOrNull() else null
            if (r != null) {
                _outcome.value = FocusOutcome(s.startedAt, FocusOutcomeKind.PAID, r.checkIn.minutesEarned, r.bonus, r.dayBonus)
                val bonusTot = r.bonus + r.dayBonus
                val earnedArg = if (r.checkIn.minutesEarned == 0 && bonusTot == 0) null else r.checkIn.minutesEarned
                ctx?.let { FocusNotifier.showDone(it, name, minutes, earnedArg, bonusTot) }
            } else {
                _outcome.value = FocusOutcome(s.startedAt, FocusOutcomeKind.FAILED)
                ctx?.let { FocusNotifier.showFailed(it, name, minutes) }
            }
            r != null
        }
        if (ok) ctx?.let { FocusChime.play(it) }
        bus.emit(ChangeKind.FOCUS)
        return ok
    }

    /** Ends the running stopwatch session (no penalty) and credits it if it reached the minimum. */
    suspend fun finishStopwatch(): StopwatchResult? = mutex.withLock { finishStopwatchLocked() }

    private suspend fun finishStopwatchLocked(): StopwatchResult? {
        val s = running()?.takeIf { it.stopwatch } ?: return null
        val wallElapsed = (clock.now() - s.startedAt).coerceAtLeast(0L)
        val pair = livePair(s)
        val elapsed = if (pair != null) minOf(wallElapsed, (elapsedNow() - pair).coerceAtLeast(0L)) else wallElapsed
        if (dao.finishStopwatch(s.startedAt, elapsed) == 0) return null
        startedPair = null
        context?.let { FocusNotifier.clearOngoing(it) }
        val h = habitDao.get(s.habitId)
        val reward = h?.let { TimedHabit.stopwatchReward(it, elapsed) }
        val r = if (h != null && reward != null) runCatching { habits.checkInWithBonus(h.id, rewardOverride = reward) }.onFailure { failureLog("Focus pay failed", it) }.getOrNull() else null
        val minutes = (elapsed / 60_000L).toInt()
        val ctx = context
        val tooShort = h != null && reward == null
        if (r != null) {
            _outcome.value = FocusOutcome(s.startedAt, FocusOutcomeKind.PAID, r.checkIn.minutesEarned, r.bonus, r.dayBonus)
            val bonusTot = r.bonus + r.dayBonus
            val earnedArg = if (r.checkIn.minutesEarned == 0 && bonusTot == 0) null else r.checkIn.minutesEarned
            ctx?.let { FocusNotifier.showDone(it, h?.name ?: it.getString(R.string.focus_fallback_name), minutes, earnedArg, bonusTot) }
        } else if (tooShort) {
            // The screen is present (finish only fires from its button) and shows the reason;
            // a failure notification here would lie about a save that was never attempted.
            _outcome.value = FocusOutcome(s.startedAt, FocusOutcomeKind.TOO_SHORT)
        } else {
            _outcome.value = FocusOutcome(s.startedAt, FocusOutcomeKind.FAILED)
            ctx?.let { FocusNotifier.showFailed(it, h?.name ?: it.getString(R.string.focus_fallback_name), minutes) }
        }
        bus.emit(ChangeKind.FOCUS)
        return StopwatchResult(minutes, r?.checkIn?.minutesEarned, r?.bonus ?: 0)
    }

    /** After boot, app update or process start: finish an overdue session or re-arm its alarm and notification. */
    suspend fun restore() = mutex.withLock { restoreLocked() }

    private suspend fun restoreLocked() {
        if (completeIfDueLocked()) return
        val s = running() ?: return
        if (!s.stopwatch) armAlarm(FocusMath.rearmAt(s, clock.now(), livePair(s), elapsedNow()))
        val fallback = context?.getString(R.string.focus_fallback_name) ?: ""
        val name = if (s.taskId != null) taskDao.get(s.taskId)?.title ?: fallback
        else habitDao.get(s.habitId)?.name ?: fallback
        context?.let { FocusNotifier.showOngoing(it, s, name) }
    }

    private fun alarmIntent(): PendingIntent = PendingIntent.getBroadcast(
        context, REQ_END, Intent(context, FocusReceiver::class.java).setAction(FocusReceiver.ACTION_END),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun armAlarm(at: Long) {
        val ctx = context ?: return
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = alarmIntent()
        try {
            if (AlarmPermissions.canScheduleExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: Exception) {
            // Exact grant can race the check above: retry once inexact (needs no exact grant).
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
                .onFailure { failureLog("Focus alarm arm failed", it) }
        }
    }

    private fun cancelAlarm() {
        val ctx = context ?: return
        ctx.getSystemService(AlarmManager::class.java).cancel(alarmIntent())
    }

    private companion object { const val REQ_END = 4200 }
}
