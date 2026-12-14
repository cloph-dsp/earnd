package com.earnd.app.remote

import android.content.Context
import android.content.Intent
import com.earnd.app.data.EarndDatabase
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.ui.alarms.AlarmConfigs
import com.earnd.app.ui.apps.PendingRuleChanges
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.TaskEntity
import com.earnd.app.domain.Clock
import com.earnd.app.domain.HabitProgress
import com.earnd.app.domain.HabitSchedule
import com.earnd.app.domain.HabitService
import com.earnd.app.domain.TaskBucket
import com.earnd.app.domain.TaskService
import com.earnd.app.domain.TimeBank
import com.earnd.app.domain.today
import java.io.File
import java.time.LocalDate

/** How many of [habits] are complete for the day, by the same rule the phone uses. */
internal fun completedCount(habits: List<HabitEntity>, byHabit: Map<Long, List<CheckInEntity>>): Int =
    habits.count { HabitProgress.isComplete(it, byHabit[it.id].orEmpty()) }

/** [RemoteBackend] backed by the real domain services. */
class ServiceRemoteBackend(
    private val db: EarndDatabase,
    private val settings: SettingsRepository,
    private val bank: TimeBank,
    private val habitsSvc: HabitService,
    private val tasksSvc: TaskService,
    private val clock: Clock,
    private val photoDir: File?,
    private val context: Context?,
) : RemoteBackend {

    override fun now() = clock.now()
    override fun today(): LocalDate = clock.today()

    override suspend fun remoteEnabled() = RemoteSettings.isEnabled(settings)

    override suspend fun status(): Map<String, Any?> {
        val now = now()
        val today = today()
        val s = settings.current()
        val bal = bank.balance(now)
        val session = bank.activeSession(now)
        val habits = db.habitDao().active().filter { HabitSchedule.isDueOn(it, today, weekCompleteDaysBefore(it)) }
        val counts = db.checkInDao().forDay(today.toEpochDay()).groupBy { it.habitId }
        val buckets = db.taskDao().open().filter { it.parentId == null }
            .groupingBy { TaskService.bucketOf(it, today.toEpochDay()) }.eachCount()
        return Json.obj(
            "now" to now,
            "balanceMinutes" to bal.minutes,
            "creditMinutes" to bal.credit,
            "debtMinutes" to bal.debt,
            "resetsAt" to bal.resetsAt,
            "resetMode" to s.resetPeriod.name,
            "nextExpiryAt" to bal.nextExpiryAt,
            "minutesExpiringNext" to bal.minutesExpiringNext,
            "unlocked" to (session != null),
            "unlockedUntil" to session?.plannedEndAt,
            "unlockReason" to session?.reason,
            "blockingEnabled" to s.blockingEnabled,
            "hardMode" to s.hardMode,
            "bedtimeEnabled" to s.bedtimeEnabled,
            "onVacation" to s.onVacation(today.toEpochDay()),
            "habitsScheduled" to habits.size,
            "habitsComplete" to completedCount(habits, counts),
            "tasksOverdue" to (buckets[TaskBucket.OVERDUE] ?: 0),
            "tasksToday" to (buckets[TaskBucket.TODAY] ?: 0),
            "counting" to com.earnd.app.ServiceLocator.meterEngine.current()?.let { Json.obj("pkg" to it.pkg, "rate" to it.ratePct, "since" to it.since) },
        )
    }

    override suspend fun habits(includeArchived: Boolean): List<HabitEntity> =
        if (includeArchived) db.habitDao().all() else db.habitDao().active()

    override suspend fun habit(id: Long) = db.habitDao().get(id)

    override suspend fun checkInsToday(habitId: Long): List<CheckInEntity> =
        db.checkInDao().forDay(today().toEpochDay()).filter { it.habitId == habitId }

    override suspend fun weekCompleteDaysBefore(h: HabitEntity): Int {
        val today = today()
        val mon = HabitSchedule.weekStart(today)
        if (h.scheduleKind != com.earnd.app.data.entity.ScheduleKind.TIMES_PER_WEEK || mon == today) return 0
        return db.checkInDao().forHabitBetween(h.id, mon.toEpochDay(), today.toEpochDay() - 1)
            .groupBy { it.epochDay }.count { (_, cs) -> HabitProgress.isComplete(h, cs) }
    }

    override suspend fun streak(habitId: Long) = habitsSvc.streak(habitId, today())
    override suspend fun saveHabit(h: HabitEntity, expected: HabitEntity?) = habitsSvc.save(h, expected)
    override suspend fun archiveHabit(id: Long) = habitsSvc.archive(id)
    override suspend fun checkIn(habitId: Long, quantity: Double?) = habitsSvc.checkIn(habitId, quantity, creditBank = false)

    override suspend fun undoCheckIn(checkInId: Long) {
        val photo = habitsSvc.undoCheckIn(checkInId).photoPath ?: return
        // Name-strip: only the bare file name inside the photo dir, never a stored path.
        photoDir?.let { File(it, File(photo).name).delete() }
    }

    override suspend fun openTasks() = db.taskDao().open()
    override suspend fun task(id: Long) = tasksSvc.get(id)
    override suspend fun subtasks(parentId: Long) = db.taskDao().subtasks(parentId)
    override suspend fun saveTask(t: TaskEntity, expected: TaskEntity?) = tasksSvc.save(t, expected = expected)
    override suspend fun completeTask(id: Long) = tasksSvc.complete(id, creditBank = false)
    override suspend fun uncompleteTask(id: Long) = tasksSvc.uncomplete(id)
    override suspend fun deleteTask(id: Long) = tasksSvc.delete(id)
    override suspend fun skipTask(id: Long) = tasksSvc.skip(id)

    override suspend fun sounds() = context?.let { com.earnd.app.alarms.AlarmSounds.list(it) } ?: emptyList()
    override suspend fun alarmConfig(kind: OwnerKind, id: Long) = db.alarmConfigDao().get(kind, id)
    override suspend fun saveAlarmConfig(cfg: AlarmConfigEntity) = AlarmConfigs.save(cfg)

    override suspend fun settings(): Settings = settings.current()
    override suspend fun saveSettings(expected: Settings, new: Settings): Boolean {
        var applied = false
        settings.update { cur -> if (cur == expected) new.also { applied = true } else cur }
        return applied
    }

    override suspend fun flipCheck(target: ResetPeriod) = bank.flipCheck(target)

    override suspend fun pendingWeakeningAt(): Long? = settings.pendingWeakeningAt()
    override suspend fun pendingKeys(): List<String> = settings.pendingWeakeningKeys()

    override suspend fun appRules() = db.appRuleDao().all()
    override suspend fun blockRule(key: String, label: String, isWebsite: Boolean) =
        PendingRuleChanges.addLeisure(key, label, isWebsite)

    override suspend fun setCharging(key: String, pct: Int?): Long {
        val label = db.appRuleDao().get(key)?.label ?: key
        return PendingRuleChanges.setCharging(key, label, pct)
    }

    override suspend fun launchableApps(): List<Pair<String, String>> {
        val ctx = context ?: return emptyList()
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0).map { it.activityInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != ctx.packageName }
            .map { it.loadLabel(pm).toString() to it.packageName }
            .sortedBy { it.first.lowercase() }
    }

    override suspend fun appendAudit(entryJson: String) {
        settings.rawPut(RemoteAudit.KEY, RemoteAudit.append(settings.rawGet(RemoteAudit.KEY), entryJson))
    }

    override suspend fun auditLog() = RemoteAudit.parse(settings.rawGet(RemoteAudit.KEY))
}
