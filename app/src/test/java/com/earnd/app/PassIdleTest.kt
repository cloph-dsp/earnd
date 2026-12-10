package com.earnd.app

import com.earnd.app.domain.PassIdle
import org.junit.Assert.assertFalse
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
}
