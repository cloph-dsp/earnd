package com.earnd.app.widgets

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.action.clickable
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.Balance
import com.earnd.app.domain.DateTimeFormats
import java.time.ZoneId

/** What the 2x1 balance line is made of, in display order: minutes, the purse, the soonest expiry. */
internal sealed interface BalanceWidgetPart {
    data class Minutes(val minutes: Int) : BalanceWidgetPart
    data class Reserve(val minutes: Int) : BalanceWidgetPart
    data class Expiring(val minutes: Int, val atLabel: String) : BalanceWidgetPart
}

/** The line's parts, or just the minutes when the purse is empty and nothing is about to lapse. */
internal fun balanceWidgetParts(minutes: Int, reserve: Int, expiring: Int, expiryLabel: String?): List<BalanceWidgetPart> =
    buildList {
        add(BalanceWidgetPart.Minutes(minutes))
        if (reserve > 0) add(BalanceWidgetPart.Reserve(reserve))
        if (expiring > 0 && expiryLabel != null) add(BalanceWidgetPart.Expiring(expiring, expiryLabel))
    }

/** The figure is what can be spent now, not the whole purse: a locked reserve would otherwise
 *  contradict the lock screen and Today. */
internal fun balanceWidgetParts(balance: Balance?, expiryLabel: String?): List<BalanceWidgetPart> =
    balanceWidgetParts(
        minutes = balance?.spendable ?: 0,
        reserve = balance?.reserve ?: 0,
        expiring = balance?.minutesExpiringNext ?: 0,
        expiryLabel = expiryLabel,
    )

/** Two lines of 15sp mono at fontScale 1.3 in the 226dp interior: ~19 glyphs each. */
internal const val BALANCE_LINE_CHARS = 38

/** The joined line, dropping the expiry part when the whole line would not fit: Glance Text has no
 *  ellipsis, so an over-long line is silently cut mid-word instead of trimmed. The expiry is the
 *  part that can wait for Today. */
internal fun balanceWidgetLine(parts: List<BalanceWidgetPart>, render: (BalanceWidgetPart) -> String): String {
    val all = parts.joinToString(" · ", transform = render)
    if (all.length <= BALANCE_LINE_CHARS) return all
    return parts.filterNot { it is BalanceWidgetPart.Expiring }.joinToString(" · ", transform = render)
}

/** 2x1 widget: the balance at a glance. Read-only; tapping anywhere opens Today. */
class BalanceWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = runCatching { ServiceLocator.timeBank.balance() }.getOrNull()
        provideContent {
            val balance by ServiceLocator.timeBank.observeBalance().collectAsState(initial)
            Content(balance)
        }
    }

    @Composable
    private fun Content(balance: Balance?) {
        val context = LocalContext.current
        val expiryLabel = balance?.nextExpiryAt?.let { DateTimeFormats.current.formatTime(it, ZoneId.systemDefault()) }
        val line = balanceWidgetLine(balanceWidgetParts(balance, expiryLabel)) { part ->
            when (part) {
                is BalanceWidgetPart.Minutes -> context.getString(R.string.widgets_balance_minutes, part.minutes)
                is BalanceWidgetPart.Reserve -> context.getString(R.string.widgets_balance_reserve, part.minutes)
                is BalanceWidgetPart.Expiring -> context.getString(R.string.widgets_balance_expiring, part.minutes, part.atLabel)
            }
        }
        Column(
            modifier = GlanceModifier.fillMaxSize()
                .background(WidgetColors.surface)
                .cornerRadius(4.dp)
                .padding(12.dp)
                .clickable(actionStartActivity(WidgetLinks.home(context)))
                .semantics { contentDescription = line },
        ) {
            Text(
                line,
                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace, color = WidgetColors.onSurface),
                maxLines = 2,
            )
            Spacer(GlanceModifier.height(4.dp))
            Text(
                context.getString(R.string.widgets_balance_name),
                style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = WidgetColors.muted),
                maxLines = 1,
            )
        }
    }
}

class BalanceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BalanceWidget()
}
