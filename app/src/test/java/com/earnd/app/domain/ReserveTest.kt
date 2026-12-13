package com.earnd.app.domain

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The reserve: minutes that would expire are kept at 1 in 3, capped by the last week's earnings,
 * and drain to nothing by the last day of the user's week. It is a return on a good week, not a gift.
 */
class ReserveTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0)) // a Wednesday

    private fun env(weekStartsOn: DayOfWeek = DayOfWeek.MONDAY): Triple<TimeBank, SettingsRepository, FakeLedgerDao> {
        val dao = FakeSettingDao().apply {
            rows.value = mapOf(
                "s.wakeStartDay" to WakeDay.key(clock, clock.now()).toString(),
                // The phone runs the 12h window; the default 24h would outlast every test below.
                "s.rollingExpiryHours" to "12",
                "s.weekStartsOn" to weekStartsOn.name,
            )
        }
        val settings = SettingsRepository(dao, clock)
        val ledger = FakeLedgerDao()
        return Triple(TimeBank(ledger, FakeSessionDao(), settings, clock, ChangeBus()), settings, ledger)
    }

    private suspend fun TimeBank.earn(m: Int, src: Long) = earn(m, LedgerKind.EARN_HABIT, OwnerKind.HABIT, src)

    @Test fun wastedMinutesAreKeptAtOneInThree() = runTest {
        val (bank, _) = env()
        bank.earn(30, 1)
        clock.advanceMin(13 * 60) // past the 12h window
        val b = bank.balance()
        // The 30 that expired left 10 behind: a third is kept, the rest is gone.
        assertEquals(10, b.minutes)
        assertEquals(10, b.reserve)
    }

    @Test fun thePurseNeverExceedsItsCap() = runTest {
        val (bank, _) = env()
        bank.earn(60, 1)
        clock.advanceMin(13 * 60)
        // 60 wasted would keep 20; the cap is 15.
        assertEquals(15, bank.balance().reserve)
    }

    @Test fun aThinWeekPaysAThinPurse() = runTest {
        val (bank, _) = env()
        bank.earn(12, 1)
        clock.advanceMin(13 * 60)
        // A third of the week's 12 minutes, not the full cap: the purse is earned, not granted.
        assertEquals(4, bank.balance().reserve)
    }

    @Test fun thePurseDrainsToNothingBySunday() = runTest {
        val (bank, _) = env() // Wednesday
        bank.earn(60, 1)
        clock.advanceMin(13 * 60)
        assertEquals(15, bank.balance().reserve)
        val left = mutableListOf<Int>()
        repeat(7) {
            clock.advanceMin(24 * 60)
            left += bank.balance().reserve
        }
        // A quarter off on Thursday, then a third off the rest, doubling as the week ends.
        assertEquals(listOf(11, 7, 3, 0, 0, 0, 0), left)
    }

    @Test fun thePurseIsSpentAfterEverythingElse() = runTest {
        val (bank, _) = env()
        bank.earn(60, 1)
        clock.advanceMin(13 * 60)
        assertEquals(15, bank.balance().reserve)
        bank.earn(10, 2)
        assertEquals(10, bank.balance().minutes - bank.balance().reserve)
        assertTrue(bank.open(10) is SpendResult.Started)
        val b = bank.balance()
        // The fresh minutes paid; the reserve was not touched.
        assertEquals(15, b.reserve)
        assertEquals(15, b.minutes)
    }

    @Test fun aPassWithAnEmptyBankDrawsOnThePurse() = runTest {
        val (bank, _) = env()
        bank.earn(30, 1)
        clock.advanceMin(13 * 60)
        assertEquals(10, bank.balance().reserve)
        assertTrue(bank.open(5) is SpendResult.Started)
        assertEquals(5, bank.balance().reserve)
        assertEquals(5, bank.balance().minutes)
    }

    @Test fun otherPeriodsHaveNoPurse() = runTest {
        val (bank, settings) = env()
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        bank.earn(30, 1)
        clock.advanceMin(13 * 60)
        assertEquals(0, bank.balance().reserve)
    }

    @Test fun daysLeftInWeekCountsToday() {
        val monday = LocalDate.of(2026, 3, 2)
        val saturday = LocalDate.of(2026, 3, 7)
        val sunday = LocalDate.of(2026, 3, 8)
        // Plan examples: MONDAY week Monday 7, Sunday 1; SUNDAY week Sunday 7, Saturday 1.
        assertEquals(7, Periods.daysLeftInWeek(monday, DayOfWeek.MONDAY))
        assertEquals(1, Periods.daysLeftInWeek(sunday, DayOfWeek.MONDAY))
        assertEquals(7, Periods.daysLeftInWeek(sunday, DayOfWeek.SUNDAY))
        assertEquals(1, Periods.daysLeftInWeek(saturday, DayOfWeek.SUNDAY))
        // ...and the one place the two weeks disagree.
        assertEquals(2, Periods.daysLeftInWeek(saturday, DayOfWeek.MONDAY))
    }

    @Test fun thePurseEmptiesOnTheLastDayOfTheUsersWeek() = runTest {
        val (bank, _) = env(DayOfWeek.MONDAY) // Wednesday
        bank.earn(18, 1)
        clock.advanceMin(13 * 60)
        assertEquals(6, bank.balance().reserve) // expiry fills the bag
        clock.set(LocalDateTime.of(2026, 3, 8, 9, 0)) // Sunday 09:00: the last day of a Monday week
        // One day left: the whole bag goes.
        assertEquals(0, bank.balance().reserve)
    }

    @Test fun aSundayWeekBagEmptiesOnTheAbsentSaturday() = runTest {
        val (bank, _) = env(DayOfWeek.SUNDAY) // Wednesday
        bank.earn(18, 1)
        clock.advanceMin(13 * 60)
        assertEquals(6, bank.balance().reserve)
        clock.set(LocalDateTime.of(2026, 3, 8, 9, 0)) // Sunday 09:00: the first day of a Sunday week
        // F4: the missed Saturday was the old week's last day (1 day left), so the bag emptied
        // then even though nobody opened the app that day.
        assertEquals(0, bank.balance().reserve)
    }

    @Test fun thePurseKeepsItsShareWhenTheWeekHasMoreDaysLeft() = runTest {
        val (bank, _) = env(DayOfWeek.MONDAY) // Wednesday
        bank.earn(18, 1)
        clock.advanceMin(13 * 60)
        assertEquals(6, bank.balance().reserve)
        clock.set(LocalDateTime.of(2026, 3, 7, 9, 0)) // Saturday 09:00: two days left
        // F4: Thursday (ceil(6/4)=2), Friday (ceil(4/3)=2) and Saturday (ceil(2/2)=1) all drain.
        assertEquals(1, bank.balance().reserve)
    }

    @Test fun reversingAnEarnEmptiesThePurse() = runTest {
        val (bank, _, ledger) = env()
        bank.earn(30, 1)
        clock.advanceMin(13 * 60)
        assertEquals(10, bank.balance().reserve) // a third of the week kept
        // The check-in is taken back: the purse was sized by gross earnings, so it must not survive.
        assertEquals(0, bank.reverse(OwnerKind.HABIT, 1))
        val b = bank.balance()
        assertEquals(0, b.reserve)
        assertEquals(0, b.minutes)
        assertEquals(0, ledger.rows.value.filter { it.kind == LedgerKind.RESERVE }.sumOf { it.remaining })
    }

    @Test fun undoOfExpiredEarnClawsBagShareImmediatelyMultiEarn() = runTest {
        val (bank, _) = env()
        bank.earn(30, 1) // A
        clock.advanceMin(13 * 60) // past A's 12h expiry
        bank.earn(30, 2) // B, live
        assertEquals(10, bank.balance().reserve) // A's third
        assertEquals(0, bank.reverse(OwnerKind.HABIT, 1))
        val b = bank.balance()
        assertEquals(0, b.reserve)
        assertEquals(30, b.minutes)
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
        assertEquals(0, ledger.rows.value.count { it.kind == LedgerKind.RESERVE })
        assertEquals(futureWatermark.toString(), settings.rawGet("bank.bagSwept"))
        clock.advanceMin(23 * 60) // still short of the watermark: the purse stays stalled
        assertEquals(0, bank.balance().reserve)
        assertEquals(futureWatermark.toString(), settings.rawGet("bank.bagSwept"))
        clock.advanceMin(2 * 60) // wall time has passed the watermark: new expiries sweep again
        bank.earn(30, 2)
        clock.advanceMin(13 * 60)
        assertEquals(10, bank.balance().reserve)
        assertEquals(1, ledger.rows.value.count { it.kind == LedgerKind.RESERVE })
        assertEquals(clock.now().toString(), settings.rawGet("bank.bagSwept"))
    }

    @Test fun eachExpiryFillsThePurseExactlyOnce() = runTest {
        val (bank, _, ledger) = env()
        bank.earn(30, 1)
        clock.advanceMin(13 * 60)
        assertEquals(10, bank.balance().reserve)
        bank.earn(30, 2)
        clock.advanceMin(13 * 60)
        bank.balance()
        assertEquals(2, ledger.rows.value.count { it.kind == LedgerKind.RESERVE })
        // A third read with nothing newly expired must not add a row.
        bank.balance()
        assertEquals(2, ledger.rows.value.count { it.kind == LedgerKind.RESERVE })
    }
}
