package com.earnd.app.data.dao

import androidx.room.*
import com.earnd.app.data.entity.*
import kotlinx.coroutines.flow.Flow

@Dao
interface SettingDao {
    // substr equality, not LIKE: a prefix is literal text, so % and _ in it must not act as wildcards.
    @Query("SELECT * FROM setting WHERE substr(`key`, 1, length(:prefix)) = :prefix")
    fun observeByPrefix(prefix: String): Flow<List<SettingEntity>>

    @Query("SELECT * FROM setting WHERE substr(`key`, 1, length(:prefix)) = :prefix")
    suspend fun byPrefix(prefix: String): List<SettingEntity>

    @Query("SELECT value FROM setting WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Upsert
    suspend fun put(s: SettingEntity)

    /** Inserts only when the key is absent, so the first writer wins; returns -1 when ignored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(s: SettingEntity): Long

    @Query("DELETE FROM setting WHERE `key` = :key")
    suspend fun delete(key: String)
}
