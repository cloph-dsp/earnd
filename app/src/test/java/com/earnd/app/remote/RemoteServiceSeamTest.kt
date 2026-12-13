package com.earnd.app.remote

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.CheckInDao
import com.earnd.app.data.dao.HabitDao
import com.earnd.app.data.dao.TaskDao
import com.earnd.app.data.dao.TaskSubCount
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.TaskEntity
import com.earnd.app.domain.ChangeBus
import com.earnd.app.domain.HabitService
import com.earnd.app.domain.MutexTransactor
import com.earnd.app.domain.TaskService
import com.earnd.app.domain.TimeBank
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Pins the real-service contracts `ServiceRemoteBackend` relies on (D19), which the
 * dispatcher's `FakeBackend` only mimics: remote check-ins/completions must not pay the bank,
 * while spawning and saving still run the real transforms.
 */
class RemoteServiceSeamTest {

    // Upsert replaces by id (an existing id overwrites its row) — unlike AllDoneSinceTest's
    // append-upsert, which would duplicate rows on every service update.
    private class InMemoryHabitDao : HabitDao {
        val rows = mutableListOf<HabitEntity>()
        private var nextId = 1L

        override fun observeActive() = flowOf(rows.filterNot { it.archived }.sortedWith(byOrder))
        override fun observeArchived() = flowOf(rows.filter { it.archived }.sortedWith(byOrder))
        override suspend fun get(id: Long): HabitEntity? = rows.firstOrNull { it.id == id }
        override suspend fun all() = rows.sortedWith(byOrder)
        override suspend fun active() = rows.filterNot { it.archived }.sortedWith(byOrder)
        override suspend fun upsert(h: HabitEntity): Long {
            if (h.id == 0L) {
                val n = h.copy(id = nextId++)
                rows += n
                return n.id
            }
            val i = rows.indexOfFirst { it.id == h.id }
            if (i >= 0) rows[i] = h else rows += h
            return h.id
        }
        override suspend fun archive(id: Long) { rows.replaceAll { if (it.id == id) it.copy(archived = true) else it } }
        override suspend fun unarchive(id: Long) { rows.replaceAll { if (it.id == id) it.copy(archived = false) else it } }
        override suspend fun setSortOrder(id: Long, sortOrder: Int) {
            rows.replaceAll { if (it.id == id) it.copy(sortOrder = sortOrder) else it }
        }
        override suspend fun nextSortOrder() = (rows.maxOfOrNull { it.sortOrder } ?: -1) + 1
        override suspend fun delete(h: HabitEntity) { rows.removeAll { it.id == h.id } }

        private companion object { val byOrder = compareBy<HabitEntity>({ it.sortOrder }, { it.id }) }
    }

    private class InMemoryCheckInDao : CheckInDao {
        val rows = mutableListOf<CheckInEntity>()
        private var nextId = 1L

        override fun observeForDay(epochDay: Long) = flowOf(forDaySync(epochDay))
        override suspend fun forDay(epochDay: Long) = forDaySync(epochDay)
        override suspend fun forHabitBetween(habitId: Long, fromDay: Long, toDay: Long) =
            rows.filter { it.habitId == habitId && it.epochDay in fromDay..toDay }.sortedBy { it.at }
        override suspend fun countFor(habitId: Long, epochDay: Long) =
            rows.count { it.habitId == habitId && it.epochDay == epochDay }
        override suspend fun between(fromDay: Long, toDay: Long) =
            rows.filter { it.epochDay in fromDay..toDay }.sortedBy { it.at }
        override suspend fun forHabitDay(habitId: Long, epochDay: Long) =
            rows.filter { it.habitId == habitId && it.epochDay == epochDay }.sortedBy { it.at }
        override suspend fun photoPathsOf(habitId: Long): List<String> =
            rows.filter { it.habitId == habitId }.mapNotNull { it.photoPath?.takeIf { p -> p.isNotEmpty() } }
        override suspend fun insert(c: CheckInEntity): Long {
            val n = c.copy(id = nextId++)
            rows += n
            return n.id
        }
        override suspend fun get(id: Long): CheckInEntity? = rows.firstOrNull { it.id == id }
        override suspend fun deleteById(id: Long) { rows.removeAll { it.id == id } }

        private fun forDaySync(epochDay: Long) = rows.filter { it.epochDay == epochDay }.sortedBy { it.at }
    }

    private class InMemoryTaskDao : TaskDao {
        val rows = mutableListOf<TaskEntity>()
        private var nextId = 1L

        override fun observeOpen() = flowOf(openSync())
        override fun observeCompleted(limit: Int) = flowOf(
            rows.filter { it.parentId == null && it.completedAt != null }
                .sortedByDescending { it.completedAt }.take(limit),
        )
        override fun observeSubtasks(parentId: Long) = flowOf(subtasksSync(parentId))
        override fun observeSubCounts() = flowOf(
            rows.filter { it.parentId != null }.groupBy { it.parentId!! }
                .map { (id, l) -> TaskSubCount(id, l.size, l.count { it.completedAt != null }) },
        )
        override suspend fun subtasks(parentId: Long) = subtasksSync(parentId)
        override suspend fun get(id: Long): TaskEntity? = rows.firstOrNull { it.id == id }
        override suspend fun open() = openSync()
        override suspend fun openRecurringDueBefore(epochDay: Long) = rows.filter {
            it.parentId == null && it.completedAt == null && it.repeatRule != null &&
                it.dueEpochDay != null && it.dueEpochDay!! < epochDay
        }
        override suspend fun nextOpenInSeries(seriesId: Long, afterDay: Long): TaskEntity? =
            rows.filter {
                it.seriesId == seriesId && it.completedAt == null && it.parentId == null &&
                    it.dueEpochDay != null && it.dueEpochDay!! > afterDay
            }.minByOrNull { it.dueEpochDay!! }
        override suspend fun upsert(t: TaskEntity): Long {
            if (t.id == 0L) {
                val n = t.copy(id = nextId++)
                rows += n
                return n.id
            }
            val i = rows.indexOfFirst { it.id == t.id }
            if (i >= 0) rows[i] = t else rows += t
            return t.id
        }
        override suspend fun deleteById(id: Long) { rows.removeAll { it.id == id } }

        private fun openSync() = rows.filter { it.parentId == null && it.completedAt == null }
            .sortedWith(
                compareBy<TaskEntity>({ it.dueEpochDay == null }, { it.dueEpochDay }, { it.dueMinuteOfDay },
                    { it.sortOrder }, { it.id }),
            )
        private fun subtasksSync(parentId: Long) =
            rows.filter { it.parentId == parentId }.sortedWith(compareBy<TaskEntity>({ it.sortOrder }, { it.id }))
    }

    private val today = LocalDate.of(2026, 3, 4)
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
    private val habitDao = InMemoryHabitDao()
    private val checkInDao = InMemoryCheckInDao()
    private val taskDao = InMemoryTaskDao()
    private val ledger = FakeLedgerDao()
    private val settings = SettingsRepository(FakeSettingDao(), clock)
    private val tx = MutexTransactor()
    private val bank = TimeBank(ledger, FakeSessionDao(), settings, clock, ChangeBus(), tx)
    private val habitsSvc = HabitService(habitDao, checkInDao, bank, clock, ChangeBus(), settings, tx)
    private val tasksSvc = TaskService(taskDao, bank, settings, clock, ChangeBus(), tx)

    private suspend fun habit(name: String): Long = habitsSvc.save(
        HabitEntity(
            name = name, iconKey = "check", colorArgb = 0,
            anchorEpochDay = today.toEpochDay(), createdAt = clock.now(),
        ),
    )

    private fun earnTaskRows() = ledger.rows.value.count { it.kind == LedgerKind.EARN_TASK }

    // Pin 1 — ServiceRemoteBackend.checkIn passes creditBank = false: the row is saved earning
    // nothing and the ledger/balance stay untouched (bounds FakeBackend's always-5 drift).
    @Test fun remoteCheckInSavesZeroMinutesAndLeavesLedgerUntouched() = runTest {
        val id = habit("Meds")
        val balanceBefore = bank.balance().minutes

        val saved = habitsSvc.checkIn(id, creditBank = false)

        assertEquals(0, saved.minutesEarned)
        assertEquals(0, checkInDao.get(saved.id)?.minutesEarned)
        assertTrue(ledger.rows.value.isEmpty())
        assertEquals(balanceBefore, bank.balance().minutes)
    }

    // Pin 1 control — the same tap with creditBank = true does earn.
    @Test fun localCheckInControlEarnsMinutes() = runTest {
        val id = habit("Meds")

        val saved = habitsSvc.checkIn(id, creditBank = true)

        assertTrue(saved.minutesEarned > 0)
        assertEquals(
            saved.minutesEarned,
            ledger.rows.value.filter { it.kind == LedgerKind.EARN_HABIT }.sumOf { it.minutes },
        )
    }

    // Pin 2 — ServiceRemoteBackend.completeTask passes creditBank = false: a repeating task
    // still spawns its next occurrence and the original completes, but no EARN_TASK is written.
    @Test fun remoteCompleteRepeatingSpawnsNextWithoutPaying() = runTest {
        val id = tasksSvc.save(
            TaskEntity(
                title = "Water plants", dueEpochDay = today.toEpochDay(), repeatRule = "FREQ=DAILY",
                rewardMinutes = 20, createdAt = clock.now(),
            ),
        )

        val next = tasksSvc.complete(id, creditBank = false)

        assertNotNull(next)
        assertNull(next!!.completedAt)
        assertTrue(next.id != id)
        assertEquals(id, next.seriesId)
        assertEquals(today.toEpochDay() + 1, next.dueEpochDay)
        assertEquals(2, next.repeatOccurrence)
        assertEquals(clock.now(), taskDao.get(id)?.completedAt)
        assertEquals(0, earnTaskRows())
    }

    // Pin 2 control — the same completion with creditBank = true does pay.
    @Test fun localCompleteControlPaysEarnTask() = runTest {
        val id = tasksSvc.save(
            TaskEntity(
                title = "Water plants", dueEpochDay = today.toEpochDay(), repeatRule = "FREQ=DAILY",
                rewardMinutes = 20, createdAt = clock.now(),
            ),
        )

        tasksSvc.complete(id, creditBank = true)

        assertTrue(earnTaskRows() > 0)
    }

    // Pin 2 control — a non-repeating remote completion returns no next occurrence.
    @Test fun remoteCompleteNonRepeatingReturnsNull() = runTest {
        val id = tasksSvc.save(
            TaskEntity(title = "One-off", rewardMinutes = 20, createdAt = clock.now()),
        )

        val next = tasksSvc.complete(id, creditBank = false)

        assertNull(next)
        assertEquals(clock.now(), taskDao.get(id)?.completedAt)
        assertEquals(0, earnTaskRows())
    }

    // Pin 3 — the saveSettings CAS shape over real SettingsRepository.update: an expected-match
    // applies, a mismatch leaves the current settings untouched and the applied-flag false.
    @Test fun settingsCasPatternAppliesOnlyOnMatch() = runTest {
        val expected = settings.current()
        val updated = expected.copy(defaultHabitRewardMin = expected.defaultHabitRewardMin + 2)

        var applied = false
        settings.update { cur -> if (cur == expected) updated.also { applied = true } else cur }
        assertTrue(applied)
        assertEquals(updated, settings.current())

        var appliedAgain = false
        settings.update { cur ->
            if (cur == expected) expected.copy(defaultHabitRewardMin = 99).also { appliedAgain = true } else cur
        }
        assertFalse(appliedAgain)
        assertEquals(updated, settings.current())
    }

    // Pin 4 (bonus) — TaskService.save transforms FakeBackend.saveTask bypasses: default reward,
    // own-id seriesId, repeatAnchor == due for a new repeating task.
    @Test fun saveTransformsNewRepeatingTask() = runTest {
        val due = today.toEpochDay()
        val id = tasksSvc.save(
            TaskEntity(
                title = "Weekly review", dueEpochDay = due, repeatRule = "FREQ=WEEKLY",
                rewardMinutes = null, createdAt = clock.now(),
            ),
        )

        val saved = taskDao.get(id)
        assertNotNull(saved)
        assertEquals(settings.current().defaultTaskRewardMin, saved!!.rewardMinutes)
        assertEquals(id, saved.seriesId)
        assertEquals(due, saved.repeatAnchorEpochDay)
    }
}
