package com.earnd.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.today
import com.earnd.app.ui.theme.Earnd
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * List section heading. [spaceAbove] is the gap this heading opens before it: 28dp separates two
 * sections of a form; a heading that closes a block the user just read uses less.
 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, spaceAbove: Dp = 28.dp) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = spaceAbove, bottom = 6.dp).semantics { heading() },
    )
}

/** Draws nothing: [SwitchRow]'s row toggle must not grow a ripple the square house style never had. */
private val noIndication = object : androidx.compose.foundation.Indication {
    @Composable
    override fun rememberUpdatedInstance(interactionSource: androidx.compose.foundation.interaction.InteractionSource) =
        object : androidx.compose.foundation.IndicationInstance {
            override fun androidx.compose.ui.graphics.drawscope.ContentDrawScope.drawIndication() {}
        }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, hint: String? = null, enabled: Boolean = true) {
    // Foundation 1.6 toggleable has no indication param: LocalIndication=noIndication keeps the row ripple-free.
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.LocalIndication provides noIndication) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = if (enabled) Color.Unspecified else Earnd.palette.muted)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else Earnd.palette.muted)
        }
        EarndSwitch(checked, enabled)
    }
    }
}

/** Square switch: the Material pill would be the only rounded control in an app built on right angles. */
@Composable
private fun EarndSwitch(checked: Boolean, enabled: Boolean) {
    val p = Earnd.palette
    // The row owns the toggle; this box is only the visual, sized inside its 48dp row.
    Box(
        Modifier.minimumInteractiveComponentSize(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(44.dp, 24.dp)
                // On is a neutral fill: amber means earned time, never "this switch is on".
                // Disabled dims the track/thumb copies only; the border stays at full strength.
                .background(if (checked) p.text.copy(alpha = if (enabled) 1f else 0.6f) else Color.Transparent, RectangleShape)
                .border(1.dp, if (checked) p.text else p.edge, RectangleShape)
                .padding(3.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.size(16.dp).background((if (checked) p.bg else p.edge).copy(alpha = if (enabled) 1f else 0.6f), RectangleShape))
        }
    }
}

/** Single-choice chip row over any list of options. Square, like every other control. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) =
    ChoiceChips(options, selected, label, enabled = true, onSelect = onSelect)

/** Enabled variant: trailing-lambda callers keep the overload above, so only a caller naming [enabled] lands here. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChips(options: List<T>, selected: T, label: (T) -> String, enabled: Boolean, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            EarndChip(selected = o == selected, text = label(o), enabled = enabled) { onSelect(o) }
        }
    }
}

/**
 * One chip rule for the whole app: a raised fill and a bright hairline when chosen, a dim
 * hairline when not. Selection is neutral on purpose — amber stays reserved for earned time.
 */
@Composable
internal fun EarndChip(selected: Boolean, text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val p = Earnd.palette
    FilterChip(
        selected = selected,
        enabled = enabled,
        onClick = onClick,
        label = { Text(text) },
        modifier = Modifier.minimumInteractiveComponentSize(),
        shape = RectangleShape,
        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
            containerColor = Color.Transparent,
            labelColor = p.secondary,
            selectedContainerColor = p.raised,
            selectedLabelColor = p.text,
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) p.text else p.edge),
    )
}

/** Short weekday names for Monday..Sunday in the current locale ("Mon" in English, "seg." in Portuguese). */
private fun weekdayLabels(locale: java.util.Locale): List<String> =
    java.time.DayOfWeek.values().map { d ->
        d.getDisplayName(java.time.format.TextStyle.SHORT, locale).replaceFirstChar { it.titlecase(locale) }
    }

/** Weekday mask picker, bit0 = Monday .. bit6 = Sunday. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WeekdayPicker(mask: Int, onChange: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        weekdayLabels(java.util.Locale.getDefault()).forEachIndexed { i, l ->
            val on = mask and (1 shl i) != 0
            EarndChip(selected = on, text = l) { onChange(mask xor (1 shl i)) }
        }
    }
}

/** Field hairline at control strength: the theme outline is the dimmer muted, chips use edge. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun earndFieldColors() = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Earnd.palette.edge)

@Composable
fun NumberField(label: String, value: Int?, onChange: (Int?) -> Unit, modifier: Modifier = Modifier, imeAction: ImeAction = ImeAction.Next) {
    OutlinedTextField(
        value = value?.toString() ?: "",
        onValueChange = { t -> onChange(t.takeWhile(Char::isDigit).take(5).toIntOrNull()) },
        label = { Text(label, maxLines = 2) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = imeAction),
        colors = earndFieldColors(),
        modifier = modifier,
    )
}

/**
 * Minute-of-day field. Tapping it opens the clock picker: typing "18:30" into a text box is the
 * slowest way to answer "when", and it is the one place a typo silently means a different time.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeField(label: String, minuteOfDay: Int?, onChange: (Int?) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val value = minuteOfDay?.let(::formatMinuteOfDay)
    Box(modifier) {
        OutlinedTextField(
            value = value ?: "",
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            placeholder = { Text(timeHint()) },
            trailingIcon = { Icon(Icons.Outlined.Schedule, null, tint = Earnd.palette.muted) },
            colors = earndFieldColors(),
            singleLine = true,
            // TalkBack reads the overlay instead: hide this read-only field as a second target.
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        )
        // A readOnly field still takes taps for the cursor, so an overlay is what actually opens the picker.
        Box(
            Modifier
                .matchParentSize()
                .clickable { open = true }
                .semantics {
                    role = Role.Button
                    contentDescription = if (value != null) "$label, $value" else label
                }
        )
    }
    if (open) {
        val start = minuteOfDay ?: DEFAULT_TIME_MIN
        val state = rememberTimePickerState(
            initialHour = start / 60,
            initialMinute = start % 60,
            is24Hour = UiFormats.value.is24,
        )
        // A plain Dialog, not AlertDialog: the alert's text slot squeezes the dial into ~250dp and the
        // numbers collide. The picker needs its own 328dp.
        Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RectangleShape,
                modifier = Modifier.width(328.dp).border(1.dp, Earnd.palette.edge, RectangleShape),
            ) {
                Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    TimePicker(state)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { open = false }) { Text(stringResource(R.string.common_cancel)) }
                        TextButton(onClick = { onChange(state.hour * 60 + state.minute); open = false }) {
                            Text(stringResource(R.string.common_ok))
                        }
                    }
                }
            }
        }
    }
}

/** Epoch-day field. Tapping it opens the calendar, so a date is chosen rather than spelled. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateField(label: String, epochDay: Long?, onChange: (Long?) -> Unit, modifier: Modifier = Modifier, placeholder: String? = null) {
    var open by remember { mutableStateOf(false) }
    val value = epochDay?.let(::formatDay)
    Box(modifier) {
        OutlinedTextField(
            value = value ?: "",
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            placeholder = placeholder?.let { { Text(it) } },
            trailingIcon = { Icon(Icons.Outlined.DateRange, null, tint = Earnd.palette.muted) },
            colors = earndFieldColors(),
            singleLine = true,
            // TalkBack reads the overlay instead: hide this read-only field as a second target.
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        )
        Box(
            Modifier
                .matchParentSize()
                .clickable { open = true }
                .semantics {
                    role = Role.Button
                    contentDescription = if (value != null) "$label, $value" else label
                }
        )
    }
    if (open) {
        // The picker refuses a seed outside its year range; the stored day is still shown above.
        val day = ((epochDay ?: ServiceLocator.clock.today().toEpochDay()).coerceIn(PICKER_MIN_DAY, PICKER_MAX_DAY))
        val state = rememberDatePickerState(initialSelectedDateMillis = day * MILLIS_PER_DAY)
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    // The picker works in UTC midnights; read it back the same way or the day shifts.
                    state.selectedDateMillis?.let { ms ->
                        onChange(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay())
                    }
                    open = false
                }) { Text(stringResource(R.string.common_ok)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.common_cancel)) } },
            shape = RectangleShape,
        ) { DatePicker(state) }
    }
}

private const val DEFAULT_TIME_MIN = 8 * 60
private const val MILLIS_PER_DAY = 86_400_000L
private val PICKER_MIN_DAY = LocalDate.of(1900, 1, 1).toEpochDay()
private val PICKER_MAX_DAY = LocalDate.of(2100, 12, 31).toEpochDay()
