package com.earnd.app.remote

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.AppRuleEntity
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.TaskEntity
import com.earnd.app.domain.FlipResult
import java.time.LocalDate

/** Everything the remote dispatcher may touch. Kept narrow so forbidden actions are unreachable. */
interface RemoteBackend {
    fun now(): Long
    fun today(): LocalDate

    suspend fun remoteEnabled(): Boolean

    /** Read-only lock/balance summary (values only, never actions). */
    suspend fun status(): Map<String, Any?>

    suspend fun habits(includeArchived: Boolean): List<HabitEntity>
    suspend fun habit(id: Long): HabitEntity?
    suspend fun checkInsToday(habitId: Long): List<CheckInEntity>
    /** Today's check-ins for many habits in one grouped read; default loops the per-habit seam. */
    suspend fun checkInsTodayAll(habitIds: List<Long>): Map<Long, List<CheckInEntity>> =
        habitIds.associateWith { checkInsToday(it) }
    /** Complete days of [h]'s week before today; only an "N times a week" habit needs it. */
    suspend fun weekCompleteDaysBefore(h: HabitEntity): Int = 0
    /** [weekCompleteDaysBefore] for many habits; default loops the per-habit seam. */
    suspend fun weekCompleteDaysBeforeAll(hs: List<HabitEntity>): Map<Long, Int> =
        hs.associate { it.id to weekCompleteDaysBefore(it) }
    suspend fun streak(habitId: Long): Int
    /** Saves [h]; with [expected] the write only lands if the stored row still equals it. -1 on conflict. */
    suspend fun saveHabit(h: HabitEntity, expected: HabitEntity? = null): Long
    suspend fun archiveHabit(id: Long)
    suspend fun checkIn(habitId: Long, quantity: Double?): CheckInEntity
    suspend fun undoCheckIn(checkInId: Long)

    suspend fun openTasks(): List<TaskEntity>
    suspend fun task(id: Long): TaskEntity?
    suspend fun subtasks(parentId: Long): List<TaskEntity>
    /** Saves [t]; with [expected] the write only lands if the stored row still equals it. -1 on conflict. */
    suspend fun saveTask(t: TaskEntity, expected: TaskEntity? = null): Long
    suspend fun completeTask(id: Long): TaskEntity?
    suspend fun uncompleteTask(id: Long)
    suspend fun deleteTask(id: Long)
    /** Skips a recurring occurrence; returns its new due day, null if the series ended. */
    suspend fun skipTask(id: Long): java.time.LocalDate?

    /** Per-item alarm/reminder config, or null when the item follows the defaults. */
    suspend fun alarmConfig(kind: OwnerKind, id: Long): AlarmConfigEntity?
    suspend fun saveAlarmConfig(cfg: AlarmConfigEntity)
    /** Selectable alarm sounds (system + custom files). */
    suspend fun sounds(): List<com.earnd.app.alarms.SoundOption> = emptyList()

    suspend fun settings(): Settings
    /** Replaces settings with [new] only if they still equal [expected]; false on a race. */
    suspend fun saveSettings(expected: Settings, new: Settings): Boolean
    /** DAILY-flip refusal (debt stranded by the flip); Ok where the bank is not wired. */
    suspend fun flipCheck(target: ResetPeriod): FlipResult = FlipResult.Ok
    /** When a queued phone weakening applies, or null if none is queued. */
    suspend fun pendingWeakeningAt(): Long? = null
    /** Codec keys of a queued phone weakening (empty when none). */
    suspend fun pendingKeys(): List<String> = emptyList()

    suspend fun appRules(): List<AppRuleEntity>
    /** Marks an app or website as blocked (leisure). Only ever strengthens blocking. */
    suspend fun blockRule(key: String, label: String, isWebsite: Boolean)
    /**
     * Sets a blocked app's charging ([pct] null = FULL), judged on a fresh re-read.
     * The dispatcher only calls this for non-loosening changes. Returns when the change
     * applies: now, or a future instant when it queued instead.
     */
    suspend fun setCharging(key: String, pct: Int?): Long
    /** Launchable installed apps as (label, package), sorted by label. */
    suspend fun launchableApps(): List<Pair<String, String>>

    suspend fun appendAudit(entryJson: String)
    suspend fun auditLog(): List<String>
}
