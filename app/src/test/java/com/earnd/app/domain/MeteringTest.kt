package com.earnd.app.domain

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.SettingDao
import com.earnd.app.data.entity.AppRule
import com.earnd.app.data.entity.AppRuleEntity
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.SettingEntity
import com.earnd.app.ui.settings.SettingsChanges
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class MeteringTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
    private val ledger = FakeLedgerDao()
    private val sessions = FakeSessionDao()
    // These tests read the expiry rule on its own; the reserve is covered by ReserveTest.
    private val settings = SettingsRepository(
        FakeSettingDao().apply { rows.value = mapOf("s.reserveMax" to "0") }, clock,
    )
    private val bank = TimeBank(ledger, sessions, settings, clock, ChangeBus())
    private var carry = 0L
    private val engine = MeterEngine({ m, k, r, c -> carry = c; bank.debitMetered(m, k, r, c) }, { carry })

    private fun act(pct: Int?) = pct?.let { MeterActive("k", "p", it, clock.now()) }

    private suspend fun earn(m: Int, src: Long) = bank.earn(m, LedgerKind.EARN_HABIT, OwnerKind.HABIT, src)

    /** Foreground at [pct] for [seconds], in 30 s ticks like the guard. Returns minutes debited. */
    private suspend fun use(pct: Int?, seconds: Int): Int {
        engine.switchTo(act(pct), clock.now())
        var debited = 0
        repeat(seconds / 30) {
            clock.nowMs += 30_000
            debited += engine.advance(clock.now())
        }
        return debited
    }

    // ---- math ----

    @Test fun accrueRates() {
        // 60 s of foreground at each rate = 60/30/15/0 s charged
        assertEquals(MeterMath.Step(1, 0), MeterMath.accrue(0, 60_000, 100))
        assertEquals(MeterMath.Step(0, 30_000L * 100), MeterMath.accrue(0, 60_000, 50))
        assertEquals(MeterMath.Step(0, 15_000L * 100), MeterMath.accrue(0, 60_000, 25))
        assertEquals(MeterMath.Step(0, 0), MeterMath.accrue(0, 60_000, 0))
    }

    @Test fun carryAccumulatesFractionalSeconds() {
        var c = 0L
        var units = 0
        repeat(8) { // 8 x 15 s at 50% = 60 s charged
            val s = MeterMath.accrue(c, 15_000, 50)
            c = s.carry; units += s.units
        }
        assertEquals(1, units)
        assertEquals(0L, c)
        assertEquals(30, MeterMath.carrySeconds(MeterMath.accrue(0, 60_000, 50).carry))
    }

    @Test fun accrueClampsForgedCarry() {
        // Negative carry must not defer debits; oversize carry must not mint units.
        assertEquals(MeterMath.Step(1, 0), MeterMath.accrue(-6_000_000, 60_000, 100))
        assertEquals(MeterMath.Step(1, 0), MeterMath.accrue(-1, 60_000, 100))
        assertEquals(MeterMath.Step(0, 5_999_999), MeterMath.accrue(12_000_000, 0, 100))
        assertEquals(MeterMath.Step(0, 5_999_999), MeterMath.accrue(Long.MAX_VALUE, 0, 100))
    }

    @Test fun oneStepIsCappedAgainstLongGaps() {
        assertEquals(MeterMath.accrue(0, MeterMath.MAX_STEP_MS, 100), MeterMath.accrue(0, 3_600_000, 100))
        assertEquals(MeterMath.Step(0, 0), MeterMath.accrue(0, -5, 100))
    }

    @Test fun strictnessOrdering() {
        assertFalse(Charging.loosens(null, 100))
        assertEquals(100, Charging.effective(null))
        assertTrue(Charging.loosens(50, 25))
        assertFalse(Charging.loosens(50, 50))
        assertFalse(Charging.loosens(50, 100))
        assertFalse(Charging.loosens(25, null))
        assertEquals(Charging.Rate(100), Charging.parse("FULL"))
        assertEquals(Charging.Rate(50), Charging.parse("50%"))
        assertEquals(Charging.Rate(75), Charging.parse("75%"))
        assertTrue(Charging.loosens(100, 75))
        assertFalse(Charging.loosens(75, 100))
        assertTrue(Charging.loosens(75, 50))
        assertNull(Charging.parse("30"))
        assertNull(Charging.parse(""))
        assertEquals("TIDAL · 50%", Charging.note("TIDAL", 50))
    }

    // ---- engine + bank ----

    @Test fun halfRateChargesOneMinutePerTwoMinutes() = runTest {
        earn(10, 1)
        assertEquals(0, use(50, 90))   // 45 s charged, nothing yet
        assertEquals(10, bank.balance().minutes)
        assertEquals(1, use(50, 30))   // 60 s charged in total
        assertEquals(9, bank.balance().minutes)
        use(50, 120)
        assertEquals(8, bank.balance().minutes)
    }

    @Test fun fullRateAndQuarterRate() = runTest {
        earn(30, 1)
        use(100, 180)
        assertEquals(27, bank.balance().minutes)
        use(25, 240)
        assertEquals(26, bank.balance().minutes)
    }

    @Test fun zeroRateIsFreeAndNoRateCharges() = runTest {
        earn(5, 1)
        use(0, 600)
        use(null, 600)
        assertEquals(5, bank.balance().minutes)
    }

    @Test fun carrySurvivesSwitchingApps() = runTest {
        earn(10, 1)
        use(50, 60)    // 30 s charged
        use(null, 300) // other app
        use(50, 60)    // another 30 s
        assertEquals(9, bank.balance().minutes)
        assertEquals(0L, carry)
    }

    @Test fun carryIsPersistedAndReloaded() = runTest {
        earn(10, 1)
        engine.switchTo(act(100), clock.now())
        clock.nowMs += 90_000
        assertEquals(1, engine.advance(clock.now())) // debited, 30 s remainder persisted in the tx
        assertEquals(30_000L * 100, carry)
        val fresh = MeterEngine({ m, k, r, c -> carry = c; bank.debitMetered(m, k, r, c) }, { carry })
        fresh.switchTo(act(100), clock.now())
        clock.nowMs += 30_000
        assertEquals(1, fresh.advance(clock.now()))
    }

    @Test fun meterStateSurvivesDeathMidMinute() = runTest {
        earn(10, 1)
        var stored: String? = null
        val raws = mutableListOf<Long>()
        fun dyingEngine() = MeterEngine(
            debit = { m, k, r, c -> raws += r; carry = c; bank.debitMetered(m, k, r, c) },
            loadCarry = { carry },
            elapsedNow = { clock.nowMs },
            loadState = { stored },
            saveState = { stored = it },
        )
        val target = MeterActive("k", "p", 50, clock.now())
        val t0 = clock.nowMs
        val e1 = dyingEngine()
        e1.switchTo(target, clock.now())
        clock.nowMs += 30_000
        assertEquals(0, e1.advance(clock.now())) // 15 s charged, nothing debited
        // M2: an idle tick writes nothing, so the row is still the switch-time identity.
        assertEquals("k|p|50|$t0|$t0|$t0|0|0", stored)
        // Death: new engine over the same fake settings store; guard re-switches the same target.
        val e2 = dyingEngine()
        e2.switchTo(target, clock.now())
        clock.nowMs += 60_000
        assertEquals(0, e2.advance(clock.now())) // 30 s more charged (45 s total): still no debit
        clock.nowMs += 30_000
        assertEquals(1, e2.advance(clock.now())) // 120 s real at 50% completes the minute across death
        assertEquals(listOf(120_000L), raws) // raw pending from before death survives in memory, not on disk
        assertEquals(9, bank.balance().minutes)
    }

    @Test fun meterStateFromDeadBootIsDiscarded() = runTest {
        earn(10, 1)
        var stored: String? = "k|50|${clock.nowMs + 60_000}|1500000|30000" // lastAt ahead: post-reboot
        val e = MeterEngine({ m, _, _, _ -> m }, { carry },
            elapsedNow = { clock.nowMs }, loadState = { stored }, saveState = { stored = it })
        e.switchTo(MeterActive("k", "p", 50, clock.now()), clock.now())
        clock.nowMs += 30_000
        assertEquals(0, e.advance(clock.now()))
        assertEquals(30_000L * 100, e.carryNow()) // post-reboot keeps stored carry (1.5M) + this tick (1.5M); active/raw discarded
    }

    @Test fun invalidateCarryDropsStaleCacheSoRestoredCarryReloads() = runTest {
        earn(10, 1)
        engine.switchTo(act(100), clock.now())
        clock.nowMs += 90_000
        assertEquals(1, engine.advance(clock.now())) // 1 debited, 30 s remainder cached and persisted
        assertEquals(30_000L * 100, carry)
        carry = 0 // simulated restore rewrites the persisted carry
        // Control: without invalidate the stale cache debits a minute.
        clock.nowMs += 30_000
        assertEquals(1, engine.advance(clock.now()))
        assertEquals(8, bank.balance().minutes)

        clock.nowMs += 90_000
        assertEquals(1, engine.advance(clock.now())) // another remainder cached and persisted
        carry = 0 // simulated restore again
        engine.invalidateCarry()
        clock.nowMs += 30_000
        assertEquals(0, engine.advance(clock.now())) // reloads 0, so still no debit
        assertEquals(7, bank.balance().minutes)
        assertEquals(30_000L * 100, engine.carryNow())
        assertEquals(0L, carry) // the 0-unit tick made no debit call to persist it
    }

    @Test fun stopClearsPersistedActive() = runTest {
        earn(10, 1)
        var stored: String? = null
        val raws = mutableListOf<Long>()
        fun eng() = MeterEngine(
            debit = { m, k, r, c -> raws += r; carry = c; bank.debitMetered(m, k, r, c) },
            loadCarry = { carry }, elapsedNow = { clock.nowMs },
            loadState = { stored }, saveState = { stored = it },
        )
        val e1 = eng()
        e1.switchTo(MeterActive("k", "p", 50, clock.now()), clock.now())
        clock.nowMs += 30_000
        assertEquals(0, e1.advance(clock.now())) // 15 s charged, snapshot persisted
        assertEquals(0, e1.stop(clock.now()))
        assertNull(e1.current())
        assertTrue(stored!!.startsWith("||0|0|0|")) // empty-key carry-only, not the stopped key
        val e2 = eng()
        clock.nowMs += 60_000
        assertEquals(0, e2.advance(clock.now()))
        assertNull(e2.current()) // death after stop must not resurrect metering
        assertEquals(1_500_000L, e2.carryNow())
        assertTrue(raws.isEmpty())
        assertEquals(10, bank.balance().minutes)
    }

    @Test fun switchToNullClearsPersistedActive() = runTest {
        earn(10, 1)
        var stored: String? = null
        fun eng() = MeterEngine(
            debit = { m, k, r, c -> carry = c; bank.debitMetered(m, k, r, c) },
            loadCarry = { carry }, elapsedNow = { clock.nowMs },
            loadState = { stored }, saveState = { stored = it },
        )
        val e1 = eng()
        e1.switchTo(MeterActive("k", "p", 50, clock.now()), clock.now())
        clock.nowMs += 30_000
        assertEquals(0, e1.advance(clock.now()))
        val e2 = eng()
        e2.switchTo(null, clock.now())
        assertNull(e2.current())
        // M2: the idle tick above persisted no carry, so the fresh engine restores the last debit's
        // zero; the carry-only row still clears the stopped key.
        assertEquals("||0|0|0|${clock.nowMs}|0|0", stored)
        assertEquals(0L, e2.carryNow())
        val e3 = eng()
        clock.nowMs += 60_000
        assertEquals(0, e3.advance(clock.now()))
        assertNull(e3.current())
        assertEquals(10, bank.balance().minutes)
    }

    /** Records every setting key written, so a persist can be proven write-free when nothing changed. */
    private class RecordingSettingDao(private val inner: FakeSettingDao) : SettingDao {
        val puts = mutableListOf<String>()
        override fun observeByPrefix(prefix: String) = inner.observeByPrefix(prefix)
        override suspend fun byPrefix(prefix: String) = inner.byPrefix(prefix)
        override suspend fun get(key: String) = inner.get(key)
        override suspend fun put(s: SettingEntity) { puts += s.key; inner.put(s) }
        override suspend fun insertIfAbsent(s: SettingEntity) = inner.insertIfAbsent(s)
        override suspend fun delete(key: String) = inner.delete(key)
    }

    @Test fun anUnchangedMeterSnapshotIsNotRewritten() = runTest {
        // Measured through the real store, not the injected lambda: a write here invalidates every settings collector.
        val dao = RecordingSettingDao(FakeSettingDao().apply { rows.value = mapOf("s.reserveMax" to "0") })
        val store = SettingsRepository(dao, clock)
        val ledger = FakeLedgerDao()
        val bank = TimeBank(ledger, FakeSessionDao(), store, clock, ChangeBus())
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        var carry = 0L
        val e = MeterEngine(
            debit = { m, k, r, c -> carry = c; bank.debitMetered(m, k, r, c) },
            loadCarry = { carry }, elapsedNow = { clock.nowMs },
            loadState = { store.rawGet("meter.state") },
            saveState = { store.rawPut("meter.state", it) },
        )
        val target = MeterActive("k", "p", 50, clock.now())
        e.switchTo(target, clock.now())
        assertEquals(1, dao.puts.count { it == "raw.meter.state" })
        e.switchTo(target, clock.now()) // same target at the same instant: nothing changed
        assertEquals(1, dao.puts.count { it == "raw.meter.state" })
    }

    @Test fun idleAdvanceTicksDoNotRewriteTheSnapshot() = runTest {
        // M2: every 30 s tick used to byte-differ through lastAt/carry, invalidating every settings
        // collector for nothing. An idle tick writes nothing; the tick that charges a minute does.
        val dao = RecordingSettingDao(FakeSettingDao().apply { rows.value = mapOf("s.reserveMax" to "0") })
        val store = SettingsRepository(dao, clock)
        val ledger = FakeLedgerDao()
        val bank = TimeBank(ledger, FakeSessionDao(), store, clock, ChangeBus())
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        var carry = 0L
        val e = MeterEngine(
            debit = { m, k, r, c -> carry = c; bank.debitMetered(m, k, r, c) },
            loadCarry = { carry }, elapsedNow = { clock.nowMs },
            loadState = { store.rawGet("meter.state") },
            saveState = { store.rawPut("meter.state", it) },
        )
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        val writes = { dao.puts.count { it == "raw.meter.state" } }
        val afterSwitch = writes()
        clock.nowMs += 30_000
        assertEquals(0, e.advance(clock.now())) // 30 s charged, no whole minute yet
        assertEquals(afterSwitch, writes())
        clock.nowMs += 30_000
        assertEquals(1, e.advance(clock.now())) // 60 s charged: the debit persists the snapshot
        assertEquals(afterSwitch + 1, writes())
    }

    @Test fun theMeterCountsDownSpendableNotTheLockedReserve() = runTest {
        // H1: the guard used to feed the engine the total, so a locked reserve kept the overlay
        // alive (and the zero schedule far out) while debitMetered refused those minutes.
        val locked = Balance(minutes = 30, periodKey = 0, resetsAt = null, reserve = 20, spendable = 10)
        val e = MeterEngine({ m, _, _, _ -> m }, { 0L })
        e.syncBalance(meterBalance(locked))
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        assertEquals(10, e.knownBalance())
        assertEquals(10 * 60_000L, e.remainingMs(clock.now())!!)
    }

    @Test fun restartPreservesPkgSince() = runTest {
        var stored: String? = null
        fun eng() = MeterEngine(
            debit = { m, _, _, _ -> m }, loadCarry = { 0L }, elapsedNow = { clock.nowMs },
            loadState = { stored }, saveState = { stored = it },
        )
        val original = MeterActive("k", "realpkg", 50, 111_111L, 222L)
        val e1 = eng()
        e1.switchTo(original, clock.now())
        clock.nowMs += 30_000
        assertEquals(0, e1.advance(clock.now()))
        // Advance-first variant: pkg/since/sinceElapsed are the originals, not lastAt stand-ins.
        val e2 = eng()
        assertEquals(0, e2.advance(clock.now()))
        assertEquals(original, e2.current())
        // SwitchTo-matched variant: snapshot identity wins over the fresh target's stamps.
        val e3 = eng()
        e3.switchTo(MeterActive("k", "otherpkg", 50, 999L, 888L), clock.now())
        assertEquals(original, e3.current())
    }

    @Test fun emptyKeySnapshotIsCarryOnly() = runTest {
        var stored: String? = "||0|0|0|${clock.nowMs}|1500000|0"
        var debits = 0
        val e = MeterEngine(
            debit = { m, _, _, _ -> debits++; m }, loadCarry = { 0L }, elapsedNow = { clock.nowMs },
            loadState = { stored }, saveState = { stored = it },
        )
        assertEquals(0, e.advance(clock.now()))
        assertNull(e.current()) // carry-only: no active is resurrected
        assertEquals(1_500_000L, e.carryNow())
        e.switchTo(MeterActive("k", "p", 50, clock.now()), clock.now())
        clock.nowMs += 30_000
        assertEquals(0, e.advance(clock.now())) // stored 15 s + fresh 15 s charged: still no minute
        assertEquals(0, debits)
        assertEquals(3_000_000L, e.carryNow())
    }

    @Test fun postRebootKeepsCarryDiscardsActive() = runTest {
        // Seeded future lastAt (dead boot): carry is bank-global and kept, active/raw are discarded.
        var stored: String? = "k|p|50|111|222|${clock.nowMs + 60_000}|1500000|30000"
        val raws = mutableListOf<Long>()
        fun eng() = MeterEngine(
            debit = { m, _, r, _ -> if (m > 0) raws += r; m }, loadCarry = { 0L },
            elapsedNow = { clock.nowMs }, loadState = { stored }, saveState = { stored = it },
        )
        val adv = eng()
        assertEquals(0, adv.advance(clock.now()))
        assertNull(adv.current())
        assertEquals(1_500_000L, adv.carryNow())

        val e = eng()
        e.switchTo(MeterActive("k", "p", 50, clock.now()), clock.now())
        assertEquals(1_500_000L, e.carryNow()) // kept, not discarded with the dead boot
        repeat(2) { clock.nowMs += 30_000; assertEquals(0, e.advance(clock.now())) }
        clock.nowMs += 30_000
        assertEquals(1, e.advance(clock.now())) // stored 15 s + 45 s fresh charged completes the carried minute
        assertEquals(listOf(90_000L), raws) // stored rawPending (30 s, dead boot) discarded, not 90+30
    }

    @Test fun legacyFiveFieldDecodesLenient() = runTest {
        // Shipped 5-field row: key|rate|lastAt|carry|rawPending.
        var stored: String? = "k|50|${clock.nowMs}|1500000|30000"
        val raws = mutableListOf<Long>()
        val e = MeterEngine(
            debit = { m, _, r, _ -> if (m > 0) raws += r; m }, loadCarry = { 0L },
            elapsedNow = { clock.nowMs }, loadState = { stored }, saveState = { stored = it },
        )
        assertEquals(0, e.advance(clock.now()))
        val cur = e.current()
        assertEquals("k", cur?.pkg) // legacy degrade: pkg = key
        assertEquals(clock.nowMs, cur?.since)
        assertEquals(clock.nowMs, cur?.sinceElapsed)
        clock.nowMs += 300_000 // long gap: resumes capped at MAX_STEP_MS, not 300 s of raw
        assertEquals(1, e.advance(clock.now()))
        assertEquals(listOf(150_000L), raws) // restored raw 30 s + capped 120 s
        assertEquals(8, stored!!.split("|").size) // next persist rewrites the row in 8-field form
        assertTrue(stored!!.startsWith("k|k|50|"))
    }

    @Test fun corruptEightFieldDoesNotFallThroughToLegacy() = runTest {
        // Rate corrupt (`x`) but last-4 numeric: legacy reinterpretation would resume and debit with its carry.
        var stored: String? = "k|p|x|111|222|${clock.nowMs}|1500000|30000"
        var debits = 0
        val e = MeterEngine(
            debit = { m, _, _, _ -> debits++; m }, loadCarry = { 777L },
            elapsedNow = { clock.nowMs }, loadState = { stored }, saveState = { stored = it },
        )
        assertEquals(0, e.advance(clock.now()))
        assertNull(e.current()) // no resume
        assertEquals(0, debits)
        assertEquals(0L, e.carryNow()) // snapshot carry not adopted via legacy
        clock.nowMs += 120_000
        assertEquals(0, e.advance(clock.now()))
        assertNull(e.current())
        assertEquals(0, debits)
    }

    @Test fun pipeInKeyRoundTrips() = runTest {
        var stored: String? = null
        val raws = mutableListOf<Long>()
        fun eng() = MeterEngine(
            debit = { m, _, r, _ -> if (m > 0) raws += r; m }, loadCarry = { 0L },
            elapsedNow = { clock.nowMs }, loadState = { stored }, saveState = { stored = it },
        )
        val e1 = eng()
        e1.switchTo(MeterActive("a|b", "p", 50, 111L, 222L), clock.now())
        clock.nowMs += 30_000
        assertEquals(0, e1.advance(clock.now()))
        // M2: the idle tick persisted nothing, so the row is the switch-time identity.
        assertEquals("a|b|p|50|111|222|${clock.nowMs - 30_000}|0|0", stored)
        val e2 = eng()
        assertEquals(0, e2.advance(clock.now()))
        assertEquals(MeterActive("a|b", "p", 50, 111L, 222L), e2.current())
        clock.nowMs += 90_000
        assertEquals(1, e2.advance(clock.now()))
        assertEquals(listOf(120_000L), raws)
    }

    @Test fun invalidateCarrySuppressesSnapshotRestore() = runTest {
        var stored: String? = "k|50|${clock.nowMs}|1500000|30000" // parsable by the old 5-field reader too
        fun eng() = MeterEngine(
            debit = { m, _, _, _ -> m }, loadCarry = { 0L }, elapsedNow = { clock.nowMs },
            loadState = { stored }, saveState = { stored = it },
        )
        val adv = eng()
        adv.invalidateCarry()
        assertEquals(0, adv.advance(clock.now()))
        assertNull(adv.current()) // suppressed: the snapshot does not resurrect metering
        assertEquals(0L, adv.carryNow())

        val e = eng()
        e.invalidateCarry()
        val target = MeterActive("k", "targetpkg", 50, 999L, 888L)
        e.switchTo(target, clock.now())
        assertEquals(target, e.current()) // target's own pkg/since, not the snapshot's
        assertEquals(0L, e.carryNow()) // falls back to loadCarry, snapshot carry suppressed
    }

    @Test fun screenOffChargesNothing() = runTest {
        earn(10, 1)
        engine.switchTo(act(100), clock.now())
        clock.nowMs += 60_000
        assertEquals(0, engine.advance(clock.now(), interactive = false))
        assertEquals(10, bank.balance().minutes)
    }

    @Test fun stopChargesUpToNowThenNothing() = runTest {
        earn(10, 1)
        engine.switchTo(act(100), clock.now())
        clock.nowMs += 60_000
        assertEquals(1, engine.stop(clock.now()))
        clock.nowMs += 60_000
        assertEquals(0, engine.advance(clock.now()))
        assertEquals(9, bank.balance().minutes)
    }

    @Test fun recordCarriesChargedMinutesAndRawScreenTime() = runTest {
        val minutes = mutableListOf<Int>()
        val raw = mutableListOf<Long>()
        val e = MeterEngine({ m, _, r, _ -> if (m > 0) { minutes += m; raw += r }; m }, { 0L })
        e.switchTo(MeterActive("k", "p", 50, clock.now()), clock.now())
        repeat(4) { // 4 x 30 s at 50% = 1 charged minute
            clock.nowMs += 30_000
            e.advance(clock.now())
        }
        assertEquals(listOf(1), minutes)
        assertEquals(listOf(120_000L), raw)
    }

    @Test fun advanceBelowOneMinuteDoesNotCallDebit() = runTest {
        var calls = 0
        val e = MeterEngine({ m, _, _, _ -> calls++; m }, { 0L })
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        clock.nowMs += 30_000
        assertEquals(0, e.advance(clock.now()))
        assertEquals(0, calls)
        assertEquals(30_000L * 100, e.carryNow())
    }

    @Test fun accumulatedCarryDebitsOnceAtWholeMinute() = runTest {
        var calls = 0
        val carries = mutableListOf<Long>()
        val e = MeterEngine({ m, _, _, c -> calls++; carries += c; m }, { 0L })
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        clock.nowMs += 30_000
        assertEquals(0, e.advance(clock.now()))
        assertEquals(0, calls)
        clock.nowMs += 45_000 // 75 s charged in total: one whole minute plus a 15 s remainder
        assertEquals(1, e.advance(clock.now()))
        assertEquals(1, calls)
        assertEquals(listOf(15_000L * 100), carries)
    }

    @Test fun engineRetriesDebitAndRecordAfterThrow() = runTest {
        var failures = 1
        val minutes = mutableListOf<Int>()
        val raw = mutableListOf<Long>()
        val e = MeterEngine({ m, _, r, _ ->
            if (failures > 0) { failures--; throw IllegalStateException("tx failed") }
            if (m > 0) { minutes += m; raw += r }
            m
        }, { 0L })
        e.syncBalance(10)
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        clock.nowMs += 60_000
        var threw = false
        try {
            e.advance(clock.now())
        } catch (ex: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        // Rollback: nothing committed in memory, so the next tick recomputes the same interval.
        assertEquals(10, e.knownBalance())
        assertTrue(minutes.isEmpty())
        clock.nowMs += 30_000
        assertEquals(1, e.advance(clock.now()))
        assertEquals(9, e.knownBalance())
        assertEquals(listOf(1), minutes)
        assertEquals(listOf(90_000L), raw)
    }

    @Test fun threeDebitFailuresDegrade() = runTest {
        val e = MeterEngine({ _, _, _, _ -> throw IllegalStateException("tx failed") }, { 0L })
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        clock.nowMs += 60_000
        assertAdvanceThrows(e)
        assertFalse(e.degraded())
        clock.nowMs += 30_000
        assertAdvanceThrows(e)
        assertFalse(e.degraded())
        clock.nowMs += 30_000
        assertAdvanceThrows(e)
        assertTrue(e.degraded())
    }

    @Test fun zeroUnitAdvanceDoesNotResetFailureCount() = runTest {
        val e = MeterEngine({ _, _, _, _ -> throw IllegalStateException("tx failed") }, { 0L })
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        clock.nowMs += 60_000
        assertAdvanceThrows(e)
        clock.nowMs += 30_000
        assertAdvanceThrows(e)
        e.switchTo(MeterActive("k", "p", 50, clock.now()), clock.now())
        clock.nowMs += 30_000
        assertEquals(0, e.advance(clock.now())) // 0-unit tick: no debit call, must not reset
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        clock.nowMs += 60_000
        assertAdvanceThrows(e)
        assertTrue(e.degraded())
    }

    @Test fun successfulDebitResets() = runTest {
        var fail = true
        val e = MeterEngine({ m, _, _, _ -> if (fail) throw IllegalStateException("tx failed"); m }, { 0L })
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        clock.nowMs += 60_000
        assertAdvanceThrows(e)
        clock.nowMs += 30_000
        assertAdvanceThrows(e)
        fail = false
        clock.nowMs += 30_000
        assertEquals(2, e.advance(clock.now())) // successful debit resets the count
        fail = true
        clock.nowMs += 60_000
        assertAdvanceThrows(e)
        clock.nowMs += 30_000
        assertAdvanceThrows(e)
        assertFalse(e.degraded())
    }

    @Test fun stopClearsActiveWhenAdvanceThrows() = runTest {
        val e = MeterEngine({ _, _, _, _ -> throw IllegalStateException("tx failed") }, { 0L })
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        clock.nowMs += 120_000
        var threw = false
        try {
            e.stop(clock.now())
        } catch (ex: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertNull(e.current())
        assertFalse(e.degraded())
    }

    @Test fun stopDoesNotResetDegraded() = runTest {
        val e = MeterEngine({ _, _, _, _ -> throw IllegalStateException("tx failed") }, { 0L })
        e.switchTo(MeterActive("k", "p", 100, clock.now()), clock.now())
        clock.nowMs += 60_000
        assertAdvanceThrows(e)
        clock.nowMs += 30_000
        assertAdvanceThrows(e)
        clock.nowMs += 30_000
        assertAdvanceThrows(e)
        assertTrue(e.degraded())
        clock.nowMs += 30_000
        var threw = false
        try {
            e.stop(clock.now())
        } catch (ex: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertNull(e.current())
        assertTrue(e.degraded()) // only a successful debit resets the failure count
    }

    private suspend fun assertAdvanceThrows(e: MeterEngine) {
        var threw = false
        try {
            e.advance(clock.now())
        } catch (ex: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
    }

    // Deleted with D9: the wall-at capture is gone — the record timestamp is TimeBank's clock
    // inside debitMetered's tx, covered by MeterRecordTxTest.debitMeteredWritesLedgerMeterAndCarryTogether.

    /** The guard's two construction sites: status() reads since, the streak reads sinceElapsed. */
    @Test fun meterActiveForUsesBothClocksAndStreakIgnoresWall() {
        val wall = 1_700_000_000_000L
        val elapsed = 10_000L
        val active = meterActiveFor(Counted("k", "p", 50), wall, elapsed)
        assertEquals(wall, active.since)
        assertEquals(elapsed, active.sinceElapsed)

        // NTP jumps the wall an hour; the monotonic clock only sees 21 minutes of use.
        val afterJump = meterActiveFor(Counted("k", "p", 50), wall + 3_600_000L, elapsed)
        assertEquals(wall + 3_600_000L, afterJump.since)
        assertEquals(elapsed, afterJump.sinceElapsed)
        assertEquals(21 * 60_000L, streakDelta(elapsed + 21 * 60_000L, active))
        assertEquals(21 * 60_000L, streakDelta(elapsed + 21 * 60_000L, afterJump))
    }

    @Test fun rawPendingBelongsToTheAppItWasSeenIn() = runTest {
        val raw = mutableListOf<Long>()
        val e = MeterEngine({ m, _, r, _ -> if (m > 0) raw += r; m }, { 0L })
        e.switchTo(MeterActive("k1", "a", 50, clock.now()), clock.now())
        repeat(2) { clock.nowMs += 30_000; e.advance(clock.now()) } // app a: 60 s raw, no debit yet
        e.switchTo(MeterActive("k2", "b", 50, clock.now()), clock.now())
        repeat(2) { clock.nowMs += 30_000; e.advance(clock.now()) } // app b completes the minute
        // Without the reset, a's pending 60 s would be reported against b (120 s).
        assertEquals(listOf(60_000L), raw)
    }

    @Test fun stopDropsPendingRaw() = runTest {
        val raw = mutableListOf<Long>()
        val e = MeterEngine({ m, _, r, _ -> if (m > 0) raw += r; m }, { 0L })
        e.switchTo(MeterActive("k", "a", 50, clock.now()), clock.now())
        repeat(2) { clock.nowMs += 30_000; e.advance(clock.now()) } // 60 s raw pending, nothing debited
        e.stop(clock.now())
        e.switchTo(MeterActive("k", "a", 50, clock.now()), clock.now())
        repeat(2) { clock.nowMs += 30_000; e.advance(clock.now()) } // fresh 60 s completes the minute
        assertEquals(listOf(60_000L), raw)
    }

    @Test fun aCallStartingKeepsTheTimeUsedBeforeIt() = runTest {
        val e = MeterEngine({ m, _, _, _ -> m }, { 0L })
        val active = MeterActive("k", "p", 100, clock.now())
        // The bug: deciding with the new state loses the interval since the last advance.
        e.switchTo(active, clock.now())
        clock.nowMs += 60_000
        assertEquals(0, e.advance(clock.now(), interactive = false))
        // The fix: advance under the state that held during the interval, then pause.
        e.switchTo(active, clock.now())
        clock.nowMs += 60_000
        assertEquals(1, e.advance(clock.now(), interactive = true))
    }

    @Test fun debitIsFifoAcrossLots() = runTest {
        earn(10, 1)
        clock.advanceMin(60)
        earn(5, 2)
        assertEquals(12, bank.debitMetered(12))
        assertEquals(3, bank.balance().minutes)
        // the oldest lot is consumed first: when it would have expired (24 h after the first earn) only 3 min remain anyway
        val rows = ledger.rows.value
        assertEquals(listOf(0, 3), rows.filter { it.kind == LedgerKind.EARN_HABIT }.map { it.remaining })
        val meter = rows.single { it.kind == LedgerKind.METER }
        assertEquals(-12, meter.minutes)
        assertNull(meter.expiresAt)
    }

    @Test fun fifoMeansOldMinutesGoFirstAndNewOnesSurviveTheOlderLotsExpiry() = runTest {
        earn(4, 1)
        clock.advanceMin(2 * 60)
        earn(6, 2)
        bank.debitMetered(4)           // takes the old lot
        clock.advanceMin(2 * 60)       // the old lot's four minutes are spent, the new six are not
        assertEquals(6, bank.balance().minutes)
        // The old row carries nothing now, so only the survivor can reach the day boundary.
        assertEquals(listOf(0, 6), ledger.rows.value.filter { it.kind == LedgerKind.EARN_HABIT }.map { it.remaining })
    }

    @Test fun zeroBalanceDebitsNothingAndForgivesShortfall() = runTest {
        assertEquals(0, bank.debitMetered(3))
        assertTrue(ledger.rows.value.isEmpty())
        earn(2, 1)
        assertEquals(2, bank.debitMetered(5))
        assertEquals(0, bank.balance().minutes)
        assertEquals(0, bank.debitMetered(1))
    }

    @Test fun debitedBalanceHitsZeroThenStaysThere() = runTest {
        earn(1, 1)
        assertEquals(1, use(100, 60))
        assertEquals(0, bank.balance().minutes)
        assertEquals(0, use(100, 120))
    }

    @Test fun debitWorksInDailyMode() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        earn(10, 1)
        assertEquals(4, bank.debitMetered(4))
        assertEquals(6, bank.balance().minutes)
        assertEquals(6, bank.debitMetered(100))
        assertEquals(0, bank.balance().minutes)
    }

    @Test fun meteringDoesNotTouchSessionsOrRefunds() = runTest {
        earn(20, 1)
        val started = bank.spend(10) as SpendResult.Started
        bank.debitMetered(3)
        clock.advanceMin(5)
        bank.endSession()
        // 20 - 10 spent - 3 metered + 5 unused minutes refunded
        assertEquals(12, bank.balance().minutes)
        assertEquals(started.session.id, sessions.rows.value.single().id)
    }

    // ---- block decision ----

    private val locked = BlockFacts(
        blockingEnabled = true, onVacation = false, essential = false, leisure = true,
        inBedtime = false, bedtimeEndsAt = null, graceActive = false, sessionActive = false,
        allDoneUnlock = false, nothingScheduled = false,
    )

    @Test fun meteredAppOpensOnlyWithBalance() {
        assertEquals(BlockDecision.Metered(50), BlockRules.decide(locked.copy(meteredPct = 50, balancePositive = true)))
        assertEquals(BlockDecision.Block(BlockCause.NO_BALANCE, null), BlockRules.decide(locked.copy(meteredPct = 50, balancePositive = false)))
        // A 0 % rule is free: no gate and no balance needed.
        assertEquals(BlockDecision.Allow, BlockRules.decide(locked.copy(meteredPct = 0, balancePositive = false)))
        assertEquals(BlockDecision.Block(BlockCause.NO_BALANCE, null), BlockRules.decide(locked.copy(balancePositive = true)))
    }

    @Test fun sessionCoversMeteredAppsWithoutDoubleCharging() {
        // A running session decides first: plain Allow, so the guard sets no meter rate.
        assertEquals(BlockDecision.Allow, BlockRules.decide(locked.copy(sessionActive = true, meteredPct = 50, balancePositive = true)))
    }

    @Test fun bedtimeStillBlocksMeteredApps() {
        val d = BlockRules.decide(locked.copy(inBedtime = true, bedtimeEndsAt = 7L, meteredPct = 100, balancePositive = true))
        assertEquals(BlockDecision.Block(BlockCause.BEDTIME, 7L), d)
        assertEquals(BlockDecision.Allow, BlockRules.decide(locked.copy(onVacation = true, meteredPct = 50, balancePositive = true)))
    }

    @Test fun meterRateOnlyForBlockedPackages() {
        val rules = listOf(
            AppRuleEntity("com.aspiro.tidal", AppRule.LEISURE, label = "TIDAL", meterPct = 50),
            AppRuleEntity("com.full", AppRule.LEISURE, label = "Full"),
            AppRuleEntity("com.allowed", AppRule.ALLOWED, label = "A", meterPct = 25),
            AppRuleEntity("site.com", AppRule.LEISURE, isWebsite = true, label = "S", meterPct = 25),
        )
        assertEquals(50, BlockRules.meterRate(rules, "com.aspiro.tidal"))
        assertEquals(100, BlockRules.meterRate(rules, "com.full")) // legacy FULL row = default 100
        assertNull(BlockRules.meterRate(rules, "com.allowed"))
        assertNull(BlockRules.meterRate(rules, "site.com"))
    }

    // ---- flags ----

    @Test fun rollingExpiryFifteenHoursAndTightening() {
        val old = com.earnd.app.data.Settings(rollingExpiryHours = 24)
        assertFalse(SettingsChanges.isWeakening(old, old.copy(rollingExpiryHours = 15)))
        assertTrue(SettingsChanges.isWeakening(old, old.copy(rollingExpiryHours = 36)))
    }

    @Test fun aFifteenHourWindowStillDiesAtMidnight() = runTest {
        settings.update { it.copy(rollingExpiryHours = 15) }
        earn(10, 1)
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 59))
        assertEquals(10, bank.balance().minutes) // the window has hours left, the day has minutes
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 0))
        assertEquals(0, bank.balance().minutes)
    }

    private fun habit(times: Int, over: Boolean) = HabitEntity(
        id = 1, name = "h", iconKey = "x", colorArgb = 0, timesPerDay = times, anchorEpochDay = 0, createdAt = 0,
        overTargetReward = over,
    )
    private fun ci(n: Int, minutes: Int) = (1..n).map { CheckInEntity(id = it.toLong(), habitId = 1, epochDay = 0, at = it.toLong(), minutesEarned = minutes) }

    @Test fun overTargetRewardDefaultsOnWithFiftyPercentCap() {
        assertTrue(HabitEntity(name = "h", iconKey = "x", colorArgb = 0, anchorEpochDay = 0, createdAt = 0).overTargetReward)
        val h = habit(2, true)
        assertEquals(10, HabitProgress.checkInReward(h, ci(2, 10), 10)) // cap = 2*10/2 = 10
        assertEquals(0, HabitProgress.checkInReward(h, ci(2, 10) + CheckInEntity(3, 1, 0, 3, null, null, 10), 10))
    }

    @Test fun overTargetRewardOffEarnsNothingBeyondTarget() {
        val h = habit(2, false)
        assertEquals(10, HabitProgress.checkInReward(h, emptyList(), 10))
        assertEquals(10, HabitProgress.checkInReward(h, ci(1, 10), 10))
        assertEquals(0, HabitProgress.checkInReward(h, ci(2, 10), 10))
        assertEquals(0, HabitProgress.checkInReward(h, ci(5, 10), 10))
    }


    /** The streak nudge reads elapsed time; a wall/elapsed mix would keep it negative forever. */
    @Test
    fun streakCrossesEveryTwentyElapsedMinutes() {
        val step = 20 * 60_000L
        assertNull(OverlayMath.crossedStreak(null, step + 1))
        assertNull(OverlayMath.crossedStreak(step - 1, step - 1))
        assertEquals(20, OverlayMath.crossedStreak(step - 1, step + 1))
        assertEquals(40, OverlayMath.crossedStreak(step + 1, 2 * step + 1))
        assertNull(OverlayMath.crossedStreak(step + 1, step + 100))
    }
}
