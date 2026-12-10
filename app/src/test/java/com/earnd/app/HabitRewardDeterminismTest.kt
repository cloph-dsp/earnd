package com.earnd.app

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.domain.HabitProgress
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class HabitRewardDeterminismTest {
    @Test fun sameInputsSameRewardTwice() {
        val day = LocalDate.of(2026, 3, 18).toEpochDay()
        val h = HabitEntity(
            id = 1, name = "h", iconKey = "x", colorArgb = 0, timesPerDay = 2,
            anchorEpochDay = day - 30, createdAt = 0, rewardMinutes = 10, overTargetReward = true,
        )
        val before = listOf(
            CheckInEntity(habitId = 1, epochDay = day, at = 1, minutesEarned = 10),
            CheckInEntity(habitId = 1, epochDay = day, at = 2, minutesEarned = 10),
            CheckInEntity(habitId = 1, epochDay = day, at = 3, minutesEarned = 3),
        )
        // Cap is ceil(2*10/2)=10, 3 already earned beyond target -> 7 left.
        val first = HabitProgress.checkInReward(h, before, HabitProgress.rewardMinutes(h, Settings()))
        val second = HabitProgress.checkInReward(h, before, HabitProgress.rewardMinutes(h, Settings()))
        assertEquals(first, second)
        assertEquals(7, first)
    }
}
