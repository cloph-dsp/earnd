package com.earnd.app.data

import com.earnd.app.FakeClock
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.dao.SettingDao
import com.earnd.app.data.entity.SettingEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

/** Widens the read-transform-write window so an unlocked update would lose a concurrent key. */
private class DelayingSettingDao(private val inner: FakeSettingDao) : SettingDao {
    override fun observeAll(): Flow<List<SettingEntity>> = inner.observeAll()
    override suspend fun all() = inner.all()
    override suspend fun get(key: String) = inner.get(key)
    override suspend fun put(s: SettingEntity) { delay(5); inner.put(s) }
    override suspend fun insertIfAbsent(s: SettingEntity) = inner.insertIfAbsent(s)
    override suspend fun delete(key: String) = inner.delete(key)
}

class SettingsRepositoryConcurrencyTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
    private val repo = SettingsRepository(DelayingSettingDao(FakeSettingDao()), clock)

    @Test fun concurrentUpdatesDoNotLoseKeys() = runTest {
        val a = async { repo.update { it.copy(defaultHabitRewardMin = 1) } }
        val b = async { repo.update { it.copy(defaultTaskRewardMin = 9) } }
        a.await(); b.await()
        val s = repo.current()
        assertEquals(1, s.defaultHabitRewardMin)
        assertEquals(9, s.defaultTaskRewardMin)
    }

    @Test fun dueWeakeningSurvivesConcurrentUpdate() = runTest {
        repo.update { it.copy(hardMode = true, weakenCooldownMin = 30, unlockCapMin = 15) }
        val at = repo.requestWeakening { it.copy(unlockCapMin = null) }
        clock.nowMs = at + 1
        val due = async { repo.current() }
        val upd = async { repo.update { it.copy(defaultHabitRewardMin = 1) } }
        due.await(); upd.await()
        val s = repo.current()
        assertNull(s.unlockCapMin)              // the due weakening applied
        assertEquals(1, s.defaultHabitRewardMin) // and the concurrent update survived it
    }
}
