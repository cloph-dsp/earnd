package com.earnd.app.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.domain.SalvagePreview
import com.earnd.app.domain.localDate
import com.earnd.app.domain.startOfDay
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.RowDivider
import kotlinx.coroutines.flow.first

/** Today's earnings by kind, the purse lot by lot, and the overnight salvage estimate. */
private data class BankDetailData(
    val base: Int,
    val bonus: Int,
    val lots: List<ReserveLotLine>,
    val salvage: SalvagePreview,
)

/** Read-only: where the minutes came from. A bonus is named as such and never counted into spendable. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BankDetailScreen(onBack: () -> Unit) {
    val sl = ServiceLocator
    val balance by remember { sl.timeBank.observeBalance() }.collectAsState(initial = null)
    val settings by remember { sl.settings.settings }.collectAsState(initial = null)
    // Every ledger write refreshes the page; the bank owns the writes, this only reads along.
    val ledgerTick by remember { sl.db.ledgerDao().observeRecent(1) }.collectAsState(initial = emptyList())
    val detail by produceState<BankDetailData?>(null, ledgerTick) {
        val now = sl.clock.now()
        val start = sl.clock.startOfDay(sl.clock.localDate(now))
        val end = sl.clock.startOfDay(sl.clock.localDate(now).plusDays(1))
        val rows = sl.db.ledgerDao().observeSince(start).first().filter { it.at in start until end }
        value = BankDetailData(
            // UNDO rows carry -net of their source: a source's base and premium minutes come back as
            // one negative row, so it lands on the earned line. Earned plus bonuses then equals the
            // ledger's netEarnedSince (the sum HabitService and the reserve themselves use).
            base = rows.filter {
                it.kind == LedgerKind.EARN_HABIT || it.kind == LedgerKind.EARN_TASK || it.kind == LedgerKind.UNDO
            }.sumOf { it.minutes },
            bonus = rows.filter { it.kind == LedgerKind.EARN_BONUS || it.kind == LedgerKind.COMEBACK }
                .sumOf { it.minutes },
            lots = reserveLotLines(sl.db.ledgerDao().reserveLots(now), now),
            // The sweep's own reads (watermark, carry, cap), never a second derivation.
            salvage = sl.timeBank.salvagePreview(now),
        )
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.home_bank_detail_title), Modifier.semantics { heading() }) }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.common_back)) }
        })
    }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val b = balance
            if (b == null) {
                Num("—")
            } else {
                Num(stringResource(R.string.home_bank_detail_spendable, b.spendable), color = Earnd.palette.text)
                // A locked purse spends less than it holds: name the part that waits for the day.
                if (b.minutes > b.spendable) Text(
                    stringResource(R.string.home_bank_detail_reserve_lock, b.minutes - b.spendable),
                    style = MaterialTheme.typography.bodySmall, color = Earnd.palette.secondary,
                )
                Num(stringResource(R.string.home_bank_detail_earned, detail?.base ?: 0))
                Num(stringResource(R.string.home_bank_detail_bonus, detail?.bonus ?: 0))
                Text(
                    stringResource(R.string.home_bank_detail_bonus_note),
                    style = MaterialTheme.typography.bodySmall, color = Earnd.palette.muted,
                )
                if (b.nextExpiryAt != null && b.minutesExpiringNext > 0) {
                    Num(stringResource(R.string.home_bank_expire_at, b.minutesExpiringNext, formatWeekdayTime(b.nextExpiryAt)), color = Earnd.palette.secondary)
                }
                val reset = settings?.resetPeriod
                if (b.debt > 0 && reset != null) {
                    Num(stringResource(
                        if (reset != ResetPeriod.ROLLING) R.string.home_bank_debt_dormant else R.string.home_bank_debt,
                        b.debt,
                    ), color = Earnd.palette.red)
                }
                RowDivider()
                Text(
                    stringResource(R.string.home_bank_detail_reserve),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp),
                    color = Earnd.palette.secondary,
                    modifier = Modifier.semantics { heading() },
                )
                val lots = detail?.lots.orEmpty()
                if (detail != null && lots.isEmpty()) Num(stringResource(R.string.home_bank_reserve_zero))
                lots.forEach { lot ->
                    Num(pluralStringResource(R.plurals.home_bank_reserve_lot_days, lot.daysLeft, lot.minutes, lot.daysLeft))
                }
                detail?.salvage?.let { s ->
                    Num(stringResource(R.string.home_bank_detail_salvage, s.minutes, s.headroom, s.cap), color = Earnd.palette.secondary)
                }
            }
        }
    }
}
