package com.earnd.app.data

import com.earnd.app.data.dao.SettingDao
import com.earnd.app.data.entity.SettingEntity
import com.earnd.app.domain.ChangeBus
import com.earnd.app.domain.ChangeKind
import com.earnd.app.domain.Clock
import com.earnd.app.domain.SystemTimeClock
import com.earnd.app.domain.today
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate

/**
 * Typed facade over the `setting` table. Settings live under "s.", a queued hard-mode
 * weakening under "pending.", and internal bookkeeping values under "raw.".
 */
class SettingsRepository(
    private val dao: SettingDao,
    private val clock: Clock = SystemTimeClock,
    private val bus: ChangeBus? = null,
) {
    val settings: Flow<Settings> = dao.observeAll().map { rows -> decode(rows) }

    /** Current settings; applies a queued weakening first if its cooldown has passed. */
    suspend fun current(): Settings {
        applyDueWeakening(clock.now())
        return decode(dao.all())
    }

    /**
     * Called after the reset period or week start changed, with the old and new settings.
     * TimeBank registers itself here to close the old period.
     */
    @Volatile var periodChangeListener: (suspend (old: Settings, new: Settings) -> Unit)? = null

    suspend fun update(transform: (Settings) -> Settings) {
        val old = decode(dao.all())
        val new = transform(old)
        write(PREFIX, new)
        // Statistical history for the Stats "Starting the day" line: WakeDay.start() is the only
        // writer of wakeStartDay/wakeStartedAt, and every writer goes through update().
        if (new.wakeStartDay != old.wakeStartDay && new.wakeStartedAt != null) {
            rawPut("wake.at.${new.wakeStartDay}", new.wakeStartedAt.toString())
            pruneRaw("wake.at.", 30, clock.today())
        }
        notifyPeriodChange(old, new)
        bus?.emit(ChangeKind.SETTINGS)
    }

    private suspend fun notifyPeriodChange(old: Settings, new: Settings) {
        if (old.resetPeriod != new.resetPeriod || old.weekStartsOn != new.weekStartsOn) {
            periodChangeListener?.invoke(old, new)
        }
    }

    /**
     * For changes that weaken blocking. Outside hard mode it applies immediately; in hard mode
     * the result is queued and applied after `weakenCooldownMin`. Returns when it applies.
     */
    suspend fun requestWeakening(transform: (Settings) -> Settings): Long {
        val now = clock.now()
        val cur = current()
        if (!cur.hardMode) {
            update(transform)
            return now
        }
        // Queue only the keys this change touches, merged with an earlier queued change: applying later then
        // overlays them on the live settings and cannot undo anything tightened in between.
        val before = SettingsCodec.encode(cur)
        val changes = SettingsCodec.encode(transform(cur)).filter { (k, v) -> before[k] != v }
        val earlier = pendingWeakeningAt()
        val carried = if (earlier != null) pendingChanges() else emptyMap()
        clearPendingRows()
        (carried + changes).forEach { (k, v) -> dao.put(SettingEntity(PENDING + k, v)) }
        dao.put(SettingEntity(PENDING_FMT, PENDING_FORMAT))
        val appliesAt = maxOf(now + cur.weakenCooldownMin * 60_000L, earlier ?: 0L)
        dao.put(SettingEntity(PENDING_AT, appliesAt.toString()))
        return appliesAt
    }

    private suspend fun pendingChanges(): Map<String, String> = dao.all().filter { it.key.startsWith(PENDING) }
        .associate { it.key.removePrefix(PENDING) to it.value }

    private suspend fun clearPendingRows() = dao.all().filter { it.key.startsWith(PENDING) }.forEach { dao.delete(it.key) }

    /** When a queued weakening will apply, or null if none is queued. */
    suspend fun pendingWeakeningAt(): Long? {
        val at = dao.get(PENDING_AT)?.toLongOrNull() ?: return null
        // A queue written before changes-only rows held a full snapshot: drop it rather than apply it.
        if (dao.get(PENDING_FMT) != PENDING_FORMAT) { cancelPendingWeakening(); return null }
        return at
    }

    suspend fun cancelPendingWeakening() {
        clearPendingRows()
        dao.delete(PENDING_FMT)
        dao.put(SettingEntity(PENDING_AT, ""))
    }

    suspend fun applyDueWeakening(now: Long): Boolean {
        val at = pendingWeakeningAt() ?: return false
        if (now < at) return false
        val old = decode(dao.all())
        val new = SettingsCodec.decode(SettingsCodec.encode(old) + pendingChanges())
        write(PREFIX, new)
        cancelPendingWeakening()
        notifyPeriodChange(old, new)
        bus?.emit(ChangeKind.SETTINGS)
        return true
    }

    suspend fun rawGet(key: String): String? = dao.get(RAW + key)
    suspend fun rawPut(key: String, value: String) = dao.put(SettingEntity(RAW + key, value))

    /** Writes [key] only if it has no value yet; a concurrent first writer is never overwritten. */
    suspend fun rawPutIfAbsent(key: String, value: String) = dao.insertIfAbsent(SettingEntity(RAW + key, value))

    /** `raw.[prefix]<epochDay>` rows as epochDay -> Long; a key or value that does not parse is skipped. */
    suspend fun rawDays(prefix: String): Map<Long, Long> = dao.all()
        .filter { it.key.startsWith(RAW + prefix) }
        .mapNotNull { row ->
            val day = row.key.removePrefix(RAW + prefix).toLongOrNull() ?: return@mapNotNull null
            val value = row.value.toLongOrNull() ?: return@mapNotNull null
            day to value
        }.toMap()

    /** Deletes raw.[prefix]<epochDay> rows older than [keepDays] days before [today]: [keepDays] past days plus today stay, i.e. at most [keepDays] + 1 anchor rows. */
    suspend fun pruneRaw(prefix: String, keepDays: Long, today: LocalDate) {
        val cutoff = today.minusDays(keepDays).toEpochDay()
        dao.all().filter { it.key.startsWith(RAW + prefix) }.forEach { row ->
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
