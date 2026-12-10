package com.earnd.app

import com.earnd.app.domain.PassIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassIdleTest {

    @Test fun spendSessionIdlingEnds() {
        assertTrue(PassIdle.shouldEnd(isSpend = true, counting = false))
    }

    @Test fun allDoneSessionNeverEnds() {
        assertFalse(PassIdle.shouldEnd(isSpend = false, counting = false))
    }

    @Test fun countingSessionNeverEnds() {
        assertFalse(PassIdle.shouldEnd(isSpend = true, counting = true))
        assertFalse(PassIdle.shouldEnd(isSpend = false, counting = true))
    }

    @Test fun waitMsUntilGraceExpiry() {
        assertEquals(90_000L, PassIdle.waitMs(lastTouch = 1_000_000L, now = 1_030_000L, graceMs = 120_000L))
    }

    @Test fun waitMsAtOrPastGraceIsZero() {
        assertEquals(0L, PassIdle.waitMs(lastTouch = 1_000_000L, now = 1_120_000L, graceMs = 120_000L))
        assertEquals(0L, PassIdle.waitMs(lastTouch = 1_000_000L, now = 1_500_000L, graceMs = 120_000L))
    }

    @Test fun waitMsWithoutTouchIsNull() {
        assertNull(PassIdle.waitMs(lastTouch = null, now = 1_030_000L, graceMs = 120_000L))
    }
}
