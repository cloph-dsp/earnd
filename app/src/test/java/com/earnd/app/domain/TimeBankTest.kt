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

    @Test fun refundExpiresAtLastTouchedLot() = runTest {
        // reserveMax 0 keeps the expiry-purse sweep out of the balance this test prices.
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, reserveMax = 0) }
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1) // A: expires T0+24h
        clock.advanceMin(60)
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2) // B: expires T0+25h
        assertTrue(bank.open(40) is SpendResult.Started) // FIFO: all of A, 10 of B
        clock.advanceMin(1)
        bank.endSession() // refund 39
        clock.set(LocalDateTime.of(2026, 3, 5, 10, 30)) // T0+24h30m: A's expiry passed, B's not
        // F3: the refund lot takes the last touched lot's expiry (B), so it is still alive here.
        assertEquals(59, bank.balance().minutes) // B remainder 20 + refund 39
        clock.set(LocalDateTime.of(2026, 3, 5, 11, 30)) // T0+25h30m: B's expiry passed too
        assertEquals(0, bank.balance().minutes)
    }

    @Test fun drainBagAppliesMissedDays() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, rollingExpiryHours = 12) }
        bank.earn(18, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.advanceMin(13 * 60) // Wed 23:00: expiry fills the bag, bagDay = Wednesday
        assertEquals(6, bank.balance().reserve)
        clock.set(LocalDateTime.of(2026, 3, 6, 9, 0)) // Friday, no activity Thursday
        // F4: Thursday (4 days left: ceil(6/4)=2) and Friday (3 left: ceil(4/3)=2) both drain.
        assertEquals(2, bank.balance().reserve)
        assertEquals(LocalDate.of(2026, 3, 6).toEpochDay().toString(), settings.rawGet("bank.bagDay"))
    }

    @Test fun refusedSpendDoesNotEndRunningPass() = runTest {
        bank.earn(20, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.spend(10) is SpendResult.Started)
        clock.advanceMin(1)
        // F6: a refused spend must not end (and partially refund) the running pass first.
        assertEquals(SpendResult.Refused(RefuseReason.NOT_ENOUGH), bank.spend(30))
        assertTrue(sessions.active() != null)
        assertEquals(10, bank.balance().minutes)
    }

    @Test fun endSessionClosesAllActiveSessions() = runTest {
        bank.earn(60, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(30) is SpendResult.Started)
        // F7: an orphaned second active (crash/cancel boundary, crafted restore) must also close.
        sessions.insert(com.earnd.app.data.entity.UnlockSessionEntity(
            startedAt = clock.now(), plannedEndAt = clock.now() + 20 * 60_000L, reason = SessionReason.SPEND))
        bank.endSession()
        assertEquals(2, sessions.rows.value.size)
        assertTrue(sessions.rows.value.all { it.endedAt != null })
        // Both refunded: 30 planned (1 used, 29 back) + 20 planned (1 used, 19 back) on top of the 30 left.
        assertEquals(78, bank.balance().minutes)
    }

    @Test fun undoAfterSweepSpentDoesNotDoubleClawBag() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, rollingExpiryHours = 12, reserveMax = 60) }
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1) // src1, expires Wed 22:00
        assertTrue(bank.open(10) is SpendResult.Started)
        clock.advanceMin(10)
        bank.endSession() // src1 left with 20 unspent
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 0))
        assertEquals(6, bank.balance().reserve) // a third of the 20 wasted
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 3) // src3
        clock.set(LocalDateTime.of(2026, 3, 5, 12, 0)) // Thursday: src3 expired too
        assertEquals(14, bank.balance().reserve) // Thursday drain 6->4, then +10 from src3
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2) // replacement minutes
        assertTrue(bank.spend(10) is SpendResult.Started)
        clock.advanceMin(10)
        bank.endSession() // replacement spent in full, nothing refunded
        // F5: undoing src1 needs 10 past its 20 unspent; the undo itself drains 10 from the bag,
        // so the bag-share trim (20/3=6) must not claw a second time.
        assertEquals(0, bank.reverse(OwnerKind.HABIT, 1))
        assertEquals(4, bank.balance().reserve)
        assertEquals(4, bank.balance().minutes)
        assertEquals(0, bank.balance().debt)
    }

    @Test fun reverseAfterFlipToDailySkipsPreFlipSource() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, reserveMax = 0) }
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 7) // pre-flip rolling earn, Wed key
        clock.advanceMin(60)
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) } // flip at 11:00 carries the 10
        bank.earn(6, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 7) // post-flip daily earn, same source
        assertEquals(16, bank.balance().minutes)
        // F2: only the post-flip earn retracts; the pre-flip source was settled at the flip.
        bank.reverse(OwnerKind.HABIT, 7)
        assertEquals(10, bank.balance().minutes)
    }

    @Test fun reverseAfterFlipBackToRollingSkipsPreFlipSource() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, reserveMax = 0) }
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 7) // pre-flip rolling earn
        clock.advanceMin(60)
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) } // flip at 11:00
        clock.advanceMin(60)
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING) } // flip back at 12:00, carries 10
        bank.earn(6, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 7) // post-flip rolling earn
        assertEquals(16, bank.balance().minutes)
        // F2: the deficit must not reach back across either flip to the carry lot.
        bank.reverse(OwnerKind.HABIT, 7)
        assertEquals(10, bank.balance().minutes)
    }

    @Test fun reverseRetractsPostFlipLumpRow() = runTest {
        // Guard for F2's gate: current-mode rows (the all-done lump source included) still retract.
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, reserveMax = 0) }
        clock.advanceMin(60)
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        bank.earn(15, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 99) // the lump, earned after the flip
        assertEquals(15, bank.balance().minutes)
        bank.reverse(OwnerKind.HABIT, 99)
        assertEquals(0, bank.balance().minutes)
    }

    @Test fun flipToDailyRefusedWhenDebtExceedsCarry() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, reserveMax = 0) }
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.spend(10) is SpendResult.Started)
        clock.advanceMin(10)
        bank.endSession() // the 10 are spent in full
        assertEquals(10, bank.reverse(OwnerKind.HABIT, 1)) // undoing spent minutes leaves debt 10, carry 0
        // F1(a): flipping to DAILY would strand that debt dormant, so it is refused outright.
        assertEquals(FlipResult.RefusedResidualDebt(10), bank.flipCheck(ResetPeriod.DAILY))
        assertEquals(ResetPeriod.ROLLING, settings.current().resetPeriod)
        assertEquals(10, bank.balance().debt) // debt intact, nothing collected or forgiven
        assertEquals(FlipResult.Ok, bank.flipCheck(ResetPeriod.ROLLING)) // flip-to-ROLLING unaffected
    }

    @Test fun flipToDailyAllowedWhenNothingRemainsAfterCollect() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, reserveMax = 0) }
        bank.earn(15, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertEquals(FlipResult.Ok, bank.flipCheck(ResetPeriod.DAILY))
        // The running pass's borrowed share repays itself at end, so it is not residual debt.
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2)
        assertTrue(bank.open(40) is SpendResult.Started) // 25 banked + 15 borrowed, all of it
        assertEquals(FlipResult.Ok, bank.flipCheck(ResetPeriod.DAILY))
    }

    @Test fun weeklyDebtToDailyRefused() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, reserveMax = 0) }
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.spend(10) is SpendResult.Started)
        clock.advanceMin(10)
        bank.endSession() // the 10 are spent in full
        assertEquals(10, bank.reverse(OwnerKind.HABIT, 1)) // debt 10, carry 0
        settings.update { it.copy(resetPeriod = ResetPeriod.WEEKLY) } // two-step detour, debt stays raw
        assertEquals(ResetPeriod.WEEKLY, settings.current().resetPeriod)
        assertEquals(FlipResult.RefusedResidualDebt(10), bank.flipCheck(ResetPeriod.DAILY))
    }

    @Test fun weeklyCleanToDailyOk() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, reserveMax = 0) }
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        settings.update { it.copy(resetPeriod = ResetPeriod.WEEKLY) }
        assertEquals(FlipResult.Ok, bank.flipCheck(ResetPeriod.DAILY))
    }

    @Test fun expiredSessionIsClosed() = runTest {
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.open(5) is SpendResult.Started)
        clock.advanceMin(6)
        assertNull(bank.activeSession())
    }
}
