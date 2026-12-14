package com.earnd.app.data

import com.earnd.app.FakeClock
import com.earnd.app.FakeSettingDao
import com.earnd.app.data.dao.SettingDao
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.SettingEntity
import com.earnd.app.domain.ChangeBus
import com.earnd.app.domain.ChangeKind
import com.earnd.app.domain.MutexTransactor
import com.earnd.app.domain.Transactor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Widens the read-transform-write window so an unlocked update would lose a concurrent key. */
private class DelayingSettingDao(private val inner: FakeSettingDao) : SettingDao {
    override fun observeByPrefix(prefix: String): Flow<List<SettingEntity>> = inner.observeByPrefix(prefix)
    override suspend fun byPrefix(prefix: String) = inner.byPrefix(prefix)
    override suspend fun get(key: String) = inner.get(key)
    override suspend fun put(s: SettingEntity) { delay(5); inner.put(s) }
    override suspend fun insertIfAbsent(s: SettingEntity) = inner.insertIfAbsent(s)
    override suspend fun delete(key: String) = inner.delete(key)
}

/**
 * Models Room's single write connection: a block run through [run] owns the connection, and a DAO
 * call outside it has to take the same permit — the wait a settings write does while another
 * coroutine holds a transaction (TimeBank's every money path).
 */
private class ConnTransactor : Transactor {
    class Held(val owner: ConnTransactor) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Held>
    }
    val conn = Semaphore(1)
    override suspend fun <T> run(block: suspend () -> T): T {
        if (coroutineContext[Held]?.owner === this) return block()
        return conn.withPermit { withContext(Held(this)) { block() } }
    }
}

/** SettingDao on [tx]'s connection; [beforePut] pauses a write after the repo mutex is taken, before the connection is needed. */
private class ConnSettingDao(private val inner: FakeSettingDao, private val tx: ConnTransactor) : SettingDao {
    var beforePut: (suspend () -> Unit)? = null
    private suspend fun <T> db(block: suspend () -> T): T =
        if (coroutineContext[ConnTransactor.Held]?.owner === tx) block() else tx.conn.withPermit { block() }
    override fun observeByPrefix(prefix: String) = inner.observeByPrefix(prefix)
    override suspend fun byPrefix(prefix: String) = db { inner.byPrefix(prefix) }
    override suspend fun get(key: String) = db { inner.get(key) }
    override suspend fun put(s: SettingEntity) {
        beforePut?.let { it(); beforePut = null }
        db { inner.put(s) }
    }
    override suspend fun insertIfAbsent(s: SettingEntity) = db { inner.insertIfAbsent(s) }
    override suspend fun delete(key: String) = db { inner.delete(key) }
}

class SettingsRepositoryConcurrencyTest {
    private val clock = FakeClock.at(LocalDateTime.of(2026, 3, 4, 10, 0))
    private val repo = SettingsRepository(DelayingSettingDao(FakeSettingDao()), clock)

    @Test fun concurrentUpdatesDoNotLoseKeys() = runTest {
        val a = async { repo.update { it.copy(defaultHabitRewardMin = 1) } }
        val b = async { repo.update { it.copy(defaultTaskRewardMin = 9) } }
        a.await(); b.await()
        val s = repo.current()
        assertEquals(1, s.defaultHabitRewardMin)
        assertEquals(9, s.defaultTaskRewardMin)
    }

    @Test fun dueWeakeningSurvivesConcurrentUpdate() = runTest {
        repo.update { it.copy(hardMode = true, weakenCooldownMin = 30, unlockCapMin = 15) }
        val at = repo.requestWeakening { it.copy(unlockCapMin = null) }
        clock.nowMs = at + 1
        val due = async { repo.current() }
        val upd = async { repo.update { it.copy(defaultHabitRewardMin = 1) } }
        due.await(); upd.await()
        val s = repo.current()
        assertNull(s.unlockCapMin)              // the due weakening applied
        assertEquals(1, s.defaultHabitRewardMin) // and the concurrent update survived it
    }

    @Test fun periodChangeNotifyDoesNotDeadlockAgainstTxHeldCurrent() = runTest {
        val tx = MutexTransactor()
        val entered = CompletableDeferred<Unit>()
        val txHeld = CompletableDeferred<Unit>()
        repo.periodChangeListener = { _, _ ->
            entered.complete(Unit)
            tx.run { } // the listener's tx: target of the old ABBA cycle
        }
        val upd = async { repo.update { it.copy(resetPeriod = ResetPeriod.DAILY) } }
        val holder = async {
            tx.run {
                txHeld.complete(Unit)
                entered.await()
                repo.current()
            }
        }
        withTimeout(5_000) { holder.await(); upd.await() }
        assertTrue(upd.isCompleted)
    }

    @Test fun settingsWriteCannotDeadlockAgainstTxHeldCurrent() = runBlocking {
        val tx = ConnTransactor()
        val inPut = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val dao = ConnSettingDao(FakeSettingDao(), tx).also { d ->
            // pauses the update after the repo mutex is taken, before the write needs the connection
            d.beforePut = { inPut.complete(Unit); release.await() }
        }
        val repo = SettingsRepository(dao, clock, tx = tx)
        val upd = async { repo.update { it.copy(defaultHabitRewardMin = 1) } }
        inPut.await()
        val holder = async { tx.run { repo.current() } }
        delay(100) // let the holder take the connection and queue on the repo mutex
        release.complete(Unit)
        withTimeout(3_000) { upd.await(); holder.await() }
        assertEquals(1, repo.current().defaultHabitRewardMin)
    }

    @Test fun periodNotesDrainInCommitOrder() = runTest {
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val recorded = mutableListOf<Pair<ResetPeriod, ResetPeriod>>()
        var calls = 0
        repo.periodChangeListener = { old, new ->
            recorded += old.resetPeriod to new.resetPeriod
            if (calls++ == 0) { entered.complete(Unit); gate.await() }
        }
        val first = async { repo.update { it.copy(resetPeriod = ResetPeriod.DAILY) } }
        entered.await()
        val second = async { repo.update { it.copy(resetPeriod = ResetPeriod.WEEKLY) } }
        withTimeout(5_000) { second.await() } // enqueue-only while the first drain is gated
        gate.complete(Unit)
        withTimeout(5_000) { first.await() }
        assertEquals(
            listOf(ResetPeriod.ROLLING to ResetPeriod.DAILY, ResetPeriod.DAILY to ResetPeriod.WEEKLY),
            recorded,
        )
    }

    @Test fun throwingListenerDropsNoteLaterUpdatesUnaffected() = runTest {
        val failures = mutableListOf<Throwable>()
        val repo2 = SettingsRepository(FakeSettingDao(), clock, failureLog = { failures += it })
        var calls = 0
        repo2.periodChangeListener = { _, new ->
            calls++
            if (new.resetPeriod == ResetPeriod.DAILY) throw IllegalStateException("poison")
        }
        repo2.update { it.copy(resetPeriod = ResetPeriod.DAILY) } // must return normally
        assertEquals(1, calls)
        assertEquals(1, failures.size)
        repo2.update { it.copy(defaultHabitRewardMin = 7) }
        assertEquals(7, repo2.current().defaultHabitRewardMin)
        repo2.update { it.copy(resetPeriod = ResetPeriod.WEEKLY) }
        assertEquals(2, calls)
        assertEquals(1, failures.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun throwingListenerWithDefaultLoggerStillEmitsAndReturns() = runTest {
        val bus = ChangeBus()
        val seen = mutableListOf<ChangeKind>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { bus.events.collect { seen += it } }
        // No failureLog injection: production default (Log.e stub on JVM).
        val repo3 = SettingsRepository(FakeSettingDao(), clock, bus = bus)
        repo3.periodChangeListener = { _, new ->
            if (new.resetPeriod == ResetPeriod.DAILY) throw IllegalStateException("poison")
        }
        repo3.update { it.copy(resetPeriod = ResetPeriod.DAILY) } // must return normally
        assertEquals(listOf(ChangeKind.SETTINGS), seen) // emit not skipped by the throwing default logger
        repo3.update { it.copy(defaultHabitRewardMin = 7) }
        assertEquals(7, repo3.current().defaultHabitRewardMin)
        collector.cancel()
    }
}
