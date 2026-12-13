package com.earnd.app.widgets

import com.earnd.app.FakeClock
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.ui.habits.tapCheckIn
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Tap nonce: one tap intent pays once; old links (ts<=0) always may; claims prune >7d rows. */
class TapNonceTest {
    private val now = 1_700_000_000_000L
    private val clock = FakeClock.at(LocalDateTime.of(2023, 11, 14, 22, 13))

    @Test fun firstClaimTrueSecondSameTsFalse() = runTest {
        val repo = SettingsRepository(FakeSettingDao(), clock)
        assertTrue(TapNonce.claim(repo, habitId = 7L, ts = now, now = now))
        assertFalse(TapNonce.claim(repo, habitId = 7L, ts = now, now = now))
        assertTrue(TapNonce.claim(repo, habitId = 7L, ts = now + 1, now = now))
        assertTrue(TapNonce.claim(repo, habitId = 8L, ts = now, now = now))
    }

    @Test fun legacyTsAlwaysTrue() = runTest {
        val repo = SettingsRepository(FakeSettingDao(), clock)
        assertTrue(TapNonce.claim(repo, habitId = 7L, ts = 0L, now = now))
        assertTrue(TapNonce.claim(repo, habitId = 7L, ts = 0L, now = now))
        assertTrue(TapNonce.claim(repo, habitId = 7L, ts = -1L, now = now))
    }

    @Test fun claimOnlyAfterTheGatePasses() = runTest {
        var claimed = false
        var paid = false
        assertFalse(tapCheckIn(gateOpen = false, claim = { claimed = true; true }, pay = { paid = true }))
        assertFalse(claimed)
        assertFalse(paid)
    }

    @Test fun replayClaimsFalseSoNeverPays() = runTest {
        var paid = false
        assertFalse(tapCheckIn(gateOpen = true, claim = { false }, pay = { paid = true }))
        assertFalse(paid)
    }

    @Test fun claimThenPayInThatOrder() = runTest {
        val order = mutableListOf<String>()
        assertTrue(tapCheckIn(gateOpen = true, claim = { order += "claim"; true }, pay = { order += "pay" }))
        assertEquals(listOf("claim", "pay"), order)
    }

    @Test fun claimPrunesSeededOldKey() = runTest {
        val dao = FakeSettingDao()
        val repo = SettingsRepository(dao, clock)
        val old = now - 8L * 24 * 3600 * 1000
        repo.rawPut(TapNonce.key(7L, old), old.toString())
        repo.rawPut(TapNonce.key(7L, now - 1000), (now - 1000).toString())
        repo.rawPut(TapNonce.key(8L, old), old.toString())
        assertTrue(TapNonce.claim(repo, habitId = 7L, ts = now, now = now))
        assertEquals(null, repo.rawGet(TapNonce.key(7L, old)))
        assertEquals((now - 1000).toString(), repo.rawGet(TapNonce.key(7L, now - 1000)))
        assertEquals(old.toString(), repo.rawGet(TapNonce.key(8L, old)))
    }
}
