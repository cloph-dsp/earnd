package com.earnd.app.domain

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.CheckInDao
import com.earnd.app.data.dao.HabitDao
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.RewardMode
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Backfilling records the missed day and mints its minutes already expired, so only the reserve keeps any. */
class BackfillCheckInTest {
    private class SlowCheckInDao : CheckInDao {
        val rows = mutableListOf<CheckInEntity>()
        private var nextId = 1L
        private val lock = Any()

        override fun observeForDay(epochDay: Long) = flowOf(rows.filter { it.epochDay == epochDay })
        override suspend fun forDay(epochDay: Long) = query { it.epochDay == epochDay }
        override suspend fun forHabitBetween(habitId: Long, fromDay: Long, toDay: Long) =
            query { it.habitId == habitId && it.epochDay in fromDay..toDay }
        override suspend fun between(fromDay: Long, toDay: Long) = query { it.epochDay in fromDay..toDay }
        override suspend fun forHabitDay(habitId: Long, epochDay: Long) =
            query { it.habitId == habitId && it.epochDay == epochDay }
        override suspend fun insert(c: CheckInEntity): Long {
            yield()
            return synchronized(lock) {
                val n = c.copy(id = nextId++)
                rows += n
                n.id
            }
        }
        override suspend fun get(id: Long): CheckInEntity? = synchronized(lock) { rows.firstOrNull { it.id == id } }
        override suspend fun deleteById(id: Long) { synchronized(lock) { rows.removeAll { it.id == id } } }
        override suspend fun photoPathsOf(habitId: Long): List<String> =
            query { it.habitId == habitId }.mapNotNull { it.photoPath?.takeIf { p -> p.isNotEmpty() } }

        private suspend fun query(p: (CheckInEntity) -> Boolean): List<CheckInEntity> {
            yield()
            return synchronized(lock) { rows.filter(p) }
        }
    }

    private class SlowHabitDao : HabitDao {
        val rows = mutableListOf<HabitEntity>()
        private var nextId = 1L
        private val lock = Any()

        override fun observeActive() = flowOf(rows.filterNot { it.archived })
        override suspend fun get(id: Long): HabitEntity? = synchronized(lock) { rows.firstOrNull { it.id == id } }
        override suspend fun all() = synchronized(lock) { rows.toList() }
        override suspend fun active() = synchronized(lock) { rows.filterNot { it.archived } }
        override suspend fun upsert(h: HabitEntity): Long = synchronized(lock) {
            val n = h.copy(id = nextId++)
            rows += n
            n.id
        }
        override suspend fun archive(id: Long) {
            synchronized(lock) { rows.replaceAll { if (it.id == id) it.copy(archived = true) else it } }
        }
        override fun observeArchived() = flowOf(emptyList<HabitEntity>())
        override suspend fun unarchive(id: Long) {
            synchronized(lock) { rows.replaceAll { if (it.id == id) it.copy(archived = false) else it } }
        }
        override suspend fun setSortOrder(id: Long, sortOrder: Int) {
            synchronized(lock) { rows.replaceAll { if (it.id == id) it.copy(sortOrder = sortOrder) else it } }
        }
        override suspend fun nextSortOrder() = synchronized(lock) { rows.size }
        override suspend fun delete(h: HabitEntity) { synchronized(lock) { rows.removeAll { it.id == h.id } } }
    }

    private class Env {
        val today = LocalDate.of(2026, 3, 4)
        val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
        val habits = SlowHabitDao()
        val checkIns = SlowCheckInDao()
        val ledger = FakeLedgerDao()
        val settings = SettingsRepository(FakeSettingDao(), clock)
        val tx = MutexTransactor()
        val bank = TimeBank(ledger, FakeSessionDao(), settings, clock, ChangeBus(), tx)
        val service = HabitService(habits, checkIns, bank, clock, ChangeBus(), settings, tx)

        suspend fun habit(reward: Int = 5, anchor: LocalDate = LocalDate.of(2026, 3, 1)): Long =
            habits.upsert(HabitEntity(name = "Meds", iconKey = "check", colorArgb = 0,
                anchorEpochDay = anchor.toEpochDay(), rewardMinutes = reward, createdAt = clock.now()))
    }

    @Test fun backfillRecordsTheDayAndMintsAnExpiredLot() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        val id = e.habit(reward = 30, anchor = yesterday)

        val saved = e.service.checkIn(id, onDay = yesterday)

        assertEquals(yesterday.toEpochDay(), saved.epochDay)
        assertEquals(e.clock.now(), saved.at)
        assertEquals(0, saved.minutesEarned)
        // The day's minutes are minted, but dated to yesterday and born dead at the mint instant.
        val lot = e.ledger.rows.value.single { it.kind == LedgerKind.EARN_HABIT }
        assertEquals(30, lot.minutes)
        assertEquals(e.clock.startOfDay(e.today) - 1, lot.at)
        assertEquals(e.clock.now(), lot.expiresAt)
        assertEquals(1, e.checkIns.rows.size)
    }

    @Test fun backfillTwiceMintsAnExpiredLotPerTap() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        val id = e.habit(anchor = yesterday)

        val first = e.service.checkInWithBonus(id, onDay = yesterday)
        val second = e.service.checkInWithBonus(id, onDay = yesterday)

        assertEquals(0, first.checkIn.minutesEarned)
        assertEquals(0, second.checkIn.minutesEarned)
        // The first tap is the day's base (5); the second is its +50% overflow, which mints as a bonus.
        assertEquals(5, e.ledger.rows.value.single { it.kind == LedgerKind.EARN_HABIT }.minutes)
        assertEquals(3, e.ledger.rows.value.single { it.kind == LedgerKind.EARN_BONUS }.minutes)
        val b = e.bank.balance()
        assertEquals(1, b.reserve)   // the base's fifth; the bonus feeds nothing (5 + 3 = 8, 8/5 = 1)
        assertEquals(1, b.minutes)   // the purse is all that is left: both lots died at yesterday's midnight
        assertEquals(2, e.checkIns.rows.size)
    }

    /** A backfilled day's minutes are yesterday's: the sweep keeps their fifth, a normal reserve minute. */
    @Test fun backfillSalvagesAFifthIntoTheReserve() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        val id = e.habit(reward = 30, anchor = yesterday)

        e.service.checkIn(id, onDay = yesterday)
        val b = e.bank.balance()

        // The week's fifth of the 30: the same salvage the midnight sweep runs, cap included.
        assertEquals(6, b.reserve)
        assertEquals(6, b.minutes) // the purse is all that is left; no unexpired lot of its own
        assertEquals(6, b.spendable) // 10:00, day under way: a kept minute is a normal minute
    }

    @Test fun backfillDoesNotUnlockThePurse() = runTest {
        val e = Env()
        e.clock.set(LocalDateTime.of(2026, 3, 4, 7, 0)) // before the 08:00 day start, day not started
        val yesterday = e.today.minusDays(1)
        val id = e.habit(reward = 30, anchor = yesterday)

        e.service.checkIn(id, onDay = yesterday)
        val b = e.bank.balance()

        // The salvage happened, but a backfill is not an earning today: the wake-day net stays zero
        // and the purse stays shut, exactly as a midnight lot would leave it at 07:00.
        assertEquals(6, b.reserve)
        assertEquals(0, b.spendable)
        assertEquals(0, e.ledger.netEarnedSince(WakeDay.startOfWakeDay(e.clock)))
        val refused = e.bank.open(1) as SpendResult.Refused
        assertEquals(RefuseReason.WAKE_GATE, refused.reason)
    }

    @Test fun backfillStillMintsNoLumpNoComeback() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        val id = e.habit(reward = 30, anchor = LocalDate.of(2026, 2, 28))
        // An active day further back makes the backfill a comeback candidate.
        e.checkIns.insert(CheckInEntity(habitId = id, epochDay = e.today.minusDays(3).toEpochDay(),
            at = e.clock.now() - 3 * 86_400_000L, minutesEarned = 5))

        val r = e.service.checkInWithBonus(id, onDay = yesterday)

        assertEquals(0, r.checkIn.minutesEarned)
        assertEquals(0, r.bonus)
        assertEquals(0, r.dayBonus)
        assertTrue(e.ledger.rows.value.none { it.kind == LedgerKind.COMEBACK })
        assertTrue(e.ledger.rows.value.none { it.kind == LedgerKind.EARN_BONUS })
        // No lump for a closed day, and only the base lot was minted.
        assertEquals(0, e.bank.netFor(OwnerKind.HABIT, -(yesterday.toEpochDay() + 1)))
        assertEquals(1, e.ledger.rows.value.count { it.kind == LedgerKind.EARN_HABIT })
    }

    @Test fun undoBackfillBeforeSweepReversesNothing() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        val id = e.habit(reward = 30, anchor = yesterday)
        val saved = e.service.checkIn(id, onDay = yesterday)

        val undone = e.service.undoCheckIn(saved.id)

        // The expired lot goes with its source and takes the fifth it salvaged on the way out.
        assertEquals(0, undone.owedMin)
        val b = e.bank.balance()
        assertEquals(0, b.minutes)
        assertEquals(0, b.reserve)
        assertEquals(0, b.debt)
    }

    @Test fun undoBackfillAfterSalvageTakesTheFifthBack() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        val id = e.habit(reward = 30, anchor = yesterday)
        val saved = e.service.checkIn(id, onDay = yesterday)
        assertEquals(6, e.bank.balance().reserve) // the sweep kept the fifth

        val undone = e.service.undoCheckIn(saved.id)

        assertEquals(0, undone.owedMin)
        val b = e.bank.balance()
        assertEquals(0, b.minutes)
        assertEquals(0, b.reserve) // the kept fifth is clawed back, not left as a phantom
        assertEquals(0, b.debt)
        assertEquals(0, e.ledger.rows.value.filter { it.kind == LedgerKind.RESERVE }.sumOf { it.remaining })
    }

    /**
     * The deliberate asymmetry: in ALL_DONE mode the only payout is the day's lump, which is paid for
     * a day being lived and never for a missed one. A full backfilled day therefore mints no base lot
     * at all, so the sweep has nothing to salvage — unlike PER_CHECKIN, whose taps mint expired base
     * minutes. (The lump is EARN_BONUS, i.e. not salvageable by kind either.)
     */
    @Test fun allDoneModeBackfillMintsNothingToSalvage() = runTest {
        val e = Env()
        e.clock.set(LocalDateTime.of(2026, 3, 4, 7, 0))
        e.settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val yesterday = e.today.minusDays(1)
        val first = e.habit(reward = 30, anchor = yesterday)
        val second = e.habit(reward = 30, anchor = yesterday)

        e.service.checkIn(first, onDay = yesterday)
        e.service.checkIn(second, onDay = yesterday)

        // The day is indeed complete...
        assertTrue(e.service.daySummary(yesterday).all { it.complete })
        // ...but nothing was minted, so the purse does not grow by a single minute.
        val b = e.bank.balance()
        assertEquals(0, b.reserve)
        assertEquals(0, b.minutes)
        assertTrue(e.ledger.rows.value.none { it.kind in setOf(LedgerKind.EARN_HABIT, LedgerKind.EARN_BONUS) })
    }

    /**
     * The spent-salvage case, now the closed one: the sweep is a watermark, not a transfer, so the
     * dead backfilled lot kept showing its whole `remaining` and the old undo saw nothing spent — the
     * purse's sixth was free money. `retractSalvage` reads the purse's own tagged rows instead, so the
     * part it kept and no longer holds comes back as the announced debt, exactly like any other
     * spent earn. Repeatable backfill would otherwise be a faucet: fill, spend, undo, again.
     */
    @Test fun undoBackfillAfterItsSalvageWasSpentLeavesDebt() = runTest {
        val e = Env()
        e.clock.set(LocalDateTime.of(2026, 3, 4, 7, 0)) // before the day starts, so the purse is shut
        val yesterday = e.today.minusDays(1)
        val id = e.habit(reward = 30, anchor = yesterday)
        val saved = e.service.checkIn(id, onDay = yesterday)
        assertEquals(6, e.bank.balance().reserve) // yesterday's 30 keep their fifth

        // The day begins by earning 5 today: the purse opens and both lots become spendable.
        e.bank.earn(5, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 99)
        // 11 = today's 5 (spent first, soonest expiry) + the whole salvaged 6 (the reserve goes last).
        assertTrue(e.bank.open(11) is SpendResult.Started)
        val spent = e.bank.balance()
        assertEquals(0, spent.minutes)
        assertEquals(0, spent.reserve)
        assertEquals(0, spent.debt)

        val undone = e.service.undoCheckIn(saved.id)

        val b = e.bank.balance()
        // The kept 6 are gone from the purse: they are owed, and the caller says so.
        assertEquals(6, undone.owedMin)
        assertEquals(6, b.debt)
        assertEquals(0, b.minutes)
        assertEquals(0, b.reserve) // never negative
    }

    /**
     * The same hole existed without a backfill: any earn that expired and fed the purse could be
     * undone for free once its fifth was spent. Genuine expiry, ordinary check-in, day two.
     */
    @Test fun undoOfAGenuineExpiryAfterItsSalvageWasSpentLeavesDebt() = runTest {
        val e = Env()
        val id = e.habit(reward = 30, anchor = e.today)
        val saved = e.service.checkIn(id) // today's 30, dies at midnight
        e.clock.nowMs += 86_400_000L // tomorrow: the sweep keeps its fifth
        assertEquals(6, e.bank.balance().reserve)

        e.bank.earn(5, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 99) // the day's first minutes open the purse
        assertTrue(e.bank.open(11) is SpendResult.Started) // 5 soonest, then the 6
        assertEquals(0, e.bank.balance().reserve)

        val undone = e.service.undoCheckIn(saved.id)

        assertEquals(6, undone.owedMin)
        assertEquals(6, e.bank.balance().debt)
        assertEquals(0, e.bank.balance().reserve)
    }

    /** The faucet, closed: two full fill-spend-undo rounds end at twice the spent fifth owed, nothing gained. */
    @Test fun backfillSpendUndoLoopGainsNothing() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        val id = e.habit(reward = 30, anchor = yesterday)

        val first = e.service.checkIn(id, onDay = yesterday)
        assertEquals(6, e.bank.balance().reserve)
        assertEquals(6, e.bank.debitMetered(6)) // 10:00, the day is under way: the purse spends
        assertEquals(0, e.bank.balance().minutes)
        assertEquals(6, e.service.undoCheckIn(first.id).owedMin)

        val second = e.service.checkIn(id, onDay = yesterday)
        assertEquals(6, e.bank.balance().reserve)
        assertEquals(6, e.bank.debitMetered(6))
        val secondUndo = e.service.undoCheckIn(second.id)
        assertEquals(6, secondUndo.owedMin) // added to the first, never forgiven

        val b = e.bank.balance()
        assertEquals(12, b.debt)
        assertEquals(0, b.minutes)
        assertEquals(0, b.reserve)
    }

    /**
     * Cap-bound: with the purse already full the backfill keeps nothing, and its minutes stay in the
     * carry. Undoing it must owe nothing (nothing was ever paid out) and must drop that carried share
     * — the carry is a bare minutes counter, so a later sweep with room would otherwise mint the
     * fifth of a check-in that no longer exists.
     */
    @Test fun undoOfACapBoundBackfillOwsNothingAndDropsItsCarry() = runTest {
        val e = Env()
        e.settings.update { it.copy(rollingExpiryHours = 1, reserveMax = 20) }
        e.clock.set(LocalDateTime.of(2026, 3, 4, 9, 0))
        e.bank.earn(100, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 90) // dies at 10:00
        e.clock.set(LocalDateTime.of(2026, 3, 4, 10, 30))
        assertEquals(20, e.bank.balance().reserve) // its fifth, up to the cap

        e.bank.earn(30, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 91) // dies at 11:40
        e.clock.set(LocalDateTime.of(2026, 3, 4, 12, 0))
        val backfill = e.service.checkIn(e.habit(reward = 30, anchor = e.today.minusDays(1)), onDay = e.today.minusDays(1))
        assertEquals(20, e.bank.balance().reserve) // no room: the 30 stay in the carry

        // Free the purse, then undo the backfill before the carry can be paid out.
        assertEquals(20, e.bank.debitMetered(20))
        assertEquals(0, e.bank.balance().reserve)
        assertEquals(0, e.service.undoCheckIn(backfill.id).owedMin)

        // A later sweep with room mints its own lot's fifth only: the undone lot's carried 30 are gone.
        e.bank.earn(5, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 92) // dies at 13:00
        e.clock.set(LocalDateTime.of(2026, 3, 4, 13, 10))
        // carry = 30 (the undone lot) + 5 → a seventh, not a thirteenth.
        assertEquals(7, e.bank.balance().reserve)
        assertEquals(0, e.bank.balance().debt)
    }

    /**
     * A device-off night: three lots die before any balance read, so one sweep keeps a fifth of each.
     * Every row must name its own lot, or the undo of the middle one would find nothing and the undo
     * of the first would claim the whole batch.
     */
    @Test fun aBatchSweepKeepsAndTagsAFifthPerLot() = runTest {
        val e = Env()
        val thirty = e.habit(reward = 30)
        val fifteen = e.habit(reward = 15)
        val ten = e.habit(reward = 10)
        e.service.checkIn(thirty)
        e.service.checkIn(fifteen)
        e.service.checkIn(ten)
        val lots = e.ledger.rows.value.filter { it.kind == LedgerKind.EARN_HABIT }.map { it.id }
        // The detail page's estimate is total-based; per-lot threading must still add up to it.
        assertEquals(11, e.bank.salvagePreview().minutes)

        e.clock.set(LocalDateTime.of(2026, 3, 5, 10, 0)) // past midnight, no balance read in between
        assertEquals(11, e.bank.balance().reserve) // 55 wasted: the fifths add up to 6 + 3 + 2

        val kept = e.ledger.rows.value.filter { it.kind == LedgerKind.RESERVE }
        assertEquals(listOf(6, 3, 2), kept.map { it.minutes })
        assertEquals(lots, kept.map { it.sourceId }) // each row names the lot it kept minutes of
        assertEquals(11, e.bank.debitMetered(11)) // unlock legitimately, then spend the whole purse

        assertEquals(3, e.service.undoCheckIn(e.checkIns.rows.first { it.habitId == fifteen }.id).owedMin)
        assertEquals(6, e.service.undoCheckIn(e.checkIns.rows.first { it.habitId == thirty }.id).owedMin)
        assertEquals(2, e.service.undoCheckIn(e.checkIns.rows.first { it.habitId == ten }.id).owedMin)

        assertEquals(11, e.bank.balance().debt) // the whole spent salvage, and not a minute more
        assertEquals(0, e.bank.balance().reserve)
    }

    /**
     * The same batch with no room at all: every lot's fifth is refused and its minutes stay in the
     * carry. Undoing one owes nothing, and its carried share must leave with it.
     */
    @Test fun aCapBoundBatchOwesNothingAndDropsEachLotsCarry() = runTest {
        val e = Env()
        e.settings.update { it.copy(rollingExpiryHours = 1, reserveMax = 20) }
        e.bank.earn(100, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 90) // dies at 11:00, fills the purse
        e.clock.set(LocalDateTime.of(2026, 3, 4, 11, 30))
        assertEquals(20, e.bank.balance().reserve)

        val thirty = e.habit(reward = 30)
        val fifteen = e.habit(reward = 15)
        e.service.checkIn(thirty) // dies at 12:00 with the next two
        e.service.checkIn(fifteen)
        e.clock.set(LocalDateTime.of(2026, 3, 4, 12, 30))
        assertEquals(20, e.bank.balance().reserve) // no room: 45 stay in the carry

        assertEquals(20, e.bank.debitMetered(20))
        assertEquals(0, e.service.undoCheckIn(e.checkIns.rows.first { it.habitId == fifteen }.id).owedMin)

        // A later sweep with room pays the remaining 30's sixth, not the undone 15's third as well.
        e.bank.earn(6, LedgerKind.EARN_HABIT, OwnerKind.HABIT, 92) // dies at 13:30
        e.clock.set(LocalDateTime.of(2026, 3, 4, 13, 40))
        // carry = 30 (the undone lot's 15 are gone) + 6 → 7 of 36, not 9 of 51.
        assertEquals(7, e.bank.balance().reserve)
        assertEquals(0, e.bank.balance().debt)
    }

    @Test fun futureDayRejected() = runTest {
        val e = Env()
        val id = e.habit()

        val error = runCatching { e.service.checkIn(id, onDay = e.today.plusDays(1)) }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertEquals("Cannot check in for a future day", error?.message)
        assertTrue(e.checkIns.rows.isEmpty())
        assertEquals(0, e.bank.balance().minutes)
    }

    @Test fun backfillSkipsComebackButNextNormalCheckInKeepsIt() = runTest {
        val e = Env()
        val id = e.habit()
        val yesterday = e.today.minusDays(1)
        // An active day further back makes the backfill a comeback candidate, and keeps the next day's lapse alive.
        e.checkIns.insert(CheckInEntity(habitId = id, epochDay = e.today.minusDays(3).toEpochDay(),
            at = e.clock.now() - 3 * 86_400_000L, minutesEarned = 5))

        val backfill = e.service.checkInWithBonus(id, onDay = yesterday)
        assertEquals(0, backfill.bonus)

        e.clock.nowMs += 86_400_000L
        val normal = e.service.checkInWithBonus(id)
        assertTrue(normal.bonus > 0)
    }

    @Test fun daySummaryShowsBackfillOnlyOnItsDay() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        val id = e.habit(anchor = yesterday)

        e.service.checkIn(id, onDay = yesterday)

        assertTrue(e.service.daySummary(yesterday).single { it.habit.id == id }.complete)
        assertEquals(0, e.service.daySummary(e.today).single { it.habit.id == id }.done)
    }

    @Test fun allDoneBackfillMintsNoLump() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        e.settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val first = e.habit(reward = 5, anchor = yesterday)
        val second = e.habit(reward = 7, anchor = yesterday)

        e.service.checkInWithBonus(first, onDay = yesterday)
        e.service.checkInWithBonus(second, onDay = yesterday)

        assertEquals(0, e.ledger.rows.value.count { it.kind in setOf(LedgerKind.EARN_HABIT, LedgerKind.EARN_BONUS) })
        assertEquals(0, e.bank.netFor(OwnerKind.HABIT, -(yesterday.toEpochDay() + 1)))
        assertEquals(0, e.bank.balance().minutes)
        assertTrue(e.checkIns.rows.all { it.minutesEarned == 0 })
    }

    @Test fun allDoneBackfillNeverPaysFromANewDay() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        e.settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val first = e.habit(reward = 5, anchor = yesterday)
        val second = e.habit(reward = 7, anchor = yesterday)

        e.service.checkInWithBonus(first, onDay = yesterday)
        e.service.checkInWithBonus(second, onDay = yesterday)
        e.clock.advanceMin(25 * 60)
        // An extra row in an already closed day must not pay, even from a new day.
        e.service.checkInWithBonus(first, onDay = yesterday)

        assertEquals(0, e.bank.netFor(OwnerKind.HABIT, -(yesterday.toEpochDay() + 1)))
        assertEquals(0, e.ledger.rows.value.count { it.kind in setOf(LedgerKind.EARN_HABIT, LedgerKind.EARN_BONUS) })
    }

    @Test fun undoOfABackfillReversesNothing() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        e.settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val first = e.habit(reward = 5, anchor = yesterday)
        val second = e.habit(reward = 7, anchor = yesterday)

        e.service.checkInWithBonus(first, onDay = yesterday)
        val completing = e.service.checkInWithBonus(second, onDay = yesterday)
        e.service.undoCheckIn(completing.checkIn.id)

        assertEquals(0, e.bank.netFor(OwnerKind.HABIT, -(yesterday.toEpochDay() + 1)))
        assertEquals(0, e.ledger.rows.value.count { it.kind == LedgerKind.UNDO })
        assertEquals(0, e.bank.balance().minutes)
    }

    @Test fun extraBackfillAndItsUndoMintNothing() = runTest {
        val e = Env()
        val yesterday = e.today.minusDays(1)
        e.settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val first = e.habit(reward = 5, anchor = yesterday)
        val second = e.habit(reward = 7, anchor = yesterday)

        e.service.checkInWithBonus(first, onDay = yesterday)
        e.service.checkInWithBonus(second, onDay = yesterday)
        val overflow = e.service.checkInWithBonus(first, onDay = yesterday)
        e.service.undoCheckIn(overflow.checkIn.id)

        assertEquals(0, e.ledger.rows.value.count { it.kind in setOf(LedgerKind.EARN_HABIT, LedgerKind.EARN_BONUS) })
        assertEquals(0, e.ledger.rows.value.count { it.kind == LedgerKind.UNDO })
        assertEquals(0, e.bank.balance().minutes)
    }
}
