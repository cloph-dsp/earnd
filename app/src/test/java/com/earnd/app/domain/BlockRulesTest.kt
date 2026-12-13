package com.earnd.app.domain

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.blocking.EssentialApps
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.AppRuleDao
import com.earnd.app.data.entity.AppRule
import com.earnd.app.data.entity.AppRuleEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.SessionReason
import com.earnd.app.data.entity.UnlockSessionEntity
import com.earnd.app.focus.FakeCheckInDao
import com.earnd.app.focus.FakeHabitDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class BlockRulesTest {
    private val locked = BlockFacts(
        blockingEnabled = true, onVacation = false, essential = false, leisure = true,
        inBedtime = false, bedtimeEndsAt = null, graceActive = false, sessionActive = false,
        allDoneUnlock = false, nothingScheduled = false,
    )
    private val noBalance = BlockDecision.Block(BlockCause.NO_BALANCE, null)

    @Test fun defaultLeisureIsBlocked() = assertEquals(noBalance, BlockRules.decide(locked))

    @Test fun earlyAllows() {
        assertEquals(BlockDecision.Allow, BlockRules.decide(locked.copy(blockingEnabled = false)))
        assertEquals(BlockDecision.Allow, BlockRules.decide(locked.copy(onVacation = true, inBedtime = true)))
        assertEquals(BlockDecision.Allow, BlockRules.decide(locked.copy(essential = true, inBedtime = true)))
        assertEquals(BlockDecision.Allow, BlockRules.decide(locked.copy(leisure = false, inBedtime = true)))
    }

    @Test fun bedtimeBeatsSessionButNotGrace() {
        val bed = locked.copy(inBedtime = true, bedtimeEndsAt = 99L, sessionActive = true, allDoneUnlock = true)
        assertEquals(BlockDecision.Block(BlockCause.BEDTIME, 99L), BlockRules.decide(bed))
        assertEquals(BlockDecision.Allow, BlockRules.decide(bed.copy(graceActive = true)))
    }

    @Test fun unlockPaths() {
        assertEquals(BlockDecision.Allow, BlockRules.decide(locked.copy(sessionActive = true)))
        assertEquals(BlockDecision.Allow, BlockRules.decide(locked.copy(allDoneUnlock = true)))
        assertEquals(BlockDecision.Allow, BlockRules.decide(locked.copy(nothingScheduled = true)))
    }

    @Test fun leisureMatching() {
        val rules = listOf(
            AppRuleEntity("com.video", AppRule.LEISURE, label = "Video"),
            AppRuleEntity("news.example", AppRule.LEISURE, isWebsite = true, label = "News"),
            AppRuleEntity("com.chat", AppRule.ALLOWED, label = "Chat"),
        )
        assertTrue(BlockRules.isLeisure(rules, "com.video", null))
        assertTrue(BlockRules.isLeisure(rules, "com.browser", "www.news.example"))
        assertTrue(BlockRules.isLeisure(rules, "com.browser", "m.news.example"))
        assertFalse(BlockRules.isLeisure(rules, "com.browser", "notnews.example"))
        assertFalse(BlockRules.isLeisure(rules, "com.chat", null))
        assertTrue(BlockRules.isUserAllowed(rules, "com.chat"))
    }

    // D10: a backward clock jump before startedAt must not hide a paid pass;
    // only plannedEndAt > now decides. RED today: the startedAt clause drops it.
    @Test fun exileSessionStillAllowsLeisure() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val now = clock.now()
        val settings = SettingsRepository(FakeSettingDao(), clock)
        settings.update { it.copy(allDoneUnlock = false) }
        val sessions = FakeSessionDao().apply {
            rows.value = listOf(UnlockSessionEntity(
                startedAt = now + 3_600_000, plannedEndAt = now + 1_800_000,
                reason = SessionReason.SPEND,
            ))
        }
        val rules = object : AppRuleDao {
            private val video = AppRuleEntity("com.video", AppRule.LEISURE, label = "Video")
            override fun observeAll(): Flow<List<AppRuleEntity>> = flowOf(listOf(video))
            override suspend fun all() = listOf(video)
            override suspend fun get(key: String) = video.takeIf { it.key == key }
            override suspend fun upsert(r: AppRuleEntity) {}
            override suspend fun delete(key: String) {}
        }
        val essentials = object : EssentialApps {
            override fun isEssential(pkg: String) = false
        }
        // One due, incomplete habit: nothingScheduled/allDone stay false, so only the session can allow.
        val habitDao = FakeHabitDao().apply {
            rows[1L] = HabitEntity(id = 1L, name = "Read", iconKey = "book", colorArgb = 0,
                anchorEpochDay = clock.today().toEpochDay(), createdAt = now)
        }
        val bank = TimeBank(FakeLedgerDao(), sessions, settings, clock, ChangeBus())
        val habits = HabitService(habitDao, FakeCheckInDao(), bank, clock, ChangeBus(), settings)
        val policy = BlockPolicy(rules, sessions, habits, settings, essentials, clock)
        assertEquals(BlockDecision.Allow, policy.decide("com.video", null, now))
    }

    @Test fun windowWrapsMidnight() {
        val w = DailyWindow(23 * 60, 7 * 60)
        val z = ZoneOffset.UTC
        val at = LocalDateTime.of(2026, 1, 1, 23, 30).toInstant(z).toEpochMilli()
        val early = LocalDateTime.of(2026, 1, 2, 3, 0).toInstant(z).toEpochMilli()
        assertTrue(w.contains(at, z))
        assertTrue(w.contains(early, z))
        assertFalse(w.contains(LocalDateTime.of(2026, 1, 2, 12, 0).toInstant(z).toEpochMilli(), z))
        val end = LocalDateTime.of(2026, 1, 2, 7, 0).toInstant(z).toEpochMilli()
        assertEquals(end, w.endOf(at, z))
        assertEquals(end, w.endOf(early, z))
        assertEquals(LocalDateTime.of(2026, 1, 1, 23, 0).toInstant(z).toEpochMilli(), w.startOf(early, z))
    }
}
