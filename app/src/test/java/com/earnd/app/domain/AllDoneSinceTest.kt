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
import com.earnd.app.utc
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    private val settings = SettingsRepository(FakeSettingDao(), clock)
    private val bank = TimeBank(FakeLedgerDao(), FakeSessionDao(), settings, clock, ChangeBus())
    private val service = HabitService(habits, checkIns, bank, clock, ChangeBus(), settings)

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

    @Test fun undoingTheCompletingCheckInRecomputesToNull() = runTest {
        val a = habit("Meds")
        val saved = service.checkIn(a)
        clock.advanceMin(5)
        service.undoCheckIn(saved.id)

        assertNull(service.allDoneSince(today))
    }

    @Test fun undoThenRecompleteKeepsTheOriginalInstant() = runTest {
        val a = habit("Meds")
        val saved = service.checkIn(a) // 10:00, the day is closed and the instant pinned
        clock.advanceMin(5)
        service.undoCheckIn(saved.id)

        assertNull(service.allDoneSince(today)) // the day is not complete now
        clock.advanceMin(50) // 10:55
        service.checkIn(a)

        // The window restarts from the first completion, never from the re-completion.
        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 0)), service.allDoneSince(today))
    }

    @Test fun quantityCompletionInstantIsTheTapThatReachesTheTarget() = runTest {
        val h = habits.upsert(HabitEntity(name = "Agua", iconKey = "check", colorArgb = 0,
            targetQuantity = 2.0, anchorEpochDay = LocalDate.of(2026, 3, 1).toEpochDay(), createdAt = clock.now()))
        service.checkIn(h, quantity = 1.0)
        clock.advanceMin(5)
        service.checkIn(h, quantity = 1.0)

        assertEquals(utc(LocalDateTime.of(2026, 3, 4, 10, 5)), service.allDoneSince(today))
    }
}
