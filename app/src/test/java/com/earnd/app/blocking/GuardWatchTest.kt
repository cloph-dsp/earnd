package com.earnd.app.blocking

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardWatchTest {
    @Test fun warnsOnlyWhenWantedButOff() {
        assertTrue(GuardWatch.shouldWarn(blockingEnabled = true, serviceEnabled = false))
        assertFalse(GuardWatch.shouldWarn(blockingEnabled = true, serviceEnabled = true))
        assertFalse(GuardWatch.shouldWarn(blockingEnabled = false, serviceEnabled = false))
    }

    @Test fun pausedWhenListedButNotRunningPastGrace() {
        assertTrue(GuardWatch.paused(enabled = true, running = false, processAgeMs = 20_000L))
    }

    @Test fun notPausedWhileRunning() {
        assertFalse(GuardWatch.paused(enabled = true, running = true, processAgeMs = 60_000L))
    }

    @Test fun notPausedWhenBlockingIsOff() {
        assertFalse(GuardWatch.paused(enabled = false, running = false, processAgeMs = 60_000L))
    }

    @Test fun notPausedBeforeTheStartGrace() {
        assertFalse(GuardWatch.paused(enabled = true, running = false, processAgeMs = 5_000L))
    }

    @Test fun runningFlagDrivesTheRule() {
        GuardWatch.setRunning(true)
        try {
            assertTrue(GuardWatch.running.value)
            assertFalse(GuardWatch.paused(enabled = true, running = GuardWatch.running.value, processAgeMs = 60_000L))
            GuardWatch.setRunning(false)
            assertFalse(GuardWatch.running.value)
            assertTrue(GuardWatch.paused(enabled = true, running = GuardWatch.running.value, processAgeMs = 60_000L))
        } finally {
            GuardWatch.setRunning(false)
        }
    }
}
