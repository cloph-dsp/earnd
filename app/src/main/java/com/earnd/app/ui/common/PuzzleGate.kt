package com.earnd.app.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.earnd.app.ServiceLocator
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.PuzzleKind
import com.earnd.app.domain.RemovalPuzzle
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.NumberStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.earnd.app.R

/**
 * Gate handle: `gate { action() }` runs the action at once when no puzzle is set, otherwise
 * after the user solves the configured challenge. Cancelling drops the action. The two-arg
 * invoke names what the action loosens, shown in the dialog; trailing-lambda callers are unchanged.
 */
class PuzzleGate(private val run: (String?, () -> Unit) -> Unit) {
    operator fun invoke(action: () -> Unit) = run(null, action)
    operator fun invoke(loosens: String?, action: () -> Unit) = run(loosens, action)
}

@Composable
fun rememberPuzzleGate(): PuzzleGate {
    val ctx = LocalContext.current
    val settings by remember { ServiceLocator.settings.settings }.collectAsState(initial = Settings())
    var challenge by remember { mutableStateOf<RemovalPuzzle.Challenge?>(null) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingLoosens by remember { mutableStateOf<String?>(null) }

    challenge?.let { c ->
        PuzzleDialog(c, loosens = pendingLoosens, onSolved = {
            val a = pendingAction
            challenge = null; pendingAction = null; pendingLoosens = null
            a?.invoke()
        }, onCancel = {
            val wasPending = pendingAction != null
            challenge = null; pendingAction = null; pendingLoosens = null
            if (wasPending) Toast.makeText(ctx, R.string.settings_puzzle_cancelled, Toast.LENGTH_SHORT).show()
        })
    }

    return remember(settings.removalPuzzle) {
        PuzzleGate { loosens, action ->
            val c = RemovalPuzzle.create(settings.removalPuzzle)
            if (c == null) action() else { pendingLoosens = loosens; pendingAction = action; challenge = c }
        }
    }
}

@Composable
private fun PuzzleDialog(c: RemovalPuzzle.Challenge, loosens: String?, onSolved: () -> Unit, onCancel: () -> Unit) {
    var input by remember(c) { mutableStateOf("") }
    var wrong by remember(c) { mutableStateOf(false) }
    val focusRequester = remember(c) { FocusRequester() }
    // Numeric-only autofocus: opening the IME over the sentence field covers the dialog on small screens.
    LaunchedEffect(c) { if (c.kind == PuzzleKind.ARITHMETIC) runCatching { focusRequester.requestFocus() } }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.home_puzzle_title)) },
        text = {
            Column {
                Text(
                    stringResource(if (c.kind == PuzzleKind.ARITHMETIC) R.string.home_puzzle_solve else R.string.home_puzzle_type),
                    style = MaterialTheme.typography.bodyMedium, color = Earnd.palette.secondary,
                )
                if (c.kind == PuzzleKind.ARITHMETIC) {
                    Num(c.prompt, Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.onBackground,
                        style = NumberStyle.copy(fontSize = 22.sp))
                } else {
                    Text(c.prompt, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 10.dp))
                }
                if (loosens != null) {
                    Text(
                        stringResource(R.string.settings_puzzle_loosens, loosens),
                        style = MaterialTheme.typography.bodySmall, color = Earnd.palette.secondary,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                OutlinedTextField(
                    input, { input = it; wrong = false }, modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    singleLine = c.kind == PuzzleKind.ARITHMETIC, isError = wrong,
                    keyboardOptions = if (c.kind == PuzzleKind.ARITHMETIC) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
                    supportingText = if (wrong) ({ Text(stringResource(R.string.home_puzzle_wrong)) }) else null,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { if (RemovalPuzzle.check(c, input)) onSolved() else wrong = true }) { Text(stringResource(R.string.home_puzzle_continue)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.home_puzzle_keep)) } },
    )
}
