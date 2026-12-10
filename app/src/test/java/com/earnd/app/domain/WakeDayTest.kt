package com.earnd.app.domain

import com.earnd.app.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class WakeDayTest {
    private val zone = ZoneId.of("Europe/Lisbon")
    private var now = 0L

    private val clock = object : Clock {
        override fun now(): Long = now
        override fun zone(): ZoneId = zone
    }

    private fun at(hour: Int, minute: Int = 0, day: Long = 20_000L): Long {
        val date = java.time.LocalDate.ofEpochDay(day)
        return date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
    }

    @Test fun beforeFourBelongsToThePreviousDay() {
        assertEquals(19_999L, WakeDay.key(clock, at(3, 59)))
        assertEquals(20_000L, WakeDay.key(clock, at(4, 0)))
        assertEquals(20_000L, WakeDay.key(clock, at(23, 59)))
    }

    @Test fun startingMarksOnlyThatDay() {
        now = at(7, 30)
        assertFalse(WakeDay.started(Settings(), clock))
        val started = WakeDay.start(Settings(), clock)
        assertTrue(WakeDay.started(started, clock))
        assertEquals(now, WakeDay.startedAt(started, clock))
        now = at(7, 30, day = 20_001L)
        assertFalse(WakeDay.started(started, clock))
        assertNull(WakeDay.startedAt(started, clock))
    }

    @Test fun aLateNightStartStaysYesterday() {
        now = at(1, 0)
        val started = WakeDay.start(Settings(), clock)
        assertEquals(19_999L, started.wakeStartDay)
        // The same morning, before 04:00, is still the previous day: the gate stays away.
        now = at(3, 30)
        assertTrue(WakeDay.started(started, clock))
        now = at(4, 30)
        assertFalse(WakeDay.started(started, clock))
    }
}
