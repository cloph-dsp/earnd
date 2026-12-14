package com.earnd.app.blocking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.earnd.app.ServiceLocator
import com.earnd.app.data.dao.SessionDao
import com.earnd.app.domain.BlockCause
import com.earnd.app.domain.HabitDay
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.RewardMode
import com.earnd.app.data.entity.SessionReason
import com.earnd.app.domain.RefuseReason
import com.earnd.app.domain.SpendResult
import com.earnd.app.domain.TaskBucket
import com.earnd.app.domain.TimeBank
import com.earnd.app.domain.WakeDay
import com.earnd.app.domain.today
import com.earnd.app.ui.common.runGuarded
import com.earnd.app.ui.habits.HabitRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One way to earn time, shown on the lock screen. */
sealed interface EarnItem {
    val minutes: Int
    /** [minutes] is what one check-in earns now (0 in "only when everything is done" mode). */
    data class Habit(val day: HabitDay, override val minutes: Int, val needsPhoto: Boolean, val needsApp: Boolean = needsPhoto) : EarnItem
    data class Task(val id: Long, val title: String, override val minutes: Int, val overdue: Boolean) : EarnItem
}

data class LockedUi(
    val balanceMinutes: Int = 0,
    /** [balanceMinutes] less a purse locked until the day begins (see [com.earnd.app.domain.TimeBank.spendableMinutes]): what a pass may actually spend. */
    val spendableMinutes: Int = 0,
    val creditMinutes: Int = 0,
    val hardMode: Boolean = false,
    val unlockCapMin: Int? = null,
    /** The wake gate is due: credit is refused, so the lock screen offers the day's start instead of a pass. */
    val wakePending: Boolean = false,
    /** Minutes kept back from expiry; a pass that needs them spends them last. */
    val reserveMinutes: Int = 0,
    /** Bedtime grace window in minutes: the lock screen's "N min to wrap up" must not hardcode 2. */
    val graceMin: Int = 0,
    /** The all-done unlock *setting*; hard-mode copy keys on it, not on the live window (the window opens at completion). */
    val allDoneUnlock: Boolean = false,
    /** Tonight's bedtime grace already taken since this window opened. */
    val graceUsed: Boolean = false,
    val items: List<EarnItem> = emptyList(),
    /** Lock-screen shows today (NO_BALANCE/BEDTIME only); information only, charges nothing. */
    val attemptsToday: Int = 0,
    /** Rolling debt new earnings repay first; 0 in DAILY or when clear. */
    val debtMinutes: Int = 0,
    /** A lock action is in flight; buttons disable so a double-tap cannot launch twice. */
    val busy: Boolean = false,
)

/** What the lock screen may offer: only minutes the bank can spend now, plus credit (the gate may still refuse it before the day begins). */
object PassOffer {
    fun available(spendableMinutes: Int, creditMinutes: Int): Int = spendableMinutes + creditMinutes
}

/** Day-keyed attempt count, process-lifetime (one shared instance in [LockedViewModel]'s companion). */
class DayAttemptCounter {
    private var day: Long = Long.MIN_VALUE
    private var count = 0

    @Synchronized fun hit(epochDay: Long): Int {
        if (epochDay != day) { day = epochDay; count = 0 }
        return ++count
    }

    @Synchronized fun current(epochDay: Long): Int = if (epochDay == day) count else 0
}

/** The lock screen is an attempt; the CONFIRM gate and a plain hard-mode/focus block are not. */
internal fun countsAttempt(cause: BlockCause): Boolean =
    cause == BlockCause.NO_BALANCE || cause == BlockCause.BEDTIME

class LockedViewModel(initialCause: BlockCause) : ViewModel() {
    private val bank = ServiceLocator.timeBank
    private val habits = ServiceLocator.habitService
    private val tasks = ServiceLocator.taskService
    private val sessions: SessionDao = ServiceLocator.db.sessionDao()

    private var cause = initialCause
    private var counted = false
    private val attemptCount = MutableStateFlow(0)

    init { countLock() }

    /** LockedActivity re-renders on a new intent; the same VM keeps one count per showing. */
    fun onCauseChanged(next: BlockCause) {
        if (next == cause) return
        cause = next
        countLock()
    }

    // One hit per lock-screen showing, lock causes only — never the CONFIRM gate.
    private fun countLock() {
        if (counted || !countsAttempt(cause)) return
        counted = true
        attemptCount.value = attempts.hit(ServiceLocator.clock.today().toEpochDay())
    }

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _busy = MutableStateFlow(false)

    /** One lock action at a time: a re-entry while busy returns immediately. */
    private fun launchBusy(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try { block() } finally { _busy.value = false }
        }
    }

    /** Emits true once leisure apps are open again (session started or unlock reward). */
    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    private val taskItems = combine(
        tasks.observeBucket(TaskBucket.OVERDUE), tasks.observeBucket(TaskBucket.TODAY),
    ) { overdue, today ->
        (overdue.map { it to true } + today.map { it to false })
            .filter { (t, _) -> t.parentId == null && (t.rewardMinutes ?: 0) > 0 }
            .map { (t, late) -> EarnItem.Task(t.id, t.title, t.rewardMinutes ?: 0, late) }
    }

    private val habitItems = combine(habits.observeToday(), ServiceLocator.settings.settings) { days, s ->
        days.filter { !it.complete }.map { d ->
            EarnItem.Habit(d, HabitRules.nextRewardOfDay(d, s, days), habits.photoRequired(d.habit, s), habits.checkInKind(d.habit, s) != com.earnd.app.domain.HabitService.CheckInKind.TAP)
        }.filter { it.minutes > 0 || s.rewardMode == RewardMode.ALL_DONE }
    }

    val ui: StateFlow<LockedUi> = combine(
        bank.observeBalance(), ServiceLocator.settings.settings, habitItems, taskItems, attemptCount,
    ) { bal, s, h, t, tries ->
        val clock = ServiceLocator.clock
        val today = clock.today().toEpochDay()
        val pending = s.wakeGate && !s.onVacation(today) && !s.onOffDay(today) && !WakeDay.started(s, clock)
        val bedStart = TimeBank.bedtimeWindow(s)?.startOf(clock.now(), clock.zone())
        val graceUsed = bedStart != null &&
            (sessions.lastWithReason(SessionReason.BEDTIME_GRACE)?.startedAt ?: Long.MIN_VALUE) >= bedStart
        LockedUi(
            balanceMinutes = bal.minutes, spendableMinutes = bal.spendable, creditMinutes = bal.credit, hardMode = s.hardMode,
            unlockCapMin = s.unlockCapMin, wakePending = pending, reserveMinutes = bal.reserve, items = h + t,
            graceMin = s.bedtimeGraceMin, allDoneUnlock = s.allDoneUnlock, graceUsed = graceUsed,
            attemptsToday = tries,
            debtMinutes = if (s.resetPeriod == ResetPeriod.ROLLING) bal.debt else 0,
        )
    }
        .combine(_busy) { ui, busy -> ui.copy(busy = busy) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LockedUi())

    // RefuseReason.OTHER deliberately has no dedicated string; LockedScreen.refuseText maps it (like any unknown reason) to the generic try-again text.
    fun startDay() = launchBusy {
        runGuarded({ ServiceLocator.settings.update { WakeDay.start(it, ServiceLocator.clock) } }, onError = { _message.value = RefuseReason.OTHER })
    }

    fun checkIn(habitId: Long) = launchBusy {
        runGuarded({
            clearMessage()
            habits.checkIn(habitId)
            tryAllDone()
        }, onError = { _message.value = RefuseReason.OTHER })
    }

    fun completeTask(taskId: Long) = launchBusy {
        runGuarded({
            clearMessage()
            tasks.complete(taskId)
        }, onError = { _message.value = RefuseReason.OTHER })
    }

    fun startSession(minutes: Int) = launchBusy {
        runGuarded({
            clearMessage()
            handle(bank.open(minutes))
        }, onError = { _message.value = RefuseReason.OTHER })
    }

    fun startGrace() = launchBusy {
        runGuarded({
            clearMessage()
            handle(bank.startBedtimeGrace())
        }, onError = { _message.value = RefuseReason.OTHER })
    }

    fun clearMessage() { _message.value = null }

    /** After a check-in, everything for today may be done: honour the all-done reward, over its bounded window. */
    private suspend fun tryAllDone() {
        val s = ServiceLocator.settings.current()
        if (cause != BlockCause.NO_BALANCE || !s.allDoneUnlock) return
        val today = ServiceLocator.clock.today()
        // A closed window has no completion instant to open from; the bank refuses a null since too.
        handle(bank.startAllDoneUnlock(habits.allDoneSince(today)))
    }

    private fun handle(r: SpendResult) {
        when (r) {
            is SpendResult.Started -> _unlocked.value = true
            is SpendResult.Refused -> _message.value = r.reason
        }
    }

    companion object {
        /** Sessions the lock screen offers, filtered to what the balance allows. */
        val SESSION_CHOICES = listOf(5, 10, 15, 30, 60)

        /** Shared for the process lifetime: each new lock-screen VM adds one hit. */
        val attempts = DayAttemptCounter()
    }
}
