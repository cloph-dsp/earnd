package com.earnd.app.ui.habits

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.earnd.app.R
import com.earnd.app.data.entity.HabitEntity

/** Asks how much was done; the amount is added to today's total. [loggedAmount] is today's total so far (0 = nothing logged). */
@Composable
internal fun AmountDialog(h: HabitEntity, loggedAmount: Double = 0.0, onDismiss: () -> Unit, onAdd: (Double) -> Unit) {
    var text by remember { mutableStateOf("") }
    val amount = HabitRules.parseAmount(text)
    val unit = h.unit ?: stringResource(R.string.home_amount_default_unit)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(h.name) },
        text = {
            Column {
                OutlinedTextField(
                    text, { text = it.take(10) },
                    label = { Text(stringResource(R.string.home_amount_prompt, unit)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                // One tap fills the field with a quarter, half, or the rest of the target; nothing submits.
                val chips = HabitRules.amountChips(h.targetQuantity, loggedAmount)
                if (chips.isNotEmpty()) {
                    Row(Modifier.padding(top = 8.dp)) {
                        chips.forEach { chip ->
                            TextButton(onClick = { text = HabitRules.formatAmount(chip) }) {
                                Text(HabitRules.formatAmount(chip))
                            }
                        }
                    }
                }
                if (loggedAmount > 0) Text(
                    stringResource(
                        R.string.habits_amount_logged,
                        HabitRules.formatAmount(loggedAmount),
                        HabitRules.formatAmount(h.targetQuantity ?: 0.0),
                        unit,
                    ),
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    modifier = androidx.compose.ui.Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(enabled = amount != null, onClick = { amount?.let(onAdd) }) { Text(stringResource(R.string.common_add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
