package com.earnd.app.domain

import com.earnd.app.data.Settings
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.CheckInDao
import com.earnd.app.data.dao.HabitDao
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.CheckInMode
import com.earnd.app.data.entity.DaySegment
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.RewardMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import java.time.LocalDate

/**
 * A habit's progress for one day. [done] and [required] are comparable units; for quantity
 * habits [quantity] holds the amount logged so far against `habit.targetQuantity`.
 */
data class HabitDay(
    val habit: HabitEntity, val done: Int, val required: Int, val quantity: Double = 0.0,
    val comebackMissed: Int = 0,
    /** Minutes already paid by this day's check-ins beyond [required]; 0 for quantity habits. */
    val overEarned: Int = 0,
) {
    val complete: Boolean get() = done >= required
}

/**
 * A saved check-in and the comeback bonus it earned on top of `minutesEarned`. [dayBonus] is the
 * "all done" lump sum this tap credited (0 unless it completed the day in that reward mode).
 */
data class CheckInResult(val checkIn: CheckInEntity, val bonus: Int, val dayBonus: Int = 0)

/** What an undone check-in left behind: its photo (to delete) and minutes already spent, now owed again. */
data class Undone(val photoPath: String?, val owedMin: Int)

open class HabitService(
    private val habits: HabitDao,
    private val checkIns: CheckInDao,
    private val bank: TimeBank,
    private val clock: Clock,
    private val bus: ChangeBus,
    private val settings: SettingsRepository? = null,
    /** Makes a check-in and its ledger entries one unit; share the bank's transactor in production. */
    private val tx: Transactor = MutexTransactor(),
    /** Null until wired: a deleted habit's photo names go here after the rows are gone. */
    private val photoDeleter: ((String) -> Unit)? = null,
    /** How often the observed streams re-check the date, so they roll over at midnight. */
    private val dayTickMs: Long = 30_000,
) {
    /** Emits today's date now and again whenever it changes; observed lists must not freeze on the day they were collected. */
    private fun todayChanges(): Flow<LocalDate> = flow {
        var last: LocalDate? = null
        while (true) {
            val t = clock.today()
            if (t != last) { last = t; emit(t) }
            delay(dayTickMs)
        }
    }

    fun isScheduled(h: HabitEntity, day: LocalDate): Boolean = HabitSchedule.isScheduled(h, day)

    private suspend fun settingsNow(): Settings = settings?.current() ?: Settings()

    private fun dayOf(h: HabitEntity, cs: List<CheckInEntity>, missed: Int = 0) = HabitDay(
        h, HabitProgress.doneUnits(h, cs), HabitProgress.required(h), HabitProgress.quantity(cs), missed,
        overEarned(h, cs),
    )

    /** Minutes this day's overflow check-ins earned beyond the target; quantity habits earn once, so 0. */
    private fun overEarned(h: HabitEntity, cs: List<CheckInEntity>): Int =
        if (HabitProgress.isQuantity(h)) 0
        else cs.sortedBy { it.at }.drop(HabitProgress.required(h)).sumOf { it.minutesEarned }

    /** Days on which [h] was complete or a check-in earned minutes. */
    private fun activeDays(h: HabitEntity, cs: List<CheckInEntity>): Set<Long> =
        cs.groupBy { it.epochDay }.filter { (_, d) -> HabitProgress.isComplete(h, d) || d.any { it.minutesEarned > 0 } }.keys

    /** Per habit: missed occasions a check-in today would be a comeback from (0 when the bonus does not apply). */
    private suspend fun comebackMissed(hs: List<HabitEntity>, today: LocalDate, todays: List<CheckInEntity>): Map<Long, Int> {
        val s = settingsNow()
        if (!s.comebackBonus || s.rewardMode != RewardMode.PER_CHECKIN || hs.isEmpty()) return emptyMap()
        val past = checkIns.between(today.minusDays(Comeback.LOOKBACK_DAYS).toEpochDay(), today.toEpochDay() - 1)
        val byHabit = (past + todays).groupBy { it.habitId }
        return hs.associate { h ->
            h.id to Comeback.missedOccasions(h, today, activeDays(h, byHabit[h.id].orEmpty()), skip = { s.onVacation(it.toEpochDay()) })
        }
    }

    /** Habits scheduled today with their progress; follows the date across midnight. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeToday(): Flow<List<HabitDay>> = todayChanges().flatMapLatest { today ->
        combine(habits.observeActive(), checkIns.observeForDay(today.toEpochDay())) { hs, cs ->
            val byHabit = cs.groupBy { it.habitId }
            val week = weekDoneBefore(hs, today)
            val due = hs.filter { HabitSchedule.isDueOn(it, today, week[it.id] ?: 0) }
            val missed = comebackMissed(due, today, cs)
            due.map { dayOf(it, byHabit[it.id].orEmpty(), missed[it.id] ?: 0) }
        }
    }

    /** Every active habit with today's progress, flagged whether it is due today. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeAllActive(): Flow<List<Pair<HabitDay, Boolean>>> = todayChanges().flatMapLatest { today ->
        combine(habits.observeActive(), checkIns.observeForDay(today.toEpochDay())) { hs, cs ->
            val byHabit = cs.groupBy { it.habitId }
            val week = weekDoneBefore(hs, today)
            val missed = comebackMissed(hs, today, cs)
            hs.map { dayOf(it, byHabit[it.id].orEmpty(), missed[it.id] ?: 0) to HabitSchedule.isDueOn(it, today, week[it.id] ?: 0) }
        }
    }

    /** Per TIMES_PER_WEEK habit: complete days in [day]'s week before [day]. */
    private suspend fun weekDoneBefore(hs: List<HabitEntity>, day: LocalDate): Map<Long, Int> {
        val flexible = hs.filter { it.scheduleKind == com.earnd.app.data.entity.ScheduleKind.TIMES_PER_WEEK }
        val mon = HabitSchedule.weekStart(day)
        if (flexible.isEmpty() || mon == day) return emptyMap()
        val byHabitDay = checkIns.between(mon.toEpochDay(), day.toEpochDay() - 1).groupBy { it.habitId }
        return flexible.associate { h ->
            h.id to byHabitDay[h.id].orEmpty().groupBy { it.epochDay }.count { (_, cs) -> HabitProgress.isComplete(h, cs) }
        }
    }

    fun observeArchived(): Flow<List<HabitEntity>> = habits.observeArchived()

    /** Progress of every habit scheduled on [day]. */
    suspend fun daySummary(day: LocalDate): List<HabitDay> {
        val byHabit = checkIns.forDay(day.toEpochDay()).groupBy { it.habitId }
        val hs = habits.active()
        val week = weekDoneBefore(hs, day)
        return hs.filter { HabitSchedule.isDueOn(it, day, week[it.id] ?: 0) }.map { dayOf(it, byHabit[it.id].orEmpty()) }
    }

    /** Progress of every habit scheduled on [day]; follows check-ins and habit edits. */
    fun observeDay(day: LocalDate): Flow<List<HabitDay>> =
        combine(habits.observeActive(), checkIns.observeForDay(day.toEpochDay())) { hs, cs ->
            val byHabit = cs.groupBy { it.habitId }
            val week = weekDoneBefore(hs, day)
            hs.filter { HabitSchedule.isDueOn(it, day, week[it.id] ?: 0) }.map { dayOf(it, byHabit[it.id].orEmpty()) }
        }

    /**
     * Records a check-in for today, or backfills [onDay] (past only). A backfill mints the day's usual
     * minutes as lots born on that day's last instant, so they are already expired: never spendable,
     * and the next sweep salvages a fifth into the reserve exactly as it does at midnight.
     * The check-in row itself records no minutes: nothing was handed over now, and the home
     * confirmation and the habit's history must not claim otherwise.
     * Counted habits take unlimited check-ins (`timesPerDay` is the target; overflow earns at most +50% of the day's reward); quantity
     * habits add up amounts and earn once on reaching the target. In "only when everything is
     * done" reward mode single check-ins earn nothing; the day's lump sum is credited once all
     * scheduled habits are complete, and only for today.
     */
    suspend fun checkIn(
        habitId: Long, quantity: Double? = null, photoPath: String? = null, creditBank: Boolean = true,
        onDay: java.time.LocalDate? = null,
    ): CheckInEntity =
        checkInWithBonus(habitId, quantity, photoPath, creditBank, onDay = onDay).checkIn

    /**
     * As [checkIn]; [rewardOverride] replaces the habit reward (focus duration option, stopwatch).
     * The first earning check-in after a lapse also earns a COMEBACK ledger entry on the same source,
     * so undoing the check-in reverses both. A backfill through [onDay] earns no comeback and never
     * pays the day's lump; its base minutes are minted as already-expired lots on [onDay] itself.
     */
    open suspend fun checkInWithBonus(
        habitId: Long, quantity: Double? = null, photoPath: String? = null, creditBank: Boolean = true,
        rewardOverride: Int? = null, onDay: java.time.LocalDate? = null,
    ): CheckInResult = tx.run {
        val h = requireNotNull(habits.get(habitId)) { "No habit $habitId" }
        val s = settingsNow()
        val now = clock.now()
        val day = onDay ?: clock.localDate(now)
        require(!day.isAfter(clock.today())) { "Cannot check in for a future day" }
        // A backfill is a day already lived: its minutes are minted dated to that day, so the sweep
        // salvages their fifth and nothing lands in today's balance.
        val backfill = day.isBefore(clock.today())
        val before = checkIns.forHabitDay(habitId, day.toEpochDay())
        val draft = CheckInEntity(habitId = habitId, epochDay = day.toEpochDay(), at = now, quantity = quantity,
            photoPath = photoPath, minutesEarned = 0)
        val perCheckIn = creditBank && s.rewardMode == RewardMode.PER_CHECKIN &&
            HabitProgress.earns(h, before, before + draft)
        val base = clampReward(rewardOverride ?: HabitProgress.rewardMinutes(h, s))
        val minutes = if (!perCheckIn) 0
            else if (HabitProgress.isQuantity(h)) base else HabitProgress.checkInReward(h, before, base)
        val bonus = if (!backfill && minutes > 0 && s.comebackBonus) {
            val past = checkIns.forHabitBetween(habitId, day.minusDays(Comeback.LOOKBACK_DAYS).toEpochDay(), day.toEpochDay())
            Comeback.bonus(minutes, Comeback.missedOccasions(h, day, activeDays(h, past), skip = { s.onVacation(it.toEpochDay()) }))
        } else 0
        // A backfill's row states no minutes: the tap hands nothing over now, so the confirmation and
        // the habit's history must not read like a payment.
        val c = draft.copy(minutesEarned = if (backfill) 0 else minutes)
        val saved = c.copy(id = checkIns.insert(c))
        // A counted habit's overflow past the target is a bonus, not the day's work: it mints as its
        // own kind, with the shorter life that keeps it from becoming next week's balance — and the
        // reserve does not keep it.
        val overflow = if (!HabitProgress.isQuantity(h) && before.size >= HabitProgress.required(h)) minutes else 0
        val baseEarned = minutes - overflow
        // A backfilled lot is dated to the last instant of its own day: out of the wake-day window,
        // bucketed to the day it was earned, and dead before the next balance read.
        val earnedAt = if (backfill) clock.startOfDay(day.plusDays(1)) - 1 else null
        if (baseEarned > 0) bank.earn(baseEarned, LedgerKind.EARN_HABIT, OwnerKind.HABIT, saved.id, earnedAt = earnedAt)
        if (overflow > 0) bank.earn(overflow, LedgerKind.EARN_BONUS, OwnerKind.HABIT, saved.id, premium = true, earnedAt = earnedAt)
        if (bonus > 0) bank.earn(bonus, LedgerKind.COMEBACK, OwnerKind.HABIT, saved.id, premium = true)
        // The lump closes a day that is being lived, never one that was missed.
        val dayBonus = if (!backfill && creditBank && s.rewardMode == RewardMode.ALL_DONE)
            settleDayBonus(day, s, allowPayout = day == clock.today()) else 0
        // The all-done window is bought by a check-in that credited the wallet; a remote check-in
        // (creditBank = false) buys nothing, and the legacy walk below must agree or it would pin
        // the same instant on the first lock consult. A tap that completes an already-done day but
        // pays the late lump pins its own instant; an existing anchor makes that a no-op. Only today
        // is pinned: a backfill is never read.
        if (creditBank && day == clock.today() && allDone(day) &&
            dayPaid(day, checkIns.forDay(day.toEpochDay()), s)) pinAnchor(day, now)
        bus.emit(ChangeKind.CHECKINS)
        CheckInResult(saved, bonus, dayBonus)
    }

    /** Removes a check-in and reverses the minutes it earned. Returns the photo path (if any) and what is now owed. */
    suspend fun undoCheckIn(checkInId: Long): Undone = tx.run {
        val c = checkIns.get(checkInId) ?: return@run Undone(null, 0)
        checkIns.deleteById(checkInId)
        val owed = bank.reverse(OwnerKind.HABIT, checkInId)
        settleDayBonus(LocalDate.ofEpochDay(c.epochDay), settingsNow(), allowPayout = false)
        bus.emit(ChangeKind.CHECKINS)
        Undone(c.photoPath, owed)
    }

    /**
     * Credits or takes back the "all done" lump sum so it matches the day's state; returns what it
     * credited. The lump is flat ([ALL_DONE_BONUS_MIN]) whatever the habits are worth: the
     * completion is the reward, and a day of zero-value habits still closes.
     */
    private suspend fun settleDayBonus(day: LocalDate, s: Settings, allowPayout: Boolean = day == clock.today()): Int {
        val source = dayBonusSource(day)
        val credited = bank.netFor(OwnerKind.HABIT, source) > 0
        val done = allDone(day)
        if (done && !credited && s.rewardMode == RewardMode.ALL_DONE && allowPayout) {
            bank.earn(ALL_DONE_BONUS_MIN, LedgerKind.EARN_BONUS, OwnerKind.HABIT, source, premium = true)
            return ALL_DONE_BONUS_MIN
        } else if (!done && credited) {
            bank.reverse(OwnerKind.HABIT, source)
        }
        return 0
    }

    /**
     * The habits that have to be done to close a day: all of them, minus the ones flagged as bonus. The lump-sum
     * "only when everything is done" reward mode keeps counting every habit, so its payout stays whole.
     */
    private suspend fun core(summary: List<HabitDay>): List<HabitDay> =
        if (settingsNow().rewardMode == RewardMode.ALL_DONE) summary else summary.filterNot { it.habit.bonus }

    /** True when at least one core habit is scheduled on [day] and every core habit is complete. */
    suspend fun allDone(day: LocalDate): Boolean {
        val summary = core(daySummary(day))
        return summary.isNotEmpty() && summary.all { it.complete }
    }

    /**
     * True when [day]'s check-ins credited the wallet, so a window is owed: the ALL_DONE lump was
     * paid, or a PER_CHECKIN tap earned minutes. Completeness alone buys nothing.
     */
    private suspend fun dayPaid(day: LocalDate, dayCheckIns: List<CheckInEntity>, s: Settings): Boolean =
        if (s.rewardMode == RewardMode.ALL_DONE) bank.netFor(OwnerKind.HABIT, dayBonusSource(day)) > 0
        else dayCheckIns.any { it.minutesEarned > 0 }

    /**
     * The instant at which [day]'s all-done window opened, or null when no window was bought.
     * The window is bought once, at the instant the day first became complete *and* paid; it is not
     * refunded or restarted. A habit added for the same day, or a completion undone, does not revoke
     * it — it runs to `min(midnight, anchor + cap)`. Nothing extends it.
     *
     * Known limit: on the upgrade day only, an ALL_DONE day paid before an app update that ships
     * this rule has no anchor and still pins at completion (no worse than before).
     */
    suspend fun allDoneSince(day: LocalDate): Long? {
        anchor(day)?.let { return it }
        val summary = core(daySummary(day))
        if (summary.isEmpty() || !summary.all { it.complete }) return null
        // A window is bought by credit, not by completeness: ALL_DONE needs the day's lump credited
        // (a remote path checks in with creditBank = false), PER_CHECKIN needs a tap that paid itself.
        // The walk below must not pin what the predicate rejects.
        val s = settingsNow()
        val dayCheckIns = checkIns.forDay(day.toEpochDay()).sortedBy { it.at }
        if (!dayPaid(day, dayCheckIns, s)) return null
        // Legacy fallback: no anchor yet, so walk the surviving check-ins in [CheckInEntity.at] order.
        // The window opens when both halves of dayPaid hold, so take the later of the completing tap
        // and the first tap that credited the wallet (the ALL_DONE lump is not a check-in `at`).
        val watched = summary.map { it.habit }.associateBy { it.id }
        val sofar = mutableMapOf<Long, MutableList<CheckInEntity>>()
        var completeAt: Long? = null
        for (c in dayCheckIns) {
            val h = watched[c.habitId] ?: continue
            sofar.getOrPut(h.id) { mutableListOf() } += c
            if (summary.all { HabitProgress.isComplete(it.habit, sofar[it.habit.id].orEmpty()) }) {
                completeAt = c.at
                break
            }
        }
        val paidAt = if (s.rewardMode == RewardMode.ALL_DONE) 0L
            else dayCheckIns.firstOrNull { it.minutesEarned > 0 }?.at ?: 0L
        val at = maxOf(completeAt ?: return null, paidAt)
        pinAnchor(day, at)
        return at
    }

    /** Raw setting holding a day's pinned first-complete instant; one row per completed day. */
    private fun anchorKey(day: LocalDate) = "$ANCHOR_PREFIX${day.toEpochDay()}"

    private suspend fun anchor(day: LocalDate): Long? = settings?.rawGet(anchorKey(day))?.toLongOrNull()

    /**
     * Pins the instant once — a later completion never moves it and an undo never clears it — and
     * prunes anchors past [ANCHOR_KEEP_DAYS]. Runs once per completing check-in, so no timer needed.
     */
    private suspend fun pinAnchor(day: LocalDate, at: Long) {
        val repo = settings ?: return
        repo.rawPutIfAbsent(anchorKey(day), at.toString())
        repo.pruneRaw(ANCHOR_PREFIX, ANCHOR_KEEP_DAYS, clock.today())
    }

    /** True when [segment] has at least one habit scheduled on [day] and all of them are complete. */
    suspend fun segmentDone(day: LocalDate, segment: DaySegment): Boolean {
        if (segment == DaySegment.NONE) return false
        val inSegment = core(daySummary(day)).filter { it.habit.segment == segment }
        return inSegment.isNotEmpty() && inSegment.all { it.complete }
    }

    /** True when some habit is still due on [day]; a weekly habit whose quota is already met does not count, so it does not keep apps locked. */
    suspend fun anythingScheduled(day: LocalDate): Boolean = daySummary(day).isNotEmpty()

    /** Whether [h] is complete on [day]; quantity habits compare the summed amount. */
    suspend fun isComplete(h: HabitEntity, day: LocalDate): Boolean =
        HabitProgress.isComplete(h, checkIns.forHabitDay(h.id, day.toEpochDay()))

    private suspend fun unitsByDay(h: HabitEntity, from: LocalDate, to: LocalDate): Map<Long, Int> =
        checkIns.forHabitBetween(h.id, from.toEpochDay(), to.toEpochDay())
            .groupBy { it.epochDay }.mapValues { (_, cs) -> HabitProgress.doneUnits(h, cs) }

    /** Current streak; vacation days are skipped. */
    suspend fun streak(habitId: Long, today: LocalDate): Int {
        val h = habits.get(habitId) ?: return 0
        return streak(h, today)
    }

    /** Current streak for a loaded [h] (e.g. the detail screen's archived=false stats view). */
    suspend fun streak(h: HabitEntity, today: LocalDate): Int {
        val s = settingsNow()
        val counts = unitsByDay(h, today.minusDays(366), today)
        return HabitSchedule.streak(h, today, counts, skip = { s.onVacation(it.toEpochDay()) })
    }

    /**
     * (strict, active) streaks for many habits from one 366-day read and one settings read.
     * Strict counts done-units per day; active counts check-in presence per day. A habit whose
     * computation throws keeps (0, 0) instead of failing the whole batch (the list UI's old
     * per-row runCatching, moved inside).
     */
    suspend fun streaks(hs: List<HabitEntity>, today: LocalDate): Map<Long, Pair<Int, Int>> {
        if (hs.isEmpty()) return emptyMap()
        val s = settingsNow()
        val from = today.minusDays(366).toEpochDay()
        val byHabit = checkIns.between(from, today.toEpochDay()).groupBy { it.habitId }
        return hs.associate { h ->
            val pair = try {
                val days = byHabit[h.id].orEmpty().groupBy { it.epochDay }
                val units = days.mapValues { (_, cs) -> HabitProgress.doneUnits(h, cs) }
                val presence = days.mapValues { it.value.size }
                HabitSchedule.streak(h, today, units, skip = { s.onVacation(it.toEpochDay()) }) to
                    HabitSchedule.activeStreak(h, today, presence, skip = { s.onVacation(it.toEpochDay()) })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                0 to 0
            }
            h.id to pair
        }
    }

    /** Consecutive scheduled days with any check-in, even short of the daily target; vacation days are skipped. */
    suspend fun activeStreak(habitId: Long, today: LocalDate): Int {
        val h = habits.get(habitId) ?: return 0
        val s = settingsNow()
        val counts = checkIns.forHabitBetween(habitId, today.minusDays(366).toEpochDay(), today.toEpochDay())
            .groupingBy { it.epochDay }.eachCount()
        return HabitSchedule.activeStreak(h, today, counts, skip = { s.onVacation(it.toEpochDay()) })
    }

    /** Best streak over the last [days] days; vacation days are skipped. */
    suspend fun bestStreak(habitId: Long, today: LocalDate, days: Long = 3 * 366L): Int {
        val h = habits.get(habitId) ?: return 0
        return bestStreak(h, today, days)
    }

    /** Best streak for a loaded [h] (e.g. the detail screen's archived=false stats view). */
    suspend fun bestStreak(h: HabitEntity, today: LocalDate, days: Long = 3 * 366L): Int {
        val s = settingsNow()
        val from = today.minusDays(days)
        return HabitSchedule.bestStreak(h, from, today, unitsByDay(h, from, today), skip = { s.onVacation(it.toEpochDay()) })
    }

    /**
     * Days in [from]..[to] where at least one habit was scheduled and every scheduled habit was
     * done. Vacation days do not count. Uses the current (non-archived) habits.
     */
    suspend fun perfectDays(from: LocalDate, to: LocalDate): List<LocalDate> {
        val s = settingsNow()
        val hs = habits.active()
        val byDay = checkIns.between(from.toEpochDay(), to.toEpochDay()).groupBy { it.epochDay }
        val out = mutableListOf<LocalDate>()
        var day = from
        while (!day.isAfter(to)) {
            val epochDay = day.toEpochDay()
            val scheduled = hs.filter { (!it.bonus || s.rewardMode == RewardMode.ALL_DONE) && HabitSchedule.anchorOf(it) <= epochDay && isScheduled(it, day) }
            if (scheduled.isNotEmpty() && !s.onVacation(epochDay)) {
                val byHabit = byDay[epochDay].orEmpty().groupBy { it.habitId }
                if (scheduled.all { HabitProgress.isComplete(it, byHabit[it.id].orEmpty()) }) out += day
            }
            day = day.plusDays(1)
        }
        return out
    }

    suspend fun history(habitId: Long, fromDay: LocalDate, toDay: LocalDate): List<CheckInEntity> =
        checkIns.forHabitBetween(habitId, fromDay.toEpochDay(), toDay.toEpochDay())

    /**
     * Saves a habit; new habits go to the end of the list. When [expected] is given, the save
     * only lands if the stored row still equals it (in-tx check); otherwise returns -1.
     */
    suspend fun save(h: HabitEntity, expected: HabitEntity? = null): Long = tx.run {
        if (expected != null && habits.get(h.id) != expected) return@run -1L
        val toSave = if (h.id == 0L && h.sortOrder == 0) h.copy(sortOrder = habits.nextSortOrder()) else h
        val id = habits.upsert(toSave)
        bus.emit(ChangeKind.HABITS)
        if (h.id != 0L) h.id else id
    }

    /** Whether a check-in of [h] must carry a photo (habit mode, override or global default). */
    fun photoRequired(h: HabitEntity, s: Settings): Boolean =
        h.checkInMode == CheckInMode.PHOTO || HabitProgress.photoRequired(h, s)

    /** Hard mode: a habit that is due today and not done yet cannot be removed or made easier. */
    suspend fun hardModeBlocks(h: HabitEntity): Boolean {
        if (h.id == 0L || h.archived || !settingsNow().hardMode) return false
        val today = clock.today()
        // isDueOn, not isScheduled: a TIMES_PER_WEEK habit whose weekly quota is already met is not due today.
        if (!HabitSchedule.isDueOn(h, today, weekDoneBefore(listOf(h), today)[h.id] ?: 0)) return false
        val done = HabitProgress.doneUnits(h, checkIns.forDay(today.toEpochDay()).filter { it.habitId == h.id })
        return done < HabitProgress.required(h)
    }

    /** Hard mode and an edit of [old] into [new] that lowers what is owed today. */
    suspend fun hardModeBlocksEdit(old: HabitEntity, new: HabitEntity): Boolean {
        if (!hardModeBlocks(old)) return false
        val lowerTarget = old.targetQuantity?.let { q -> new.targetQuantity == null || new.targetQuantity < q } == true
        // Lowering a TIMES_PER_WEEK quota can meet the quota instantly (self-unlock), so it counts as making it easier.
        val lowerPerWeek = old.scheduleKind == com.earnd.app.data.entity.ScheduleKind.TIMES_PER_WEEK &&
            new.timesPerWeek < old.timesPerWeek
        // Making a habit a bonus one lowers what closes the day, so it counts as making it easier.
        return new.timesPerDay < old.timesPerDay || lowerTarget || lowerPerWeek || !isScheduled(new, clock.today()) || (!old.bonus && new.bonus)
    }

    /** The flow a check-in of [h] must go through; notification, alarm, lock screen and widget all use this. */
    enum class CheckInKind { TAP, PHOTO, FOCUS, AMOUNT }

    fun checkInKind(h: HabitEntity, s: Settings): CheckInKind = when {
        TimedHabit.isTimed(h) -> CheckInKind.FOCUS
        photoRequired(h, s) -> CheckInKind.PHOTO
        h.targetQuantity != null -> CheckInKind.AMOUNT
        else -> CheckInKind.TAP
    }

    suspend fun archive(habitId: Long) = tx.run {
        habits.archive(habitId)
        bus.emit(ChangeKind.HABITS)
    }

    suspend fun unarchive(habitId: Long) = tx.run {
        habits.unarchive(habitId)
        bus.emit(ChangeKind.HABITS)
    }

    /** Persists a manual order: [idsInOrder] gets sortOrder 0, 1, 2, ... */
    suspend fun reorder(idsInOrder: List<Long>) = tx.run {
        habits.reorder(idsInOrder)
        bus.emit(ChangeKind.HABITS)
    }

    /** Deletes the habit; its check-ins cascade. Earned minutes are kept. */
    suspend fun delete(habitId: Long) {
        // Photo files are deleted only after the tx commits: a rollback must not strand row-less files gone.
        val photos = tx.run {
            val h = habits.get(habitId) ?: return@run null
            val paths = checkIns.photoPathsOf(habitId)
            habits.delete(h)                 // FK cascade takes the rows (CheckInEntity.kt:11-14)
            bus.emit(ChangeKind.HABITS)
            paths
        } ?: return
        photos.forEach { runCatching { photoDeleter?.invoke(it) } }
    }

    internal companion object {
        /** Ledger source id for a day's "all done" lump sum; negative so it never matches a check-in. */
        // Clamped at -1: a pre-1970 clock must not produce a non-negative pseudo-id that could collide with a real check-in id.
        fun dayBonusSource(day: LocalDate): Long = (-(day.toEpochDay() + 1)).coerceAtMost(-1L)

        internal const val ANCHOR_PREFIX = "alldone.anchor."
        const val ANCHOR_KEEP_DAYS = 30L
    }
}
