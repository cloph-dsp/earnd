package com.earnd.app.data

import com.earnd.app.data.dao.SettingDao
import com.earnd.app.data.entity.SettingEntity
import com.earnd.app.domain.ChangeBus
import com.earnd.app.domain.ChangeKind
import com.earnd.app.domain.Clock
import com.earnd.app.domain.SystemTimeClock
import com.earnd.app.domain.Transactor
import com.earnd.app.domain.WakeDay
import com.earnd.app.domain.today
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/**
 * Typed facade over the `setting` table. Settings live under "s.", a queued hard-mode
 * weakening under "pending.", and internal bookkeeping values under "raw.".
 */
class SettingsRepository(
    private val dao: SettingDao,
    private val clock: Clock = SystemTimeClock,
    private val bus: ChangeBus? = null,
    private val failureLog: (Throwable) -> Unit = { android.util.Log.e("Earnd", "Period-change listener failed; note dropped", it) },
    /** The shared transactor (one Room transaction) that locked sections run inside; null in fakes. */
    private val tx: Transactor? = null,
) {
    val settings: Flow<Settings> = dao.observeByPrefix(PREFIX).map { rows -> decode(rows) }

    private val mutex = Mutex()
    private val drainMutex = Mutex()
    private val notes = ArrayDeque<Note>() // guarded by mutex

    private data class Note(val old: Settings, val new: Settings, val emit: Boolean)

    // Lock order, or the app hangs: Room's single write connection is held by every open
    // transaction, and every money path reads settings inside one. Taking [mutex] first and then
    // waiting for that connection ABBA-deadlocks against a tx holder calling into this repository.
    // So in production each locked section runs inside the shared transactor: connection first,
    // mutex second; a caller already inside the transactor re-enters without waiting for either.
    private suspend fun <T> inTx(block: suspend () -> T): T = if (tx != null) tx.run(block) else block()

    // Notes queue under [mutex] in commit order and drain with no repo lock held, so a
    // period-change listener taking the transactor cannot ABBA-deadlock against a tx-holder
    // reading settings. FIFO order is load-bearing: onPeriodChanged pairs are non-commutative.
    private suspend fun <T> locked(block: suspend () -> Pair<T, List<Note>>): T = inTx {
        val result = mutex.withLock { val (r, ns) = block(); notes.addAll(ns); r }
        drainNotes()
        result
    }

    private suspend fun drainNotes() {
        while (drainMutex.tryLock()) {
            try {
                while (true) {
                    val note = mutex.withLock { if (notes.isEmpty()) null else notes.removeFirst() } ?: break
                    // A throwing listener drops this note (logged): peek-retry would poison the FIFO head and fail every later committed write forever. The settings change itself still emits.
                    try { notifyPeriodChange(note.old, note.new) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Throwable) { runCatching { failureLog(e) } }
                    if (note.emit) bus?.emit(ChangeKind.SETTINGS)
                }
            } finally { drainMutex.unlock() }
            if (mutex.withLock { notes.isEmpty() }) return
        }
    }

    /** Current settings; applies a queued weakening first if its cooldown has passed. */
    suspend fun current(): Settings = locked { currentLocked() }

    /**
     * Called after the reset period or week start changed, with the old and new settings.
     * TimeBank registers itself here to close the old period.
     */
    @Volatile var periodChangeListener: (suspend (old: Settings, new: Settings) -> Unit)? = null

    suspend fun update(transform: (Settings) -> Settings) { locked { updateLocked(transform) } }

    private suspend fun notifyPeriodChange(old: Settings, new: Settings) {
        if (old.resetPeriod != new.resetPeriod || old.weekStartsOn != new.weekStartsOn) {
            periodChangeListener?.invoke(old, new)
        }
    }

    private suspend fun currentLocked(): Pair<Settings, List<Note>> {
        val (_, notes) = applyDueLocked(clock.now())
        return decode(dao.byPrefix(PREFIX)) to notes
    }

    private suspend fun updateLocked(transform: (Settings) -> Settings): Pair<Unit, List<Note>> {
        val old = decode(dao.byPrefix(PREFIX))
        val new = transform(old)
        write(PREFIX, new)
        // Statistical history for the Stats "Starting the day" line: WakeDay.start() is the only
        // writer of wakeStartDay/wakeStartedAt, and every writer goes through update().
        if (new.wakeStartDay != old.wakeStartDay && new.wakeStartedAt != null) {
            dao.put(SettingEntity(RAW + WakeDay.AT_PREFIX + new.wakeStartDay, new.wakeStartedAt.toString()))
            pruneRawLocked(WakeDay.AT_PREFIX, 30, clock.today())
        }
        return Unit to listOf(Note(old, new, true))
    }

    /**
     * For changes that weaken blocking. Outside hard mode it applies immediately; in hard mode
     * the result is queued and applied after `weakenCooldownMin`. Returns when it applies.
     */
    suspend fun requestWeakening(transform: (Settings) -> Settings): Long = locked { requestLocked(transform) }

    private suspend fun requestLocked(transform: (Settings) -> Settings): Pair<Long, List<Note>> {
        val now = clock.now()
        val (cur, dueNotes) = currentLocked()
        if (!cur.hardMode) {
            val (_, notes) = updateLocked(transform)
            return now to dueNotes + notes
        }
        // Queue only the keys this change touches, merged with an earlier queued change: applying later then
        // overlays them on the live settings and cannot undo anything tightened in between.
        val before = SettingsCodec.encode(cur)
        val changes = SettingsCodec.encode(transform(cur)).filter { (k, v) -> before[k] != v }
        val earlier = pendingAtLocked()
        val carried = if (earlier != null) pendingChanges() else emptyMap()
        clearPendingRows()
        (carried + changes).forEach { (k, v) -> dao.put(SettingEntity(PENDING + k, v)) }
        dao.put(SettingEntity(PENDING_FMT, PENDING_FORMAT))
        val appliesAt = maxOf(now + cur.weakenCooldownMin * 60_000L, earlier ?: 0L)
        dao.put(SettingEntity(PENDING_AT, appliesAt.toString()))
        return appliesAt to dueNotes
    }

    private suspend fun pendingChanges(): Map<String, String> = dao.byPrefix(PENDING)
        .associate { it.key.removePrefix(PENDING) to it.value }

    private suspend fun clearPendingRows() = dao.byPrefix(PENDING).forEach { dao.delete(it.key) }

    /** When a queued weakening will apply, or null if none is queued. */
    suspend fun pendingWeakeningAt(): Long? = locked { pendingAtLocked() to emptyList() }

    /** Codec keys of a queued weakening (empty when none), for naming it in the UI. */
    suspend fun pendingWeakeningKeys(): List<String> =
        locked { (if (pendingAtLocked() != null) pendingChanges().keys.sorted() else emptyList()) to emptyList() }

    private suspend fun pendingAtLocked(): Long? {
        val at = dao.get(PENDING_AT)?.toLongOrNull() ?: return null
        // A queue written before changes-only rows held a full snapshot: drop it rather than apply it.
        if (dao.get(PENDING_FMT) != PENDING_FORMAT) { cancelLocked(); return null }
        return at
    }

    suspend fun cancelPendingWeakening() { locked { cancelLocked() to emptyList() } }

    private suspend fun cancelLocked() {
        clearPendingRows()
        dao.delete(PENDING_FMT)
        dao.put(SettingEntity(PENDING_AT, ""))
    }

    suspend fun applyDueWeakening(now: Long): Boolean = locked { applyDueLocked(now) }

    private suspend fun applyDueLocked(now: Long): Pair<Boolean, List<Note>> {
        val at = pendingAtLocked() ?: return false to emptyList()
        if (now < at) return false to emptyList()
        val old = decode(dao.byPrefix(PREFIX))
        val new = SettingsCodec.decode(SettingsCodec.encode(old) + pendingChanges())
        write(PREFIX, new)
        cancelLocked()
        return true to listOf(Note(old, new, true))
    }

    suspend fun rawGet(key: String): String? = dao.get(RAW + key)
    suspend fun rawPut(key: String, value: String) = dao.put(SettingEntity(RAW + key, value))

    /** Writes [key] only if it has no value yet; a concurrent first writer is never overwritten. */
    suspend fun rawPutIfAbsent(key: String, value: String) = dao.insertIfAbsent(SettingEntity(RAW + key, value))

    suspend fun rawDelete(key: String) = dao.delete(RAW + key)

    /** `raw.[prefix]<epochDay>` rows as epochDay -> Long; a key or value that does not parse is skipped. */
    suspend fun rawDays(prefix: String): Map<Long, Long> = dao.byPrefix(RAW + prefix)
        .mapNotNull { row ->
            val day = row.key.removePrefix(RAW + prefix).toLongOrNull() ?: return@mapNotNull null
            val value = row.value.toLongOrNull() ?: return@mapNotNull null
            day to value
        }.toMap()

    /** Deletes raw.[prefix]<epochDay> rows older than [keepDays] days before [today]: [keepDays] past days plus today stay, i.e. at most [keepDays] + 1 anchor rows. */
    suspend fun pruneRaw(prefix: String, keepDays: Long, today: LocalDate) =
        inTx { mutex.withLock { pruneRawLocked(prefix, keepDays, today) } }

    private suspend fun pruneRawLocked(prefix: String, keepDays: Long, today: LocalDate) {
        val cutoff = today.minusDays(keepDays).toEpochDay()
        dao.byPrefix(RAW + prefix).forEach { row ->
            val day = row.key.removePrefix(RAW + prefix).toLongOrNull() ?: return@forEach
            if (day < cutoff) dao.delete(row.key)
        }
    }

    private suspend fun write(prefix: String, s: Settings) {
        SettingsCodec.encode(s).forEach { (k, v) -> dao.put(SettingEntity(prefix + k, v)) }
    }

    private fun decode(rows: List<SettingEntity>): Settings = SettingsCodec.decode(
        rows.filter { it.key.startsWith(PREFIX) }.associate { it.key.removePrefix(PREFIX) to it.value },
    )

    private companion object {
        const val PREFIX = "s."
        const val PENDING = "pending."
        const val PENDING_AT = "pendingAt"
        const val PENDING_FMT = "pendingFmt"
        const val PENDING_FORMAT = "2"
        const val RAW = "raw."
    }
}
