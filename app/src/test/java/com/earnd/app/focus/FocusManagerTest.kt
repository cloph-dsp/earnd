package com.earnd.app.focus

import com.earnd.app.FakeClock
import com.earnd.app.FakeLedgerDao
import com.earnd.app.FakeSessionDao
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.CheckInDao
import com.earnd.app.data.dao.FocusDao
import com.earnd.app.data.dao.HabitDao
import com.earnd.app.data.dao.TaskDao
import com.earnd.app.data.dao.TaskSubCount
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.FocusSessionEntity
import com.earnd.app.data.entity.FocusState
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.TaskEntity
import com.earnd.app.domain.ChangeBus
import com.earnd.app.domain.CheckInResult
import com.earnd.app.domain.HabitService
import com.earnd.app.domain.TaskService
import com.earnd.app.domain.today
import com.earnd.app.domain.TimeBank
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class FakeFocusDao : FocusDao {
    var row: FocusSessionEntity? = null
    override fun observe(): Flow<FocusSessionEntity?> = flowOf(row)
    override suspend fun get(): FocusSessionEntity? = row
    override suspend fun put(s: FocusSessionEntity) { row = s }
    override suspend fun finish(startedAt: Long, to: FocusState): Int {
        val r = row
        return if (r != null && r.state == FocusState.ACTIVE && r.startedAt == startedAt) {
            row = r.copy(state = to); 1
        } else 0
    }
    override suspend fun finishStopwatch(startedAt: Long, elapsedMs: Long): Int {
        val r = row
        return if (r != null && r.state == FocusState.ACTIVE && r.startedAt == startedAt) {
            row = r.copy(state = FocusState.DONE, durationMs = elapsedMs); 1
        } else 0
    }
}

/** Widens the check-then-put window in start/startTask. */
class DelayingFocusDao(private val inner: FakeFocusDao) : FocusDao {
    override fun observe(): Flow<FocusSessionEntity?> = inner.observe()
    override suspend fun get(): FocusSessionEntity? { val r = inner.get(); delay(10); return r } // stale snapshot held across the delay
    override suspend fun put(s: FocusSessionEntity) = inner.put(s)
    override suspend fun finish(startedAt: Long, to: FocusState): Int = inner.finish(startedAt, to)
    override suspend fun finishStopwatch(startedAt: Long, elapsedMs: Long): Int = inner.finishStopwatch(startedAt, elapsedMs)
}

class FakeHabitDao : HabitDao {
    val rows = mutableMapOf<Long, HabitEntity>()
    private var next = 1L
    private val bySort = compareBy<HabitEntity>({ it.sortOrder }, { it.id })
    override fun observeActive(): Flow<List<HabitEntity>> =
        flowOf(rows.values.filter { !it.archived }.sortedWith(bySort))
    override suspend fun get(id: Long): HabitEntity? = rows[id]
    override suspend fun all(): List<HabitEntity> = rows.values.sortedWith(bySort)
    override suspend fun active(): List<HabitEntity> = rows.values.filter { !it.archived }.sortedWith(bySort)
    override suspend fun upsert(h: HabitEntity): Long {
        val id = if (h.id == 0L) next++ else h.id
        rows[id] = h.copy(id = id)
        return id
    }
    override suspend fun archive(id: Long) { rows[id] = rows[id]!!.copy(archived = true) }
    override fun observeArchived(): Flow<List<HabitEntity>> =
        flowOf(rows.values.filter { it.archived }.sortedWith(bySort))
    override suspend fun unarchive(id: Long) { rows[id]?.let { rows[id] = it.copy(archived = false) } }
    override suspend fun setSortOrder(id: Long, sortOrder: Int) { rows[id]?.let { rows[id] = it.copy(sortOrder = sortOrder) } }
    override suspend fun nextSortOrder(): Int = (rows.values.maxOfOrNull { it.sortOrder } ?: -1) + 1
    override suspend fun delete(h: HabitEntity) { rows.remove(h.id) }
}

class FakeTaskDao : TaskDao {
    val rows = mutableMapOf<Long, TaskEntity>()
    private var next = 1L
    // Mirrors TaskDao SQL: dueEpochDay IS NULL (nulls last), due, dueMinute, sortOrder, id.
    private val openOrder = compareBy<TaskEntity>(
        { it.dueEpochDay == null }, { it.dueEpochDay }, { it.dueMinuteOfDay }, { it.sortOrder }, { it.id })
    private val bySort = compareBy<TaskEntity>({ it.sortOrder }, { it.id })
    private fun openRows() = rows.values.filter { it.completedAt == null && it.parentId == null }.sortedWith(openOrder)
    override fun observeOpen(): Flow<List<TaskEntity>> = flowOf(openRows())
    override fun observeCompleted(limit: Int): Flow<List<TaskEntity>> = flowOf(emptyList())
    override fun observeSubtasks(parentId: Long): Flow<List<TaskEntity>> =
        flowOf(rows.values.filter { it.parentId == parentId }.sortedWith(bySort))
    override fun observeSubCounts(): Flow<List<TaskSubCount>> = flowOf(
        rows.values.filter { it.parentId != null }.groupBy { it.parentId!! }
            .map { (id, l) -> TaskSubCount(id, l.size, l.count { it.completedAt != null }) },
    )
    override suspend fun subtasks(parentId: Long): List<TaskEntity> =
        rows.values.filter { it.parentId == parentId }.sortedWith(bySort)
    override suspend fun get(id: Long): TaskEntity? = rows[id]
    override suspend fun open(): List<TaskEntity> = openRows()
    override suspend fun openRecurringDueBefore(epochDay: Long): List<TaskEntity> = rows.values.filter {
        it.parentId == null && it.completedAt == null && it.repeatRule != null &&
            (it.dueEpochDay ?: Long.MAX_VALUE) < epochDay
    }
    override suspend fun nextOpenInSeries(seriesId: Long, afterDay: Long): TaskEntity? = rows.values
        .filter {
            it.seriesId == seriesId && it.completedAt == null && it.parentId == null &&
                (it.dueEpochDay ?: Long.MIN_VALUE) > afterDay
        }
        .minWithOrNull(compareBy<TaskEntity>({ it.dueEpochDay }, { it.id }))
    override suspend fun upsert(t: TaskEntity): Long {
        val id = if (t.id == 0L) next++ else t.id
        rows[id] = t.copy(id = id)
        return id
    }
    override suspend fun deleteById(id: Long) { rows.remove(id) }
}

class FakeCheckInDao : CheckInDao {
    override fun observeForDay(epochDay: Long): Flow<List<CheckInEntity>> = flowOf(emptyList())
    override suspend fun forDay(epochDay: Long): List<CheckInEntity> = emptyList()
    override suspend fun forHabitBetween(habitId: Long, fromDay: Long, toDay: Long): List<CheckInEntity> = emptyList()
    override suspend fun countFor(habitId: Long, epochDay: Long): Int = 0
    override suspend fun between(fromDay: Long, toDay: Long): List<CheckInEntity> = emptyList()
    override suspend fun forHabitDay(habitId: Long, epochDay: Long): List<CheckInEntity> = emptyList()
    override suspend fun insert(c: CheckInEntity): Long = 1
    override suspend fun get(id: Long): CheckInEntity? = null
    override suspend fun deleteById(id: Long) {}
    override suspend fun photoPathsOf(habitId: Long): List<String> = emptyList()
}

class FocusManagerTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
    private val settings = SettingsRepository(FakeSettingDao(), clock)
    private val ledger = FakeLedgerDao()
    private val sessions = FakeSessionDao()
    private val bus = ChangeBus()
    private val bank = TimeBank(ledger, sessions, settings, clock, bus)
    private val focusDao = FakeFocusDao()
    private val habitDao = FakeHabitDao()
    private val taskDao = FakeTaskDao()

    private val habits = object : HabitService(habitDao, FakeCheckInDao(), bank, clock, ChangeBus(), settings) {
        val calls = mutableListOf<Pair<Long, Int?>>()
        var throwOnCheckIn = false
        var nextBonus = 0
        var nextDayBonus = 0
        override suspend fun checkInWithBonus(habitId: Long, quantity: Double?, photoPath: String?, creditBank: Boolean, rewardOverride: Int?, onDay: java.time.LocalDate?): CheckInResult {
            calls += habitId to rewardOverride
            if (throwOnCheckIn) throw IllegalStateException("check-in save failed")
            return CheckInResult(
                CheckInEntity(habitId = habitId, epochDay = 0, at = clock.now(), minutesEarned = rewardOverride ?: 0),
                nextBonus,
                nextDayBonus,
            )
        }
    }

    private val tasks = object : TaskService(taskDao, bank, settings, clock, ChangeBus()) {
        val focusEarnCalls = mutableListOf<Pair<Long, Int>>()
        val completeCalls = mutableListOf<Long>()
        var focusEarnReturn = 0
        var throwOnFocusEarn = false
        override suspend fun focusEarn(taskId: Long, reward: Int): Int {
            focusEarnCalls += taskId to reward
            if (throwOnFocusEarn) throw IllegalStateException("focus earn failed")
            return focusEarnReturn
        }
        override suspend fun complete(taskId: Long, creditBank: Boolean): TaskEntity? {
            completeCalls += taskId
            return null
        }
    }

    private val fm = FocusManager(
        context = null,
        dao = focusDao,
        habitDao = habitDao,
        habits = habits,
        clock = clock,
        bus = bus,
        settings = settings,
        taskDao = taskDao,
        tasks = tasks,
        failureLog = { _, _ -> },
        elapsedNow = { clock.nowMs },
    )

    private fun pairManager(elapsedNow: () -> Long) = FocusManager(
        context = null, dao = focusDao, habitDao = habitDao, habits = habits,
        clock = clock, bus = bus, settings = settings, taskDao = taskDao, tasks = tasks,
        failureLog = { _, _ -> }, elapsedNow = elapsedNow,
    )

    @Test
    fun startTaskArmsRow() = runTest {
        val t = TaskEntity(title = "Write", rewardMinutes = 7, focusMinutes = 20, createdAt = clock.now())
        val id = taskDao.upsert(t)
        val r = fm.startTask(id, 20)
        assertTrue(r is FocusStart.Started)
        val s = focusDao.get()!!
        assertEquals(0L, s.habitId)
        assertEquals(id, s.taskId)
        assertEquals(20 * 60_000L, s.durationMs)
        assertEquals(7, s.rewardMinutes)
    }

    @Test
    fun completeIfDueTaskPaysFocusEarnWithoutCompleting() = runTest {
        val t = TaskEntity(title = "Write", rewardMinutes = 7, focusMinutes = 20, createdAt = clock.now())
        val id = taskDao.upsert(t)
        fm.startTask(id, 20)
        // make due
        clock.nowMs += 20 * 60_000L
        val finished = fm.completeIfDue()
        assertTrue(finished)
        assertEquals(listOf(id to 7), tasks.focusEarnCalls)
        assertTrue(tasks.completeCalls.isEmpty())
        // task not completed
        assertNull(taskDao.get(id)!!.completedAt)
    }

    @Test
    fun habitFlowStillPaysCheckInWithBonus() = runTest {
        val h = HabitEntity(name = "Read", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), rewardMinutes = 5, createdAt = clock.now(), focusMinutes = 10)
        val hid = habitDao.upsert(h)
        fm.start(hid, 10)
        clock.nowMs += 10 * 60_000L
        val finished = fm.completeIfDue()
        assertTrue(finished)
        assertEquals(listOf(hid to (focusDao.get()?.rewardMinutes)), habits.calls.map { it.first to it.second })
    }

    @Test
    fun archivedHabitMidSessionStillPaysOnCompletion() = runTest {
        val h = HabitEntity(name = "Read", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), rewardMinutes = 5, createdAt = clock.now(), focusMinutes = 10)
        val hid = habitDao.upsert(h)
        fm.start(hid, 10)
        habitDao.archive(hid) // archived while the timer runs
        assertTrue(habitDao.rows[hid]!!.archived)
        clock.nowMs += 10 * 60_000L
        assertTrue(fm.completeIfDue())
        assertEquals(FocusState.DONE, focusDao.get()!!.state)
        assertEquals(1, habits.calls.size)
        assertEquals(hid, habits.calls.single().first)
        assertTrue((habits.calls.single().second ?: 0) > 0)
    }

    @Test
    fun archivedHabitMidSessionStillPaysOnStopwatch() = runTest {
        val h = HabitEntity(name = "Practice", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), createdAt = clock.now(), stopwatch = true, stopwatchMinMin = 5, stopwatchRate = 0.5)
        val hid = habitDao.upsert(h)
        fm.start(hid)
        habitDao.archive(hid) // archived while the stopwatch runs
        assertTrue(habitDao.rows[hid]!!.archived)
        clock.nowMs += 10 * 60_000L
        val result = fm.finishStopwatch()
        assertNotNull(result)
        assertTrue((result!!.earned ?: 0) > 0)
        assertEquals(FocusState.DONE, focusDao.get()!!.state)
        assertEquals(1, habits.calls.size)
        assertEquals(hid, habits.calls.single().first)
    }

    @Test
    fun completeIfDueReportsFailureWhenCheckInThrows() = runTest {
        val h = HabitEntity(name = "Read", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), rewardMinutes = 5, createdAt = clock.now(), focusMinutes = 10)
        val hid = habitDao.upsert(h)
        fm.start(hid, 10)
        clock.nowMs += 10 * 60_000L
        habits.throwOnCheckIn = true
        assertFalse(fm.completeIfDue())
        assertEquals(FocusState.DONE, focusDao.get()!!.state)
    }

    @Test
    fun payFailureWithDefaultLoggerDoesNotThrow() = runTest {
        // No failureLog injection: production default (Log.e stub on JVM).
        val fmDefault = FocusManager(
            context = null, dao = focusDao, habitDao = habitDao, habits = habits,
            clock = clock, bus = bus, settings = settings, taskDao = taskDao, tasks = tasks,
            elapsedNow = { clock.nowMs },
        )
        val h = HabitEntity(name = "Read", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), rewardMinutes = 5, createdAt = clock.now(), focusMinutes = 10)
        val hid = habitDao.upsert(h)
        fmDefault.start(hid, 10)
        clock.nowMs += 10 * 60_000L
        habits.throwOnCheckIn = true
        assertFalse(fmDefault.completeIfDue())
        assertEquals(FocusState.DONE, focusDao.get()!!.state)
    }

    @Test
    fun concurrentStartsOnlyOneWins() = runTest {
        val h = HabitEntity(name = "Read", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), rewardMinutes = 5, createdAt = clock.now(), focusMinutes = 10)
        val hid = habitDao.upsert(h)
        val tid = taskDao.upsert(TaskEntity(title = "Write", rewardMinutes = 7, focusMinutes = 20, createdAt = clock.now()))
        val racing = FocusManager(
            context = null, dao = DelayingFocusDao(focusDao), habitDao = habitDao, habits = habits,
            clock = clock, bus = bus, settings = settings, taskDao = taskDao, tasks = tasks,
            elapsedNow = { clock.nowMs },
        )
        val a = async { racing.start(hid, 10) }
        val b = async { racing.startTask(tid, 20) }
        val results = listOf(a.await(), b.await())
        assertEquals(1, results.count { it is FocusStart.Started })
        assertEquals(1, results.count { it is FocusStart.Busy })
        val winner = results.filterIsInstance<FocusStart.Started>().single().session
        assertEquals(winner, focusDao.row)
    }

    @Test
    fun finishStopwatchDoesNotClaimCreditWhenCheckInThrows() = runTest {
        val h = HabitEntity(name = "Practice", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), createdAt = clock.now(), stopwatch = true, stopwatchMinMin = 5, stopwatchRate = 0.5)
        val hid = habitDao.upsert(h)
        fm.start(hid)
        clock.nowMs += 10 * 60_000L
        habits.throwOnCheckIn = true
        val result = fm.finishStopwatch()
        assertNotNull(result)
        assertNull(result!!.earned)
        assertEquals(0, result.bonus)
    }

    @Test
    fun forwardJumpDoesNotCompleteCountdownEarly() = runTest {
        var elapsed = 0L
        val fmPair = pairManager { elapsed }
        val id = taskDao.upsert(TaskEntity(title = "Write", rewardMinutes = 7, focusMinutes = 25, createdAt = clock.now()))
        fmPair.startTask(id, 25)
        clock.nowMs += 26 * 60_000L // wall jumps past the end
        elapsed += 1 * 60_000L // only 1m really passed
        assertFalse(fmPair.completeIfDue())
        assertEquals(FocusState.ACTIVE, focusDao.get()!!.state)
        elapsed += 24 * 60_000L // monotonic reaches 25m
        assertTrue(fmPair.completeIfDue())
    }

    @Test
    fun forwardJumpDoesNotInflateStopwatchCredit() = runTest {
        var elapsed = 0L
        val fmPair = pairManager { elapsed }
        val h = HabitEntity(name = "Practice", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), createdAt = clock.now(), stopwatch = true, stopwatchMinMin = 5, stopwatchRate = 0.5)
        val hid = habitDao.upsert(h)
        fmPair.start(hid)
        clock.nowMs += 2 * 3_600_000L
        elapsed += 12 * 60_000L
        val result = fmPair.finishStopwatch()
        assertNotNull(result)
        assertEquals(12, result!!.minutes)
        assertEquals(12 * 60_000L, focusDao.get()!!.durationMs)
    }

    // ---- outcome flow: paid / failed / too-short stay distinct ----

    @Test
    fun timedHabitOutcomeReportsPaidAmount() = runTest {
        val h = HabitEntity(name = "Read", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), rewardMinutes = 5, createdAt = clock.now(), focusMinutes = 10)
        val hid = habitDao.upsert(h)
        val started = (fm.start(hid, 10) as FocusStart.Started).session
        clock.nowMs += 10 * 60_000L
        assertTrue(fm.completeIfDue())
        val o = fm.outcome.value
        assertNotNull(o)
        assertEquals(FocusOutcomeKind.PAID, o!!.kind)
        assertEquals(started.startedAt, o.startedAt)
        assertEquals(started.rewardMinutes, o.earned)
        assertEquals(0, o.bonus)
        assertEquals(0, o.dayBonus)
    }

    @Test
    fun timedHabitOutcomeCarriesDayBonus() = runTest {
        habits.nextDayBonus = 42
        val h = HabitEntity(name = "Read", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), rewardMinutes = 5, createdAt = clock.now(), focusMinutes = 10)
        val hid = habitDao.upsert(h)
        fm.start(hid, 10)
        clock.nowMs += 10 * 60_000L
        assertTrue(fm.completeIfDue())
        val o = fm.outcome.value
        assertEquals(FocusOutcomeKind.PAID, o!!.kind)
        assertEquals(42, o.dayBonus)
    }

    @Test
    fun timedHabitPayFailureOutcomeIsFailedNotPaid() = runTest {
        val h = HabitEntity(name = "Read", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), rewardMinutes = 5, createdAt = clock.now(), focusMinutes = 10)
        val hid = habitDao.upsert(h)
        val started = (fm.start(hid, 10) as FocusStart.Started).session
        clock.nowMs += 10 * 60_000L
        habits.throwOnCheckIn = true
        assertFalse(fm.completeIfDue())
        val o = fm.outcome.value
        assertNotNull(o)
        assertEquals(FocusOutcomeKind.FAILED, o!!.kind)
        assertEquals(started.startedAt, o.startedAt)
    }

    @Test
    fun taskOutcomeReportsPaidAmount() = runTest {
        tasks.focusEarnReturn = 7
        val tid = taskDao.upsert(TaskEntity(title = "Write", rewardMinutes = 7, focusMinutes = 20, createdAt = clock.now()))
        val started = (fm.startTask(tid, 20) as FocusStart.Started).session
        clock.nowMs += 20 * 60_000L
        assertTrue(fm.completeIfDue())
        val o = fm.outcome.value
        assertEquals(FocusOutcomeKind.PAID, o!!.kind)
        assertEquals(started.startedAt, o.startedAt)
        assertEquals(7, o.earned)
    }

    @Test
    fun taskPayFailureOutcomeIsFailed() = runTest {
        tasks.throwOnFocusEarn = true
        val tid = taskDao.upsert(TaskEntity(title = "Write", rewardMinutes = 7, focusMinutes = 20, createdAt = clock.now()))
        fm.startTask(tid, 20)
        clock.nowMs += 20 * 60_000L
        assertFalse(fm.completeIfDue())
        assertEquals(FocusOutcomeKind.FAILED, fm.outcome.value!!.kind)
    }

    @Test
    fun outcomeClearedOnNextStart() = runTest {
        val h = HabitEntity(name = "Read", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), rewardMinutes = 5, createdAt = clock.now(), focusMinutes = 10)
        val hid = habitDao.upsert(h)
        fm.start(hid, 10)
        clock.nowMs += 10 * 60_000L
        assertTrue(fm.completeIfDue())
        assertNotNull(fm.outcome.value)
        fm.start(hid, 10)
        assertNull(fm.outcome.value)
    }

    @Test
    fun stopwatchBelowMinimumOutcomeIsTooShort() = runTest {
        val h = HabitEntity(name = "Practice", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), createdAt = clock.now(), stopwatch = true, stopwatchMinMin = 5, stopwatchRate = 0.5)
        val hid = habitDao.upsert(h)
        val started = (fm.start(hid) as FocusStart.Started).session
        clock.nowMs += 2 * 60_000L
        val result = fm.finishStopwatch()
        assertNotNull(result)
        assertNull(result!!.earned) // earned-null result unchanged
        assertTrue(habits.calls.isEmpty())
        val o = fm.outcome.value
        assertEquals(FocusOutcomeKind.TOO_SHORT, o!!.kind)
        assertEquals(started.startedAt, o.startedAt)
    }

    @Test
    fun stopwatchPayFailureOutcomeIsFailedNotTooShort() = runTest {
        val h = HabitEntity(name = "Practice", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), createdAt = clock.now(), stopwatch = true, stopwatchMinMin = 5, stopwatchRate = 0.5)
        val hid = habitDao.upsert(h)
        fm.start(hid)
        clock.nowMs += 10 * 60_000L
        habits.throwOnCheckIn = true
        val result = fm.finishStopwatch()
        assertNotNull(result)
        assertNull(result!!.earned)
        assertEquals(FocusOutcomeKind.FAILED, fm.outcome.value!!.kind)
    }

    @Test
    fun stopwatchOutcomeReportsPaidAmountAndBonus() = runTest {
        habits.nextBonus = 3
        habits.nextDayBonus = 4
        val h = HabitEntity(name = "Practice", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), createdAt = clock.now(), stopwatch = true, stopwatchMinMin = 5, stopwatchRate = 0.5)
        val hid = habitDao.upsert(h)
        fm.start(hid)
        clock.nowMs += 10 * 60_000L
        val result = fm.finishStopwatch()
        assertNotNull(result)
        val o = fm.outcome.value
        assertEquals(FocusOutcomeKind.PAID, o!!.kind)
        assertEquals(result!!.earned, o.earned)
        assertEquals(3, o.bonus)
        assertEquals(4, o.dayBonus)
    }

    @Test
    fun stalePairFromAnotherSessionDoesNotCreditStopwatch() = runTest {
        var elapsed = 0L
        val fmPair = pairManager { elapsed }
        val h = HabitEntity(name = "Practice", iconKey = "book", colorArgb = 0, anchorEpochDay = clock.today().toEpochDay(), createdAt = clock.now(), stopwatch = true, stopwatchMinMin = 5, stopwatchRate = 0.5)
        val hid = habitDao.upsert(h)
        fmPair.start(hid) // session A: pair (A.startedAt, 0)
        clock.nowMs += 60 * 60_000L // wall: +60m
        elapsed += 2 * 60_000L // monotonic: only +2m since A
        // Row swapped to session B (different startedAt, 30m of wall elapsed):
        // A's pair must not shrink B's credit to 2m (too short).
        focusDao.put(FocusSessionEntity(habitId = hid, startedAt = clock.now() - 30 * 60_000L, durationMs = 0, stopwatch = true))
        val result = fmPair.finishStopwatch()
        assertNotNull(result)
        assertEquals(30, result!!.minutes)
        assertEquals(1, habits.calls.size)
        assertEquals(FocusOutcomeKind.PAID, fmPair.outcome.value!!.kind)
    }

    @Test
    fun pairAbsentFallbackCompletesOnWallTime() = runTest {
        var elapsed = 0L
        val fmPair = pairManager { elapsed }
        val id = taskDao.upsert(TaskEntity(title = "Write", rewardMinutes = 7, focusMinutes = 25, createdAt = clock.now()))
        fmPair.startTask(id, 25)
        clock.nowMs += 26 * 60_000L
        elapsed += 1 * 60_000L
        val restarted = pairManager { elapsed } // fresh manager: pair absent, as after process death
        assertTrue(restarted.completeIfDue())
    }
}