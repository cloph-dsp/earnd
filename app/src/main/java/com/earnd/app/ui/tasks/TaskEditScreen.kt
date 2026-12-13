package com.earnd.app.ui.tasks

import com.earnd.app.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import com.earnd.app.ui.theme.Button
import com.earnd.app.ui.theme.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.earnd.app.ServiceLocator
import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.Priority
import com.earnd.app.domain.MAX_REWARD_MINUTES
import com.earnd.app.domain.RRule
import com.earnd.app.ui.common.RecurrencePicker
import java.time.LocalDate
import com.earnd.app.data.entity.TaskEntity
import com.earnd.app.domain.today
import com.earnd.app.ui.alarms.AlarmConfigEditor
import com.earnd.app.ui.alarms.AlarmConfigs
import com.earnd.app.ui.common.ChoiceChips
import com.earnd.app.ui.common.EarndChip
import com.earnd.app.ui.common.DateField
import com.earnd.app.ui.common.EditScaffold
import com.earnd.app.ui.common.earndFieldColors
import com.earnd.app.ui.common.NumberField
import com.earnd.app.ui.common.SectionTitle
import com.earnd.app.ui.common.SwitchRow
import com.earnd.app.ui.common.TimeField
import com.earnd.app.ui.common.WeekdayPicker
import com.earnd.app.ui.common.launchUi
import com.earnd.app.ui.theme.OutlinedButton
import kotlinx.coroutines.flow.flowOf

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskEditScreen(taskId: Long, onDone: () -> Unit, onOpenTask: (Long) -> Unit) {
    val sl = ServiceLocator
    var task by remember { mutableStateOf<TaskEntity?>(null) }
    var alarm by remember { mutableStateOf<AlarmConfigEntity?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmSub by remember { mutableStateOf<Long?>(null) }
    // Staged subtask edits survive process death; loadedFor stops the load effect clearing a restore.
    val newSubtasks = rememberSaveable(taskId, saver = listSaver<SnapshotStateList<String>, String>(
        save = { it.toList() },
        restore = { mutableStateListOf<String>().apply { addAll(it) } },
    )) { mutableStateListOf<String>() }
    // Delegated state needs the saver over the MutableState itself; mapSaver's value form alone cannot delegate in 1.6.
    val subDoneSaver = object : Saver<MutableState<Map<Long, Boolean>>, Map<String, Any?>> {
        override fun androidx.compose.runtime.saveable.SaverScope.save(value: MutableState<Map<Long, Boolean>>): Map<String, Any?> =
            value.value.entries.associate { it.key.toString() to it.value }
        override fun restore(savedValue: Map<String, Any?>): MutableState<Map<Long, Boolean>> =
            mutableStateOf(savedValue.entries.associate { it.key.toLong() to (it.value as Boolean) })
    }
    val subDoneState: MutableState<Map<Long, Boolean>> =
        rememberSaveable(taskId, saver = subDoneSaver) { mutableStateOf<Map<Long, Boolean>>(emptyMap()) }
    var subDone by subDoneState
    val subDeletedSaver = object : Saver<MutableState<Set<Long>>, List<Long>> {
        override fun androidx.compose.runtime.saveable.SaverScope.save(value: MutableState<Set<Long>>): List<Long> = value.value.toList()
        override fun restore(savedValue: List<Long>): MutableState<Set<Long>> = mutableStateOf(savedValue.toSet())
    }
    val subDeletedState: MutableState<Set<Long>> =
        rememberSaveable(taskId, saver = subDeletedSaver) { mutableStateOf<Set<Long>>(emptySet()) }
    var subDeleted by subDeletedState
    var loadedFor by rememberSaveable(taskId) { mutableStateOf(Long.MIN_VALUE) }
    var initial by remember { mutableStateOf<TaskEntity?>(null) }
    var initialAlarm by remember { mutableStateOf<AlarmConfigEntity?>(null) }
    var savedId by rememberSaveable(taskId) { mutableStateOf(0L) }
    LaunchedEffect(taskId) {
        val restored = loadedFor == taskId
        val loaded = (if (taskId > 0) sl.taskService.get(taskId) else null) ?: TaskEntity(
            title = "", createdAt = sl.clock.now(),
            rewardMinutes = sl.settings.current().defaultTaskRewardMin,
        )
        val loadedAlarm = AlarmConfigs.custom(OwnerKind.TASK, taskId)
        task = loaded
        alarm = loadedAlarm
        initial = loaded
        initialAlarm = loadedAlarm
        if (!restored) {
            subDone = emptyMap()
            subDeleted = emptySet()
            newSubtasks.clear()
            loadedFor = taskId
        }
    }
    val taskDefaultReward = remember { sl.settings.settings }.collectAsState(initial = com.earnd.app.data.Settings()).value.defaultTaskRewardMin
    val t = task ?: return
    val isNew = t.id == 0L
    val isSub = t.parentId != null
    val set: (TaskEntity) -> Unit = { task = it }
    var saveFailed by remember(t.id) { mutableStateOf(false) }
    val subtaskOwner = if (savedId > 0L) savedId else t.id
    val subtasks by remember(subtaskOwner) { if (subtaskOwner > 0) sl.taskService.observeSubtasks(subtaskOwner) else flowOf(emptyList()) }
        .collectAsState(initial = emptyList())
    val dirty = t != initial || alarm != initialAlarm || subDone.isNotEmpty() ||
        subDeleted.isNotEmpty() || newSubtasks.any { it.isNotBlank() }
    var confirmDiscard by remember(t.id) { mutableStateOf(false) }
    var titleTouched by remember(t.id) { mutableStateOf(false) }
    val requestBack: () -> Unit = { if (dirty) confirmDiscard = true else onDone() }
    BackHandler(enabled = dirty) { confirmDiscard = true }

    val save: (() -> Unit) -> Unit = { then ->
        launchUi({
            val id = sl.taskService.save(t.copy(id = if (savedId > 0L) savedId else t.id, title = t.title.trim()), applyDefaultReward = false)
            savedId = id
            subDeleted.forEach { subId ->
                AlarmConfigs.clear(OwnerKind.TASK, subId)
                sl.taskService.delete(subId)
            }
            subDone.forEach { (subId, done) ->
                if (done) sl.taskService.complete(subId) else sl.taskService.uncomplete(subId)
            }
            // Remove-as-you-go over a snapshot: a retry after a mid-save failure must not re-insert saved subtasks.
            var inserted = 0
            newSubtasks.filter { it.isNotBlank() }.toList().forEach { s ->
                sl.taskService.save(TaskEntity(parentId = id, title = s.trim(), sortOrder = subtasks.size + inserted++, createdAt = sl.clock.now()))
                newSubtasks.remove(s)
            }
            AlarmConfigs.apply(OwnerKind.TASK, id, alarm)
            then()
        }) { saveFailed = true }
    }

    EditScaffold(stringResource(if (isNew) R.string.tasks_edit_new else if (isSub) R.string.tasks_edit_subtask else R.string.tasks_edit_task), onBack = requestBack, bottomBar = {
        // Pinned: this form is long enough that an in-content save lands below the fold.
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).imePadding()) {
            Button(onClick = { save(onDone) }, enabled = t.title.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.tasks_save))
            }
        }
    }) {
        OutlinedTextField(t.title, { titleTouched = true; set(t.copy(title = it)) }, label = { Text(stringResource(R.string.tasks_field_title)) }, singleLine = true,
            isError = titleTouched && t.title.isBlank(),
            supportingText = if (titleTouched && t.title.isBlank()) ({ Text(stringResource(R.string.tasks_title_required)) }) else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), colors = earndFieldColors(), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(t.notes, { set(t.copy(notes = it)) }, label = { Text(stringResource(R.string.tasks_field_notes)) }, minLines = 2, colors = earndFieldColors(), modifier = Modifier.fillMaxWidth().padding(top = 8.dp))

        if (!isSub) {
            SectionTitle(stringResource(R.string.tasks_section_due))
            DueEditor(t, set)

            SectionTitle(stringResource(R.string.tasks_section_priority))
            val priorityLabels = mapOf(
                Priority.NONE to stringResource(R.string.tasks_priority_none),
                Priority.LOW to stringResource(R.string.tasks_priority_low),
                Priority.MEDIUM to stringResource(R.string.tasks_priority_medium),
                Priority.HIGH to stringResource(R.string.tasks_priority_high),
            )
            ChoiceChips(Priority.values().toList(), t.priority, { priorityLabels.getValue(it) }) { set(t.copy(priority = it)) }

            SectionTitle(stringResource(R.string.tasks_section_repeat))
            RepeatEditor(t, set)

            SectionTitle(stringResource(R.string.tasks_section_reward))
            SwitchRow(stringResource(R.string.tasks_reward_switch), t.rewardMinutes != null, { on ->
                set(t.copy(rewardMinutes = if (on) (taskDefaultReward ?: 5) else null))
            }, hint = stringResource(R.string.tasks_reward_hint))
            t.rewardMinutes?.let { r -> NumberField(stringResource(R.string.tasks_reward_minutes), r, { set(t.copy(rewardMinutes = (it ?: 0).coerceIn(0, MAX_REWARD_MINUTES))) }) }

            SwitchRow(stringResource(R.string.tasks_focus_minutes_label), t.focusMinutes != null, { on ->
                set(t.copy(focusMinutes = if (on) 20 else null))
            })
            t.focusMinutes?.let { m ->
                NumberField(stringResource(R.string.tasks_focus_minutes_label), m, { set(t.copy(focusMinutes = (it ?: 1).coerceIn(com.earnd.app.focus.FocusMath.MINUTES_RANGE))) }, imeAction = ImeAction.Done)
            }

            SectionTitle(stringResource(R.string.tasks_section_subtasks))
            subtasks.filter { it.id !in subDeleted }.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(subDone[s.id] ?: (s.completedAt != null), { c -> subDone = subDone + (s.id to c) })
                    TextButton(onClick = {
                        if (dirty) save { onOpenTask(s.id) } else onOpenTask(s.id)
                    }, modifier = Modifier.weight(1f)) {
                        Text(
                            if (dirty) "${s.title} · ${stringResource(R.string.tasks_subtasks_staged)}" else s.title,
                            modifier = Modifier.fillMaxWidth(), maxLines = 2,
                        )
                    }
                    IconButton(onClick = { confirmSub = s.id }) { Icon(Icons.Outlined.Delete, stringResource(R.string.tasks_delete)) }
                }
            }
            newSubtasks.forEachIndexed { i, s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(s, { newSubtasks[i] = it }, singleLine = true, placeholder = { Text(stringResource(R.string.tasks_edit_subtask)) }, colors = earndFieldColors(), modifier = Modifier.weight(1f))
                    IconButton(onClick = { newSubtasks.removeAt(i) }) { Icon(Icons.Outlined.Close, stringResource(R.string.tasks_remove)) }
                }
            }
            TextButton(onClick = { newSubtasks.add("") }) { Icon(Icons.Outlined.Add, null); Text(stringResource(R.string.tasks_add_subtask)) }

            SectionTitle(stringResource(R.string.tasks_section_alarm))
            SwitchRow(stringResource(R.string.tasks_alarm_switch), alarm != null, { on ->
                if (!on) alarm = null else launchUi { alarm = AlarmConfigs.defaults(OwnerKind.TASK).copy(ownerId = t.id) }
            }, hint = if (alarm == null) stringResource(R.string.tasks_alarm_default_hint) else null)
            alarm?.let { a -> AlarmConfigEditor(a) { alarm = it } }
            if (t.dueEpochDay == null && alarm != null) {
                Text(stringResource(R.string.tasks_alarm_needs_date), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
        }

        if (!isNew) {
            // Neutral, never red: the dialog guards the act. Red is locked state, debt and permission failures;
            // the one primary action on a screen is amberFill (DESIGN.md:21).
            FlowRow(Modifier.padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.tasks_delete)) }
                if (t.repeats && !isSub && t.completedAt == null) {
                    OutlinedButton(onClick = { launchUi({ sl.taskService.skip(t.id); onDone() }) { saveFailed = true } }) { Text(stringResource(R.string.tasks_skip_this_one)) }
                }
            }
        }
    }
    if (saveFailed) {
        AlertDialog(
            onDismissRequest = { saveFailed = false },
            text = { Text(stringResource(R.string.common_something_failed)) },
            confirmButton = { TextButton(onClick = { saveFailed = false }) { Text(stringResource(R.string.common_ok)) } },
        )
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.common_discard_title)) },
            text = { Text(stringResource(R.string.common_discard_body)) },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; onDone() }) { Text(stringResource(R.string.common_discard_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.tasks_keep)) } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.tasks_delete_title)) },
            text = { Text(stringResource(if (isSub) R.string.tasks_delete_body_sub else R.string.tasks_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    launchUi({ AlarmConfigs.clear(OwnerKind.TASK, t.id); sl.taskService.delete(t.id); onDone() }) { saveFailed = true }
                }) { Text(stringResource(R.string.tasks_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.tasks_keep)) } },
        )
    }
    confirmSub?.let { id ->
        AlertDialog(
            onDismissRequest = { confirmSub = null },
            title = { Text(stringResource(R.string.tasks_delete_title)) },
            text = { Text(stringResource(R.string.tasks_delete_body_sub)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmSub = null
                    subDeleted = subDeleted + id
                }) { Text(stringResource(R.string.tasks_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmSub = null }) { Text(stringResource(R.string.tasks_keep)) } },
        )
    }
}

@Composable
private fun DueEditor(t: TaskEntity, set: (TaskEntity) -> Unit) {
    val today = remember { ServiceLocator.clock.today().toEpochDay() }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EarndChip(t.dueEpochDay == null, stringResource(R.string.tasks_due_no_date)) { set(t.copy(repeatAnchorEpochDay = null, dueEpochDay = null, dueMinuteOfDay = null)) }
        EarndChip(t.dueEpochDay == today, stringResource(R.string.tasks_due_today)) { set(t.copy(repeatAnchorEpochDay = null, dueEpochDay = today)) }
        EarndChip(t.dueEpochDay == today + 1, stringResource(R.string.tasks_due_tomorrow)) { set(t.copy(repeatAnchorEpochDay = null, dueEpochDay = today + 1)) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DateField(
            stringResource(R.string.tasks_due_date_label),
            t.dueEpochDay,
            { set(t.copy(repeatAnchorEpochDay = null, dueEpochDay = it)) },
            Modifier.weight(1f),
            placeholder = stringResource(R.string.tasks_due_pick),
        )
        if (t.dueEpochDay != null) {
            TimeField(stringResource(R.string.tasks_due_time_label), t.dueMinuteOfDay, { set(t.copy(dueMinuteOfDay = it)) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun RepeatEditor(t: TaskEntity, set: (TaskEntity) -> Unit) {
    val today = ServiceLocator.clock.today()
    val start = t.dueEpochDay?.let(LocalDate::ofEpochDay) ?: today
    RecurrencePicker(RRule.parseOrNull(t.repeatRule), t.repeatFromCompletion, start) { r, fromCompletion ->
        set(t.copy(
            repeatRule = r?.toString(),
            repeatFromCompletion = r != null && fromCompletion,
            repeatAnchorEpochDay = null,
            repeatOccurrence = 1,
            dueEpochDay = if (r != null && t.dueEpochDay == null) today.toEpochDay() else t.dueEpochDay,
        ))
    }
    if (t.repeats) {
        Text(stringResource(R.string.tasks_repeat_missed_hint), style = MaterialTheme.typography.bodySmall)
    }
}
