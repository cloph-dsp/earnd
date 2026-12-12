package com.earnd.app.data

import com.earnd.app.FakeClock
import com.earnd.app.FakeSettingDao
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
