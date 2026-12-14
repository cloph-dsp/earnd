package com.earnd.app.domain

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.TaskDao
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.TaskEntity
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

/** A task's reward is paid once in total, whether focus sessions or the completion tick pay it. */
class TaskRewardOnceTest {
    private class InMemoryTaskDao : TaskDao {
        val rows = mutableListOf<TaskEntity>()
        private var nextId = 1L

        override fun observeOpen() = flowOf(rows.filter { it.completedAt == null })
        override fun observeCompleted(limit: Int) = flowOf(rows.filter { it.completedAt != null }.take(limit))
        override fun observeSubtasks(parentId: Long) = flowOf(rows.filter { it.parentId == parentId })
        override fun observeSubCounts() = flowOf(
            rows.filter { it.parentId != null }.groupBy { it.parentId!! }
                .map { (id, l) -> com.earnd.app.data.dao.TaskSubCount(id, l.size, l.count { it.completedAt != null }) },
        )
        override suspend fun subtasks(parentId: Long) = rows.filter { it.parentId == parentId }
        override suspend fun get(id: Long) = rows.firstOrNull { it.id == id }
        override suspend fun open() = rows.filter { it.parentId == null && it.completedAt == null }
        override suspend fun openRecurringDueBefore(epochDay: Long) = emptyList<TaskEntity>()
        override suspend fun nextOpenInSeries(seriesId: Long, afterDay: Long): TaskEntity? = null
        override suspend fun upsert(t: TaskEntity): Long {
            if (t.id == 0L) {
                val n = t.copy(id = nextId++)
                rows += n
                return n.id
            }
            rows.replaceAll { if (it.id == t.id) t else it }
            return t.id
        }
        override suspend fun deleteById(id: Long) { rows.removeAll { it.id == id } }
    }

    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
    private val tasks = InMemoryTaskDao()
    private val ledger = FakeLedgerDao()
    private val settings = SettingsRepository(FakeSettingDao(), clock)
    private val tx = MutexTransactor()
    private val bank = TimeBank(ledger, FakeSessionDao(), settings, clock, ChangeBus(), tx)
    private val service = TaskService(tasks, bank, settings, clock, ChangeBus(), tx)

    private suspend fun task(reward: Int = 30): Long =
        tasks.upsert(TaskEntity(title = "Write", rewardMinutes = reward, createdAt = clock.now()))

    private suspend fun netFor(id: Long) = bank.netFor(OwnerKind.TASK, id)

    private fun earnTaskTotal(id: Long) = ledger.rows.value
        .filter { it.kind == LedgerKind.EARN_TASK && it.sourceId == id }.sumOf { it.minutes }

    private suspend fun daily() { settings.update { it.copy(resetPeriod = ResetPeriod.DAILY) } }

    @Test fun focusPartPaysOnlyTheRestOnComplete() = runTest {
        val id = task()

        assertEquals(10, service.focusEarn(id, 10))
        assertEquals(10, netFor(id))

        service.complete(id)
        assertEquals(30, netFor(id))
        assertEquals(30, ledger.rows.value.filter { it.kind == LedgerKind.EARN_TASK }.sumOf { it.minutes })
    }

    @Test fun completeFirstLeavesNothingForFocusEarn() = runTest {
        val id = task()
        service.complete(id)
        assertEquals(30, netFor(id))
        val entries = ledger.rows.value.size

        assertEquals(0, service.focusEarn(id, 30))
        assertEquals(entries, ledger.rows.value.size)
        assertEquals(30, netFor(id))
    }

    @Test fun focusEarnForDeletedTaskPaysNothing() = runTest {
        assertEquals(0, service.focusEarn(999, 10))
        assertEquals(0, ledger.rows.value.size)
    }

    @Test fun focusEarnReturnsTheClampedAmountActuallyPaid() = runTest {
        // A restored reward above the 600 mint cap pays 600, and the return must say so.
        val id = task(reward = 700)

        assertEquals(600, service.focusEarn(id, 700))
        assertEquals(600, netFor(id))
    }

    @Test fun uncompleteReversesSoCompletePaysInFullAgain() = runTest {
        val id = task()
        service.complete(id)
        assertEquals(30, netFor(id))

        service.uncomplete(id)
        assertEquals(0, netFor(id))

        service.complete(id)
        assertEquals(30, netFor(id))
    }

    @Test fun focusOnMondayCompleteOnTuesdayPaysOnce() = runTest {
        daily()
        clock.set(LocalDateTime.of(2026, 3, 2, 10, 0)) // Monday
        val id = task(30)
        assertEquals(30, service.focusEarn(id, 30))

        clock.set(LocalDateTime.of(2026, 3, 3, 10, 0)) // Tuesday
        service.complete(id)
        assertEquals(30, earnTaskTotal(id))
    }

    @Test fun focusAfterCompleteCrossPeriodPaysZero() = runTest {
        daily()
        clock.set(LocalDateTime.of(2026, 3, 2, 10, 0)) // Monday
        val id = task(30)
        service.complete(id)
        assertEquals(30, earnTaskTotal(id))

        clock.set(LocalDateTime.of(2026, 3, 3, 10, 0)) // Tuesday
        assertEquals(0, service.focusEarn(id, 30))
        assertEquals(30, earnTaskTotal(id))
    }

    @Test fun rewardEditedUpwardCrossPeriodPaysDiffOnly() = runTest {
        daily()
        clock.set(LocalDateTime.of(2026, 3, 2, 10, 0)) // Monday
        val id = task(30)
        assertEquals(30, service.focusEarn(id, 30))

        clock.set(LocalDateTime.of(2026, 3, 3, 10, 0)) // Tuesday
        tasks.upsert((tasks.get(id) ?: error("missing")).copy(rewardMinutes = 50))
        service.complete(id)
        assertEquals(50, earnTaskTotal(id))
    }

    @Test fun reCompleteAfterCrossPeriodUncompleteStillCapped() = runTest {
        daily()
        clock.set(LocalDateTime.of(2026, 3, 2, 10, 0)) // Monday
        val id = task(30)
        assertEquals(30, service.focusEarn(id, 30))

        clock.set(LocalDateTime.of(2026, 3, 3, 10, 0)) // Tuesday
        service.complete(id)
        service.uncomplete(id)
        service.complete(id)
        // Prior-period focus money is not reversed cross-period, and the all-period
        // cap still holds, so the task has been paid its reward exactly once.
        assertEquals(30, earnTaskTotal(id))
    }

    @Test fun newTaskExplicitNoDefaultStaysRewardless() = runTest {
        settings.update { it.copy(defaultTaskRewardMin = 9) }
        val id = service.save(
            TaskEntity(title = "No reward", rewardMinutes = null, createdAt = clock.now()),
            applyDefaultReward = false,
        )
        assertNull(tasks.get(id)?.rewardMinutes)
    }

    @Test fun newTaskDefaultStillApplies() = runTest {
        settings.update { it.copy(defaultTaskRewardMin = 9) }
        val id = service.save(TaskEntity(title = "Default reward", rewardMinutes = null, createdAt = clock.now()))
        assertEquals(9, tasks.get(id)?.rewardMinutes)
    }
}
