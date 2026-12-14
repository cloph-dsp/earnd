package com.earnd.app.widgets

import com.earnd.app.ServiceLocator
import com.earnd.app.domain.HabitProgress
import com.earnd.app.domain.today
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/** One habit's progress today for the 1x1 habit widget. */
internal object WidgetHabit {
    data class State(
        val id: Long,
        val name: String,
        val colorArgb: Int,
        val done: Int,
        val required: Int,
        val photo: Boolean,
        val quantity: Boolean,
        val overTarget: Boolean,
        /** Several focus durations: the tap opens the app's picker. */
        val choice: Boolean = false,
        /** Scheduled today; a rest day shows no progress and never earns from the widget. */
        val due: Boolean = true,
        /** Quantity habits: amount logged today against [targetQuantity] (defaults keep counted states unchanged). */
        val qtyDone: Double = 0.0,
        val targetQuantity: Double? = null,
        val unit: String? = null,
    ) {
        val complete: Boolean get() = done >= required
    }

    /** Emits the current day, re-checking each minute so the widget resets after midnight. */
    internal fun days(): Flow<Long> = flow {
        while (true) {
            emit(ServiceLocator.clock.today().toEpochDay())
            delay(60_000)
        }
    }.distinctUntilChanged()

    /** Live state; null when the habit is missing or archived. Room re-emits on every change. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(habitId: Long?): Flow<State?> {
        if (habitId == null) return flowOf(null)
        val db = ServiceLocator.db
        return days().flatMapLatest { day ->
            combine(
                db.habitDao().observeActive(),
                db.checkInDao().observeForDay(day),
                ServiceLocator.settings.settings,
                ServiceLocator.habitService.observeToday(),
            ) { hs, cs, s, due ->
                val h = hs.firstOrNull { it.id == habitId }
                if (h == null) null else {
                    val mine = cs.filter { it.habitId == habitId }
                    State(
                        id = h.id,
                        name = h.name,
                        colorArgb = h.colorArgb,
                        done = HabitProgress.doneUnits(h, mine),
                        required = HabitProgress.required(h),
                        photo = ServiceLocator.habitService.photoRequired(h, s),
                        quantity = HabitProgress.isQuantity(h),
                        overTarget = h.overTargetReward,
                        choice = com.earnd.app.domain.TimedHabit.needsChoice(h, s),
                        due = due.any { it.habit.id == habitId },
                        qtyDone = HabitProgress.quantity(mine),
                        targetQuantity = h.targetQuantity,
                        unit = h.unit,
                    )
                }
            }
        }
    }

    /**
     * Live states for the multi-habit strip: [ids] in the chosen order (missing/archived ones are
     * skipped), or, when [ids] is empty, every habit due today in today's order.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeMany(ids: List<Long>): Flow<List<State>> {
        val db = ServiceLocator.db
        return days().flatMapLatest { day ->
            combine(
                db.habitDao().observeActive(),
                db.checkInDao().observeForDay(day),
                ServiceLocator.settings.settings,
                ServiceLocator.habitService.observeToday(),
            ) { hs, cs, s, due ->
                val byId = hs.associateBy { it.id }
                val chosen = if (ids.isEmpty()) due.mapNotNull { byId[it.habit.id] } else ids.mapNotNull { byId[it] }
                val dueIds = due.map { it.habit.id }.toSet()
                chosen.map { h -> stateOf(h, cs.filter { it.habitId == h.id }, s, h.id in dueIds) }
            }
        }
    }

    private fun stateOf(
        h: com.earnd.app.data.entity.HabitEntity,
        mine: List<com.earnd.app.data.entity.CheckInEntity>,
        s: com.earnd.app.data.Settings,
        due: Boolean,
    ) = State(
        id = h.id,
        name = h.name,
        colorArgb = h.colorArgb,
        done = HabitProgress.doneUnits(h, mine),
        required = HabitProgress.required(h),
        photo = ServiceLocator.habitService.photoRequired(h, s),
        quantity = HabitProgress.isQuantity(h),
        overTarget = h.overTargetReward,
        choice = com.earnd.app.domain.TimedHabit.needsChoice(h, s),
        due = due,
        qtyDone = HabitProgress.quantity(mine),
        targetQuantity = h.targetQuantity,
        unit = h.unit,
    )

    /** Local copy of HabitRules.formatAmount so widgets need no ui import. */
    private fun fmtAmount(q: Double): String =
        if (q % 1.0 == 0.0) q.toLong().toString() else "%.2f".format(java.util.Locale.ROOT, q).trimEnd('0').trimEnd('.')

    /** Quantity figure ("900/1000 ml", plus a check once the target is reached); null for counted habits. */
    fun qtyFigure(s: State, includeUnit: Boolean = true): String? {
        if (!s.quantity) return null
        val target = s.targetQuantity ?: return null
        val base = "${fmtAmount(s.qtyDone)}/${fmtAmount(target)}"
        val unit = if (includeUnit) s.unit?.trim().orEmpty() else ""
        val figure = if (unit.isEmpty()) base else "$base $unit"
        return if (target > 0.0 && s.qtyDone >= target) "$figure \u2713" else figure
    }

    /** Bar fraction: the quantity fraction when quantity-bound, else done/required, clamped to 0..1. */
    fun progress(s: State): Float {
        val target = s.targetQuantity
        return if (s.quantity && target != null && target > 0.0) {
            (s.qtyDone / target).toFloat().coerceIn(0f, 1f)
        } else {
            (s.done.toFloat() / s.required.coerceAtLeast(1)).coerceIn(0f, 1f)
        }
    }

    /** What a tap means, independent of Context; a rest day always opens Today. */
    enum class Tap { HOME, APP_CHECKIN, WIDGET_CHECKIN }

    fun tapOf(s: State): Tap = when {
        !s.due -> Tap.HOME
        s.complete && (s.quantity || s.choice || s.photo || !s.overTarget) -> Tap.HOME
        s.photo || s.quantity || s.choice -> Tap.APP_CHECKIN
        else -> Tap.WIDGET_CHECKIN
    }

    /** What tapping a habit does; shared by the 1x1 widget and the strip. */
    fun tapAction(context: android.content.Context, state: State): androidx.glance.action.Action =
        when (tapOf(state)) {
            Tap.HOME -> androidx.glance.appwidget.action.actionStartActivity(WidgetLinks.home(context))
            Tap.APP_CHECKIN -> androidx.glance.appwidget.action.actionStartActivity(WidgetLinks.checkIn(context, state.id))
            Tap.WIDGET_CHECKIN -> androidx.glance.appwidget.action.actionRunCallback<HabitCheckInAction>(
                androidx.glance.action.actionParametersOf(
                    HabitCheckInAction.HABIT_ID to state.id,
                    HabitCheckInAction.TAP_TS to System.currentTimeMillis(),
                ),
            )
        }

    suspend fun load(habitId: Long?): State? = observe(habitId).first()

    /** Name characters one strip cell holds, before the four-character floor: under it a compact
     *  cell has no room for a name at all, and the caller drops it. */
    fun stripNameCharsRaw(innerW: Float, cols: Int, compact: Boolean, fontScale: Float = 1f): Int {
        val cellW = (innerW - (cols - 1)) / cols.coerceAtLeast(1).toFloat()   // 1dp separators
        val taken = if (compact) 8f + 27f + 4f else 8f                // padding + count + gap
        val sp = if (compact) 12f else 11f
        return ((cellW - taken) / (sp * 0.6f * fontScale)).toInt()
    }

    /** [stripNameCharsRaw] with the floor the 1.0 ellipsis needs; callers that draw the name use this. */
    fun stripNameChars(innerW: Float, cols: Int, compact: Boolean, fontScale: Float = 1f): Int =
        stripNameCharsRaw(innerW, cols, compact, fontScale).coerceAtLeast(4)

    /** Truncates a name to [chars]: Glance 1.0.0's Text has no ellipsis overflow. A cut landing
     *  between a surrogate pair (an emoji title) drops the dangling half instead of rendering it. */
    fun fitName(name: String, chars: Int): String {
        if (name.length <= chars) return name
        var cut = name.take((chars - 1).coerceAtLeast(1))
        if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut = cut.dropLast(1)
        return cut.trimEnd() + "\u2026"
    }
}
