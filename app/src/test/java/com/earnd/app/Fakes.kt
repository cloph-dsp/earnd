package com.earnd.app

import com.earnd.app.data.dao.AlarmConfigDao
import com.earnd.app.data.dao.LedgerDao
import com.earnd.app.data.dao.TaskNet
import com.earnd.app.data.dao.SessionDao
import com.earnd.app.data.dao.SettingDao
import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.SettingEntity
import com.earnd.app.data.entity.UnlockSessionEntity
import com.earnd.app.domain.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class FakeClock(var nowMs: Long, private val zone: ZoneId = ZoneOffset.UTC) : Clock {
    override fun now() = nowMs
    override fun zone() = zone
    fun set(t: LocalDateTime) { nowMs = t.toInstant(ZoneOffset.UTC).toEpochMilli() }
    fun advanceMin(m: Int) { nowMs += m * 60_000L }
    companion object { fun at(t: LocalDateTime) = FakeClock(t.toInstant(ZoneOffset.UTC).toEpochMilli()) }
}

fun utc(t: LocalDateTime): Long = t.toInstant(ZoneOffset.UTC).toEpochMilli()

class FakeLedgerDao : LedgerDao {
    val rows = MutableStateFlow<List<LedgerEntryEntity>>(emptyList())
    override suspend fun sum(periodKey: Long) = rows.value.filter { it.periodKey == periodKey && it.kind != LedgerKind.RESERVE }.sumOf { it.minutes }
    override suspend fun netEarnedSince(since: Long) = rows.value
        .filter { it.at >= since && it.kind in setOf(LedgerKind.EARN_HABIT, LedgerKind.EARN_TASK, LedgerKind.EARN_BONUS, LedgerKind.COMEBACK, LedgerKind.UNDO) }
        .sumOf { it.minutes }
    override suspend fun netTaskAll(kind: OwnerKind, id: Long) = rows.value
        .filter { it.sourceKind == kind && it.sourceId == id && it.kind in setOf(LedgerKind.EARN_TASK, LedgerKind.UNDO) }
        .sumOf { it.minutes }
    override suspend fun netAllForTasks(ids: List<Long>): List<TaskNet> = rows.value
        .filter { it.sourceKind == OwnerKind.TASK && it.sourceId != null && it.sourceId in ids && it.kind in setOf(LedgerKind.EARN_TASK, LedgerKind.UNDO) }
        .groupBy { it.sourceId!! }
        .map { (id, l) -> TaskNet(id, l.sumOf { it.minutes }) }
    override suspend fun reserveLots(now: Long) = rows.value
        .filter { it.kind == LedgerKind.RESERVE && it.remaining > 0 && (it.expiresAt == null || it.expiresAt!! > now) }
        .sortedWith(compareBy({ it.expiresAt ?: Long.MIN_VALUE }, { it.at }, { it.id }))
    override suspend fun reserveHistory() = rows.value
        .filter { it.kind == LedgerKind.RESERVE }
        .sortedBy { it.id }
    override suspend fun expiredBetween(after: Long, now: Long) = rows.value
        .filter { it.expiresAt != null && it.remaining > 0 && it.expiresAt!! > after && it.expiresAt!! <= now &&
            it.kind != LedgerKind.RESERVE }
        .sortedWith(compareBy({ it.expiresAt }, { it.id }))
    override suspend fun clampExpiries(midnight: Long) {
        rows.value = rows.value.map {
            if (it.expiresAt != null && it.expiresAt!! > midnight && it.remaining > 0 && it.kind != LedgerKind.RESERVE)
                it.copy(expiresAt = midnight) else it
        }
    }
    override suspend fun stampReserveExpiries(stamp: Long) {
        rows.value = rows.value.map {
            if (it.kind == LedgerKind.RESERVE && it.remaining > 0 && (it.expiresAt == null || it.expiresAt!! > stamp))
                it.copy(expiresAt = stamp) else it
        }
    }
    override suspend fun insert(e: LedgerEntryEntity): Long {
        val id = (rows.value.maxOfOrNull { it.id } ?: 0L) + 1L
        rows.value = rows.value + e.copy(id = id)
        return id
    }
    override suspend fun forSource(kind: OwnerKind, id: Long) =
        rows.value.filter { it.sourceKind == kind && it.sourceId == id }
            .sortedWith(compareBy({ it.at }, { it.id }))
    override suspend fun unexpiredLots(now: Long) = rows.value
        .filter { it.expiresAt != null && it.remaining > 0 && it.expiresAt!! > now && it.kind != LedgerKind.RESERVE }
        .sortedWith(compareBy({ it.expiresAt }, { it.at }, { it.id }))
    override suspend fun setRemaining(id: Long, remaining: Int) {
        rows.value = rows.value.map { if (it.id == id) it.copy(remaining = remaining) else it }
    }
    override suspend fun lastSpend() =
        rows.value.filter { it.kind == com.earnd.app.data.entity.LedgerKind.SPEND }.maxByOrNull { it.id }
    override fun observeRecent(limit: Int) =
        rows.map { it.sortedWith(compareByDescending<LedgerEntryEntity> { it.at }.thenByDescending { it.id }).take(limit) }
    override fun observeSince(since: Long) =
        rows.map { l -> l.filter { it.at >= since }.sortedBy { it.at } }
}

class FakeAlarmConfigDao : AlarmConfigDao {
    val rows = mutableMapOf<Pair<OwnerKind, Long>, AlarmConfigEntity>()
    override suspend fun get(kind: OwnerKind, id: Long) = rows[kind to id]
    override suspend fun all() = rows.values.toList()
    override suspend fun upsert(c: AlarmConfigEntity) { rows[c.ownerKind to c.ownerId] = c }
    override suspend fun delete(kind: OwnerKind, id: Long) { rows.remove(kind to id) }
}

class FakeSessionDao : SessionDao {
    val rows = MutableStateFlow<List<UnlockSessionEntity>>(emptyList())
    override fun observeActive() =
        rows.map { l -> l.filter { it.endedAt == null }.maxWithOrNull(compareBy({ it.startedAt }, { it.id })) }
    override suspend fun active() =
        rows.value.filter { it.endedAt == null }.maxWithOrNull(compareBy({ it.startedAt }, { it.id }))
    override suspend fun activeSessions() =
        rows.value.filter { it.endedAt == null }.sortedWith(compareBy({ it.startedAt }, { it.id }))
    override suspend fun lastWithReason(reason: String) =
        rows.value.filter { it.reason == reason }.maxWithOrNull(compareBy({ it.startedAt }, { it.id }))
    override suspend fun countSince(reason: String, since: Long) = rows.value.count { it.reason == reason && it.startedAt >= since }
    override suspend fun insert(s: UnlockSessionEntity): Long {
        val id = rows.value.size + 1L
        rows.value = rows.value + s.copy(id = id)
        return id
    }
    override suspend fun update(s: UnlockSessionEntity) {
        rows.value = rows.value.map { if (it.id == s.id) s else it }
    }
}

class FakeSettingDao : SettingDao {
    val rows = MutableStateFlow<Map<String, String>>(emptyMap())
    override fun observeByPrefix(prefix: String) =
        rows.map { m -> m.filterKeys { it.startsWith(prefix) }.map { SettingEntity(it.key, it.value) } }
    override suspend fun byPrefix(prefix: String) =
        rows.value.filterKeys { it.startsWith(prefix) }.map { SettingEntity(it.key, it.value) }
    override suspend fun get(key: String) = rows.value[key]
    override suspend fun put(s: SettingEntity) { rows.value = rows.value + (s.key to s.value) }
    override suspend fun insertIfAbsent(s: SettingEntity): Long {
        if (s.key in rows.value) return -1
        rows.value = rows.value + (s.key to s.value)
        return 0
    }
    override suspend fun delete(key: String) { rows.value = rows.value - key }
}
