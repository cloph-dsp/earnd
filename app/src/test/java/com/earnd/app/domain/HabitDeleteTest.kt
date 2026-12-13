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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Deleting a habit hands its proof-photo names to the deleter, after the habit row itself is gone. */
class HabitDeleteTest {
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

    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
    private val habits = InMemoryHabitDao()
    private val checkIns = InMemoryCheckInDao()
    private val settings = SettingsRepository(FakeSettingDao(), clock)
    private val bank = TimeBank(FakeLedgerDao(), FakeSessionDao(), settings, clock, ChangeBus())

    private val deleted = mutableListOf<String>()
    private val habitGoneAtCall = mutableListOf<Boolean>()
    private var targetId = -1L
    private val service = HabitService(habits, checkIns, bank, clock, ChangeBus(), settings,
        photoDeleter = { name ->
            deleted += name
            habitGoneAtCall += habits.rows.none { it.id == targetId }
        })

    private suspend fun habitWithPhotos(vararg photos: String?): Long {
        val id = habits.upsert(HabitEntity(name = "Meds", iconKey = "check", colorArgb = 0,
            anchorEpochDay = LocalDate.of(2026, 3, 1).toEpochDay(), createdAt = clock.now()))
        targetId = id
        photos.forEachIndexed { i, photo ->
            checkIns.insert(CheckInEntity(habitId = id, epochDay = LocalDate.of(2026, 3, 4).toEpochDay(),
                at = clock.now() + i, photoPath = photo, minutesEarned = 0))
        }
        return id
    }

    @Test fun deleteHandsPhotoNamesToDeleterAfterHabitRowIsGone() = runTest {
        val id = habitWithPhotos("a.jpg", null, "b.jpg")

        service.delete(id)

        assertEquals(listOf("a.jpg", "b.jpg"), deleted)
        assertEquals(listOf(true, true), habitGoneAtCall)
        assertTrue(habits.rows.none { it.id == id })
    }

    @Test fun deleteSucceedsWhenDeleterIsNull() = runTest {
        val id = habitWithPhotos("a.jpg")
        val noDeleter = HabitService(habits, checkIns, bank, clock, ChangeBus(), settings)

        noDeleter.delete(id)

        assertTrue(habits.rows.none { it.id == id })
        assertEquals(emptyList<String>(), deleted)
    }

    @Test fun deleteContinuesWhenDeleterThrowsOnFirstPhoto() = runTest {
        val id = habitWithPhotos("a.jpg", "b.jpg")
        val calls = mutableListOf<String>()
        val throwing = HabitService(habits, checkIns, bank, clock, ChangeBus(), settings,
            photoDeleter = { name ->
                calls += name
                if (name == "a.jpg") throw RuntimeException("boom")
            })

        throwing.delete(id)

        assertEquals(listOf("a.jpg", "b.jpg"), calls)
        assertTrue(habits.rows.none { it.id == id })
    }

    @Test fun deleteUnknownHabitCallsNoDeleter() = runTest {
        habitWithPhotos("a.jpg")

        service.delete(9999L)

        assertEquals(emptyList<String>(), deleted)
        assertTrue(habits.rows.any { it.id == targetId })
    }
}
