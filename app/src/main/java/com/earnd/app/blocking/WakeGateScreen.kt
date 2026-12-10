package com.earnd.app.blocking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.DateTimeFormats
import com.earnd.app.domain.today
import com.earnd.app.ui.theme.Button
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.QuietButton
import com.earnd.app.ui.theme.Wordmark

/** The morning gate: one calm screen between unlocking the phone and beginning the day. */
@Composable
fun WakeGateScreen(now: Long, onStart: () -> Unit, onDismiss: () -> Unit) {
    val clock = ServiceLocator.clock
    val p = Earnd.palette
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 32.dp)) {
            Wordmark()
            Spacer(Modifier.height(40.dp))
            Num(DateTimeFormats.current.formatTime(now, clock.zone()), color = p.text, style = MaterialTheme.typography.displayMedium)
            Text(
                DateTimeFormats.current.formatDate(clock.today()),
                style = MaterialTheme.typography.bodyMedium,
                color = p.muted,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.weight(1f))
            Text(
                stringResource(R.string.wake_gate_title),
                style = MaterialTheme.typography.headlineSmall,
                color = p.text,
            )
            Text(
                stringResource(R.string.wake_gate_body),
                style = MaterialTheme.typography.bodyMedium,
                color = p.secondary,
                modifier = Modifier.padding(top = 10.dp),
            )
            Spacer(Modifier.weight(1f))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Amber: starting the day is the earned move, not a danger.
                Button(
                    onStart, Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = p.amber, contentColor = p.onAmber),
                ) {
                    Text(stringResource(R.string.wake_gate_start))
                }
                QuietButton(onDismiss, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.wake_gate_later))
                }
                Text(
                    stringResource(R.string.wake_gate_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = p.muted,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}
