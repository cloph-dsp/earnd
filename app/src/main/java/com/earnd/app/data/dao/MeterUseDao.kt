package com.earnd.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.earnd.app.data.entity.MeterUseEntity
import kotlinx.coroutines.flow.Flow

data class AppUse(val appKey: String, val minutes: Int, val rawMs: Long)

data class RawUse(val at: Long, val rawMs: Long)

@Dao
interface MeterUseDao {
    @Insert
    suspend fun insert(e: MeterUseEntity)

    @Query("SELECT appKey, SUM(minutes) AS minutes, SUM(rawMs) AS rawMs FROM meter_use WHERE at >= :since AND at < :until GROUP BY appKey ORDER BY minutes DESC")
    fun observeTotals(since: Long, until: Long = Long.MAX_VALUE): Flow<List<AppUse>>

    @Query("SELECT COALESCE(SUM(rawMs), 0) FROM meter_use WHERE at >= :since AND at < :until")
    suspend fun sumRawSince(since: Long, until: Long = Long.MAX_VALUE): Long

    @Query("SELECT at, rawMs FROM meter_use WHERE at >= :since AND at < :until")
    fun observeRawSince(since: Long, until: Long = Long.MAX_VALUE): Flow<List<RawUse>>

    @Query("DELETE FROM meter_use WHERE at < :before")
    suspend fun prune(before: Long)
}
