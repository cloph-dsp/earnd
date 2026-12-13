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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class CreditTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))

    private fun env(): Pair<TimeBank, SettingsRepository> = ledgerEnv().let { it.first to it.second }

    private fun ledgerEnv(): Triple<TimeBank, SettingsRepository, FakeLedgerDao> {
        val ledger = FakeLedgerDao()
        // A normal day: the gate has been answered, so the credit line is open.
        val dao = FakeSettingDao().apply {
            // Borrowing is on by default at 15; these tests are about the credit line, so they pin it.
            rows.value = mapOf(
                "s.wakeStartDay" to WakeDay.key(clock, clock.now()).toString(),
                "s.borrowCapMin" to "15",
            )
        }
        val settings = SettingsRepository(dao, clock)
        return Triple(TimeBank(ledger, FakeSessionDao(), settings, clock, ChangeBus()), settings, ledger)
    }

    private fun unstartedEnv(): Pair<TimeBank, SettingsRepository> {
        // Same opt-in, without the wake answer: the credit must still be refused before the day starts.
        val settings = SettingsRepository(FakeSettingDao().apply {
            // The gate must be ON for this to be an unstarted day: without the row an empty document
            // decodes wakeGate=false, and the test would prove nothing.
            rows.value = mapOf("s.borrowCapMin" to "15", "s.wakeGate" to "true")
        }, clock)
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

    @Test fun aChipSizedSpendNeverBorrows() = kotlinx.coroutines.runBlocking {
        val (bank, _, ledger) = ledgerEnv()
        bank.earn(5, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(5) is SpendResult.Started)
        assertEquals(0, bank.balance().debt)
        assertEquals(0, bank.balance().minutes)
        // The chips are sized by the bank alone: a pass it pays for in full leaves no liability row.
        assertTrue(ledger.rows.value.none { it.kind == LedgerKind.BORROW })
    }

    @Test fun aCappedPassBorrowsOnlyTheShortfall() = kotlinx.coroutines.runBlocking {
        val (bank, _, ledger) = ledgerEnv()
        bank.earn(5, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(15) is SpendResult.Started)
        assertEquals(15L, bank.sessionMinutes())
        assertEquals(10, bank.balance().debt)
        assertEquals(listOf(-10), ledger.rows.value.filter { it.kind == LedgerKind.BORROW }.map { it.minutes })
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

    @Test fun aMistapReturnsTheBorrowedMinutesButCostsOne() = kotlinx.coroutines.runBlocking {
        val (bank, _) = env()
        bank.open(10)
        bank.endSession()
        // A started pass costs at least its first minute, so 9 of the 10 borrowed minutes come back.
        assertEquals(1, bank.balance().debt)
        assertEquals(14, bank.balance().credit)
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
        clock.advanceMin(16) // the pass expires with nothing refunded, so the debt is all that is left
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        assertEquals(0, bank.balance().credit)
        assertTrue(bank.open(5) is SpendResult.Refused)
        // Daily earnings bank normally; debt collects from carry at either flip, but carry is 0 on
        // exit here, so it waits dormant until rolling re-entry collects it from the carry first.
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertEquals(10, bank.balance().minutes)
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING) }
        assertEquals(0, bank.balance().minutes)
        assertEquals(5, bank.balance().debt)
        assertEquals(10, bank.balance().credit)
    }

    @Test fun aCarriedRemainderPaysTheDebtAndBanksTheRest() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = env()
        bank.open(15)
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertEquals(30, bank.balance().minutes)
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING) }
        // The running pass still owes its 15 when it ends, so the carry banks untouched for now.
        assertEquals(30, bank.balance().minutes)
        assertEquals(15, bank.balance().debt)
        clock.advanceMin(1)
        bank.endSession()
        assertEquals(30, bank.balance().minutes)
        assertEquals(1, bank.balance().debt)
        assertEquals(14, bank.balance().credit)
    }

    @Test fun aPassStartedOutsideRollingKeepsItsRefundOnReturn() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = env()
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        bank.open(10)
        clock.advanceMin(1)
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING) }
        clock.advanceMin(1)
        bank.endSession()
        // 2 of the 10 spent minutes were used; the other 8 return as a fresh rolling lot.
        assertEquals(28, bank.balance().minutes)
    }

    @Test fun aNegativeCarryDoesNotGrowTheDebt() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = env()
        bank.open(15)
        clock.advanceMin(16) // the pass expires: no refund, the debt stays
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        bank.open(10) // spends the daily 10
        bank.reverse(OwnerKind.HABIT, 1) // leaves the day at -10
        assertEquals(15, bank.balance().debt)
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING) }
        assertEquals(0, bank.balance().minutes)
        assertEquals(15, bank.balance().debt) // a negative carry cannot add to the debt
        assertEquals(0, bank.balance().credit)
    }

    @Test fun exitSettlesDebtFromCarryWhenBothCoexist() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = env()
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        // Restore-crafted state: rolling earnings normally offset debt first, so carry>0 with debt>0
        // is unreachable via the API; a restored ledger can still hold it.
        settings.rawPut("bank.debt", "15")
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        assertEquals(0, bank.balance().debt)
        assertEquals(15, bank.balance().minutes)
    }

    @Test fun exitSettleLeavesRunningPassAlone() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = env()
        bank.earn(60, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        bank.open(10) // fully banked, borrowed 0, pass running
        settings.rawPut("bank.debt", "15")
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        // Carry 50 at the flip collects the 15; the running pass (pending 0) is untouched.
        assertEquals(0, bank.balance().debt)
        assertEquals(35, bank.balance().minutes)
        clock.advanceMin(1)
        bank.endSession()
        // 1 minute used, 9 unused refund into DAILY as before.
        assertEquals(44, bank.balance().minutes)
    }

    @Test fun exitSettleSparesTheRunningPassBorrowedShare() = kotlinx.coroutines.runBlocking {
        val (bank, settings, ledger) = ledgerEnv()
        val lot = bank.earn(50, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(60) is SpendResult.Started) // 50 banked + 10 credit: the pass borrows 10
        // Restore-crafted state: the spent lot back at 50, the debt raised to 15 above the pass's own 10.
        ledger.setRemaining(lot, 50)
        settings.rawPut("bank.debt", "25")
        assertEquals(50, bank.balance().minutes)
        assertEquals(25, bank.balance().debt)
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        // pay = min(carry 50, owed 25 - pending 10) = 15: the running pass's own borrowed share is spared.
        assertEquals(10, bank.balance().debt)
        assertEquals(35, bank.balance().minutes)
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING) }
        // Re-entry sees the same 10 pending against a 35 carry, so it collects nothing twice.
        assertEquals(10, bank.balance().debt)
        assertEquals(35, bank.balance().minutes)
    }

    @Test fun borrowExpireFlipSpendZeroReenterCollectsNothing() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = env()
        bank.open(15)
        clock.advanceMin(16) // pass expires unpaid; carry is 0 at the exit flip, so nothing collects
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(30) is SpendResult.Started)
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING) }
        // Canonical residual (D1): the principal is still dormant debt, not collected from DAILY spend.
        assertEquals(15, bank.balance().debt)
        assertEquals(0, bank.balance().minutes)
    }

    @Test fun dormancyIsVisibleOutsideRolling() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = env()
        bank.open(15)
        clock.advanceMin(16)
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        assertEquals(15, bank.balance().debt)
        assertEquals(0, bank.balance().credit)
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

    @Test fun borrowingWaitsForTheDayToStart() = kotlinx.coroutines.runBlocking {
        val (bank, settings) = unstartedEnv()
        assertEquals(0, bank.balance().credit)
        val refused = bank.open(10)
        assertTrue(refused is SpendResult.Refused && refused.reason == RefuseReason.WAKE_GATE)
        assertNull(bank.activeSession(clock.now()))
        // Starting the day opens the line without touching the cap.
        settings.update { WakeDay.start(it, clock) }
        assertEquals(15, bank.balance().credit)
        assertTrue(bank.open(10) is SpendResult.Started)
        assertEquals(10, bank.balance().debt)
    }

    @Test fun bankedMinutesStillSpendBeforeTheDayStarts() = kotlinx.coroutines.runBlocking {
        val (bank, _) = unstartedEnv()
        bank.earn(9, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(9) is SpendResult.Started)
        assertEquals(0, bank.balance().debt)
    }

    @Test fun undoingMinutesThatWereAlreadySpentReturnsThemAsDebt() = kotlinx.coroutines.runBlocking {
        val (bank, _) = env()
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(10) is SpendResult.Started)
        clock.advanceMin(10)
        bank.endSession() // the pass used every minute, so nothing is refunded
        assertEquals(10, bank.reverse(OwnerKind.HABIT, 1))
        assertEquals(10, bank.balance().debt)
    }
}
