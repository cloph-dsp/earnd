package com.earnd.app.blocking

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.domain.ChangeBus
import com.earnd.app.domain.TimeBank
import com.earnd.app.domain.UnlockCap
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** The lock screen offers only minutes the bank can actually spend: a purse locked until the day begins is not a pass. */
class PassOfferTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 6, 0)) // a Wednesday, before the 08:00 day start
    private val DAY = 24 * 60 * 60 * 1000L

    /** A phone before its day begins: wake gate on, nothing earned today, a week's earnings sizing one purse lot of 10. */
    private suspend fun env(): TimeBank {
        val settings = SettingsRepository(FakeSettingDao().apply {
            rows.value = mapOf("s.wakeGate" to "1", "s.rollingExpiryHours" to "12")
        }, clock)
        val ledger = FakeLedgerDao()
        // Yesterday's earnings only size the purse (a fifth); they are not earned today.
        ledger.insert(LedgerEntryEntity(at = clock.now() - DAY, kind = LedgerKind.EARN_HABIT, minutes = 50,
            periodKey = 0, expiresAt = clock.now() - 1, remaining = 0))
        ledger.insert(LedgerEntryEntity(at = clock.now() - DAY, kind = LedgerKind.RESERVE, minutes = 10,
            periodKey = 0, remaining = 10))
        return TimeBank(ledger, FakeSessionDao(), settings, clock, ChangeBus())
    }

    @Test fun aLockedPurseOffersNoPassBeforeTheDayBegins() = runTest {
        val b = env().balance()
        assertEquals(10, b.minutes) // the saved minutes stay visible
        assertEquals(10, b.reserve)
        assertEquals(0, b.spendable)
        val available = PassOffer.available(b.spendable, b.credit)
        assertEquals(0, available)
        assertTrue(UnlockCap.choices(LockedViewModel.SESSION_CHOICES, available, null).isEmpty())
    }

    @Test fun onceTheDayStartTimePassesThePurseIsSpendable() = runTest {
        val bank = env()
        clock.set(LocalDateTime.of(2026, 3, 4, 8, 1))
        val b = bank.balance()
        assertEquals(10, b.minutes)
        assertEquals(10, b.spendable)
        assertEquals(10, PassOffer.available(b.spendable, b.credit))
    }

    @Test fun earningTodayUnlocksThePurse() = runTest {
        val bank = env()
        bank.earn(5, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 7)
        val b = bank.balance()
        assertEquals(15, b.minutes)
        assertEquals(15, b.spendable)
    }
}
