package com.earnd.app.ui.stats

import com.earnd.app.FakeClock
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class RegularityTest {
    private val zone = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 5, 14)

    private fun at(day: LocalDate, h: Int, m: Int): Long =
        day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    /** Offset 0 is [today]; the map key is the day the tap is stored under. */
    private fun onDay(offset: Long, h: Int, m: Int): Pair<Long, Long> =
        today.minusDays(offset).toEpochDay() to at(today.minusDays(offset), h, m)

    private fun summary(vararg rows: Pair<Long, Long>) =
        Regularity.summary(rows.toMap(), zone, today)

    @Test fun oddMedianAndHalfIqr() {
        val s = summary(onDay(0, 7, 0), onDay(1, 7, 20), onDay(2, 7, 40), onDay(3, 8, 0), onDay(4, 8, 20))!!
        assertEquals(7 * 60 + 40, s.medianMinuteOfDay)
        assertEquals((480 - 420) / 2, s.spreadMin) // q1 07:00, q3 08:00
        assertEquals(5, s.days)
    }

    @Test fun evenCountUsesTheLowerMiddle() {
        val s = summary(
            onDay(0, 6, 40), onDay(1, 6, 50), onDay(2, 7, 0),
            onDay(3, 7, 10), onDay(4, 7, 20), onDay(5, 7, 30),
        )!!
        assertEquals("lower of 07:00 and 07:10", 7 * 60, s.medianMinuteOfDay)
    }

    @Test fun spreadIsHalvedByIntegerDivision() {
        // n=5: q1 = 10, q3 = 35, so (35 - 10) / 2 = 12 (12.5 truncated).
        val s = summary(
            onDay(0, 0, 10), onDay(1, 0, 15), onDay(2, 0, 20), onDay(3, 0, 35), onDay(4, 0, 40),
        )!!
        assertEquals(12, (35 - 10) / 2)
        assertEquals(12, s.spreadMin)
    }

    @Test fun fourDaysSayNothing() {
        assertNull(summary(onDay(0, 7, 0), onDay(1, 7, 0), onDay(2, 7, 0), onDay(3, 7, 0)))
    }

    @Test fun countsPresentKeysOnlyAndIgnoresMissingDays() {
        // Sparse: five taps inside a 14-day window, no 00:00 for the nine missing days.
        val s = summary(onDay(0, 9, 0), onDay(3, 9, 0), onDay(5, 9, 0), onDay(9, 9, 0), onDay(13, 9, 0))!!
        assertEquals(5, s.days)
        assertEquals(9 * 60, s.medianMinuteOfDay)
        assertEquals(0, s.spreadMin)
    }

    @Test fun windowIsTodayMinus13ToToday() {
        val inWindow = summary(
            onDay(13, 7, 0), onDay(12, 7, 0), onDay(11, 7, 0), onDay(10, 7, 0), onDay(9, 7, 0),
        )!!
        assertEquals(5, inWindow.days)
        // today-14 is outside the window and must not count.
        val withOld = summary(
            onDay(14, 23, 0),
            onDay(13, 7, 0), onDay(12, 7, 0), onDay(11, 7, 0), onDay(10, 7, 0), onDay(9, 7, 0),
        )!!
        assertEquals(5, withOld.days)
        assertEquals(7 * 60, withOld.medianMinuteOfDay)
    }

    @Test fun fourAmIsMinute240OfThatEpochDay() {
        val s = summary(onDay(0, 4, 0), onDay(1, 4, 0), onDay(2, 4, 0), onDay(3, 4, 0), onDay(4, 4, 0))!!
        assertEquals(240, s.medianMinuteOfDay)
        assertEquals(5, s.days)
    }

    @Test fun midnightWrapKeepsTheClusterTogether() {
        val s = summary(
            onDay(0, 23, 0), onDay(1, 0, 5), onDay(2, 0, 5), onDay(3, 0, 10), onDay(4, 0, 10),
        )!!
        assertEquals(5, s.medianMinuteOfDay) // 00:05
        assertEquals(35, s.spreadMin) // q1 23:00, q3 00:10 after unwrapping
    }

    @Test fun wakeTapWritesOneRowAndPrunesOldOnes() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 10, 8, 0))
        val dao = FakeSettingDao()
        val todayKey = LocalDate.of(2026, 3, 10).toEpochDay()
        val old = LocalDate.of(2026, 3, 10).minusDays(31).toEpochDay()
        dao.rows.value = mapOf("raw.wake.at.$old" to "1")
        val repo = SettingsRepository(dao, clock)

        repo.update { it.copy(wakeStartDay = todayKey, wakeStartedAt = 111L) }

        val rows = dao.rows.value.filterKeys { it.startsWith("raw.wake.at.") }
        assertEquals(mapOf("raw.wake.at.$todayKey" to "111"), rows)
    }
}
