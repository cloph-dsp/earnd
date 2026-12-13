package com.earnd.app.domain

import com.earnd.app.alarms.NagSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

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

    // Lisbon spring gap is 01:00-02:00 (2026-03-29): a 01:30 bound does not exist and
    // must clamp to the transition instant (02:00 wall), not overshoot to 02:30.
    @Test fun gapBoundsClampToTransitionInstant() {
        val transition = at("2026-03-29T02:00")
        val quiet = DailyWindow(0, 90)
        assertEquals(transition, quiet.endOf(at("2026-03-29T00:30"), lisbon)!!)
        assertEquals(transition, DailyWindow(90, 7 * 60).startOf(at("2026-03-29T03:15"), lisbon)!!)
        // NagSchedule per-day recompute / digest slot must not re-derive the overshoot.
        assertEquals(transition, NagSchedule.shiftOutOfQuiet(at("2026-03-29T00:30"), lisbon) { quiet })
        assertEquals(transition, NagSchedule.nextDigestSlot(at("2026-03-29T00:30"), lisbon, quiet))
    }

    // Same shape where the gap is 02:00-03:00: 02:30 bound clamps to 03:00 wall.
    @Test fun gapBound0230ClampsTo0300() {
        val berlin = ZoneId.of("Europe/Berlin")
        fun atBerlin(local: String) = LocalDateTime.parse(local).atZone(berlin).toInstant().toEpochMilli()
        assertEquals(atBerlin("2026-03-29T03:00"), DailyWindow(0, 150).endOf(atBerlin("2026-03-29T01:00"), berlin)!!)
    }

    // Lisbon fall overlap is 01:00-02:00 (2026-10-25): end 01:30 occurs twice; the pass
    // containing `at` wins, so a second-pass end never resolves into the past.
    @Test fun overlapEndPicksPassContainingAt() {
        val quiet = DailyWindow(0, 90)
        fun atOffset(hour: Int, offset: Int) =
            LocalDateTime.of(2026, 10, 25, 1, hour).atOffset(ZoneOffset.ofHours(offset)).toInstant().toEpochMilli()
        val firstAt = atOffset(15, 1)
        val secondAt = atOffset(15, 0)
        assertEquals(atOffset(30, 1), quiet.endOf(firstAt, lisbon)!!)
        assertEquals(atOffset(30, 0), quiet.endOf(secondAt, lisbon)!!)
        assertTrue(quiet.endOf(secondAt, lisbon)!! > secondAt)
        assertEquals(atOffset(30, 0), NagSchedule.shiftOutOfQuiet(secondAt, lisbon) { quiet })
        assertEquals(atOffset(30, 0), NagSchedule.nextDigestSlot(secondAt, lisbon, quiet))
    }

    // Lisbon fall overlap is 01:00-02:00 (2026-10-25): a 01:00 start occurs twice;
    // startOf must stay the first (earlier) pass in both passes, so a grace used in
    // the first pass still satisfies `last.startedAt >= startOf` in the second.
    @Test fun overlapStartStaysFirstPassOnFallBack() {
        val bedtime = DailyWindow(60, 7 * 60)
        fun atOffset(minute: Int, offset: Int) =
            LocalDateTime.of(2026, 10, 25, 1, minute).atOffset(ZoneOffset.ofHours(offset)).toInstant().toEpochMilli()
        val firstStart = atOffset(0, 1)
        val firstUsed = atOffset(15, 1)
        val secondAt = atOffset(15, 0)
        assertEquals(firstStart, bedtime.startOf(firstUsed, lisbon)!!)
        assertEquals(firstStart, bedtime.startOf(secondAt, lisbon)!!)
        assertTrue(firstUsed >= bedtime.startOf(secondAt, lisbon)!!)
        // Normal/spring starts unchanged: plain wall start, gap start clamps.
        assertEquals(at("2026-10-26T01:00"), bedtime.startOf(at("2026-10-26T01:15"), lisbon)!!)
        assertEquals(at("2026-03-29T02:00"), DailyWindow(90, 7 * 60).startOf(at("2026-03-29T03:15"), lisbon)!!)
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
