package com.earnd.app.ui.habits

import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.produceState
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.ui.theme.Checkbox
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.earnd.app.R
import androidx.compose.ui.unit.dp
import com.earnd.app.ServiceLocator
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.domain.HabitDay
import com.earnd.app.domain.today
import com.earnd.app.ui.common.SectionTitle
import com.earnd.app.ui.common.launchUi
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.RowDivider
import kotlinx.coroutines.CancellationException

/**
 * Habits tab: every active habit (not just today's) with schedule, today's progress and streak.
 * Reorder mode and the archive live here too.
 */
@Composable
fun HabitsScreen(onOpenHabit: (Long) -> Unit, onAddHabit: () -> Unit, onPhotoCheckIn: (Long) -> Unit = {}) {
    val sl = ServiceLocator
    // Same check-in and undo as the Today list, so a habit can be ticked (or un-ticked) from here too.
    val todayDay by produceState(sl.clock.today().toEpochDay()) { while (true) { value = sl.clock.today().toEpochDay(); kotlinx.coroutines.delay(30_000) } }
    val todays by remember(todayDay) { sl.db.checkInDao().observeForDay(todayDay) }.collectAsState(initial = emptyList())
    val settings by remember { sl.settings.settings }.collectAsState(initial = Settings())
    val snackbar = remember { SnackbarHostState() }
    val somethingFailed = stringResource(R.string.common_something_failed)
    val checkInFailed = stringResource(R.string.home_check_in_failed)
    // Dialog targets survive rotation as ids; the entity is re-read from the loaded rows.
    var askAmountId by rememberSaveable { mutableStateOf<Long?>(null) }
    var askDurationId by rememberSaveable { mutableStateOf<Long?>(null) }
    // One write at a time: two fast taps would otherwise pay the same act twice (the service must accept
    // repeated check-ins, so it cannot dedupe on its own). Same guard as TodayScreen.
    var checkInFlight by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptic = LocalHapticFeedback.current
    // Every successful check-in announces what it actually paid. A tap that paid 0 still says
    // "Checked in." — the tick may be scrolled away, and silence reads as a failed tap. A habit
    // cue takes precedence, and it is never doubled with the plain confirmation.
    val announce: suspend (com.earnd.app.domain.CheckInResult, String?) -> Unit = { r, cue ->
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val paid = r.checkIn.minutesEarned + r.bonus + r.dayBonus
        val msg = when {
            paid > 0 -> cue?.takeIf { it.isNotBlank() }?.let { context.getString(R.string.habits_earned_cued, paid, it) }
                ?: context.getString(R.string.habits_earned_banked, paid)
            else -> cue?.takeIf { it.isNotBlank() } ?: context.getString(R.string.home_checked_in)
        }
        if (msg != null) try { snackbar.showSnackbar(msg) } catch (e: CancellationException) { throw e } catch (e: Throwable) { Log.e("Earnd", "Check-in announce failed", e) }
    }
    val doCheck: (HabitDay) -> Unit = { hd ->
        val h = hd.habit
        val durations = com.earnd.app.domain.TimedHabit.options(h, settings)
        when {
            // A tick records what was done; only the Start button runs the timer.
            durations.size > 1 || h.stopwatch -> askDurationId = h.id
            HabitRules.needsPhoto(h, settings) -> onPhotoCheckIn(h.id)
            h.targetQuantity != null -> askAmountId = h.id
            checkInFlight -> Unit
            else -> {
                checkInFlight = true
                launchUi(snackbar, checkInFailed) {
                    try {
                        val r = sl.habitService.checkInWithBonus(h.id, rewardOverride = durations.firstOrNull()?.reward)
                        announce(r, h.reminderMessage)
                    } finally {
                        checkInFlight = false
                    }
                }
            }
        }
    }
    val doUndo: (HabitDay) -> Unit = { hd ->
        todays.filter { it.habitId == hd.habit.id }.maxByOrNull { it.at }?.let { c ->
            launchUi(snackbar, somethingFailed) {
                val owed = HabitActions.undo(c.id)
                if (owed > 0) snackbar.showSnackbar(context.getString(R.string.home_undo_owed, owed))
            }
        }
    }
    val rows by remember { sl.habitService.observeAllActive() }.collectAsState(initial = null)
    val archived by remember { sl.habitService.observeArchived() }.collectAsState(initial = emptyList())
    var streaks by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    // Active days: a run of days with any check-in, shown when the strict streak (full daily target) is zero.
    var actives by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    LaunchedEffect(rows) {
        val today = sl.clock.today()
        // One batch read instead of two per-habit loops; per-habit failures are (0, 0) inside
        // streaks(), and the outer runCatching keeps a batch-level failure suppressed as before.
        val batch = runCatching { sl.habitService.streaks(rows.orEmpty().map { it.first.habit }, today) }.getOrDefault(emptyMap())
        streaks = batch.mapValues { it.value.first }
        actives = batch.mapValues { it.value.second }
    }
    var reorder by rememberSaveable { mutableStateOf(false) }
    // Local order so reorder taps feel instant; resynced whenever the database list changes.
    var order by remember { mutableStateOf<List<HabitEntity>>(emptyList()) }
    LaunchedEffect(rows) { order = rows.orEmpty().map { it.first.habit } }
    val move: (Int, Int) -> Unit = { from, to ->
        val next = HabitRules.move(order, from, to)
        if (next !== order) {
            order = next
            launchUi(snackbar, somethingFailed) { sl.habitService.reorder(next.map { it.id }) }
        }
    }
    val p = Earnd.palette

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (!reorder) com.earnd.app.ui.theme.AddFab(onClick = onAddHabit, description = stringResource(R.string.habits_add))
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.habits_title), style = com.earnd.app.ui.theme.ScreenTitleStyle, modifier = Modifier.weight(1f).semantics { heading() })
                    if (reorder) TextButton(onClick = { reorder = false }) { Text(stringResource(R.string.habits_done)) }
                    else IconButton(onClick = { reorder = true }, enabled = order.size > 1) {
                        Icon(Icons.Outlined.SwapVert, stringResource(R.string.habits_reorder))
                    }
                }
            }
            if (reorder) item(key = "reorder-caption") {
                Text(
                    stringResource(R.string.habits_reorder),
                    style = MaterialTheme.typography.bodySmall, color = p.muted,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            val list = rows
            if (list != null && list.isEmpty()) item {
                Text(stringResource(if (archived.isNotEmpty()) R.string.habits_empty_archived else R.string.habits_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.muted, modifier = Modifier.padding(vertical = 16.dp))
            }
            if (reorder) {
                itemsIndexed(order, key = { _, h -> "o${h.id}" }) { i, h ->
                    Line(h, onOpen = null) {
                        IconButton(enabled = i > 0, onClick = { move(i, i - 1) }) { Icon(Icons.Outlined.KeyboardArrowUp, stringResource(R.string.habits_move_up_named, h.name)) }
                        IconButton(enabled = i < order.lastIndex, onClick = { move(i, i + 1) }) { Icon(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.habits_move_down_named, h.name)) }
                    }
                }
            } else {
                items(list.orEmpty(), key = { "h${it.first.habit.id}" }) { (d, due) ->
                    HabitOverviewRow(d, due, streaks[d.habit.id] ?: 0, actives[d.habit.id] ?: 0, host = snackbar, onOpen = { onOpenHabit(d.habit.id) },
                        rewardPreview = HabitRules.nextRewardOfDay(d, settings, list.orEmpty().map { it.first }), checkInFlight = checkInFlight,
                        onCheck = { doCheck(d) }, onUndo = { doUndo(d) })
                    RowDivider()
                }
            }
            if (archived.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.habits_archived)) }
                items(archived, key = { "a${it.id}" }) { h ->
                    val restoreLabel = stringResource(R.string.habits_restore_named, h.name)
                    Line(h, onOpen = { onOpenHabit(h.id) }, muted = true) {
                        TextButton(onClick = { launchUi(snackbar, somethingFailed) { sl.habitService.unarchive(h.id) } },
                            modifier = Modifier.semantics { contentDescription = restoreLabel }) { Text(stringResource(R.string.habits_restore)) }
                    }
                }
            }
            item { androidx.compose.foundation.layout.Spacer(Modifier.padding(bottom = 88.dp)) }
        }
    }
    askAmountId?.let { id ->
        val h = (rows.orEmpty().map { it.first.habit } + archived).firstOrNull { it.id == id } ?: return@let
        AmountDialog(h, loggedAmount = com.earnd.app.domain.HabitProgress.quantity(todays.filter { it.habitId == h.id }), onDismiss = { askAmountId = null }) { amount ->
            askAmountId = null
            checkInFlight = true
            launchUi(snackbar, checkInFailed) {
                try { announce(sl.habitService.checkInWithBonus(h.id, quantity = amount), h.reminderMessage) } finally { checkInFlight = false }
            }
        }
    }
    askDurationId?.let { id ->
        val h = (rows.orEmpty().map { it.first.habit } + archived).firstOrNull { it.id == id } ?: return@let
        DurationDialog(h, com.earnd.app.domain.TimedHabit.options(h, settings), onDismiss = { askDurationId = null }) { _, reward ->
            askDurationId = null
            checkInFlight = true
            launchUi(snackbar, checkInFailed) {
                try {
                    val r = sl.habitService.checkInWithBonus(h.id, rewardOverride = reward)
                    announce(r, h.reminderMessage)
                } finally { checkInFlight = false }
            }
        }
    }
}

@Composable
private fun HabitOverviewRow(d: HabitDay, due: Boolean, streak: Int, activeDays: Int, host: SnackbarHostState, onOpen: () -> Unit, rewardPreview: Int, checkInFlight: Boolean, onCheck: () -> Unit, onUndo: () -> Unit) {
    val settings by androidx.compose.runtime.remember { com.earnd.app.ServiceLocator.settings.settings }
        .collectAsState(initial = com.earnd.app.data.Settings())
    val h = d.habit
    val p = Earnd.palette
    val somethingFailed = stringResource(R.string.common_something_failed)
    com.earnd.app.ui.theme.ListRow(onOpen, minHeight = 64.dp) {
        // The tick is the action, not the habit again: the row's own stop already says the name.
        val checkDesc = stringResource(if (d.complete) R.string.habits_undo_checkin else R.string.blocking_check_in)
        // Tick to check in, tick again to take the last one back. A rest day (not due, nothing logged) has nothing to tick.
        if (due || d.done > 0) Checkbox(
            checked = d.complete,
            onCheckedChange = { if (!d.complete) onCheck() else onUndo() },
            reward = true,
            enabled = !checkInFlight,
            modifier = Modifier.offset(x = (-16).dp).semantics { contentDescription = checkDesc },
        ) else Spacer(Modifier.size(48.dp).offset(x = (-16).dp))
        Column(Modifier.weight(1f).offset(x = (-16).dp).padding(end = 12.dp, top = 6.dp, bottom = 6.dp)) {
            // The row's click action merges its texts, so name, meta, counts and reward are one stop;
            // the Start chip and the buttons stay their own stops.
            Column {
                // A done name stays one step above its own subtitle: muted here made the habit dimmer than "Daily".
                Text(h.name, style = MaterialTheme.typography.bodyLarge, color = if (d.complete) p.secondary else p.text,
                    textDecoration = if (d.complete) androidx.compose.ui.text.style.TextDecoration.LineThrough else null, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                val focusing = com.earnd.app.focus.focusLabel(h.id)
                if (focusing != null) com.earnd.app.ui.theme.Num(focusing, color = p.amber)
                else Column {
                    val schedule = HabitRules.scheduleSummary(h)
                    val focusOptions = com.earnd.app.domain.TimedHabit.options(h, settings)
                    // Kind tags as meta suffixes. Photo only where doCheck actually routes to the camera.
                    val bonusTag = if (h.bonus) stringResource(R.string.habits_bonus_tag) else null
                    val photoTag = if (HabitRules.needsPhoto(h, settings) && focusOptions.size <= 1 && !h.stopwatch) stringResource(R.string.habits_row_photo) else null
                    Text(
                        when {
                            h.stopwatch -> stringResource(R.string.habits_row_stopwatch, schedule)
                            focusOptions.isNotEmpty() ->
                                stringResource(R.string.habits_row_focus, schedule, focusOptions.joinToString("/") { "${it.minutes}" })
                            else -> schedule
                        } + listOfNotNull(bonusTag, photoTag).joinToString("") { " · $it" },
                        style = MaterialTheme.typography.bodySmall, color = p.muted, maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    if (!d.complete && d.comebackMissed > 0) com.earnd.app.ui.theme.Num(
                        stringResource(R.string.habits_row_comeback, com.earnd.app.domain.Comeback.label(d.comebackMissed)), color = p.amber, maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
            // Start sits under meta on its own line: inline it starved the name column at 360dp/1.3.
            if (due && !d.complete && com.earnd.app.domain.TimedHabit.isTimed(h) && !h.archived) {
                val context = androidx.compose.ui.platform.LocalContext.current
                com.earnd.app.ui.theme.QuietChip(com.earnd.app.focus.startLabel(h, settings), onClick = {
                    com.earnd.app.ui.common.launchUi(host, somethingFailed) { com.earnd.app.focus.startFocus(context, h.id) }
                }, modifier = Modifier.padding(top = 4.dp))
            }
        }
        // Complete but overflow still pays: the tick only undoes, so Add is the way to earn the rest (Today parity).
        if (d.complete && rewardPreview > 0 && !com.earnd.app.domain.HabitProgress.isQuantity(h)) IconButton(onClick = onCheck, enabled = !checkInFlight) {
            Icon(Icons.Outlined.Add, stringResource(R.string.home_check_in_again), tint = p.secondary)
        }
        // Partway through a multi-check-in habit (6 of 10): the tick adds one, this takes the last one back.
        // Timed rows drop it (as on Today): the checkbox starts/adds, and detail keeps the take-back.
        if (d.done > 0 && !d.complete && !com.earnd.app.domain.TimedHabit.isTimed(h)) IconButton(onClick = onUndo, enabled = !checkInFlight) {
            Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.Undo, stringResource(R.string.habits_undo_checkin), tint = p.secondary)
        }
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.widthIn(min = 64.dp, max = 92.dp)) {
            val today = when {
                h.targetQuantity != null && (due || d.complete || d.quantity > 0) ->
                    "${HabitRules.formatAmount(d.quantity)}/${HabitRules.formatAmount(h.targetQuantity)} ${h.unit.orEmpty()}".trim() + if (d.complete) " ✓" else ""
                d.complete -> "${d.done}/${d.required} ✓"
                !due -> stringResource(R.string.habits_today_rest)
                else -> "${d.done}/${d.required}"
            }
            // The tick already says "done"; repeating it in amber made the status louder than the habit name.
            Num(today, color = if (due && !d.complete) p.secondary else p.muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            // What the next tap pays (comeback excluded by the helper's contract; the snackbar carries the true total).
            if (rewardPreview > 0) Num("+$rewardPreview", color = p.amber, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            val small = com.earnd.app.ui.theme.NumberStyle.copy(fontSize = 12.sp)
            if (streak > 0) Num(stringResource(R.string.habits_streak_short, streak), color = p.muted, style = small, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            else if (activeDays > 0) Num(stringResource(R.string.habits_active_short, activeDays), color = p.muted, style = small, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Line(h: HabitEntity, onOpen: (() -> Unit)?, muted: Boolean = false, trailing: @Composable () -> Unit) {
    com.earnd.app.ui.theme.ListRow(onOpen, minHeight = 56.dp) {
        Text(h.name, style = MaterialTheme.typography.bodyLarge, color = if (muted) Earnd.palette.muted else Earnd.palette.text,
            modifier = Modifier.weight(1f).padding(end = 12.dp))
        trailing()
    }
}
