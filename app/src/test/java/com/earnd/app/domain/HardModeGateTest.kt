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
import com.earnd.app.data.entity.ScheduleKind
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Hard mode on a TIMES_PER_WEEK habit: due-ness follows the weekly quota, and lowering the quota while owed is blocked. */
class HardModeGateTest {
    private class InMemoryCheckInDao : CheckInDao {
        val rows = mutableListOf<CheckInEntity>()
        private var nextId = 1L

        override fun observeForDay(epochDay: Long) = flowOf(rows.filter { it.epochDay == epochDay })
        override suspend fun forDay(epochDay: Long) = rows.filter { it.epochDay == epochDay }
        override suspend fun forHabitBetween(habitId: Long, fromDay: Long, toDay: Long) =
            rows.filter { it.habitId == habitId && it.epochDay in fromDay..toDay }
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

    // Friday 2026-03-06: Mon 03-02 .. Thu 03-05 are the days before today in this week.
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 6, 10, 0))
    private val habits = InMemoryHabitDao()
    private val checkIns = InMemoryCheckInDao()
    private val settings = SettingsRepository(FakeSettingDao(), clock)
    private val bank = TimeBank(FakeLedgerDao(), FakeSessionDao(), settings, clock, ChangeBus())
    private val service = HabitService(habits, checkIns, bank, clock, ChangeBus(), settings)

    private suspend fun flexHabit(perWeek: Int = 3, vararg doneDays: LocalDate): HabitEntity {
        settings.update { it.copy(hardMode = true) }
        val id = habits.upsert(
            HabitEntity(
                name = "Gym", iconKey = "check", colorArgb = 0,
                anchorEpochDay = LocalDate.of(2026, 3, 2).toEpochDay(), createdAt = clock.now(),
                scheduleKind = ScheduleKind.TIMES_PER_WEEK, timesPerWeek = perWeek,
            ),
        )
        doneDays.forEach { day ->
            checkIns.insert(CheckInEntity(habitId = id, epochDay = day.toEpochDay(), at = clock.now(), minutesEarned = 5))
        }
        return habits.get(id) ?: error("missing habit")
    }

    @Test fun quotaMetIsNotDueTodaySoNothingIsBlocked() = runTest {
        // 3 of 3 done Mon-Wed: not due on Friday, even though nothing was done today.
        val h = flexHabit(3, LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 3), LocalDate.of(2026, 3, 4))

        assertFalse(service.hardModeBlocks(h))
        assertFalse(service.hardModeBlocksEdit(h, h.copy(timesPerWeek = 2)))
    }

    @Test fun quotaNotMetBlocksLoweringButAllowsRaisingAndRenaming() = runTest {
        // 2 of 3 done: still due today, and lowering to 2 would meet the quota without doing today.
        val h = flexHabit(3, LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 3))

        assertTrue(service.hardModeBlocks(h))
        assertTrue(service.hardModeBlocksEdit(h, h.copy(timesPerWeek = 2)))
        assertFalse(service.hardModeBlocksEdit(h, h.copy(timesPerWeek = 4)))
        assertFalse(service.hardModeBlocksEdit(h, h.copy(name = "Renamed")))
    }

    @Test fun dailyHabitNotDoneTodayStillBlocks() = runTest {
        settings.update { it.copy(hardMode = true) }
        val id = habits.upsert(
            HabitEntity(
                name = "Daily", iconKey = "check", colorArgb = 0,
                anchorEpochDay = LocalDate.of(2026, 3, 2).toEpochDay(), createdAt = clock.now(),
            ),
        )
        val h = habits.get(id) ?: error("missing habit")

        assertTrue(service.hardModeBlocks(h))
        checkIns.insert(CheckInEntity(habitId = id, epochDay = LocalDate.of(2026, 3, 6).toEpochDay(), at = clock.now(), minutesEarned = 5))
        assertFalse(service.hardModeBlocks(h))
    }
}
