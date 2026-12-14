package com.earnd.app.ui.home

import com.earnd.app.domain.UnlockCap
import com.earnd.app.domain.DateTimeFormats
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonDefaults
import com.earnd.app.ui.theme.Chamfer
import com.earnd.app.ui.theme.ChamferPanel
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.NumberStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import com.earnd.app.ui.theme.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.earnd.app.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.DrainRuler
import com.earnd.app.ui.theme.DrainScale
import com.earnd.app.ui.theme.QuietButton
import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.SessionReason
import com.earnd.app.data.entity.UnlockSessionEntity
import com.earnd.app.ui.common.UiFormats
import com.earnd.app.ui.common.formatMinutes
import kotlinx.coroutines.delay

data class BankState(
    val balance: Int,
    val session: UnlockSessionEntity?,
    val hardMode: Boolean,
    val unlockCapMin: Int? = null,
    /** Buying a block before using; off by default, since the meter counts as it goes. */
    val passes: Boolean = false,
    val allDone: Boolean,
    val allDoneUnlock: Boolean,
    val nextExpiryAt: Long? = null,
    val minutesExpiringNext: Int = 0,
    /** Minutes owed from undone check-ins or credit; the next earnings pay it first. */
    val debtMin: Int = 0,
    /** True outside rolling, where earnings bank normally and the debt waits for rolling to resume. */
    val debtDormant: Boolean = false,
    /** Rolling mode: minutes the bank can still advance. */
    val creditMin: Int = 0,
    /** Minutes kept back from expiry, in every reset mode; spent after everything else. */
    val reserveMin: Int = 0,
    /** Minutes earned in the last 7 days (same query as the purse); null until read. */
    val earned7: Int? = null,
    /** True until the balance has been read; the card shows a dash instead of a misleading 0. */
    val loading: Boolean = false,
    /** True while the bought all-done window is still open; the unlock button hides once it closes. */
    val windowOpen: Boolean = false,
    /** True while a habit or task is still left to check in; the earn hint would be a dead instruction otherwise. */
    val hasPendingWork: Boolean = true,
    /** False until the session and (on an all-done day) the window instant are known: the spend row stays hidden instead of flashing then vanishing. */
    val windowKnown: Boolean = true,
    /** The purse lot by lot (minutes and days until each dies), loaded at Today. Empty until read. */
    val reserveLots: List<ReserveLotLine> = emptyList(),
    /** [balance] less a purse locked until the day begins: the hero shows what can be spent now. */
    val spendableMin: Int = balance,
)

/** One reserve lot as the card shows it: how many minutes, and their whole days left (rounded up). */
data class ReserveLotLine(val minutes: Int, val daysLeft: Int)

private const val DAY_MS = 24 * 60 * 60 * 1000L
private const val RESERVE_DAYS_LEFT = 7

/** Live reserve lots as display lines: spent lots drop out, a part-day left rounds up to one day,
 *  and lots sharing that rounded expiry merge into one line — separate lines with the same "dies in
 *  N days" read as the same text twice. */
fun reserveLotLines(lots: List<LedgerEntryEntity>, now: Long): List<ReserveLotLine> =
    lots.filter { it.remaining > 0 }.map { lot ->
        val days = lot.expiresAt?.let { exp ->
            if (exp <= now) 0 else ((exp - now + DAY_MS - 1) / DAY_MS).toInt()
        } ?: RESERVE_DAYS_LEFT
        ReserveLotLine(lot.remaining, days.coerceIn(0, RESERVE_DAYS_LEFT))
    }.groupBy { it.daysLeft }.map { (days, group) -> ReserveLotLine(group.sumOf { it.minutes }, days) }

/** The reserve only salvages minutes from a week with earnings, so an empty purse after a dead week or a week undone into the negative is explained, not silent. Every reset mode has a purse now. */
fun reserveZeroVisible(reserveMin: Int, earned7: Int): Boolean =
    reserveMin == 0 && earned7 <= 0

/** Which rows the closed-window card shows, so the truth table is testable without Compose. */
internal data class BankCardMode(val line: Boolean, val button: Boolean, val spend: Boolean)

internal fun bankCardMode(allDone: Boolean, allDoneUnlock: Boolean, windowOpen: Boolean, windowKnown: Boolean = true): BankCardMode {
    val button = allDoneUnlock && windowOpen
    return BankCardMode(
        line = allDone && allDoneUnlock,
        button = button,
        // Keys on the button, not the line: a closed window still shows the spend row on an all-done day,
        // and with the unlock off the card must not offer what BlockPolicy refuses. While the window
        // state is still loading the spend row is suppressed rather than flashed and withdrawn.
        spend = !button && windowKnown,
    )
}

/** Scale for the drain ruler when no unlock cap is set. */
private const val DRAIN_REFERENCE_MIN = 60

private val SPEND_CHOICES = listOf(5, 10, 15, 30, 60)

/** Weekday + time: a bare time reads as past when the deadline falls tomorrow. */
internal fun formatWeekdayTime(epochMillis: Long): String {
    val zone = java.time.ZoneId.systemDefault()
    val weekday = java.time.Instant.ofEpochMilli(epochMillis)
        .atZone(zone)
        .format(java.time.format.DateTimeFormatter.ofPattern("EEE", DateTimeFormats.current.locale))
    return "$weekday ${UiFormats.value.formatTime(epochMillis, zone)}"
}

@Composable
fun TimeBankCard(
    state: BankState,
    onSpend: (Int) -> Unit,
    onStop: () -> Unit,
    onAllDoneUnlock: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: (Int) -> Unit = {},
    onDetails: () -> Unit = {},
) {
    val p = Earnd.palette
    ChamferPanel(modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val s = state.session
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(s?.id) { while (s != null) { now = System.currentTimeMillis(); delay(30_000) } }
            if (s != null && s.plannedEndAt > now) {
                val leftMs = s.plannedEndAt - now
                val total = (s.plannedEndAt - s.startedAt).coerceAtLeast(1L)
                Text(
                    stringResource(if (s.reason == SessionReason.ALL_DONE) R.string.home_bank_open_window else R.string.home_bank_open_time_left),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp), color = p.secondary,
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("${((leftMs + 59_999) / 60_000).toInt()}", style = NumberStyle.copy(fontSize = 64.sp, lineHeight = 64.sp), color = p.amber)
                    Text(" min", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyLarge, color = p.secondary)
                }
                DrainRuler(leftMs.toFloat() / total)
                Num(stringResource(R.string.home_bank_until, UiFormats.value.formatTime(s.plannedEndAt, java.time.ZoneId.systemDefault())), color = p.secondary)
                if (s.reason == SessionReason.SPEND) {
                    Text(stringResource(R.string.home_bank_unused_back), style = MaterialTheme.typography.bodySmall, color = p.secondary)
                }
                Spacer(Modifier.height(4.dp))
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.home_bank_lock_now)) }
            } else {
                // The hero is the way into the provenance page: one target over the label, number and
                // ruler; the buttons below keep their own taps.
                Column(
                    Modifier.fillMaxWidth().clickable(
                        onClickLabel = stringResource(R.string.home_bank_detail_open),
                        role = Role.Button,
                        onClick = onDetails,
                    ),
                ) {
                    // The unlock cap limits one session, not the bank, so it is not a scale for the balance.
                    val scale = maxOf(DRAIN_REFERENCE_MIN, (state.spendableMin + 29) / 30 * 30)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.home_bank_locked_balance), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp), color = p.secondary)
                        // The hero is the way into the provenance page: a chevron is the only visible mark it has.
                        Icon(Icons.Outlined.ChevronRight, null, tint = p.secondary, modifier = Modifier.size(16.dp))
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(if (state.loading) "—" else "${state.spendableMin}", style = NumberStyle.copy(fontSize = 64.sp, lineHeight = 64.sp), color = p.amber)
                        Text(" min", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyLarge, color = p.secondary)
                    }
                    DrainRuler(state.spendableMin, scale)
                    DrainScale(scale)
                }
                // A locked purse spends less than it holds: say why, here and on the detail page.
                if (state.balance > state.spendableMin) Text(
                    stringResource(R.string.home_bank_reserve_lock, state.balance - state.spendableMin),
                    style = MaterialTheme.typography.bodySmall, color = p.secondary,
                )
                if (state.nextExpiryAt != null && state.minutesExpiringNext > 0) {
                    Num(
                        stringResource(
                            R.string.home_bank_expire_at, state.minutesExpiringNext,
                            // Weekday included: the rolling window can expire tomorrow, and a bare time reads as past.
                            formatWeekdayTime(state.nextExpiryAt),
                        ),
                        color = p.secondary,
                    )
                }
                if (state.debtMin > 0) {
                    Num(
                        stringResource(
                            if (state.debtDormant) R.string.home_bank_debt_dormant else R.string.home_bank_debt,
                            state.debtMin,
                        ),
                        color = p.red,
                    )
                }
                state.reserveLots.forEach { lot ->
                    Num(androidx.compose.ui.res.pluralStringResource(R.plurals.home_bank_reserve_lot_days, lot.daysLeft, lot.minutes, lot.daysLeft), color = p.secondary)
                }
                if (!state.loading && state.earned7?.let { reserveZeroVisible(state.reserveMin, it) } == true) Num(stringResource(R.string.home_bank_reserve_zero), color = p.secondary)
                val mode = bankCardMode(state.allDone, state.allDoneUnlock, state.windowOpen, state.windowKnown)
                if (mode.line) {
                    // Past the cap the window is gone: the line stays, the button does not.
                    Text(stringResource(R.string.home_bank_all_done), style = MaterialTheme.typography.bodyMedium, color = p.secondary)
                }
                if (mode.button) {
                    Spacer(Modifier.height(4.dp))
                    AmberPrimaryButton(onClick = onAllDoneUnlock, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.home_bank_unlock_today)) }
                }
                if (mode.spend) when {
                    state.hardMode -> Text(
                        stringResource(R.string.home_bank_hard_mode),
                        style = MaterialTheme.typography.bodyMedium, color = p.secondary,
                    )
                    state.passes && state.spendableMin >= 5 -> SpendPicker(state.spendableMin, state.unlockCapMin, onSpend)
                    state.creditMin > 0 -> CreditBlock(state.spendableMin, state.creditMin, onOpen)
                    state.passes -> Text(
                        stringResource(R.string.home_bank_short_hint),
                        style = MaterialTheme.typography.bodyMedium, color = p.secondary,
                    )
                    // Metered mode needs no explanation line here: the model is stated on the
                    // Time Bank page, and a static hint spent a line of the card every day.
                    state.spendableMin > 0 -> Unit
                    else -> if (state.hasPendingWork) Text(stringResource(R.string.home_bank_earn_hint), style = MaterialTheme.typography.bodyMedium, color = p.secondary)
                }
            }
        }
    }
}

/** Filled amber "earn time" primary, chamfered like other filled buttons; local so the shared theme stays neutral. */
@Composable
private fun AmberPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val p = Earnd.palette
    androidx.compose.material3.Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 52.dp),
        enabled = enabled,
        shape = Chamfer,
        colors = ButtonDefaults.buttonColors(
            containerColor = p.amberFill,
            contentColor = p.onAmber,
        ),
        content = content,
    )
}

/** Too little banked for the smallest pass: the credit line is the way out, stated plainly and repaid by the next check-ins. */
@Composable
private fun CreditBlock(balance: Int, credit: Int, onOpen: (Int) -> Unit) {
    // The smallest use that clears the 5-minute pass; never more than the bank and credit together.
    val m = minOf(10, balance + credit)
    OutlinedButton(onClick = { onOpen(m) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        // The borrow is stated on the button itself: with 2 banked and 15 of credit this opens 10 and borrows 8.
        Text(stringResource(R.string.home_bank_credit_open, m, (m - balance).coerceAtLeast(0)), style = MaterialTheme.typography.labelLarge)
    }
    Num(stringResource(R.string.home_bank_credit_hint, credit), color = Earnd.palette.secondary)
}

@Composable
private fun SpendPicker(balance: Int, cap: Int?, onSpend: (Int) -> Unit) {
    val p = Earnd.palette
    val options = UnlockCap.choices(SPEND_CHOICES, balance, cap).take(5)
    // One option is no choice: the unlock button already states the amount, and a single
    // full-width chip reads as a focused input field rather than a picker.
    if (options.size == 1) {
        AmberPrimaryButton(onClick = { onSpend(options.first()) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.home_bank_unlock_until, formatMinutes(options.first()), formatWeekdayTime(System.currentTimeMillis() + options.first() * 60_000L)), style = MaterialTheme.typography.labelLarge)
        }
        return
    }
    var pick by remember(balance, cap) { mutableIntStateOf(options.first()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    Text(stringResource(R.string.home_bank_minutes_to_open), style = MaterialTheme.typography.labelSmall, color = p.secondary)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
        options.forEach { m ->
            val sel = m == pick
            Box(
                Modifier.weight(1f).heightIn(min = 52.dp)
                    .background(if (sel) p.amberFill else Color.Transparent)
                    .border(1.dp, if (sel) p.text else p.edge)
                    .selectable(selected = sel, role = Role.RadioButton, onClick = { pick = m }),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (m == balance) stringResource(R.string.home_bank_pick_all) else if (m == options.last() && cap != null) stringResource(R.string.home_bank_pick_max, m) else "$m", style = NumberStyle.copy(fontSize = 13.sp, lineHeight = 16.sp), color = if (sel) p.onAmber else p.secondary)
            }
        }
    }
    AmberPrimaryButton(onClick = { onSpend(pick) }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.home_bank_unlock_until, formatMinutes(pick), formatWeekdayTime(now + pick * 60_000L)), style = MaterialTheme.typography.labelLarge)
    }
}
