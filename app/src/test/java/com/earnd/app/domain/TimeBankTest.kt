package com.earnd.app.domain

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.SessionReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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

    // P-R4: in DAILY mode (not only ROLLING) the unified 30 s ticker re-reads the clock,
    // so the balance rolls over midnight without any settings/ledger change.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun observedDailyBalanceRollsOverMidnight() = runTest {
        bank.earn(12, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        val seen = mutableListOf<Balance>()
        val job = launch { bank.observeBalance().collect { seen += it } }
        runCurrent()
        assertEquals(12, seen.last().minutes)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 1)) // past the lot's midnight expiry
        advanceTimeBy(31_000) // one 30 s tick under virtual time
        runCurrent()
        assertEquals(2, seen.last().minutes) // lot died; a fifth is kept as reserve
        assertEquals(LocalDate.of(2026, 3, 5).toEpochDay(), seen.last().periodKey)
        job.cancel()
    }

    // balance() advances the sweep watermark with a rawPut into the settings table. The balance
    // observation must not re-trigger on that write, or every balance() spawns the next one without
    // ever waiting for the 30 s tick: a tight write loop that pins the CPU on device.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun observingBalanceDoesNotFeedOnItsOwnWatermarkWrite() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val inner = FakeSettingDao().apply { rows.value = mapOf("s.resetPeriod" to "DAILY") }
        val dao = object : com.earnd.app.data.dao.SettingDao by inner {
            override suspend fun put(s: com.earnd.app.data.entity.SettingEntity) {
                clock.nowMs += 1 // the real clock moves between iterations, so every write is a new watermark
                inner.put(s)
            }
        }
        val bank = TimeBank(ledger, sessions, SettingsRepository(dao, clock), clock, ChangeBus())
        val seen = mutableListOf<Balance>()
        val job = launch { bank.observeBalance().take(6).collect { seen += it } }
        runCurrent()
        assertEquals(1, seen.size) // startup only: the watermark write must not re-trigger the observation
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(2, seen.size) // one tick, one balance
        job.cancel()
    }

    // The reserve is displayed before the day starts but locked there, like credit: saved
    // minutes must not be spendable with nothing done in the current wake day (04:00 boundary).
    @Test fun reserveIsLockedUntilTheDayStarts() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val settings = SettingsRepository(FakeSettingDao().apply { rows.value = mapOf("s.resetPeriod" to "DAILY") }, clock)
        settings.update { it.copy(wakeGate = true) }
        val bank = TimeBank(ledger, sessions, settings, clock, ChangeBus())
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 5, 4, 5)) // Thursday: the base died, a fifth kept (30/5)
        val b = bank.balance()
        assertEquals(6, b.reserve)
        assertEquals(6, b.minutes) // shown in the balance, but locked
        assertEquals(0, bank.spendableMinutes())
        val refused = bank.open(5)
        assertTrue(refused is SpendResult.Refused)
        assertEquals(RefuseReason.WAKE_GATE, (refused as SpendResult.Refused).reason)
        assertEquals(0, bank.debitMetered(5))
        settings.update { WakeDay.start(it, clock) }
        assertEquals(6, bank.spendableMinutes())
        assertTrue(bank.open(5) is SpendResult.Started)
        assertEquals(1, bank.balance().minutes) // the reserve lot spent down to one
    }

    @Test fun earningTodayUnlocksThePurseBeforeTheDayStarts() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val settings = SettingsRepository(FakeSettingDao().apply { rows.value = mapOf("s.resetPeriod" to "DAILY") }, clock)
        settings.update { it.copy(wakeGate = true) }
        val bank = TimeBank(ledger, sessions, settings, clock, ChangeBus())
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 5, 4, 5))
        bank.balance() // sweep Thursday's reserve in (6)
        assertEquals(0, bank.spendableMinutes()) // nothing earned today yet: the purse is locked
        bank.earn(4, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2) // today's base, earned before starting
        // Earning today is doing the day: the purse opens with it, never before.
        assertEquals(10, bank.spendableMinutes())
        assertTrue(bank.open(10) is SpendResult.Started)
        val after = bank.balance()
        assertEquals(0, after.reserve) // the pass drew on base first and then the purse
        assertEquals(0, after.minutes)
    }

    /**
     * The purse lock follows the 04:00 wake day, not local midnight: a night owl who earned at 23:30
     * still has their day, and the purse relocks only when the next wake day begins.
     */
    @Test fun theNightOwlsEarnKeepsThePurseOpenPastMidnightUntilFour() = runTest {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 23, 30))
        val settings = SettingsRepository(FakeSettingDao().apply { rows.value = mapOf("s.resetPeriod" to "DAILY") }, clock)
        settings.update { it.copy(wakeGate = true) }
        val bank = TimeBank(ledger, sessions, settings, clock, ChangeBus())
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 10)) // still the 4th's wake day
        val afterMidnight = bank.balance()
        assertEquals(6, afterMidnight.reserve) // the lot died at midnight, a fifth was kept
        assertEquals(6, afterMidnight.spendable) // the 23:30 earn still proves the day began
        clock.set(LocalDateTime.of(2026, 3, 5, 4, 0)) // the 5th's wake day begins
        val atFour = bank.balance()
        assertEquals(6, atFour.reserve)
        assertEquals(0, atFour.spendable) // nothing earned in this wake day yet: relocked
    }

    @Test fun undoingTheOnlyEarnRelocksThePurse() = runTest {
        val (bank, _, _) = lockedPurseAt(LocalDateTime.of(2026, 3, 5, 4, 5))
        assertEquals(0, bank.spendableMinutes())
        bank.earn(4, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2)
        assertEquals(10, bank.spendableMinutes())
        bank.reverse(OwnerKind.HABIT, 2) // net today is zero again
        assertEquals(0, bank.spendableMinutes())
    }

    @Test fun vacationLeavesThePurseSpendable() = runTest {
        val thu = LocalDate.of(2026, 3, 5).toEpochDay()
        val (bank, _, _) = lockedPurseAt(LocalDateTime.of(2026, 3, 5, 4, 5)) {
            it.copy(vacationFromDay = thu, vacationToDay = thu)
        }
        assertEquals(6, bank.spendableMinutes())
    }

    @Test fun anOffDayLeavesThePurseSpendable() = runTest {
        val (bank, _, _) = lockedPurseAt(LocalDateTime.of(2026, 3, 5, 4, 5)) { it.copy(offDayWeekdays = setOf(4)) }
        assertEquals(6, bank.spendableMinutes())
    }

    @Test fun theConfiguredDayStartUnlocksThePurse() = runTest {
        val (bank, _, clock) = lockedPurseAt(LocalDateTime.of(2026, 3, 5, 7, 59)) { it.copy(dayStartWeekdayMin = 8 * 60) }
        assertEquals(0, bank.spendableMinutes())
        clock.set(LocalDateTime.of(2026, 3, 5, 8, 0))
        assertEquals(6, bank.spendableMinutes())
    }

    @Test fun theWeekendDayStartShiftUnlocksThePurse() = runTest {
        // Saturday the 7th: the 10:00 weekend start, but not a minute before it.
        val (bank, _, clock) = lockedPurseAt(LocalDateTime.of(2026, 3, 7, 9, 59)) {
            it.copy(dayStartWeekdayMin = 8 * 60, dayStartWeekendMin = 10 * 60, laterWeekendStart = true)
        }
        assertEquals(0, bank.spendableMinutes())
        clock.set(LocalDateTime.of(2026, 3, 7, 10, 0))
        assertEquals(6, bank.spendableMinutes())
    }

    /**
     * A bank with a six-minute purse kept from the 4th's earn, read at [day] with the day not
     * started: [tweak] applies before the clock moves, like a settings change overnight.
     */
    private suspend fun lockedPurseAt(
        day: LocalDateTime,
        tweak: (com.earnd.app.data.Settings) -> com.earnd.app.data.Settings = { it },
    ): Triple<TimeBank, SettingsRepository, FakeClock> {
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val settings = SettingsRepository(FakeSettingDao().apply { rows.value = mapOf("s.resetPeriod" to "DAILY") }, clock)
        val bank = TimeBank(FakeLedgerDao(), FakeSessionDao(), settings, clock, ChangeBus())
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        settings.update(tweak)
        clock.set(day)
        assertEquals(6, bank.balance().reserve) // the overnight sweep kept the fifth
        return Triple(bank, settings, clock)
    }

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

    @Test fun dailyResetClosesThePeriodAndTheFifthIsKept() = runTest {
        bank.resetIfPeriodRolled()
        bank.earn(12, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 1))
        // The lot died at midnight; a fifth of it is kept as the reserve, which is real minutes.
        assertEquals(2, bank.balance().minutes)
        bank.resetIfPeriodRolled()
        assertEquals(LedgerKind.RESET, ledger.rows.value.last().kind)
        // Bookkeeping closes the old period: the money lives in lot remainders, not in the column sum.
        assertEquals(0, ledger.rows.value.filter { it.kind != LedgerKind.RESERVE }.sumOf { it.minutes })
    }

    @Test fun weeklyMinutesDieAtTheirOwnMidnightToo() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.WEEKLY) }
        bank.earn(12, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 8, 23, 0)) // Sunday: the earn is a week behind the next reset
        assertEquals(2, bank.balance().minutes) // its day's midnight took it; a fifth was kept
        clock.set(LocalDateTime.of(2026, 3, 9, 0, 5)) // Monday: the week rolled, the reserve did not
        val b = bank.balance()
        assertEquals(2, b.minutes)
        assertEquals(2, b.reserve)
        assertEquals(com.earnd.app.utc(LocalDateTime.of(2026, 3, 16, 0, 0)), b.resetsAt)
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
        // 5 live + a fifth of what the day boundary kept from the exile earn and the closed 12.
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
        assertEquals(6, bank.balance().reserve) // first expiry credited the purse once
        clock.set(LocalDateTime.of(2026, 3, 4, 12, 0)) // back before the first lot expired
        assertTrue(bank.spend(10) is SpendResult.Started) // spend part of that lot during exile
        clock.set(LocalDateTime.of(2026, 3, 4, 22, 30)) // forward past its expiry again
        assertEquals(6, bank.balance().reserve)
        assertEquals(1, ledger.rows.value.count { it.kind == LedgerKind.RESERVE })
    }

    @Test fun sweepCreditsTheReserveOnceAcrossOscillation() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, rollingExpiryHours = 12) }
        bank.earn(18, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.advanceMin(13 * 60) // Wed 23:00: the lot died at 22:00 and left a fifth
        assertEquals(3, bank.balance().reserve)
        clock.set(LocalDateTime.of(2026, 3, 4, 12, 0)) // back before the expiry: nothing to re-credit
        assertEquals(3, bank.balance().reserve)
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 0)) // forward again: still one credit, not two
        assertEquals(3, bank.balance().reserve)
        assertEquals(1, ledger.rows.value.count { it.kind == LedgerKind.RESERVE })
        assertEquals(LocalDateTime.of(2026, 3, 4, 23, 0).let { com.earnd.app.utc(it) }.toString(),
            settings.rawGet("bank.bagSwept"))
    }

    @Test fun exileEarnDiesAtItsOwnDayBoundary() = runTest {
        clock.set(LocalDateTime.of(2026, 3, 5, 10, 0)) // Thursday: live period
        bank.resetIfPeriodRolled()
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 4, 20, 0)) // westward exile: Wednesday
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2)
        assertEquals(40, bank.balance().minutes)
        clock.set(LocalDateTime.of(2026, 3, 5, 11, 0)) // back east: the exile earn died at its own midnight
        assertEquals(16, bank.balance().minutes) // the 10, plus the fifth the 30 left behind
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
        settings.rawPut("bank.earnDayBound.v1", "1") // the conversion ran in some earlier session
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
        // The 30 unspent died at midnight and kept a fifth: the reserve, not a new day's balance.
        assertEquals(6, bank.balance().minutes)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 10))
        bank.endSession()
        // The lot the spend drew from is gone, so the refund is gone with it: no phantom minutes.
        assertEquals(6, bank.balance().minutes)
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
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1) // A
        clock.advanceMin(60)
        bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2) // B
        assertTrue(bank.open(40) is SpendResult.Started) // FIFO: all of A, 10 of B
        clock.advanceMin(1)
        bank.endSession() // refund 39
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 30)) // still the earn day
        // F3: the refund lot takes the last touched lot's expiry, so it is still alive here.
        assertEquals(59, bank.balance().minutes) // B remainder 20 + refund 39
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 30)) // the day boundary took everything
        assertEquals(0, bank.balance().minutes)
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
        assertEquals(4, bank.balance().reserve) // a fifth of the 20 wasted
        bank.earn(60, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 3) // src3, sized so the purse outlasts the undo drain below
        clock.set(LocalDateTime.of(2026, 3, 5, 12, 0)) // Thursday: src3 expired at midnight
        assertEquals(16, bank.balance().reserve) // a fifth of the 20 plus a fifth of the 60, with carry
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2) // replacement minutes
        assertTrue(bank.spend(10) is SpendResult.Started)
        clock.advanceMin(10)
        bank.endSession() // replacement spent in full, nothing refunded
        // F5: undoing src1 needs 10 past its 20 unspent; the undo itself drains 10 from the bag,
        // so the bag-share trim (20/5=4) must not claw a second time.
        assertEquals(0, bank.reverse(OwnerKind.HABIT, 1))
        assertEquals(6, bank.balance().reserve)
        assertEquals(6, bank.balance().minutes)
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

    // ---- premium lots: six hours, or midnight, whichever comes first ----

    @Test fun premiumDiesAtSixHoursDuringTheDay() = runTest {
        bank.earn(10, LedgerKind.COMEBACK, OwnerKind.HABIT, 1, premium = true)
        clock.advanceMin(6 * 60 - 1)
        assertEquals(10, bank.balance().minutes)
        clock.advanceMin(1) // 16:00 exactly
        assertEquals(0, bank.balance().minutes)
        assertEquals(0, bank.balance().reserve) // a comeback never feeds the purse
    }

    @Test fun premiumDiesAtMidnightInTheEvening() = runTest {
        clock.set(LocalDateTime.of(2026, 3, 4, 22, 0))
        bank.earn(10, LedgerKind.COMEBACK, OwnerKind.HABIT, 1, premium = true)
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 59))
        assertEquals(10, bank.balance().minutes) // not 04:00: midnight came first
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 0))
        assertEquals(0, bank.balance().minutes)
    }

    @Test fun baseDiesAtMidnightEvenUnderAFourteenDayWindow() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.ROLLING, rollingExpiryHours = 24 * 14, reserveMax = 0) }
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        clock.set(LocalDateTime.of(2026, 3, 4, 23, 59))
        assertEquals(10, bank.balance().minutes)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 0))
        assertEquals(0, bank.balance().minutes)
    }

    // ---- every mode spends lots, and records the expiry it drew from ----

    @Test fun spendRowCarriesTheLotExpiryInDailyMode() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        bank.earn(20, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertTrue(bank.spend(10) is SpendResult.Started)
        assertEquals(com.earnd.app.utc(LocalDateTime.of(2026, 3, 5, 0, 0)),
            ledger.rows.value.last { it.kind == LedgerKind.SPEND }.expiresAt)
        assertEquals(10, bank.balance().minutes)
    }

    @Test fun meterDebitsTheDayLotInDailyMode() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY, reserveMax = 0) }
        bank.earn(10, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 1)
        assertEquals(4, bank.debitMetered(4))
        assertEquals(6, bank.balance().minutes)
        clock.set(LocalDateTime.of(2026, 3, 5, 0, 5)) // the day ended
        assertEquals(0, bank.debitMetered(4))
        assertEquals(0, bank.balance().minutes)
    }

    // ---- one-off conversion into the day-bound model ----

    @Test fun conversionSalvagesAPeriodBanksBalanceAndAnnouncesTheRest() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        // As HEAD wrote it: no expiry, no remaining, money in the period sum.
        ledger.insert(LedgerEntryEntity(at = clock.now(), kind = LedgerKind.EARN_HABIT, minutes = 30,
            sourceKind = OwnerKind.HABIT, sourceId = 1, periodKey = LocalDate.of(2026, 3, 4).toEpochDay()))
        val b = bank.balance()
        assertEquals(6, b.minutes) // a fifth of the week's 30, the purse's own cap
        assertEquals(6, b.reserve)
        assertEquals("6:24", settings.rawGet(TimeBank.NOTICE_KEY))
        assertEquals(0, ledger.sum(LocalDate.of(2026, 3, 4).toEpochDay())) // the period was closed
    }

    @Test fun conversionRunsOnceEvenAcrossRepeatedReads() = runTest {
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        ledger.insert(LedgerEntryEntity(at = clock.now(), kind = LedgerKind.EARN_HABIT, minutes = 30,
            sourceKind = OwnerKind.HABIT, sourceId = 1, periodKey = LocalDate.of(2026, 3, 4).toEpochDay()))
        bank.balance()
        bank.balance()
        bank.balance()
        assertEquals(1, ledger.rows.value.count { it.kind == LedgerKind.RESERVE })
        assertEquals(1, ledger.rows.value.count { it.kind == LedgerKind.RESET })
        assertEquals(6, bank.balance().minutes)
    }

    @Test fun conversionRunsAtTheFirstEarnTooAndDoesNotEatIt() = runTest {
        // Nothing earned yet, a legacy period row in the live key: the first earn must convert first,
        // then bank itself on top.
        settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) }
        ledger.insert(LedgerEntryEntity(at = clock.now() - 60_000, kind = LedgerKind.EARN_HABIT, minutes = 6,
            sourceKind = OwnerKind.HABIT, sourceId = 9, periodKey = LocalDate.of(2026, 3, 4).toEpochDay()))
        bank.earn(4, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 2)
        val b = bank.balance()
        assertEquals(1 + 4, b.minutes) // a fifth of the 6 is kept, and the new 4 banks on top
        assertEquals(1, b.reserve)
    }
}
