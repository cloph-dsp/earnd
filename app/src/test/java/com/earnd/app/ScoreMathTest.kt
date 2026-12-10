package com.earnd.app

import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.ScheduleKind
import com.earnd.app.domain.ScoreMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.pow

class ScoreMathTest {
    private val today = LocalDate.of(2026, 3, 18) // Wednesday

    private fun habit(
        anchor: LocalDate,
        kind: ScheduleKind = ScheduleKind.DAILY,
        mask: Int = 0b1111111,
        timesPerDay: Int = 1,
    ) = HabitEntity(
        id = 1, name = "h", iconKey = "x", colorArgb = 0, scheduleKind = kind,
        weekdayMask = mask, timesPerDay = timesPerDay,
        anchorEpochDay = anchor.toEpochDay(), createdAt = anchor.toEpochDay() * 86_400_000L,
    )

    private fun counts(from: LocalDate, to: LocalDate, done: (LocalDate) -> Int): Map<Long, Int> {
        val out = mutableMapOf<Long, Int>()
        var day = from
        while (!day.isAfter(to)) {
            out[day.toEpochDay()] = done(day)
            day = day.plusDays(1)
        }
        return out
    }

    @Test fun perfectDaily() {
        val anchor = today.minusDays(29)
        val h = habit(anchor)
        val mult = ScoreMath.multiplier(1.0)
        val expected = 1.0 - mult.pow(30)
        val actual = ScoreMath.strength(h, today, counts(anchor, today) { 1 })
        assertEquals(expected, actual, 1e-9)
        assertTrue(actual > 0.7)
    }

    @Test fun singleMissDecays() {
        val anchor = today.minusDays(29)
        val h = habit(anchor)
        val mult = ScoreMath.multiplier(1.0)
        val prev = 1.0 - mult.pow(29)
        val actual = ScoreMath.strength(h, today, counts(anchor, today) { if (it == today) 0 else 1 })
        assertEquals(prev * mult, actual, 1e-9)
        assertTrue(actual < prev)
    }

    @Test fun skipFreezes() {
        val anchor = today.minusDays(9)
        val h = habit(anchor)
        val skip = { d: LocalDate -> d.isAfter(today.minusDays(3)) }
        val c = counts(anchor, today) { if (skip(it)) 0 else 1 }
        // f = 7 scheduled non-skip / 10 calendar days; only those 7 perfect days move the score.
        val mult = ScoreMath.multiplier(0.7)
        assertEquals(1.0 - mult.pow(7), ScoreMath.strength(h, today, c, skip), 1e-9)
        assertTrue(ScoreMath.strength(h, today, c, skip) > ScoreMath.strength(h, today, c))
    }

    @Test fun last7ScheduledOnly() {
        // Mon/Wed/Fri habit; last 7 days are Thu 12th..Wed 18th, scheduled Fri/Mon/Wed.
        val anchor = today.minusDays(30)
        val h = habit(anchor, kind = ScheduleKind.WEEKDAYS, mask = 0b0010101)
        val fri = LocalDate.of(2026, 3, 13)
        val c = counts(today.minusDays(6), today) { day ->
            when (day) {
                fri -> 0
                LocalDate.of(2026, 3, 16), today -> 1
                else -> 5 // unscheduled check-ins never count
            }
        }
        assertEquals(2 to 3, ScoreMath.last7(h, today, c))
    }
}
