package com.earnd.app.blocking

import androidx.compose.material3.TextButton
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import com.earnd.app.ui.theme.DrainRuler
import com.earnd.app.ui.theme.DrainScale
import com.earnd.app.domain.UnlockCap
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.Chamfer
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.QuietButton
import com.earnd.app.ui.theme.Button
import com.earnd.app.ui.theme.OutlinedButton
import com.earnd.app.ui.common.SectionTitle
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import com.earnd.app.ui.theme.Checkbox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Bedtime
import com.earnd.app.ui.theme.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.earnd.app.R
import com.earnd.app.domain.BlockCause
import com.earnd.app.domain.RefuseReason

/** What the gate tells about a metered app: its charge [ratePct] (0 = free). Minutes of use left are derived from the live balance at render. */
data class GateInfo(val ratePct: Int)

/** True when the system turned animations off; then numbers snap instead of tweening. */
@Composable
private fun reducedMotion(): Boolean {
    val ctx = LocalContext.current
    return remember {
        runCatching {
            android.provider.Settings.Global.getFloat(ctx.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}

/** The balance, animated briefly so a check-in visibly pays out. */
@Composable
private fun animatedBalance(balance: Int): Int {
    val v by animateIntAsState(balance, tween(if (reducedMotion()) 0 else 450), label = "balance")
    return v
}

/** Full-screen lock/gate UI. Stateless: takes state and callbacks. */
@Composable
fun LockedScreen(
    cause: BlockCause,
    target: String,
    until: String?,
    ui: LockedUi,
    message: String?,
    onCheckIn: (EarnItem.Habit) -> Unit,
    onTask: (EarnItem.Task) -> Unit,
    onStartSession: (Int) -> Unit,
    onGrace: () -> Unit,
    onHome: () -> Unit,
    gate: GateInfo? = null,
    onOpen: () -> Unit = {},
    onStartDay: () -> Unit = {},
) {
    val confirm = cause == BlockCause.CONFIRM && gate != null
    val bedtime = cause == BlockCause.BEDTIME
    // A degraded meter cannot debit reliably, so spend-side offers stand down; earning still credits.
    val degraded = cause == BlockCause.METER_DEGRADED
    // Smallest session the bank can actually spend plus its credit can cover, else the smallest pass we ask the user to earn.
    val available = PassOffer.available(ui.spendableMinutes, ui.creditMinutes)
    val passes = UnlockCap.choices(LockedViewModel.SESSION_CHOICES, available, ui.unlockCapMin)
    // The smallest pass the bank plus its credit can cover; with less than a pass, whatever is left.
    val need = passes.firstOrNull()
        ?: LockedViewModel.SESSION_CHOICES.first().let { minOf(it, available) }.takeIf { it > 0 }
        ?: LockedViewModel.SESSION_CHOICES.first()
    // The primary action stays earning while the balance itself can pay; credit offers the way out below it.
    val enough = !degraded && !ui.hardMode && ui.spendableMinutes >= need
    val shortfall = (need - ui.spendableMinutes).coerceAtLeast(0)
    // Minutes the purse holds but cannot spend yet: a reserve locked until the day begins. Reported
    // wherever the spendable figure would otherwise read as the whole bank.
    val lockedMin = (ui.balanceMinutes - ui.spendableMinutes).coerceAtLeast(0)
    // Locked money that would already cover the smallest pass: the shortfall is a lock, not a lack.
    val lockedCovered = lockedMin > 0 && ui.balanceMinutes >= need
    // The one earn row (absent at bedtime): most-ignored pending habit first, else the first earnable item — regardless of enough/confirm.
    val habitsPending = ui.items.filterIsInstance<EarnItem.Habit>().sortedByDescending { it.day.comebackMissed }
    val earn: EarnItem? = if (bedtime) null else habitsPending.firstOrNull() ?: ui.items.firstOrNull()
    // Borrowing is the way out only when there is nothing left to earn and the bank alone cannot pay.
    val borrowOnly = !degraded && !ui.hardMode && earn == null && !enough && ui.creditMinutes > 0 && available > 0
    // Credit is refused until the day starts, so with an empty bank the only real way out is the start.
    val wakeOnly = ui.wakePending && !ui.hardMode && ui.spendableMinutes < need
    // Explicit colours: never the theme default (another lane is changing it to neutral).
    val p = Earnd.palette
    val amberColors = ButtonDefaults.buttonColors(containerColor = p.amberFill, contentColor = p.onAmber)
    val neutralColors = ButtonDefaults.buttonColors(containerColor = p.line, contentColor = p.text)
    val shownBalance = animatedBalance(ui.spendableMinutes)

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }).safeDrawingPadding().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (confirm) GateHeader(target, gate!!, shownBalance, if (ui.hardMode) 0 else ui.creditMinutes)
            else Header(cause, target, until, shownBalance, need, enough, if (ui.hardMode) 0 else ui.creditMinutes, ui.wakePending, ui.hardMode, ui.allDoneUnlock, debtMinutes = ui.debtMinutes,
                lockedMin = lockedMin)
            if (message != null) {
                Text(refuseText(message), color = Earnd.palette.red,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            if ((cause == BlockCause.NO_BALANCE || cause == BlockCause.BEDTIME) && ui.attemptsToday > 1) {
                Text(stringResource(R.string.blocking_attempts_session, ui.attemptsToday),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (bedtime) {
                // A zero grace window has nothing to offer: "0 min to wrap up" must never render.
                if (ui.graceMin > 0 && !ui.graceUsed && message != RefuseReason.GRACE_USED) {
                    FilledTonalButton(onGrace, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !ui.busy) { Text(stringResource(R.string.blocking_grace, ui.graceMin)) }
                } else if (ui.graceMin > 0 && ui.graceUsed && message != RefuseReason.GRACE_USED) {
                    Text(stringResource(R.string.blocking_grace_used),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(12.dp))
            } else {
                if (ui.hardMode && !confirm) Text(stringResource(
                    if (ui.allDoneUnlock) R.string.blocking_hard_mode_note else R.string.blocking_hard_mode_note_no_unlock),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // The gate itself is the one way out until the day starts (credit is refused), so it
                // sits above the earn row rather than below it.
                if (wakeOnly) Button(onStartDay, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !ui.busy, colors = amberColors) {
                    Text(stringResource(R.string.blocking_start_day))
                }
                // Exactly one earn row; with nothing to earn, one muted line replaces it.
                when (val e = earn) {
                    is EarnItem.Habit -> EarnRow(e.day.habit.name, habitDetail(e), e.minutes,
                        photo = e.needsPhoto, debtMinutes = ui.debtMinutes, enabled = !ui.busy) { onCheckIn(e) }
                    is EarnItem.Task -> EarnRow(e.title,
                        if (e.overdue) stringResource(R.string.blocking_task_overdue) else
                            stringResource(R.string.blocking_task_today), e.minutes, photo = false,
                        debtMinutes = ui.debtMinutes, enabled = !ui.busy) { onTask(e) }
                    null -> Text(stringResource(when {
                        // One off-sentence: the note above already says when the unlock is off.
                        ui.hardMode -> R.string.blocking_hard_mode_done_closed
                        else -> R.string.blocking_nothing_to_earn
                    }),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when {
                    confirm -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onOpen, Modifier.weight(1f).heightIn(min = 56.dp), colors = amberColors) {
                            Text(stringResource(R.string.blocking_open_gate, target))
                        }
                        OutlinedButton(onHome, Modifier.weight(1f).heightIn(min = 56.dp)) {
                            Text(stringResource(R.string.blocking_go_home))
                        }
                    }
                    wakeOnly -> Unit
                    enough -> Button({ onStartSession(need) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !ui.busy, colors = neutralColors) {
                        Text(stringResource(R.string.blocking_open_pass, target, need))
                    }
                    borrowOnly -> {
                        Button({ onStartSession(need) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !ui.busy, colors = neutralColors) {
                            Text(stringResource(R.string.blocking_open_on_credit, need, shortfall))
                        }
                        Text(stringResource(R.string.blocking_credit_receipt, ui.creditMinutes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Insufficient with an earnable item: the earn row above is the only large action,
                    // so one line says what it buys (hard mode opens by finishing habits, not minutes).
                    // With a locked purse that already covers the pass, earning is not the missing
                    // piece: the lock line says what is (the day's start), not a false shortfall.
                    else -> when {
                        lockedCovered -> Text(
                            stringResource(R.string.home_bank_reserve_lock, lockedMin),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        earn != null && !ui.hardMode -> Text(
                            when {
                                earn.minutes == 0 -> stringResource(R.string.blocking_earn_hint_done)
                                earn.minutes < shortfall -> stringResource(R.string.blocking_earn_hint_partial, earn.minutes, shortfall)
                                else -> stringResource(R.string.blocking_earn_hint, shortfall)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (!degraded && !ui.hardMode && (enough || confirm || borrowOnly)) {
                    // Outside confirm the pass button covers the smallest pass; longer ones stay quiet.
                    SessionChoices(ui, onStartSession,
                        title = if (confirm) stringResource(R.string.blocking_gate_pass) else stringResource(R.string.blocking_use_time),
                        skip = if (confirm) null else need)
                }
                // Spending the reserve is announced: these are minutes kept back from expiry, not fresh earnings.
                // A locked purse is not a pass, so the line only shows when the reserve is actually reachable.
                val reserveReachable = ui.spendableMinutes == ui.balanceMinutes
                val fromReserve = (need - (ui.balanceMinutes - ui.reserveMinutes)).coerceIn(0, ui.reserveMinutes)
                if (!degraded && !confirm && !ui.hardMode && reserveReachable && fromReserve > 0) {
                    Text(stringResource(R.string.blocking_using_reserve, fromReserve),
                        style = MaterialTheme.typography.bodySmall, color = Earnd.palette.amber)
                }
                Spacer(Modifier.height(12.dp))
            }
            if (!confirm) {
                TextButton(onHome, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.blocking_go_home), color = Earnd.palette.secondary)
                }
            }
        }
    }
}

@Composable
private fun progress(item: EarnItem.Habit): String =
    stringResource(R.string.blocking_habit_progress, item.day.done, item.day.required)

/** The user's own cue line if set, else today's progress. */
@Composable
private fun habitDetail(item: EarnItem.Habit): String =
    item.day.habit.reminderMessage?.takeIf { it.isNotBlank() } ?: progress(item)

@Composable
private fun Header(cause: BlockCause, target: String, until: String?, balance: Int, need: Int, enough: Boolean, credit: Int, wakePending: Boolean = false, hardMode: Boolean = false, allDoneUnlock: Boolean = false, debtMinutes: Int = 0, lockedMin: Int = 0) {
    val p = Earnd.palette
    val degraded = cause == BlockCause.METER_DEGRADED
    Column(Modifier.fillMaxWidth().padding(top = 24.dp).semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.Start) {
        Row(
            Modifier.background(p.red, Chamfer).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (cause == BlockCause.BEDTIME) Icons.Outlined.Bedtime else Icons.Outlined.Lock, null,
                tint = p.onRed, modifier = Modifier.size(14.dp))
            Spacer(Modifier.padding(3.dp))
            Text(
                // Bedtime is carried by the headline and the "opens again at" line below: the chip
                // only names what is blocked, so it fits one line (was 345dp against a 270dp chip).
                stringResource(R.string.blocking_title, target),
                style = MaterialTheme.typography.labelLarge, color = p.onRed,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            when {
                degraded -> stringResource(R.string.blocking_meter_degraded)
                cause == BlockCause.BEDTIME -> stringResource(R.string.blocking_bedtime_headline)
                // Hard mode opens by finishing habits, not by minutes: a need headline would promise an exchange that is refused.
                // With the all-done unlock off, finishing habits opens nothing: say so instead of promising the exchange.
                hardMode && allDoneUnlock -> stringResource(R.string.blocking_hard_mode_headline, target)
                hardMode -> stringResource(R.string.blocking_hard_mode_headline_locked, target)
                enough -> stringResource(R.string.blocking_have_headline, balance)
                // With the gate due, the block is not a minute count: it is a day that has not begun.
                wakePending -> stringResource(R.string.blocking_wake_headline)
                else -> stringResource(R.string.blocking_need_headline, need, target)
            },
            style = MaterialTheme.typography.headlineMedium,
        )
        Spacer(Modifier.height(4.dp))
        if (cause == BlockCause.BEDTIME) {
            if (until != null) Text(stringResource(R.string.blocking_bedtime_until, until),
                style = MaterialTheme.typography.bodyMedium, color = p.secondary)
        } else {
            // The headline already states the balance when there is enough; only add it when it is the shortfall.
            // Hard mode has its own headline: a banked-minutes line would contradict "opens by finishing habits".
            if (!enough && !hardMode && !degraded) {
                Text(pluralStringResource(R.plurals.blocking_balance, balance, balance),
                    style = MaterialTheme.typography.bodyMedium, color = p.secondary)
                if (credit > 0) Num(stringResource(R.string.blocking_credit_left, credit), color = p.secondary)
            }
            // A locked purse holds more than it can spend: say where the rest is, or the shortfall
            // above reads as if the minutes were gone.
            if (lockedMin > 0 && !hardMode && !degraded) Text(
                stringResource(R.string.home_bank_reserve_lock, lockedMin),
                style = MaterialTheme.typography.bodySmall, color = p.secondary,
            )
            if (debtMinutes > 0 && !degraded) {
                Num(stringResource(R.string.home_bank_debt, debtMinutes), color = p.secondary)
            }
            // A zero balance draws only an empty bar: the headline and "N minutes banked" already say it.
            if (!hardMode && !degraded && (!wakePending || enough) && balance > 0) {
                DrainRuler(balance, need, Modifier.padding(top = 4.dp))
                // Same ruler shape as Today, so it needs the same scale caption to say what "full" means here.
                DrainScale(need, semanticsLabel = stringResource(R.string.blocking_scale_label, need))
            }
        }
    }
}

@Composable
private fun GateHeader(target: String, gate: GateInfo, balance: Int, credit: Int) {
    val p = Earnd.palette
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.Start) {
        Row(
            Modifier.background(p.amber, Chamfer).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.blocking_gate_badge_app, target),
                style = MaterialTheme.typography.labelLarge, color = p.onAmber)
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.blocking_have_headline, balance), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        // Derived from the live balance, so an earn-row check-in updates the minutes left too.
        val realMinutes = if (gate.ratePct <= 0) null else balance * 100 / gate.ratePct
        Num(
            if (realMinutes == null) stringResource(R.string.blocking_gate_free, 0)
            else stringResource(R.string.blocking_gate_rate_line, rateLabel(gate.ratePct), realMinutes),
            color = p.secondary,
        )
        if (balance <= 0 && credit > 0) Num(stringResource(R.string.blocking_credit_left, credit), color = p.secondary)
    }
}

@Composable
private fun rateLabel(pct: Int): String = when (pct) {
    50 -> stringResource(R.string.blocking_rate_half)
    100 -> stringResource(R.string.blocking_rate_1x)
    200 -> stringResource(R.string.blocking_rate_2x)
    else -> stringResource(R.string.blocking_rate_pct, pct)
}

@Composable
private fun SessionChoices(ui: LockedUi, onStart: (Int) -> Unit, title: String = stringResource(R.string.blocking_use_time), skip: Int? = null) {
    when {
        ui.hardMode -> Unit
        // Chips are sized by spendable minutes alone: a credit-only chip would silently borrow.
        ui.spendableMinutes <= 0 -> Unit
        else -> {
            val all = UnlockCap.choices(LockedViewModel.SESSION_CHOICES, ui.spendableMinutes, ui.unlockCapMin)
            val shown = (all.dropLast(1).take(2) + all.last()).distinct().filter { it != skip }
            if (shown.isNotEmpty()) {
                SectionTitle(title)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    shown.forEach { m ->
                        QuietButton({ onStart(m) }, Modifier.weight(1f), enabled = !ui.busy) {
                            Text(stringResource(R.string.blocking_minutes_short, m))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EarnRow(title: String, detail: String, minutes: Int, photo: Boolean, debtMinutes: Int = 0, enabled: Boolean = true, onClick: () -> Unit) {
    val p = Earnd.palette
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {}.clickable(onClick = onClick, enabled = enabled).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (photo) {
            Icon(Icons.Outlined.CameraAlt, contentDescription = null,
                tint = p.amber, modifier = Modifier.size(16.dp))
        } else {
            // Same outline the task lists draw: the amber "+N" numeral already says this pays.
            Checkbox(false, null)
        }
        Spacer(Modifier.padding(6.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = p.secondary)
        }
        // ALL_DONE reward rows carry no minutes: "+0 min" would read as a paid reward.
        // With rolling debt the gross minutes repay it first, so the row says so instead of promising the full amount.
        if (minutes > 0) Num(
            if (debtMinutes > 0) stringResource(R.string.blocking_plus_minutes_debt, minutes, debtMinutes)
            else stringResource(R.string.blocking_plus_minutes, minutes), color = p.amber,
        )
    }
}

@Composable
private fun refuseText(reason: String): String = when (reason) {
    RefuseReason.HARD_MODE -> stringResource(R.string.blocking_hard_mode_note)
    RefuseReason.NOT_ENOUGH -> stringResource(R.string.blocking_not_enough)
    RefuseReason.WAKE_GATE -> stringResource(R.string.blocking_wake_gate_note)
    RefuseReason.GRACE_USED -> stringResource(R.string.blocking_grace_used)
    RefuseReason.NOT_BEDTIME -> stringResource(R.string.blocking_not_bedtime)
    RefuseReason.WINDOW_CLOSED -> stringResource(R.string.home_refuse_window_closed)
    // Lane A adds the reason; until its constant lands this branch is the only reference to it.
    RefuseReason.RESERVE_LOCKED -> stringResource(R.string.blocking_reserve_locked)
    else -> stringResource(R.string.blocking_try_again)
}

