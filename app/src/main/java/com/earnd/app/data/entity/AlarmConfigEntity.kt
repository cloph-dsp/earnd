package com.earnd.app.data.entity

import androidx.room.Entity

@Entity(tableName = "alarm_config", primaryKeys = ["ownerKind", "ownerId"])
data class AlarmConfigEntity(
    val ownerKind: OwnerKind,
    val ownerId: Long,
    val atDue: Boolean = true,
    /** CSV of minutes before due, e.g. "60,15". */
    val offsetsBeforeMin: String = "",
    val habitReminderMinuteOfDay: Int? = null,
    val style: AlarmStyle = AlarmStyle.NOTIFICATION,
    val nagMode: NagMode = NagMode.PROGRESSIVE,
    val nagEveryMin: Int = 30,
    val nagMaxCount: Int? = null,
    val soundUri: String? = null,
    val vibrate: Boolean = true,
    val snoozeMaxCount: Int = 2,
    /** Ring duration override in seconds; null = global default. */
    val ringSec: Int? = null,
    /** Volume override in percent of the alarm stream; null = global default. */
    val volumePct: Int? = null,
    /** Habit reminder counted from the moment the day is started; null = the clock time above. */
    val wakeOffsetMin: Int? = null,
)
