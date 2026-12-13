package com.earnd.app.data

import com.earnd.app.FakeClock
import com.earnd.app.FakeSettingDao
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.earnd.app.data.entity.ResetPeriod
import java.time.DayOfWeek
import java.time.LocalDateTime

class SettingsWeakeningTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
    private val repo = SettingsRepository(FakeSettingDao(), clock)

    private suspend fun hard() = repo.update { it.copy(hardMode = true, weakenCooldownMin = 30, unlockCapMin = 15) }

    @Test fun raisingTheCreditLineIsWeakening() {
        assertTrue(com.earnd.app.ui.settings.SettingsChanges.isWeakening(
            Settings(borrowCapMin = 15), Settings(borrowCapMin = 30)))
        assertFalse(com.earnd.app.ui.settings.SettingsChanges.isWeakening(
            Settings(borrowCapMin = 15), Settings(borrowCapMin = 5)))
    }

    @Test fun turningSegmentModeOffIsWeakening() {
        assertTrue(com.earnd.app.ui.settings.SettingsChanges.isWeakening(
            Settings(segmentMode = true), Settings(segmentMode = false)))
    }

    @Test fun segmentModeStayingOffIsNotWeakening() {
        assertFalse(com.earnd.app.ui.settings.SettingsChanges.isWeakening(Settings(), Settings()))
        // the off->off case reaches the start-time check too; it must not fire
        assertFalse(com.earnd.app.ui.settings.SettingsChanges.isWeakening(
            Settings(morningStartMin = 0), Settings(morningStartMin = 60)))
    }

    @Test fun movingASegmentStartIsStillWeakening() {
        assertTrue(com.earnd.app.ui.settings.SettingsChanges.isWeakening(
            Settings(segmentMode = true), Settings(segmentMode = true, morningStartMin = 60)))
    }

    @Test fun aCapOutOfBandIsJudgedOnItsCanonicalValue() {
        fun w(o: Int?, n: Int?) = com.earnd.app.ui.settings.SettingsChanges.isWeakening(
            Settings(unlockCapMin = o), Settings(unlockCapMin = n))
        assertFalse("30->1 canonicalises to 30->15, tighter", w(30, 1))
        assertTrue("30->off removes the cap", w(30, null))
        assertFalse("off->30 introduces a cap", w(null, 30))
        assertFalse("off->999 introduces a 45-min cap", w(null, 999))
        assertTrue("15->30 raises it", w(15, 30))
    }

    @Test fun weeklyWeekStartChangeIsWeakening() {
        fun w(o: DayOfWeek, n: DayOfWeek) = com.earnd.app.ui.settings.SettingsChanges.isWeakening(
            Settings(resetPeriod = ResetPeriod.WEEKLY, weekStartsOn = o),
            Settings(resetPeriod = ResetPeriod.WEEKLY, weekStartsOn = n))
        assertTrue("MON->SUN", w(DayOfWeek.MONDAY, DayOfWeek.SUNDAY))
        assertTrue("SUN->MON", w(DayOfWeek.SUNDAY, DayOfWeek.MONDAY))
        assertFalse("MON->MON", w(DayOfWeek.MONDAY, DayOfWeek.MONDAY))
    }

    @Test fun nonWeeklyWeekStartChangeIsNotWeakening() {
        fun w(p: ResetPeriod) = com.earnd.app.ui.settings.SettingsChanges.isWeakening(
            Settings(resetPeriod = p, weekStartsOn = DayOfWeek.MONDAY),
            Settings(resetPeriod = p, weekStartsOn = DayOfWeek.SUNDAY))
        assertFalse("ROLLING", w(ResetPeriod.ROLLING))
        assertFalse("DAILY", w(ResetPeriod.DAILY))
    }

    @Test fun reminderSuppressionFieldsWeakenOnlyInLooseningDirection() {
        fun w(o: Settings, n: Settings) = com.earnd.app.ui.settings.SettingsChanges.isWeakening(o, n)
        assertTrue("quietStart down widens", w(Settings(quietStartMin = 60), Settings(quietStartMin = 0)))
        assertFalse("quietStart up narrows", w(Settings(quietStartMin = 0), Settings(quietStartMin = 60)))
        assertTrue("quietEnd up widens", w(Settings(quietEndMin = 480), Settings(quietEndMin = 600)))
        assertFalse("quietEnd down narrows", w(Settings(quietEndMin = 600), Settings(quietEndMin = 480)))
        assertTrue("dayStartWeekday up", w(Settings(dayStartWeekdayMin = 480), Settings(dayStartWeekdayMin = 600)))
        assertFalse("dayStartWeekday down", w(Settings(dayStartWeekdayMin = 600), Settings(dayStartWeekdayMin = 480)))
        assertTrue("dayStartWeekend up", w(Settings(dayStartWeekendMin = 600), Settings(dayStartWeekendMin = 720)))
        assertFalse("dayStartWeekend down", w(Settings(dayStartWeekendMin = 720), Settings(dayStartWeekendMin = 600)))
        assertTrue("laterWeekendStart f->t", w(Settings(laterWeekendStart = false), Settings(laterWeekendStart = true)))
        assertFalse("laterWeekendStart t->f", w(Settings(laterWeekendStart = true), Settings(laterWeekendStart = false)))
        assertTrue("nagCapPerDay down", w(Settings(nagCapPerDay = 10), Settings(nagCapPerDay = 5)))
        assertFalse("nagCapPerDay up", w(Settings(nagCapPerDay = 5), Settings(nagCapPerDay = 10)))
        assertTrue("nagCapPerDay null->5 suppresses", w(Settings(), Settings(nagCapPerDay = 5)))
        assertFalse("nagCapPerDay 5->null lifts cap", w(Settings(nagCapPerDay = 5), Settings()))
        // Every weakening field must be named: a 36th or a missing label fails here by name.
        val expectedKeys = setOf(
            "hardMode", "blockingEnabled", "allDoneUnlock", "resetPeriod", "rollingExpiryHours",
            "weekStartsOn", "weakenCooldownMin", "bedtimeEnabled", "bedtimeStartMin", "bedtimeEndMin",
            "bedtimeGraceMin", "vacationFromDay", "vacationToDay", "defaultTaskRewardMin",
            "defaultHabitRewardMin", "rewardMode", "photoRequiredDefault", "segmentMode",
            "morningStartMin", "afternoonStartMin", "eveningStartMin", "unlockCapMin", "borrowCapMin",
            "reserveMax", "removalPuzzle", "comebackBonus", "wakeGate", "offDayEpochDay",
            "offDayWeekdays", "quietStartMin", "quietEndMin", "dayStartWeekdayMin",
            "dayStartWeekendMin", "laterWeekendStart", "nagCapPerDay",
        )
        assertEquals(expectedKeys, com.earnd.app.ui.settings.SettingsChanges.WEAKENING_LABELS.keys)
    }

    @Test fun rollingExpiryRaiseWhileDailyIsWeakening() {
        fun w(o: Int, n: Int) = com.earnd.app.ui.settings.SettingsChanges.isWeakening(
            Settings(resetPeriod = ResetPeriod.DAILY, rollingExpiryHours = o),
            Settings(resetPeriod = ResetPeriod.DAILY, rollingExpiryHours = n))
        assertTrue("24->36 while DAILY", w(24, 36))
        assertFalse("36->24 while DAILY", w(36, 24))
        assertFalse("24->24 while DAILY", w(24, 24))
    }

    @Test fun passesOffIsNotWeakening() {
        assertFalse(com.earnd.app.ui.settings.SettingsChanges.isWeakening(
            Settings(passes = true), Settings(passes = false)))
    }

    @Test fun addingOffDayIsWeakening() {
        fun w(o: Settings, n: Settings) = com.earnd.app.ui.settings.SettingsChanges.isWeakening(o, n)
        assertTrue("epochDay null->20000", w(Settings(), Settings(offDayEpochDay = 20000L)))
        assertTrue("epochDay different day", w(Settings(offDayEpochDay = 20000L), Settings(offDayEpochDay = 20001L)))
        assertTrue("weekdays {}->{6}", w(Settings(), Settings(offDayWeekdays = setOf(6))))
        assertFalse("same epochDay no-op", w(Settings(offDayEpochDay = 20000L), Settings(offDayEpochDay = 20000L)))
    }

    @Test fun removingOffDayIsNotWeakening() {
        fun w(o: Settings, n: Settings) = com.earnd.app.ui.settings.SettingsChanges.isWeakening(o, n)
        assertFalse("epochDay removed", w(Settings(offDayEpochDay = 20000L), Settings()))
        assertFalse("weekday removed", w(Settings(offDayWeekdays = setOf(6)), Settings()))
    }

    @Test fun aQueuedChangeDoesNotUndoTighteningMadeMeanwhile() = runTest {
        hard()
        val at = repo.requestWeakening { it.copy(unlockCapMin = null) }
        repo.update { it.copy(defaultHabitRewardMin = 1) } // tightened while waiting
        clock.nowMs = at + 1
        val s = repo.current()
        assertNull(s.unlockCapMin)              // the queued change applied
        assertEquals(1, s.defaultHabitRewardMin) // and the later change survived
    }

    @Test fun twoQueuedChangesBothApplyTogether() = runTest {
        hard()
        repo.requestWeakening { it.copy(unlockCapMin = null) }
        clock.nowMs += 60_000
        val at = repo.requestWeakening { it.copy(defaultHabitRewardMin = 9) }
        clock.nowMs = at + 1
        val s = repo.current()
        assertNull(s.unlockCapMin)
        assertEquals(9, s.defaultHabitRewardMin)
    }

    @Test fun cancellingForgetsTheQueuedChange() = runTest {
        hard()
        val at = repo.requestWeakening { it.copy(unlockCapMin = null) }
        repo.cancelPendingWeakening()
        clock.nowMs = at + 1
        assertEquals(15, repo.current().unlockCapMin)
    }

    @Test fun aQueueFromTheOldFullSnapshotFormatIsDroppedNotApplied() = runTest {
        val dao = FakeSettingDao()
        val legacy = SettingsRepository(dao, clock)
        legacy.update { it.copy(hardMode = true, unlockCapMin = 15) }
        dao.put(com.earnd.app.data.entity.SettingEntity("pending.unlockCapMin", ""))
        dao.put(com.earnd.app.data.entity.SettingEntity("pendingAt", (clock.nowMs - 1).toString()))
        assertNull(legacy.pendingWeakeningAt())
        assertEquals(15, legacy.current().unlockCapMin)
    }
}
