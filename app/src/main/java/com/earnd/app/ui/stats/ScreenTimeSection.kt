package com.earnd.app.ui.stats

import com.earnd.app.R
import androidx.compose.ui.res.stringResource
import android.content.Intent
import android.util.Log
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.MaterialTheme
import com.earnd.app.ui.theme.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.repeatOnLifecycle
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.startOfDay
import com.earnd.app.domain.today
import com.earnd.app.ui.common.SectionTitle
import com.earnd.app.ui.common.formatMinutes
import com.earnd.app.ui.onboarding.AppPermissions

private const val TOP_APPS = 8

/** Today's screen time from Usage Access: most-used apps and an hour-by-hour chart. */
@Composable
fun ScreenTimeSection() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(AppPermissions.usageAccessOn(context)) }
    var summary by remember { mutableStateOf<UsageSummary?>(null) }
    var resumes by remember { mutableIntStateOf(0) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { resumes++ }
    }
    LaunchedEffect(resumes) {
        granted = AppPermissions.usageAccessOn(context)
        if (granted) {
            val sl = ServiceLocator
            val now = sl.clock.now()
            summary = runCatching { UsageReport.today(context, sl.clock.startOfDay(sl.clock.today()), now) }
                .getOrElse { Log.e("Earnd", "screen time failed", it); null }
        }
    }

    if (!granted) {
        SectionTitle(stringResource(R.string.stats_screen_time_today), Modifier.semantics { heading() })
        Text(
            stringResource(R.string.stats_usage_access_explain),
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(onClick = {
            runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        }, modifier = Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.stats_allow_usage_access)) }
        return
    }
    val s = summary ?: return
    SectionTitle(stringResource(R.string.stats_screen_time_today), Modifier.semantics { heading() })
    Text(stringResource(R.string.stats_on_screen_so_far, formatMinutes(UsageMath.displayedMinutes(s.perApp, TOP_APPS))), style = MaterialTheme.typography.bodyMedium)
    // Nothing recorded yet: the per-app list and the hour chart would be an empty frame under a heading.
    if (s.totalMs <= 0) return
    val top = s.perApp.take(TOP_APPS)
    val max = (top.firstOrNull()?.second ?: 1L).coerceAtLeast(1L)
    val p = com.earnd.app.ui.theme.Earnd.palette
    top.forEach { (pkg, ms) ->
        Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).semantics(mergeDescendants = true) {}) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(UsageReport.label(context, pkg), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                com.earnd.app.ui.theme.Num(formatMinutes((ms / 60_000).toInt()))
            }
            Box(
                Modifier.padding(top = 3.dp).fillMaxWidth(ms.toFloat() / max).height(3.dp)
                    .background(p.muted, RectangleShape),
            )
        }
    }
    val tail = s.perApp.drop(TOP_APPS)
    if (tail.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.stats_more_apps, tail.size), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            com.earnd.app.ui.theme.Num(formatMinutes((tail.sumOf { it.second } / 60_000).toInt()))
        }
    }
    Text(stringResource(R.string.stats_by_hour), style = MaterialTheme.typography.labelSmall, color = p.secondary, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
    // Dead hour-empty branch removed: UsageMath adds the same chunks to perApp and perHour,
    // and this caller only reaches here with totalMs > 0, so perHour cannot be all zero.
    HourBars(s.perHour)
}

@Composable
private fun HourBars(perHour: LongArray) {
    val peak = perHour.maxOrNull() ?: 0L
    val max = peak.coerceAtLeast(1L)
    val peakHour = perHour.indexOfFirst { it == peak }.coerceAtLeast(0)
    val summary = if (peak < 60_000L) {
        // A sub-minute peak would floor to "0 min" beside a clock time; announce the total only.
        stringResource(R.string.stats_by_hour_desc_total, formatMinutes((perHour.sum() / 60_000).toInt()))
    } else {
        stringResource(
            R.string.stats_by_hour_desc,
            "%02d:00".format(peakHour),
            formatMinutes((peak / 60_000).toInt()),
            formatMinutes((perHour.sum() / 60_000).toInt()),
        )
    }
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = summary }) {
        Row(Modifier.fillMaxWidth().height(100.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
            perHour.forEach { v ->
                Box(
                    Modifier.weight(1f).height((80f * v / max).dp)
                        .background(
                            if (v == 0L) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.secondary,
                            RectangleShape,
                        ),
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("00", "06", "12", "18", "24").forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
        }
    }
}
