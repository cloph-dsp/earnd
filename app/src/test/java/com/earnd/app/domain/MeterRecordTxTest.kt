package com.earnd.app.domain

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.AppUse
import com.earnd.app.data.dao.MeterUseDao
import com.earnd.app.data.dao.RawUse
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.MeterUseEntity
import com.earnd.app.data.entity.OwnerKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Implements the post-L5 [MeterUseDao] signature (until params with Long.MAX_VALUE defaults). */
class FakeMeterDao : MeterUseDao {
    val rows = MutableStateFlow<List<MeterUseEntity>>(emptyList())
    var failInsert = false

    override suspend fun insert(e: MeterUseEntity) {
        if (failInsert) throw IllegalStateException("disk full")
        rows.value = rows.value + e.copy(id = rows.value.size + 1L)
    }

    override fun observeTotals(since: Long, until: Long): Flow<List<AppUse>> =
        rows.map { l ->
            l.filter { it.at >= since && it.at < until }
                .groupBy { it.appKey }
                .map { (k, v) -> AppUse(k, v.sumOf { it.minutes }, v.sumOf { it.rawMs }) }
                .sortedByDescending { it.minutes }
        }

    override suspend fun sumRawSince(since: Long, until: Long): Long =
        rows.value.filter { it.at >= since && it.at < until }.sumOf { it.rawMs }

    override fun observeRawSince(since: Long, until: Long): Flow<List<RawUse>> =
        rows.map { l -> l.filter { it.at >= since && it.at < until }.map { RawUse(it.at, it.rawMs) } }

    override suspend fun prune(before: Long) {
        rows.value = rows.value.filter { it.at >= before }
    }
}

/** Models the Room transaction prod runs in: snapshot all three stores, restore on throw. */
private class SnapshotTransactor(
    private val ledger: FakeLedgerDao,
    private val settings: FakeSettingDao,
    private val meter: FakeMeterDao,
) : Transactor {
    override suspend fun <T> run(block: suspend () -> T): T {
        val l = ledger.rows.value
        val s = settings.rows.value
        val m = meter.rows.value
        return try {
            block()
        } catch (e: Throwable) {
            ledger.rows.value = l
            settings.rows.value = s
            meter.rows.value = m
            throw e
        }
    }
}

class MeterRecordTxTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
    private val ledger = FakeLedgerDao()
    private val settingDao = FakeSettingDao().apply { rows.value = mapOf("s.reserveMax" to "0") }
    private val settings = SettingsRepository(settingDao, clock)
    private val meter = FakeMeterDao()
    private val bank = TimeBank(
        ledger, FakeSessionDao(), settings, clock, ChangeBus(),
        SnapshotTransactor(ledger, settingDao, meter), meter,
    )

    private suspend fun earn(m: Int) = bank.earn(m, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)

    @Test fun debitMeteredWritesLedgerMeterAndCarryTogether() = runTest {
        earn(10)
        assertEquals(2, bank.debitMetered(2, "com.x", 120_000, 12_345))
        assertEquals(8, bank.balance().minutes)
        val entry = ledger.rows.value.single { it.kind == LedgerKind.METER }
        assertEquals(-2, entry.minutes)
        assertEquals(clock.now(), entry.at)
        val row = meter.rows.value.single()
        assertEquals(clock.now(), row.at)
        assertEquals("com.x", row.appKey)
        assertEquals(2, row.minutes)
        assertEquals(120_000L, row.rawMs)
        assertEquals("12345", settings.rawGet("meter.carry"))
    }

    @Test fun meterInsertFailureRollsBackDebitAndCarry() = runTest {
        earn(10)
        settings.rawPut("meter.carry", "777")
        meter.failInsert = true
        var threw = false
        try {
            bank.debitMetered(2, "com.x", 120_000, 999)
        } catch (e: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(10, bank.balance().minutes)
        assertTrue(ledger.rows.value.none { it.kind == LedgerKind.METER })
        assertTrue(meter.rows.value.isEmpty())
        assertEquals("777", settings.rawGet("meter.carry"))
    }

    @Test fun scaledRawOnPartialTake() = runTest {
        earn(1)
        assertEquals(1, bank.debitMetered(2, "com.x", 120_000, 0))
        val row = meter.rows.value.single()
        assertEquals(1, row.minutes)
        // D10: raw scales by taken/units (120s * 1/2), forgiven minute excluded.
        assertEquals(60_000L, row.rawMs)
        assertEquals(0, bank.balance().minutes)
    }
}
