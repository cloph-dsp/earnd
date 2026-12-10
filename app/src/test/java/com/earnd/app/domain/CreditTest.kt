package com.earnd.app.domain

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class CreditTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))

    private fun env(): Pair<TimeBank, SettingsRepository> {
        val settings = SettingsRepository(FakeSettingDao(), clock)
        return TimeBank(FakeLedgerDao(), FakeSessionDao(), settings, clock, ChangeBus()) to settings
    }

    private suspend fun TimeBank.sessionMinutes() =
        (activeSession(clock.now())!!.plannedEndAt - clock.now()) / 60_000

    @Test fun emptyBankBorrowsUpToTheCap() = kotlinx.coroutines.runBlocking {
        val (bank, _) = env()
        assertTrue(bank.open(10) is SpendResult.Started)
        assertEquals(0, bank.balance().minutes)
        assertEquals(10, bank.balance().debt)
        assertEquals(5, bank.balance().credit)
        assertEquals(10L, bank.sessionMinutes())
    }

    @Test fun earningsPayTheCreditBeforeAnythingBanks() = kotlinx.coroutines.runBlocking {
        val (bank, _) = env()
        bank.open(10)
        bank.earn(4, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertEquals(6, bank.balance().debt)
        assertEquals(0, bank.balance().minutes)
        bank.earn(6, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2)
        assertEquals(0, bank.balance().debt)
        assertEquals(0, bank.balance().minutes)
        bank.earn(2, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 3)
        assertEquals(2, bank.balance().minutes)
    }

    @Test fun aMistapReturnsTheBorrowedMinutes() = kotlinx.coroutines.runBlocking {
        val (bank, _) = env()
        bank.open(10)
        bank.endSession()
        assertEquals(0, bank.balance().debt)
        assertEquals(15, bank.balance().credit)
        assertEquals(0, bank.balance().minutes)
    }

    @Test fun noMoreCreditOnceTheCapIsOwed() = kotlinx.coroutines.runBlocking {
        val (bank, _) = env()
        bank.open(20) // capped by the credit line at 15
        clock.advanceMin(16)
        val again = bank.open(5)
        assertTrue(again is SpendResult.Refused && again.reason == RefuseReason.NOT_ENOUGH)
        assertEquals(15, bank.balance().debt)
    }

    @Test fun aPartialBankPaysFirst() = kotlinx.coroutines.runBlocking {
        val (bank, _) = env()
        bank.earn(5, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        bank.open(10)
        assertEquals(0, bank.balance().minutes)
        assertEquals(5, bank.balance().debt)
        assertEquals(10L, bank.sessionMinutes())
    }

    @Test fun noBorrowOutsideRolling() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = env()
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        val r = bank.open(5)
        assertTrue(r is SpendResult.Refused && r.reason == RefuseReason.NOT_ENOUGH)
        assertEquals(0, bank.balance().credit)
        // The same path still opens a pass the bank can pay for.
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(5) is SpendResult.Started)
        assertEquals(5, bank.balance().minutes)
        assertEquals(0, bank.balance().debt)
    }

    @Test fun endingAPartiallyBorrowedPassRefundsTheBankedPart() = kotlinx.coroutines.runBlocking {
        val (bank, _) = env()
        bank.earn(5, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        bank.open(10) // 5 banked + 5 credit
        clock.advanceMin(2)
        bank.endSession()
        assertEquals(3, bank.balance().minutes)
        assertEquals(0, bank.balance().debt)
        assertEquals(15, bank.balance().credit)
    }

    @Test fun leavingRollingCannotResetTheCreditLine() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = env()
        bank.open(15)
        assertEquals(15, bank.balance().debt)
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        assertEquals(0, bank.balance().credit)
        assertTrue(bank.open(5) is SpendResult.Refused)
        // Daily earnings bank normally; the debt waits for rolling, where it is paid from the carry first.
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertEquals(10, bank.balance().minutes)
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING) }
        assertEquals(0, bank.balance().minutes)
        assertEquals(5, bank.balance().debt)
        assertEquals(10, bank.balance().credit)
    }

    @Test fun hardModeRefusesWithoutEndingTheActivePass() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = env()
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        bank.open(10)
        settings.update { it.copy(hardMode = true) }
        val r = bank.open(5)
        assertTrue(r is SpendResult.Refused && r.reason == RefuseReason.HARD_MODE)
        assertTrue(bank.activeSession(clock.now()) != null)
    }
}
