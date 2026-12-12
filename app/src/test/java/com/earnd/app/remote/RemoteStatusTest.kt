package com.earnd.app.remote

import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/** Status counts completion the way the phone does ([com.earnd.app.domain.HabitProgress]). */
class RemoteStatusTest {

    private fun habit(id: Long, times: Int = 1, target: Double? = null) =
        HabitEntity(
            id = id, name = "h$id", iconKey = "x", colorArgb = 0, anchorEpochDay = 0,
            createdAt = 0, timesPerDay = times, targetQuantity = target,
        )

    private fun checkIn(habitId: Long, quantity: Double? = null, at: Long = 0) =
        CheckInEntity(habitId = habitId, epochDay = 0, at = at, quantity = quantity, minutesEarned = 0)

    @Test fun quantityHabitBelowTargetIsNotComplete() {
        val h = habit(1, target = 2000.0)
        assertEquals(0, completedCount(listOf(h), mapOf(1L to listOf(checkIn(1, 200.0)))))
    }

    @Test fun quantityHabitAtTargetIsComplete() {
        val h = habit(1, target = 2000.0)
        assertEquals(1, completedCount(listOf(h), mapOf(1L to listOf(checkIn(1, 2000.0)))))
    }

    @Test fun countedHabitOneOfThreeIsNotComplete() {
        val h = habit(1, times = 3)
        assertEquals(0, completedCount(listOf(h), mapOf(1L to listOf(checkIn(1), checkIn(1, at = 1)))))
    }

    @Test fun countedHabitThreeOfThreeIsComplete() {
        val h = habit(1, times = 3)
        assertEquals(1, completedCount(listOf(h), mapOf(1L to listOf(checkIn(1), checkIn(1, at = 1), checkIn(1, at = 2)))))
    }
}
