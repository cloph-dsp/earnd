package com.earnd.app.domain

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.SessionReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class TimeBankTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0)) // Wednesday
    private val ledger = FakeLedgerDao()
    private val sessions = FakeSessionDao()
    private val settings = SettingsRepository(FakeSettingDao().apply { rows.value = mapOf("s.resetPeriod" to "DAILY") }, clock)
    private val bank = TimeBank(ledger, sessions, settings, clock, ChangeBus())

    @Test fun earnAndReverse() = runTest {
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 7)
        bank.earn(5, LedgerKind.EARN_TASK, OwnerKind.TASK, 1)
        assertEquals(15, bank.balance().minutes)
        bank.reverse(OwnerKind.HABIT, 7)
        assertEquals(5, bank.balance().minutes)
        bank.reverse(OwnerKind.HABIT, 7) // idempotent
        assertEquals(5, bank.balance().minutes)
    }

    @Test fun spendNeedsBalanceAndRefundsWhenEndedEarly() = runTest {
        bank.earn(20, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.spend(30) is SpendResult.Refused)
        val r = bank.spend(15)
        assertTrue(r is SpendResult.Started)
        assertEquals(5, bank.balance().minutes)
        clock.advanceMin(5)
        bank.endSession()
        assertEquals(15, bank.balance().minutes)
        assertNull(sessions.active())
    }

    @Test fun hardModeRefusesManualSpend() = runTest {
        settings.update { it.copy(hardMode = true) }
        bank.earn(20, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        val r = bank.spend(5)
        assertEquals(SpendResult.Refused(RefuseReason.HARD_MODE), r)
    }

    @Test fun dailyResetZeroesBalance() = runTest {
        bank.resetIfPeriodRolled()
        bank.earn(12, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 1))
        assertEquals(0, bank.balance().minutes)
        bank.resetIfPeriodRolled()
        assertEquals(LedgerKind.RESET, ledger.rows.value.last().kind)
        assertEquals(0, ledger.rows.value.sumOf { it.minutes })
    }

    @Test fun weeklyPeriodKeepsBalanceWithinWeek() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.WEEKLY) }
        bank.earn(12, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 8, 23, 0)) // Sunday
        assertEquals(12, bank.balance().minutes)
        clock.set(LocalDateTime.of(2026, 3, 9, 0, 5)) // Monday
        assertEquals(0, bank.balance().minutes)
    }

    @Test fun bedtimeGraceOncePerNight() = runTest {
        settings.update { it.copy(bedtimeEnabled = true, bedtimeStartMin = 22 * 60, bedtimeEndMin = 6 * 60) }
        assertEquals(SpendResult.Refused(RefuseReason.NOT_BEDTIME), bank.startBedtimeGrace())
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 0))
        val first = bank.startBedtimeGrace() as SpendResult.Started
        assertEquals(SessionReason.BEDTIME_GRACE, first.session.reason)
        clock.set(LocalDateTime.of(2026, 3, 5, 1, 0))
        assertEquals(SpendResult.Refused(RefuseReason.GRACE_USED), bank.startBedtimeGrace())
        clock.set(LocalDateTime.of(2026, 3, 5, 23, 0))
        assertTrue(bank.startBedtimeGrace() is SpendResult.Started)
    }

    @Test fun allDoneUnlockEndsAtTheCapFromTheCompletionInstant() = runTest {
        // Tapped at 10:00, completed at 09:30: 30 minutes left, not a fresh 60.
        val s = (bank.startAllDoneUnlock(com.earnd.app.utc(LocalDateTime.of(2026, 3, 4, 9, 30))) as SpendResult.Started).session
        assertEquals(com.earnd.app.utc(LocalDateTime.of(2026, 3, 4, 10, 30)), s.plannedEndAt)
    }

    @Test fun allDoneUnlockEndsExactlyAtWindowEndToTheSecond() = runTest {
        // Now is not minute-aligned: ceil(29m30s) from a re-read now would end at 10:30:30.
        clock.set(LocalDateTime.of(2026, 3, 4, 10, 0, 30))
        val since = com.earnd.app.utc(LocalDateTime.of(2026, 3, 4, 9, 30))
        val s = (bank.startAllDoneUnlock(since) as SpendResult.Started).session
        assertEquals(com.earnd.app.utc(LocalDateTime.of(2026, 3, 4, 10, 30)), s.plannedEndAt)
        assertEquals(minOf(com.earnd.app.utc(LocalDateTime.of(2026, 3, 5, 0, 0)), since + 60 * 60_000L), s.plannedEndAt)
    }

    @Test fun backwardJumpDoesNotRerollPeriod() = runTest {
        bank.resetIfPeriodRolled() // key = 2026-03-04
        bank.earn(12, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 1))
        bank.resetIfPeriodRolled() // RESET on 03-04, key = 03-05
        bank.earn(5, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 4, 12, 0)) // backward jump
        bank.resetIfPeriodRolled() // must not overwrite the newer key
        bank.earn(3, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1) // exile earn keys to the live period (clamped)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 5)) // forward past K again
        bank.resetIfPeriodRolled()
        assertEquals(8, bank.balance().minutes)
        assertEquals(1, ledger.rows.value.count { it.kind == LedgerKind.RESET })
    }

    @Test fun allDoneUnlockIsClippedAtMidnight() = runTest {
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 30))
        val s = (bank.startAllDoneUnlock(com.earnd.app.utc(LocalDateTime.of(2026, 3, 4, 23, 20))) as SpendResult.Started).session
        assertEquals(com.earnd.app.utc(LocalDateTime.of(2026, 3, 5, 0, 0)), s.plannedEndAt)
    }

    @Test fun allDoneUnlockIsRefusedOnceTheWindowClosed() = runTest {
        assertEquals(SpendResult.Refused(RefuseReason.WINDOW_CLOSED),
            bank.startAllDoneUnlock(com.earnd.app.utc(LocalDateTime.of(2026, 3, 4, 8, 0))))
        assertEquals(0, sessions.rows.value.size)
        assertNull(sessions.active())
    }

    @Test fun allDoneUnlockWithoutACompletionIsRefused() = runTest {
        assertEquals(SpendResult.Refused(RefuseReason.WINDOW_CLOSED), bank.startAllDoneUnlock(null))
        assertEquals(0, sessions.rows.value.size)
    }

    @Test fun aMistapStillCostsOneMinuteAndCannotRepeatForFree() = runTest {
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(60) is SpendResult.Started)
        clock.nowMs += 4_000
        bank.endSession()
        assertEquals(29, bank.balance().minutes)
        assertTrue(bank.open(60) is SpendResult.Started)
        clock.nowMs += 4_000
        bank.endSession()
        assertEquals(28, bank.balance().minutes)
    }

    @Test fun aPassThatRanOutRefundsNothing() = runTest {
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        bank.open(5)
        clock.advanceMin(5) // expired: the planned minutes are spent, no refund past plannedEndAt
        bank.endSession()
        assertEquals(5, bank.balance().minutes)
    }

    @Test fun onPeriodChangedTagsCarryAdjust() = runTest {
        bank.earn(20, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        settings.update { it.copy(resetPeriod = ResetPeriod.WEEKLY) } // key-change carry branch
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING) } // rolling carry branch
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) } // rolling-out carry branch
        val carry = ledger.rows.value.filter { it.kind == LedgerKind.ADJUST }
        assertTrue(carry.isNotEmpty())
        assertTrue(carry.all { it.sourceId == TimeBank.PERIOD_CARRY_SOURCE_ID })
        assertTrue(bank.spend(10) is SpendResult.Started)
        clock.advanceMin(3)
        bank.endSession() // genuine session refund: sourceId stays null
        val refund = ledger.rows.value.last { it.kind == LedgerKind.ADJUST }
        assertNull(refund.sourceId)
        assertEquals(TimeBank.PERIOD_CARRY_SOURCE_ID, carry.first().sourceId)
    }

    @Test fun sweepDoesNotRecreditAfterBackwardForwardOscillation() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, rollingExpiryHours = 12) }
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1) // expires Wed 22:00
        clock.advanceMin(60)
        bank.earn(60, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2) // expires Wed 23:00, keeps the cap above the first credit
        clock.set(LocalDateTime.of(2026, 3, 4, 22, 30))
        assertEquals(10, bank.balance().reserve) // first expiry credited the purse once
        clock.set(LocalDateTime.of(2026, 3, 4, 12, 0)) // back before the first lot expired
        assertTrue(bank.spend(10) is SpendResult.Started) // spend part of that lot during exile
        clock.set(LocalDateTime.of(2026, 3, 4, 22, 30)) // forward past its expiry again
        assertEquals(10, bank.balance().reserve)
        assertEquals(1, ledger.rows.value.count { it.kind == LedgerKind.RESERVE })
    }

    @Test fun drainBagRunsOncePerEpochDayAcrossOscillation() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, rollingExpiryHours = 12) }
        bank.earn(18, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.advanceMin(13 * 60)
        assertEquals(6, bank.balance().reserve)
        clock.set(LocalDateTime.of(2026, 3, 5, 9, 0)) // Thursday: ceil(6/4)=2 drained
        assertEquals(4, bank.balance().reserve)
        clock.set(LocalDateTime.of(2026, 3, 4, 12, 0)) // back a day: no second drain, key never moves backward
        assertEquals(4, bank.balance().reserve)
        assertEquals(LocalDate.of(2026, 3, 5).toEpochDay().toString(), settings.rawGet("bank.bagDay"))
        clock.set(LocalDateTime.of(2026, 3, 5, 10, 0)) // forward again: still no second drain for Thursday
        assertEquals(4, bank.balance().reserve)
    }

    @Test fun earnDuringWestwardExileSurvivesReturn() = runTest {
        clock.set(LocalDateTime.of(2026, 3, 5, 10, 0)) // Thursday: live period
        bank.resetIfPeriodRolled()
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 4, 20, 0)) // westward exile: Wednesday
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2)
        assertEquals(40, bank.balance().minutes)
        clock.set(LocalDateTime.of(2026, 3, 5, 11, 0)) // back east
        assertEquals(40, bank.balance().minutes)
    }

    @Test fun spendDuringExileDrawsLivePeriod() = runTest {
        clock.set(LocalDateTime.of(2026, 3, 5, 10, 0))
        bank.resetIfPeriodRolled()
        bank.earn(50, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 4, 20, 0)) // exile
        assertTrue(bank.spend(20) is SpendResult.Started)
        assertEquals(30, bank.balance().minutes)
        clock.advanceMin(5)
        bank.endSession() // refund lands in the live (Thursday) period too
        assertEquals(45, bank.balance().minutes)
        clock.set(LocalDateTime.of(2026, 3, 5, 11, 0))
        assertEquals(45, bank.balance().minutes)
    }

    @Test fun reverseDuringExileUndoesExileEarn() = runTest {
        clock.set(LocalDateTime.of(2026, 3, 5, 10, 0))
        bank.resetIfPeriodRolled()
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 4, 20, 0)) // exile
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2)
        assertEquals(30, bank.netFor(OwnerKind.HABIT, 2))
        bank.reverse(OwnerKind.HABIT, 2)
        assertEquals(10, bank.balance().minutes)
        assertEquals(0, bank.netFor(OwnerKind.HABIT, 2))
        clock.set(LocalDateTime.of(2026, 3, 5, 11, 0))
        assertEquals(10, bank.balance().minutes)
    }

    @Test fun crossPeriodRefundDoesNotMintInNewPeriod() = runTest {
        bank.earn(60, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 50))
        assertTrue(bank.open(30) is SpendResult.Started)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 5))
        bank.resetIfPeriodRolled() // plants CLAMP = 03-05, the caller-dependent reproduction
        assertEquals(0, bank.balance().minutes)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 10))
        bank.endSession()
        assertEquals(0, bank.balance().minutes) // no phantom +10 in the new period
    }

    @Test fun refundDuringBackwardExileStillLands() = runTest {
        clock.set(LocalDateTime.of(2026, 3, 5, 10, 0)) // Thursday: live period
        bank.resetIfPeriodRolled() // plants CLAMP = Thursday
        bank.earn(60, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(30) is SpendResult.Started)
        clock.set(LocalDateTime.of(2026, 3, 4, 10, 5)) // exile: Wednesday, raw key moved backward
        bank.endSession() // refund still lands, keyed Thursday by the clamp
        assertEquals(59, bank.balance().minutes)
        clock.set(LocalDateTime.of(2026, 3, 5, 11, 0)) // back east
        assertEquals(59, bank.balance().minutes)
    }

    @Test fun refundExpiresAtEarliestTouchedLot() = runTest {
        // reserveMax 0 keeps the expiry-purse sweep out of the balance this test prices.
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, reserveMax = 0) }
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1) // A: expires T0+24h
        clock.advanceMin(60)
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2) // B: expires T0+25h
        assertTrue(bank.open(40) is SpendResult.Started) // FIFO: all of A, 10 of B
        clock.advanceMin(1)
        bank.endSession() // refund 39
        clock.set(LocalDateTime.of(2026, 3, 5, 10, 30)) // T0+24h30m: A's expiry passed, B's not
        assertEquals(20, bank.balance().minutes) // B's remainder only; the refund took A's expiry
    }

    @Test fun expiredSessionIsClosed() = runTest {
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(5) is SpendResult.Started)
        clock.advanceMin(6)
        assertNull(bank.activeSession())
    }
}
