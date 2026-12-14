package com.earnd.app.ui.habits

import com.earnd.app.R
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.CheckInMode
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.domain.HabitDay
import com.earnd.app.domain.HabitProgress
import com.earnd.app.domain.ALL_DONE_BONUS_MIN
import com.earnd.app.domain.clampReward
import com.earnd.app.i18n.Str

/** UI-side reading of a habit's overrides against the global settings. */
object HabitRules {
    /** Same rule as HabitService.photoRequired, usable without a service instance. */
    fun needsPhoto(h: HabitEntity, s: Settings): Boolean =
        h.checkInMode == CheckInMode.PHOTO || HabitProgress.photoRequired(h, s)

    fun rewardMinutes(h: HabitEntity, s: Settings): Int = HabitProgress.rewardMinutes(h, s)

    fun quantityDone(checkIns: List<CheckInEntity>): Double = HabitProgress.quantity(checkIns)

    /**
     * What the next check-in of [h] pays, given the day's [before] check-ins: the same rule
     * `HabitService.checkInWithBonus` uses, so a row never promises minutes the tap will not pay.
     * [dayCore] is the habits that close the day with their check-ins (HabitService.core); only
     * ALL_DONE needs it. There the lump is paid once, by the tap that closes the whole day, and it
     * is one flat [ALL_DONE_BONUS_MIN] however many habits the day holds.
     * [backfill] is a tap being added to a past day: that day's minutes were paid as it happened,
     * so once an earlier check-in on it earned anything the preview promises nothing.
     */
    fun nextReward(
        h: HabitEntity, before: List<CheckInEntity>, s: Settings,
        dayCore: List<Pair<HabitEntity, List<CheckInEntity>>> = emptyList(),
        backfill: Boolean = false,
    ): Int {
        if (backfill && before.any { it.minutesEarned > 0 }) return 0
        val per = rewardMinutes(h, s)
        if (s.rewardMode == com.earnd.app.data.entity.RewardMode.ALL_DONE) {
            if (HabitProgress.isComplete(h, before)) return 0
            // A quantity habit's amount is chosen in a dialog, so any tap below target may close it.
            val closesHabit = HabitProgress.isQuantity(h) || before.size + 1 >= HabitProgress.required(h)
            if (!closesHabit) return 0
            // The lump is only paid when every other core habit is already complete.
            val others = dayCore.filter { it.first.id != h.id }
            if (others.any { !HabitProgress.isComplete(it.first, it.second) }) return 0
            return ALL_DONE_BONUS_MIN
        }
        return if (HabitProgress.isQuantity(h)) {
            if (HabitProgress.isComplete(h, before)) 0 else per
        } else HabitProgress.checkInReward(h, before, per)
    }

    /**
     * What the next tap on [day] pays, read from the day's aggregates (the lock screen has no
     * check-in rows). Same rules as [nextReward] and the settle path: [all] is the full day list,
     * completed habits included, or an ALL_DONE lump can never see the others.
     * A comeback bonus is not included, matching [nextReward].
     * Counted overflows keep [nextReward]'s value even when the habit is already complete: the lock
     * row filters completed days out, and the two previews must not disagree on the same day.
     */
    fun nextRewardOfDay(day: HabitDay, s: Settings, all: List<HabitDay>): Int {
        val h = day.habit
        val per = rewardMinutes(h, s)
        if (s.rewardMode == com.earnd.app.data.entity.RewardMode.ALL_DONE) {
            if (day.complete) return 0
            // A quantity amount is chosen in a dialog, so any tap below target may close it.
            if (!HabitProgress.isQuantity(h) && day.done + 1 < day.required) return 0
            if (all.any { it.habit.id != h.id && !it.complete }) return 0
            return ALL_DONE_BONUS_MIN
        }
        if (HabitProgress.isQuantity(h)) return if (day.complete) 0 else per
        // Counted habits earn past the target too, up to the same +50% overflow cap
        // (HabitProgress.checkInReward), with overEarned standing in for its check-in scan.
        if (day.done < day.required) return per
        if (!h.overTargetReward) return 0
        val cap = (day.required * per + 1) / 2
        return minOf(per, (cap - day.overEarned).coerceAtLeast(0))
    }

    /** What a focus finish pays (before comeback), mirroring HabitService.checkInWithBonus with
     *  the session's reward override. Quantity habits pay 0: a focus check-in carries no quantity. */
    fun focusRewardOfDay(day: HabitDay, s: Settings, all: List<HabitDay>, rewardOverride: Int?): Int {
        val h = day.habit
        if (HabitProgress.isQuantity(h)) return 0
        if (s.rewardMode == com.earnd.app.data.entity.RewardMode.ALL_DONE) return nextRewardOfDay(day, s, all)
        val per = clampReward(rewardOverride ?: rewardMinutes(h, s))
        if (day.done < day.required) return per
        if (!h.overTargetReward) return 0
        val cap = (day.required * per + 1) / 2
        return minOf(per, (cap - day.overEarned).coerceAtLeast(0))
    }

    fun dayComplete(h: HabitEntity, dayCheckIns: List<CheckInEntity>): Boolean = HabitProgress.isComplete(h, dayCheckIns)

    /**
     * One-tap amounts for the quantity dialog: a quarter and a half of the target, plus
     * what is left of it. Positive and distinct only; tapping a chip fills the field and
     * never submits, so a wrong guess costs nothing.
     */
    fun amountChips(target: Double?, logged: Double): List<Double> {
        if (target == null || target <= 0.0) return emptyList()
        val remaining = target - logged
        return listOf(target / 4, target / 2, remaining).filter { it > 0 }.distinct()
    }

    /**
     * What today can still pay, habits plus tasks, or null when the figure would be a guess:
     * in backfill mode (the promise is about today) and while the task nets are still loading
     * ([taskRemainingPayable] null). Display only: habits reuse [nextReward] exactly, so the
     * total never promises more than the taps themselves would pay.
     *
     * In ALL_DONE mode the habits part is the one flat lump, counted once while any habit
     * still closes the day open, not per habit. Task completion pays regardless of reward
     * mode (TaskService.complete has no mode gate), so the task part always counts.
     */
    fun stillEarnableToday(
        dayHabits: List<Pair<HabitEntity, List<CheckInEntity>>>,
        s: Settings,
        taskRemainingPayable: List<Int>?,
        backfill: Boolean = false,
    ): Int? {
        if (backfill) return null
        val tasks = taskRemainingPayable?.sumOf { it.coerceAtLeast(0) } ?: return null
        val habits = if (s.rewardMode == com.earnd.app.data.entity.RewardMode.ALL_DONE) {
            if (dayHabits.any { !HabitProgress.isComplete(it.first, it.second) }) ALL_DONE_BONUS_MIN else 0
        } else {
            dayHabits.sumOf { (h, before) -> nextReward(h, before, s, dayHabits) }
        }
        return habits + tasks
    }

    /** Short schedule text for lists, e.g. "Daily", "Mon Wed Fri", "Every 3 days", "3x / week". */
    fun scheduleSummary(h: HabitEntity): String {
        val base = when (h.scheduleKind) {
            com.earnd.app.data.entity.ScheduleKind.DAILY -> Str.get(R.string.rrule_daily)
            com.earnd.app.data.entity.ScheduleKind.WEEKDAYS -> {
                val mask = h.weekdayMask and 0b1111111
                when (mask) {
                    0b1111111 -> Str.get(R.string.rrule_daily)
                    0b0011111 -> Str.get(R.string.rrule_weekdays)
                    0b1100000 -> Str.get(R.string.habits_sched_weekends)
                    else -> java.time.DayOfWeek.entries.filter { mask and (1 shl (it.value - 1)) != 0 }
                        .joinToString(" ") { it.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()) }
                }
            }
            com.earnd.app.data.entity.ScheduleKind.EVERY_N_DAYS ->
                if (h.everyNDays <= 1) Str.get(R.string.rrule_daily) else Str.plural(R.plurals.rrule_every_days, h.everyNDays)
            com.earnd.app.data.entity.ScheduleKind.TIMES_PER_WEEK -> Str.get(R.string.habits_sched_x_week, h.timesPerWeek)
            com.earnd.app.data.entity.ScheduleKind.RULE ->
                com.earnd.app.domain.RRule.parseOrNull(h.scheduleRule)?.summary(start = java.time.LocalDate.ofEpochDay(h.anchorEpochDay))
                    ?: Str.get(R.string.habits_sched_custom)
        }
        return if (h.timesPerDay > 1) Str.get(R.string.habits_sched_times_a_day, base, h.timesPerDay) else base
    }

    /** Parses a user-typed amount ("2", "1,5", "0.25"); null when not a positive number. */
    fun parseAmount(text: String): Double? =
        text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }

    fun formatAmount(q: Double): String =
        if (q % 1.0 == 0.0) q.toLong().toString() else "%.2f".format(java.util.Locale.ROOT, q).trimEnd('0').trimEnd('.')

    /** Moves the item at [from] to [to], clamping [to] to the list bounds. */
    fun <T> move(list: List<T>, from: Int, to: Int): List<T> {
        if (from !in list.indices) return list
        val target = to.coerceIn(0, list.lastIndex)
        if (from == target) return list
        return list.toMutableList().apply { add(target, removeAt(from)) }
    }
}
