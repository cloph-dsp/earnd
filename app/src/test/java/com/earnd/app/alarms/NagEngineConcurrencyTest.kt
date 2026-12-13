package com.earnd.app.alarms

import com.earnd.app.FakeAlarmConfigDao
import com.earnd.app.FakeClock
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.NagStateDao
import com.earnd.app.data.entity.NagStateEntity
import com.earnd.app.data.entity.OwnerKind
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

private class FakeNagStateDao : NagStateDao {
    val rows = mutableMapOf<Pair<OwnerKind, Long>, NagStateEntity>()
    override fun observeAll(): Flow<List<NagStateEntity>> = flowOf(rows.values.toList())
    override suspend fun all() = rows.values.toList()
    override suspend fun get(kind: OwnerKind, id: Long) = rows[kind to id]
    override suspend fun upsert(s: NagStateEntity) { rows[s.ownerKind to s.ownerId] = s }
    override suspend fun delete(kind: OwnerKind, id: Long) { rows.remove(kind to id) }
}

/** Widens the read-transform-write window: snapshots before delaying, so racing readers both see the old row. */
private class DelayingNagStateDao(private val inner: FakeNagStateDao) : NagStateDao {
    override fun observeAll(): Flow<List<NagStateEntity>> = inner.observeAll()
    override suspend fun all() = inner.all()
    override suspend fun get(kind: OwnerKind, id: Long): NagStateEntity? {
        val s = inner.get(kind, id)
        delay(5)
        return s
    }
    override suspend fun upsert(s: NagStateEntity) = inner.upsert(s)
    override suspend fun delete(kind: OwnerKind, id: Long) = inner.delete(kind, id)
}

class NagEngineConcurrencyTest {
    @Test fun concurrentSnoozesBothCount() = runTest {
        val inner = FakeNagStateDao()
        inner.upsert(NagStateEntity(OwnerKind.HABIT, 1, dueAt = 0))
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val engine = NagEngine(
            DelayingNagStateDao(inner), FakeAlarmConfigDao(),
            SettingsRepository(FakeSettingDao(), clock), clock,
        )
        val a = async { engine.snooze(OwnerKind.HABIT, 1, now = 1_000) }
        val b = async { engine.snooze(OwnerKind.HABIT, 1, now = 1_000) }
        a.await(); b.await()
        assertEquals(2, inner.get(OwnerKind.HABIT, 1)?.snoozeCount)
    }

    @Test fun dayCountReadsTheSingleKey() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val settings = SettingsRepository(FakeSettingDao(), clock)
        settings.rawPut("nag.daycount", "${LocalDate.of(2026, 3, 4).toEpochDay()}:2")
        val engine = NagEngine(FakeNagStateDao(), FakeAlarmConfigDao(), settings, clock)
        assertEquals(2, engine.nagsToday(clock.now()))
    }

    @Test fun legacyDayCountPairStillCountsOnUpgrade() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val settings = SettingsRepository(FakeSettingDao(), clock)
        settings.rawPut("nag.day", LocalDate.of(2026, 3, 4).toEpochDay().toString())
        settings.rawPut("nag.count", "2")
        val engine = NagEngine(FakeNagStateDao(), FakeAlarmConfigDao(), settings, clock)
        assertEquals(2, engine.nagsToday(clock.now()))
    }

    @Test fun malformedOrYesterdaysKeyReadsZero() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val settings = SettingsRepository(FakeSettingDao(), clock)
        val engine = NagEngine(FakeNagStateDao(), FakeAlarmConfigDao(), settings, clock)
        settings.rawPut("nag.daycount", "garbage")
        assertEquals(0, engine.nagsToday(clock.now()))
        settings.rawPut("nag.daycount", "${LocalDate.of(2026, 3, 3).toEpochDay()}:5")
        assertEquals(0, engine.nagsToday(clock.now()))
    }
}
