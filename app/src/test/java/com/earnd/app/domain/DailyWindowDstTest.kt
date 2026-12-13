package com.earnd.app.domain

import com.earnd.app.alarms.NagSchedule
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Quiet/bedtime bounds are wall-clock, not elapsed minutes, across Europe/Lisbon DST (2026). */
class DailyWindowDstTest {
    private val lisbon = ZoneId.of("Europe/Lisbon")
    private fun at(local: String): Long =
        LocalDateTime.parse(local).atZone(lisbon).toInstant().toEpochMilli()

    private fun local(ms: Long) = Instant.ofEpochMilli(ms).atZone(lisbon).toLocalDateTime().toString()

    @Test fun quietEndIs08WallOnSpringForwardMorning() {
        // 2026-03-29 is a 23-hour day; elapsed +480m from midnight lands at 09:00 wall.
        val quiet = DailyWindow(0, 8 * 60)
        assertEquals("2026-03-29T08:00", local(quiet.endOf(at("2026-03-29T05:00"), lisbon)!!))
    }

    @Test fun quietEndIs08WallOnFallBackMorning() {
        // 2026-10-25 is a 25-hour day; elapsed +480m from midnight lands at 07:00 wall.
        val quiet = DailyWindow(0, 8 * 60)
        assertEquals("2026-10-25T08:00", local(quiet.endOf(at("2026-10-25T05:00"), lisbon)!!))
    }

    @Test fun bedtimeStartIsWallStartOnTransitionEvenings() {
        // Spring: the grace-once repro — elapsed math from the 23h Sunday midnight
        // lands at Mon 00:00, not Sun 23:00. Fall: lands at Sun 22:00.
        val bedtime = DailyWindow(23 * 60, 7 * 60)
        assertEquals("2026-03-29T23:00", local(bedtime.startOf(at("2026-03-29T23:30"), lisbon)!!))
        assertEquals("2026-10-25T23:00", local(bedtime.startOf(at("2026-10-25T23:30"), lisbon)!!))
    }

    @Test fun digestSlotIsQuietEndWallOnTransitionMornings() {
        val quiet = DailyWindow(0, 8 * 60)
        assertEquals(
            "2026-03-29T08:00",
            local(NagSchedule.nextDigestSlot(at("2026-03-29T05:00"), lisbon, quiet)),
        )
        assertEquals(
            "2026-10-25T08:00",
            local(NagSchedule.nextDigestSlot(at("2026-10-25T05:00"), lisbon, quiet)),
        )
    }
}
