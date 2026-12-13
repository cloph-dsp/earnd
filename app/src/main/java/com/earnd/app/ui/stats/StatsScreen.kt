package com.earnd.app.ui.stats

import android.content.Intent
import com.earnd.app.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.TextButton
import com.earnd.app.data.entity.SessionReason
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.earnd.app.ServiceLocator
import com.earnd.app.alarms.NagHistory
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.domain.TimeBank
import com.earnd.app.domain.localDate
import com.earnd.app.domain.startOfDay
import com.earnd.app.domain.today
import com.earnd.app.ui.common.SectionTitle
import com.earnd.app.ui.common.formatMinutes
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.NumberStyle
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

private const val DAYS = 7

/** Exceptions are all-done unlocks and vacation days only; 0 when neither happened this week. */
internal fun exceptionsRes(allDone: Int, vacationDays: Int): Int =
    if (allDone <= 0 && vacationDays <= 0) 0 else allDone.coerceAtLeast(0) + vacationDays.coerceAtLeast(0)

/** Plain-text week summary for the share sheet: the self-reported label plus every figure. */
internal fun shareWeekText(
    selfReported: String,
    earned: Pair<String, Int>, spent: Pair<String, Int>, expired: Pair<String, Int>,
    borrowed: Pair<String, Int>, comeback: Pair<String, Int>,
    allDone: Pair<String, Int>, vacation: Pair<String, Int>,
    checkIns: Pair<String, Int>, tasks: Pair<String, Int>,
): String = listOf(
    selfReported,
    "${earned.first}: ${earned.second} min",
    "${spent.first}: ${spent.second} min",
    "${expired.first}: ${expired.second} min",
    "${borrowed.first}: ${borrowed.second} min",
    "${comeback.first}: ${comeback.second} min",
    "${allDone.first}: ${allDone.second}",
    "${vacation.first}: ${vacation.second}",
    "${checkIns.first}: ${checkIns.second}",
    "${tasks.first}: ${tasks.second}",
).joinToString("\n")

/**
 * Earliest row the week needs: a rolling lot earned before it can still expire inside it.
 * Uses the widest expiry the codec accepts, not the current setting, so a lot earned under a
 * longer lifetime is still fetched.
 */
internal fun statsSince(weekStartMs: Long, s: Settings): Long =
    weekStartMs - if (s.resetPeriod == ResetPeriod.ROLLING) Settings.MAX_ROLLING_EXPIRY_HOURS * 3_600_000L else 0L

/** Earned minutes per day (habits, tasks, comeback, net of undo); a day never goes negative. */
internal fun earnedByDay(
    rows: List<LedgerEntryEntity>, days: List<LocalDate>, dayOf: (Long) -> LocalDate,
): Map<Long, Int> = days.associate { d ->
    d.toEpochDay() to rows.filter {
        (it.kind == LedgerKind.EARN_HABIT || it.kind == LedgerKind.EARN_TASK || it.kind == LedgerKind.COMEBACK || it.kind == LedgerKind.UNDO) &&
            dayOf(it.at) == d
    }.sumOf { it.minutes }.coerceAtLeast(0)
}

/** Minutes spent per day (spend, metered use, adjustments); an adjustment never makes it negative. */
internal fun spentByDay(
    rows: List<LedgerEntryEntity>, days: List<LocalDate>, dayOf: (Long) -> LocalDate,
): Map<Long, Int> = days.associate { d ->
    d.toEpochDay() to -rows.filter {
        (it.kind == LedgerKind.SPEND || it.kind == LedgerKind.METER || it.kind == LedgerKind.ADJUST) &&
            !(it.kind == LedgerKind.ADJUST && it.sourceId == TimeBank.PERIOD_CARRY_SOURCE_ID) &&
            dayOf(it.at) == d
    }.sumOf { it.minutes }.coerceAtMost(0)
}

/** Spent minutes netted over the whole window (a later-day refund still nets); floored once, like Paid-by. */
internal fun spentNet(
    rows: List<LedgerEntryEntity>, days: List<LocalDate>, dayOf: (Long) -> LocalDate,
): Int {
    val week = days.map { it.toEpochDay() }.toSet()
    return (-rows.filter {
        (it.kind == LedgerKind.SPEND || it.kind == LedgerKind.METER || it.kind == LedgerKind.ADJUST) &&
            !(it.kind == LedgerKind.ADJUST && it.sourceId == TimeBank.PERIOD_CARRY_SOURCE_ID) &&
            dayOf(it.at).toEpochDay() in week
    }.sumOf { it.minutes }).coerceAtLeast(0)
}

/** Minutes left on lots that expired inside the week: they may have been earned before it. */
internal fun expiredUnused(
    rows: List<LedgerEntryEntity>, days: List<LocalDate>, nowMs: Long, dayOf: (Long) -> LocalDate,
): Int {
    val week = days.map { it.toEpochDay() }.toSet()
    return rows.filter { e ->
        val exp = e.expiresAt ?: return@filter false
        e.remaining > 0 && exp <= nowMs && dayOf(exp).toEpochDay() in week
    }.sumOf { it.remaining }
}

/** What the week paid besides habit check-ins. */
internal data class WeekPaid(val tasks: Int, val comeback: Int, val borrowed: Int, val lump: Int, val habits: Int)

/** Headline earned = Paid-by components (per-source floored), so the two figures can never diverge. */
internal fun earnedHeadline(paid: WeekPaid): Int = paid.habits + paid.tasks + paid.comeback + paid.lump

internal fun paidByWeek(
    rows: List<LedgerEntryEntity>, days: List<LocalDate>, dayOf: (Long) -> LocalDate,
): WeekPaid {
    val week = days.map { it.toEpochDay() }.toSet()
    fun inWeek(at: Long) = dayOf(at).toEpochDay() in week
    // UNDO rows carry negative minutes (TimeBank.reverse inserts -net), so magnitude is -sum.
    // Attribute undo to comeback first per source: an undone comeback must not drag habits.
    val habitRows = rows.filter { inWeek(it.at) && (it.sourceId ?: -1L) >= 0 && (
        it.kind == LedgerKind.EARN_HABIT || it.kind == LedgerKind.COMEBACK ||
            (it.kind == LedgerKind.UNDO && it.sourceKind == OwnerKind.HABIT)
        ) }
    var habitsNet = 0
    var comebackNet = 0
    for ((_, group) in habitRows.groupBy { it.sourceId }) {
        val habitEarn = group.filter { it.kind == LedgerKind.EARN_HABIT }.sumOf { it.minutes }
        val comebackEarn = group.filter { it.kind == LedgerKind.COMEBACK }.sumOf { it.minutes }
        val undoMag = -group.filter { it.kind == LedgerKind.UNDO }.sumOf { it.minutes }
        val undoToC = minOf(undoMag, comebackEarn)
        comebackNet += comebackEarn - undoToC
        habitsNet += maxOf(0, habitEarn - (undoMag - undoToC))
    }
    return WeekPaid(
        tasks = rows.filter {
            it.kind == LedgerKind.EARN_TASK || (it.kind == LedgerKind.UNDO && it.sourceKind == OwnerKind.TASK)
        }.filter { inWeek(it.at) }.sumOf { it.minutes }.coerceAtLeast(0),
        comeback = comebackNet.coerceAtLeast(0),
        // Advances only: a repayment row (positive) must not shrink what credit paid for this week.
        borrowed = -rows.filter { it.kind == LedgerKind.BORROW && it.minutes < 0 && inWeek(it.at) }.sumOf { it.minutes },
        // The all-done lump sums on the day pseudo-source, negative so it never matches a check-in;
        // its UNDO reversals are the same source, so they net like the task rule above.
        lump = rows.filter {
            it.sourceKind == OwnerKind.HABIT && (it.kind == LedgerKind.EARN_HABIT || it.kind == LedgerKind.UNDO) &&
                (it.sourceId ?: 0L) < 0
        }.filter { inWeek(it.at) }.sumOf { it.minutes }.coerceAtLeast(0),
        habits = habitsNet.coerceAtLeast(0),
    )
}

/** Ledger-paid minutes per habit, per-source floored exactly like paidByWeek, so the
 *  rendered habit lines + deleted remainder always sum to paid.habits (the headline). */
internal fun habitPaidLines(
    rows: List<LedgerEntryEntity>, days: List<LocalDate>, dayOf: (Long) -> LocalDate,
    habitOfSource: Map<Long, Long>, names: Map<Long, String>,
): List<Pair<String, Int>> {
    val week = days.map { it.toEpochDay() }.toSet()
    fun inWeek(at: Long) = dayOf(at).toEpochDay() in week
    val habitRows = rows.filter { inWeek(it.at) && (it.sourceId ?: -1L) >= 0 && (
        it.kind == LedgerKind.EARN_HABIT || it.kind == LedgerKind.COMEBACK ||
            (it.kind == LedgerKind.UNDO && it.sourceKind == OwnerKind.HABIT)
        ) }
    val perHabit = mutableMapOf<Long, Int>()
    for ((sourceId, group) in habitRows.groupBy { it.sourceId }) {
        val habitId = habitOfSource[sourceId] ?: continue
        val habitEarn = group.filter { it.kind == LedgerKind.EARN_HABIT }.sumOf { it.minutes }
        val comebackEarn = group.filter { it.kind == LedgerKind.COMEBACK }.sumOf { it.minutes }
        val undoMag = -group.filter { it.kind == LedgerKind.UNDO }.sumOf { it.minutes }
        val undoToC = minOf(undoMag, comebackEarn)
        val net = maxOf(0, habitEarn - (undoMag - undoToC))
        if (net > 0) perHabit[habitId] = (perHabit[habitId] ?: 0) + net
    }
    return perHabit.map { (habitId, min) -> (names[habitId] ?: "?") to min }
        .filter { it.second > 0 }
        .sortedByDescending { it.second }
}

/** One week at a glance: earned against spent, then check-ins and tasks per day. No scores. */
@Composable
fun StatsScreen() {
    val sl = ServiceLocator
    val today = remember { sl.clock.today() }
    val days = remember { (DAYS - 1 downTo 0).map { today.minusDays(it.toLong()) } }
    // Null on the first frame: a default Settings() would paint "N vacation days" a frame early.
    val settings by remember { sl.settings.settings }.collectAsState(initial = null)
    val windowStartMs = remember { sl.clock.startOfDay(days.first()) }
    val tomorrowStartMs = remember { sl.clock.startOfDay(today.plusDays(1)) }
    val since = remember(settings) { statsSince(windowStartMs, settings ?: Settings()) }
    val ledger by remember(since) { sl.db.ledgerDao().observeSince(since) }.collectAsState(initial = emptyList())
    val completed by remember { sl.db.taskDao().observeCompleted(500) }.collectAsState(initial = emptyList())
    val rawUses by remember { sl.db.meterUseDao().observeRawSince(windowStartMs, tomorrowStartMs) }.collectAsState(initial = emptyList())
    val checkIns by produceState(emptyMap<Long, Int>(), ledger.size) {
        value = days.associate { d -> d.toEpochDay() to sl.db.checkInDao().forDay(d.toEpochDay()).size }
    }
    val answered by produceState(emptyMap<Long, Int>(), ledger.size) {
        value = NagHistory.rateFor(days.map { it.toEpochDay() })
    }
    val weekCheckIns by produceState(emptyList<com.earnd.app.data.entity.CheckInEntity>(), ledger.size) {
        // Widen by the backfill horizon (1 day, TodayScreen:119) and bucket by `at` like paid.habits:
        // a yesterday-backfill has epochDay = atDay - 1, so an epochDay window alone drops it while
        // its `at` is still in-window and it reads as "deleted". Widen further if the horizon grows.
        value = sl.db.checkInDao().between(days.first().minusDays(1).toEpochDay(), today.toEpochDay())
            .filter { it.at >= windowStartMs && it.at < tomorrowStartMs }
    }
    val habitNames by produceState(emptyMap<Long, String>(), ledger.size) {
        value = sl.db.habitDao().all().associate { it.id to it.name }
    }
    val allDone by produceState(0, ledger.size) {
        value = sl.db.sessionDao().countSince(SessionReason.ALL_DONE, sl.clock.startOfDay(days.first()))
    }
    val regularity by produceState<Regularity.Summary?>(null, ledger.size, settings?.wakeStartedAt) {
        value = Regularity.summary(sl.settings.rawDays("wake.at."), sl.clock.zone(), today)
    }
    val earnedPerDay = earnedByDay(ledger, days, sl.clock::localDate)
    val spentPerDay = spentByDay(ledger, days, sl.clock::localDate)
    val tasksByDay = days.associate { d ->
        d.toEpochDay() to completed.count { t -> t.completedAt?.let { sl.clock.localDate(it) } == d }
    }
    val screenByDay = days.associate { d ->
        d.toEpochDay() to (rawUses.filter { sl.clock.localDate(it.at) == d }.sumOf { it.rawMs } / 60_000).toInt()
    }
    val p = Earnd.palette
    val spent = spentNet(ledger, days, sl.clock::localDate)
    val byHabit = habitPaidLines(ledger, days, sl.clock::localDate, weekCheckIns.associate { it.id to it.habitId }, habitNames)
    val paidHabits = if (byHabit.size > 4) byHabit.take(3) + (stringResource(R.string.stats_paid_other) to byHabit.drop(3).sumOf { it.second })
    else byHabit
    val paid = paidByWeek(ledger, days, sl.clock::localDate)
    val earned = earnedHeadline(paid)
    val paidTasks = paid.tasks
    val paidComeback = paid.comeback
    val paidLump = paid.lump
    val borrowed = paid.borrowed
    val nowMs = sl.clock.now()
    val expiredUnused = expiredUnused(ledger, days, nowMs, sl.clock::localDate)
    val showPaidBy = paidHabits.isNotEmpty() || paid.habits > 0 || paidTasks > 0 || paidComeback > 0 || borrowed > 0 || paidLump > 0
    val deletedHabitMin = (paid.habits - byHabit.sumOf { it.second }).coerceAtLeast(0)
    val topPaid = listOf(1, paidHabits.maxOfOrNull { it.second } ?: 0, deletedHabitMin, paidTasks, paidComeback, paidLump).max()
    val vacationDays = settings?.let { s -> days.count { s.onVacation(it.toEpochDay()) } } ?: 0
    val exceptions = exceptionsRes(allDone, vacationDays)
    val context = LocalContext.current

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Text(stringResource(R.string.home_tab_stats), style = com.earnd.app.ui.theme.ScreenTitleStyle, modifier = Modifier.padding(top = 16.dp))
        Text(stringResource(R.string.stats_this_week), style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.padding(top = 2.dp))
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Figure(formatMinutes(earned), stringResource(R.string.stats_earned), p.amber, Modifier.weight(1f))
            Figure(formatMinutes(spent), stringResource(R.string.stats_spent), p.text, Modifier.weight(1f))
            Figure("${checkIns.values.sum()}", stringResource(R.string.stats_check_ins), p.muted, Modifier.weight(0.8f), big = false)
            Figure("${tasksByDay.values.sum()}", stringResource(R.string.stats_tasks), p.muted, Modifier.weight(0.6f), big = false)
        }

        SectionTitle(stringResource(R.string.stats_section_earned_spent))
        Legend(hasEarned = earned > 0, hasSpent = spent > 0)
        PairedBars(days, earnedPerDay, spentPerDay, today)
        // Bars with nothing in them say nothing: name the empty week instead of leaving a blank frame.
        if (earned == 0 && spent == 0) {
            Text(
                stringResource(R.string.stats_week_empty),
                style = MaterialTheme.typography.bodySmall, color = p.muted,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        if (showPaidBy) {
            SectionTitle(stringResource(R.string.stats_section_paid_by))
            Text(stringResource(R.string.stats_paid_hint), style = MaterialTheme.typography.bodySmall, color = p.muted)
            paidHabits.forEach { (name, min) -> PaidRow(name, min, topPaid, p.amber) }
            if (deletedHabitMin > 0) PaidRow(stringResource(R.string.stats_paid_deleted), deletedHabitMin, topPaid, p.amber)
            if (paidLump > 0) PaidRow(stringResource(R.string.stats_paid_alldone), paidLump, topPaid, p.amber)
            if (paidTasks > 0) PaidRow(stringResource(R.string.stats_paid_tasks), paidTasks, topPaid, p.amber)
            if (paidComeback > 0) PaidRow(stringResource(R.string.stats_paid_comeback), paidComeback, topPaid, p.amber)
            if (borrowed > 0) PaidRow(stringResource(R.string.stats_paid_borrowed), borrowed, topPaid, p.secondary)
            if (expiredUnused > 0) {
                Num(stringResource(R.string.stats_expired_unused, expiredUnused), Modifier.padding(top = 12.dp), color = p.secondary)
            }
        }

        if (settings != null && exceptions != 0) {
            // Only the components that happened: "0 vacation days" is noise, and "1 all-done
            // unlocks" needs the plural it never had.
            val parts = buildList {
                if (allDone > 0) add(pluralStringResource(R.plurals.stats_exceptions_unlocks, allDone, allDone))
                if (vacationDays > 0) add(pluralStringResource(R.plurals.stats_exceptions_vacation, vacationDays, vacationDays))
            }
            Text(
                stringResource(R.string.stats_exceptions_line, parts.joinToString(" · ")),
                style = MaterialTheme.typography.bodySmall, color = p.muted,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        val shareText = shareWeekText(
            stringResource(R.string.stats_share_self_reported),
            stringResource(R.string.stats_earned) to earned,
            stringResource(R.string.stats_spent) to spent,
            stringResource(R.string.stats_share_expired) to if (showPaidBy) expiredUnused else 0,
            stringResource(R.string.stats_paid_borrowed) to borrowed,
            stringResource(R.string.stats_paid_comeback) to paidComeback,
            stringResource(R.string.stats_share_all_done) to allDone,
            stringResource(R.string.stats_share_vacation) to vacationDays,
            stringResource(R.string.stats_row_check_ins) to checkIns.values.sum(),
            stringResource(R.string.stats_row_tasks) to tasksByDay.values.sum(),
        )
        TextButton(onClick = {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            context.startActivity(Intent.createChooser(send, null))
        }, modifier = Modifier.padding(top = 4.dp)) {
            Text(stringResource(R.string.stats_share_week))
        }

        // A week with nothing done would print a heading and seven weekday labels over no rows.
        val doneTotal = checkIns.values.sum() + tasksByDay.values.sum() + answered.values.sum() + screenByDay.values.sum()
        if (doneTotal > 0) {
            SectionTitle(stringResource(R.string.stats_section_done_per_day))
            Text(stringResource(R.string.stats_done_per_day_hint), style = MaterialTheme.typography.bodySmall, color = p.muted)
            DayGrid(days, today, listOf(
                stringResource(R.string.stats_row_check_ins) to checkIns,
                stringResource(R.string.stats_row_tasks) to tasksByDay,
                stringResource(R.string.stats_row_answered) to answered,
                stringResource(R.string.stats_screen_time_row) to screenByDay,
            ))
        }

        regularity?.let { r ->
            SectionTitle(stringResource(R.string.stats_regularity_title))
            val median = com.earnd.app.domain.DateTimeFormats.current.formatTime(r.medianMinuteOfDay)
            // A zero spread means every wake-up landed on the same minute: "usually within 0 min"
            // reads as missing data, so name the exact day count instead.
            Text(
                if (r.spreadMin == 0) stringResource(R.string.stats_regularity_line_exact, median, r.days)
                else stringResource(R.string.stats_regularity_line, median, r.spreadMin, r.days),
                style = MaterialTheme.typography.bodySmall, color = p.muted,
            )
        }

        MeterSection(DAYS)

        HorizontalDivider(Modifier.padding(top = 20.dp), color = p.divider)
        ScreenTimeSection()
        Spacer(Modifier.height(24.dp))
    }
}

/** Three-letter weekday so long names like "domingo" never wrap. */
private fun dayLabel(d: LocalDate): String =
    d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()).trimEnd('.').take(3)
        .replaceFirstChar { it.titlecase(Locale.getDefault()) }

@Composable
private fun Figure(value: String, label: String, color: Color, modifier: Modifier, big: Boolean = true) {
    Column(modifier) {
        Text(value, style = NumberStyle.copy(fontSize = if (big) 20.sp else 13.sp, lineHeight = if (big) 24.sp else 16.sp), color = color, maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Earnd.palette.secondary, maxLines = 1)
    }
}

@Composable
private fun Legend(hasEarned: Boolean, hasSpent: Boolean) {
    // A legend for one series is decoration: with both present it is the only thing telling the
    // two bar colours apart, which is when it earns its space.
    if (!hasEarned || !hasSpent) return
    val p = Earnd.palette
    Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (hasEarned) {
            Box(Modifier.width(10.dp).height(10.dp).background(p.amber))
            Text(stringResource(R.string.stats_earned), style = MaterialTheme.typography.labelSmall, color = p.secondary, modifier = Modifier.padding(start = 4.dp))
        }
        if (hasEarned && hasSpent) Spacer(Modifier.width(14.dp))
        if (hasSpent) {
            Box(Modifier.width(10.dp).height(10.dp).background(p.secondary))
            Text(stringResource(R.string.stats_spent), style = MaterialTheme.typography.labelSmall, color = p.secondary, modifier = Modifier.padding(start = 4.dp))
        }
    }
}

/** The chart and the "Done per day" table share one column model: this leading label width and
 *  seven equal cells, so a bar sits exactly over the table column it belongs to. */
private val GridLabelWidth = 96.dp

@Composable
private fun PairedBars(days: List<LocalDate>, earned: Map<Long, Int>, spent: Map<Long, Int>, today: LocalDate) {
    val p = Earnd.palette
    val max = (earned.values + spent.values).maxOrNull()?.coerceAtLeast(1) ?: 1
    Column(Modifier.fillMaxWidth()) {
        // The same leading label column and equal-width cells as DayGrid below, so every bar
        // sits exactly over its table column.
        Row(Modifier.fillMaxWidth().height(104.dp), verticalAlignment = Alignment.Bottom) {
            Spacer(Modifier.width(GridLabelWidth))
            days.forEach { d ->
                val e = earned[d.toEpochDay()] ?: 0
                val s = spent[d.toEpochDay()] ?: 0
                val desc = stringResource(R.string.stats_day_desc, dayLabel(d), e, s)
                Column(Modifier.weight(1f).padding(horizontal = 3.dp).semantics { contentDescription = desc }) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
                        // The value rides the bar it belongs to, so a small day reads as a small
                        // bar with its number on top instead of a number floating at the top of
                        // the column with no visible owner. Both series are numbered: the spent
                        // bar's colour alone can't be read at a glance.
                        val eh = (84f * e / max).dp
                        val sh = (84f * s / max).dp
                        if (e > 0 && s > 0) {
                            Bar("$e", eh, p.amberFill, Modifier.weight(1f), labelColor = p.amber)
                            Bar("$s", sh, p.secondary, Modifier.weight(1f))
                        } else if (e > 0) {
                            Bar("$e", eh, p.amberFill, Modifier.fillMaxWidth(), labelColor = p.amber)
                        } else if (s > 0) {
                            Bar("$s", sh, p.secondary, Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
        // One solid baseline instead of a stub per empty day, which read as a dashed axis.
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.divider))
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(GridLabelWidth))
            days.forEach { d ->
                val isToday = d == today
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        dayLabel(d), maxLines = 1, modifier = Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal),
                        color = if (isToday) p.text else p.secondary,
                    )
                }
            }
        }
    }
}

/** One bar with its value riding on top; large fills use amberFill while numerals stay amber. */
@Composable
private fun PaidRow(label: String, minutes: Int, top: Int, color: Color) {
    Column(Modifier.padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Num(stringResource(R.string.stats_paid_min, minutes), color = color)
        }
        Spacer(Modifier.height(4.dp))
        Box(Modifier.fillMaxWidth((minutes.toFloat() / top).coerceIn(0.02f, 1f)).height(3.dp).background(color, RectangleShape))
    }
}

@Composable
private fun Bar(label: String, height: Dp, color: Color, modifier: Modifier = Modifier, labelColor: Color = color) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Num(label, color = labelColor, style = NumberStyle.copy(fontSize = 12.sp))
        Box(Modifier.fillMaxWidth().height(height).background(color, RectangleShape))
    }
}

/** A compact table: one row per metric, one column per day, today highlighted. */
@Composable
private fun DayGrid(days: List<LocalDate>, today: LocalDate, rows: List<Pair<String, Map<Long, Int>>>) {
    val p = Earnd.palette
    val labelWidth = GridLabelWidth
    Row(Modifier.fillMaxWidth()) {
        Spacer(Modifier.width(labelWidth))
        days.forEach { d ->
            Text(
                dayLabel(d), Modifier.weight(1f), textAlign = TextAlign.Center, maxLines = 1,
                style = MaterialTheme.typography.labelSmall, color = if (d == today) p.text else p.secondary,
            )
        }
    }
    rows.filter { (_, values) -> values.values.any { it > 0 } }.forEach { (label, values) ->
        HorizontalDivider(color = p.divider)
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.width(labelWidth), style = MaterialTheme.typography.bodySmall, color = p.secondary, maxLines = 1)
            days.forEach { d ->
                val v = values[d.toEpochDay()] ?: 0
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Num(if (v == 0) "0" else "$v", color = if (v == 0) p.muted else p.text)
                }
            }
        }
    }
}
