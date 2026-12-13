package com.earnd.app.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An app left open on a table is not use; a video that plays by itself is. */
class MeterIdleTest {
    private val now = 10_000_000L
    private val grace = MeterIdle.GRACE_MS

    @Test fun aRecentTouchCounts() {
        assertTrue(MeterIdle.counting(now, now - 5_000, passive = false))
    }

    @Test fun aTouchWithinTheGraceCounts() {
        assertTrue(MeterIdle.counting(now, now - grace + 1, passive = false))
    }

    @Test fun silenceForTheGraceStopsTheCount() {
        assertFalse(MeterIdle.counting(now, now - grace, passive = false))
        assertFalse(MeterIdle.counting(now, now - 20 * 60_000, passive = false))
    }

    @Test fun justOpenedIsNotIdle() {
        assertTrue(MeterIdle.counting(now, null, passive = false))
    }

    @Test fun aVideoPlayerCountsWithoutTouch() {
        assertTrue(MeterIdle.counting(now, now - 60 * 60_000, passive = true))
    }

    @Test fun armDueAfterOneSecondSinceLastArm() {
        assertFalse(MeterIdle.armDue(0, 999))
        assertTrue(MeterIdle.armDue(0, 1_000))
        assertFalse(MeterIdle.armDue(5_000, 5_999))
        assertTrue(MeterIdle.armDue(5_000, 6_000))
    }

    @Test fun onlyVideoPlayersArePassive() {
        assertTrue(MeterIdle.passive("com.google.android.youtube"))
        assertTrue(MeterIdle.passive("com.zhiliaoapp.musically"))
        assertFalse(MeterIdle.passive("com.reddit.frontpage"))
        assertFalse(MeterIdle.passive("com.instagram.android"))
        assertFalse(MeterIdle.passive(null))
    }
}
