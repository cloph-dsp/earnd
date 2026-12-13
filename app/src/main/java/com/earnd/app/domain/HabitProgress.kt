package com.earnd.app.domain

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity

/** Highest minutes one reward may mint; a restored row may carry anything. */
const val MAX_REWARD_MINUTES = 600

/** What an "only when everything is done" day pays, flat: a whole day's habits are one reward. */
const val ALL_DONE_BONUS_MIN = 10

/**
 * Clamp at the mint invariant: restore may carry anything, so every pay path bounds here.
 * Not shared with the settings codec, which clamps a setting rather than a mint.
 */
fun clampReward(minutes: Int): Int = minutes.coerceIn(0, MAX_REWARD_MINUTES)

/**
 * Pure completion and reward rules. A quantity habit (target > 0) is complete when its
 * check-in amounts add up to the target; any other habit when it has `timesPerDay` check-ins.
 */
object HabitProgress {
    fun required(h: HabitEntity): Int = h.timesPerDay.coerceAtLeast(1)

    fun isQuantity(h: HabitEntity): Boolean = (h.targetQuantity ?: 0.0) > 0.0

    fun quantity(dayCheckIns: List<CheckInEntity>): Double = dayCheckIns.sumOf { it.quantity ?: 0.0 }

    /** Completed units for the day, comparable with [required]. */
    fun doneUnits(h: HabitEntity, dayCheckIns: List<CheckInEntity>): Int =
        if (isQuantity(h)) { if (quantity(dayCheckIns) >= h.targetQuantity!!) required(h) else 0 }
        else dayCheckIns.size

    fun isComplete(h: HabitEntity, dayCheckIns: List<CheckInEntity>): Boolean =
        doneUnits(h, dayCheckIns) >= required(h)

    /** Minutes for one check-in of [h]: the habit's override or the global default. */
    fun rewardMinutes(h: HabitEntity, s: Settings): Int =
        clampReward(h.rewardMinutes ?: s.defaultHabitRewardMin)

    /**
     * Minutes the habit is worth for a whole day: the per-habit price a preview shows. The "all done"
     * lump itself is flat ([ALL_DONE_BONUS_MIN]), not a sum of these.
     */
    fun dayValue(h: HabitEntity, s: Settings): Int =
        (rewardMinutes(h, s).toLong() * if (isQuantity(h)) 1 else required(h))
            .coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    /**
     * Most one day can pay for [h]. Counted habits pay the target in full ([required] x
     * per-check-in), then overflow up to the [checkInReward] cap `(required * per + 1) / 2`;
     * quantity habits pay once and over-target-off pays no overflow, so both stop at the base.
     * An explicit [perCheckIn] (a timed habit's best option) reprices the base too: [dayValue]
     * is priced at [rewardMinutes], not at a timed option's reward.
     */
    fun dayCeiling(h: HabitEntity, s: Settings, perCheckIn: Int = rewardMinutes(h, s)): Int {
        val base = perCheckIn.toLong() * if (isQuantity(h)) 1 else required(h)
        if (isQuantity(h) || !h.overTargetReward) return base.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        return (base + (base + 1) / 2).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Whether a new check-in earns, given the day's check-ins before it and after it.
     * Counted habits always earn (`timesPerDay` is a target, not a cap; see [checkInReward] for the
     * overflow cap); quantity habits earn once, on reaching the target.
     */
    fun earns(h: HabitEntity, before: List<CheckInEntity>, after: List<CheckInEntity>): Boolean =
        if (isQuantity(h)) !isComplete(h, before) && isComplete(h, after)
        else true

    /**
     * Minutes for the next counted check-in given the day's [before] check-ins and the per-check-in
     * [perCheckIn] reward. The first `timesPerDay` check-ins earn in full. Check-ins beyond the
     * target also earn, but the day's total overflow is capped at +50% of the target reward
     * (`ceil(timesPerDay * perCheckIn / 2)`), so spamming the button cannot farm minutes.
     */
    fun checkInReward(h: HabitEntity, before: List<CheckInEntity>, perCheckIn: Int): Int {
        val n = required(h)
        if (before.size < n) return perCheckIn
        if (!h.overTargetReward) return 0
        // Round up so a one-a-day habit gets the promised +50%, not +40% from integer truncation.
        val cap = (n * perCheckIn + 1) / 2
        val extraSoFar = before.sortedBy { it.at }.drop(n).sumOf { it.minutesEarned }
        return minOf(perCheckIn, (cap - extraSoFar).coerceAtLeast(0))
    }

    fun tapAllowed(day: HabitDay?, allowOverflow: Boolean): Boolean =
        day != null && (!day.complete || (allowOverflow && !isQuantity(day.habit) && day.habit.overTargetReward))

    fun photoRequired(h: HabitEntity, s: Settings): Boolean = h.photoRequired ?: s.photoRequiredDefault
}
