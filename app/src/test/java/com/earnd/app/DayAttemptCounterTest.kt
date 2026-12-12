package com.earnd.app

import com.earnd.app.blocking.DayAttemptCounter
import com.earnd.app.blocking.countsAttempt
import com.earnd.app.domain.BlockCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DayAttemptCounterTest {

    @Test fun countsWithinDay() {
        val counter = DayAttemptCounter()
        assertEquals(1, counter.hit(10))
        assertEquals(2, counter.hit(10))
        assertEquals(3, counter.hit(10))
        assertEquals(3, counter.current(10))
    }

    @Test fun resetsOnNewDay() {
        val counter = DayAttemptCounter()
        counter.hit(10)
        counter.hit(10)
        assertEquals(1, counter.hit(11))
        assertEquals(1, counter.current(11))
        assertEquals(0, counter.current(10))
    }

    @Test fun onlyLockCausesCountAsAttempts() {
        assertTrue(countsAttempt(BlockCause.NO_BALANCE))
        assertTrue(countsAttempt(BlockCause.BEDTIME))
        assertFalse(countsAttempt(BlockCause.HARD_MODE))
        assertFalse(countsAttempt(BlockCause.FOCUS))
        assertFalse(countsAttempt(BlockCause.CONFIRM))
    }
}
