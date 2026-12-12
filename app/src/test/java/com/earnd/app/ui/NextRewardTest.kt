package com.earnd.app.ui

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.RewardMode
import com.earnd.app.ui.habits.HabitRules
import org.junit.Assert.assertEquals
import org.junit.Test

/** The row's preview must match what the next tap pays (HabitProgress/HabitService rules). */
class NextRewardTest {
    private fun habit(
        timesPerDay: Int = 1, overTarget: Boolean = true, target: Double? = null,
        id: Long = 1, bonus: Boolean = false,
    ) = HabitEntity(id = id, name = "x", iconKey = "star", colorArgb = 0, anchorEpochDay = 0, createdAt = 0,
        timesPerDay = timesPerDay, overTargetReward = overTarget, targetQuantity = target, bonus = bonus)

    private var nextId = 1L
    private fun checkIn(minutes: Int, quantity: Double? = null) =
        CheckInEntity(id = nextId++, habitId = 1, epochDay = 0, at = nextId, quantity = quantity, minutesEarned = minutes)

    @Test fun countedBeforeCapPaysInFull() {
        val s = Settings(defaultHabitRewardMin = 5)
        assertEquals(5, HabitRules.nextReward(habit(), emptyList(), s))
    }

    @Test fun countedAtCapShowsThePartialOverflow() {
        val s = Settings(defaultHabitRewardMin = 5)
        // One 1x/day check-in already paid: the +50% cap leaves 3 for the next tap.
        assertEquals(3, HabitRules.nextReward(habit(), listOf(checkIn(5)), s))
    }

    @Test fun countedPastCapPaysZero() {
        val s = Settings(defaultHabitRewardMin = 5)
        assertEquals(0, HabitRules.nextReward(habit(), listOf(checkIn(5), checkIn(3)), s))
    }

    @Test fun allDoneNonClosingTapPaysZero() {
        val s = Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE)
        // 1 of 3 required: this tap does not close the habit, so it contributes nothing yet.
        assertEquals(0, HabitRules.nextReward(habit(timesPerDay = 3), listOf(checkIn(0)), s))
    }

    @Test fun allDoneClosingTapShowsTheDayLump() {
        val s = Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE)
        val h = habit(timesPerDay = 3)
        assertEquals(15, HabitRules.nextReward(h, listOf(checkIn(0), checkIn(0)), s))
    }

    @Test fun allDoneClosingHabitAlonePaysZeroWhileOthersPending() {
        val s = Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE)
        val h = habit(id = 1)
        val other = habit(id = 2)
        val core = listOf(h to emptyList<CheckInEntity>(), other to emptyList<CheckInEntity>())
        assertEquals(0, HabitRules.nextReward(h, emptyList(), s, core))
    }

    @Test fun allDoneClosingTapPaysTheWholeDayLump() {
        val s = Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE)
        val h = habit(id = 1)
        val other = habit(id = 2)
        val core = listOf(h to emptyList<CheckInEntity>(), other to listOf(checkIn(5)))
        assertEquals(10, HabitRules.nextReward(h, emptyList(), s, core))
    }

    @Test fun allDoneBonusHabitCountsInTheLumpAsTheServiceDoes() {
        val s = Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE)
        val h = habit(id = 1)
        val bonus = habit(id = 2, bonus = true)
        // Bonus habits stay in core in ALL_DONE (HabitService.core), so they both block and pay.
        val pending = listOf(h to emptyList<CheckInEntity>(), bonus to emptyList<CheckInEntity>())
        assertEquals(0, HabitRules.nextReward(h, emptyList(), s, pending))
        val done = listOf(h to emptyList<CheckInEntity>(), bonus to listOf(checkIn(5)))
        assertEquals(10, HabitRules.nextReward(h, emptyList(), s, done))
    }

    @Test fun allDoneCompleteHabitPaysZero() {
        val s = Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE)
        assertEquals(0, HabitRules.nextReward(habit(timesPerDay = 3), listOf(checkIn(0), checkIn(0), checkIn(0)), s))
    }

    @Test fun quantityPaysOnlyOnReachingTarget() {
        val s = Settings(defaultHabitRewardMin = 5)
        val h = habit(target = 10.0)
        // Amount is chosen in the dialog: below target a tap may still close it, so the reward is shown.
        assertEquals(5, HabitRules.nextReward(h, listOf(checkIn(0, quantity = 3.0)), s))
        assertEquals(0, HabitRules.nextReward(h, listOf(checkIn(5, quantity = 10.0)), s))
    }

    @Test fun backfilledTapOnADayThatAlreadyPaidShowsNothing() {
        val s = Settings(defaultHabitRewardMin = 5)
        // Yesterday already paid this habit: adding another tap there pays nothing, so it promises nothing.
        assertEquals(0, HabitRules.nextReward(habit(), listOf(checkIn(5)), s, backfill = true))
    }

    @Test fun backfilledFirstTapKeepsTheNormalPreview() {
        val s = Settings(defaultHabitRewardMin = 5)
        assertEquals(5, HabitRules.nextReward(habit(), emptyList(), s, backfill = true))
        // An earlier check-in that paid 0 does not count as "already paid".
        assertEquals(5, HabitRules.nextReward(habit(timesPerDay = 2), listOf(checkIn(0)), s, backfill = true))
    }
}
