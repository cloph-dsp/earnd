package com.earnd.app.ui.home

import android.util.Log
import com.earnd.app.data.entity.ListDensity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.runtime.LaunchedEffect
import com.earnd.app.data.entity.AppRule
import com.earnd.app.data.entity.OwnerKind
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.earnd.app.domain.TaskBucket
import com.earnd.app.domain.AllDoneWindow
import com.earnd.app.domain.startOfDay
import com.earnd.app.ui.common.formatElapsed
import com.earnd.app.ui.common.formatMinuteOfDay
import androidx.compose.material3.SnackbarResult
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.earnd.app.ui.tasks.TaskRow
import com.earnd.app.ui.tasks.remainingPayable
import com.earnd.app.ui.theme.Checkbox
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.NumberStyle
import com.earnd.app.ui.theme.ProgressBar
import com.earnd.app.ui.theme.QuietButton
import com.earnd.app.ui.theme.QuietChip
import com.earnd.app.ui.theme.RowDivider
import com.earnd.app.ui.theme.Wordmark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.earnd.app.ServiceLocator
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.DaySegment
import com.earnd.app.domain.HabitDay
import com.earnd.app.domain.SpendResult
import com.earnd.app.domain.WakeDay
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.domain.TimeBank
import com.earnd.app.domain.today
import com.earnd.app.domain.localDate
import com.earnd.app.ui.common.ChoiceChips
import com.earnd.app.ui.common.SectionTitle
import com.earnd.app.ui.common.launchUi
import com.earnd.app.ui.common.rememberPuzzleGate
import com.earnd.app.focus.FocusMath
import com.earnd.app.ui.settings.SettingsChanges
import com.earnd.app.ui.habits.HabitLook
import com.earnd.app.ui.habits.HabitActions
import com.earnd.app.ui.habits.AmountDialog
import com.earnd.app.ui.habits.HabitRules
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.domain.minuteOfDay
import com.earnd.app.domain.Segments
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.earnd.app.R
import com.earnd.app.i18n.Str
import java.time.LocalDate

private val SEGMENT_ORDER = listOf(DaySegment.MORNING, DaySegment.AFTERNOON, DaySegment.EVENING, DaySegment.NONE)

/**
 * "salvage:excess" as the one-off day-bound transition leaves it (TimeBank). Null when absent or
 * unreadable, and null when nothing was kept: the notice then has nothing to say.
 */
internal fun dayBoundNotice(raw: String?): Pair<Int, Int>? {
    val parts = raw?.split(':') ?: return null
    if (parts.size != 2) return null
    val kept = parts[0].toIntOrNull() ?: return null
    val expired = parts[1].toIntOrNull() ?: return null
    return if (kept <= 0) null else kept to expired.coerceAtLeast(0)
}

/** Written once by the day-bound transition; read and deleted before it is shown. */
private const val EARN_BOUND_NOTICE_KEY = "bank.earnDayBound.notice"

@Composable
fun TodayScreen(onOpenHabit: (Long) -> Unit, onAddHabit: () -> Unit, onPhotoCheckIn: (Long) -> Unit, onOpenTask: (Long) -> Unit = {}, onOpenPermissions: () -> Unit = {}, onOpenApps: () -> Unit = {}, onOpenBank: () -> Unit = {}) {
    val sl = ServiceLocator
    val todayDay by produceState(sl.clock.today().toEpochDay()) { while (true) { value = sl.clock.today().toEpochDay(); delay(30_000) } }
    var shownDay by rememberSaveable { mutableStateOf(todayDay) }
    LaunchedEffect(todayDay) { if (shownDay != todayDay && shownDay != todayDay - 1) shownDay = todayDay }
    // Only yesterday is backfillable; any other visible day is a stale value after midnight.
    val backfillDay = if (shownDay == todayDay || shownDay != todayDay - 1) null else LocalDate.ofEpochDay(shownDay)
    val shownHabits by remember(shownDay) { sl.habitService.observeDay(LocalDate.ofEpochDay(shownDay)) }.collectAsState(initial = emptyList())
    val loadedHabits by remember { sl.habitService.observeToday() }.collectAsState(initial = null)
    val habits = loadedHabits.orEmpty()
    val checkIns by remember(shownDay) { sl.db.checkInDao().observeForDay(shownDay) }.collectAsState(initial = emptyList())
    val balance by remember { sl.timeBank.observeBalance() }.collectAsState(initial = null)
    // The session flow emits null for "no session", so a plain collect cannot tell loading from
    // closed: collect by hand and remember when the first value has landed.
    var session by remember { mutableStateOf<com.earnd.app.data.entity.UnlockSessionEntity?>(null) }
    var sessionKnown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        sl.timeBank.observeActiveSession().collect { session = it; sessionKnown = true }
    }
    // Settings load behind a null initial (SettingsScreen's pattern): the defaults above only
    // stand in until then, and the segment grouping below waits for the real values.
    val loadedSettings by remember { sl.settings.settings }.collectAsState(initial = null)
    val settingsLoaded = loadedSettings != null
    val settings = loadedSettings ?: Settings()
    val appRules by remember { sl.db.appRuleDao().observeAll() }.collectAsState(initial = null)
    // Bedtime can only block an app the user chose, so the "nothing locked" lines need that fact.
    // Null appRules is "not read yet", never "no apps chosen".
    val hasLeisureRules = appRules?.any { it.rule == AppRule.LEISURE } == true
    // Same query/window TimeBank.bagCapacity uses, so this line can never contradict the purse.
    // A ledger write is the only thing that moves the 7-day window, so it keys the read: an earn
    // or spend that leaves the net balance unchanged must still refresh this figure.
    val ledgerTick by remember { sl.db.ledgerDao().observeRecent(1) }.collectAsState(initial = emptyList())
    val earned7 by produceState<Int?>(null, todayDay, ledgerTick) {
        value = sl.db.ledgerDao().netEarnedSince(sl.clock.now() - 7L * 24 * 60 * 60 * 1000)
    }
    // The purse lot by lot, read straight from the reserve lots (read-only; the bank owns writes).
    val reserveLots by produceState<List<ReserveLotLine>>(emptyList(), todayDay, ledgerTick) {
        val now = sl.clock.now()
        value = reserveLotLines(sl.db.ledgerDao().reserveLots(now), now)
    }
    val snackbar = remember { SnackbarHostState() }
    val somethingFailed = stringResource(R.string.common_something_failed)
    val checkInFailed = stringResource(R.string.home_check_in_failed)
    val gate = rememberPuzzleGate()
    var doneOpen by rememberSaveable(shownDay) { mutableStateOf(false) }
    // Dialog targets survive rotation as ids; the entity is re-read from the visible rows.
    var askAmountId by rememberSaveable { mutableStateOf<Long?>(null) }
    var askDurationId by rememberSaveable { mutableStateOf<Long?>(null) }
    // Which pending habit "Next" features; skipping rotates the focus only — the skipped
    // habit stays in the later list and nothing is dismissed for the day.
    var nextFocusId by rememberSaveable(shownDay) { mutableStateOf<Long?>(null) }
    // Rapid taps on the same pending habit must not create two check-ins.
    var checkInFlight by remember { mutableStateOf(false) }
    val byHabit = checkIns.groupBy { it.habitId }
    val visibleIds = habits.map { it.habit.id }.toSet()
    // In yesterday mode these check-ins belong to yesterday, not to today's visible habits.
    val lastAt = if (backfillDay != null) null else checkIns.filter { it.habitId in visibleIds }.maxOfOrNull { it.at }
    val doneOf = { hd: HabitDay -> hd.complete }
    val minuteNow = sl.clock.minuteOfDay(sl.clock.now())
    val currentSeg = if (settings.segmentMode) Segments.current(minuteNow, settings) else null

    // Bonus habits earn like the rest but are not needed to close the day (the all-done reward mode counts every habit).
    val core = if (settings.rewardMode == com.earnd.app.data.entity.RewardMode.ALL_DONE) habits else habits.filterNot { it.habit.bonus }
    val shownCore = if (settings.rewardMode == com.earnd.app.data.entity.RewardMode.ALL_DONE) shownHabits else shownHabits.filterNot { it.habit.bonus }
    val allDone = core.isNotEmpty() && core.all(doneOf)
    // The card's "window closed" state shares the screen's 15 s tick, so the ticker sits above it.
    var nowMs by remember { mutableStateOf(sl.clock.now()) }
    val clock = formatMinuteOfDay(sl.clock.minuteOfDay(nowMs))
    LaunchedEffect(Unit) { while (true) { nowMs = sl.clock.now(); delay(15_000) } }
    // The instant the day closed (pinned by the completing check-in); the unlock is only offered
    // while the bought window is open. Same inputs as BlockPolicy. Null also means "not read
    // yet", so the known flag rides along: on an all-done day the spend row waits for it.
    var allDoneSince by remember(todayDay, allDone, lastAt) { mutableStateOf<Long?>(null) }
    var allDoneSinceKnown by remember(todayDay, allDone, lastAt) { mutableStateOf(false) }
    LaunchedEffect(todayDay, allDone, lastAt) {
        allDoneSince = sl.habitService.allDoneSince(sl.clock.today())
        allDoneSinceKnown = true
    }
    val windowOpen = AllDoneWindow.open(
        allDoneSince, nowMs, AllDoneWindow.capFor(settings), sl.clock.startOfDay(LocalDate.ofEpochDay(todayDay + 1)),
    )
    // The habits whose completion closes the day, with their check-ins: the ALL_DONE lump preview.
    val corePairs = shownCore.map { it.habit to byHabit[it.habit.id].orEmpty() }
    val inBedtime = TimeBank.bedtimeWindow(settings)?.contains(sl.clock.now(), sl.clock.zone()) == true

    val nags by remember { sl.db.nagStateDao().observeAll() }.collectAsState(initial = emptyList())
    val ignored = nags.filter { it.ownerKind == OwnerKind.HABIT }.associate { it.ownerId to it.nagCount }
    val overdue by remember { sl.taskService.observeBucket(TaskBucket.OVERDUE) }.collectAsState(initial = emptyList())
    val dueToday by remember { sl.taskService.observeBucket(TaskBucket.TODAY) }.collectAsState(initial = emptyList())
    val tasksToday = if (backfillDay != null) emptyList() else overdue + dueToday
    val subCounts by remember { sl.taskService.observeSubCounts() }.collectAsState(initial = emptyList())
    val subById = subCounts.associateBy { it.id }
    val focusOutcome by remember { sl.focus.outcome }.collectAsState(initial = null)
    val focusSession by remember { sl.focus.observe() }.collectAsState(initial = null)
    val focusRunning = FocusMath.isRunning(focusSession, sl.clock.now())
    val todayTaskIds = tasksToday.map { it.id }
    // Null until the ledger answers: null suppresses figures instead of flashing the gross reward.
    val todayNets by produceState<Map<Long, Int>?>(null, todayTaskIds, session, focusOutcome) {
        runCatching { sl.timeBank.netAllForTasks(todayTaskIds) }
            .onSuccess { value = it }
            .onFailure {
                if (it is CancellationException) throw it
                Log.e("Earnd", "Task nets load failed", it)
                value = null
                snackbar.showSnackbar(somethingFailed)
            }
    }
    // What today can still pay: today's habits at their next tap plus the pending tasks'
    // remaining payable. Null while the task nets load or in backfill, so no line shows then.
    val shownPairs = shownHabits.map { it.habit to byHabit[it.habit.id].orEmpty() }
    val stillEarnable = HabitRules.stillEarnableToday(
        shownPairs, settings,
        taskRemainingPayable = todayNets?.let { nets -> tasksToday.filter { it.completedAt == null }.map { remainingPayable(it.rewardMinutes, nets[it.id] ?: 0) } },
        backfill = backfillDay != null,
    )
    // "Check in a habit or finish a task" is only true while one of them is left to do.
    // Backfill mode edits the past; the card's promise is about today, so it reads today's habits.
    val hasPendingWork = habits.any { !doneOf(it) } || tasksToday.any { it.completedAt == null }

    val bank = BankState(balance?.minutes ?: 0, session, settings.hardMode, allDone = allDone, allDoneUnlock = settings.allDoneUnlock, unlockCapMin = settings.unlockCapMin,
        loading = balance == null || !sessionKnown, nextExpiryAt = balance?.nextExpiryAt, debtMin = balance?.debt ?: 0,
        windowKnown = sessionKnown && (!allDone || allDoneSinceKnown),
        debtDormant = settings.resetPeriod != ResetPeriod.ROLLING, creditMin = balance?.credit ?: 0,
        passes = settings.passes,
        reserveMin = balance?.reserve ?: 0,
        reserveLots = reserveLots,
        earned7 = earned7,
        minutesExpiringNext = balance?.minutesExpiringNext ?: 0, windowOpen = windowOpen,
        hasPendingWork = hasPendingWork, spendableMin = balance?.spendable ?: 0)

    val context = androidx.compose.ui.platform.LocalContext.current
    val haptic = LocalHapticFeedback.current
    // The one-off day-bound transition keeps what the purse can hold from an old week and says how
    // much: read and delete in the same pass, so it is shown once and never again on a later launch.
    LaunchedEffect(Unit) {
        val raw = sl.settings.rawGet(EARN_BOUND_NOTICE_KEY) ?: return@LaunchedEffect
        sl.settings.rawDelete(EARN_BOUND_NOTICE_KEY)
        dayBoundNotice(raw)?.let { (kept, expired) ->
            try { snackbar.showSnackbar(context.getString(R.string.home_bank_carry_notice, kept, expired)) }
            catch (e: CancellationException) { throw e }
            catch (e: Throwable) { Log.e("Earnd", "Carry notice failed", e) }
        }
    }
    // Every successful check-in announces what it actually paid. A tap that paid 0 still says
    // "Checked in." — the tick may be scrolled away, and silence reads as a failed tap. A habit
    // cue takes precedence, and it is never doubled with the plain confirmation.
    val announce: suspend (com.earnd.app.domain.CheckInResult, String?) -> Unit = { r, cue ->
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val paid = r.checkIn.minutesEarned + r.bonus + r.dayBonus
        val msg = when {
            paid > 0 -> cue?.takeIf { it.isNotBlank() }?.let { context.getString(R.string.home_earned_cued, paid, it) }
                ?: context.getString(R.string.home_earned_banked, paid)
            else -> cue?.takeIf { it.isNotBlank() } ?: context.getString(R.string.home_checked_in)
        }
        if (msg != null) try { snackbar.showSnackbar(msg) }
            catch (e: CancellationException) { throw e }
            catch (e: Throwable) { Log.e("Earnd", "Check-in announce failed", e) }
    }
    val doCheck: (HabitDay) -> Unit = { hd ->
        val h = hd.habit
        val durations = com.earnd.app.domain.TimedHabit.options(h, settings)
        when {
            // A tick records what was done; only the Start button runs the timer.
            durations.size > 1 || h.stopwatch -> askDurationId = h.id
            HabitRules.needsPhoto(h, settings) -> {
                // A photo belongs to the moment it was taken, so it cannot be backfilled.
                if (backfillDay != null) launchUi { snackbar.showSnackbar(context.getString(R.string.home_backfill_photo_unavailable)) }
                else onPhotoCheckIn(h.id)
            }
            h.targetQuantity != null -> askAmountId = h.id
            else -> if (!checkInFlight) {
                checkInFlight = true
                launchUi {
                    runCatching { sl.habitService.checkInWithBonus(h.id, rewardOverride = durations.firstOrNull()?.reward, onDay = backfillDay) }
                        .onSuccess { r -> announce(r, h.reminderMessage) }
                        .onFailure { snackbar.showSnackbar(context.getString(R.string.home_check_in_failed)) }
                    checkInFlight = false
                }
            }
        }
    }
    val habitRow: @Composable (HabitDay) -> Unit = { hd ->
        val last = checkIns.filter { it.habitId == hd.habit.id }.maxByOrNull { it.at }
        HabitRow(
            hd, last, doneOf(hd), byHabit[hd.habit.id].orEmpty(), corePairs, settings, backfill = backfillDay != null, checkInFlight = checkInFlight,
            onOpen = { onOpenHabit(hd.habit.id) },
            onCheck = { doCheck(hd) },
            onStart = {
                if (backfillDay != null) launchUi { snackbar.showSnackbar(context.getString(R.string.home_backfill_focus_unavailable)) }
                else launchUi(snackbar, somethingFailed) { com.earnd.app.focus.startFocus(context, hd.habit.id) }
            },
            onUndo = { c ->
                launchUi(snackbar, somethingFailed) {
                    val owed = HabitActions.undo(c.id)
                    if (owed > 0) snackbar.showSnackbar(context.getString(R.string.home_undo_owed, owed))
                }
            },
        )
        // Same flat row chrome as the task lists: one list model across the app.
        RowDivider()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        // The card's picker and its credit offer open the same kind of pass.
        val openPass: (Int) -> Unit = { m ->
            launchUi(snackbar, somethingFailed) {
                val r = sl.timeBank.open(m)
                if (r is SpendResult.Refused) snackbar.showSnackbar(refuseText(r.reason))
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad).widthIn(max = 640.dp).wrapContentWidth(Alignment.CenterHorizontally).padding(horizontal = 16.dp)) {
            val byIgnored = compareBy<HabitDay> { it.habit.bonus }.thenByDescending { ignored[it.habit.id] ?: 0 } // A nagged habit waits behind fresher ones; the count itself is not shown.
            val pendingHabits = shownHabits.filterNot(doneOf).sortedWith(byIgnored)
            val doneHabits = shownHabits.filter(doneOf)
            val pendingTasks = tasksToday.filter { it.completedAt == null }
            val doneTasks = tasksToday.filter { it.completedAt != null }
            val nextHabit = pendingHabits.firstOrNull { it.habit.id == nextFocusId } ?: pendingHabits.firstOrNull()
            val nextTask = if (nextHabit == null) pendingTasks.firstOrNull() else null
            val restHabits = pendingHabits.filterNot { it.habit.id == nextHabit?.habit?.id }
            val restTasks = if (nextTask != null) pendingTasks.drop(1) else pendingTasks
            val doneCount = doneHabits.size + doneTasks.size

            item {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    // The wordmark is the screen's heading: TalkBack can jump straight to it.
                    Wordmark(Modifier.semantics { heading() })
                    Spacer(Modifier.width(10.dp))
                    Num(clock, Modifier.weight(1f))
                    OffDayToggle(settings.onOffDay(todayDay)) { on ->
                        val transform: (Settings) -> Settings = { s ->
                            if (on) s.copy(offDayEpochDay = todayDay)
                            else if (s.offDayEpochDay == todayDay) s.copy(offDayEpochDay = null)
                            else s.copy(offDayWeekdays = s.offDayWeekdays - LocalDate.ofEpochDay(todayDay).dayOfWeek.value)
                        }
                        if (SettingsChanges.isWeakening(settings, transform(settings))) {
                            gate {
                                launchUi(snackbar, somethingFailed) {
                                    val at = sl.settings.requestWeakening(transform)
                                    if (at > sl.clock.now()) snackbar.showSnackbar(context.getString(R.string.settings_hard_mode_applies_at, formatMinuteOfDay(sl.clock.minuteOfDay(at))))
                                }
                            }
                        } else {
                            launchUi(snackbar, somethingFailed) { sl.settings.update(transform) }
                        }
                    }
                    // The day switch rides this row: a chip line of its own cost 48dp, which was the
                    // measure between the first habit row and the fold.
                    DaySwitch(backfillDay != null) { yesterday -> shownDay = if (yesterday) todayDay - 1 else todayDay }
                    Spacer(Modifier.width(4.dp))
                    AddButton(onClick = onAddHabit, description = stringResource(R.string.home_add_habit))
                }
            }
            if (backfillDay != null) {
                item(key = "backfill") {
                    RowDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.home_backfill_banner),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Earnd.palette.muted,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            item {
                TimeBankCard(
                    state = bank,
                    onSpend = openPass,
                    onStop = { launchUi(snackbar, somethingFailed) { sl.timeBank.endSession() } },
                    onAllDoneUnlock = {
                        launchUi(snackbar, somethingFailed) {
                            val today = sl.clock.today()
                            val r = sl.timeBank.startAllDoneUnlock(sl.habitService.allDoneSince(today))
                            if (r is SpendResult.Refused) snackbar.showSnackbar(refuseText(r.reason))
                        }
                    },
                    onOpen = openPass,
                    onDetails = onOpenBank,
                )
                if (inBedtime && session == null && settings.bedtimeGraceMin > 0 && hasLeisureRules) {
                    TextButton(onClick = {
                        launchUi(snackbar, somethingFailed) {
                            val r = sl.timeBank.startBedtimeGrace()
                            if (r is SpendResult.Refused) snackbar.showSnackbar(refuseText(r.reason))
                        }
                    }, modifier = Modifier.heightIn(min = 48.dp)) { Text(pluralStringResource(R.plurals.home_bedtime_grace, settings.bedtimeGraceMin, settings.bedtimeGraceMin)) }
                }
                HealthBanner(onOpenPermissions, settings.blockingEnabled)
            }
            if (backfillDay == null && settings.wakeGate && !settings.onVacation(todayDay) && !settings.onOffDay(todayDay) && !WakeDay.started(settings, sl.clock, nowMs)) {
                item(key = "wake") {
                    RowDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.home_wake_pending),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Earnd.palette.amber,
                            modifier = Modifier.weight(1f),
                        )
                        QuietButton(onClick = {
                            launchUi(snackbar, somethingFailed) { sl.settings.update { WakeDay.start(it, sl.clock) } }
                        }) {
                            Text(stringResource(R.string.home_wake_start))
                        }
                    }
                }
            }
            item(key = "stamps") {
                val stamps = listOfNotNull(
                    lastAt?.let { stringResource(R.string.home_since_check_in, formatElapsed(nowMs - it)) },
                    WakeDay.startedAt(settings, sl.clock, nowMs)?.let { stringResource(R.string.home_awake_for, formatElapsed(nowMs - it)) },
                )
                // One line, the copy is measured for it; the limit keeps a longer translation from clipping mid-glyph.
                // Centred like the earnable line below, so the stamps read as the card's footnote.
                if (stamps.isNotEmpty()) Text(stamps.joinToString(" · "), Modifier.fillMaxWidth(), color = Earnd.palette.muted, style = NumberStyle, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
            // Fresh install: blocking is on with nothing chosen to block, so the lock promise buys nothing yet.
            // It rides the "still earnable" item: a line of its own cost 63dp, and past the card that was
            // most of the gap between the first habit row and the fold.
            if (stillEarnable != null && stillEarnable > 0 || (appRules != null && settings.blockingEnabled && !hasLeisureRules)) {
                item(key = "earnable") {
                    if (stillEarnable != null && stillEarnable > 0) {
                        // One line by construction (short copy); the limit keeps a longer translation from clipping mid-glyph.
                        Text(stringResource(R.string.home_still_earnable, stillEarnable), Modifier.fillMaxWidth(), color = Earnd.palette.amber, style = NumberStyle, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                    if (appRules != null && settings.blockingEnabled && !hasLeisureRules) {
                        RowDivider()
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp).heightIn(min = 48.dp).clickable(onClick = onOpenApps),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.home_no_apps),
                                // bodyMedium 15/20sp at fontScale 1.3 wraps to 3 lines; 90% keeps it at 2.
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize * 0.9f),
                                lineHeight = 20.sp,
                                color = Earnd.palette.muted,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
            if (nextHabit != null || nextTask != null) {
                item(key = "next") {
                    val p = Earnd.palette
                    // No heading of its own: the progress line above names the list with "Seguinte".
                    Column {
                        if (nextHabit != null) {
                            val h = nextHabit.habit
                            val todays = byHabit[h.id].orEmpty()
                            val reward = HabitRules.nextReward(h, todays, settings, corePairs, backfill = backfillDay != null)
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).heightIn(min = 48.dp).clickable { onOpenHabit(h.id) }.padding(vertical = 8.dp)) {
                                    // The tappable column merges its texts, so name, meta and the reward
                                    // below are one TalkBack stop, the same as a list row.
                                    Column {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(h.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge, color = p.text)
                                        }
                                        // The same meta a Mais tarde row carries: repetitions done of
                                        // today's total, and amount logged of a quantity target.
                                        val parts = buildList {
                                            if (nextHabit.required > 1) add("${nextHabit.done}/${nextHabit.required}")
                                            if (h.bonus) add(stringResource(R.string.habits_bonus_tag))
                                            if (nextHabit.comebackMissed > 0) add(stringResource(R.string.home_comeback_label, com.earnd.app.domain.Comeback.label(nextHabit.comebackMissed)))
                                            if (h.targetQuantity != null) {
                                                add("${fmtQty(HabitRules.quantityDone(todays))}/${fmtQty(h.targetQuantity)} ${h.unit.orEmpty()}".trim())
                                            }
                                        }
                                        if (parts.isNotEmpty()) Num(parts.joinToString("  "), color = p.secondary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    }
                                    if (reward > 0) Num(stringResource(R.string.home_reward_min, reward), color = p.amber)
                                }
                                Spacer(Modifier.width(12.dp))
                                // "Saltar" names no object on screen; TalkBack gets the long form.
                                // It keeps the row's width stable: the action button sits beside it in the same slot.
                                val skipDesc = stringResource(R.string.home_next_skip_desc)
                                if (pendingHabits.size > 1) com.earnd.app.ui.theme.QuietChip(
                                    stringResource(R.string.home_next_skip),
                                    {
                                        val idx = pendingHabits.indexOfFirst { it.habit.id == h.id }
                                        nextFocusId = pendingHabits[(idx + 1).mod(pendingHabits.size)].habit.id
                                    },
                                    Modifier.semantics { contentDescription = skipDesc },
                                )
                                Spacer(Modifier.width(8.dp))
                                // Voltar atrás, as on a partway list row: the last tap comes back.
                                val last = checkIns.filter { it.habitId == h.id }.maxByOrNull { it.at }
                                if (last != null && !com.earnd.app.domain.TimedHabit.isTimed(h)) {
                                    IconButton(
                                        onClick = {
                                            launchUi(snackbar, somethingFailed) {
                                                val owed = HabitActions.undo(last.id)
                                                if (owed > 0) snackbar.showSnackbar(context.getString(R.string.home_undo_owed, owed))
                                            }
                                        },
                                        enabled = !checkInFlight,
                                    ) { Icon(Icons.AutoMirrored.Outlined.Undo, stringResource(R.string.habits_undo_checkin), tint = p.secondary) }
                                }
                                val label = when {
                                    com.earnd.app.domain.TimedHabit.isTimed(h) -> com.earnd.app.focus.startLabel(h, settings)
                                    HabitRules.needsPhoto(h, settings) -> stringResource(R.string.home_action_photo)
                                    h.targetQuantity != null -> stringResource(R.string.home_action_add)
                                    else -> stringResource(R.string.home_action_check_in)
                                }
                                com.earnd.app.ui.theme.QuietButton(onClick = { doCheck(nextHabit) }, Modifier.heightIn(min = 52.dp), enabled = !checkInFlight) { Text(label) }
                            }
                        } else if (nextTask != null) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).heightIn(min = 48.dp).clickable { onOpenTask(nextTask.id) }.padding(vertical = 8.dp)) {
                                    Text(nextTask.title, style = MaterialTheme.typography.bodyLarge, color = p.text)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Num(stringResource(R.string.home_task), color = p.secondary)
                                        val nsc = subById[nextTask.id]
                                        if (nsc != null && nsc.total > 0) Num(stringResource(R.string.tasks_subtasks_count, nsc.done, nsc.total), Modifier.padding(start = 8.dp), color = p.secondary)
                                        val nextNet = todayNets?.let { it[nextTask.id] ?: 0 }
                                        val remaining = nextNet?.let { remainingPayable(nextTask.rewardMinutes, it) } ?: 0
                                        if (remaining > 0) Num("+$remaining", Modifier.padding(start = 8.dp), color = p.amber)
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                com.earnd.app.ui.theme.QuietButton(onClick = {
                                    launchUi({
                                        sl.taskService.complete(nextTask.id)
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (snackbar.showSnackbar(context.getString(R.string.tasks_done_snackbar), context.getString(R.string.common_undo)) == SnackbarResult.ActionPerformed) {
                                            sl.taskService.uncomplete(nextTask.id)
                                        }
                                    }) { snackbar.showSnackbar(somethingFailed) }
                                }, Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.common_done)) }
                            }
                        }
                    }
                }
            }
            if (shownHabits.isNotEmpty()) {
                item(key = "progress") {
                    val counted = shownCore.ifEmpty { shownHabits }
                    val done = counted.count(doneOf)
                    // The list's heading, then one caption line carrying the count and its bar: as a block
                    // of its own the pair cost 28dp of padding and ~33dp of line above the first habit row.
                    // 12dp above, not the shared 28: this heading closes the block of rows above it, and
                    // that separator was the last thing between the first habit row and the fold.
                    Column(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                        SectionTitle(stringResource(R.string.home_progress_short), spaceAbove = 12.dp)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Num(pluralStringResource(R.plurals.home_progress, counted.size, done, counted.size))
                            Box(Modifier.weight(1f).padding(start = 12.dp)) { com.earnd.app.ui.theme.SegmentBar(done, counted.size) }
                        }
                    }
                }
            } else if (backfillDay != null && shownHabits.isEmpty() && checkIns.isEmpty()) {
                item(key = "backfill-empty") {
                    Text(
                        stringResource(R.string.home_backfill_empty),
                        style = MaterialTheme.typography.bodyMedium, color = Earnd.palette.secondary,
                        modifier = Modifier.padding(vertical = 20.dp),
                    )
                }
            } else if (loadedHabits != null && backfillDay == null && tasksToday.isEmpty()) {
                item {
                    // Bedtime blocks a chosen leisure app before the empty-day allow, so an
                    // unconditional "nothing is locked" would contradict the block.
                    Text(
                        stringResource(when {
                            inBedtime && hasLeisureRules -> R.string.home_nothing_scheduled_bedtime
                            focusRunning -> R.string.home_nothing_scheduled_focus
                            else -> R.string.home_nothing_scheduled
                        }),
                        style = MaterialTheme.typography.bodyMedium, color = Earnd.palette.secondary,
                        modifier = Modifier.padding(vertical = 20.dp),
                    )
                }
            }
            if (settingsLoaded && settings.segmentMode) {
                val bySegment = restHabits.groupBy { it.habit.segment }
                SEGMENT_ORDER.forEach { seg ->
                    val list = bySegment[seg].orEmpty()
                    if (shownHabits.any { it.habit.segment == seg }) {
                        item(key = "seg-$seg") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SectionTitle(HabitLook.segmentLabel(seg), Modifier.weight(1f).padding(bottom = 6.dp))
                                if (seg == currentSeg) {
                                    // "Agora" marks this same heading, so it rides it instead of a 28dp
                                    // offset hack that put the word under the label.
                                    Text(stringResource(R.string.home_now), style = MaterialTheme.typography.labelMedium, color = Earnd.palette.secondary,
                                        modifier = Modifier.padding(end = 8.dp, bottom = 6.dp))
                                }
                            }
                        }
                        items(list, key = { it.habit.id }) { habitRow(it) }
                    }
                }
            } else if (settingsLoaded && restHabits.isNotEmpty()) {
                item(key = "do-now") { SectionTitle(stringResource(R.string.home_later_today), spaceAbove = 20.dp) }
                items(restHabits, key = { it.habit.id }) { habitRow(it) }
            }
            if (restTasks.isNotEmpty()) {
                item(key = "tasks-today") { SectionTitle(stringResource(R.string.home_tasks_today)) }
                items(restTasks, key = { "t${it.id}" }) { t ->
                    val sc = subById[t.id]
                    TaskRow(t, onOpenTask, snackbar, netPaid = todayNets?.let { it[t.id] ?: 0 }, subDone = sc?.done ?: 0, subTotal = sc?.total ?: 0)
                }
            }
            if (doneCount > 0) {
                item(key = "done-toggle") {
                    Column {
                        com.earnd.app.ui.theme.ListRow(onClick = { doneOpen = !doneOpen }, Modifier.padding(top = 12.dp)) {
                            Text(stringResource(R.string.home_done_count, doneCount), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Earnd.palette.secondary)
                            Icon(if (doneOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                stringResource(if (doneOpen) R.string.home_collapse_done else R.string.home_expand_done), tint = Earnd.palette.muted)
                        }
                        RowDivider()
                    }
                }
                if (doneOpen) {
                    items(doneHabits, key = { "d${it.habit.id}" }) { habitRow(it) }
                    items(doneTasks, key = { "dt${it.id}" }) { t ->
                        val sc = subById[t.id]
                        TaskRow(t, onOpenTask, snackbar, netPaid = todayNets?.let { it[t.id] ?: 0 }, subDone = sc?.done ?: 0, subTotal = sc?.total ?: 0)
                    }
                }
            }
            item { Box(Modifier.size(24.dp)) }
        }
    }
    askAmountId?.let { id ->
        val h = (shownHabits + habits).firstOrNull { it.habit.id == id }?.habit ?: return@let
        AmountDialog(h, loggedAmount = HabitRules.quantityDone(byHabit[h.id].orEmpty()), onDismiss = { askAmountId = null }) { amount ->
            askAmountId = null
            checkInFlight = true
            launchUi(snackbar, checkInFailed) {
                try { sl.habitService.checkIn(h.id, quantity = amount, onDay = backfillDay) } finally { checkInFlight = false }
            }
        }
    }
    askDurationId?.let { id ->
        val h = (shownHabits + habits).firstOrNull { it.habit.id == id }?.habit ?: return@let
        com.earnd.app.ui.habits.DurationDialog(h, com.earnd.app.domain.TimedHabit.options(h, settings), onDismiss = { askDurationId = null }) { _, reward ->
            askDurationId = null
            checkInFlight = true
            launchUi(snackbar, checkInFailed) {
                try {
                    val r = sl.habitService.checkInWithBonus(h.id, rewardOverride = reward, onDay = backfillDay)
                    announce(r, h.reminderMessage)
                } finally { checkInFlight = false }
            }
        }
    }
}


fun refuseText(reason: String): String = when (reason) {
    com.earnd.app.domain.RefuseReason.HARD_MODE -> Str.get(R.string.home_refuse_hard_mode)
    com.earnd.app.domain.RefuseReason.NOT_ENOUGH -> Str.get(R.string.home_refuse_not_enough)
    com.earnd.app.domain.RefuseReason.WAKE_GATE -> Str.get(R.string.home_refuse_wake_gate)
    com.earnd.app.domain.RefuseReason.GRACE_USED -> Str.get(R.string.home_refuse_grace_used)
    com.earnd.app.domain.RefuseReason.NOT_BEDTIME -> Str.get(R.string.home_refuse_not_bedtime)
    com.earnd.app.domain.RefuseReason.WINDOW_CLOSED -> Str.get(R.string.home_refuse_window_closed)
    else -> Str.get(R.string.home_refuse_other)
}

@Composable
private fun HabitRow(hd: HabitDay, last: CheckInEntity?, complete: Boolean, todays: List<CheckInEntity>, core: List<Pair<HabitEntity, List<CheckInEntity>>>, settings: Settings, backfill: Boolean, checkInFlight: Boolean, onOpen: () -> Unit, onCheck: () -> Unit, onStart: () -> Unit, onUndo: (CheckInEntity) -> Unit) {
    val h = hd.habit
    val p = Earnd.palette
    val compact = settings.listDensity == ListDensity.COMPACT
    // The tick is the action, not the habit again: the name is already in the row's stop.
    val checkDesc = stringResource(if (complete) R.string.habits_undo_checkin else R.string.blocking_check_in)
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (compact) 56.dp else 64.dp).clickable(onClick = onOpen),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = complete,
            onCheckedChange = { if (!complete) onCheck() else last?.let(onUndo) },
            reward = true,
            enabled = !checkInFlight,
            modifier = Modifier.offset(x = (-16).dp).semantics { contentDescription = checkDesc },
        )
        Column(Modifier.weight(1f).offset(x = (-16).dp).padding(vertical = if (compact) 2.dp else 10.dp)) {
            // The row's click action merges its texts, so name, meta and the reward are one stop;
            // the Start chip below and the buttons stay their own stops.
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        h.name, Modifier.weight(1f, fill = false),
                        style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                        color = if (complete) p.muted else p.text,
                        textDecoration = if (complete) TextDecoration.LineThrough else null,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                val comebackText = if (!complete && hd.comebackMissed > 0) {
                    stringResource(R.string.home_comeback_label, com.earnd.app.domain.Comeback.label(hd.comebackMissed))
                } else null
                val parts = buildList {
                    if (hd.required > 1 || hd.done > hd.required) add("${hd.done}/${hd.required}" + if (complete) " ✓" else "")
                    if (h.bonus) add(stringResource(R.string.habits_bonus_tag))
                    if (comebackText != null) add(comebackText)
                    if (h.targetQuantity != null) {
                        add("${fmtQty(HabitRules.quantityDone(todays))}/${fmtQty(h.targetQuantity)} ${h.unit.orEmpty()}".trim())
                    }
                }
                val focusing = com.earnd.app.focus.focusLabel(h.id)
                if (focusing != null) Num(focusing, color = p.amber)
                else if (parts.isNotEmpty()) Num(parts.joinToString("  "), color = if (complete) p.muted else p.secondary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            // Start sits under meta on its own line: inline it starved the name column at 360dp/1.3.
            if (!complete && com.earnd.app.domain.TimedHabit.isTimed(h)) {
                com.earnd.app.ui.theme.QuietChip(com.earnd.app.focus.startLabel(h, settings), onStart, Modifier.padding(top = 4.dp))
            }
        }
        when {
            complete && !com.earnd.app.domain.HabitProgress.isQuantity(h) ->
                IconButton(onClick = onCheck, enabled = !checkInFlight) { Icon(Icons.Outlined.Add, stringResource(R.string.home_check_in_again), tint = p.secondary) }
            complete -> Unit
            else -> Unit
        }
        // Partway through a multi-check-in habit: the tick adds one, this takes the last one back.
        // Timed rows drop it: the checkbox starts/adds, and detail keeps the take-back.
        if (!complete && last != null && !com.earnd.app.domain.TimedHabit.isTimed(h)) IconButton(onClick = { onUndo(last) }, enabled = !checkInFlight) {
            Icon(Icons.AutoMirrored.Outlined.Undo, stringResource(R.string.habits_undo_checkin), tint = p.secondary)
        }
        val rewardMin = HabitRules.nextReward(h, todays, settings, core, backfill = backfill)
        if (rewardMin > 0) Box(Modifier.padding(start = 8.dp).widthIn(min = 40.dp), contentAlignment = Alignment.CenterEnd) {
            // The reward owns the row's last slot, the same one task rows use, so the
            // column holds still whatever action sits before it.
            Num("+$rewardMin", color = if (complete) p.muted else p.amber)
        }
    }
}

private fun fmtQty(q: Double): String = HabitRules.formatAmount(q)

/** Header add button: a quiet 32dp square that matches the off-day chip, so it never competes with the one red action. */
@Composable
private fun AddButton(onClick: () -> Unit, description: String) {
    val p = Earnd.palette
    Box(
        // 48dp touch target around the 32dp visual.
        Modifier.minimumInteractiveComponentSize().clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RectangleShape,
            color = Color.Transparent,
            border = androidx.compose.foundation.BorderStroke(1.dp, p.edge),
            modifier = Modifier.size(32.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Add, description, tint = p.secondary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** Header switch: today's alarms vibrate instead of playing a sound. */
@Composable
private fun OffDayToggle(on: Boolean, onToggle: (Boolean) -> Unit) {
    val p = Earnd.palette
    // 48dp touch target around the 32dp chip.
    Box(
        Modifier
            .minimumInteractiveComponentSize()
            .toggleable(value = on, role = Role.Switch, onValueChange = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .heightIn(min = 32.dp)
                .background(if (on) p.text else Color.Transparent, RectangleShape)
                .border(1.dp, if (on) p.text else p.edge, RectangleShape)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Outlined.Vibration, null, tint = if (on) p.bg else p.muted, modifier = Modifier.size(14.dp))
            Text(
                stringResource(R.string.home_off_day),
                color = if (on) p.bg else p.muted,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/**
 * Today/Yesterday as one chip, not a FilterChip row: the header has one slot left and a row of two
 * selectable chips would not fit beside the off-day chip and the add button at 360dp/1.3.
 * The tap toggles between the two days the screen can show, so the one chip states the state.
 */
@Composable
private fun DaySwitch(yesterday: Boolean, onSelect: (Boolean) -> Unit) {
    val p = Earnd.palette
    // labelMedium (13/16sp) at fontScale 1.3 is 20.8dp of line: in a 32dp chip with 4dp sides that
    // leaves only 2dp of air, so it shrinks to 24dp and the header row keeps its 48dp tap target
    // as the tallest child.
    val label = MaterialTheme.typography.labelMedium.let { it.copy(fontSize = it.fontSize * 0.85f, lineHeight = 24.sp) }
    // 48dp touch target around the 24dp chip, the same slot the off-day chip sits in.
    Box(
        Modifier
            .minimumInteractiveComponentSize()
            .clickable(role = Role.Button) { onSelect(!yesterday) },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .heightIn(min = 24.dp)
                .border(1.dp, if (yesterday) p.text else p.edge, RectangleShape)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                if (yesterday) Icons.AutoMirrored.Outlined.ArrowBack else Icons.AutoMirrored.Outlined.ArrowForward, null,
                tint = if (yesterday) p.text else p.muted, modifier = Modifier.size(12.dp),
            )
            Text(
                stringResource(if (yesterday) R.string.home_day_yesterday else R.string.home_day_today),
                color = if (yesterday) p.text else p.secondary,
                style = label, maxLines = 1, softWrap = false,
            )
        }
    }
}
