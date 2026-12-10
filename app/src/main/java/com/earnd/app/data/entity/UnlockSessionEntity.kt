package com.earnd.app.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "unlock_session")
data class UnlockSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val plannedEndAt: Long,
    val endedAt: Long? = null,
    /** See [SessionReason]. */
    val reason: String,
    /** Part of this session paid by bank credit; ending early repays it before returning minutes to the bank. */
    @ColumnInfo(defaultValue = "0") val borrowedMinutes: Int = 0,
)

object SessionReason {
    const val SPEND = "spend"
    const val ALL_DONE = "all_done"
    const val BEDTIME_GRACE = "bedtime_grace"
}
