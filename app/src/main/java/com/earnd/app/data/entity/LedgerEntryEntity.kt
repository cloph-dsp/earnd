package com.earnd.app.data.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "ledger",
    indices = [Index("at"), Index("periodKey"), Index("expiresAt"), Index("kind", "at")],
)
data class LedgerEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val kind: LedgerKind,
    /** Signed: + earned, - spent/reset/undo. */
    val minutes: Int,
    val sourceKind: OwnerKind? = null,
    /** Check-in id or task id; on a RESERVE row, the id of the expired ledger lot whose minutes it kept. */
    val sourceId: Long? = null,
    /** epochDay of the start of the period this entry belongs to. */
    val periodKey: Long,
    /** When the minutes of this earned entry expire: the end of its earn day (premium lots sooner). Null for non-earn rows and legacy pre-day-bound rows. */
    val expiresAt: Long? = null,
    /** Rolling mode: unspent part of an earned entry. */
    val remaining: Int = 0,
)
