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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** A check-in result reports the "all done" lump sum its own tap credited, apart from its minutes. */
class DayBonusTest {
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
    private val ledger = FakeLedgerDao()
    private val settings = SettingsRepository(FakeSettingDao(), clock)
    private val bank = TimeBank(ledger, FakeSessionDao(), settings, clock, ChangeBus())
    private val service = HabitService(habits, checkIns, bank, clock, ChangeBus(), settings)

    private suspend fun habit(name: String): Long =
        habits.upsert(HabitEntity(name = name, iconKey = "check", colorArgb = 0,
            anchorEpochDay = LocalDate.of(2026, 3, 1).toEpochDay(), createdAt = clock.now()))

    @Test fun onlyTheCompletingTapReportsTheDayLump() = runTest {
        settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val a = habit("Meds")
        val b = habit("Dentes")

        val first = service.checkInWithBonus(a)
        assertEquals(0, first.dayBonus)
        assertEquals(0, first.checkIn.minutesEarned)

        clock.advanceMin(5)
        val second = service.checkInWithBonus(b)
        assertEquals(10, second.dayBonus) // two 5-minute habits, paid once as a lump
        assertEquals(0, second.checkIn.minutesEarned)
    }

    /** A pre-1970 clock must not push the lump onto id 0 or a positive value a check-in could own. */
    @Test fun aPreEpochClockKeepsTheLumpOnANegativeSource() = runTest {
        clock.set(LocalDateTime.of(1969, 12, 31, 10, 0))
        settings.update { it.copy(rewardMode = RewardMode.ALL_DONE) }
        val a = habit("Meds")
        val dentes = habit("Dentes")
        val first = service.checkInWithBonus(a)
        val second = service.checkInWithBonus(dentes)
        assertEquals(10, second.dayBonus)
        val lump = ledger.rows.value.single { it.minutes == 10 }
        val src = lump.sourceId
        assertTrue("lump source $src", src != null && src < 0)
        assertTrue("lump source $src vs check-ins ${first.checkIn.id}, ${second.checkIn.id}",
            src != 1L && src != first.checkIn.id && src != second.checkIn.id)
    }

    @Test fun perCheckInModeNeverReportsADayLump() = runTest {
        val a = habit("Meds")
        val r = service.checkInWithBonus(a)
        assertEquals(0, r.dayBonus)
        assertEquals(5, r.checkIn.minutesEarned)
    }
}
