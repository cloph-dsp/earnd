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
import java.time.LocalDateTime

/**
 * The reserve: minutes that would expire are kept at 1 in 3, capped by the last week's earnings,
 * and drain to nothing by Sunday. It is a return on a good week, not a gift.
 */
class ReserveTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0)) // a Wednesday

    private fun env(): Pair<TimeBank, SettingsRepository> {
        val dao = FakeSettingDao().apply {
            rows.value = mapOf(
                "s.wakeStartDay" to WakeDay.key(clock, clock.now()).toString(),
                // The phone runs the 12h window; the default 24h would outlast every test below.
                "s.rollingExpiryHours" to "12",
            )
        }
        val settings = SettingsRepository(dao, clock)
        return TimeBank(FakeLedgerDao(), FakeSessionDao(), settings, clock, ChangeBus()) to settings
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
}
