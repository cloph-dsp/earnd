package com.earnd.app.widgets

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.HabitProgress
import com.earnd.app.domain.today
import java.util.concurrent.ConcurrentHashMap

/** Resizable habit widget (1x1 default): one chosen habit's progress today; tap to check in. */
class HabitWidget : GlanceAppWidget() {
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL, TALL, WIDE, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val initialHabit = getAppWidgetState<Preferences>(context, id)[HABIT_ID]
        val initial = runCatching { WidgetHabit.load(initialHabit) }.getOrNull()
        provideContent {
            // The habit id is read from Glance state so a reconfigure recomposes; progress is
            // observed live, since data captured before provideContent would go stale.
            val habitId = currentState<Preferences>()[HABIT_ID]
            val flow = remember(habitId) { WidgetHabit.observe(habitId) }
            val state by flow.collectAsState(if (habitId == initialHabit) initial else null)
            Content(context, appWidgetId, state)
        }
    }

    @Composable
    private fun Content(context: Context, appWidgetId: Int, state: WidgetHabit.State?) {
        val base = GlanceModifier.fillMaxSize().cornerRadius(4.dp)
        if (state == null) {
            Column(
                modifier = base.background(WidgetColors.surface).padding(6.dp)
                    .clickable(actionStartActivity(HabitWidgetConfigActivity.intent(context, appWidgetId))),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("+", style = TextStyle(color = WidgetColors.primary, fontSize = 22.sp, fontWeight = FontWeight.Medium))
                Text(
                    context.getString(R.string.widgets_habit_choose),
                    maxLines = 2,
                    style = TextStyle(color = WidgetColors.muted, fontSize = 10.sp, textAlign = TextAlign.Center),
                )
            }
            return
        }
        val habitColor = ColorProvider(Color(state.colorArgb).copy(alpha = 1f))
        val tap: Action = WidgetHabit.tapAction(context, state)
        val size = LocalSize.current
        val wide = size.width >= WIDE.width
        val tall = size.height >= TALL.height
        // A short-wide cell is only 57dp tall: trimmed padding, one name line, a smaller count.
        val pad = if (tall) 8 else 4
        val baseCountSp = when { wide && tall -> 26; tall -> 22; else -> 18 }
        val nameLen = state.name.length
        val nameSp = when {
            wide && tall -> 14
            wide || tall -> if (nameLen > 24) 12 else 13
            nameLen > 18 -> 9
            nameLen > 10 -> 10
            else -> 11
        }
        val nameLines = if (tall) 3 else 1
        val perLine = ((size.width.value - pad * 2) /
            (nameSp * 0.6f * LocalContext.current.resources.configuration.fontScale)).toInt()
        val rest = !state.due && state.done == 0
        // Quantity figure replaces the binary done/required count; the unit drops on the small cell.
        val qtyText = if (rest) null else WidgetHabit.qtyFigure(state, includeUnit = wide || tall)
        val countSp = if (qtyText == null) baseCountSp else minOf(
            baseCountSp,
            (((size.width.value - pad * 2) / (0.6f * qtyText.length *
                LocalContext.current.resources.configuration.fontScale)).toInt()).coerceAtLeast(9),
        )
        val cell = base.background(if (state.complete) habitColor else WidgetColors.surface)
            .padding(pad.dp).clickable(tap)
        val desc = when {
            rest -> context.getString(R.string.habits_today_rest)
            state.complete -> context.getString(R.string.widgets_habits_cell_done, state.name, state.done, state.required)
            else -> context.getString(R.string.widgets_habits_cell_pending, state.name, state.done, state.required)
        }
        Column(
            modifier = cell.semantics { contentDescription = desc },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val fg = if (state.complete) WidgetColors.onFill(state.colorArgb) else WidgetColors.onSurface
            Text(
                when {
                    rest -> "-"
                    qtyText != null -> qtyText
                    state.done > state.required -> "${state.done}/${state.required} ✓"
                    state.complete -> "✓"
                    else -> "${state.done}/${state.required}"
                },
                maxLines = 1,
                style = TextStyle(
                    color = when {
                        state.complete -> fg
                        rest -> WidgetColors.muted
                        else -> WidgetColors.onSurface
                    },
                    fontSize = countSp.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            Text(
                WidgetHabit.fitName(state.name, perLine * nameLines),
                maxLines = nameLines,
                modifier = GlanceModifier.fillMaxWidth(),
                style = TextStyle(
                    color = if (rest) WidgetColors.muted else fg,
                    fontSize = nameSp.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                ),
            )
            if (!state.complete && !rest) {
                Spacer(GlanceModifier.height(if (wide || tall) 6.dp else 3.dp))
                LinearProgressIndicator(
                    progress = WidgetHabit.progress(state),
                    modifier = GlanceModifier.fillMaxWidth().height(if (wide || tall) 4.dp else 3.dp),
                    color = habitColor,
                    backgroundColor = WidgetColors.muted,
                )
            }
        }
    }

    companion object {
        val HABIT_ID = longPreferencesKey("widgets_habit_id")
        private val SMALL = DpSize(57.dp, 57.dp)
        private val TALL = DpSize(57.dp, 110.dp)
        private val WIDE = DpSize(110.dp, 57.dp)
        private val LARGE = DpSize(110.dp, 110.dp)
    }
}

/** Quick check-in from the widget; photo habits are sent to the app's check-in screen instead. */
class HabitCheckInAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[HABIT_ID] ?: return
        if (!inFlight.add(id)) return
        try {
            val habit = ServiceLocator.db.habitDao().get(id)
            if (habit == null || habit.archived) return
            // A stale widget may still show a rest day: never earn for one, even if the tap lands.
            val entry = ServiceLocator.habitService.daySummary(ServiceLocator.clock.today())
                .firstOrNull { it.habit.id == id } ?: return
            if (!HabitProgress.tapAllowed(entry, true)) return
            // Same tap intent delivered twice (replayed callback) pays once; re-render mints a fresh ts.
            val ts = parameters[TAP_TS] ?: -1L
            if (!TapNonce.claim(ServiceLocator.settings, id, ts, ServiceLocator.clock.now())) return
            val s = ServiceLocator.settings.current()
            // Photo before timed: a stale render taken before a photo-default flip must not pay a
            // timed tick without proof; the finally re-render routes the next tap to the camera.
            if (ServiceLocator.habitService.photoRequired(habit, s)) return
            if (com.earnd.app.domain.TimedHabit.isTimed(habit)) {
                // A widget tick records the check-in like the app's tick does; the timer only runs
                // from an explicit Start. Several durations can't be asked here, so the habit's own
                // reward is used.
                val reward = com.earnd.app.domain.TimedHabit.options(habit, s).firstOrNull()?.reward
                ServiceLocator.habitService.checkInWithBonus(id, rewardOverride = reward)
                return
            }
            ServiceLocator.habitService.checkIn(id)
        } finally {
            // Refresh even when pay threw (the nonce is already burned): a stale widget left as-is
            // would swallow the next tap until a later reload.
            runCatching { WidgetRefresher.updateAll(context) }
            inFlight.remove(id)
        }
    }

    companion object {
        val HABIT_ID = ActionParameters.Key<Long>("widgets_habit_checkin_id")
        val TAP_TS = ActionParameters.Key<Long>("widgets_habit_checkin_ts")
        val inFlight = ConcurrentHashMap.newKeySet<Long>()
    }
}

class HabitWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HabitWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetRefresher.schedulePeriodic(context)
    }
}
