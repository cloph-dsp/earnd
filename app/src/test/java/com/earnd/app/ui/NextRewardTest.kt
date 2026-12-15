package com.earnd.app.ui

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.RewardMode
import com.earnd.app.domain.ALL_DONE_BONUS_MIN
import com.earnd.app.domain.HabitDay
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
        // The lump is flat: three check-ins of a 5-min habit still pay one ten-minute bonus.
        assertEquals(10, HabitRules.nextReward(h, listOf(checkIn(0), checkIn(0)), s))
        assertEquals(ALL_DONE_BONUS_MIN, HabitRules.nextReward(h, listOf(checkIn(0), checkIn(0)), s))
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

    @Test fun backfilledTapNeverPromisesMinutes() {
        val s = Settings(defaultHabitRewardMin = 5)
        // A past day's minutes are minted already expired (HabitService), so even its first tap
        // hands over nothing spendable: the row must not offer minutes the tap will not pay.
        assertEquals(0, HabitRules.nextReward(habit(), emptyList(), s, backfill = true))
        // An earlier check-in that paid 0 still pays nothing on the next tap of that past day.
        assertEquals(0, HabitRules.nextReward(habit(timesPerDay = 2), listOf(checkIn(0)), s, backfill = true))
        assertEquals(0, HabitRules.nextReward(habit(), emptyList(), s, backfill = true,
            dayCore = listOf(habit() to emptyList<CheckInEntity>())))
    }

    // ---- nextRewardOfDay: the lock row's preview from day aggregates ----

    private fun day(h: HabitEntity, done: Int, overEarned: Int = 0, quantity: Double = 0.0) =
        HabitDay(habit = h, done = done, required = com.earnd.app.domain.HabitProgress.required(h),
            quantity = quantity, overEarned = overEarned)

    @Test fun ofDayCountedBeforeCapPaysInFull() {
        val s = Settings(defaultHabitRewardMin = 5)
        assertEquals(5, HabitRules.nextRewardOfDay(day(habit(), done = 0), s, listOf(day(habit(), 0))))
    }

    @Test fun ofDayCountedAtCapShowsThePartialOverflow() {
        val s = Settings(defaultHabitRewardMin = 5)
        // One target tap already paid (overEarned counts only overflow): the +50% cap leaves 3.
        val d = day(habit(), done = 1, overEarned = 0)
        assertEquals(3, HabitRules.nextRewardOfDay(d, s, listOf(d)))
    }

    @Test fun ofDayCountedAtOrPastCapPaysZero() {
        val s = Settings(defaultHabitRewardMin = 5)
        val atCap = day(habit(), done = 1, overEarned = 3)
        assertEquals(0, HabitRules.nextRewardOfDay(atCap, s, listOf(atCap)))
        val pastCap = day(habit(), done = 1, overEarned = 5)
        assertEquals(0, HabitRules.nextRewardOfDay(pastCap, s, listOf(pastCap)))
        // overflow off: any tap past the target pays nothing.
        val noOverflow = day(habit(overTarget = false), done = 1, overEarned = 0)
        assertEquals(0, HabitRules.nextRewardOfDay(noOverflow, s, listOf(noOverflow)))
    }

    @Test fun ofDayQuantityPaysOnlyUntilComplete() {
        val s = Settings(defaultHabitRewardMin = 5)
        val h = habit(target = 10.0)
        val open = day(h, done = 0, quantity = 3.0)
        assertEquals(5, HabitRules.nextRewardOfDay(open, s, listOf(open)))
        val done = day(h, done = 1, quantity = 10.0)
        assertEquals(0, HabitRules.nextRewardOfDay(done, s, listOf(done)))
    }

    @Test fun ofDayAllDoneNonClosingTapPaysZero() {
        val s = Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE)
        val d = day(habit(timesPerDay = 3), done = 1)
        assertEquals(0, HabitRules.nextRewardOfDay(d, s, listOf(d)))
    }

    @Test fun ofDayAllDoneClosingTapPaysTheWholeLumpOnlyWhenOthersAreComplete() {
        val s = Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE)
        val mine = day(habit(id = 1), done = 0)
        val otherPending = day(habit(id = 2), done = 0)
        assertEquals(0, HabitRules.nextRewardOfDay(mine, s, listOf(mine, otherPending)))
        val otherDone = day(habit(id = 2), done = 1)
        assertEquals(10, HabitRules.nextRewardOfDay(mine, s, listOf(mine, otherDone)))
    }

    // ---- focusRewardOfDay: the focus promise mirrors the pay path (session override) ----

    @Test fun focusOverrideReplacesHabitPerCheckIn() {
        val s = Settings(defaultHabitRewardMin = 5)
        val d = day(habit(), done = 0)
        assertEquals(30, HabitRules.focusRewardOfDay(d, s, listOf(d), rewardOverride = 30))
        // The ordinary preview would have promised only the habit's 5.
        assertEquals(5, HabitRules.nextRewardOfDay(d, s, listOf(d)))
    }

    @Test fun focusOverflowOffCompletePaysZero() {
        val s = Settings(defaultHabitRewardMin = 5)
        val d = day(habit(overTarget = false), done = 1)
        assertEquals(0, HabitRules.focusRewardOfDay(d, s, listOf(d), rewardOverride = 30))
    }

    @Test fun focusOverflowPartialCapUsesTheOverride() {
        val s = Settings(defaultHabitRewardMin = 5)
        // required 1, override 10: cap = (1*10+1)/2 = 5, so a completed day promises 5.
        val d = day(habit(), done = 1, overEarned = 0)
        assertEquals(5, HabitRules.focusRewardOfDay(d, s, listOf(d), rewardOverride = 10))
    }

    @Test fun focusAllDoneClosingPaysLumpNotClosingPaysZero() {
        val s = Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE)
        val mine = day(habit(id = 1, timesPerDay = 3), done = 2)
        val otherDone = day(habit(id = 2), done = 1)
        val otherPending = day(habit(id = 2), done = 0)
        assertEquals(0, HabitRules.focusRewardOfDay(mine, s, listOf(mine, otherPending), rewardOverride = 30))
        // The lump is one flat bonus whatever the habits are worth, and the session override does not move it.
        assertEquals(10, HabitRules.focusRewardOfDay(mine, s, listOf(mine, otherDone), rewardOverride = 30))
    }

    @Test fun focusQuantityPaysZeroInBothModes() {
        val h = habit(target = 10.0)
        val d = day(h, done = 0, quantity = 3.0)
        assertEquals(0, HabitRules.focusRewardOfDay(d, Settings(defaultHabitRewardMin = 5), listOf(d), rewardOverride = 30))
        assertEquals(0, HabitRules.focusRewardOfDay(
            d, Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE), listOf(d), rewardOverride = 30))
    }

    // ---- stillEarnableToday: today's remaining ceiling, habits plus tasks ----

    @Test fun stillEarnableSumsNextRewardsAndTaskRemainders() {
        val s = Settings(defaultHabitRewardMin = 5)
        val day = listOf(
            habit(id = 1) to emptyList<CheckInEntity>(),
            habit(id = 2, timesPerDay = 3) to listOf(checkIn(5)),
        )
        assertEquals(5 + 5 + 12 + 3, HabitRules.stillEarnableToday(day, s, listOf(12, 3)))
    }

    @Test fun stillEarnableAllDoneCountsTheLumpOnce() {
        val s = Settings(defaultHabitRewardMin = 5, rewardMode = RewardMode.ALL_DONE)
        val day = listOf(
            habit(id = 1) to emptyList<CheckInEntity>(),
            habit(id = 2) to emptyList<CheckInEntity>(),
        )
        // Two habits still open, one flat lump between them, plus the tasks (mode-independent).
        assertEquals(ALL_DONE_BONUS_MIN + 7, HabitRules.stillEarnableToday(day, s, listOf(7)))
        val closed = listOf(habit(id = 1) to listOf(checkIn(5)), habit(id = 2) to listOf(checkIn(5)))
        assertEquals(7, HabitRules.stillEarnableToday(closed, s, listOf(7)))
    }

    @Test fun stillEarnableIsNullWhileTaskNetsLoadAndInBackfill() {
        val s = Settings(defaultHabitRewardMin = 5)
        val day = listOf(habit(id = 1) to emptyList<CheckInEntity>())
        assertEquals(null, HabitRules.stillEarnableToday(day, s, taskRemainingPayable = null))
        assertEquals(null, HabitRules.stillEarnableToday(day, s, listOf(5), backfill = true))
    }

    @Test fun ofDayMatchesNextRewardForTheSameDay() {
        val s = Settings(defaultHabitRewardMin = 5)
        // cap 5/1: one paid tap, one overflow tap of 3, so overEarned = 8 -> the next pays 0.
        val d = day(habit(), done = 2, overEarned = 8)
        val before = listOf(checkIn(5), checkIn(3))
        assertEquals(HabitRules.nextReward(habit(), before, s), HabitRules.nextRewardOfDay(d, s, listOf(d)))
    }
}
