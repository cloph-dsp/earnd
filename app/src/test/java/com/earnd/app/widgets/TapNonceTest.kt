package com.earnd.app.widgets

import com.earnd.app.FakeClock
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.SettingDao
import com.earnd.app.data.entity.SettingEntity
import com.earnd.app.ui.habits.tapCheckIn
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Snapshots rows on entry then delays, so two concurrent claims both read the pre-write state. */
private class SnapshotDelayingSettingDao(private val inner: FakeSettingDao) : SettingDao {
    override fun observeByPrefix(prefix: String): Flow<List<SettingEntity>> = inner.observeByPrefix(prefix)
    override suspend fun byPrefix(prefix: String): List<SettingEntity> { val snap = inner.byPrefix(prefix); delay(5); return snap }
    override suspend fun get(key: String) = inner.get(key)
    override suspend fun put(s: SettingEntity) = inner.put(s)
    override suspend fun insertIfAbsent(s: SettingEntity) = inner.insertIfAbsent(s)
    override suspend fun delete(key: String) = inner.delete(key)
}

/** Tap nonce: one tap intent pays once, the same habit cannot claim twice within 2s; legacy links (ts<=0) never claim; claims prune >7d rows. */
class TapNonceTest {
    private val now = 1_700_000_000_000L
    private val clock = FakeClock.at(LocalDateTime.of(2023, 11, 14, 22, 13))

    @Test fun firstClaimTrueSecondSameTsFalse() = runTest {
        val repo = SettingsRepository(FakeSettingDao(), clock)
        assertTrue(TapNonce.claim(repo, habitId = 7L, ts = now, now = now))
        assertFalse(TapNonce.claim(repo, habitId = 7L, ts = now, now = now))
        assertFalse(TapNonce.claim(repo, habitId = 7L, ts = now + 1, now = now))
        assertTrue(TapNonce.claim(repo, habitId = 7L, ts = now + 3000, now = now + 3000))
        assertTrue(TapNonce.claim(repo, habitId = 8L, ts = now, now = now))
    }

    @Test fun claimStoresNowAndCooldownUsesIt() = runTest {
        val repo = SettingsRepository(FakeSettingDao(), clock)
        assertTrue(TapNonce.claim(repo, habitId = 9L, ts = now, now = now + 10_000))
        assertEquals((now + 10_000).toString(), repo.rawGet(TapNonce.key(9L, now)))
        assertFalse(TapNonce.claim(repo, habitId = 9L, ts = now + 11_000, now = now + 10_000))
        assertTrue(TapNonce.claim(repo, habitId = 9L, ts = now + 13_000, now = now + 13_000))
    }

    @Test fun legacyTsNeverClaims() = runTest {
        val repo = SettingsRepository(FakeSettingDao(), clock)
        assertFalse(TapNonce.claim(repo, habitId = 7L, ts = 0L, now = now))
        assertFalse(TapNonce.claim(repo, habitId = 7L, ts = 0L, now = now))
        assertFalse(TapNonce.claim(repo, habitId = 7L, ts = -1L, now = now))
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

    @Test fun ancientClaimThenImmediateReplayRefused() = runTest {
        val repo = SettingsRepository(FakeSettingDao(), clock)
        val ancientTs = now - 8L * 24 * 3600 * 1000
        assertTrue(TapNonce.claim(repo, habitId = 7L, ts = ancientTs, now = now))
        assertFalse(TapNonce.claim(repo, habitId = 7L, ts = ancientTs, now = now))
    }

    @Test fun concurrentClaimsExactlyOneTrue() = runTest {
        val repo = SettingsRepository(SnapshotDelayingSettingDao(FakeSettingDao()), clock)
        val a = async { TapNonce.claim(repo, habitId = 7L, ts = now, now = now) }
        val b = async { TapNonce.claim(repo, habitId = 7L, ts = now + 1, now = now) }
        assertEquals(1, listOf(a.await(), b.await()).count { it })
    }

    @Test fun claimPrunesSeededOldKey() = runTest {
        val dao = FakeSettingDao()
        val repo = SettingsRepository(dao, clock)
        val old = now - 8L * 24 * 3600 * 1000
        repo.rawPut(TapNonce.key(7L, old), old.toString())
        repo.rawPut(TapNonce.key(7L, now - 10_000), (now - 10_000).toString())
        repo.rawPut(TapNonce.key(8L, old), old.toString())
        assertTrue(TapNonce.claim(repo, habitId = 7L, ts = now, now = now))
        assertEquals(null, repo.rawGet(TapNonce.key(7L, old)))
        assertEquals((now - 10_000).toString(), repo.rawGet(TapNonce.key(7L, now - 10_000)))
        assertEquals(old.toString(), repo.rawGet(TapNonce.key(8L, old)))
    }
}
