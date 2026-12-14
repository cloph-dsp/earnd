package com.earnd.app.data

import com.earnd.app.FakeClock
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.dao.SettingDao
import com.earnd.app.data.entity.SettingEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** P-R1: settings reads ask only for their prefix; decoy rows (e.g. the remote audit blob) are never pulled in. */
class SettingsRepositoryPrefixTest {

    private class RecordingSettingDao(private val inner: FakeSettingDao) : SettingDao {
        val prefixes = mutableListOf<String>()
        override fun observeByPrefix(prefix: String): Flow<List<SettingEntity>> {
            prefixes += prefix; return inner.observeByPrefix(prefix)
        }
        override suspend fun byPrefix(prefix: String): List<SettingEntity> {
            prefixes += prefix; return inner.byPrefix(prefix)
        }
        override suspend fun get(key: String) = inner.get(key)
        override suspend fun put(s: SettingEntity) = inner.put(s)
        override suspend fun insertIfAbsent(s: SettingEntity) = inner.insertIfAbsent(s)
        override suspend fun delete(key: String) = inner.delete(key)
    }

    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))

    @Test fun readsOnlyAskForTheirPrefixDespiteDecoys() = runTest {
        val fake = FakeSettingDao().apply {
            rows.value = mapOf(
                "s.defaultHabitRewardMin" to "42",
                "raw.remoteAudit" to "x".repeat(10_000), // the big decoy blob
                "raw.wake.at.20000" to "111",
                "raw.wake.at.20001" to "222",
                "raw.wake.at.bogus" to "333",
                "raw.other.1" to "9",
                "pending.unlockCapMin" to "30",
            )
        }
        val dao = RecordingSettingDao(fake)
        val repo = SettingsRepository(dao, clock)

        assertEquals(42, repo.current().defaultHabitRewardMin)
        assertEquals(listOf("s."), dao.prefixes.distinct())

        dao.prefixes.clear()
        assertEquals(mapOf(20_000L to 111L, 20_001L to 222L), repo.rawDays("wake.at."))
        assertEquals(listOf("raw.wake.at."), dao.prefixes)

        dao.prefixes.clear()
        repo.update { it.copy(defaultTaskRewardMin = 7) }
        assertTrue("update must stay on the s. prefix: ${dao.prefixes}", dao.prefixes.all { it == "s." || it == "raw.wake.at." || it.startsWith("raw.") })
        assertEquals(7, repo.settings.first().defaultTaskRewardMin)
        assertEquals(42, repo.current().defaultHabitRewardMin)
    }

    @Test fun pruneRawOnlyTouchesItsPrefix() = runTest {
        val fake = FakeSettingDao().apply {
            rows.value = mapOf(
                "raw.wake.at.1" to "1",
                "raw.wake.at.999999" to "2",
                "raw.remoteAudit" to "keep",
            )
        }
        val repo = SettingsRepository(fake, clock)
        repo.pruneRaw("wake.at.", 30, LocalDate.of(2026, 3, 4))
        assertEquals(null, fake.rows.value["raw.wake.at.1"])
        assertEquals("2", fake.rows.value["raw.wake.at.999999"])
        assertEquals("keep", fake.rows.value["raw.remoteAudit"])
    }
}
