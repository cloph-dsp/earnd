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

    @Test fun rearmAgedPairUsesWallEnd() {
        // Pair has aged past the duration: monotonic remaining is 0, so the wall end wins.
        assertEquals(
            FocusMath.endAt(session()),
            FocusMath.rearmAt(session(), wallNow = 1_200_000L, pairElapsed = 0L, elapsedNow = 2_000_000L),
        )
    }
}
