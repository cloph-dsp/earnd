package com.earnd.app.widgets

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.CheckBox
import androidx.glance.appwidget.CheckboxDefaults
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.earnd.app.R
import com.earnd.app.ServiceLocator

/** Per-character widths at fontScale 1: TTF-measured 8.3dp @13sp and 8.6dp @11sp at scale 1.3. */
private const val TITLE_CHAR_DP = 6.4f
private const val DATE_CHAR_DP = 6.6f

/** 4x2 widget: pending tasks (overdue and today first); check one to complete it. */
class TasksWidget : GlanceAppWidget() {    // Exact, like HabitsWidget: the default Single mode pins LocalSize to the provider's
    // minWidth, so the title budget came out at the clamp whatever the host size really is.
    override val sizeMode: SizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // Read inside the composition: the Glance session outlives a single update, so data
        // captured before provideContent would go stale after a check.
        val initial = runCatching { WidgetTasks.load() }.getOrDefault(WidgetTasks.State(emptyList()))
        provideContent {
            val state by WidgetTasks.observe().collectAsState(initial)
            Content(context, state)
        }
    }

    @Composable
    private fun Content(context: Context, state: WidgetTasks.State) {
        // Title budget from the widget size HERE, handed to the rows: LocalSize inside a
        // LazyColumn item is not the widget size, and rows sized there collapse to the clamp.
        val innerW = LocalSize.current.width.value - 24f // the column's 12dp padding, both sides
        val fontScale = LocalContext.current.resources.configuration.fontScale
        Column(
            modifier = GlanceModifier.fillMaxSize().cornerRadius(4.dp)
                .background(WidgetColors.surface).padding(12.dp),
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    context.getString(R.string.widgets_tasks_title),
                    modifier = GlanceModifier.defaultWeight(),
                    style = TextStyle(color = WidgetColors.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                )
                Text(
                    "+",
                    modifier = GlanceModifier.padding(horizontal = 10.dp)
                        .clickable(actionStartActivity(WidgetLinks.addTask(context))),
                    style = TextStyle(color = WidgetColors.primary, fontSize = 20.sp, fontWeight = FontWeight.Medium),
                )
            }
            if (state.rows.isEmpty()) {
                Text(
                    context.getString(R.string.widgets_tasks_empty),
                    modifier = GlanceModifier.padding(top = 8.dp),
                    style = TextStyle(color = WidgetColors.muted, fontSize = 13.sp),
                )
            } else {
                LazyColumn {
                    items(state.rows, itemId = { it.id }) { row -> TaskRow(context, row, innerW, fontScale) }
                    if (state.overflow > 0) {
                        item { MoreRow(context, state.overflow) }
                    }
                }
            }
        }
    }

    @Composable
    private fun MoreRow(context: Context, overflow: Int) {
        Text(
            "+$overflow",
            modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp)
                .clickable(actionStartActivity(WidgetLinks.home(context)))
                .semantics {
                    contentDescription =
                        context.resources.getQuantityString(R.plurals.widgets_tasks_more_desc, overflow, overflow)
                },
            style = TextStyle(color = WidgetColors.muted, fontSize = 13.sp),
        )
    }

    @Composable
    private fun TaskRow(context: Context, row: WidgetTasks.Row, innerW: Float, fontScale: Float) {
        // Fit the title beside the checkbox (and the date label when shown) instead of clipping hard.
        // Glyph widths are TTF-measured at fontScale 1.3: 8.3dp per title character (13sp) and 8.6dp
        // per date character (11sp mono), i.e. 6.4dp and 6.6dp at scale 1. The old 0.6em guess
        // (10.1dp) cut titles ~19% early.
        val allowance = 24f + 32f + 4f +
            if (row.whenLabel.isEmpty()) 0f else 6f + row.whenLabel.length * DATE_CHAR_DP * fontScale
        val titleChars = ((innerW - allowance) / (TITLE_CHAR_DP * fontScale)).toInt().coerceAtLeast(4)
        Row(
            modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CheckBox(
                checked = false,
                onCheckedChange = actionRunCallback<CompleteTaskAction>(
                    actionParametersOf(CompleteTaskAction.TASK_ID to row.id),
                ),
                colors = CheckboxDefaults.colors(
                    checkedColor = WidgetColors.muted,
                    uncheckedColor = WidgetColors.onSurface,
                ),
            )
            Spacer(GlanceModifier.width(4.dp))
            Text(
                WidgetHabit.fitName(row.title, titleChars),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight()
                    .clickable(actionStartActivity(WidgetLinks.task(context, row.id))),
                style = TextStyle(
                    color = if (row.overdue) WidgetColors.accent else WidgetColors.onSurface,
                    fontSize = 13.sp,
                ),
            )
            if (row.whenLabel.isNotEmpty()) {
                Text(
                    row.whenLabel,
                    modifier = GlanceModifier.padding(start = 6.dp),
                    style = TextStyle(
                        color = if (row.overdue) WidgetColors.accent else WidgetColors.muted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                )
            }
        }
    }
}

class CompleteTaskAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[TASK_ID] ?: return
        try {
            ServiceLocator.taskService.complete(id)
        } finally {
            runCatching { WidgetRefresher.updateAll(context) }
        }
    }

    companion object {
        val TASK_ID = ActionParameters.Key<Long>("widgets_task_id")
    }
}

class TasksWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TasksWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetRefresher.schedulePeriodic(context)
    }
}
