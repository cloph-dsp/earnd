package com.earnd.app.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.backup.BackupData
import com.earnd.app.ui.common.formatDay
import com.earnd.app.ui.common.launchUi
import com.earnd.app.ui.common.rememberPuzzleGate
import com.earnd.app.ui.theme.OutlinedButton
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private const val CLEAR_WORD = "DELETE"

private fun Throwable.said() = message ?: javaClass.simpleName

/** Export to / import from a JSON file, and wiping everything. */
@Composable
fun BackupSection(snackbar: SnackbarHostState, hardMode: Boolean) {
    val context = LocalContext.current
    val store = ServiceLocator.backup
    val gate = rememberPuzzleGate()
    var toImport by remember { mutableStateOf<BackupData?>(null) }
    var exportName by remember { mutableStateOf("") }
    var busyExport by remember { mutableStateOf(false) }
    var busyImport by remember { mutableStateOf(false) }
    val say: (String) -> Unit = { msg -> launchUi { snackbar.showSnackbar(msg) } }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) busyExport = false else launchUi {
            try {
                runCatching { store.export(context, uri) }
                    .onSuccess {
                        val name = uri.lastPathSegment?.let { Uri.decode(it) }?.takeIf { it.contains(".json") } ?: exportName
                        say(context.getString(R.string.backup_export_saved, name))
                    }
                    .onFailure { say(context.getString(R.string.backup_export_failed, it.said())) }
            } finally { busyExport = false }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) busyImport = false else launchUi {
            try {
                runCatching { store.read(context, uri) }
                    .onSuccess { toImport = it }
                    .onFailure { say(context.getString(R.string.backup_cant_import, it.said())) }
            } finally { busyImport = false }
        }
    }

    Text(
        stringResource(R.string.backup_blurb),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !busyExport, onClick = {
            exportName = "earnd-backup-${LocalDate.now()}.json"
            busyExport = true
            runCatching { exporter.launch(exportName) }.onFailure { busyExport = false }
        }) { Text(stringResource(R.string.backup_export)) }
        OutlinedButton(enabled = !hardMode && !busyImport, onClick = {
            busyImport = true
            runCatching { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }.onFailure { busyImport = false }
        }) { Text(stringResource(R.string.backup_import)) }
    }
    if (hardMode) Text(
        stringResource(R.string.backup_restore_hard_hint),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )

    toImport?.let { data ->
        AlertDialog(
            onDismissRequest = { toImport = null },
            title = { Text(stringResource(R.string.backup_replace_title)) },
            text = {
                if (data.exportedAt > 0) {
                    val date = formatDay(Instant.ofEpochMilli(data.exportedAt).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay())
                    Text(pluralStringResource(R.plurals.backup_replace_body_dated, data.rowCount(), date, data.rowCount()))
                } else {
                    Text(pluralStringResource(R.plurals.backup_replace_body, data.rowCount(), data.rowCount()))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    toImport = null
                    gate {
                        busyImport = true
                        launchUi {
                            try {
                                runCatching { store.restore(data) }
                                    .onSuccess { say(context.getString(R.string.backup_imported)) }
                                    .onFailure { say(context.getString(R.string.backup_import_failed, it.said())) }
                            } finally { busyImport = false }
                        }
                    }
                }) { Text(stringResource(R.string.backup_replace_confirm)) }
            },
            dismissButton = { TextButton(onClick = { toImport = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

/** The one destructive action, kept apart from export and import. */
@Composable
fun ClearDataSection(snackbar: SnackbarHostState, hardMode: Boolean) {
    val context = LocalContext.current
    val store = ServiceLocator.backup
    val gate = rememberPuzzleGate()
    var askClear by remember { mutableStateOf(false) }
    var busyClear by remember { mutableStateOf(false) }
    val say: (String) -> Unit = { msg -> launchUi { snackbar.showSnackbar(msg) } }
    Text(
        stringResource(R.string.backup_clear_blurb),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (hardMode) Text(
        stringResource(R.string.backup_clear_hard_hint),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(enabled = !hardMode && !busyClear, onClick = { gate { askClear = true } }) { Text(stringResource(R.string.backup_clear_button)) }

    if (askClear) {
        var typed by remember { mutableStateOf("") }
        val canClear = typed.trim().equals(CLEAR_WORD, true)
        fun doClear() {
            if (!canClear || busyClear) return
            askClear = false
            busyClear = true
            launchUi {
                try {
                    runCatching { store.clearAll() }
                        .onSuccess { say(context.getString(R.string.backup_cleared)) }
                        .onFailure { say(context.getString(R.string.backup_clear_failed, it.said())) }
                } finally { busyClear = false }
            }
        }
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
        AlertDialog(
            onDismissRequest = { askClear = false },
            title = { Text(stringResource(R.string.backup_clear_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.backup_clear_body, CLEAR_WORD))
                    OutlinedTextField(
                        typed, { typed = it }, singleLine = true,
                        label = { Text(stringResource(R.string.backup_clear_label)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { doClear() }),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).focusRequester(focusRequester),
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = canClear && !busyClear, onClick = { doClear() }) { Text(stringResource(R.string.backup_clear_confirm)) }
            },
            dismissButton = { TextButton(onClick = { askClear = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}
