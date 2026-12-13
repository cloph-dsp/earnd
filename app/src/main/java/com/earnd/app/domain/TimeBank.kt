package com.earnd.app.domain

import com.earnd.app.data.Settings
import com.earnd.app.data.SettingsRepository
import com.earnd.app.data.dao.LedgerDao
import com.earnd.app.data.dao.MeterUseDao
import com.earnd.app.data.dao.SessionDao
import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.MeterUseEntity
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.SessionReason
import com.earnd.app.data.entity.UnlockSessionEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.earnd.app.data.entity.ResetPeriod
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.combine
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * [resetsAt] is the next daily/weekly reset, null in rolling mode. In rolling mode [nextExpiryAt] and
 * [minutesExpiringNext] describe the soonest lapse of banked minutes.
 */
data class Balance(
    val minutes: Int,
    val periodKey: Long,
    val resetsAt: Long?,
    val nextExpiryAt: Long? = null,
    val minutesExpiringNext: Int = 0,
    /** Rolling mode: minutes still owed from undone check-ins or bank credit; new earnings pay it first. */
    val debt: Int = 0,
    /** Rolling mode: minutes the bank can still advance (borrow cap minus what is owed). */
    val credit: Int = 0,
    /** Rolling mode: minutes kept back from expiry, spent after everything else. */
    val reserve: Int = 0,
)

sealed interface SpendResult {
    data class Started(val session: UnlockSessionEntity) : SpendResult
    data class Refused(val reason: String) : SpendResult
}

/** Verdict of [TimeBank.flipCheck]: flipping to DAILY is refused while debt would survive it. */
sealed interface FlipResult {
    data object Ok : FlipResult
    data class RefusedResidualDebt(val residualMinutes: Int) : FlipResult
}

/** Refusal reasons returned in [SpendResult.Refused]. */
object RefuseReason {
    const val HARD_MODE = "hard_mode"
    const val NOT_ENOUGH = "not_enough_minutes"
    const val INVALID = "invalid_minutes"
    const val NOT_BEDTIME = "not_bedtime"
    const val GRACE_USED = "grace_used"
    /** Credit is unavailable until the day is started: borrowing in bed is the habit the gate exists to break. */
    const val WAKE_GATE = "wake_gate_pending"
    /** The all-done window has already closed: tapping the button again must not open a fresh one. */
    const val WINDOW_CLOSED = "window_closed"
    const val OTHER = "other"
}

/**
 * Earned-minutes ledger and unlock sessions. Each ledger entry is tagged with the period it
 * belongs to, so the balance is simply the sum of the current period; RESET entries close out
 * old periods for bookkeeping.
 */
class TimeBank(
    private val ledger: LedgerDao,
    private val sessions: SessionDao,
    private val settings: SettingsRepository,
    private val clock: Clock,
    private val bus: ChangeBus,
    private val tx: Transactor = MutexTransactor(),
    private val meterDao: MeterUseDao? = null,
) {
    init {
        settings.periodChangeListener = { old, new -> onPeriodChanged(old, new) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeBalance(): Flow<Balance> =
        combine(settings.settings, bus.events.map { }.onStart { emit(Unit) }) { s, _ -> s }
            .flatMapLatest { s ->
                if (s.resetPeriod == ResetPeriod.ROLLING) {
                    flow { while (true) { emit(Unit); delay(TICK_MS) } }.map { balance(clock.now()) }
                } else {
                    val now = clock.now()
                    val key = clampedKey(s, now)
                    // Re-read through balance() so a debt carried over from rolling stays visible.
                    ledger.observeSum(key).map { balance(now) }
                }
            }

    suspend fun balance(now: Long = clock.now()): Balance = tx.run {
        val s = settings.current()
        val key = clampedKey(s, now)
        if (s.resetPeriod == ResetPeriod.ROLLING) {
            sweep(now, s)
            val lots = lots(now)
            val next = ExpiryLedger.nextExpiry(lots, now)
            val owed = debt()
            return@run Balance(
                ExpiryLedger.balance(lots, now), key, null, next?.at, next?.minutes ?: 0, owed,
                credit = if (gatePending(s, now)) 0 else (s.borrowCapMin - owed).coerceAtLeast(0),
                reserve = bag(),
            )
        }
        Balance(ledger.sum(key), key, resetsAt(s, now), debt = debt())
    }

    /** The gate is due: no credit is offered before the user says the day has begun. */
    private fun gatePending(s: Settings, now: Long): Boolean {
        if (!s.wakeGate) return false
        val today = clock.localDate(now).toEpochDay()
        if (s.onVacation(today) || s.onOffDay(today)) return false
        return !WakeDay.started(s, clock, now)
    }

    private suspend fun debt(): Int = settings.rawGet(DEBT_KEY)?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    private suspend fun setDebt(minutes: Int) = settings.rawPut(DEBT_KEY, minutes.coerceAtLeast(0).toString())

    private suspend fun bag(): Int = ledger.reserveLots().sumOf { it.remaining }

    /**
     * Wasted minutes are not all lost: they become savings at 1 in [BAG_DIVISOR], held in lots that
     * never expire and spent after everything else. Two things keep the purse earned rather than free:
     * it never exceeds [Settings.reserveMax], and never more than a third of the last week's earnings;
     * and each day it loses ceil(bag / daysLeftInWeek), reaching zero on the last day of the user's
     * week ([Settings.weekStartsOn]). So it takes a week of real earning plus real waste to fill, and
     * it cannot become a standing balance.
     */
    private suspend fun sweep(now: Long, s: Settings) {
        if (s.resetPeriod != ResetPeriod.ROLLING) return
        drainBag(now, s.weekStartsOn)
        // One read of the week's net earnings for both the expiry fill and the trim.
        val cap = bagCapacity(s, now)
        sweepExpired(now, cap)
        trimBag(cap)
    }

    private suspend fun bagCapacity(s: Settings, now: Long): Int {
        if (s.reserveMax <= 0) return 0
        val week = ledger.netEarnedSince(now - 7 * DAY)
        return minOf(s.reserveMax, (week / BAG_DIVISOR).coerceAtLeast(0))
    }

    private suspend fun sweepExpired(now: Long, cap: Int) {
        // A watermark, not a rewrite: an expired lot keeps its remaining minutes, which an undo of its
        // own source still has to take back. Each expiry therefore counts for the purse exactly once.
        val after = settings.rawGet(BAG_SWEPT_KEY)?.toLongOrNull() ?: 0
        // A watermark from the future (clock back / restore): expiredBetween is empty while
        // now < after (LedgerDao.kt:35-37), so lots expiring in that window are permanently
        // skipped, not deferred — never re-counted, the purse just loses that credit; never
        // reset it, or re-forwarding re-sweeps lots already counted.
        val expired = ledger.expiredBetween(after, now)
        if (expired.isEmpty()) return
        settings.rawPut(BAG_SWEPT_KEY, now.toString())
        val wasted = expired.sumOf { it.remaining }
        val carry = (settings.rawGet(BAG_CARRY_KEY)?.toIntOrNull() ?: 0) + wasted
        settings.rawPut(BAG_CARRY_KEY, (carry % BAG_DIVISOR).toString())
        val add = minOf(carry / BAG_DIVISOR, cap - bag())
        if (add > 0) {
            ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESERVE, minutes = add,
                periodKey = 0, remaining = add))
            bus.emit(ChangeKind.BALANCE)
        }
    }

    /** A day's share of the week's savings is gone: ceil(bag / days left), so the last day empties it. */
    private suspend fun drainBag(now: Long, weekStartsOn: DayOfWeek) {
        val today = clock.localDate(now).toEpochDay()
        val stored = settings.rawGet(BAG_DAY_KEY)?.toLongOrNull()
        if (stored != null && today <= stored) return // exile/oscillation: never re-drain, never move the key backward
        settings.rawPut(BAG_DAY_KEY, today.toString())
        var current = bag()
        if (current <= 0) return
        // F4: an unopened stretch drains for every missed day, each at that day's days-left,
        // so a bag never survives its week's last day just because nobody looked that day.
        // shortcut: drain cap 366 days, raise if a bag ever legitimately spans longer.
        val from = if (stored == null) today else maxOf(stored + 1, today - 365)
        for (day in from..today) {
            if (current <= 0) break
            val daysLeft = Periods.daysLeftInWeek(LocalDate.ofEpochDay(day), weekStartsOn)
            current -= (current + daysLeft - 1) / daysLeft
        }
        trimBag(current)
    }

    private suspend fun trimBag(target: Int) {
        var over = bag() - target
        if (over <= 0) return
        for (row in ledger.reserveLots().sortedBy { it.at }) {
            if (over <= 0) break
            val take = minOf(over, row.remaining)
            ledger.setRemaining(row.id, row.remaining - take)
            over -= take
        }
        bus.emit(ChangeKind.BALANCE)
    }

    private suspend fun lots(now: Long): List<Lot> =
        ledger.unexpiredLots(now).map { it.toLot() } +
            // The reserve is always the last thing spent, whatever was earned after it.
            ledger.reserveLots().map { it.toLot().copy(at = Long.MAX_VALUE) }

    private fun LedgerEntryEntity.toLot() = Lot(id, at, expiresAt ?: Long.MAX_VALUE, remaining, sourceKind, sourceId)

    private suspend fun applyChanges(c: LotChanges) = c.remaining.forEach { (id, r) -> ledger.setRemaining(id, r) }

    suspend fun earn(minutes: Int, kind: LedgerKind, sourceKind: OwnerKind?, sourceId: Long?): Long = tx.run {
        val now = clock.now()
        val s = settings.current()
        val rolling = s.resetPeriod == ResetPeriod.ROLLING && minutes > 0
        // Earnings first pay down a debt left by undoing minutes that were already spent.
        val owed = if (rolling) debt() else 0
        val toDebt = minOf(owed, minutes)
        if (toDebt > 0) setDebt(owed - toDebt)
        val id = ledger.insert(
            LedgerEntryEntity(at = now, kind = kind, minutes = minutes, sourceKind = sourceKind,
                sourceId = sourceId, periodKey = clampedKey(s, now),
                expiresAt = if (rolling) now + s.rollingExpiryHours * HOUR else null,
                remaining = if (rolling) minutes - toDebt else 0),
        )
        bus.emit(ChangeKind.BALANCE)
        id
    }

    /**
     * Undoes what a check-in or task earned. Only entries in the current period are reversed;
     * minutes from a period that already reset are gone anyway.
     */
    suspend fun reverse(sourceKind: OwnerKind, sourceId: Long): Int = tx.run {
        val now = clock.now()
        val s = settings.current()
        val key = clampedKey(s, now)
        // F2: sources from before the last mode flip were settled at that flip (carried or
        // zeroed then); retracting them now would steal current-mode minutes or claw settled
        // ones. The lump retracts through this same path, so it is gated identically.
        val flipAt = settings.rawGet(LAST_FLIP_KEY)?.toLongOrNull() ?: 0L
        if (s.resetPeriod == ResetPeriod.ROLLING) {
            sweep(now, s)
            val entries = ledger.forSource(sourceKind, sourceId).filter { flipAt == 0L || it.at >= flipAt }
            val net = rollingNet(entries)
            if (net <= 0) return@run 0
            val sourceLots = entries.filter { it.expiresAt != null }.map { it.toLot() }
            val all = (lots(now) + sourceLots).distinctBy { it.id }
            val undone = ExpiryLedger.undo(all, now, sourceKind, sourceId, net)
            applyChanges(undone)
            if (undone.uncovered > 0) setDebt(debt() + undone.uncovered)
            ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.UNDO, minutes = -net,
                sourceKind = sourceKind, sourceId = sourceId, periodKey = key))
            // Undoing an already-swept (expired) earn claws back its bag share now, not at the
            // next sweep's cap trim: the sweep credited before this undo, and the cap alone
            // leaves the phantom third in place whenever other earnings keep the cap up.
            // F5: whatever the undo itself already drained from the reserve lots is not clawed
            // a second time here.
            val expiredMine = sourceLots.filter { it.expiresAt <= now }.sumOf { it.remaining }
            val trim = (expiredMine / BAG_DIVISOR - undone.reserveTaken).coerceAtLeast(0)
            if (trim > 0) trimBag((bag() - minOf(bag(), trim)).coerceAtLeast(0))
            bus.emit(ChangeKind.BALANCE)
            // Minutes already spent cannot be un-spent: they come back as debt, and the caller says so.
            return@run undone.uncovered
        }
        val net = ledger.forSource(sourceKind, sourceId)
            .filter { it.periodKey == key && (flipAt == 0L || it.at >= flipAt) }.sumOf { it.minutes }
        if (net == 0) return@run 0
        ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.UNDO, minutes = -net,
            sourceKind = sourceKind, sourceId = sourceId, periodKey = key))
        bus.emit(ChangeKind.BALANCE)
        0
    }

    /** Net minutes credited to a source in the current period. */
    suspend fun netFor(sourceKind: OwnerKind, sourceId: Long, now: Long = clock.now()): Int = tx.run {
        val s = settings.current()
        val entries = ledger.forSource(sourceKind, sourceId)
        if (s.resetPeriod == ResetPeriod.ROLLING) return@run rollingNet(entries).coerceAtLeast(0)
        val key = clampedKey(s, now)
        entries.filter { it.periodKey == key }.sumOf { it.minutes }
    }

    /** All-period net credited to a task: a task pays its reward once, ever, not once per period. */
    suspend fun netAllForTask(taskId: Long): Int = tx.run { ledger.netTaskAll(OwnerKind.TASK, taskId).coerceAtLeast(0) }

    /** [netAllForTask] for many tasks in one aggregate read, floored per task like the single read. */
    suspend fun netAllForTasks(ids: List<Long>): Map<Long, Int> {
        if (ids.isEmpty()) return emptyMap()
        return tx.run { ledger.netAllForTasks(ids).associate { it.id to it.net.coerceAtLeast(0) } }
    }

    /** Rolling mode: earned minutes of a source minus what was undone; entries from older modes don't count. */
    private fun rollingNet(entries: List<LedgerEntryEntity>): Int =
        entries.filter { it.expiresAt != null || it.kind == LedgerKind.UNDO }.sumOf { it.minutes }

    /**
     * Spends saved minutes on an unlock session. Refused in hard mode or without enough balance.
     * A request longer than the unlock cap is shortened to the cap; the rest stays in the balance.
     */
    suspend fun spend(requested: Int): SpendResult = tx.run {
        val s = settings.current()
        if (s.hardMode) return@run SpendResult.Refused(RefuseReason.HARD_MODE)
        val minutes = UnlockCap.clamp(requested, s.unlockCapMin)
        if (minutes <= 0) return@run SpendResult.Refused(RefuseReason.INVALID)
        val now = clock.now()
        val key = clampedKey(s, now)
        // F6: refuse before ending a running pass (mirrors open()): a tap that cannot go
        // through destroys nothing. Its refund is sized against the pre-end balance, so a
        // spend only the refund could cover is refused conservatively.
        if (s.resetPeriod == ResetPeriod.ROLLING) {
            sweep(now, s)
            val plan = ExpiryLedger.spend(lots(now), now, minutes) ?: return@run SpendResult.Refused(RefuseReason.NOT_ENOUGH)
            endSessionLocked(now)
            applyChanges(plan)
            // F3: expiresAt on a SPEND row remembers the last lot touched, for refunds.
            ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.SPEND, minutes = -minutes, periodKey = key,
                expiresAt = plan.lastExpiresAt?.takeIf { it != Long.MAX_VALUE }))
        } else {
            if (ledger.sum(key) < minutes) return@run SpendResult.Refused(RefuseReason.NOT_ENOUGH)
            endSessionLocked(now)
            ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.SPEND, minutes = -minutes, periodKey = key))
        }
        bus.emit(ChangeKind.BALANCE)
        startSessionLocked(minutes, SessionReason.SPEND, now = now)
    }

    /**
     * Opens a session, paying with saved minutes first and bank credit for the shortfall. Credit is
     * rolling-mode only, capped at `borrowCapMin` total, and repaid before anything is banked again.
     * A request longer than the cap (or than the minutes plus credit available) starts a shorter session.
     */
    suspend fun open(requested: Int): SpendResult = tx.run {
        val now = clock.now()
        val s = settings.current()
        if (s.hardMode) return@run SpendResult.Refused(RefuseReason.HARD_MODE)
        val capped = UnlockCap.clamp(requested, s.unlockCapMin)
        if (capped <= 0) return@run SpendResult.Refused(RefuseReason.INVALID)
        val key = clampedKey(s, now)
        val rolling = s.resetPeriod == ResetPeriod.ROLLING
        if (rolling) sweep(now, s)
        val gatePending = gatePending(s, now)
        var banked = (if (rolling) ExpiryLedger.balance(lots(now), now) else ledger.sum(key)).coerceAtLeast(0)
        var borrowable = if (rolling && !gatePending) (s.borrowCapMin - debt()).coerceAtLeast(0) else 0
        // Refuse before ending a running pass: nothing is destroyed when the tap cannot go through.
        if (banked + borrowable <= 0) return@run SpendResult.Refused(
            if (gatePending) RefuseReason.WAKE_GATE else RefuseReason.NOT_ENOUGH,
        )
        // A running pass returns its unused minutes before the next one is sized; that only adds funds.
        endSessionLocked(now)
        banked = (if (rolling) ExpiryLedger.balance(lots(now), now) else ledger.sum(key)).coerceAtLeast(0)
        borrowable = if (rolling && !gatePending) (s.borrowCapMin - debt()).coerceAtLeast(0) else 0
        val minutes = minOf(capped, banked + borrowable)
        val fromBank = minOf(banked, minutes)
        if (fromBank > 0) {
            if (rolling) {
                val plan = ExpiryLedger.spend(lots(now), now, fromBank) ?: return@run SpendResult.Refused(RefuseReason.NOT_ENOUGH)
                applyChanges(plan)
                // F3: expiresAt on a SPEND row remembers the last lot touched, for refunds.
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.SPEND, minutes = -fromBank,
                    periodKey = key, expiresAt = plan.lastExpiresAt?.takeIf { it != Long.MAX_VALUE }))
            } else {
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.SPEND, minutes = -fromBank, periodKey = key))
            }
        }
        val borrowed = minutes - fromBank
        if (borrowed > 0) {
            setDebt(debt() + borrowed)
            // A liability row, so history shows where the minutes came from; rolling balance ignores it.
            ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.BORROW, minutes = -borrowed, periodKey = key))
        }
        bus.emit(ChangeKind.BALANCE)
        startSessionLocked(minutes, SessionReason.SPEND, borrowed, now = now)
    }

    /**
     * Debits up to [minutes] whole minutes for metered foreground use, FIFO like a spend. Takes what is there when the
     * balance is smaller (the shortfall is forgiven). Returns the minutes actually debited. Does not start a session.
     * The meter record ([meterKey]/[meterRawMs]) and the meter carry ([meterCarry]) commit in this same transaction;
     * [meterRawMs] is scaled by taken/[minutes] in the recorded row.
     */
    suspend fun debitMetered(minutes: Int, meterKey: String? = null, meterRawMs: Long = 0, meterCarry: Long? = null): Int = tx.run {
        val now = clock.now()
        val s = settings.current()
        val key = clampedKey(s, now)
        val rolling = s.resetPeriod == ResetPeriod.ROLLING
        val l = if (rolling) lots(now) else emptyList()
        val taken = if (rolling) minOf(minutes, ExpiryLedger.balance(l, now).coerceAtLeast(0))
            else minOf(minutes, ledger.sum(key).coerceAtLeast(0))
        if (meterCarry != null) settings.rawPut("meter.carry", meterCarry.toString()) // same-db DAO write joins the tx
        if (taken <= 0) return@run 0 // carry still persisted: preserves today's zero-balance persistence
        if (rolling) applyChanges(ExpiryLedger.spend(l, now, taken)!!)
        ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.METER, minutes = -taken, periodKey = key))
        // D10: scale raw by taken/minutes so forgiven minutes are not recorded as metered time.
        val recordedRaw = if (minutes > 0) meterRawMs * taken / minutes else meterRawMs
        if (meterKey != null) meterDao?.insert(MeterUseEntity(at = now, appKey = meterKey, minutes = taken, rawMs = recordedRaw))
        bus.emit(ChangeKind.BALANCE)
        taken
    }

    private suspend fun startSessionLocked(minutes: Int, reason: String, borrowed: Int = 0,
                                           now: Long = clock.now(), plannedEndAt: Long? = null): SpendResult {
        if (minutes <= 0) return SpendResult.Refused(RefuseReason.INVALID)
        endSessionLocked(now)
        val s = UnlockSessionEntity(startedAt = now, plannedEndAt = plannedEndAt ?: now + minutes * MINUTE,
            reason = reason, borrowedMinutes = borrowed.coerceIn(0, minutes))
        val saved = s.copy(id = sessions.insert(s))
        bus.emit(ChangeKind.SESSION)
        return SpendResult.Started(saved)
    }

    /**
     * Starts the "all done" unlock over what is left of its window: [since] is the instant the day was
     * completed, so the session ends at `min(dayEnd, since + cap)`, never `now + cap`. Refused once the
     * window has closed, so a later tap cannot reopen a fresh cap.
     */
    suspend fun startAllDoneUnlock(since: Long?): SpendResult = tx.run {
        val start = since ?: return@run SpendResult.Refused(RefuseReason.WINDOW_CLOSED)
        val now = clock.now()
        val cap = AllDoneWindow.capFor(settings.current())
        val end = clock.startOfDay(clock.localDate(now).plusDays(1))
        if (!AllDoneWindow.open(start, now, cap, end)) return@run SpendResult.Refused(RefuseReason.WINDOW_CLOSED)
        val windowEnd = minOf(end, start + cap * MINUTE)
        val minutes = ((windowEnd - now + MINUTE - 1) / MINUTE).toInt() // validation/bounds only
        startSessionLocked(minutes, SessionReason.ALL_DONE, now = now, plannedEndAt = windowEnd)
    }

    /** One short grace unlock per bedtime night. */
    suspend fun startBedtimeGrace(): SpendResult = tx.run {
        val s = settings.current()
        val now = clock.now()
        val windowStart = bedtimeWindow(s)?.startOf(now, clock.zone())
            ?: return@run SpendResult.Refused(RefuseReason.NOT_BEDTIME)
        val last = sessions.lastWithReason(SessionReason.BEDTIME_GRACE)
        if (last != null && last.startedAt >= windowStart) return@run SpendResult.Refused(RefuseReason.GRACE_USED)
        startSessionLocked(s.bedtimeGraceMin, SessionReason.BEDTIME_GRACE, now = now)
    }

    /** Ends the running session; refunds unused whole minutes of a spent session in the same period. */
    suspend fun endSession(now: Long = clock.now()): Unit = tx.run { endSessionLocked(now) }

    private suspend fun endSessionLocked(now: Long) {
        // F7: close every active, not just the newest — an orphaned second session (crash or
        // cancel boundary, crafted restore) would otherwise stay open and never refund.
        for (active in sessions.activeSessions()) {
        val endedAt = minOf(now, active.plannedEndAt)
        sessions.update(active.copy(endedAt = endedAt))
        if (active.reason == SessionReason.SPEND && now < active.plannedEndAt) {
            val s = settings.current()
            // A started pass costs at least one minute, so a quick mis-tap is not a free unlock; the rest
            // of the planned minutes still comes back.
            val used = maxOf(1, ((now - active.startedAt) / MINUTE).toInt())
            val unused = ((active.plannedEndAt - active.startedAt) / MINUTE).toInt() - used
            // Credit is repaid first: it never expires, while a lot refund still would.
            val toDebt = minOf(unused, active.borrowedMinutes)
            if (toDebt > 0) {
                setDebt(debt() - toDebt)
                bus.emit(ChangeKind.BALANCE)
            }
            val back = unused - toDebt
            if (back > 0 && s.resetPeriod == ResetPeriod.ROLLING) {
                // Back into the lot the spend drew from; a fresh lot when the spend itself was made outside
                // rolling (no lot to return to). Gone if that lot has expired in the meantime.
                val spentExpiry = ledger.lastSpend()?.expiresAt
                val exp = if (spentExpiry == null) now + s.rollingExpiryHours * HOUR
                else ExpiryLedger.refundExpiry(spentExpiry, now)
                if (exp != null) {
                    ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.ADJUST, minutes = back,
                        periodKey = clampedKey(s, now), expiresAt = exp, remaining = back))
                    bus.emit(ChangeKind.BALANCE)
                }
            } else if (back > 0 && clampedKey(s, active.startedAt) == clampedKey(s, now)
                && periodKey(s, now) <= periodKey(s, active.startedAt)) {
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.ADJUST, minutes = back,
                    periodKey = clampedKey(s, now)))
                bus.emit(ChangeKind.BALANCE)
            }
        }
        }
        bus.emit(ChangeKind.SESSION)
    }

    fun observeActiveSession(): Flow<UnlockSessionEntity?> = sessions.observeActive()

    /** Running session at [now], closing it out if it has already expired. */
    suspend fun activeSession(now: Long = clock.now()): UnlockSessionEntity? {
        val a = sessions.active() ?: return null
        if (a.plannedEndAt > now) return a
        return tx.run {
            val cur = sessions.active()
            when {
                cur == null -> null
                cur.plannedEndAt > now -> cur
                else -> {
                    sessions.update(cur.copy(endedAt = cur.plannedEndAt))
                    bus.emit(ChangeKind.SESSION)
                    null
                }
            }
        }
    }

    /** When the period has rolled, writes a RESET entry zeroing the previous period. */
    suspend fun resetIfPeriodRolled(now: Long = clock.now()): Unit = tx.run {
        val cur = settings.current()
        if (cur.resetPeriod == ResetPeriod.ROLLING) return@run
        val key = periodKey(cur, now)
        val last = settings.rawGet(LAST_PERIOD_KEY)?.toLongOrNull()
        if (last == key) {
            // Refresh the clamp floor an equal-key switch may not have planted; never on the last>key path.
            if (settings.rawGet(CLAMP_PERIOD_KEY) != key.toString()) settings.rawPut(CLAMP_PERIOD_KEY, key.toString())
            return@run
        }
        if (last != null && last > key) return@run // clock moved backward: never overwrite a newer key, or a later forward jump re-rolls this period
        if (last != null && last < key) {
            val leftover = ledger.sum(last)
            if (leftover != 0) {
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESET, minutes = -leftover, periodKey = last))
            }
        }
        settings.rawPut(LAST_PERIOD_KEY, key.toString())
        settings.rawPut(CLAMP_PERIOD_KEY, key.toString())
        bus.emit(ChangeKind.BALANCE)
    }

    /** Collects up to [carry] against debt, sparing a running pass's own borrowed share (it
     *  repays itself at [endSessionLocked], `:423-427`); returns the collected amount for the
     *  caller to subtract from carry. The repay row is recorded only entering rolling: keyed
     *  to the new period in DAILY it would be summed back by `ledger.sum(newKey)`. */
    private suspend fun collectDebt(carry: Int, newKey: Long, now: Long, recordRepay: Boolean): Int {
        val owed = debt(); if (owed <= 0) return 0
        val running = sessions.active()?.takeIf { it.reason == SessionReason.SPEND && now < it.plannedEndAt }
        val pending = running?.borrowedMinutes ?: 0
        // A negative carry is possible (an undo of minutes already spent); it must not grow the debt.
        val pay = minOf(carry.coerceAtLeast(0), (owed - pending).coerceAtLeast(0))
        if (pay > 0) {
            setDebt(owed - pay)
            if (recordRepay) ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.BORROW, minutes = pay, periodKey = newKey))
        }
        return pay
    }

    /**
     * F1(a): would flipping to [target] strand debt that [collectDebt] at the flip cannot cover
     * from the carried balance? Refusal is DAILY-only: from ROLLING the post-collect residual,
     * from WEEKLY the full raw debt (the WEEKLY->DAILY path in [onPeriodChanged] collects
     * nothing, so any raw debt there would go dormant uncollected); other targets keep today's
     * collect-and-carry. From ROLLING this mirrors [collectDebt]'s arithmetic without writing:
     * the carried live balance, the running pass's spared borrowed share included.
     * Interplay accepted: ROLLING->WEEKLY (queued weakening) applies via applyDue->
     * [onPeriodChanged] collect, with residual dormancy in WEEKLY accepted at that step; the
     * refusal fires at the WEEKLY->DAILY step.
     * SettingsScreen asks before committing the new settings, because by the time
     * [onPeriodChanged] runs the settings row has already flipped and cannot be refused.
     * shortcut: check and commit are separate calls; a debt landing in between (a concurrent
     * earn/undo) slips through and goes dormant exactly as before.
     */
    suspend fun flipCheck(target: ResetPeriod, now: Long = clock.now()): FlipResult = tx.run {
        val s = settings.current()
        if (target != ResetPeriod.DAILY) return@run FlipResult.Ok
        if (s.resetPeriod == ResetPeriod.DAILY) return@run FlipResult.Ok
        val owed = debt()
        if (owed <= 0) return@run FlipResult.Ok
        if (s.resetPeriod == ResetPeriod.WEEKLY) return@run FlipResult.RefusedResidualDebt(owed)
        val running = sessions.active()?.takeIf { it.reason == SessionReason.SPEND && now < it.plannedEndAt }
        val pending = running?.borrowedMinutes ?: 0
        val collectable = minOf(ExpiryLedger.balance(lots(now), now).coerceAtLeast(0), (owed - pending).coerceAtLeast(0))
        val residual = (owed - pending).coerceAtLeast(0) - collectable
        if (residual > 0) FlipResult.RefusedResidualDebt(residual) else FlipResult.Ok
    }

    /**
     * The reset period or week start changed. Period keys of the two settings overlap (a weekly
     * key is the daily key of its first day), so the old period is closed with a RESET entry and
     * its balance carried into the new period with an ADJUST entry, after clearing anything the
     * new key already summed. The balance is unchanged; the next reset follows the new setting.
     */
    suspend fun onPeriodChanged(old: Settings, new: Settings, now: Long = clock.now()): Unit = tx.run {
        val oldKey = periodKey(old, now)
        val newKey = periodKey(new, now)
        val oldRolling = old.resetPeriod == ResetPeriod.ROLLING
        val newRolling = new.resetPeriod == ResetPeriod.ROLLING
        if (oldRolling || newRolling) {
            // Moving to or from rolling: carry the live balance across as one entry in the new mode.
            val live = if (oldRolling) lots(now) else emptyList()
            val carried = if (oldRolling) ExpiryLedger.balance(live, now) else ledger.sum(oldKey)
            var carry = carried
            // Debt is collected from carry at either switch. A residual entering DAILY is refused
            // before the settings commit (flipCheck, F1a); one arriving any other way (restore,
            // direct write) still goes dormant here, paid when rolling returns.
            if (newRolling) carry -= collectDebt(carry, newKey, now, recordRepay = true)
            else if (oldRolling) carry -= collectDebt(carry, newKey, now, recordRepay = false)
            if (oldRolling) live.forEach { ledger.setRemaining(it.id, 0) }
            else if (carried != 0) ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESET, minutes = -carried, periodKey = oldKey))
            if (!newRolling) {
                val stale = ledger.sum(newKey)
                if (stale != 0) ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESET, minutes = -stale, periodKey = newKey))
            }
            if (carry > 0) {
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.ADJUST, minutes = carry, periodKey = newKey,
                    sourceId = PERIOD_CARRY_SOURCE_ID,
                    expiresAt = if (newRolling) now + new.rollingExpiryHours * HOUR else null,
                    remaining = if (newRolling) carry else 0))
            }
        } else if (oldKey != newKey) {
            val carry = ledger.sum(oldKey)
            if (carry != 0) {
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESET, minutes = -carry, periodKey = oldKey))
            }
            val stale = ledger.sum(newKey)
            if (stale != 0) {
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESET, minutes = -stale, periodKey = newKey))
            }
            if (carry != 0) {
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.ADJUST, minutes = carry, periodKey = newKey,
                    sourceId = PERIOD_CARRY_SOURCE_ID))
            }
        }
        settings.rawPut(LAST_PERIOD_KEY, newKey.toString())
        if (oldKey != newKey) settings.rawPut(CLAMP_PERIOD_KEY, newKey.toString())
        // F2: every mode flip stamps the attribution boundary that reverse() gates on.
        if (old.resetPeriod != new.resetPeriod) settings.rawPut(LAST_FLIP_KEY, now.toString())
        bus.emit(ChangeKind.BALANCE)
        bus.emit(ChangeKind.SETTINGS)
    }

    /** Next balance reset under the current settings. */
    suspend fun nextResetAt(now: Long = clock.now()): Long? = resetsAt(settings.current(), now)

    fun periodKey(s: Settings, now: Long): Long =
        Periods.start(clock.localDate(now), s.resetPeriod, s.weekStartsOn).toEpochDay()

    /** Period key for money movement: never below the clamp floor, so earnings made during a
     *  westward-TZ exile land in the live period instead of a stranded past key. The floor is
     *  planted by period rolls and key-changing switches only — an equal-key mode switch must
     *  not plant it, or a rewound earn resurrects a closed period's minutes into the live sum.
     *  Consequence, accepted: an equal-key switch plants no floor, so a backward exile before
     *  the first roll at the new key can still key earns raw — a bounded window. A
     *  switch-during-exile lowering LAST/CLAMP is likewise pre-existing roll behavior in that
     *  code path, accepted. */
    private suspend fun clampedKey(s: Settings, now: Long): Long {
        val raw = periodKey(s, now)
        val floor = settings.rawGet(CLAMP_PERIOD_KEY)?.toLongOrNull() ?: return raw
        return maxOf(raw, floor)
    }

    private fun resetsAt(s: Settings, now: Long): Long? =
        if (s.resetPeriod == ResetPeriod.ROLLING) null else
        clock.startOfDay(Periods.nextStart(clock.localDate(now), s.resetPeriod, s.weekStartsOn))

    companion object {
        const val MINUTE = 60_000L
        const val HOUR = 3_600_000L
        private const val TICK_MS = 30_000L
        private const val LAST_PERIOD_KEY = "bank.lastPeriodKey"
        private const val CLAMP_PERIOD_KEY = "bank.clampPeriodKey"
        private const val DEBT_KEY = "bank.debt"
        private const val LAST_FLIP_KEY = "bank.lastFlipAtMillis"
        private const val BAG_CARRY_KEY = "bank.bagCarry"
        private const val BAG_DAY_KEY = "bank.bagDay"
        private const val BAG_SWEPT_KEY = "bank.bagSwept"
        private const val BAG_DIVISOR = 3
        /** Period-carry ADJUST tag so readers can exclude carry from used/spent. Forward-only:
         *  pre-sentinel carry rows have sourceId=null, indistinguishable from genuine refunds. */
        const val PERIOD_CARRY_SOURCE_ID: Long = -1L
        private const val DAY = 24 * HOUR

        fun bedtimeWindow(s: Settings): DailyWindow? =
            if (s.bedtimeEnabled) DailyWindow(s.bedtimeStartMin, s.bedtimeEndMin) else null
    }
}
