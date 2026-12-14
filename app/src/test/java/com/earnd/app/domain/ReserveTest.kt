package com.earnd.app.domain

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.SettingDao
import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.SettingEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The reserve: minutes that would expire are kept at 1 in 5, capped by the last week's earnings, and
 * live seven days from the moment they are kept. It is a return on a good week, not a gift — and a
 * premium mint (a comeback, the day's lump, an overflow) never feeds it.
 */
class ReserveTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0)) // a Wednesday

    private fun env(): Triple<TimeBank, SettingsRepository, FakeLedgerDao> {
        val dao = FakeSettingDao().apply {
            rows.value = mapOf(
                "s.wakeStartDay" to WakeDay.key(clock, clock.now()).toString(),
                // The phone runs the 12h window; the default 24h would outlast every test below.
                "s.rollingExpiryHours" to "12",
            )
        }
        val settings = SettingsRepository(dao, clock)
        val ledger = FakeLedgerDao()
        return Triple(TimeBank(ledger, FakeSessionDao(), settings, clock, ChangeBus()), settings, ledger)
    }

    private suspend fun TimeBank.earn(m: Int, src: Long, premium: Boolean = false) =
        earn(m, LedgerKind.EARN_HABIT, OwnerKind.HABIT, src, premium)

    private suspend fun reserveRows(ledger: FakeLedgerDao) =
        ledger.rows.value.filter { it.kind == LedgerKind.RESERVE }

    /** Records every setting key written, so a read can be proven write-free. */
    private class RecordingSettingDao(private val inner: FakeSettingDao) : SettingDao {
        val puts = mutableListOf<String>()
        override fun observeByPrefix(prefix: String) = inner.observeByPrefix(prefix)
        override suspend fun byPrefix(prefix: String) = inner.byPrefix(prefix)
        override suspend fun get(key: String) = inner.get(key)
        override suspend fun put(s: SettingEntity) { puts += s.key; inner.put(s) }
        override suspend fun insertIfAbsent(s: SettingEntity) = inner.insertIfAbsent(s)
        override suspend fun delete(key: String) = inner.delete(key)
    }

    @Test fun wastedMinutesAreKeptAtOneInFive() = runTest {
        val (bank, _) = env()
        bank.earn(30, 1)
        clock.advanceMin(13 * 60) // past the 12h window
        val b = bank.balance()
        // The 30 that expired left 6 behind: a fifth is kept, the rest is gone.
        assertEquals(6, b.minutes)
        assertEquals(6, b.reserve)
    }

    @Test fun thePurseNeverExceedsItsCap() = runTest {
        val (bank, _) = env()
        bank.earn(60, 1)
        clock.advanceMin(13 * 60)
        // 60 wasted keeps 12; a fifth of the week's earnings is the binding cap, under the 20 limit.
        assertEquals(12, bank.balance().reserve)
    }

    @Test fun aThinWeekPaysAThinPurse() = runTest {
        val (bank, _) = env()
        bank.earn(12, 1)
        clock.advanceMin(13 * 60)
        // A fifth of the week's 12 minutes, not the full cap: the purse is earned, not granted.
        assertEquals(2, bank.balance().reserve)
    }

    @Test fun aReserveLotLivesSevenDaysAndThenIsGone() = runTest {
        val (bank, _, ledger) = env()
        bank.earn(30, 1)
        clock.advanceMin(13 * 60) // Wed 23:00: the purse is kept
        assertEquals(6, bank.balance().reserve)
        val kept = reserveRows(ledger).single()
        assertEquals(clock.now() + 7 * 24 * 60 * 60_000L, kept.expiresAt)
        clock.advanceMin(2 * 24 * 60) // two days on: still kept, well short of the week
        assertEquals(6, bank.balance().reserve)
        clock.advanceMin(5 * 24 * 60 + 1) // exactly seven days after it was kept: gone
        assertEquals(0, bank.balance().reserve)
        assertEquals(0, bank.balance().minutes)
        assertEquals(1, reserveRows(ledger).size) // a reserve never salvages itself
    }

    @Test fun thePurseIsSpentAfterEverythingElse() = runTest {
        val (bank, _) = env()
        bank.earn(60, 1)
        clock.advanceMin(13 * 60)
        assertEquals(12, bank.balance().reserve)
        bank.earn(10, 2)
        assertEquals(10, bank.balance().minutes - bank.balance().reserve)
        assertTrue(bank.open(10) is SpendResult.Started)
        val b = bank.balance()
        // The fresh minutes paid; the reserve was not touched.
        assertEquals(12, b.reserve)
        assertEquals(12, b.minutes)
    }

    @Test fun aPassWithAnEmptyBankDrawsOnThePurse() = runTest {
        val (bank, _) = env()
        bank.earn(30, 1)
        clock.advanceMin(13 * 60)
        assertEquals(6, bank.balance().reserve)
        assertTrue(bank.open(5) is SpendResult.Started)
        assertEquals(1, bank.balance().reserve)
        assertEquals(1, bank.balance().minutes)
    }

    @Test fun everyResetModeKeepsAPurse() = runTest {
        val (bank, settings) = env()
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        bank.earn(30, 1)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 5)) // the lot died at midnight
        assertEquals(6, bank.balance().reserve)
        settings.update { it.copy(resetPeriod = ResetPeriod.WEEKLY) }
        // The flip carries it as one lot, which loses its reserve identity (accepted: the carry
        // conflates where the minutes came from); the minutes themselves survive.
        assertEquals(6, bank.balance().minutes)
    }

    @Test fun aComebackNeverFillsThePurse() = runTest {
        val (bank, _) = env()
        bank.earn(10, LedgerKind.COMEBACK, OwnerKind.HABIT, 1, premium = true)
        clock.advanceMin(7 * 60) // past the 6h premium window
        assertEquals(0, bank.balance().reserve)
        assertEquals(0, bank.balance().minutes)
    }

    @Test fun theDayLumpNeverFillsThePurse() = runTest {
        // The lump dies at midnight, the same instant a base lot does: only its kind keeps it out.
        val (bank, _) = env()
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 0))
        bank.earn(ALL_DONE_BONUS_MIN, LedgerKind.EARN_BONUS, OwnerKind.HABIT,
            TimeBank.PERIOD_CARRY_SOURCE_ID * 5, premium = true)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 5))
        assertEquals(0, bank.balance().reserve)
        assertEquals(0, bank.balance().minutes)
    }

    @Test fun overflowNeverFillsThePurse() = runTest {
        val (bank, _, ledger) = env()
        bank.earn(5, 1) // the target
        bank.earn(3, LedgerKind.EARN_BONUS, OwnerKind.HABIT, 1, premium = true) // the overflow
        clock.advanceMin(7 * 60) // the overflow is gone, the base lives until midnight
        assertEquals(5, bank.balance().minutes)
        assertEquals(0, bank.balance().reserve)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 5)) // the base died too: its fifth is kept (5/5 = 1)
        assertEquals(1, bank.balance().reserve)
        assertTrue(reserveRows(ledger).isNotEmpty())
    }

    @Test fun sixHourBaseLotInDaylightSalvages() = runTest {
        // The stamp no longer tells a base lot from a bonus: with a 6h window a base lot earned in
        // daylight dies at 16:00, exactly when an overflow would. Its kind says it was work.
        val (bank, settings) = env()
        settings.update { it.copy(rollingExpiryHours = 6) }
        bank.earn(30, 1)
        clock.advanceMin(7 * 60) // 17:00: the lot died at 16:00
        assertEquals(6, bank.balance().reserve)
        assertEquals(6, bank.balance().minutes)
    }

    @Test fun eveningBonusStaysOutOfThePurse() = runTest {
        // A bonus is out of the purse by kind, not by its stamp: earned at 23:00 it dies at midnight,
        // the instant a base lot does, and must still keep nothing of its own.
        val (bank, _) = env()
        bank.earn(100, 1) // a day lot at 10:00: what is left at 22:00 keeps its fifth
        clock.set(LocalDateTime.of(2026, 3, 4, 21, 0))
        assertEquals(90, bank.debitMetered(90)) // most of it is used, so little is left to waste
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 0))
        assertEquals(2, bank.balance().reserve) // a fifth of the 10 that was left, and the week has room
        bank.earn(30, LedgerKind.EARN_BONUS, OwnerKind.HABIT, 1, premium = true)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 5))
        assertEquals(2, bank.balance().reserve) // the purse did not grow
    }

    @Test fun thePurseIsTrimmedToTheCapWhenTheSettingShrinks() = runTest {
        val (bank, settings) = env()
        bank.earn(60, 1)
        clock.advanceMin(13 * 60)
        assertEquals(12, bank.balance().reserve)
        settings.update { it.copy(reserveMax = 5) }
        assertEquals(5, bank.balance().reserve)
        assertEquals(5, bank.balance().minutes)
    }

    @Test fun reversingAnEarnEmptiesThePurse() = runTest {
        val (bank, _, ledger) = env()
        bank.earn(30, 1)
        clock.advanceMin(13 * 60)
        assertEquals(6, bank.balance().reserve) // a fifth of the week kept
        // The check-in is taken back: the purse was sized by gross earnings, so it must not survive.
        assertEquals(0, bank.reverse(OwnerKind.HABIT, 1))
        val b = bank.balance()
        assertEquals(0, b.reserve)
        assertEquals(0, b.minutes)
        assertEquals(0, reserveRows(ledger).sumOf { it.remaining })
    }

    @Test fun undoOfExpiredEarnClawsBagShareImmediatelyMultiEarn() = runTest {
        val (bank, _) = env()
        bank.earn(30, 1) // A
        clock.advanceMin(13 * 60) // past A's 12h expiry
        bank.earn(30, 2) // B, live
        assertEquals(6, bank.balance().reserve) // A's fifth
        assertEquals(0, bank.reverse(OwnerKind.HABIT, 1))
        val b = bank.balance()
        assertEquals(0, b.reserve)
        assertEquals(30, b.minutes)
    }

    @Test fun undoingAPremiumEarnClawsNothingFromThePurse() = runTest {
        val (bank, _) = env()
        bank.earn(30, LedgerKind.EARN_BONUS, OwnerKind.HABIT, 1, premium = true)
        clock.advanceMin(7 * 60) // the premium lot died and fed the purse nothing
        assertEquals(0, bank.balance().reserve)
        assertEquals(0, bank.reverse(OwnerKind.HABIT, 1))
        assertEquals(0, bank.balance().reserve)
        assertEquals(0, bank.balance().minutes)
    }

    @Test fun undoingAnOldEarnLeavesNoNegativeCapacity() = runTest {
        val (bank, _, _) = env()
        clock.set(LocalDateTime.of(2026, 2, 24, 10, 0)) // eight days back: outside the 7-day window
        bank.earn(30, 1)
        clock.set(LocalDateTime.of(2026, 3, 4, 10, 0))
        bank.balance()
        // The undo lands in the window while the earn it reverses does not: the net week is negative.
        assertEquals(0, bank.reverse(OwnerKind.HABIT, 1))
        val b = bank.balance()
        assertEquals(0, b.reserve) // capped at zero, never a negative purse
        assertEquals(0, b.minutes)
    }

    @Test fun aFutureWatermarkStallsThePurseAndIsNeverReset() = runTest {
        val (bank, settings, ledger) = env()
        bank.earn(30, 1)
        clock.advanceMin(13 * 60)
        // A restore (or a clock set back) carries a watermark past every expiry.
        val futureWatermark = clock.now() + 86_400_000L
        settings.rawPut("bank.bagSwept", futureWatermark.toString())
        // D11a: the watermark is NOT reset. expiredBetween stays empty while now < after,
        // so nothing is re-swept and nothing is credited until wall time catches up.
        assertEquals(0, bank.balance().reserve)
        assertEquals(0, reserveRows(ledger).size)
        assertEquals(futureWatermark.toString(), settings.rawGet("bank.bagSwept"))
        clock.advanceMin(23 * 60) // still short of the watermark: the purse stays stalled
        assertEquals(0, bank.balance().reserve)
        assertEquals(futureWatermark.toString(), settings.rawGet("bank.bagSwept"))
        clock.advanceMin(2 * 60) // wall time has passed the watermark: new expiries sweep again
        bank.earn(30, 2)
        clock.advanceMin(13 * 60)
        assertEquals(6, bank.balance().reserve)
        assertEquals(1, reserveRows(ledger).size)
        assertEquals(clock.now().toString(), settings.rawGet("bank.bagSwept"))
    }

    @Test fun eachExpiryFillsThePurseExactlyOnce() = runTest {
        val (bank, _, ledger) = env()
        bank.earn(30, 1)
        clock.advanceMin(13 * 60)
        assertEquals(6, bank.balance().reserve)
        bank.earn(30, 2)
        clock.advanceMin(13 * 60)
        bank.balance()
        assertEquals(2, reserveRows(ledger).size)
        // A further read with nothing newly expired must not add a row.
        bank.balance()
        assertEquals(2, reserveRows(ledger).size)
    }

    @Test fun fetchIsCapped_CarryRetained() = runTest {
        // L3: a sweep capped by a full purse must keep the unspent carry instead of rounding it away.
        // The next sweep with room in the purse pays from that carry.
        val (bank, _) = env()
        bank.earn(60, 1)
        clock.advanceMin(13 * 60) // Wed 23:00: 60 wasted keeps 12 (the week's fifth)
        assertEquals(12, bank.balance().reserve)
        bank.earn(40, 2)
        clock.advanceMin(13 * 60) // Thu 12:00: another 8 fills the purse to its cap of 20
        assertEquals(20, bank.balance().reserve)
        bank.earn(30, 3)
        clock.set(LocalDateTime.of(2026, 3, 6, 8, 30)) // Fri: the 30 died at midnight, the purse is full
        assertEquals(20, bank.balance().reserve)
        // Spend most of the purse: 5 left, and the cap has room again.
        assertTrue(bank.open(15) is SpendResult.Started)
        assertEquals(5, bank.balance().reserve)
        bank.earn(30, 4)
        clock.set(LocalDateTime.of(2026, 3, 7, 9, 0)) // Sat: that 30 died last evening
        // 30 fresh waste plus the 30 the capped sweep kept is 60: a fifth is 12, and 15 fits the cap.
        assertEquals(17, bank.balance().reserve)
    }

    @Test fun thePreviewMatchesTheSweepItAnnounces() = runTest {
        // The detail page's estimate must be the sweep's own arithmetic: same lots, same cap, same carry.
        val (bank, _) = env()
        bank.earn(60, 1) // dies at 22:00 (the 12h window)
        clock.set(LocalDateTime.of(2026, 3, 4, 21, 0))
        val before = bank.balance()
        val preview = bank.salvagePreview()
        assertEquals(12, preview.minutes)   // a fifth of the 60 that will waste
        assertEquals(12, preview.headroom)  // empty purse, cap 12
        assertEquals(12, preview.cap)
        assertEquals(0, before.reserve)
        clock.set(LocalDateTime.of(2026, 3, 4, 22, 30)) // the lot has just died
        val after = bank.balance()
        assertEquals(preview.minutes, after.reserve - before.reserve)
    }

    @Test fun aFullPursePreviewsNothingAndTheSweepAddsNothing() = runTest {
        val (bank, _) = env()
        bank.earn(100, 1)
        clock.set(LocalDateTime.of(2026, 3, 4, 22, 30)) // the 100 died at 22:00: 20 kept, the cap
        assertEquals(20, bank.balance().reserve)
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 0))
        bank.earn(30, 2) // dies at midnight
        val preview = bank.salvagePreview()
        assertEquals(0, preview.minutes) // the cap, not the arithmetic, refuses
        assertEquals(0, preview.headroom)
        val before = bank.balance().reserve
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 5))
        val after = bank.balance()
        assertEquals(preview.minutes, after.reserve - before)
        assertEquals(20, after.reserve)
    }

    @Test fun watermarkWrittenOnlyWhenSomethingExpired() = runTest {
        val dao = RecordingSettingDao(FakeSettingDao())
        val settings = SettingsRepository(dao, clock)
        val ledger = FakeLedgerDao()
        val bank = TimeBank(ledger, FakeSessionDao(), settings, clock, ChangeBus())
        bank.balance() // the one-off transition writes its own flag
        dao.puts.clear()
        bank.balance()
        clock.advanceMin(1) // the wall clock moves, as it does between reads on device
        bank.balance()
        clock.advanceMin(1)
        assertTrue("a quiet read must not write: ${dao.puts}", dao.puts.isEmpty())
        bank.earn(30, 1)
        dao.puts.clear()
        clock.advanceMin(14 * 60) // past the lot's midnight expiry
        bank.balance()
        assertEquals(1, dao.puts.count { it == "raw.bank.bagSwept" })
    }

    @Test fun aPremiumOnlyExpiryAdvancesTheWatermarkOnce() = runTest {
        // M3: a premium lot feeds nothing, but it still expired: without the watermark every read
        // re-scans it forever.
        val dao = RecordingSettingDao(FakeSettingDao())
        val settings = SettingsRepository(dao, clock)
        val ledger = FakeLedgerDao()
        val bank = TimeBank(ledger, FakeSessionDao(), settings, clock, ChangeBus())
        bank.balance() // the one-off transition writes its own flag
        bank.earn(10, LedgerKind.COMEBACK, OwnerKind.HABIT, 1, premium = true) // dies at 16:00
        dao.puts.clear()
        clock.advanceMin(7 * 60)
        bank.balance()
        assertEquals(0, bank.balance().reserve) // nothing salvageable
        assertEquals(1, dao.puts.count { it == "raw.bank.bagSwept" })
        assertEquals(clock.now().toString(), settings.rawGet("bank.bagSwept"))
        bank.balance() // quiet read: no second write
        assertEquals(1, dao.puts.count { it == "raw.bank.bagSwept" })
    }

    private class CountingTransactor(private val inner: Transactor = MutexTransactor()) : Transactor {
        var runs = 0
        override suspend fun <T> run(block: suspend () -> T): T = inner.run { runs++; block() }
    }

    @Test fun thePreviewReadsOneSnapshot() = runTest {
        // M6: the preview's several reads run in one transaction, so a sweep cannot interleave.
        val tx = CountingTransactor()
        val settings = SettingsRepository(FakeSettingDao(), clock)
        val bank = TimeBank(FakeLedgerDao(), FakeSessionDao(), settings, clock, ChangeBus(), tx)
        assertEquals(0, tx.runs)
        bank.salvagePreview()
        assertEquals(1, tx.runs)
    }

    @Test fun conversionPullsALegacyRollingLotBackToMidnightAndDatesTheReserve() = runTest {
        // A bank that was rolling at HEAD: a fourteen-day lot, and a reserve with no expiry at all.
        val (bank, settings, ledger) = env()
        ledger.insert(LedgerEntryEntity(at = clock.now(), kind = LedgerKind.EARN_HABIT, minutes = 40,
            sourceKind = OwnerKind.HABIT, sourceId = 1, periodKey = LocalDate.of(2026, 3, 4).toEpochDay(),
            expiresAt = clock.now() + 336 * TimeBank.HOUR, remaining = 40))
        ledger.insert(LedgerEntryEntity(at = clock.now(), kind = LedgerKind.RESERVE, minutes = 9,
            periodKey = 0, remaining = 9))
        val b = bank.balance()
        // Moving day keeps every minute, less the legacy 9 trimmed to the week's fifth (40/5 = 8).
        assertEquals(48, b.minutes)
        assertEquals(8, b.reserve)
        val rows = ledger.rows.value
        assertEquals(com.earnd.app.utc(LocalDateTime.of(2026, 3, 5, 0, 0)),
            rows.first { it.kind == LedgerKind.EARN_HABIT }.expiresAt)
        assertEquals(clock.now() + 7 * 24 * TimeBank.HOUR, rows.first { it.kind == LedgerKind.RESERVE }.expiresAt)
        assertEquals("1", settings.rawGet("bank.earnDayBound.v1"))
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 5))
        // The 40's fifth finds the purse already at the week's-fifth cap (8), so nothing is added.
        assertEquals(8, bank.balance().reserve)
    }

    @Test fun aCraftedNullDatedReserveStaysVisible() = runTest {
        // A restore from before the conversion may carry a reserve row with no expiry: it must stay
        // visible (and spendable) rather than vanish, until something stamps it.
        val (bank, settings, ledger) = env()
        settings.rawPut("bank.earnDayBound.v1", "1")
        bank.earn(30, 2) // the week's earning the purse is sized from
        ledger.insert(LedgerEntryEntity(at = clock.now(), kind = LedgerKind.RESERVE, minutes = 7,
            periodKey = 0, remaining = 7))
        // Trimmed to the week's fifth (30/5 = 6), but still visible rather than vanished.
        assertEquals(6, bank.balance().reserve)
        assertEquals(36, bank.balance().minutes)
    }
}
