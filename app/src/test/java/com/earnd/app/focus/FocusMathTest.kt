package com.earnd.app.focus

import com.earnd.app.data.entity.FocusSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class FocusMathTest {

    // ---- dialSpFor: numeral tiers by rendered length (260dp ring) ----

    @Test fun dialSpShortStaysFullSize() {
        assertEquals(52, FocusMath.dialSpFor("25:00"))
        assertEquals(52, FocusMath.dialSpFor("9:59"))
    }

    @Test fun dialSpOneHourTierIsSmaller() {
        assertEquals(44, FocusMath.dialSpFor("1:00:00"))
    }

    @Test fun dialSpLongerTiersShrinkAgain() {
        assertEquals(40, FocusMath.dialSpFor("10:00:00"))
        assertEquals(40, FocusMath.dialSpFor("100:00:00"))
    }

    // ---- rearmAt: wall end, but never before the monotonic pair ages out ----

    private fun session() = FocusSessionEntity(
        habitId = 1, startedAt = 1_000L, durationMs = 25 * 60_000L,
    )

    @Test fun rearmWithoutPairUsesWallEnd() {
        assertEquals(FocusMath.endAt(session()), FocusMath.rearmAt(session(), wallNow = 2_000_000L, pairElapsed = null, elapsedNow = 999L))
    }

    @Test fun rearmYoungPairWaitsForPairRemainingWhenWallJumpedPastEnd() {
        // Pair started at elapsed 0, only 1m really passed, but the wall jumped past the end:
        // re-arm at wallNow + (25m - 1m), not at the (past) wall end.
        assertEquals(
            2_000_000L + 24 * 60_000L,
            FocusMath.rearmAt(session(), wallNow = 2_000_000L, pairElapsed = 0L, elapsedNow = 60_000L),
        )
    }

    // ---- displayElapsed: dial follows min(wall, monotonic), like the payout ----

    @Test fun displayElapsedWallJumpForwardUsesMonotonic() {
        // Wall jumped +60s while only 5s really passed: the dial must show 5s, not 65s.
        assertEquals(5_000L, FocusMath.displayElapsed(1_000_000L, 500_000L, 1_065_000L, 505_000L))
    }

    @Test fun displayElapsedMonotonicOnlyCaseUsesSmaller() {
        // Monotonic ran ahead; the smaller (wall) side wins, matching the minOf payout.
        assertEquals(5_000L, FocusMath.displayElapsed(1_000_000L, 500_000L, 1_005_000L, 565_000L))
    }

    @Test fun displayElapsedLegacyAnchorZeroFallsBackToWall() {
        assertEquals(90_000L, FocusMath.displayElapsed(1_000_000L, 0L, 1_090_000L, 10_000L))
    }

    @Test fun displayElapsedNeverNegative() {
        assertEquals(0L, FocusMath.displayElapsed(1_000_000L, 500_000L, 900_000L, 505_000L))
        assertEquals(0L, FocusMath.displayElapsed(1_000_000L, 500_000L, 1_005_000L, 400_000L))
    }

    // ---- L6: stopwatch floors, countdown ceils ----

    @Test fun clockFloorShowsWholeSecondsElapsed() {
        assertEquals("00:00", FocusMath.clockFloor(200L))
        assertEquals("00:59", FocusMath.clockFloor(59_999L))
        assertEquals("01:00", FocusMath.clockFloor(60_000L))
    }

    @Test fun clockCeilKeepsLastSecondVisible() {
        assertEquals("00:00", FocusMath.clockCeil(0L))
        assertEquals("00:01", FocusMath.clockCeil(200L))
        assertEquals("01:00", FocusMath.clockCeil(59_001L))
        assertEquals("00:01", FocusMath.clock(200L))
    }

    @Test fun rearmAgedPairUsesWallEnd() {
        // Pair has aged past the duration: monotonic remaining is 0, so the wall end wins.
        assertEquals(
            FocusMath.endAt(session()),
            FocusMath.rearmAt(session(), wallNow = 1_200_000L, pairElapsed = 0L, elapsedNow = 2_000_000L),
        )
    }
}
