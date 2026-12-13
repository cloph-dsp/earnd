package com.earnd.app.domain

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.HabitEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every reward path bounds at the mint, whatever a restored row carried. */
class RewardClampTest {
    private fun habit(timesPerDay: Int = 1, reward: Int? = null) = HabitEntity(
        id = 1, name = "h", iconKey = "x", colorArgb = 0, timesPerDay = timesPerDay,
        anchorEpochDay = 0, createdAt = 0, rewardMinutes = reward,
    )

    @Test fun rewardMinutesCapsAnOverMaxRow() {
        assertEquals(600, HabitProgress.rewardMinutes(habit(reward = 99999), Settings()))
    }

    @Test fun rewardMinutesFloorsANegativeRow() {
        assertEquals(0, HabitProgress.rewardMinutes(habit(reward = -5), Settings()))
    }

    @Test fun dayCeilingDoesNotWrapForHugeTimesPerDay() {
        // timesPerDay is a user value a restore may carry at the int ceiling: the day total must stay finite.
        assertTrue(HabitProgress.dayCeiling(habit(timesPerDay = Int.MAX_VALUE), Settings()) >= 0)
    }

    @Test fun clampRewardBounds() {
        assertEquals(0, clampReward(-1))
        assertEquals(0, clampReward(0))
        assertEquals(600, clampReward(601))
        assertEquals(600, clampReward(600))
    }
}
