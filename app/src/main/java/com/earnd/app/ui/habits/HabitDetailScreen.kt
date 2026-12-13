package com.earnd.app.ui.habits

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.sp
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.NumberStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.earnd.app.R
import com.earnd.app.i18n.Str
import androidx.compose.ui.unit.dp
import com.earnd.app.ServiceLocator
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.domain.localDate
import com.earnd.app.domain.today
import com.earnd.app.ui.common.EditScaffold
import com.earnd.app.ui.common.SectionTitle
import com.earnd.app.ui.common.formatDay
import com.earnd.app.ui.common.formatMinuteOfDay
import com.earnd.app.ui.common.launchUi
import com.earnd.app.domain.minuteOfDay
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.automirrored.outlined.Undo
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.RowDivider
import java.time.DayOfWeek
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.delay
import com.earnd.app.data.Settings
import com.earnd.app.domain.HabitProgress
import com.earnd.app.domain.ScoreMath
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.earnd.app.ui.stats.Regularity
import com.earnd.app.focus.FocusMath
import com.earnd.app.ui.theme.OutlinedButton
import kotlin.math.roundToInt

private const val WEEKS = 12

@Composable
fun HabitDetailScreen(habitId: Long, onBack: () -> Unit, onEdit: () -> Unit) {
    val sl = ServiceLocator
    val today = remember { sl.clock.today() }
    var habit by remember { mutableStateOf<HabitEntity?>(null) }
    var history by remember { mutableStateOf<List<CheckInEntity>>(emptyList()) }
    var streak by remember { mutableIntStateOf(0) }
    var best by remember { mutableIntStateOf(0) }
    var last7Pair by remember { mutableStateOf(0 to 0) }
    var strengthScore by remember { mutableDoubleStateOf(0.0) }
    var year by remember { mutableStateOf<List<CheckInEntity>>(emptyList()) }
    var cueSpread by remember { mutableStateOf<Regularity.Summary?>(null) }
    var month by remember { mutableStateOf(YearMonth.from(today)) }
    var reload by remember { mutableIntStateOf(0) }
    var confirmArchive by remember { mutableStateOf(false) }
    var confirmUndo by remember { mutableStateOf<CheckInEntity?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var calendarSettings by remember { mutableStateOf(Settings()) }
    var hardBlocked by remember { mutableStateOf(false) }
    var calibrate by remember { mutableStateOf(false) }
    // Reload whenever today's check-ins change (undo here, or check-in elsewhere).
    val todays by remember { sl.db.checkInDao().observeForDay(today.toEpochDay()) }.collectAsState(initial = emptyList())
    LaunchedEffect(habitId, reload, todays.size) {
        habit = sl.db.habitDao().get(habitId)
        val start = today.minusWeeks(WEEKS.toLong()).minusDays(6)
        history = sl.habitService.history(habitId, start, today)
        val yearStart = today.minusDays(365)
        year = sl.habitService.history(habitId, yearStart, today)
        habit?.let { hh ->
            // Lifetime stats view: an archived habit's schedule reads unscheduled, so stats
            // use the archived=false copy; the stored habit and every due list are untouched.
            val statsHabit = if (hh.archived) hh.copy(archived = false) else hh
            val s = sl.settings.current()
            calendarSettings = s
            val byDay = year.groupBy { it.epochDay }
            streak = sl.habitService.streak(statsHabit, today)
            best = maxOf(streak, sl.habitService.bestStreak(statsHabit, today))
            // Strength/last-7 read completed days (doneUnits), never the reward path.
            val counts = byDay.mapValues { (_, cs) -> HabitProgress.doneUnits(hh, cs) }
            val skip = { d: LocalDate -> s.onVacation(d.toEpochDay()) }
            strengthScore = ScoreMath.strength(statsHabit, today, counts, skip)
            last7Pair = ScoreMath.last7(statsHabit, today, counts, skip)
        }
        cueSpread = Regularity.summary(
            year.filter { sl.clock.localDate(it.at).toEpochDay() == it.epochDay }
                .groupBy { it.epochDay }.mapValues { (_, cs) -> cs.minOf { it.at } }, sl.clock.zone(), today)
        loaded = true
    }
    val h = habit
    EditScaffold(h?.name ?: "", onBack = onBack, actions = {
        if (h != null) {
            if (h.archived) {
                TextButton(onClick = { launchUi { sl.habitService.unarchive(h.id); reload++ } }) { Text(stringResource(R.string.habits_restore)) }
            } else {
                IconButton(onClick = { launchUi { if (sl.habitService.hardModeBlocks(h)) hardBlocked = true else confirmArchive = true } }) { Icon(Icons.Outlined.Archive, stringResource(R.string.habits_archive)) }
            }
        }
        if (h != null) {
            IconButton(onClick = onEdit) { Icon(Icons.Outlined.Edit, stringResource(R.string.habits_edit)) }
        }
    }) {
        if (h == null) {
            if (loaded) Text(stringResource(R.string.habits_not_found), style = MaterialTheme.typography.bodyMedium)
            return@EditScaffold
        }
        if (hardBlocked) AlertDialog(
            onDismissRequest = { hardBlocked = false },
            text = { Text(stringResource(R.string.habits_hard_mode_blocked)) },
            confirmButton = { TextButton(onClick = { hardBlocked = false }) { Text(stringResource(R.string.habits_hard_mode_ok)) } },
        )
        if (confirmArchive) AlertDialog(
            onDismissRequest = { confirmArchive = false },
            title = { Text(stringResource(R.string.habits_archive_title, h.name)) },
            text = { Text(stringResource(R.string.habits_archive_body)) },
            confirmButton = { TextButton(onClick = { confirmArchive = false; launchUi { sl.habitService.archive(h.id); onBack() } }) { Text(stringResource(R.string.habits_archive)) } },
            dismissButton = { TextButton(onClick = { confirmArchive = false }) { Text(stringResource(R.string.habits_cancel)) } },
        )
        confirmUndo?.let { c ->
            AlertDialog(
                onDismissRequest = { confirmUndo = null },
                title = { Text(stringResource(R.string.habits_undo_title)) },
                text = { Text(stringResource(R.string.habits_undo_body, formatDay(c.epochDay))) },
                confirmButton = { TextButton(onClick = { confirmUndo = null; launchUi { HabitActions.undo(c.id); reload++ } }) { Text(stringResource(R.string.habits_undo_checkin)) } },
                dismissButton = { TextButton(onClick = { confirmUndo = null }) { Text(stringResource(R.string.habits_cancel)) } },
            )
        }
        if (calibrate) CalibrateDialog(
            onDismiss = { calibrate = false },
            onSave = { suggested -> launchUi { sl.habitService.save(h.copy(focusMinutes = suggested)); reload++ } },
        )
        if (h.archived) Text(stringResource(R.string.habits_archived_stats), style = MaterialTheme.typography.bodySmall, color = Earnd.palette.secondary, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stat(stringResource(R.string.habits_stat_current), "$streak", Modifier.weight(1f), streak > 0)
            Stat(stringResource(R.string.habits_stat_best), "$best", Modifier.weight(1f), best > 0)
            Stat(stringResource(R.string.habits_stat_last7), "${last7Pair.first}/${last7Pair.second}", Modifier.weight(1f), last7Pair.first > 0)
            Stat(stringResource(R.string.habits_strength), "${(strengthScore * 100).roundToInt()}%", Modifier.weight(1f), strengthScore > 0.0)
        }
        h.reminderMessage?.takeIf { it.isNotBlank() }?.let { cue ->
            Text(cue, style = MaterialTheme.typography.bodySmall, color = Earnd.palette.muted, modifier = Modifier.padding(top = 8.dp))
        }
        cueSpread?.takeIf { it.spreadMin > 0 }?.let { s ->
            Text(stringResource(R.string.habits_cue_consistency, formatMinuteOfDay(s.medianMinuteOfDay), s.spreadMin, s.days),
                style = MaterialTheme.typography.bodySmall, color = Earnd.palette.muted, modifier = Modifier.padding(top = 4.dp))
        }
        Text(
            stringResource(R.string.habits_strength_note),
            style = MaterialTheme.typography.bodySmall, color = Earnd.palette.muted,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            stringResource(R.string.habits_horizon_note),
            style = MaterialTheme.typography.bodySmall, color = Earnd.palette.muted,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (h.archived) Text(stringResource(R.string.habits_archived_note), style = MaterialTheme.typography.bodySmall)
        if (!h.archived && com.earnd.app.domain.TimedHabit.isTimed(h)) {
            val st by androidx.compose.runtime.remember { sl.settings.settings }.collectAsState(initial = com.earnd.app.data.Settings())
            val context = androidx.compose.ui.platform.LocalContext.current
            val focusing = com.earnd.app.focus.focusLabel(h.id)
            com.earnd.app.ui.theme.Button(
                onClick = { launchUi { com.earnd.app.focus.startFocus(context, h.id) } },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = Earnd.palette.amberFill, contentColor = Earnd.palette.onAmber,
                ),
            ) { Text(focusing ?: com.earnd.app.focus.startLabel(h, st)) }
            OutlinedButton(onClick = { calibrate = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(stringResource(R.string.habits_calibrate))
            }
        }

        val byDay = year.groupBy { it.epochDay }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = month > YearMonth.from(today.minusDays(365)), onClick = { month = month.minusMonths(1) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, stringResource(R.string.habits_prev_month)) }
            Text(
                month.month.getDisplayName(TextStyle.FULL, Locale.getDefault()).replaceFirstChar { it.titlecase(Locale.getDefault()) } + " " + month.year,
                style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), textAlign = TextAlign.Center,
            )
            IconButton(enabled = month < YearMonth.from(today), onClick = { month = month.plusMonths(1) }) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, stringResource(R.string.habits_next_month))
            }
        }
        val statsHabit = if (h.archived) h.copy(archived = false) else h
        MonthCalendar(month, today, statsHabit, byDay, Color(h.colorArgb), onVacation = { d -> calendarSettings.onVacation(d.toEpochDay()) })
        if (month < YearMonth.from(today.minusDays(365))) {
            Text(stringResource(R.string.habits_last_year_only), style = MaterialTheme.typography.bodySmall)
        }

        SectionTitle(stringResource(R.string.habits_recent_checkins))
        if (history.isEmpty()) Text(stringResource(if (year.isEmpty()) R.string.habits_no_checkins else R.string.habits_no_checkins_window), style = MaterialTheme.typography.bodyMedium)
        history.sortedByDescending { it.at }.take(30).forEach { c ->
            val p = Earnd.palette
            Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp).semantics(mergeDescendants = true) {}) {
                    Text(formatDay(c.epochDay), style = MaterialTheme.typography.bodyMedium)
                    Num(
                        formatMinuteOfDay(sl.clock.minuteOfDay(c.at)) + (c.quantity?.let { " · ${HabitRules.formatAmount(it)} ${h.unit.orEmpty()}".trimEnd() } ?: ""),
                        color = p.secondary,
                    )
                    if (c.minutesEarned > 0) Num("+${c.minutesEarned}", color = p.amber, style = NumberStyle.copy(fontSize = 14.sp))
                }
                if (c.photoPath != null) Icon(Icons.Outlined.PhotoCamera, contentDescription = null, Modifier.padding(start = 8.dp).size(16.dp), tint = p.muted)
                IconButton(onClick = { confirmUndo = c }) {
                    Icon(Icons.AutoMirrored.Outlined.Undo, stringResource(R.string.habits_undo_checkin_on, formatDay(c.epochDay)), tint = p.secondary)
                }
            }
        }
        if (history.size > 30) Text(stringResource(R.string.habits_showing_window, history.size), style = MaterialTheme.typography.bodySmall, color = Earnd.palette.muted)
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier, active: Boolean) {
    Column(modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
        // shortcut: fits 360dp; at fontScale >= 1.3 a five-glyph pair ellipsizes - 2x2 grid when large fonts matter.
        Text(
            value, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (active) Earnd.palette.amber else Earnd.palette.secondary,
            style = NumberStyle.copy(fontSize = 24.sp, lineHeight = 28.sp),
        )
        Text(label, style = MaterialTheme.typography.labelSmall, color = Earnd.palette.secondary)
    }
}

/** Month grid, Monday first: filled when complete, tinted when partly done, faint when not scheduled. */
@Composable
private fun MonthCalendar(month: YearMonth, today: LocalDate, h: HabitEntity, byDay: Map<Long, List<CheckInEntity>>, color: Color, onVacation: (LocalDate) -> Boolean = { false }) {
    val sl = ServiceLocator
    Row(Modifier.fillMaxWidth()) {
        DayOfWeek.entries.forEach {
            Text(
                it.getDisplayName(TextStyle.NARROW, Locale.getDefault()), Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall, color = Earnd.palette.secondary, textAlign = TextAlign.Center,
            )
        }
    }
    HabitCalendar.monthCells(month).chunked(7).forEach { week ->
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            week.forEach { d ->
                Box(Modifier.weight(1f).height(44.dp).padding(2.dp), contentAlignment = Alignment.Center) {
                    if (d != null) {
                        val list = byDay[d.toEpochDay()].orEmpty()
                        val done = HabitRules.dayComplete(h, list)
                        val partial = list.isNotEmpty() && !done
                        val scheduled = sl.habitService.isScheduled(h, d)
                        val vacation = !done && !partial && !d.isAfter(today) && scheduled && onVacation(d)
                        val faint = d.isAfter(today) || !scheduled || vacation
                        val state = when {
                            done -> stringResource(R.string.habits_cal_done)
                            partial -> stringResource(R.string.habits_cal_partial)
                            vacation -> stringResource(R.string.habits_cal_vacation)
                            faint -> stringResource(R.string.habits_cal_none)
                            else -> stringResource(R.string.habits_cal_missed)
                        }
                        val p = Earnd.palette
                        // Habit color only for earned days: filled when done, outlined when partly done.
                        // Today is a neutral outline, so color keeps meaning "earned".
                        val bg = if (done) color else Color.Transparent
                        val outline = when {
                            done -> null
                            list.isNotEmpty() -> color
                            d == today -> p.text
                            else -> null
                        }
                        Box(
                            Modifier.fillMaxSize().background(bg, RectangleShape)
                                .semantics(mergeDescendants = true) { stateDescription = state }
                                .then(if (outline != null) Modifier.border(1.5.dp, outline, RectangleShape) else Modifier),
                            contentAlignment = Alignment.Center,
                        ) {
                            Num(
                                "${d.dayOfMonth}",
                                style = NumberStyle.copy(fontSize = 14.sp, lineHeight = 18.sp),
                                color = when {
                                    // 0.179 is the max-contrast crossover: below it white wins, above it black,
                                    // so every swatch keeps >=4.5:1 whatever was picked.
                                    done -> if (color.luminance() > 0.179f) Color.Black else Color.White
                                    // Partial number in palette text (≥14:1 both themes); the habit-colour
                                    // outline is decorative — the corner dot + semantics carry the state.
                                    partial -> p.text
                                    // Future and off-schedule days recede; a missed day stays readable but dim,
                                    // so "not earned" never looks like the brightest cell in the month.
                                    faint -> p.done
                                    else -> p.muted
                                },
                            )
                            if (partial) {
                                Box(
                                    Modifier.align(Alignment.TopEnd).padding(3.dp).size(6.dp)
                                        .background(p.text, RoundedCornerShape(50)),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Calibration times a real trial without starting a focus session: no alarm, no block, no minutes earned. */
// shortcut: elapsedRealtime keeps counting while the dialog is in the background; cap at 240 min, accumulate only while RESUMED if that ever matters.
@Composable
private fun CalibrateDialog(onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    val p = Earnd.palette
    var running by remember { mutableStateOf(false) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var message by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }
    LaunchedEffect(running) {
        while (running) {
            elapsed = SystemClock.elapsedRealtime() - startedAt
            delay(1_000)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RectangleShape,
        title = { Text(stringResource(R.string.habits_calibrate)) },
        text = {
            Column {
                Text(stringResource(R.string.habits_calibrate_body), style = MaterialTheme.typography.bodyMedium, color = p.secondary)
                Text(
                    stringResource(R.string.focus_label_practising, FocusMath.clock(elapsed)),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 12.dp),
                )
                message?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            when {
                saved -> TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_ok)) }
                running -> OutlinedButton(onClick = {
                    elapsed = SystemClock.elapsedRealtime() - startedAt
                    running = false
                    val suggested = com.earnd.app.domain.TimedHabit.suggestFocusMinutes(elapsed)
                    if (suggested == null) {
                        message = Str.get(R.string.habits_calibrate_too_short)
                    } else {
                        onSave(suggested)
                        message = Str.get(R.string.habits_calibrate_suggestion, suggested)
                        saved = true
                    }
                }) { Text(stringResource(R.string.habits_calibrate_stop)) }
                else -> OutlinedButton(onClick = {
                    startedAt = SystemClock.elapsedRealtime()
                    elapsed = 0L
                    message = null
                    saved = false
                    running = true
                }) { Text(stringResource(R.string.habits_calibrate_start)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
