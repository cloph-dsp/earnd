package com.earnd.app.data.dao

import androidx.room.*
import com.earnd.app.data.entity.*
import kotlinx.coroutines.flow.Flow

data class TaskNet(val id: Long, val net: Int)

@Dao
interface LedgerDao {
    @Query("SELECT COALESCE(SUM(minutes), 0) FROM ledger WHERE periodKey = :periodKey AND kind != 'RESERVE'")
    suspend fun sum(periodKey: Long): Int

    /** Minutes net of undo in a window (earns minus undos): what sizes the reserve. */
    @Query("SELECT COALESCE(SUM(minutes), 0) FROM ledger WHERE at >= :since " +
        "AND kind IN ('EARN_HABIT', 'EARN_TASK', 'EARN_BONUS', 'COMEBACK', 'UNDO')")
    suspend fun netEarnedSince(since: Long): Int

    /** All-period net credited to a task source (focus pays + completions + undos), any period/expiry. */
    @Query("SELECT COALESCE(SUM(minutes), 0) FROM ledger WHERE sourceKind = :kind AND sourceId = :id AND kind IN ('EARN_TASK', 'UNDO')")
    suspend fun netTaskAll(kind: OwnerKind, id: Long): Int

    /** Same net as [netTaskAll] for many tasks in one aggregate (the Tasks list rows). */
    @Query("SELECT sourceId AS id, COALESCE(SUM(minutes), 0) AS net FROM ledger WHERE sourceKind = 'TASK' AND kind IN ('EARN_TASK', 'UNDO') AND sourceId IN (:ids) GROUP BY sourceId")
    suspend fun netAllForTasks(ids: List<Long>): List<TaskNet>

    @Insert
    suspend fun insert(e: LedgerEntryEntity): Long

    @Query("SELECT * FROM ledger WHERE sourceKind = :kind AND sourceId = :id ORDER BY at")
    suspend fun forSource(kind: OwnerKind, id: Long): List<LedgerEntryEntity>

    /** Earned entries that still have unspent minutes and have not expired at [now], soonest expiry first. */
    @Query("SELECT * FROM ledger WHERE expiresAt IS NOT NULL AND remaining > 0 AND expiresAt > :now " +
        "AND kind != 'RESERVE' ORDER BY expiresAt, at, id")
    suspend fun unexpiredLots(now: Long): List<LedgerEntryEntity>

    /** Minutes kept back from expiry: a reserved lot is spent after every other lot and lives 7 days. */
    @Query("SELECT * FROM ledger WHERE kind = 'RESERVE' AND remaining > 0 " +
        "AND (expiresAt IS NULL OR expiresAt > :now) ORDER BY expiresAt, at, id")
    suspend fun reserveLots(now: Long): List<LedgerEntryEntity>

    /** Lots whose window closed after [after] and no later than [now]: what the reserve may keep, once each. */
    @Query("SELECT * FROM ledger WHERE expiresAt IS NOT NULL AND remaining > 0 AND expiresAt > :after " +
        "AND expiresAt <= :now AND kind != 'RESERVE' ORDER BY expiresAt, id")
    suspend fun expiredBetween(after: Long, now: Long): List<LedgerEntryEntity>

    /** Pulls every live lot's expiry back to [midnight] (mode transition into the day-bound world). */
    @Query("UPDATE ledger SET expiresAt = :midnight WHERE expiresAt IS NOT NULL AND expiresAt > :midnight " +
        "AND remaining > 0 AND kind != 'RESERVE'")
    suspend fun clampExpiries(midnight: Long)

    /** Dates every live reserve lot at [stamp]: a reserve's life starts now, whenever it was kept. */
    @Query("UPDATE ledger SET expiresAt = :stamp WHERE kind = 'RESERVE' AND remaining > 0 " +
        "AND (expiresAt IS NULL OR expiresAt > :stamp)")
    suspend fun stampReserveExpiries(stamp: Long)

    /**
     * Every RESERVE row, oldest first, **including spent and expired ones** (`reserveLots` returns
     * only the live, unspent ones). The sweep tags its row with the lot it kept the minutes of, and an
     * undo must tell what the purse was ever given on a source lot's behalf.
     */
    @Query("SELECT * FROM ledger WHERE kind = 'RESERVE' ORDER BY id")
    suspend fun reserveHistory(): List<LedgerEntryEntity>

    @Query("UPDATE ledger SET remaining = :remaining WHERE id = :id")
    suspend fun setRemaining(id: Long, remaining: Int)

    @Query("SELECT * FROM ledger WHERE kind = 'SPEND' ORDER BY id DESC LIMIT 1")
    suspend fun lastSpend(): LedgerEntryEntity?

    @Query("SELECT * FROM ledger ORDER BY at DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<LedgerEntryEntity>>

    /** Every row from [since] on: the Stats week, bounded by time instead of a row count. */
    @Query("SELECT * FROM ledger WHERE at >= :since ORDER BY at")
    fun observeSince(since: Long): Flow<List<LedgerEntryEntity>>
}
