package com.earnd.app.remote

import android.util.Log

import com.earnd.app.alarms.AlarmSounds
import com.earnd.app.data.Settings
import com.earnd.app.data.SettingsCodec
import com.earnd.app.focus.FocusMath
import com.earnd.app.domain.TimedHabit
import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.AlarmStyle
import com.earnd.app.data.entity.AppRule
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.CheckInMode
import com.earnd.app.data.entity.DaySegment
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.NagMode
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.Priority
import com.earnd.app.data.entity.RewardMode
import com.earnd.app.data.entity.ScheduleKind
import com.earnd.app.data.entity.TaskEntity
import com.earnd.app.domain.Charging
import com.earnd.app.domain.FlipResult
import com.earnd.app.domain.HabitProgress
import com.earnd.app.domain.HabitSchedule
import com.earnd.app.domain.Recurrence
import com.earnd.app.domain.Segments
import com.earnd.app.domain.TaskBucket
import com.earnd.app.domain.TaskService
import com.earnd.app.domain.UnlockCap
import com.earnd.app.ui.apps.normalizeHost
import com.earnd.app.ui.settings.SettingsChanges
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/**
 * Pure command dispatcher for the adb-only remote interface. Every call returns one JSON
 * object: `{"ok":true,...}` or `{"ok":false,"error":"<code>","message":...}`.
 *
 * Policy: creating things and strengthening blocking is allowed; weakening never is. Habits,
 * tasks, reminders and alarms can be configured; apps/sites can be blocked (never unblocked);
 * settings can only be tightened (classified by [SettingsChanges.isWeakening], the same rule the
 * phone UI uses). Raising rewards, dropping photo proof, lowering times per day or a target of, or rescheduling away,
 * a habit that is due today, or archiving it, fails with `forbidden_weaken`. A remote check-in
 * never stands in for proof (photo, focus session, amount) and never makes the last check-in that would
 * unlock the day. The time bank, unlock sessions, vacation and remote access itself are refused as `forbidden`.
 */
class RemoteDispatcher(private val backend: RemoteBackend) {

    private val lock = Mutex()

    /**
     * adb can deliver two broadcasts at once and the day-completion guard reads before it writes,
     * so one command runs at a time. A queued command can therefore hit the receiver's 8 s timeout -
     * a timeout, never a wrong answer.
     *
     * @param callerUid the sending app's UID when the platform reports it, else null. Only the
     *   shell and root may call; the manifest's DUMP permission is the primary guard.
     */
    suspend fun handle(command: String?, raw: Map<String, String>, callerUid: Int? = null): String =
        lock.withLock {
            val cmd = command?.trim()?.lowercase().orEmpty()
            val result: Map<String, Any?> = try {
                when {
                    !RemoteCaller.isAllowed(callerUid) -> fail("forbidden_caller")
                    cmd.isEmpty() -> fail("missing_command")
                    !COMMAND_SHAPE.matches(cmd) -> fail("bad_command")
                    isForbidden(cmd) -> fail("forbidden")
                    cmd !in COMMANDS -> fail("unknown_command", "known: ${COMMANDS.sorted().joinToString(" ")}")
                    !backend.remoteEnabled() -> fail("disabled", "Remote access is turned off in Earnd settings")
                    else -> run(cmd, RemoteArgs(raw))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ForbiddenField) {
                fail("forbidden", e.message)
            } catch (e: WeakenForbidden) {
                fail("forbidden_weaken", e.message)
            } catch (e: BadArgs) {
                fail("bad_args", e.message)
            } catch (e: NotFound) {
                fail("not_found", e.message)
            } catch (e: Exception) {
                Log.e("Earnd", "Remote dispatch failed", e)
                fail("internal", e.javaClass.simpleName)
            }
            val ok = result["ok"] == true
            // Read-only commands are not audited; writes and refusals are.
            if (cmd !in READ_ONLY || !ok) {
                runCatching {
                    backend.appendAudit(
                        RemoteAudit.entry(backend.now(), cmd.takeIf { COMMAND_SHAPE.matches(it) } ?: "?", ok, result["id"] as? Long, result["error"] as? String),
                    )
                }.onFailure { Log.e("Earnd", "Remote audit append failed", it) }
            }
            Json.encode(result)
        }

    private suspend fun run(cmd: String, a: RemoteArgs): Map<String, Any?> = when (cmd) {
        "help" -> ok("commands" to COMMANDS.sorted())
        "status" -> ok("status" to statusJson())
        "sounds.list" -> ok("sounds" to (listOf<Any?>(Json.obj("key" to "default", "title" to "Default", "uri" to null, "type" to "default")) +
            backend.sounds().map { Json.obj("key" to it.key, "title" to it.title, "uri" to it.uri, "type" to it.type) }))
        "audit.list" -> ok("entries" to backend.auditLog().takeLast(a.int("limit", 1..500) ?: 50).map(::RawJson))
        "habits.list" -> habitsList(a)
        "habits.get" -> {
            val h = habitOr404(a.requireLong("id"))
            ok("habit" to habitJson(h, detailed = true, s = backend.settings(),
                done = backend.checkInsTodayAll(listOf(h.id))[h.id].orEmpty(),
                weekDone = backend.weekCompleteDaysBeforeAll(listOf(h))[h.id] ?: 0))
        }
        "habits.create" -> habitSave(a, null)
        "habits.update" -> habitSave(a, habitOr404(a.requireLong("id")))
        "habits.archive" -> {
            val h = habitOr404(a.requireLong("id"))
            // Removing a habit that is due today can complete the day: phone only.
            if (!h.archived && unlockPathOn(backend.settings()) && owedToday(h,
                    backend.checkInsTodayAll(listOf(h.id))[h.id].orEmpty(),
                    backend.weekCompleteDaysBeforeAll(listOf(h))[h.id] ?: 0)) {
                throw WeakenForbidden("a habit that is due today can only be archived on the phone")
            }
            backend.archiveHabit(h.id)
            ok("id" to h.id)
        }
        "habits.unarchive" -> {
            val h = habitOr404(a.requireLong("id"))
            if (h.archived && backend.saveHabit(h.copy(archived = false), h) == -1L) fail("conflict")
            else ok("id" to h.id)
        }
        "habits.reorder" -> habitReorder(a)
        "habits.checkin" -> habitCheckIn(a)
        "habits.undo" -> habitUndo(a)
        "tasks.list" -> tasksList(a)
        "tasks.get" -> {
            val t = taskOr404(a.requireLong("id"))
            ok(
                "task" to taskJson(t) + ("alarm" to backend.alarmConfig(OwnerKind.TASK, t.id)?.let(::alarmJson)) +
                    ("subtasks" to backend.subtasks(t.id).map(::taskJson)),
            )
        }
        "rules.list" -> rulesList()
        "rules.block_app" -> blockApp(a)
        "rules.block_site" -> blockSite(a)
        "rules.set_charging" -> setCharging(a)
        "rules.blockable_apps" -> {
            val blocked = backend.appRules().filter { it.rule == AppRule.LEISURE && !it.isWebsite }.map { it.key }.toSet()
            ok("apps" to backend.launchableApps().map { (label, pkg) -> Json.obj("label" to label, "pkg" to pkg, "blocked" to (pkg in blocked)) })
        }
        "settings.get" -> ok(
            "settings" to SettingsCodec.encode(backend.settings()).toSortedMap().mapValues { it.value.ifEmpty { null } },
            "tightenable" to TIGHTEN_KEYS.sorted(),
            "pendingWeakeningAt" to backend.pendingWeakeningAt(),
            "pendingKeys" to backend.pendingKeys(),
        )
        "settings.tighten" -> settingsTighten(a)
        "tasks.create" -> taskSave(a, null)
        "tasks.update" -> taskSave(a, taskOr404(a.requireLong("id")))
        "tasks.complete" -> {
            val t = taskOr404(a.requireLong("id"))
            if (t.completedAt != null) fail("already_done") else {
                val next = backend.completeTask(t.id)
                ok("id" to t.id, "next" to next?.let(::taskJson))
            }
        }
        "tasks.uncomplete" -> {
            val t = taskOr404(a.requireLong("id"))
            if (t.completedAt == null) fail("not_done") else {
                backend.uncompleteTask(t.id)
                ok("id" to t.id)
            }
        }
        "tasks.skip" -> {
            val t = taskOr404(a.requireLong("id"))
            when {
                t.completedAt != null -> fail("already_done")
                !t.repeats || t.parentId != null -> bad("only open recurring tasks can be skipped")
                else -> {
                    val next = backend.skipTask(t.id)
                    ok("id" to t.id, "due" to next?.toString(), "ended" to (next == null))
                }
            }
        }
        "tasks.delete" -> {
            val t = taskOr404(a.requireLong("id"))
            backend.deleteTask(t.id)
            ok("id" to t.id)
        }
        else -> fail("unknown_command")
    }

    private suspend fun statusJson(): Map<String, Any?> =
        backend.status() + Json.obj(
            "pendingWeakeningAt" to backend.pendingWeakeningAt(),
            "pendingKeys" to backend.pendingKeys(),
        )

    // ---- habits ----

    private suspend fun habitsList(a: RemoteArgs): Map<String, Any?> {
        val today = backend.today()
        val list = backend.habits(includeArchived = a.bool("all") == true)
        val s = backend.settings()
        val byHabit = backend.checkInsTodayAll(list.map { it.id })
        val week = backend.weekCompleteDaysBeforeAll(list)
        return ok("today" to today.toString(), "habits" to list.map {
            habitJson(it, detailed = false, s = s, done = byHabit[it.id].orEmpty(), weekDone = week[it.id] ?: 0)
        })
    }

    private suspend fun habitJson(
        h: HabitEntity, detailed: Boolean, s: Settings, done: List<CheckInEntity>, weekDone: Int,
    ): Map<String, Any?> {
        // Completion in units - the rule the phone and `status` already use.
        val units = HabitProgress.doneUnits(h, done)
        val m = Json.obj(
            "id" to h.id,
            "name" to h.name,
            "archived" to h.archived,
            "scheduledToday" to dueToday(h, weekDone),
            "doneToday" to done.size,
            "timesPerDay" to h.timesPerDay,
            "complete" to (units >= HabitProgress.required(h)),
            // doneUnits saturates at `required`, so over-target is raw quantity, never `units > required`.
            "overTarget" to (if (HabitProgress.isQuantity(h)) HabitProgress.quantity(done) > h.targetQuantity!! else done.size > h.timesPerDay),
            "mode" to h.checkInMode,
            "minutesPerCheckIn" to HabitProgress.rewardMinutes(h, s),
            "order" to h.sortOrder,
        )
        if (detailed) {
            m += Json.obj(
                "icon" to h.iconKey,
                "color" to colorHex(h.colorArgb),
                "schedule" to h.scheduleKind,
                "days" to RemoteArgs.maskToDays(h.weekdayMask),
                "every" to h.everyNDays,
                "rule" to h.scheduleRule,
                "perWeek" to if (h.scheduleKind == ScheduleKind.TIMES_PER_WEEK) h.timesPerWeek else null,
                "scheduleSummary" to HabitSchedule.summary(h),
                "anchor" to LocalDate.ofEpochDay(h.anchorEpochDay).toString(),
                "segment" to h.segment,
                "target" to h.targetQuantity,
                "unit" to h.unit,
                "streak" to backend.streak(h.id),
                "rewardMinutes" to HabitProgress.rewardMinutes(h, s),
                "overTargetReward" to h.overTargetReward,
                "photoRequired" to photoOn(h, s),
                "focusMin" to h.focusMinutes,
                "focusOptions" to TimedHabit.options(h, s).map { Json.obj("minutes" to it.minutes, "reward" to it.reward) },
                "stopwatch" to if (!h.stopwatch) null else Json.obj(
                    "rate" to TimedHabit.rate(h), "minMinutes" to TimedHabit.minSession(h), "capMinutes" to h.stopwatchCapMin,
                ),
                "remindDays" to if (h.reminderDays == 0) null else RemoteArgs.maskToDays(h.reminderDays),
                "message" to h.reminderMessage,
                "alarm" to backend.alarmConfig(OwnerKind.HABIT, h.id)?.let(::alarmJson),
                "checkInsToday" to done.map { Json.obj("id" to it.id, "at" to it.at, "quantity" to it.quantity) },
            )
        }
        return m
    }

    private suspend fun habitSave(a: RemoteArgs, existing: HabitEntity?): Map<String, Any?> {
        val s = backend.settings()
        val today = backend.today()
        soundArg(a)
        val name = a.text("name") ?: existing?.name ?: bad("missing name")
        val base = existing ?: HabitEntity(
            name = name,
            iconKey = "spark",
            colorArgb = DEFAULT_COLOR,
            anchorEpochDay = today.toEpochDay(),
            createdAt = backend.now(),
        )
        val habitRule = RecurrenceArgs.habitRule(a, LocalDate.ofEpochDay(base.anchorEpochDay))
        val schedule = a.enum<ScheduleKind>("schedule") ?: when {
            habitRule != null -> ScheduleKind.RULE
            a.has("per_week") -> ScheduleKind.TIMES_PER_WEEK
            a.has("days") -> ScheduleKind.WEEKDAYS
            else -> base.scheduleKind
        }
        if (schedule == ScheduleKind.RULE && habitRule == null && base.scheduleRule == null) bad("schedule=RULE needs rule=, weeks= or monthdays=")
        if (schedule == ScheduleKind.TIMES_PER_WEEK && !a.has("per_week") && base.timesPerWeek == 0) bad("schedule=TIMES_PER_WEEK needs per_week=")
        val h = base.copy(
            name = name,
            iconKey = a.text("icon") ?: base.iconKey,
            colorArgb = a.str("color")?.let(::parseColor) ?: base.colorArgb,
            timesPerDay = a.int("times", 1..20) ?: base.timesPerDay,
            scheduleKind = schedule,
            weekdayMask = a.weekdayMask("days") ?: base.weekdayMask,
            everyNDays = a.int("every", 1..365) ?: base.everyNDays,
            scheduleRule = habitRule?.toString() ?: base.scheduleRule,
            timesPerWeek = a.int("per_week", 1..7) ?: base.timesPerWeek,
            anchorEpochDay = (a.date("start", today) as? RemoteArgs.Field.Set)?.value ?: base.anchorEpochDay,
            segment = a.enum<DaySegment>("segment") ?: base.segment,
            targetQuantity = if (a.has("target")) a.str("target")?.takeIf { it != "none" }?.let { a.double("target", QTY_RANGE) } else base.targetQuantity,
            unit = if (a.has("unit")) a.text("unit") else base.unit,
            checkInMode = a.enum<CheckInMode>("mode") ?: base.checkInMode,
            reminderDays = when (a.str("remind_days")?.lowercase()) {
                null -> base.reminderDays
                "", "none", "all" -> 0
                else -> a.weekdayMask("remind_days")!!
            },
            reminderMessage = if (a.has("message")) a.text("message")?.takeIf { !it.equals("none", true) } else base.reminderMessage,
        ).let { h ->
            val reward = a.intOrNone(REWARD_KEYS, REWARD_RANGE)
            val photo = PHOTO_KEYS.firstNotNullOfOrNull(a::bool)
            h.copy(
                rewardMinutes = if (reward != null) reward.value else h.rewardMinutes,
                focusMinutes = a.intOrNone(FOCUS_KEYS, FocusMath.MINUTES_RANGE).let { if (it != null) it.value else h.focusMinutes },
                photoRequired = photo ?: h.photoRequired,
                focusOptions = when (val v = a.str("focus_options")?.trim()) {
                    null -> h.focusOptions
                    "", "none" -> null
                    else -> TimedHabit.format(runCatching { TimedHabit.parse(v) }.getOrElse { bad(it.message ?: "bad focus_options") })
                },
                stopwatch = a.bool("stopwatch") ?: h.stopwatch,
                overTargetReward = a.bool("over_target_reward") ?: h.overTargetReward,
                stopwatchRate = if (a.has("sw_rate")) a.double("sw_rate", TimedHabit.RATE_RANGE) else h.stopwatchRate,
                stopwatchMinMin = a.int("sw_min", 0..240) ?: h.stopwatchMinMin,
                stopwatchCapMin = a.intOrNone(listOf("sw_cap"), 1..1440).let { if (it != null) it.value else h.stopwatchCapMin },
                checkInMode = when {
                    a.has("mode") || photo == null -> h.checkInMode
                    photo -> CheckInMode.PHOTO
                    else -> CheckInMode.TAP
                },
            )
        }
        if (existing != null) {
            // Earning more per check-in or dropping photo proof weakens the habit: phone only.
            if (HabitProgress.rewardMinutes(h, s) > HabitProgress.rewardMinutes(existing, s)) {
                throw WeakenForbidden("reward minutes can only be lowered remotely")
            }
            if (photoOn(existing, s) && !photoOn(h, s)) {
                throw WeakenForbidden("photo proof can only be turned off on the phone")
            }
            if (!existing.overTargetReward && h.overTargetReward) {
                throw WeakenForbidden("reward beyond target can only be turned on on the phone")
            }
            timedWeakening(existing, h, s)?.let { throw WeakenForbidden(it) }
            // What is still owed today cannot be reduced remotely: that would be a way to complete the day.
            val day = backend.today()
            if (unlockPathOn(s) && owedToday(existing,
                    backend.checkInsTodayAll(listOf(existing.id))[existing.id].orEmpty(),
                    backend.weekCompleteDaysBeforeAll(listOf(existing))[existing.id] ?: 0)) {
                if (h.timesPerDay < existing.timesPerDay) throw WeakenForbidden("times per day can only be raised remotely while the habit is due")
                if (existing.scheduleKind == ScheduleKind.TIMES_PER_WEEK && h.timesPerWeek < existing.timesPerWeek) throw WeakenForbidden("times per week can only be raised remotely while the habit is due")
                existing.targetQuantity?.let { old ->
                    if (h.targetQuantity == null || h.targetQuantity < old) throw WeakenForbidden("the target can only be raised remotely while the habit is due")
                }
                if (!HabitSchedule.isScheduled(h, day)) throw WeakenForbidden("a habit that is due today cannot be rescheduled away from today remotely")
                // Moving an owed habit out of the current segment would empty that segment's gate.
                val minuteOfDay = java.time.LocalDateTime.ofInstant(
                    java.time.Instant.ofEpochMilli(backend.now()), java.time.ZoneId.systemDefault(),
                ).let { it.hour * 60 + it.minute }
                if (existing.segment != DaySegment.NONE && s.segmentMode && Segments.current(minuteOfDay, s) == existing.segment && h.segment != existing.segment) {
                    throw WeakenForbidden("a habit due in the current segment cannot be moved out of it remotely")
                }
            }
        }
        val alarm = checkAlarm(a, OwnerKind.HABIT, existing?.id ?: 0L, habit = true, forbidWeaken = existing != null)
        val id = backend.saveHabit(h, existing)
        if (id == -1L) return fail("conflict")
        alarm?.let { backend.saveAlarmConfig(it.copy(ownerId = id)) }
        return ok("id" to id)
    }

    /**
     * Timed sessions may only get stricter remotely: no higher earned-per-minute rate than before
     * (a habit that was not timed may gain sessions paying at most 1 earned min per focused min),
     * no lower stopwatch minimum, no higher or removed cap, and no turning timing off.
     */
    private fun timedWeakening(old: HabitEntity, new: HabitEntity, s: Settings): String? {
        val oldRate = TimedHabit.maxRate(old, s)
        val newRate = TimedHabit.maxRate(new, s)
        return when {
            TimedHabit.isTimed(old) && !TimedHabit.isTimed(new) -> "timed check-ins can only be turned off on the phone"
            old.stopwatch && !new.stopwatch -> "stopwatch mode can only be turned off on the phone"
            newRate != null && newRate > (oldRate ?: 1.0) + 1e-9 -> "focus rewards per minute can only be lowered remotely"
            old.stopwatch && TimedHabit.minSession(new) < TimedHabit.minSession(old) -> "the minimum session can only be raised remotely"
            old.stopwatch && old.stopwatchCapMin != null && (new.stopwatchCapMin ?: Int.MAX_VALUE) > old.stopwatchCapMin ->
                "the session cap can only be lowered remotely"
            else -> null
        }
    }

    /** True when completing the day would open apps (hard mode, the all-done unlock or the all-done reward). */
    private fun unlockPathOn(s: Settings): Boolean =
        s.hardMode || s.allDoneUnlock || s.rewardMode == RewardMode.ALL_DONE

    /** Scheduled today and not complete yet, judged like the app does (units, so quantity habits count by amount). */
    private fun owedToday(h: HabitEntity, done: List<CheckInEntity>, weekDone: Int): Boolean =
        dueToday(h, weekDone) && !HabitProgress.isComplete(h, done)

    /** Due today the way the Today list sees it: an "N times a week" habit whose quota is already met is not. */
    private fun dueToday(h: HabitEntity, weekDone: Int): Boolean =
        HabitSchedule.isDueOn(h, backend.today(), weekDone)

    /** Whether one more check-in of [h] (with [qty]) would make every habit scheduled today complete. */
    private suspend fun wouldCompleteDay(h: HabitEntity, qty: Double?, s: Settings): Boolean {
        val today = backend.today()
        val all = backend.habits(includeArchived = false)
        val week = backend.weekCompleteDaysBeforeAll(all)
        val byHabit = backend.checkInsTodayAll(all.map { it.id })
        val due = all.filter { dueToday(it, week[it.id] ?: 0) }
        if (due.none { it.id == h.id }) return false
        // Same rule as HabitService.allDone: bonus habits are not needed to close the day (except in the lump-sum mode).
        val core = if (s.rewardMode == RewardMode.ALL_DONE) due else due.filter { !it.bonus || it.id == h.id }
        return core.all {
            val list = byHabit[it.id].orEmpty()
            val withNew = if (it.id == h.id) {
                list + CheckInEntity(habitId = h.id, epochDay = today.toEpochDay(), at = backend.now(), quantity = qty, minutesEarned = 0)
            } else list
            HabitProgress.isComplete(it, withNew)
        }
    }

    private fun photoOn(h: HabitEntity, s: Settings) = h.checkInMode == CheckInMode.PHOTO || HabitProgress.photoRequired(h, s)

    private suspend fun habitCheckIn(a: RemoteArgs): Map<String, Any?> {
        val h = habitOr404(a.requireLong("id"))
        if (h.archived) return fail("archived")
        val s = backend.settings()
        // Proof (photo, focus session, amount) has to happen on the phone itself.
        if (photoOn(h, s)) return fail("photo_required", "This habit is checked in with a photo on the phone")
        if (TimedHabit.isTimed(h)) return fail("focus_required", "This habit is checked in by a focus session on the phone")
        val qty = a.double("qty", QTY_RANGE)
        if (h.targetQuantity != null && qty == null) return fail("amount_required", "This habit needs qty=")
        // The check-in that completes the day would unlock apps: that one is done on the phone.
        if (unlockPathOn(s) && wouldCompleteDay(h, qty, s)) {
            return fail("forbidden", "The check-in that completes the day can only be done on the phone")
        }
        val c = backend.checkIn(h.id, qty)
        return ok("id" to h.id, "checkInId" to c.id, "minutesEarned" to c.minutesEarned)
    }

    private suspend fun habitUndo(a: RemoteArgs): Map<String, Any?> {
        val h = habitOr404(a.requireLong("id"))
        val last = backend.checkInsToday(h.id).maxByOrNull { it.at } ?: return fail("nothing_to_undo")
        backend.undoCheckIn(last.id)
        return ok("id" to h.id, "checkInId" to last.id)
    }

    /** `ids=3,1,2` puts those habits first, in that order; the rest keep their relative order. */
    private suspend fun habitReorder(a: RemoteArgs): Map<String, Any?> {
        val ids = a.ids("ids") ?: bad("missing ids")
        val all = backend.habits(includeArchived = true)
        val byId = all.associateBy { it.id }
        ids.firstOrNull { it !in byId }?.let { throw NotFound("habit $it") }
        val ordered = reorder(all.sortedWith(compareBy({ it.sortOrder }, { it.id })).map { it.id }, ids)
        // Pre-validate every snapshot before the first save, so a conflict cannot leave a partial reorder behind.
        for (id in ordered) {
            if (backend.habit(id) != byId.getValue(id)) return fail("conflict")
        }
        ordered.forEachIndexed { i, id ->
            val h = byId.getValue(id)
            if (h.sortOrder != i && backend.saveHabit(h.copy(sortOrder = i), h) == -1L) return fail("conflict")
        }
        return ok("order" to ordered)
    }

    // ---- tasks ----

    private suspend fun tasksList(a: RemoteArgs): Map<String, Any?> {
        val today = backend.today().toEpochDay()
        val want = a.enum<TaskBucket>("bucket")
        val top = backend.openTasks().filter { it.parentId == null }
            .map { it to TaskService.bucketOf(it, today) }
            .filter { want == null || it.second == want }
            .sortedWith(compareBy({ it.second.ordinal }, { it.first.dueEpochDay ?: Long.MAX_VALUE }, { it.first.sortOrder }))
        return ok("tasks" to top.map { (t, b) -> taskJson(t) + ("bucket" to b) })
    }

    private fun taskJson(t: TaskEntity): Map<String, Any?> = Json.obj(
        "id" to t.id,
        "parentId" to t.parentId,
        "title" to t.title,
        "notes" to t.notes.ifEmpty { null },
        "due" to t.dueEpochDay?.let { LocalDate.ofEpochDay(it).toString() },
        "time" to t.dueMinuteOfDay?.let { "%02d:%02d".format(it / 60, it % 60) },
        "priority" to t.priority,
        "repeat" to t.repeatRule,
        "repeatFrom" to if (!t.repeats) null else if (t.repeatFromCompletion) "completion" else "due",
        "repeatSummary" to Recurrence.summary(t),
        "repeatStart" to t.repeatAnchorEpochDay?.let { LocalDate.ofEpochDay(it).toString() },
        "occurrence" to if (t.repeats) t.repeatOccurrence else null,
        "rewardMinutes" to t.rewardMinutes,
        "done" to (t.completedAt != null),
    )

    private suspend fun taskSave(a: RemoteArgs, existing: TaskEntity?): Map<String, Any?> {
        val today = backend.today()
        soundArg(a)
        val title = a.text("title") ?: existing?.title ?: bad("missing title")
        val parent = a.long("parent")?.let { pid ->
            val p = taskOr404(pid)
            if (p.parentId != null) bad("subtasks can only be one level deep")
            pid
        }
        val base = existing ?: TaskEntity(title = title, parentId = parent, createdAt = backend.now())
        val due = when (val d = a.date("due", today)) {
            is RemoteArgs.Field.Set -> d.value
            RemoteArgs.Field.Absent -> base.dueEpochDay
        }
        val time = when (val t = a.time("time")) {
            is RemoteArgs.Field.Set -> t.value
            RemoteArgs.Field.Absent -> base.dueMinuteOfDay
        }
        val repeatChanged = REPEAT_KEYS.any(a::has)
        val rule: String? = if (repeatChanged) {
            RecurrenceArgs.rule(a, base, LocalDate.ofEpochDay(due ?: today.toEpochDay()))?.toString()
        } else base.repeatRule
        val fromCompletion = when (a.str("repeat_from")?.lowercase()) {
            null -> base.repeatFromCompletion
            "due", "schedule", "date" -> false
            "completion", "done", "complete" -> true
            else -> bad("repeat_from must be due or completion")
        }
        if (rule != null && due == null && base.parentId == null) bad("repeating tasks need a due date")
        val t = base.copy(
            title = title,
            notes = if (a.has("notes")) a.str("notes").orEmpty() else base.notes,
            dueEpochDay = due,
            dueMinuteOfDay = if (due == null) null else time,
            priority = a.enum<Priority>("priority") ?: base.priority,
            repeatRule = rule,
            repeatFromCompletion = fromCompletion,
            // Re-anchor the series when its rule or date changes; save() fills it from due.
            repeatAnchorEpochDay = if (rule != base.repeatRule || due != base.dueEpochDay) null else base.repeatAnchorEpochDay,
            repeatOccurrence = if (rule != base.repeatRule) 1 else base.repeatOccurrence,
        ).let { t -> a.intOrNone(REWARD_KEYS, REWARD_RANGE)?.let { t.copy(rewardMinutes = it.value) } ?: t }
        if (existing != null && (t.rewardMinutes ?: 0) > (existing.rewardMinutes ?: 0)) {
            throw WeakenForbidden("task reward can only be lowered remotely")
        }
        val alarm = checkAlarm(a, OwnerKind.TASK, existing?.id ?: 0L, habit = false, forbidWeaken = existing != null)
        val id = backend.saveTask(t, existing)
        if (id == -1L) return fail("conflict")
        alarm?.let { backend.saveAlarmConfig(it.copy(ownerId = id)) }
        return ok("id" to id)
    }

    // ---- helpers ----

    // ---- alarms / reminders ----

    /**
     * Computes the alarm config before the owning entity is saved, refusing loosening transitions
     * unless [forbidWeaken] is false (a create has nothing to loosen). Returns null when no alarm
     * keys were given. The caller writes the returned config once the entity save succeeds, so the
     * base alarm is read exactly once per write.
     */
    private suspend fun checkAlarm(a: RemoteArgs, kind: OwnerKind, id: Long, habit: Boolean, forbidWeaken: Boolean): AlarmConfigEntity? {
        if (ALARM_KEYS.none(a::has) && !(habit && a.has("reminders"))) return null
        return alarmAfter(a, kind, id, habit, forbidWeaken)
    }

    /**
     * Applies alarm keys to the item's own config. For habits, `reminders=08:00,14:00,21:00` is
     * stored as a daily reminder at the latest time plus "minutes before" offsets for the others.
     */
    private suspend fun alarmAfter(a: RemoteArgs, kind: OwnerKind, id: Long, habit: Boolean, forbidWeaken: Boolean): AlarmConfigEntity {
        val base = backend.alarmConfig(kind, id)
            // A fresh row is off: only an explicit at_due turns the alarm on.
            ?: AlarmConfigEntity(ownerKind = kind, ownerId = id, atDue = false,
                style = com.earnd.app.ui.alarms.AlarmConfigs.initialStyle(kind))
        val nagMax = a.intOrNone(listOf("nag_max"), 1..100)
        val ringSec = a.intOrNone(listOf("ring_sec"), 1..600)
        val volume = a.intOrNone(listOf("volume"), 10..100)
        var c = base.copy(
            soundUri = if (a.has("sound")) soundArg(a) else base.soundUri,
            ringSec = if (ringSec != null) ringSec.value else base.ringSec,
            volumePct = if (volume != null) volume.value else base.volumePct,
            style = a.enum<AlarmStyle>("alarm") ?: base.style,
            atDue = a.bool("at_due") ?: base.atDue,
            offsetsBeforeMin = a.str("offsets")?.let { parseOffsets(it) } ?: base.offsetsBeforeMin,
            nagMode = a.enum<NagMode>("nag") ?: base.nagMode,
            nagEveryMin = a.int("nag_every", 1..1440) ?: base.nagEveryMin,
            nagMaxCount = if (nagMax != null) nagMax.value else base.nagMaxCount,
            vibrate = a.bool("vibrate") ?: base.vibrate,
            snoozeMaxCount = a.int("snooze_max", 0..20) ?: base.snoozeMaxCount,
        )
        if (habit && a.has("reminders")) {
            if (a.has("offsets")) bad("use either reminders or offsets for a habit")
            val times = parseTimes(a.str("reminders").orEmpty())
            c = if (times.isEmpty()) {
                c.copy(habitReminderMinuteOfDay = null, offsetsBeforeMin = "")
            } else {
                c.copy(habitReminderMinuteOfDay = times.last(), offsetsBeforeMin = times.dropLast(1).map { times.last() - it }.joinToString(","))
            }
        }
        // Turning nagging, the due alarm or a habit's reminders off is phone-only; nag_every/snooze_max are not banned.
        if (forbidWeaken && base.nagMode != NagMode.OFF && c.nagMode == NagMode.OFF) {
            throw WeakenForbidden("nagging can only be turned off on the phone")
        }
        if (forbidWeaken && base.atDue && !c.atDue) throw WeakenForbidden("the due alarm can only be turned off on the phone")
        if (forbidWeaken && habit && base.habitReminderMinuteOfDay != null && c.habitReminderMinuteOfDay == null) {
            throw WeakenForbidden("reminders can only be removed on the phone")
        }
        return c.copy(ownerKind = kind, ownerId = id)
    }

    /** Validated stored uri for `sound=` (null = default); absent key also gives null. */
    private suspend fun soundArg(a: RemoteArgs): String? {
        val v = a.str("sound") ?: return null
        return try { AlarmSounds.resolve(v, backend.sounds()) } catch (e: IllegalArgumentException) { bad(e.message ?: "bad sound") }
    }

    private fun alarmJson(c: AlarmConfigEntity): Map<String, Any?> {
        val offsets = c.offsetsBeforeMin.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
        return Json.obj(
            "reminders" to c.habitReminderMinuteOfDay?.let { r -> (offsets.map { r - it }.filter { it >= 0 } + r).distinct().sorted().map(::hhmm) },
            "style" to c.style,
            "atDue" to c.atDue,
            "offsets" to offsets.ifEmpty { null },
            "nag" to c.nagMode,
            "nagEvery" to c.nagEveryMin,
            "nagMax" to c.nagMaxCount,
            "vibrate" to c.vibrate,
            "snoozeMax" to c.snoozeMaxCount,
            "ringSec" to c.ringSec,
            "volume" to c.volumePct,
            "sound" to c.soundUri?.let { u -> AlarmSounds.filePath(u)?.let { "custom:" + it.name } ?: u },
        )
    }

    // ---- block rules ----

    private suspend fun rulesList(): Map<String, Any?> {
        val rules = backend.appRules().sortedBy { it.label.lowercase() }
        fun pick(rule: AppRule, web: Boolean) =
            rules.filter { it.rule == rule && it.isWebsite == web }.map { Json.obj("key" to it.key, "label" to it.label, "charging" to rateName(it.meterPct)) }
        return ok("blockedApps" to pick(AppRule.LEISURE, false), "blockedSites" to pick(AppRule.LEISURE, true), "alwaysOpen" to pick(AppRule.ALLOWED, false))
    }

    private suspend fun blockApp(a: RemoteArgs): Map<String, Any?> {
        val pkg = a.text("pkg") ?: bad("missing pkg")
        if (!PACKAGE_SHAPE.matches(pkg)) bad("bad pkg: $pkg")
        val label = a.text("label") ?: backend.launchableApps().firstOrNull { it.second == pkg }?.first ?: pkg
        backend.blockRule(pkg, label, isWebsite = false)
        return ok("pkg" to pkg, "label" to label)
    }

    private fun rateName(pct: Int?) = Charging.effective(pct).toString()

    /** Charging may only get stricter remotely: a higher rate. */
    private suspend fun setCharging(a: RemoteArgs): Map<String, Any?> {
        val pkg = a.text("pkg") ?: bad("missing pkg")
        val raw = a.str("rate") ?: bad("missing rate (0, 25, 50, 75 or 100)")
        val rate = Charging.parse(raw) ?: bad("bad rate: $raw (0, 25, 50, 75 or 100)")
        val cur = backend.appRules().firstOrNull { it.rule == AppRule.LEISURE && !it.isWebsite && it.key == pkg }
            ?: throw NotFound("blocked app $pkg")
        if (Charging.loosens(cur.meterPct, rate.pct)) {
            throw WeakenForbidden("lowering a rate can only be done on the phone")
        }
        val curPct = Charging.effective(cur.meterPct)
        if (curPct == rate.pct) return ok("pkg" to pkg, "rate" to rateName(rate.pct), "changed" to false)
        // The backend re-reads before applying: the change may queue instead of landing now.
        val appliesAt = backend.setCharging(pkg, rate.pct)
        val queued = appliesAt > backend.now()
        val m = ok("pkg" to pkg, "rate" to rateName(rate.pct), "changed" to !queued).toMutableMap()
        if (queued) m["appliesAt"] = appliesAt
        return m
    }

    private suspend fun blockSite(a: RemoteArgs): Map<String, Any?> {
        val raw = a.text("domain") ?: bad("missing domain")
        val host = normalizeHost(raw)?.takeIf { HOST_SHAPE.matches(it) && it.length <= 253 } ?: bad("bad domain: $raw")
        backend.blockRule(host, host, isWebsite = true)
        return ok("domain" to host)
    }

    // ---- settings ----

    /** Applies key=value pairs only if the result is not weakening by the phone UI's own rule. */
    private suspend fun settingsTighten(a: RemoteArgs): Map<String, Any?> {
        if (a.keys.isEmpty()) bad("give key=value pairs; tightenable: ${TIGHTEN_KEYS.sorted().joinToString(" ")}")
        a.keys.firstOrNull { it !in TIGHTEN_KEYS }?.let { throw WeakenForbidden("$it cannot be changed remotely") }
        val old = backend.settings()
        val enc = SettingsCodec.encode(old).toMutableMap()
        val wanted = a.keys.associateWith { k -> normalizeSetting(k, a.str(k)!!.trim(), enc.getValue(k)) }
        enc += wanted
        val new = SettingsCodec.decode(enc)
        val got = SettingsCodec.encode(new)
        wanted.forEach { (k, v) -> if (got[k] != v) bad("bad $k: ${a.str(k)}") }
        checkSettingRanges(new)
        if (new == old) return ok("changed" to false)
        if (SettingsChanges.isWeakening(old, new)) throw WeakenForbidden("that change loosens blocking; only the phone can do it")
        (backend.flipCheck(new.resetPeriod) as? FlipResult.RefusedResidualDebt)?.let {
            throw WeakenForbidden("flipping to daily would strand ${it.residualMinutes} min of debt; only the phone can do it")
        }
        if (!backend.saveSettings(old, new)) return fail("conflict", "settings changed meanwhile; retry")
        return ok("changed" to true, "settings" to wanted.keys.sorted().associateWith { got.getValue(it).ifEmpty { null } })
    }

    private fun normalizeSetting(key: String, v: String, current: String): String {
        val l = v.lowercase()
        return when {
            l.isEmpty() || l == "none" -> ""
            current == "true" || current == "false" -> when (l) {
                "on", "yes", "1" -> "true"
                "off", "no", "0" -> "false"
                else -> l
            }
            (key.endsWith("StartMin") || key.endsWith("EndMin")) && ':' in v ->
                ((RemoteArgs(mapOf(key to v)).time(key) as RemoteArgs.Field.Set).value ?: bad("bad $key")).toString()
            v.first().isLetter() -> v.uppercase()
            else -> v
        }
    }

    private fun checkSettingRanges(s: Settings) {
        fun chk(k: String, v: Int?, r: IntRange) { if (v != null && v !in r) bad("$k must be ${r.first}..${r.last}") }
        chk("unlockCapMin", s.unlockCapMin, UnlockCap.MIN..UnlockCap.MAX)
        chk("borrowCapMin", s.borrowCapMin, 0..120)
        chk("reserveMax", s.reserveMax, 0..30)
        chk("rollingExpiryHours", s.rollingExpiryHours, 1..Settings.MAX_ROLLING_EXPIRY_HOURS)
        chk("weakenCooldownMin", s.weakenCooldownMin, 0..1440)
        chk("bedtimeStartMin", s.bedtimeStartMin, 0..1439)
        chk("bedtimeEndMin", s.bedtimeEndMin, 0..1439)
        chk("bedtimeGraceMin", s.bedtimeGraceMin, 0..15)
        chk("defaultTaskRewardMin", s.defaultTaskRewardMin, SETTINGS_REWARD_RANGE)
        chk("defaultHabitRewardMin", s.defaultHabitRewardMin, SETTINGS_REWARD_RANGE)
    }

    private suspend fun habitOr404(id: Long) = backend.habit(id) ?: throw NotFound("habit $id")
    private suspend fun taskOr404(id: Long) = backend.task(id) ?: throw NotFound("task $id")

    private class NotFound(message: String) : Exception(message)
    private class ForbiddenField(message: String) : Exception(message)
    private class WeakenForbidden(message: String) : Exception(message)

    companion object {
        val COMMANDS = setOf(
            "help", "status", "audit.list", "sounds.list",
            "habits.list", "habits.get", "habits.create", "habits.update", "habits.archive",
            "habits.unarchive", "habits.reorder",
            "habits.checkin", "habits.undo",
            "tasks.list", "tasks.get", "tasks.create", "tasks.update",
            "tasks.complete", "tasks.uncomplete", "tasks.skip", "tasks.delete",
            "rules.list", "rules.block_app", "rules.block_site", "rules.blockable_apps", "rules.set_charging",
            "settings.get", "settings.tighten",
        )
        private val READ_ONLY = setOf(
            "help", "status", "audit.list", "sounds.list", "habits.list", "habits.get", "tasks.list", "tasks.get",
            "rules.list", "rules.blockable_apps", "settings.get",
        )

        /** Command roots that are never available remotely, whatever follows them. */
        val FORBIDDEN_ROOTS = setOf(
            "unlock", "lock", "session", "sessions", "spend", "balance", "bank", "ledger",
            "apps", "app", "block", "blocking", "blocklist", "bedtime", "vacation",
            "setting", "hardmode", "remote", "unblock", "allow",
            "reward", "rewards", "segment", "segments", "guard", "notify", "focus",
        )

        /**
         * Roots with a fixed set of allowed commands: anything else under them (e.g. `rules.unblock`,
         * `settings.set`) is refused as forbidden rather than unknown.
         */
        private val GUARDED_ROOTS = setOf("rules", "settings")

        private val FOCUS_KEYS = listOf("focus_min")
        private val REWARD_KEYS = listOf("minutes", "rewardMinutes", "reward")
        private val REPEAT_KEYS = listOf("repeat", "days", "interval", "monthday", "nth", "count", "until")
        private val PHOTO_KEYS = listOf("photo", "photoRequired")
        private val REWARD_RANGE = 0..240

        /**
         * Defaults are a setting, not a payout: the phone UI and the codec both stop at 600.
         * REWARD_RANGE stays at 240 for habit/task creation: the remote direction is lower-only,
         * and [com.earnd.app.ui.settings.SettingsChanges] classifies a default raise as weakening anyway.
         */
        private val SETTINGS_REWARD_RANGE = 0..600
        private val ALARM_KEYS = listOf("alarm", "at_due", "offsets", "nag", "nag_every", "nag_max", "vibrate", "snooze_max", "ring_sec", "volume", "sound")

        /** Settings keys `settings.tighten` accepts (and then only for non-weakening values). */
        val TIGHTEN_KEYS = setOf(
            "hardMode", "blockingEnabled", "allDoneUnlock", "resetPeriod", "weakenCooldownMin",
            "bedtimeEnabled", "bedtimeStartMin", "bedtimeEndMin", "bedtimeGraceMin",
            "defaultTaskRewardMin", "defaultHabitRewardMin", "rewardMode", "photoRequiredDefault",
            "unlockCapMin", "borrowCapMin", "reserveMax", "removalPuzzle", "comebackBonus", "rollingExpiryHours",
        )

        private val PACKAGE_SHAPE = Regex("[A-Za-z][A-Za-z0-9_]*([.][A-Za-z][A-Za-z0-9_]*)+")
        private val HOST_SHAPE = Regex("([a-z0-9]([a-z0-9-]*[a-z0-9])?[.])+[a-z]([a-z0-9-]*[a-z0-9])?")

        fun hhmm(m: Int) = "%02d:%02d".format(m / 60, m % 60)

        /** `08:00,14:00` -> sorted distinct minutes of day; `none` -> empty. */
        fun parseTimes(v: String): List<Int> {
            if (v.isBlank() || v.equals("none", true)) return emptyList()
            val list = v.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { t ->
                (RemoteArgs(mapOf("t" to t)).time("t") as? RemoteArgs.Field.Set)?.value ?: bad("bad reminders: $t")
            }.distinct().sorted()
            if (list.size > 12) bad("too many reminders (max 12)")
            return list
        }

        /** `60,15` -> "60,15"; `none` -> "". */
        fun parseOffsets(v: String): String {
            if (v.isBlank() || v.equals("none", true)) return ""
            return v.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                .map { it.toIntOrNull()?.takeIf { n -> n in 1..10_080 } ?: bad("bad offsets: $it") }
                .distinct().sortedDescending().joinToString(",")
        }

        private val COMMAND_SHAPE = Regex("[a-z][a-z0-9_]{0,23}([.][a-z][a-z0-9_]{0,23})?")
        private val QTY_RANGE = 0.0..1_000_000.0

        /** [wanted] first in the given order, then the remaining ids of [current] in their order. */
        fun reorder(current: List<Long>, wanted: List<Long>): List<Long> {
            val w = wanted.toSet()
            return wanted.filter { it in current } + current.filterNot { it in w }
        }

        fun isForbidden(cmd: String): Boolean {
            val root = cmd.substringBefore('.')
            return root in FORBIDDEN_ROOTS || (root in GUARDED_ROOTS && cmd !in COMMANDS)
        }

        private const val DEFAULT_COLOR = 0xFFFFB000.toInt()

        fun parseColor(s: String): Int {
            val hex = s.removePrefix("#")
            val v = hex.toLongOrNull(16) ?: bad("bad color: $s")
            return when (hex.length) {
                6 -> (0xFF000000 or v).toInt()
                8 -> v.toInt()
                else -> bad("bad color: $s")
            }
        }

        fun colorHex(argb: Int) = "#%06X".format(argb and 0xFFFFFF)

        private fun ok(vararg pairs: Pair<String, Any?>): Map<String, Any?> = Json.obj("ok" to true, *pairs)
        private fun fail(code: String, message: String? = null): Map<String, Any?> =
            Json.obj("ok" to false, "error" to code, "message" to message)
    }
}
