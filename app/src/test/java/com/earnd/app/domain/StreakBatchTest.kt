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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** P-R2: streaks() is equivalent to the per-habit streak/activeStreak but costs exactly one between() read. */
class StreakBatchTest {
    private class CountingCheckInDao : CheckInDao {
        val rows = mutableListOf<CheckInEntity>()
        var betweenCalls = 0
        var forHabitBetweenCalls = 0
        private var nextId = 1L

        override fun observeForDay(epochDay: Long) = flowOf(rows.filter { it.epochDay == epochDay })
        override suspend fun forDay(epochDay: Long) = rows.filter { it.epochDay == epochDay }
        override suspend fun forHabitBetween(habitId: Long, fromDay: Long, toDay: Long): List<CheckInEntity> {
            forHabitBetweenCalls++
            return rows.filter { it.habitId == habitId && it.epochDay in fromDay..toDay }
        }
        override suspend fun between(fromDay: Long, toDay: Long): List<CheckInEntity> {
            betweenCalls++
            return rows.filter { it.epochDay in fromDay..toDay }
        }
        override suspend fun forHabitDay(habitId: Long, epochDay: Long) =
            rows.filter { it.habitId == habitId && it.epochDay == epochDay }
        override suspend fun insert(c: CheckInEntity): Long {
            val n = c.copy(id = nextId++); rows += n; return n.id
        }
        override suspend fun get(id: Long): CheckInEntity? = rows.firstOrNull { it.id == id }
        override suspend fun deleteById(id: Long) { rows.removeAll { it.id == id } }
        override suspend fun photoPathsOf(habitId: Long): List<String> =
            rows.filter { it.habitId == habitId }.mapNotNull { it.photoPath?.takeIf { p -> p.isNotEmpty() } }
    }

    private class InMemoryHabitDao : HabitDao {
        val rows = mutableListOf<HabitEntity>()
        override fun observeActive() = flowOf(rows.filterNot { it.archived })
        override fun observeArchived() = flowOf(rows.filter { it.archived })
        override suspend fun get(id: Long): HabitEntity? = rows.firstOrNull { it.id == id }
        override suspend fun all() = rows.toList()
        override suspend fun active() = rows.filterNot { it.archived }
        override suspend fun upsert(h: HabitEntity): Long {
            val n = if (h.id == 0L) h.copy(id = (rows.maxOfOrNull { it.id } ?: 0L) + 1L) else h
            rows.removeAll { it.id == n.id }; rows += n; return n.id
        }
        override suspend fun archive(id: Long) { rows.replaceAll { if (it.id == id) it.copy(archived = true) else it } }
        override suspend fun unarchive(id: Long) { rows.replaceAll { if (it.id == id) it.copy(archived = false) else it } }
        override suspend fun setSortOrder(id: Long, sortOrder: Int) {
            rows.replaceAll { if (it.id == id) it.copy(sortOrder = sortOrder) else it }
        }
        override suspend fun nextSortOrder() = rows.size
        override suspend fun delete(h: HabitEntity) { rows.removeAll { it.id == h.id } }
    }

    private val today = LocalDate.of(2026, 3, 10)
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 10, 10, 0))
    private val habits = InMemoryHabitDao()
    private val checkIns = CountingCheckInDao()
    private val settings = SettingsRepository(FakeSettingDao(), clock)
    private val bank = TimeBank(FakeLedgerDao(), FakeSessionDao(), settings, clock, ChangeBus())
    private val service = HabitService(habits, checkIns, bank, clock, ChangeBus(), settings)

    private suspend fun seed(h: HabitEntity, vararg days: Pair<LocalDate, Int>): HabitEntity {
        val id = habits.upsert(h)
        days.forEach { (day, n) ->
            repeat(n) {
                checkIns.insert(CheckInEntity(habitId = id, epochDay = day.toEpochDay(), at = clock.now() + it, minutesEarned = 5))
            }
        }
        return habits.get(id)!!
    }

    @Test fun batchedMatchesPerHabitWithOneQuery() = runTest {
        fun d(day: Int) = LocalDate.of(2026, 3, day)
        // Complete 8th+9th, partial (1 of 2) today: strict run stops at yesterday's miss? today unfinished does not break.
        val strict = seed(
            HabitEntity(name = "s", iconKey = "x", colorArgb = 0, timesPerDay = 1, anchorEpochDay = d(1).toEpochDay(), createdAt = clock.now()),
            d(8) to 1, d(9) to 1, d(10) to 1,
        )
        // 1 of 2 per day for 3 days: strict 0, active 3.
        val partial = seed(
            HabitEntity(name = "p", iconKey = "x", colorArgb = 0, timesPerDay = 2, anchorEpochDay = d(1).toEpochDay(), createdAt = clock.now()),
            d(8) to 1, d(9) to 1, d(10) to 1,
        )
        val empty = seed(HabitEntity(name = "e", iconKey = "x", colorArgb = 0, anchorEpochDay = d(1).toEpochDay(), createdAt = clock.now()))
        val all = listOf(strict, partial, empty)

        checkIns.betweenCalls = 0
        val got = service.streaks(all, today)
        assertEquals(1, checkIns.betweenCalls)
        assertEquals(0, checkIns.forHabitBetweenCalls)

        for (h in all) {
            val expect = service.streak(h.id, today) to service.activeStreak(h.id, today)
            assertEquals("habit ${h.id}", expect, got[h.id])
        }
        assertEquals(3 to 3, got[strict.id])
        assertEquals(0 to 3, got[partial.id])
        assertEquals(0 to 0, got[empty.id])
    }

    @Test fun batchedEmptyListReadsNothing() = runTest {
        checkIns.betweenCalls = 0
        assertEquals(emptyMap<Long, Pair<Int, Int>>(), service.streaks(emptyList(), today))
        assertEquals(0, checkIns.betweenCalls)
    }
}
