package com.earnd.app.ui.tasks

import android.util.Log
import com.earnd.app.i18n.Str
import com.earnd.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.RowDivider
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.layout.Box
import com.earnd.app.ui.theme.AddFab
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.outlined.Repeat
import com.earnd.app.ui.theme.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.earnd.app.ServiceLocator
import com.earnd.app.data.entity.Priority
import com.earnd.app.data.entity.TaskEntity
import com.earnd.app.data.dao.TaskSubCount
import com.earnd.app.domain.TaskBucket
import com.earnd.app.domain.TaskService
import com.earnd.app.domain.today
import com.earnd.app.ui.common.SectionTitle
import com.earnd.app.ui.common.formatDay
import com.earnd.app.ui.common.formatMinuteOfDay
import com.earnd.app.ui.common.launchUi
import kotlinx.coroutines.CoroutineScope
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.earnd.app.data.entity.FocusState
import com.earnd.app.focus.FocusMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Minutes completion will still pay: the gross reward minus what focus already paid, floored. */
internal fun remainingPayable(reward: Int?, netPaid: Int): Int =
    ((reward ?: 0) - netPaid.coerceAtLeast(0)).coerceAtLeast(0)

/** Minutes already paid toward the reward (only meaningful when a reward exists), capped at the reward for display. */
internal fun paidSoFar(reward: Int?, netPaid: Int): Int =
    if (reward != null && reward > 0) netPaid.coerceIn(0, reward) else 0

private val OPEN_BUCKETS = listOf(TaskBucket.OVERDUE, TaskBucket.TODAY, TaskBucket.UPCOMING, TaskBucket.NO_DATE)

private fun bucketLabelRes(b: TaskBucket) = when (b) {
    TaskBucket.OVERDUE -> R.string.tasks_bucket_overdue
    TaskBucket.TODAY -> R.string.tasks_bucket_today
    TaskBucket.UPCOMING -> R.string.tasks_bucket_upcoming
    TaskBucket.NO_DATE -> R.string.tasks_bucket_no_date
    TaskBucket.COMPLETED -> R.string.tasks_bucket_completed
}

@Composable
fun TasksScreen(onOpenTask: (Long) -> Unit, onNewTask: () -> Unit) {
    val ts = ServiceLocator.taskService
    val lists = OPEN_BUCKETS.associateWith { b -> remember(b) { ts.observeBucket(b) }.collectAsState(initial = null).value }
    val completed by remember { ts.observeBucket(TaskBucket.COMPLETED) }.collectAsState(initial = null)
    val subCounts by remember { ts.observeSubCounts() }.collectAsState(initial = emptyList())
    val subById = subCounts.associateBy { it.id }
    val focusSession by remember { ServiceLocator.focus.observe() }.collectAsState(initial = null)
    val focusOutcome by remember { ServiceLocator.focus.outcome }.collectAsState(initial = null)
    val visibleIds = lists.values.filterNotNull().flatten().map { it.id } + completed.orEmpty().map { it.id }
    val snackbar = remember { SnackbarHostState() }
    val netsFailedMsg = stringResource(R.string.common_something_failed)
    // Null until the ledger answers: null suppresses figures instead of flashing the gross reward.
    val nets by produceState<Map<Long, Int>?>(null, visibleIds, focusSession, focusOutcome) {
        runCatching { ServiceLocator.timeBank.netAllForTasks(visibleIds) }
            .onSuccess { value = it }
            .onFailure {
                if (it is CancellationException) throw it
                Log.e("Earnd", "Task nets load failed", it)
                value = null
                snackbar.showSnackbar(netsFailedMsg)
            }
    }
    var showCompleted by rememberSaveable { mutableStateOf(false) }

    // Same frame as the Habits tab: 22sp title row, quiet add button bottom right, flat rows.
    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, floatingActionButton = { AddFab(onClick = onNewTask, description = stringResource(R.string.tasks_new_with_details)) }) { pad ->
    LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.tasks_title), style = com.earnd.app.ui.theme.ScreenTitleStyle, modifier = Modifier.weight(1f).semantics { heading() })
            }
        }
        if (lists.values.all { it != null && it.isEmpty() }) {
            item { Text(stringResource(R.string.tasks_nothing_open), color = Earnd.palette.secondary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 20.dp)) }
        }
        OPEN_BUCKETS.forEach { b -> taskSection(b, lists[b].orEmpty(), onOpenTask, snackbar, nets, subById) }
        completed?.takeIf { it.isNotEmpty() }?.let { done ->
            item {
                TextButton(onClick = { showCompleted = !showCompleted }) {
                    Text(
                        when {
                            showCompleted -> stringResource(R.string.tasks_hide_completed, done.size)
                            done.size >= TaskService.COMPLETED_LIMIT -> stringResource(R.string.tasks_show_completed_capped)
                            else -> stringResource(R.string.tasks_show_completed, done.size)
                        }
                    )
                }
            }
            if (showCompleted) items(done, key = { "c${it.id}" }) { t ->
                val sc = subById[t.id]
                TaskRow(t, onOpenTask, snackbar, netPaid = nets?.let { it[t.id] ?: 0 }, subDone = sc?.done ?: 0, subTotal = sc?.total ?: 0)
            }
        }
        item { Box(Modifier.size(88.dp)) }
    }
    }
}

private fun LazyListScope.taskSection(b: TaskBucket, tasks: List<TaskEntity>, onOpen: (Long) -> Unit, host: SnackbarHostState, nets: Map<Long, Int>?, subCounts: Map<Long, TaskSubCount>) {
    if (tasks.isEmpty()) return
    item(key = "h$b") { SectionTitle(stringResource(R.string.tasks_bucket_count, stringResource(bucketLabelRes(b)), tasks.size)) }
    items(tasks, key = { it.id }) { t ->
        val sc = subCounts[t.id]
        TaskRow(t, onOpen, host, netPaid = nets?.let { it[t.id] ?: 0 }, subDone = sc?.done ?: 0, subTotal = sc?.total ?: 0)
        com.earnd.app.ui.theme.RowDivider()
    }
}

@Composable
fun TaskRow(t: TaskEntity, onOpen: (Long) -> Unit, host: SnackbarHostState? = null, netPaid: Int? = null, subDone: Int = 0, subTotal: Int = 0) {
    val done = t.completedAt != null
    val haptic = LocalHapticFeedback.current
    val failedMsg = stringResource(R.string.common_something_failed)
    val doneMsg = stringResource(R.string.tasks_done_snackbar)
    val undoMsg = stringResource(R.string.common_undo)
    // The tick is the action, not the task again: the row's own stop already says the title.
    val checkDesc = if (done) undoMsg else stringResource(R.string.common_done)
    val focusSession by remember { ServiceLocator.focus.observe() }.collectAsState(initial = null)
    val mine = focusSession?.takeIf { it.state == FocusState.ACTIVE && it.taskId == t.id }
    val otherActive = focusSession?.let { it.state == FocusState.ACTIVE && it.taskId != t.id } == true
    var now by remember(mine?.startedAt) { mutableLongStateOf(ServiceLocator.clock.now()) }
    LaunchedEffect(mine) { while (mine != null) { now = ServiceLocator.clock.now(); delay(1_000) } }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { onOpen(t.id) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = done,
            onCheckedChange = { c ->
                if (c && host != null) {
                    launchUi({
                        ServiceLocator.taskService.complete(t.id)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (host.showSnackbar(doneMsg, undoMsg) == SnackbarResult.ActionPerformed) {
                            ServiceLocator.taskService.uncomplete(t.id)
                        }
                    }) { host.showSnackbar(failedMsg) }
                } else {
                    val write: suspend CoroutineScope.() -> Unit = {
                        if (c) {
                            ServiceLocator.taskService.complete(t.id)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        } else ServiceLocator.taskService.uncomplete(t.id)
                    }
                    if (host != null) launchUi(host, failedMsg, write) else launchUi(write)
                }
            },
            reward = false,
            modifier = Modifier.offset(x = (-16).dp).semantics { contentDescription = checkDesc },
        )
        Column(Modifier.weight(1f).offset(x = (-16).dp).padding(vertical = 6.dp)) {
            // The row's click action merges its texts, so title, meta and the reward are one stop;
            // the Start chip below and the buttons stay their own stops.
            Column {
                Text(
                    t.title,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (done) TextDecoration.LineThrough else null,
                    color = if (done) Earnd.palette.muted else MaterialTheme.colorScheme.onBackground,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                val todayDay = remember { ServiceLocator.clock.today().toEpochDay() }
                val subLabel = if (subTotal > 0) stringResource(R.string.tasks_subtasks_count, subDone, subTotal) else null
                val meta = buildList {
                    // A task due today sits under the "Today" heading, so repeating the date is noise; the minute still shows.
                    t.dueEpochDay?.let { day ->
                        val time = t.dueMinuteOfDay?.let { m -> " " + formatMinuteOfDay(m) } ?: ""
                        when {
                            day != todayDay -> { add(formatDay(day) + time); Unit }
                            time.isNotEmpty() -> { add(time.trim()); Unit }
                            else -> Unit
                        }
                    }
                    subLabel?.let { add(it) }
                }
                if (meta.isNotEmpty() || t.repeats || (t.priority == Priority.HIGH && !done)) Row(verticalAlignment = Alignment.CenterVertically) {
                    if (meta.isNotEmpty()) Num(meta.joinToString("  "), Modifier.weight(1f, fill = false), color = if (done) Earnd.palette.muted else Earnd.palette.secondary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    if (t.repeats) Icon(Icons.Outlined.Repeat, stringResource(R.string.tasks_repeats), tint = Earnd.palette.muted, modifier = Modifier.padding(start = 8.dp).size(14.dp))
                    // High priority is a property, not a lock: red stays reserved for the locked state and the primary action.
                    if (t.priority == Priority.HIGH && !done) Num(stringResource(R.string.tasks_priority_high), Modifier.padding(start = 8.dp), color = Earnd.palette.secondary)
                }
            }
            // Start sits under meta on its own line: inline it starved the name column at 360dp/1.3.
            if (!done && t.focusMinutes != null) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                com.earnd.app.ui.theme.QuietChip(
                    if (mine != null) stringResource(R.string.focus_label_focusing, FocusMath.clock(FocusMath.remainingMs(mine, now)))
                    else Str.get(R.string.tasks_start_focus_minutes, t.focusMinutes),
                    onClick = { com.earnd.app.ui.common.launchUi { com.earnd.app.focus.startTaskFocus(ctx, t.id, t.focusMinutes) } },
                    modifier = Modifier.padding(top = 4.dp),
                    enabled = !otherActive,
                )
            }
        }
        // The reward owns the row's last slot and promises only what completion will still pay.
        // No figure while the ledger is unknown (netPaid == null): never flash the gross reward.
        if (netPaid != null) {
            val remaining = remainingPayable(t.rewardMinutes, netPaid)
            val paid = paidSoFar(t.rewardMinutes, netPaid)
            if (remaining > 0 || paid > 0) {
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 8.dp).widthIn(min = 40.dp)) {
                    if (remaining > 0) Num("+$remaining", color = if (done) Earnd.palette.muted else Earnd.palette.amber, style = com.earnd.app.ui.theme.NumberStyle.copy(fontSize = 14.sp), maxLines = 1)
                    if (paid > 0) Num(stringResource(R.string.tasks_reward_paid_so_far, paid), color = Earnd.palette.muted, style = com.earnd.app.ui.theme.NumberStyle.copy(fontSize = 12.sp), maxLines = 1)
                }
            }
        }
    }
}
