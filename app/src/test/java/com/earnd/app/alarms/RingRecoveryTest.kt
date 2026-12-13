package com.earnd.app.alarms

import com.earnd.app.data.entity.OwnerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RingRecoveryTest {
    private val now = 1_000_000L

    @Test fun roundTrip() {
        val raw = RingRecovery.serialize(OwnerKind.TASK, 42, now + 60_000)
        assertEquals("TASK|42|${now + 60_000}", raw)
        assertEquals(RingRecovery.Stored(OwnerKind.TASK, 42, now + 60_000), RingRecovery.parse(raw))
    }

    @Test fun futureDeadlineRerings() {
        // Remainder below the 10s floor posts MISSED at once; at/above it, RERING.
        assertEquals(RingRecovery.Decision.MISSED, RingRecovery.decide(RingRecovery.Stored(OwnerKind.HABIT, 7, now + 1), now))
        assertEquals(RingRecovery.Decision.MISSED, RingRecovery.decide(RingRecovery.Stored(OwnerKind.HABIT, 7, now + 9_999), now))
        assertEquals(RingRecovery.Decision.RERING, RingRecovery.decide(RingRecovery.Stored(OwnerKind.HABIT, 7, now + 10_000), now))
        assertEquals(RingRecovery.Decision.RERING, RingRecovery.decide(RingRecovery.Stored(OwnerKind.HABIT, 7, now + 60_000), now))
        assertEquals(RingRecovery.Decision.RERING, RingRecovery.decide(RingRecovery.serialize(OwnerKind.HABIT, 7, now + 60_000), now))
    }

    @Test fun pastDeadlineIsMissed() {
        val stored = RingRecovery.Stored(OwnerKind.TASK, 7, now - 1)
        assertEquals(RingRecovery.Decision.MISSED, RingRecovery.decide(stored, now))
        // Deadline exactly reached also counts as missed, not another ring.
        assertEquals(RingRecovery.Decision.MISSED, RingRecovery.decide(stored.copy(deadline = now), now))
    }

    @Test fun noneIsNoop() {
        assertEquals(RingRecovery.Decision.NOOP, RingRecovery.decide(null as RingRecovery.Stored?, now))
        assertEquals(RingRecovery.Decision.NOOP, RingRecovery.decide(null as String?, now))
        assertEquals(RingRecovery.Decision.NOOP, RingRecovery.decide("", now))
    }

    @Test fun malformedStoredValueIsNoopAndNeverThrows() {
        for (raw in listOf("garbage", "TASK|1", "TASK|x|123", "BOGUS|1|123", "TASK|-1|123", "TASK|1|soon", "TASK|1|123|extra", " | " )) {
            assertNull(raw, RingRecovery.parse(raw))
            assertEquals(RingRecovery.Decision.NOOP, RingRecovery.decide(raw, now))
        }
    }
}
