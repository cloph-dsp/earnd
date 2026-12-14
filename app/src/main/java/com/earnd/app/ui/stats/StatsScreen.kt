package com.earnd.app.ui.stats

import android.content.Intent
import android.util.Log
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.domain.TimeBank
import com.earnd.app.domain.WakeDay
import com.earnd.app.domain.localDate
import com.earnd.app.domain.startOfDay
import com.earnd.app.domain.today
import com.earnd.app.ui.common.SectionTitle
import com.earnd.app.ui.common.formatCount
import com.earnd.app.ui.common.formatMinutes
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.NumberStyle
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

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
    "${earned.first}: ${formatCount(earned.second)} min",
    "${spent.first}: ${formatCount(spent.second)} min",
    "${expired.first}: ${formatCount(expired.second)} min",
    "${borrowed.first}: ${formatCount(borrowed.second)} min",
    "${comeback.first}: ${formatCount(comeback.second)} min",
    "${allDone.first}: ${formatCount(allDone.second)}",
    "${vacation.first}: ${formatCount(vacation.second)}",
    "${checkIns.first}: ${formatCount(checkIns.second)}",
    "${tasks.first}: ${formatCount(tasks.second)}",
).joinToString("\n")

/**
 * Earliest row the week needs. A lot can expire inside the week, so the window widens by the
 * longest lifetime a stored row may still carry: the old 14-day rolling window, which a document
 * written before minutes died at midnight still holds. Every other mode keeps one spare day, the
 * longest a lot can outlive the midnight it was earned on.
 */
internal fun statsSince(weekStartMs: Long, s: Settings): Long =
    weekStartMs - when (s.resetPeriod) {
        ResetPeriod.ROLLING -> Settings.STATS_ROLLING_LOOKBACK_HOURS * 3_600_000L
        else -> 24 * 3_600_000L
    }

/** Earned minutes per day (habits, tasks, comeback, net of undo); a day never goes negative. */
internal fun earnedByDay(
    rows: List<LedgerEntryEntity>, days: List<LocalDate>, dayOf: (Long) -> LocalDate,
): Map<Long, Int> = days.associate { d ->
    d.toEpochDay() to rows.filter {
        (it.kind == LedgerKind.EARN_HABIT || it.kind == LedgerKind.EARN_TASK || it.kind == LedgerKind.EARN_BONUS ||
            it.kind == LedgerKind.COMEBACK || it.kind == LedgerKind.UNDO) &&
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

/**
 * Minutes left on lots that expired inside the week: they may have been earned before it. Reserve
 * rows are the salvage of those same minutes, so counting them here would bill one expiry twice.
 */
internal fun expiredUnused(
    rows: List<LedgerEntryEntity>, days: List<LocalDate>, nowMs: Long, dayOf: (Long) -> LocalDate,
): Int {
    val week = days.map { it.toEpochDay() }.toSet()
    return rows.filter { e ->
        val exp = e.expiresAt ?: return@filter false
        e.kind != LedgerKind.RESERVE && e.remaining > 0 && exp <= nowMs && dayOf(exp).toEpochDay() in week
    }.sumOf { it.remaining }
}

/** One source's week netted: comeback first, then habits, each floored at zero. */
internal data class SourceNet(val sourceId: Long, val habitNet: Int, val comebackNet: Int)

/**
 * The per-source netting both week figures share, so the rendered habit lines and the headline can
 * never attribute an undo differently. UNDO rows carry negative minutes (TimeBank.reverse inserts
 * -net), so magnitude is -sum; undo is attributed to comeback first: an undone comeback must not
 * drag habits. Negative ids are the all-done pseudo-source and are not a source here.
 */
internal fun perSourceNets(
    rows: List<LedgerEntryEntity>, days: List<LocalDate>, dayOf: (Long) -> LocalDate,
): List<SourceNet> {
    val week = days.map { it.toEpochDay() }.toSet()
    val habitRows = rows.filter { dayOf(it.at).toEpochDay() in week && (it.sourceId ?: -1L) >= 0 && (
        it.kind == LedgerKind.EARN_HABIT || it.kind == LedgerKind.EARN_BONUS || it.kind == LedgerKind.COMEBACK ||
            (it.kind == LedgerKind.UNDO && it.sourceKind == OwnerKind.HABIT)
        ) }
    return habitRows.groupBy { it.sourceId }.map { (sourceId, group) ->
        val habitEarn = group.filter { it.kind == LedgerKind.EARN_HABIT || it.kind == LedgerKind.EARN_BONUS }
            .sumOf { it.minutes }
        val comebackEarn = group.filter { it.kind == LedgerKind.COMEBACK }.sumOf { it.minutes }
        val undoMag = -group.filter { it.kind == LedgerKind.UNDO }.sumOf { it.minutes }
        val undoToC = minOf(undoMag, comebackEarn)
        SourceNet(sourceId ?: 0L, maxOf(0, habitEarn - (undoMag - undoToC)), comebackEarn - undoToC)
    }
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
    // Tasks and the lump floor per sourceId (lump: per negative pseudo-source), like habits:
    // an in-window UNDO of a pre-window completion floors its own source at zero and must not
    // erase a different source's in-window earn. Null sourceId is one group, as before.
    fun flooredBySource(sourceRows: List<LedgerEntryEntity>): Int =
        sourceRows.groupBy { it.sourceId }.values.sumOf { it.sumOf { r -> r.minutes }.coerceAtLeast(0) }
    val nets = perSourceNets(rows, days, dayOf)
    return WeekPaid(
        tasks = flooredBySource(rows.filter {
            it.kind == LedgerKind.EARN_TASK || (it.kind == LedgerKind.UNDO && it.sourceKind == OwnerKind.TASK)
        }.filter { inWeek(it.at) }),
        comeback = nets.sumOf { it.comebackNet }.coerceAtLeast(0),
        // Advances only: a repayment row (positive) must not shrink what credit paid for this week.
        borrowed = -rows.filter { it.kind == LedgerKind.BORROW && it.minutes < 0 && inWeek(it.at) }.sumOf { it.minutes },
        // The all-done lump sums on the day pseudo-source, negative so it never matches a check-in;
        // its UNDO reversals are the same source, so they net like the task rule above.
        lump = flooredBySource(rows.filter {
            it.sourceKind == OwnerKind.HABIT &&
                (it.kind == LedgerKind.EARN_HABIT || it.kind == LedgerKind.EARN_BONUS || it.kind == LedgerKind.UNDO) &&
                (it.sourceId ?: 0L) < 0
        }.filter { inWeek(it.at) }),
        habits = nets.sumOf { it.habitNet }.coerceAtLeast(0),
    )
}

/** Ledger-paid minutes per habit, per-source floored exactly like paidByWeek, so the
 *  rendered habit lines + deleted remainder always sum to paid.habits (the headline). */
internal fun habitPaidLines(
    rows: List<LedgerEntryEntity>, days: List<LocalDate>, dayOf: (Long) -> LocalDate,
    habitOfSource: Map<Long, Long>, names: Map<Long, String>,
): List<Pair<String, Int>> {
    val perHabit = mutableMapOf<Long, Int>()
    for (net in perSourceNets(rows, days, dayOf)) {
        val habitId = habitOfSource[net.sourceId] ?: continue
        if (net.habitNet > 0) perHabit[habitId] = (perHabit[habitId] ?: 0) + net.habitNet
    }
    return perHabit.map { (habitId, min) -> (names[habitId] ?: "?") to min }
        .filter { it.second > 0 }
        .sortedByDescending { it.second }
}

/** Paid-by bar scale: the largest component, so every bar is a share of the top one (no % on screen). */
internal fun paidTop(maxHabitLine: Int, deleted: Int, tasks: Int, comeback: Int, lump: Int, borrowed: Int): Int =
    listOf(1, maxHabitLine, deleted, tasks, comeback, lump, borrowed).max()

/** The week's nets all cancel under a visible per-day bar: the empty-week line would contradict it. */
internal fun showWeekNetsZero(
    earned: Int, spent: Int, borrowed: Int,
    earnedByDay: Map<Long, Int>, spentByDay: Map<Long, Int>,
): Boolean = earned == 0 && spent == 0 && borrowed == 0 && !showWeekEmpty(earned, spent, borrowed, earnedByDay, spentByDay)

/** The empty-week line may only claim emptiness when the nets, every floored day bar,
 *  and borrowed are all zero. */
internal fun showWeekEmpty(
    earned: Int, spent: Int, borrowed: Int,
    earnedByDay: Map<Long, Int>, spentByDay: Map<Long, Int>,
): Boolean = earned == 0 && spent == 0 && borrowed == 0 &&
    earnedByDay.values.sum() == 0 && spentByDay.values.sum() == 0

/** Headline figure size: the big figure's column is 158dp at 360dp wide, and mono at
 *  fontScale 1.3 runs ~0.78dp per sp-glyph, so size buys down with length (12sp floor)
 *  instead of clipping an 11-glyph "16 h 40 min" at 20sp. */
internal fun headlineSpFor(value: String): Int =
    if (value.isEmpty()) 20 else (158f / (value.length * 0.6f * 1.3f)).toInt().coerceIn(12, 20)

/** The floored daily bars diverge from the window headlines by at least 2 minutes on either
 *  series (a 1-minute gap is floor noise): the bars then need a line saying so. */
internal fun showWeekBarsDiverge(
    earned: Int, spent: Int,
    earnedByDay: Map<Long, Int>, spentByDay: Map<Long, Int>,
): Boolean = abs(earned - earnedByDay.values.sum()) >= 2 || abs(spent - spentByDay.values.sum()) >= 2

/** Bar numeral size by rendered length: the dual bar at 360dp is ~12.6dp, a lone bar
 *  ~27dp; 12sp mono at fontScale 1.3 is ~9.4dp/char, so length must buy size down. */
internal fun barSpFor(label: String): Int = when {
    label.length >= 3 -> 8
    label.length == 2 -> 10
    else -> 12
}

/** Check-ins bucketed by the day they were recorded, like Paid-by hours: a backfill made
 *  yesterday but paid today counts in today's column on both figures. */
internal fun checkInsByDay(
    rows: List<CheckInEntity>, days: List<LocalDate>, dayOf: (Long) -> LocalDate,
): Map<Long, Int> {
    val week = days.map { it.toEpochDay() }.toSet()
    val counts = rows.map { dayOf(it.at).toEpochDay() }.filter { it in week }.groupingBy { it }.eachCount()
    return days.associate { d -> d.toEpochDay() to (counts[d.toEpochDay()] ?: 0) }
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
    // Null until Room emits: an empty-list initial would paint false zeros for a frame.
    val ledger by remember(since) { sl.db.ledgerDao().observeSince(since) }.collectAsState(initial = null)
    val completed by remember { sl.db.taskDao().observeCompleted(2000) }.collectAsState(initial = null)
    val rawUses by remember { sl.db.meterUseDao().observeRawSince(windowStartMs, tomorrowStartMs) }.collectAsState(initial = null)
    val answered by produceState(emptyMap<Long, Int>(), ledger?.size) {
        value = runCatching { NagHistory.rateFor(days.map { it.toEpochDay() }) }
            .getOrElse { Log.e("Earnd", "answered rates failed", it); emptyMap() }
    }
    val weekCheckIns by produceState<List<com.earnd.app.data.entity.CheckInEntity>?>(null, ledger?.size) {
        // Widen by the backfill horizon (1 day, TodayScreen:119) and bucket by `at` like paid.habits:
        // a yesterday-backfill has epochDay = atDay - 1, so an epochDay window alone drops it while
        // its `at` is still in-window and it reads as "deleted". Widen further if the horizon grows.
        value = runCatching {
            sl.db.checkInDao().between(days.first().minusDays(1).toEpochDay(), today.toEpochDay())
                .filter { it.at >= windowStartMs && it.at < tomorrowStartMs }
        }.getOrElse { Log.e("Earnd", "week check-ins failed", it); null }
    }
    val checkIns = checkInsByDay(weekCheckIns.orEmpty(), days, sl.clock::localDate)
    val habitNames by produceState<Map<Long, String>?>(null, ledger?.size) {
        value = runCatching { sl.db.habitDao().all().associate { it.id to it.name } }
            .getOrElse { Log.e("Earnd", "habit names failed", it); null }
    }
    // Null until loaded (and on failure): share/exceptions must not show a false 0 while loading.
    val allDone by produceState<Int?>(null, ledger?.size) {
        value = runCatching { sl.db.sessionDao().countSince(SessionReason.ALL_DONE, sl.clock.startOfDay(days.first())) }
            .getOrElse { Log.e("Earnd", "all-done count failed", it); null }
    }
    val regularity by produceState<Regularity.Summary?>(null, ledger?.size, settings?.wakeStartedAt) {
        value = runCatching { Regularity.summary(sl.settings.rawDays(WakeDay.AT_PREFIX), sl.clock.zone(), today) }
            .getOrElse { Log.e("Earnd", "regularity failed", it); null }
    }
    val earnedPerDay = earnedByDay(ledger.orEmpty(), days, sl.clock::localDate)
    val spentPerDay = spentByDay(ledger.orEmpty(), days, sl.clock::localDate)
    val tasksByDay = days.associate { d ->
        d.toEpochDay() to completed.orEmpty().count { t -> t.completedAt?.let { sl.clock.localDate(it) } == d }
    }
    val screenByDay = days.associate { d ->
        d.toEpochDay() to (rawUses.orEmpty().filter { sl.clock.localDate(it.at) == d }.sumOf { it.rawMs } / 60_000).toInt()
    }
    val p = Earnd.palette
    val spent = spentNet(ledger.orEmpty(), days, sl.clock::localDate)
    val byHabit = habitPaidLines(ledger.orEmpty(), days, sl.clock::localDate, weekCheckIns.orEmpty().associate { it.id to it.habitId }, habitNames.orEmpty())
    val paidHabits = if (byHabit.size > 4) byHabit.take(3) + (stringResource(R.string.stats_paid_other) to byHabit.drop(3).sumOf { it.second })
    else byHabit
    val paid = paidByWeek(ledger.orEmpty(), days, sl.clock::localDate)
    val earned = earnedHeadline(paid)
    val paidTasks = paid.tasks
    val paidComeback = paid.comeback
    val paidLump = paid.lump
    val borrowed = paid.borrowed
    val nowMs = sl.clock.now()
    val expiredUnused = expiredUnused(ledger.orEmpty(), days, nowMs, sl.clock::localDate)
    // Loaded gates: figures derive from orEmpty() above, but nothing renders its numbers
    // until its source has emitted — Paid-by also waits for names and check-ins, which is
    // what killed the "?" lines and the false deleted-habit flash.
    val ledgerLoaded = ledger != null
    val paidByLoaded = ledgerLoaded && habitNames != null && weekCheckIns != null
    val doneLoaded = weekCheckIns != null && completed != null && rawUses != null
    val allDoneLoaded = allDone != null
    val allDoneCount = allDone ?: 0
    val showPaidBy = paidHabits.isNotEmpty() || paid.habits > 0 || paidTasks > 0 || paidComeback > 0 || borrowed > 0 || paidLump > 0
    val deletedHabitMin = (paid.habits - byHabit.sumOf { it.second }).coerceAtLeast(0)
    // Borrowed is on the same scale as the rest: it is a component of what paid for the week.
    val topPaid = paidTop(paidHabits.maxOfOrNull { it.second } ?: 0, deletedHabitMin, paidTasks, paidComeback, paidLump, borrowed)
    val weekNetsZero = showWeekNetsZero(earned, spent, borrowed, earnedPerDay, spentPerDay)
    val weekEmpty = showWeekEmpty(earned, spent, borrowed, earnedPerDay, spentPerDay)
    val weekBarsDiverge = showWeekBarsDiverge(earned, spent, earnedPerDay, spentPerDay)
    val vacationDays = settings?.let { s -> days.count { s.onVacation(it.toEpochDay()) } } ?: 0
    val exceptions = exceptionsRes(allDoneCount, vacationDays)
    val context = LocalContext.current

    val scrollState = rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }
    Column(Modifier.fillMaxSize().verticalScroll(scrollState).padding(horizontal = 16.dp)) {
        Text(stringResource(R.string.home_tab_stats), style = com.earnd.app.ui.theme.ScreenTitleStyle, modifier = Modifier.padding(top = 16.dp))
        Text(stringResource(R.string.stats_this_week), style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.padding(top = 2.dp))
        // Two rows of two: a weighted row of four squeezed "1 h 5 min" out of its column at
        // 360dp/fontScale 1.3, and a figure that truncates is a figure that lies.
        if (ledgerLoaded) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Figure(formatMinutes(earned), stringResource(R.string.stats_earned), p.amber, Modifier.weight(1f))
                Figure(formatMinutes(spent), stringResource(R.string.stats_spent), p.text, Modifier.weight(1f))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (weekCheckIns != null) {
                Figure(formatCount(checkIns.values.sum()), stringResource(R.string.stats_check_ins), p.muted, Modifier.weight(1f), big = false)
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (completed != null) {
                Figure(formatCount(tasksByDay.values.sum()), stringResource(R.string.stats_tasks), p.muted, Modifier.weight(1f), big = false)
            } else {
                Spacer(Modifier.weight(1f))
            }
        }

        if (ledgerLoaded) {
            SectionTitle(stringResource(R.string.stats_section_earned_spent), Modifier.semantics { heading() })
            Legend(hasEarned = earned > 0, hasSpent = spent > 0)
            PairedBars(days, earnedPerDay, spentPerDay, today)
            // Bars with nothing in them say nothing: name the empty week instead of leaving a blank frame.
            // A week that nets to zero under a visible bar gets the cancel-out line instead of "no minutes";
            // any other week whose floored bars drift from the headlines by 2+ min gets the floor line.
            val weekLine = when {
                weekEmpty -> stringResource(R.string.stats_week_empty)
                weekNetsZero -> stringResource(R.string.stats_week_nets_zero)
                weekBarsDiverge -> stringResource(R.string.stats_week_bars_floor)
                else -> null
            }
            if (weekLine != null) {
                Text(weekLine, style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.padding(top = 8.dp))
            }
        }

        if (showPaidBy && paidByLoaded) {
            SectionTitle(stringResource(R.string.stats_section_paid_by), Modifier.semantics { heading() })
            Text(stringResource(R.string.stats_paid_hint), style = MaterialTheme.typography.bodySmall, color = p.muted)
            paidHabits.forEach { (name, min) -> PaidRow(name, min, topPaid, p.amber) }
            if (deletedHabitMin > 0) PaidRow(stringResource(R.string.stats_paid_deleted), deletedHabitMin, topPaid, p.amber)
            if (paidLump > 0) PaidRow(stringResource(R.string.stats_paid_alldone), paidLump, topPaid, p.amber)
            if (paidTasks > 0) PaidRow(stringResource(R.string.stats_paid_tasks), paidTasks, topPaid, p.amber)
            if (paidComeback > 0) PaidRow(stringResource(R.string.stats_paid_comeback), paidComeback, topPaid, p.amber)
            if (borrowed > 0) PaidRow(stringResource(R.string.stats_paid_borrowed), borrowed, topPaid, p.secondary)
        }
        // Expiry happens whether or not anything was paid this week: an expiry-only week still
        // shows it, because a zero in the shared summary has to be the same zero as on screen.
        if (expiredUnused > 0) {
            Num(stringResource(R.string.stats_expired_unused, formatCount(expiredUnused)), Modifier.padding(top = 12.dp), color = p.secondary)
        }

        if (settings != null && exceptions != 0) {
            // Only the components that happened: "0 vacation days" is noise, and "1 all-done
            // unlocks" needs the plural it never had.
            val parts = buildList {
                if (allDoneCount > 0) add(pluralStringResource(R.plurals.stats_exceptions_unlocks, allDoneCount, allDoneCount))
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
            stringResource(R.string.stats_share_expired) to expiredUnused,
            stringResource(R.string.stats_paid_borrowed) to borrowed,
            stringResource(R.string.stats_paid_comeback) to paidComeback,
            stringResource(R.string.stats_share_all_done) to allDoneCount,
            stringResource(R.string.stats_share_vacation) to vacationDays,
            stringResource(R.string.stats_row_check_ins) to checkIns.values.sum(),
            stringResource(R.string.stats_row_tasks) to tasksByDay.values.sum(),
        )
        if (settings != null && allDoneLoaded && ledgerLoaded && weekCheckIns != null && completed != null) {
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }
                context.startActivity(Intent.createChooser(send, null))
            }, modifier = Modifier.padding(top = 4.dp)) {
                Text(stringResource(R.string.stats_share_week))
            }
        }

        // A week with nothing done would print a heading and seven weekday labels over no rows.
        val doneTotal = checkIns.values.sum() + tasksByDay.values.sum() + answered.values.sum() + screenByDay.values.sum()
        if (doneLoaded && doneTotal > 0) {
            SectionTitle(stringResource(R.string.stats_section_done_per_day), Modifier.semantics { heading() })
            Text(stringResource(R.string.stats_done_per_day_hint), style = MaterialTheme.typography.bodySmall, color = p.muted)
            DayGrid(days, today, listOf(
                Triple(stringResource(R.string.stats_row_check_ins), checkIns, false),
                Triple(stringResource(R.string.stats_row_tasks), tasksByDay, false),
                Triple(stringResource(R.string.stats_row_answered), answered, true),
                Triple(stringResource(R.string.stats_screen_time_row), screenByDay, false),
            ))
        }

        regularity?.let { r ->
            SectionTitle(stringResource(R.string.stats_regularity_title), Modifier.semantics { heading() })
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

        HorizontalDivider(Modifier.padding(top = 20.dp), color = p.edge)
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
    // One stop per figure: value then label, instead of the reader hearing two loose texts.
    Column(modifier.semantics(mergeDescendants = true) {}) {
        val fontSize = if (big) headlineSpFor(value) else 13
        Text(value, style = NumberStyle.copy(fontSize = fontSize.sp, lineHeight = if (big) (fontSize + 4).sp else 16.sp), color = color, maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Earnd.palette.secondary, maxLines = 1)
    }
}

@Composable
private fun Legend(hasEarned: Boolean, hasSpent: Boolean) {
    // A legend for one series is decoration: with both present it is the only thing telling the
    // two bar colours apart, which is when it earns its space.
    if (!hasEarned || !hasSpent) return
    val p = Earnd.palette
    Row(Modifier.padding(bottom = 8.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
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
        Row(Modifier.fillMaxWidth().height(112.dp), verticalAlignment = Alignment.Bottom) {
            Spacer(Modifier.width(GridLabelWidth))
            days.forEach { d ->
                val e = earned[d.toEpochDay()] ?: 0
                val s = spent[d.toEpochDay()] ?: 0
                val isToday = d == today
                val desc = stringResource(
                    if (isToday) R.string.stats_day_desc_today else R.string.stats_day_desc,
                    dayLabel(d), formatCount(e), formatCount(s),
                )
                // The numerals merge into the one stop: they repeat the same two numbers.
                Column(
                    Modifier.weight(1f).padding(horizontal = 3.dp)
                        .semantics(mergeDescendants = true) { contentDescription = desc },
                ) {
                    // The value rides the bar it belongs to, so a small day reads as a small
                    // bar with its number on top instead of a number floating at the top of
                    // the column with no visible owner. Both series are numbered: the spent
                    // bar's colour alone can't be read at a glance.
                    val eh = (84f * e / max).dp
                    val sh = (84f * s / max).dp
                    if (e > 0 && s > 0) {
                        // Dual: earned rides its bar as before; spent sits outside-right at the
                        // cell edge above its bar, wider than the narrow bar itself, so a
                        // 3-digit numeral is not squeezed onto 12.6dp. Device-verify owed; the
                        // plain stacked-above-pair layout is the fallback if it overlaps.
                        Box(Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
                                Bar("$e", eh, p.amberFill, Modifier.weight(1f), labelColor = p.amber)
                                Box(Modifier.weight(1f).height(sh).background(p.secondary, RectangleShape))
                            }
                            Num(
                                "$s", Modifier.align(Alignment.BottomEnd).padding(bottom = sh),
                                color = p.secondary, style = NumberStyle.copy(fontSize = barSpFor("$s").sp),
                            )
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
                            if (e > 0) {
                                Bar("$e", eh, p.amberFill, Modifier.fillMaxWidth(), labelColor = p.amber)
                            } else if (s > 0) {
                                Bar("$s", sh, p.secondary, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
        // One solid baseline instead of a stub per empty day, which read as a dashed axis.
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.edge))
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(GridLabelWidth))
            days.forEach { d ->
                val isToday = d == today
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        dayLabel(d), maxLines = 1, modifier = Modifier.padding(top = 4.dp).clearAndSetSemantics {},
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
    Column(Modifier.padding(top = 10.dp).semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Num(stringResource(R.string.stats_paid_min, formatCount(minutes)), color = color)
        }
        Spacer(Modifier.height(4.dp))
        // No minimum sliver: a 1-min row beside a 600-min one is 0.17%, and a forced 2% bar
        // says twelve times more than the number beside it. A near-invisible bar is the truth.
        Box(Modifier.fillMaxWidth((minutes.toFloat() / top).coerceIn(0f, 1f)).height(3.dp).background(color, RectangleShape))
    }
}

@Composable
private fun Bar(label: String, height: Dp, color: Color, modifier: Modifier = Modifier, labelColor: Color = color) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Num(label, color = labelColor, style = NumberStyle.copy(fontSize = barSpFor(label).sp))
        Box(Modifier.fillMaxWidth().height(height).background(color, RectangleShape))
    }
}

/** One row's spoken form: the metric label, then each day's value under its weekday, so a
 *  cell never announces a bare number with no day. Percent rows suffix every value. */
private fun dayGridDesc(label: String, days: List<LocalDate>, values: Map<Long, Int>, isPercent: Boolean): String =
    label + "; " + days.joinToString(", ") { d ->
        val v = values[d.toEpochDay()] ?: 0
        "${dayLabel(d)} ${formatCount(v)}${if (isPercent) "%" else ""}"
    }

/** A compact table: one row per metric, one column per day, today highlighted. */
@Composable
private fun DayGrid(days: List<LocalDate>, today: LocalDate, rows: List<Triple<String, Map<Long, Int>, Boolean>>) {
    val p = Earnd.palette
    val labelWidth = GridLabelWidth
    Row(Modifier.fillMaxWidth()) {
        Spacer(Modifier.width(labelWidth))
        days.forEach { d ->
            Text(
                dayLabel(d), Modifier.weight(1f).clearAndSetSemantics {}, textAlign = TextAlign.Center, maxLines = 1,
                style = MaterialTheme.typography.labelSmall, color = if (d == today) p.text else p.secondary,
            )
        }
    }
    rows.filter { (_, values, _) -> values.values.any { it > 0 } }.forEach { (label, values, isPercent) ->
        HorizontalDivider(color = p.edge)
        val desc = dayGridDesc(label, days, values, isPercent)
        // One stop per row; min height rather than a fixed one so a wrapped PT label is not clipped.
        Row(
            Modifier.fillMaxWidth().heightIn(min = 40.dp).semantics(mergeDescendants = true) { contentDescription = desc },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, Modifier.width(labelWidth), style = MaterialTheme.typography.bodySmall, color = p.secondary)
            days.forEach { d ->
                val v = values[d.toEpochDay()] ?: 0
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val text = formatCount(v)
                    Num(
                        text, color = if (v == 0) p.muted else p.text,
                        style = NumberStyle.copy(fontSize = if (text.length >= 4) barSpFor(text).sp else 13.sp),
                    )
                }
            }
        }
    }
}
