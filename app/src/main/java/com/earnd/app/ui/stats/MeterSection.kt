package com.earnd.app.ui.stats

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.startOfDay
import com.earnd.app.domain.today
import com.earnd.app.ui.common.SectionTitle
import com.earnd.app.ui.common.formatMinutes
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.Num

/** Minutes of the bank the meter charged per leisure app over the last week. */
@Composable
fun MeterSection(days: Int = 7) {
    val sl = ServiceLocator
    val context = LocalContext.current
    val since = remember { sl.clock.startOfDay(sl.clock.today().minusDays(days - 1L)) }
    val until = remember { sl.clock.startOfDay(sl.clock.today().plusDays(1)) }
    // Null until Room emits: the title stands, the body stays blank (no false "nothing counted").
    val totals by remember { sl.db.meterUseDao().observeTotals(since, until) }.collectAsState(initial = null)
    val labels by produceState(emptyMap<String, String>()) {
        value = runCatching { sl.db.appRuleDao().all().associate { it.key to it.label } }
            .getOrElse { Log.e("Earnd", "meter labels failed", it); emptyMap() }
    }
    SectionTitle(stringResource(R.string.stats_meter_title), Modifier.semantics { heading() })
    val rows = totals ?: return
    if (rows.isEmpty()) {
        Text(stringResource(R.string.stats_meter_empty), style = MaterialTheme.typography.bodyMedium, color = Earnd.palette.secondary)
        return
    }
    val p = Earnd.palette
    val max = rows.first().minutes.coerceAtLeast(1)
    rows.take(8).forEach { u ->
        val name = labels[u.appKey]?.takeIf { it.isNotBlank() && it != u.appKey } ?: UsageReport.label(context, u.appKey)
        Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).semantics(mergeDescendants = true) {}) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                Num(formatMinutes(u.minutes))
            }
            Box(Modifier.padding(top = 3.dp).fillMaxWidth(u.minutes.toFloat() / max).height(3.dp).background(p.secondary, RectangleShape))
        }
    }
    val tail = rows.drop(8)
    if (tail.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.stats_more_apps, tail.size), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Num(formatMinutes(tail.sumOf { it.minutes }))
        }
    }
}
