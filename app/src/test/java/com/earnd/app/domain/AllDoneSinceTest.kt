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
import com.earnd.app.data.entity.RewardMode
import com.earnd.app.utc
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** The all-done window starts at the first instant the day was closed and is not moved afterwards. */
class AllDoneSinceTest {
    private class InMemoryCheckInDao : CheckInDao {
        val rows = mutableListOf<CheckInEntity>()
        private var nextId = 1L

        override fun observeForDay(epochDay: Long) = flowOf(rows.filter { it.epochDay == epochDay })
        override suspend fun forDay(epochDay: Long) = rows.filter { it.epochDay == epochDay }
        override suspend fun forHabitBetween(habitId: Long, fromDay: Long, toDay: Long) =
            rows.filter { it.habitId == habitId && it.epochDay in fromDay..toDay }
        override suspend fun countFor(habitId: Long, epochDay: Long) =
            rows.count { it.habitId == habitId && it.epochDay == epochDay }
        override suspend fun between(fromDay: Long, toDay: Long) = rows.filter { it.epochDay in fromDay..toDay }
        override suspend fun forHabitDay(habitId: Long, epochDay: Long) =
            rows.filter { it.habitId == habitId && it.epochDay == epochDay }
        override suspend fun insert(c: CheckInEntity): Long {
            val n = c.copy(id = nextId++)
            rows += n
            return n.id
        }
        override suspend fun get(id: Long): CheckInEntity? = rows.firstOrNull { it.id == id }
        override suspend fun deleteById(id: Long) { rows.removeAll { it.id == id } }
        override suspend fun photoPathsOf(habitId: Long): List<String> =
            rows.filter { it.habitId == habitId }.mapNotNull { it.photoPath?.takeIf { p -> p.isNotEmpty() } }
    }

    private class InMemoryHabitDao : HabitDao {
        val rows = mutableListOf<HabitEntity>()
        private var nextId = 1L

        override fun observeActive() = flowOf(rows.filterNot { it.archived })
        override fun observeArchived() = flowOf(rows.filter { it.archived })
        override suspend fun get(id: Long): HabitEntity? = rows.firstOrNull { it.id == id }
        override suspend fun all() = rows.toList()
        override suspend fun active() = rows.filterNot { it.archived }
        override suspend fun upsert(h: HabitEntity): Long {
            val n = h.copy(id = nextId++)
            rows += n
            return n.id
        }
        override suspend fun archive(id: Long) { rows.replaceAll { if (it.id == id) it.copy(archived = true) else it } }
        override suspend fun unarchive(id: Long) { rows.replaceAll { if (it.id == id) it.copy(archived = false) else it } }
        override suspend fun setSortOrder(id: Long, sortOrder: Int) {
            rows.replaceAll { if (it.id == id) it.copy(sortOrder = sortOrder) else it }
        }
        override suspend fun nextSortOrder() = rows.size
        override suspend fun delete(h: HabitEntity) { rows.removeAll { it.id == h.id } }
    }

    private val today = LocalDate.of(2026, 3, 4)
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
    private val habits = InMemoryHabitDao()
    private val checkIns = InMemoryCheckInDao()
    private val settingDao = FakeSettingDao()
    private val settings = SettingsRepository(settingDao, clock)
    private val bank = TimeBank(FakeLedgerDao(), FakeSessionDao(), settings, clock, ChangeBus())
    private val service = HabitService(habits, checkIns, bank, clock, ChangeBus(), settings)

    private fun anchorKey(day: LocalDate) = "raw.alldone.anchor.${day.toEpochDay()}"
    private fun anchorRow(day: LocalDate) = settingDao.rows.value[anchorKey(day)]
    private val dayEnd = utc(LocalDateTime.of(2026, 3, 5, 0, 0))

    private suspend fun habit(name: String, timesPerDay: Int = 1, bonus: Boolean = false): Long =
        habits.upsert(HabitEntity(name = name, iconKey = "check", colorArgb = 0, timesPerDay = timesPerDay,
            bonus = bonus, anchorEpochDay = LocalDate.of(2026, 3, 1).toEpochDay(), createdAt = clock.now()))

    @Test fun timestampIsTheCompletingCheckIn() = runTest {
        val a = habit("Meds")
        val b = habit("Dentes")
        service.checkIn(a)
        clock.advanceMin(5)
        service.checkIn(b)

        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 5)), service.allDoneSince(today))
    }

    @Test fun aBonusCheckInAloneDoesNotCloseTheDay() = runTest {
        habit("Extra", bonus = true)
        service.checkIn(habits.rows.first().id)

        assertNull(service.allDoneSince(today))
    }

    @Test fun overflowTapAfterCompletionDoesNotMoveTheTimestamp() = runTest {
        val a = habit("Meds")
        service.checkIn(a)
        clock.advanceMin(5)
        service.checkIn(a) // a second tap on a one-a-day habit: overflow, not a new completion

        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 0)), service.allDoneSince(today))
    }

    @Test fun undoDoesNotRefundTheBoughtWindow() = runTest {
        val a = habit("Meds")
        val saved = service.checkIn(a) // 10:00, the day is closed and the window bought
        clock.advanceMin(5)
        service.undoCheckIn(saved.id)

        // The day is not complete now, but the window was bought: it is neither refunded nor restarted.
        val since = service.allDoneSince(today)
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 0)), since)
        assertTrue(AllDoneWindow.open(since, clock.now(), 60, dayEnd))

        clock.advanceMin(50) // 10:55
        service.checkIn(a)
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 0)), service.allDoneSince(today))
    }

    @Test fun addingAHabitMidWindowKeepsTheAnchor() = runTest {
        val a = habit("Meds")
        service.checkIn(a)
        clock.advanceMin(5)
        habit("Dentes") // added after completion: the day is no longer complete

        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 0)), service.allDoneSince(today))
    }

    @Test fun quantityCompletionInstantIsTheTapThatReachesTheTarget() = runTest {
        val h = habits.upsert(HabitEntity(name = "Agua", iconKey = "check", colorArgb = 0,
            targetQuantity = 2.0, anchorEpochDay = LocalDate.of(2026, 3, 1).toEpochDay(), createdAt = clock.now()))
        service.checkIn(h, quantity = 1.0)
        clock.advanceMin(5)
        service.checkIn(h, quantity = 1.0)

        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 5)), service.allDoneSince(today))
        assertEquals(0, service.daySummary(today).single().overEarned) // quantity habits earn once
    }

    private suspend fun legacyCheckIn(habitId: Long, at: LocalDateTime, minutes: Int = 5) =
        checkIns.insert(CheckInEntity(habitId = habitId, epochDay = today.toEpochDay(), at = utc(at), minutesEarned = minutes))

    @Test fun legacyCompleteDayPinsTheWalkInstant() = runTest {
        val a = habit("Meds")
        val b = habit("Dentes")
        legacyCheckIn(a, LocalDateTime.of(2026, 3, 4, 9, 0))
        legacyCheckIn(b, LocalDateTime.of(2026, 3, 4, 9, 30))

        val closedAt = utc(LocalDateTime.of(2026, 3, 4, 9, 30))
        assertEquals(closedAt, service.allDoneSince(today))
        assertEquals(closedAt.toString(), anchorRow(today)) // pinned for the next reader
    }

    @Test fun incompleteLegacyDayHasNoWindowAndNoPin() = runTest {
        val a = habit("Meds")
        habit("Dentes")
        legacyCheckIn(a, LocalDateTime.of(2026, 3, 4, 9, 0))

        assertNull(service.allDoneSince(today))
        assertNull(anchorRow(today))
    }

    @Test fun remoteCheckInWithoutCreditBuysNoWindow() = runTest {
        settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val a = habit("Meds")
        val b = habit("Dentes")
        service.checkInWithBonus(a, creditBank = false)
        clock.advanceMin(5)
        service.checkInWithBonus(b, creditBank = false)

        // The day is complete but the wallet was never credited, so neither the pin nor the walk may buy it.
        assertNull(service.allDoneSince(today))
        assertNull(anchorRow(today))
    }

    @Test fun perCheckInRemoteCheckInsBuyNoWindow() = runTest {
        // PER_CHECKIN is the default. A remote check-in credits no minutes, so a complete day
        // has still paid the wallet nothing.
        val a = habit("Meds")
        val b = habit("Dentes")
        service.checkInWithBonus(a, creditBank = false)
        clock.advanceMin(5)
        service.checkInWithBonus(b, creditBank = false)

        assertNull(service.allDoneSince(today))
        assertNull(anchorRow(today))
    }

    @Test fun perCheckInBonusCreditDoesNotBackdateTheWindow() = runTest {
        val core = habit("Meds")
        val extra = habit("Extra", bonus = true)
        clock.set(LocalDateTime.of(2026, 3, 4, 8, 0))
        service.checkInWithBonus(core, creditBank = false) // remote: the day closes, nothing is paid
        clock.set(LocalDateTime.of(2026, 3, 4, 10, 0))
        service.checkInWithBonus(extra) // the first tap that credits the wallet

        // Complete at 08:00 but unpaid: the window must not open before the paying tap.
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 0)), service.allDoneSince(today))
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 0)).toString(), anchorRow(today))
    }

    @Test fun allDoneLateLumpAnchorsAtThePayingTap() = runTest {
        settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val a = habit("Meds")
        val b = habit("Dentes")
        clock.set(LocalDateTime.of(2026, 3, 4, 8, 0))
        service.checkInWithBonus(a, creditBank = false)
        clock.set(LocalDateTime.of(2026, 3, 4, 9, 0))
        service.checkInWithBonus(b, creditBank = false) // remote: complete, lump unpaid
        clock.set(LocalDateTime.of(2026, 3, 4, 10, 0))
        service.checkInWithBonus(a) // duplicate local tap pays the late lump

        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 0)), service.allDoneSince(today))
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 0)).toString(), anchorRow(today))
    }

    @Test fun zeroRewardAllDoneDayStillPaysTheFlatLump() = runTest {
        settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val a = habits.upsert(HabitEntity(name = "Meds", iconKey = "check", colorArgb = 0, rewardMinutes = 0,
            anchorEpochDay = LocalDate.of(2026, 3, 1).toEpochDay(), createdAt = clock.now()))
        val b = habits.upsert(HabitEntity(name = "Dentes", iconKey = "check", colorArgb = 0, rewardMinutes = 0,
            anchorEpochDay = LocalDate.of(2026, 3, 1).toEpochDay(), createdAt = clock.now()))
        service.checkIn(a)
        clock.advanceMin(5)
        service.checkIn(b)

        // The lump is flat whatever the habits are worth, so a complete zero-value day still pays and
        // buys its window (deliberate: closing the day is the reward).
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 5)), service.allDoneSince(today))
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 5)).toString(), anchorRow(today))
        assertEquals(ALL_DONE_BONUS_MIN, 10)
    }

    @Test fun localAllDoneCompletionBuysTheWindow() = runTest {
        settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val a = habit("Meds")
        val b = habit("Dentes")
        service.checkIn(a)
        clock.advanceMin(5)
        service.checkIn(b)

        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 5)), service.allDoneSince(today))
    }

    @Test fun firstPinWinsOverALaterCompletion() = runTest {
        // A concurrent first writer (or an earlier app run) owns the row. The fake is single-threaded,
        // so this proves insert-if-absent does not overwrite; Room's IGNORE conflict is not exercised here.
        val seeded = utc(LocalDateTime.of(2026, 3, 4, 9, 0))
        settings.rawPut("alldone.anchor.${today.toEpochDay()}", seeded.toString())
        val a = habit("Meds")
        service.checkIn(a)

        assertEquals(seeded.toString(), anchorRow(today))
        assertEquals(seeded, service.allDoneSince(today))
    }

    @Test fun anchorsOlderThanThirtyDaysArePruned() = runTest {
        for (back in 40L downTo 1L) settings.rawPut("alldone.anchor.${today.minusDays(back).toEpochDay()}", "0")
        val a = habit("Meds")
        service.checkIn(a)

        // Keep window is inclusive: exactly 30 days old survives, 31 does not.
        assertNotNull(anchorRow(today.minusDays(30)))
        assertNull(anchorRow(today.minusDays(31)))
        assertNotNull(anchorRow(today))
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 0)), service.allDoneSince(today))
    }

    @Test fun overflowTapIsReportedAsOverEarned() = runTest {
        val a = habit("Meds")
        service.checkIn(a) // 5 min, the daily target
        clock.advanceMin(5)
        service.checkIn(a) // overflow, capped at ceil(1 * 5 / 2) = +3 min

        val day = service.daySummary(today).single()
        assertEquals(2, day.done)
        assertEquals(3, day.overEarned)
    }
}
