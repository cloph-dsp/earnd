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
        timesPerWeek: Int = 0,
        archived: Boolean = false,
    ) = HabitEntity(
        id = 1, name = "h", iconKey = "x", colorArgb = 0, scheduleKind = kind,
        weekdayMask = mask, timesPerDay = timesPerDay, timesPerWeek = timesPerWeek,
        archived = archived,
        anchorEpochDay = anchor.toEpochDay(), createdAt = anchor.toEpochDay() * 86_400_000L,
    )

    private val currentMonday: LocalDate get() = today.with(java.time.DayOfWeek.MONDAY)
    private val tpwAnchor: LocalDate get() = currentMonday.minusWeeks(8)

    /** Mon/Tue/Wed done every week from [from] to today, nothing else. */
    private fun tpwCounts(from: LocalDate): Map<Long, Int> =
        counts(from, today) { if (it.dayOfWeek.value <= 3) 1 else 0 }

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

    @Test fun tpwPerfectQuota() {
        val h = habit(tpwAnchor, kind = ScheduleKind.TIMES_PER_WEEK, timesPerWeek = 3)
        val c = tpwCounts(tpwAnchor)
        assertEquals(3 to 3, ScoreMath.last7(h, today, c))
        assertTrue(ScoreMath.strength(h, today, c) >= 0.9)
    }

    @Test fun tpwBackLoadedQuotaNoCurrentDip() {
        // Done Thu/Fri/Sat only; today is Wednesday, so the unfinished current block
        // has its quota days still ahead and must not step the score down yet.
        val h = habit(tpwAnchor, kind = ScheduleKind.TIMES_PER_WEEK, timesPerWeek = 3)
        val c = counts(tpwAnchor, today) { if (it.dayOfWeek.value >= 4) 1 else 0 }
        assertTrue(ScoreMath.strength(h, today, c) >= 0.9)
    }

    @Test fun tpwZeroDecaysToZero() {
        val h = habit(tpwAnchor, kind = ScheduleKind.TIMES_PER_WEEK, timesPerWeek = 3)
        val c = counts(tpwAnchor, today) { 0 }
        assertEquals(0 to 3, ScoreMath.last7(h, today, c))
        assertEquals(0.0, ScoreMath.strength(h, today, c), 1e-9)
    }

    @Test fun tpwVacationWeekFreezes() {
        val h = habit(tpwAnchor, kind = ScheduleKind.TIMES_PER_WEEK, timesPerWeek = 3)
        val vacMon = currentMonday.minusWeeks(2)
        val skip = { d: LocalDate -> !d.isBefore(vacMon) && d.isBefore(vacMon.plusDays(7)) }
        val c = counts(tpwAnchor, today) { if (skip(it)) 0 else if (it.dayOfWeek.value <= 3) 1 else 0 }
        assertEquals(3 to 3, ScoreMath.last7(h, today, c, skip))
        assertTrue(ScoreMath.strength(h, today, c, skip) >= 0.9)
        assertTrue(ScoreMath.strength(h, today, c, skip) > ScoreMath.strength(h, today, c))
    }

    @Test fun tpwArchivedViewIsTheStatsTruth() {
        val archived = habit(tpwAnchor, kind = ScheduleKind.TIMES_PER_WEEK, timesPerWeek = 3, archived = true)
        val c = tpwCounts(tpwAnchor)
        assertEquals(0.0, ScoreMath.strength(archived, today, c), 1e-9)
        val view = archived.copy(archived = false)
        assertEquals(3 to 3, ScoreMath.last7(view, today, c))
        assertTrue(ScoreMath.strength(view, today, c) >= 0.9)
    }
}
