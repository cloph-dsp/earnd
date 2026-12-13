package com.earnd.app.blocking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.DateTimeFormats
import com.earnd.app.domain.WakeDay
import com.earnd.app.ui.theme.Button
import com.earnd.app.ui.theme.Earnd
import java.time.LocalDate

import com.earnd.app.ui.theme.QuietButton
import com.earnd.app.ui.theme.Wordmark

/** The morning gate: one calm screen between unlocking the phone and beginning the day. */
@Composable
fun WakeGateScreen(onStart: () -> Unit, onDismiss: () -> Unit) {
    val clock = ServiceLocator.clock
    val p = Earnd.palette
    // The gate can sit open across midnight; the meta line must not lie about the time.
    val now by produceState(clock.now()) {
        while (true) {
            value = clock.now()
            kotlinx.coroutines.delay(15_000)
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 24.dp),
        ) {
            Wordmark(Modifier.clearAndSetSemantics {})
            Spacer(Modifier.height(24.dp))
            // One meta line: the time is context, not a hero. The statement below owns the screen.
            // The date is the wake key's, not the calendar's: before 04:00 the gate belongs to yesterday.
            Text(
                "${DateTimeFormats.current.formatDate(LocalDate.ofEpochDay(WakeDay.key(clock, now)))} · ${DateTimeFormats.current.formatTime(now, clock.zone())}",
                style = MaterialTheme.typography.bodyMedium,
                color = p.muted,
            )
            Spacer(Modifier.height(24.dp))
            Text(
                stringResource(R.string.wake_gate_title),
                style = MaterialTheme.typography.headlineSmall,
                color = p.text,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.wake_gate_body),
                style = MaterialTheme.typography.bodyMedium,
                color = p.secondary,
                modifier = Modifier.padding(top = 10.dp),
            )
            Spacer(Modifier.height(24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Amber: starting the day is the earned move, not a danger.
                Button(
                    onStart, Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = p.amberFill, contentColor = p.onAmber),
                ) {
                    Text(stringResource(R.string.wake_gate_start))
                }
                QuietButton(onDismiss, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.wake_gate_later))
                }
                Text(
                    stringResource(R.string.wake_gate_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = p.secondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}
