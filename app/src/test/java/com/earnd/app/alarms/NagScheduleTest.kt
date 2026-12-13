package com.earnd.app.alarms

import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.NagMode
import com.earnd.app.data.entity.NagStateEntity
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.domain.DailyWindow
import com.earnd.app.utc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class NagScheduleTest {
    private val z = ZoneOffset.UTC
    private val quiet = DailyWindow(0, 8 * 60)
    private val due = utc(LocalDateTime.of(2026, 3, 4, 12, 0))
    private fun st(count: Int = 0, last: Long? = null, dueAt: Long = due) =
        NagStateEntity(OwnerKind.TASK, 1, dueAt, nagCount = count, lastNagAt = last)
    private fun min(m: Int) = m * 60_000L

    @Test fun progressiveCadence() {
        assertEquals(due + min(10), NagSchedule.next(st(), null, due, z, quiet))
        val last = due + min(10)
        assertEquals(last + min(15), NagSchedule.next(st(1, last), null, last, z, quiet))
        assertEquals(last + min(90), NagSchedule.next(st(5, last), null, last, z, quiet))
    }

    @Test fun sixUnansweredNagsFallToTheDailyDigest() {
        val last = due + min(10)
        assertEquals(last + min(90), NagSchedule.next(st(5, last), null, last, z, quiet))
        val digest = utc(LocalDateTime.of(2026, 3, 5, 8, 0))
        assertEquals(digest, NagSchedule.next(st(6, last), null, last, z, quiet))
    }

    @Test fun partialProgressRestartsTheLadder() {
        val nagged = st(4, due + min(60)).copy(nextNagAt = due + min(100))
        // A check-in after the last nag is progress; one before it (already nagged about) is not.
        assertTrue(NagSchedule.progressedSinceLastNag(nagged, due + min(70)))
        assertFalse(NagSchedule.progressedSinceLastNag(nagged, due + min(50)))
        assertFalse(NagSchedule.progressedSinceLastNag(nagged, null))
        // Before the first nag the due time is the reference.
        assertTrue(NagSchedule.progressedSinceLastNag(st().copy(nextNagAt = due + min(10)), due + min(2)))
        // Stopped (or out of nags): a check-in must not bring it back.
        assertFalse(NagSchedule.progressedSinceLastNag(st(4, due + min(60)), due + min(70)))
    }

    @Test fun fixedOffAndMax() {
        val fixed = AlarmConfigEntity(OwnerKind.TASK, 1, nagMode = NagMode.FIXED, nagEveryMin = 20, nagMaxCount = 2)
        assertEquals(due + min(20), NagSchedule.next(st(), fixed, due, z, quiet))
        assertNull(NagSchedule.next(st(2, due), fixed, due, z, quiet))
        assertNull(NagSchedule.next(st(), fixed.copy(nagMode = NagMode.OFF), due, z, quiet))
    }

    @Test fun quietHoursShiftToEnd() {
        val late = utc(LocalDateTime.of(2026, 3, 4, 23, 55))
        assertEquals(utc(LocalDateTime.of(2026, 3, 5, 8, 0)), NagSchedule.next(st(dueAt = late), null, late, z, quiet))
    }

    @Test fun weekOverdueCollapsesToDailyDigest() {
        val now = due + 8L * 24 * 60 * 60_000
        val a = NagSchedule.next(st(5, now - min(30)), null, now, z, quiet)
        val b = NagSchedule.next(st(1, null, dueAt = due - min(600)), null, now, z, quiet)
        assertEquals(utc(LocalDateTime.of(2026, 3, 13, 8, 0)), a)
        assertEquals(a, b) // both items share the digest slot
    }

    @Test fun gatedHabitNagSkippedForLaterTask() {
        val habit = NagStateEntity(OwnerKind.HABIT, 1, due, nextNagAt = due + min(10))
        val task = NagStateEntity(OwnerKind.TASK, 2, due, nextNagAt = due + min(20))
        assertEquals(task, NagSchedule.firstArmableNag(listOf(habit, task), wakeGate = true, dayStarted = false))
    }

    @Test fun gatedHabitAloneArmsNothing() {
        val habit = NagStateEntity(OwnerKind.HABIT, 1, due, nextNagAt = due + min(10))
        assertNull(NagSchedule.firstArmableNag(listOf(habit), wakeGate = true, dayStarted = false))
        // No gate / day started: the same habit nag arms.
        assertEquals(habit, NagSchedule.firstArmableNag(listOf(habit), wakeGate = false, dayStarted = false))
    }

    @Test fun startedDayHabitNagArms() {
        val habit = NagStateEntity(OwnerKind.HABIT, 1, due, nextNagAt = due + min(10))
        val task = NagStateEntity(OwnerKind.TASK, 2, due, nextNagAt = due + min(20))
        assertEquals(habit, NagSchedule.firstArmableNag(listOf(task, habit), wakeGate = true, dayStarted = true))
    }

    @Test fun sameInstantTieKeepsDueAtOrderAndSkipsNoSlot() {
        val laterDue = NagStateEntity(OwnerKind.TASK, 2, due + min(5), nextNagAt = due + min(10))
        val earlierDue = NagStateEntity(OwnerKind.TASK, 3, due, nextNagAt = due + min(10))
        val silenced = NagStateEntity(OwnerKind.TASK, 4, due - min(60))
        assertEquals(earlierDue, NagSchedule.firstArmableNag(listOf(laterDue, silenced, earlierDue), wakeGate = true, dayStarted = false))
    }

    @Test fun orderingAndSnooze() {
        val ordered = NagSchedule.order(listOf(st(1).copy(ownerId = 1), st(4).copy(ownerId = 2), st(1, dueAt = due - 1).copy(ownerId = 3)))
        assertEquals(listOf(2L, 3L, 1L), ordered.map { it.ownerId })
        assertTrue(NagSchedule.canSnooze(st().copy(snoozeCount = 1), null))
        assertFalse(NagSchedule.canSnooze(st().copy(snoozeCount = 2), null))
        assertFalse(NagSchedule.canSnooze(st(), AlarmConfigEntity(OwnerKind.TASK, 1, snoozeMaxCount = 0)))
    }
}
