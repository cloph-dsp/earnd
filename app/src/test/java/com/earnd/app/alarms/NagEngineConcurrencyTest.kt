package com.earnd.app.alarms

import com.earnd.app.FakeAlarmConfigDao
import com.earnd.app.FakeClock
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.NagStateDao
import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.NagMode
import com.earnd.app.data.entity.NagStateEntity
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.utc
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

    private suspend fun testEngine(
        clock: FakeClock,
        nags: FakeNagStateDao = FakeNagStateDao(),
        configs: FakeAlarmConfigDao = FakeAlarmConfigDao(),
        quietStartMin: Int? = null,
        quietEndMin: Int? = null,
    ): NagEngine {
        val settings = SettingsRepository(FakeSettingDao(), clock)
        if (quietStartMin != null || quietEndMin != null) {
            settings.update {
                it.copy(
                    quietStartMin = quietStartMin ?: it.quietStartMin,
                    quietEndMin = quietEndMin ?: it.quietEndMin,
                )
            }
        }
        return NagEngine(nags, configs, settings, clock)
    }

    @Test fun snoozeIntoQuietStoredAtQuietEndAndCounts() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 7, 50))
        val dao = FakeNagStateDao()
        dao.upsert(NagStateEntity(OwnerKind.HABIT, 1, dueAt = utc(LocalDateTime.of(2026, 3, 4, 6, 0))))
        // Quiet edited after engine creation (default end 08:00): snooze must refresh it, not use the stale window.
        val engine = testEngine(clock, dao, quietStartMin = 0, quietEndMin = 9 * 60)
        val at = engine.snooze(OwnerKind.HABIT, 1, now = clock.now(), minutes = 30)
        val expected = utc(LocalDateTime.of(2026, 3, 4, 9, 0))
        assertEquals(expected, at)
        assertEquals(expected, dao.get(OwnerKind.HABIT, 1)?.nextNagAt)
        assertEquals(1, dao.get(OwnerKind.HABIT, 1)?.snoozeCount)
    }

    @Test fun snoozeOutsideQuietUnchanged() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val dao = FakeNagStateDao()
        dao.upsert(NagStateEntity(OwnerKind.HABIT, 1, dueAt = utc(LocalDateTime.of(2026, 3, 4, 6, 0))))
        val engine = testEngine(clock, dao, quietStartMin = 0, quietEndMin = 9 * 60)
        val at = engine.snooze(OwnerKind.HABIT, 1, now = clock.now(), minutes = 30)
        val expected = utc(LocalDateTime.of(2026, 3, 4, 10, 30))
        assertEquals(expected, at)
        assertEquals(expected, dao.get(OwnerKind.HABIT, 1)?.nextNagAt)
        assertEquals(1, dao.get(OwnerKind.HABIT, 1)?.snoozeCount)
    }

    @Test fun promptNextDayResetsExhaustedSnoozeBudget() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val dao = FakeNagStateDao()
        dao.upsert(
            NagStateEntity(
                OwnerKind.TASK, 1, dueAt = utc(LocalDateTime.of(2026, 3, 3, 9, 0)),
                nagCount = 1, lastNagAt = utc(LocalDateTime.of(2026, 3, 3, 15, 0)),
                nextNagAt = utc(LocalDateTime.of(2026, 3, 4, 10, 0)), snoozeCount = 2,
            )
        )
        val engine = testEngine(clock, dao)
        engine.onFired(clock.now())
        assertEquals(0, dao.get(OwnerKind.TASK, 1)?.snoozeCount)
        assertEquals(2, dao.get(OwnerKind.TASK, 1)?.nagCount)
    }

    @Test fun promptSameDayKeepsSnoozeCount() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val dao = FakeNagStateDao()
        dao.upsert(
            NagStateEntity(
                OwnerKind.TASK, 1, dueAt = utc(LocalDateTime.of(2026, 3, 3, 9, 0)),
                nagCount = 1, lastNagAt = utc(LocalDateTime.of(2026, 3, 4, 9, 0)),
                nextNagAt = utc(LocalDateTime.of(2026, 3, 4, 10, 0)), snoozeCount = 2,
            )
        )
        val engine = testEngine(clock, dao)
        engine.onFired(clock.now())
        assertEquals(2, dao.get(OwnerKind.TASK, 1)?.snoozeCount)
        assertEquals(2, dao.get(OwnerKind.TASK, 1)?.nagCount)
    }

    @Test fun adjustNextOffModeClearsNextNagAt() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 11, 0))
        val dao = FakeNagStateDao()
        val configs = FakeAlarmConfigDao()
        configs.upsert(AlarmConfigEntity(OwnerKind.HABIT, 1, nagMode = NagMode.OFF))
        dao.upsert(
            NagStateEntity(
                OwnerKind.HABIT, 1, dueAt = utc(LocalDateTime.of(2026, 3, 4, 9, 0)),
                nagCount = 1, lastNagAt = utc(LocalDateTime.of(2026, 3, 4, 10, 0)),
                nextNagAt = utc(LocalDateTime.of(2026, 3, 4, 12, 0)),
            )
        )
        val engine = testEngine(clock, dao, configs)
        engine.adjustNext(OwnerKind.HABIT, 1, clock.now())
        assertEquals(null, dao.get(OwnerKind.HABIT, 1)?.nextNagAt)
    }

    @Test fun adjustNextMaxCountReachedClearsNextNagAt() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 11, 0))
        val dao = FakeNagStateDao()
        val configs = FakeAlarmConfigDao()
        configs.upsert(AlarmConfigEntity(OwnerKind.HABIT, 1, nagMaxCount = 1))
        dao.upsert(
            NagStateEntity(
                OwnerKind.HABIT, 1, dueAt = utc(LocalDateTime.of(2026, 3, 4, 9, 0)),
                nagCount = 1, lastNagAt = utc(LocalDateTime.of(2026, 3, 4, 10, 0)),
                nextNagAt = utc(LocalDateTime.of(2026, 3, 4, 12, 0)),
            )
        )
        val engine = testEngine(clock, dao, configs)
        engine.adjustNext(OwnerKind.HABIT, 1, clock.now())
        assertEquals(null, dao.get(OwnerKind.HABIT, 1)?.nextNagAt)
    }

    @Test fun adjustNextStoredInsideEditedQuietMovesToQuietEnd() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 7, 0))
        val dao = FakeNagStateDao()
        dao.upsert(
            NagStateEntity(
                OwnerKind.HABIT, 1, dueAt = utc(LocalDateTime.of(2026, 3, 4, 6, 0)),
                nagCount = 0, lastNagAt = utc(LocalDateTime.of(2026, 3, 4, 6, 0)),
                nextNagAt = utc(LocalDateTime.of(2026, 3, 4, 8, 20)),
            )
        )
        val engine = testEngine(clock, dao, quietStartMin = 0, quietEndMin = 9 * 60)
        engine.adjustNext(OwnerKind.HABIT, 1, clock.now())
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 9, 0)), dao.get(OwnerKind.HABIT, 1)?.nextNagAt)
    }

    @Test fun adjustNextStoredBeforeQuietUnchanged() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 5, 0))
        val dao = FakeNagStateDao()
        val stored = utc(LocalDateTime.of(2026, 3, 4, 5, 30))
        dao.upsert(
            NagStateEntity(
                OwnerKind.HABIT, 1, dueAt = utc(LocalDateTime.of(2026, 3, 4, 4, 0)),
                nagCount = 0, lastNagAt = utc(LocalDateTime.of(2026, 3, 4, 4, 0)),
                nextNagAt = stored,
            )
        )
        val engine = testEngine(clock, dao, quietStartMin = 6 * 60, quietEndMin = 9 * 60)
        engine.adjustNext(OwnerKind.HABIT, 1, clock.now())
        assertEquals(stored, dao.get(OwnerKind.HABIT, 1)?.nextNagAt)
    }

    @Test fun adjustNextSilencedStaysNull() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 11, 0))
        val dao = FakeNagStateDao()
        dao.upsert(
            NagStateEntity(
                OwnerKind.HABIT, 1, dueAt = utc(LocalDateTime.of(2026, 3, 4, 9, 0)),
                nagCount = 1, lastNagAt = utc(LocalDateTime.of(2026, 3, 4, 10, 0)),
                nextNagAt = null,
            )
        )
        val engine = testEngine(clock, dao)
        engine.adjustNext(OwnerKind.HABIT, 1, clock.now())
        assertEquals(null, dao.get(OwnerKind.HABIT, 1)?.nextNagAt)
    }

    @Test fun adjustNextMissingStateIsNoOp() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 11, 0))
        val dao = FakeNagStateDao()
        val engine = testEngine(clock, dao)
        engine.adjustNext(OwnerKind.HABIT, 99, clock.now())
        assertEquals(null, dao.get(OwnerKind.HABIT, 99))
    }

    @Test fun adjustNextSnoozeSlotInsideQuietShiftedLaterNeverToCadence() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 7, 55))
        val dao = FakeNagStateDao()
        // Stored slot is a snooze slot (from a 07:50 prompt + 30 min), not the 07:10 cadence instant.
        dao.upsert(
            NagStateEntity(
                OwnerKind.HABIT, 1, dueAt = utc(LocalDateTime.of(2026, 3, 4, 6, 0)),
                nagCount = 0, lastNagAt = utc(LocalDateTime.of(2026, 3, 4, 7, 50)),
                nextNagAt = utc(LocalDateTime.of(2026, 3, 4, 8, 20)), snoozeCount = 1,
            )
        )
        val engine = testEngine(clock, dao, quietStartMin = 0, quietEndMin = 9 * 60)
        engine.adjustNext(OwnerKind.HABIT, 1, clock.now())
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 9, 0)), dao.get(OwnerKind.HABIT, 1)?.nextNagAt)
    }

    @Test fun adjustNextNeverMovesSlotEarlierThanStored() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 8, 0))
        val dao = FakeNagStateDao()
        val stored = utc(LocalDateTime.of(2026, 3, 4, 10, 0))
        dao.upsert(
            NagStateEntity(
                OwnerKind.HABIT, 1, dueAt = utc(LocalDateTime.of(2026, 3, 4, 6, 0)),
                nagCount = 0, lastNagAt = utc(LocalDateTime.of(2026, 3, 4, 7, 0)),
                nextNagAt = stored, snoozeCount = 1,
            )
        )
        // Recomputed cadence would land at the 09:00 quiet end; the stored (snooze) slot must not be pulled back to it.
        val engine = testEngine(clock, dao, quietStartMin = 0, quietEndMin = 9 * 60)
        engine.adjustNext(OwnerKind.HABIT, 1, clock.now())
        assertEquals(stored, dao.get(OwnerKind.HABIT, 1)?.nextNagAt)
    }
}
