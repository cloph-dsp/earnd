package com.earnd.app.domain

import org.junit.Assert.assertEquals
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

    @Test fun idleTimerFiringWhileStillCountingRearms() {
        assertEquals(PassIdle.Next.Rearm, PassIdle.next(fired = true, isSpend = true, counting = true))
    }

    @Test fun idleTimerFiringWhenNotCountingEndsThePass() {
        assertEquals(PassIdle.Next.End, PassIdle.next(fired = true, isSpend = true, counting = false))
    }

    @Test fun idleTimerFiringWithoutASpendPassDisarms() {
        assertEquals(PassIdle.Next.Disarm, PassIdle.next(fired = true, isSpend = false, counting = false))
        assertEquals(PassIdle.Next.Disarm, PassIdle.next(fired = true, isSpend = false, counting = true))
    }

    /** A timer still pending means the pass is armed: the state the touch handler relies on to re-arm. */
    @Test fun aPendingTimerKeepsThePassArmed() {
        assertEquals(PassIdle.Next.Rearm, PassIdle.next(fired = false, isSpend = true, counting = true))
    }

    @Test fun onlyVideoPlayersArePassive() {
        assertTrue(MeterIdle.passive("com.google.android.youtube"))
        assertTrue(MeterIdle.passive("com.zhiliaoapp.musically"))
        assertFalse(MeterIdle.passive("com.reddit.frontpage"))
        assertFalse(MeterIdle.passive("com.instagram.android"))
        assertFalse(MeterIdle.passive(null))
    }
}
