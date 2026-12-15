package com.earnd.app.domain

import com.earnd.app.alarms.DayStart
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
import java.time.LocalDate

/**
 * [resetsAt] is the next daily/weekly reset, null in rolling mode. [nextExpiryAt] and
 * [minutesExpiringNext] describe the soonest lapse of banked minutes: every lot dies at the sooner of
 * its own window ([Settings.rollingExpiryHours], the same in every reset mode) and the midnight after
 * it was earned. The reserve is never reported there; it is a safety net, not a balance, and it is
 * spent after every other lot.
 */
data class Balance(
    val minutes: Int,
    val periodKey: Long,
    val resetsAt: Long?,
    val nextExpiryAt: Long? = null,
    val minutesExpiringNext: Int = 0,
    /** Minutes still owed from undone check-ins or bank credit; new earnings pay it first. */
    val debt: Int = 0,
    /** Rolling mode: minutes the bank can still advance (borrow cap minus what is owed). */
    val credit: Int = 0,
    /** Minutes kept back from expiry, spent after everything else and gone seven days after kept. */
    val reserve: Int = 0,
    /** [minutes] minus the reserve while the reserve is locked (see [TimeBank.reserveLocked]). */
    val spendable: Int = minutes,
)

/**
 * What the next midnight's sweep will keep, computed with the sweep's own reads: [minutes] to add,
 * the purse's [headroom] and its [cap]. An estimate for the provenance page, which must only look:
 * nothing here writes.
 */
data class SalvagePreview(val minutes: Int, val headroom: Int, val cap: Int)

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
    /** The purse is locked: the reserve is kept from expiry but not spendable before the day begins. */
    const val RESERVE_LOCKED = "reserve_locked"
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

    // Unified 30 s ticker in every mode: balance() re-reads the clock each tick, so the
    // period key and lot expiries roll over midnight instead of freezing on the day collected.
    // Fed by bus events only, never by settings.settings: balance() advances the sweep watermark
    // with a rawPut into the setting table, and that invalidation would restart the ticker at once
    // (every balance() spawning the next: a write loop that pins the CPU). Settings updates emit
    // SETTINGS on the bus, and each tick re-reads settings.current() anyway.
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeBalance(): Flow<Balance> =
        bus.events.map { }.onStart { emit(Unit) }
            .flatMapLatest {
                flow { while (true) { emit(Unit); delay(TICK_MS) } }.map { balance(clock.now()) }
            }

    suspend fun balance(now: Long = clock.now()): Balance = tx.run {
        val s = settings.current()
        transitionIfNeeded(now, s)
        sweep(now, s)
        val key = clampedKey(s, now)
        val l = lots(now)
        val next = ExpiryLedger.nextExpiry(l, now)
        val owed = debt()
        val rolling = s.resetPeriod == ResetPeriod.ROLLING
        val minutes = ExpiryLedger.balance(l, now)
        val reserve = bag(now)
        Balance(
            minutes, key, resetsAt(s, now), next?.at, next?.minutes ?: 0, owed,
            credit = if (rolling && !gatePending(s, now)) (s.borrowCapMin - owed).coerceAtLeast(0) else 0,
            reserve = reserve,
            spendable = (minutes - if (reserveLocked(s, now)) reserve else 0).coerceAtLeast(0),
        )
    }

    /**
     * Minutes actually spendable at [now]: everything but a locked reserve. Saved minutes stay
     * visible in [Balance.minutes] while the day has not begun (see [reserveLocked]), exactly like
     * credit is withheld.
     */
    suspend fun spendableMinutes(now: Long = clock.now()): Int = balance(now).spendable

    /**
     * What the sweep at the next midnight will keep, from the same reads [sweepExpired] uses: the
     * salvageable lots that die by then, the carry an earlier capped sweep could not place, and the
     * purse's headroom under [bagCapacity]. Read-only: the page that shows it must never move money.
     * Estimated: the cap's 7-day window is read at midnight, not at [now]. One transaction, so the
     * lots cannot shift under a concurrent sweep between the reads.
     */
    suspend fun salvagePreview(now: Long = clock.now()): SalvagePreview = tx.run {
        val s = settings.current()
        val midnight = midnightAfter(now)
        val cap = bagCapacity(s, midnight)
        val headroom = (cap - ledger.reserveLots(midnight).sumOf { it.remaining }).coerceAtLeast(0)
        val after = settings.rawGet(BAG_SWEPT_KEY)?.toLongOrNull() ?: 0
        val wasted = if (midnight <= after) 0 else
            ledger.expiredBetween(after, midnight).map { it.toLot() }.filter { isSalvageable(it) }.sumOf { it.remaining }
        val carry = (settings.rawGet(BAG_CARRY_KEY)?.toIntOrNull() ?: 0) + wasted
        SalvagePreview(minOf(carry / BAG_DIVISOR, headroom), headroom, cap)
    }

    /** The gate is due: no credit is offered before the user says the day has begun. */
    private fun gatePending(s: Settings, now: Long): Boolean {
        if (!s.wakeGate) return false
        val today = clock.localDate(now).toEpochDay()
        if (s.onVacation(today) || s.onOffDay(today)) return false
        return !WakeDay.started(s, clock, now)
    }

    /**
     * The purse is locked until the day has begun: the user said so, earned something today, or
     * reached the configured day-start time (weekend shift included). Vacation and off days leave it
     * spendable. Unlike [gatePending] this holds whatever the wake gate is set to — saved minutes are
     * not a way to spend the morning in bed.
     */
    private suspend fun reserveLocked(s: Settings, now: Long): Boolean {
        val today = clock.localDate(now)
        if (s.onVacation(today.toEpochDay()) || s.onOffDay(today.toEpochDay())) return false
        if (WakeDay.started(s, clock, now)) return false
        if (earnedToday(now) > 0) return false
        return clock.minuteOfDay(now) < s.dayStartWeekdayMin + DayStart.shiftMin(s, today)
    }

    /** Minutes earned since the wake day began (04:00): proof the day has begun, whatever the clock says. */
    private suspend fun earnedToday(now: Long): Int =
        ledger.netEarnedSince(WakeDay.startOfWakeDay(clock, now))

    private suspend fun debt(): Int = settings.rawGet(DEBT_KEY)?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    private suspend fun setDebt(minutes: Int) = settings.rawPut(DEBT_KEY, minutes.coerceAtLeast(0).toString())

    private suspend fun bag(now: Long): Int = ledger.reserveLots(now).sumOf { it.remaining }

    /**
     * Wasted minutes are not all lost: they become savings at 1 in [BAG_DIVISOR], held in lots that
     * live [RESERVE_LIFE] from the moment they are kept and are spent after everything else. Two
     * things keep the purse earned rather than free: it never exceeds [Settings.reserveMax], and
     * never more than a fifth of the last week's earnings. It applies to every reset mode: a base lot
     * dies at the sooner of its [Settings.rollingExpiryHours] window and its day's midnight, whichever
     * mode the bank resets on.
     */
    private suspend fun sweep(now: Long, s: Settings) {
        val cap = bagCapacity(s, now)
        sweepExpired(now, cap, s)
        trimBag(cap, now)
    }

    private suspend fun bagCapacity(s: Settings, now: Long): Int {
        if (s.reserveMax <= 0) return 0
        val week = ledger.netEarnedSince(now - 7 * DAY)
        return minOf(s.reserveMax, (week / BAG_DIVISOR).coerceAtLeast(0))
    }

    /**
     * A lot whose minutes feed the reserve: work that went unused. Premium mints (a comeback, the
     * day's lump, an overflow) never do — they are a bonus on top of the day, not work that expired —
     * and they mint as their own kind so this can tell them apart. The stamp cannot: a base lot earned
     * in daylight under a short [Settings.rollingExpiryHours] dies at the same instant a premium one
     * does. ADJUST (a refund, a mode carry) never salvages either.
     */
    private fun isSalvageable(lot: Lot): Boolean =
        lot.kind == LedgerKind.EARN_HABIT || lot.kind == LedgerKind.EARN_TASK

    private suspend fun sweepExpired(now: Long, cap: Int, s: Settings) {
        // A watermark, not a rewrite: an expired lot keeps its remaining minutes, which an undo of its
        // own source still has to take back. Each expiry therefore counts for the purse exactly once.
        val after = settings.rawGet(BAG_SWEPT_KEY)?.toLongOrNull() ?: 0
        // A watermark from the future (clock back / restore): expiredBetween is empty while
        // now < after (LedgerDao.kt), so lots expiring in that window are permanently
        // skipped, not deferred — never re-counted, the purse just loses that credit; never
        // reset it, or re-forwarding re-sweeps lots already counted.
        if (now <= after) return
        val raw = ledger.expiredBetween(after, now)
        // Any expiry moves the watermark, even a premium mint that feeds nothing: the purse would
        // otherwise re-read those lots on every balance() and every preview, forever.
        if (raw.isEmpty()) return
        settings.rawPut(BAG_SWEPT_KEY, now.toString())
        val expired = raw.map { it.toLot() }.filter { isSalvageable(it) }
        // Nothing salvageable: the watermark is all this sweep writes.
        if (expired.isEmpty()) return
        keepExpired(expired, now, cap)
    }

    /**
     * The purse keeps a fifth of what died, under [cap], and the rest waits in the carry. One lot at
     * a time, in the order the ledger returned them (earliest expiry first), so every RESERVE row
     * names exactly the lot whose minutes it kept — an undo of one lot of a batch must not claim a
     * neighbour's fifth. Threading the remainder lot by lot keeps the batch total identical: the
     * fifths add up to the fifth of the sum, and when the cap binds mid-batch the lots after it add
     * nothing and their minutes stay in the carry, exactly as a single-pass split did.
     */
    private suspend fun keepExpired(expired: List<Lot>, now: Long, cap: Int) {
        var carry = settings.rawGet(BAG_CARRY_KEY)?.toIntOrNull() ?: 0
        var headroom = (cap - bag(now)).coerceAtLeast(0)
        for (lot in expired) {
            carry += lot.remaining
            val add = minOf(carry / BAG_DIVISOR, headroom)
            // Keep what the purse had no room for: rounding the remainder away here would drop minutes
            // the cap, not the arithmetic, refused - the next sweep with room pays them from this carry.
            carry -= add * BAG_DIVISOR
            headroom -= add
            if (add > 0) {
                // Tagged with the lot that paid for it: retractSalvage tells whose minutes the purse
                // kept, and the carry stays a bare counter, divided afresh at every sweep.
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESERVE, minutes = add,
                    periodKey = 0, expiresAt = now + RESERVE_LIFE, remaining = add, sourceId = lot.id))
                bus.emit(ChangeKind.BALANCE)
            }
        }
        settings.rawPut(BAG_CARRY_KEY, carry.toString())
    }

    private suspend fun trimBag(target: Int, now: Long) {
        var over = bag(now) - target
        if (over <= 0) return
        for (row in ledger.reserveLots(now).sortedBy { it.at }) {
            if (over <= 0) break
            val take = minOf(over, row.remaining)
            ledger.setRemaining(row.id, row.remaining - take)
            over -= take
        }
        bus.emit(ChangeKind.BALANCE)
    }

    private suspend fun lots(now: Long): List<Lot> =
        ledger.unexpiredLots(now).map { it.toLot() } + ledger.reserveLots(now).map { it.toLot() }

    private fun LedgerEntryEntity.toLot() =
        Lot(id, at, expiresAt ?: Long.MAX_VALUE, remaining, sourceKind, sourceId, kind)

    private suspend fun applyChanges(c: LotChanges) = c.remaining.forEach { (id, r) -> ledger.setRemaining(id, r) }

    /**
     * [earnedAt] dates a mint to the day it was earned (a backfilled one): the row carries that
     * instant, and its lot is born dead at [now] and salvaged on the spot through the sweep's own
     * arithmetic — so the fifth reaches the purse immediately and no live lot ever exists to spend.
     * Such minutes never pay down a debt: minutes that could never be spent must not clear a loan.
     */
    suspend fun earn(minutes: Int, kind: LedgerKind, sourceKind: OwnerKind?, sourceId: Long?,
                     premium: Boolean = false, earnedAt: Long? = null): Long = tx.run {
        val now = clock.now()
        val s = settings.current()
        transitionIfNeeded(now, s)
        // Settle everything that died up to now first, so the only expiry the sweep below can see is
        // this backdated lot's own — which keeps the RESERVE row tagged with it, exactly.
        if (earnedAt != null) sweep(now, s)
        // Earnings first pay down a debt left by undoing minutes that were already spent.
        val owed = if (earnedAt == null && s.resetPeriod == ResetPeriod.ROLLING && minutes > 0) debt() else 0
        val toDebt = if (minutes > 0) minOf(owed, minutes) else 0
        if (toDebt > 0) setDebt(owed - toDebt)
        val id = ledger.insert(
            LedgerEntryEntity(at = earnedAt ?: now, kind = kind, minutes = minutes, sourceKind = sourceKind,
                sourceId = sourceId, periodKey = clampedKey(s, now),
                expiresAt = if (earnedAt == null) stamp(now, s, premium) else now,
                remaining = minutes - toDebt),
        )
        if (earnedAt != null) {
            // Kept here rather than by the interval sweep: this lot dies exactly at [now], which no
            // `expiresAt > after` window can still contain once the watermark reached [now].
            if (kind == LedgerKind.EARN_HABIT || kind == LedgerKind.EARN_TASK) {
                keepExpired(listOf(Lot(id, earnedAt, now, minutes - toDebt, sourceKind, sourceId, kind)),
                    now, bagCapacity(s, now))
            }
            // Everything up to now is accounted for; a watermark from the future is never rewound.
            val swept = settings.rawGet(BAG_SWEPT_KEY)?.toLongOrNull() ?: 0
            if (swept < now) settings.rawPut(BAG_SWEPT_KEY, now.toString())
        }
        bus.emit(ChangeKind.BALANCE)
        id
    }

    /**
     * Undoes what a check-in or task earned. Only entries in the current period are reversed in a
     * period mode: minutes from a period that already reset are gone anyway. Whatever part was
     * already spent comes back as debt, in every mode.
     */
    suspend fun reverse(sourceKind: OwnerKind, sourceId: Long): Int = tx.run {
        val now = clock.now()
        val s = settings.current()
        transitionIfNeeded(now, s)
        sweep(now, s)
        val key = clampedKey(s, now)
        // F2: sources from before the last mode flip were settled at that flip (carried or
        // zeroed then); retracting them now would steal current-mode minutes or claw settled
        // ones. The lump retracts through this same path, so it is gated identically.
        val flipAt = settings.rawGet(LAST_FLIP_KEY)?.toLongOrNull() ?: 0L
        val entries = ledger.forSource(sourceKind, sourceId).filter { flipAt == 0L || it.at >= flipAt }
        val net = if (s.resetPeriod == ResetPeriod.ROLLING) rollingNet(entries)
            else entries.filter { it.periodKey == key }.sumOf { it.minutes }
        if (net <= 0) return@run 0
        val sourceLots = entries.filter { it.expiresAt != null }.map { it.toLot() }
        val all = (lots(now) + sourceLots).distinctBy { it.id }
        val undone = ExpiryLedger.undo(all, now, sourceKind, sourceId, net)
        applyChanges(undone)
        // The purse's share of an expired lot is money the user already holds: the sweep is a
        // watermark, not a transfer, so the dead lot still shows its whole `remaining` and the undo
        // above saw nothing spent. Take that share back by identity, and owe whatever part of it is
        // gone — spent, or trimmed by the cap. Without this a backfill could be salvaged, spent and
        // undone for free, forever, and the same hole existed for every genuine expiry.
        val retracted = retractSalvage(sourceLots, now, undone.reserveTaken)
        if (retracted.owed > 0) setDebt(debt() + retracted.owed)
        if (retracted.carried > 0) {
            // What the cap could not keep stayed in the carry, a bare minutes counter: this lot's
            // unclaimed share must be dropped from it or a later sweep with room would pay out
            // minutes this undo just took back. Bounded by the counter.
            val carry = settings.rawGet(BAG_CARRY_KEY)?.toIntOrNull() ?: 0
            if (carry > 0) settings.rawPut(BAG_CARRY_KEY, (carry - minOf(carry, retracted.carried)).toString())
        }
        if (undone.uncovered > 0) setDebt(debt() + undone.uncovered)
        ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.UNDO, minutes = -net,
            sourceKind = sourceKind, sourceId = sourceId, periodKey = key))
        // Undoing an already-swept (expired) earn claws back its bag share now, not at the
        // next sweep's cap trim: the sweep credited before this undo, and the cap alone
        // leaves the phantom fifth in place whenever other earnings keep the cap up.
        // F5: whatever the undo itself already drained from the reserve lots is not clawed
        // a second time here, and a premium earn never fed the purse to begin with.
        // The retraction above already handled every lot the purse can name; this formula is
        // left for rows minted before the tagging existed, whose fifth it can still place.
        val expiredMine = sourceLots.filter { it.expiresAt <= now && isSalvageable(it) }.sumOf { it.remaining }
        val trim = (expiredMine / BAG_DIVISOR - undone.reserveTaken - retracted.handled).coerceAtLeast(0)
        if (trim > 0) trimBag((bag(now) - minOf(bag(now), trim)).coerceAtLeast(0), now)
        bus.emit(ChangeKind.BALANCE)
        // Minutes already spent cannot be un-spent: they come back as debt, and the caller says so.
        retracted.owed + undone.uncovered
    }

    private data class Retraction(val owed: Int, val carried: Int, val handled: Int)

    /**
     * Takes back what the purse was given on the behalf of [sourceLots] (see [sweepExpired], which
     * keeps a fifth per lot and tags that lot on the row). Returns the minutes that are owed because
     * they are no longer in the purse, the minutes that stayed in the carry because the cap had no
     * room (the caller drops those from [BAG_CARRY_KEY]), and how many it accounted for in total.
     * Exact by construction: the purse's own rows say what was ever kept for each lot, so a capped
     * sweep that kept nothing owes nothing and one lot never claims another's fifth. [drained] is
     * what the undo itself already pulled back from the purse; that part is returned, not owed.
     */
    private suspend fun retractSalvage(sourceLots: List<Lot>, now: Long, drained: Int): Retraction {
        val candidates = sourceLots.filter { it.expiresAt <= now && isSalvageable(it) }
        if (candidates.isEmpty()) return Retraction(0, 0, 0)
        val bySource = ledger.reserveHistory().filter { it.sourceId in candidates.map { c -> c.id } }
            .groupBy { it.sourceId!! }
        var owed = 0
        var carried = 0
        var handled = 0
        for (lot in candidates) {
            val rows = bySource[lot.id].orEmpty()
            // The rows are tagged with this lot exactly; the clamp only guards against a sweep that
            // paid it out of earlier carry and minted more than the lot ever held.
            val kept = minOf(rows.sumOf { it.minutes }, lot.remaining)
            val left = minOf(rows.sumOf { it.remaining }, kept)
            var drop = left
            for (row in rows.filter { it.remaining > 0 }) {
                if (drop <= 0) break
                val d = minOf(drop, row.remaining)
                ledger.setRemaining(row.id, row.remaining - d)
                drop -= d
            }
            // Gone from the purse: what the user spent, or the cap trimmed. What the undo itself
            // pulled back is neither owed nor lost.
            val gone = kept - left
            owed += (gone - minOf(gone, drained)).coerceAtLeast(0)
            handled += kept
            carried += (lot.remaining - kept).coerceAtLeast(0)
        }
        return Retraction(owed, carried, handled)
    }

    /** Net minutes credited to a source in the current period. */
    suspend fun netFor(sourceKind: OwnerKind, sourceId: Long, now: Long = clock.now()): Int = tx.run {
        val s = settings.current()
        transitionIfNeeded(now, s)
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
        transitionIfNeeded(now, s)
        sweep(now, s)
        val key = clampedKey(s, now)
        // F6: refuse before ending a running pass (mirrors open()): a tap that cannot go
        // through destroys nothing. Its refund is sized against the pre-end balance, so a
        // spend only the refund could cover is refused conservatively. While the day has not
        // begun the purse is locked, so only non-reserve minutes count (spend order is base
        // lots first, the purse last, so an in-budget plan never reaches it).
        val gate = gatePending(s, now)
        val locked = reserveLocked(s, now)
        val available = (ExpiryLedger.balance(lots(now), now) - if (locked) bag(now) else 0).coerceAtLeast(0)
        val plan = (if (minutes <= available) ExpiryLedger.spend(lots(now), now, minutes) else null)
            ?: return@run SpendResult.Refused(if (gate || locked) RefuseReason.WAKE_GATE else RefuseReason.NOT_ENOUGH)
        endSessionLocked(now)
        applyChanges(plan)
        // F3: expiresAt on a SPEND row remembers the last lot touched, for refunds.
        ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.SPEND, minutes = -minutes, periodKey = key,
            expiresAt = plan.lastExpiresAt?.takeIf { it != Long.MAX_VALUE }))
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
        transitionIfNeeded(now, s)
        sweep(now, s)
        val key = clampedKey(s, now)
        val rolling = s.resetPeriod == ResetPeriod.ROLLING
        val gate = gatePending(s, now)
        val locked = reserveLocked(s, now)
        // While the day has not begun the reserve is locked beside credit: saved minutes are not
        // spendable before the day begins. The spend order touches base lots first, so capping
        // the banked amount at the non-reserve balance never reaches the purse.
        var banked = ExpiryLedger.balance(lots(now), now).coerceAtLeast(0)
        if (locked) banked = (banked - bag(now)).coerceAtLeast(0)
        var borrowable = if (rolling && !gate) (s.borrowCapMin - debt()).coerceAtLeast(0) else 0
        // Refuse before ending a running pass: nothing is destroyed when the tap cannot go through.
        if (banked + borrowable <= 0) return@run SpendResult.Refused(
            if (gate || locked) RefuseReason.WAKE_GATE else RefuseReason.NOT_ENOUGH,
        )
        // A running pass returns its unused minutes before the next one is sized; that only adds funds.
        endSessionLocked(now)
        banked = ExpiryLedger.balance(lots(now), now).coerceAtLeast(0)
        if (locked) banked = (banked - bag(now)).coerceAtLeast(0)
        borrowable = if (rolling && !gate) (s.borrowCapMin - debt()).coerceAtLeast(0) else 0
        val minutes = minOf(capped, banked + borrowable)
        val fromBank = minOf(banked, minutes)
        if (fromBank > 0) {
            val plan = ExpiryLedger.spend(lots(now), now, fromBank) ?: return@run SpendResult.Refused(RefuseReason.NOT_ENOUGH)
            applyChanges(plan)
            // F3: expiresAt on a SPEND row remembers the last lot touched, for refunds.
            ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.SPEND, minutes = -fromBank,
                periodKey = key, expiresAt = plan.lastExpiresAt?.takeIf { it != Long.MAX_VALUE }))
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
        transitionIfNeeded(now, s)
        sweep(now, s)
        val key = clampedKey(s, now)
        val l = lots(now)
        // Metering never debits a locked reserve (see spendableMinutes).
        val locked = reserveLocked(s, now)
        val available = (ExpiryLedger.balance(l, now) - if (locked) bag(now) else 0).coerceAtLeast(0)
        val taken = minOf(minutes, available)
        if (meterCarry != null) settings.rawPut(MeterEngine.CARRY_KEY, meterCarry.toString()) // same-db DAO write joins the tx
        if (taken <= 0) return@run 0 // carry still persisted: preserves today's zero-balance persistence
        applyChanges(ExpiryLedger.spend(l, now, taken)!!)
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
            if (back > 0) {
                // Back into the lot the spend drew from; a fresh day-bound lot when the spend itself left
                // no expiry behind. Gone if that lot has expired in the meantime.
                val spentExpiry = ledger.lastSpend()?.expiresAt
                val exp = if (spentExpiry == null) stamp(now, s, premium = false)
                    else ExpiryLedger.refundExpiry(spentExpiry, now)
                if (exp != null) {
                    ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.ADJUST, minutes = back,
                        periodKey = clampedKey(s, now), expiresAt = exp, remaining = back))
                    bus.emit(ChangeKind.BALANCE)
                }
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
        transitionIfNeeded(now, cur)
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
        transitionIfNeeded(now, s)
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
        // Old settings: the rows being settled were written under them.
        transitionIfNeeded(now, old)
        val oldKey = periodKey(old, now)
        val newKey = periodKey(new, now)
        val oldRolling = old.resetPeriod == ResetPeriod.ROLLING
        val newRolling = new.resetPeriod == ResetPeriod.ROLLING
        if (oldRolling || newRolling || oldKey != newKey) {
            // Moving to or from rolling: carry the live balance across as one entry in the new mode.
            val live = lots(now)
            var carry = ExpiryLedger.balance(live, now)
            // Debt is collected from carry at either switch. A residual entering DAILY is refused
            // before the settings commit (flipCheck, F1a); one arriving any other way (restore,
            // direct write) still goes dormant here, paid when rolling returns.
            if (newRolling) carry -= collectDebt(carry, newKey, now, recordRepay = true)
            else if (oldRolling) carry -= collectDebt(carry, newKey, now, recordRepay = false)
            live.forEach { ledger.setRemaining(it.id, 0) }
            // Lot remainders are the balance now, so the old period's sum must not linger in history
            // (and a same-key switch must not leave it to be summed twice by the next RESET).
            val settled = ledger.sum(oldKey)
            if (settled != 0) ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESET, minutes = -settled, periodKey = oldKey))
            if (oldKey != newKey) {
                val stale = ledger.sum(newKey)
                if (stale != 0) ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESET, minutes = -stale, periodKey = newKey))
            }
            if (carry > 0) {
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.ADJUST, minutes = carry, periodKey = newKey,
                    sourceId = PERIOD_CARRY_SOURCE_ID,
                    expiresAt = stamp(now, new, premium = false), remaining = carry))
            }
        }
        settings.rawPut(LAST_PERIOD_KEY, newKey.toString())
        if (oldKey != newKey) settings.rawPut(CLAMP_PERIOD_KEY, newKey.toString())
        // F2: every mode flip stamps the attribution boundary that reverse() gates on.
        if (old.resetPeriod != new.resetPeriod) settings.rawPut(LAST_FLIP_KEY, now.toString())
        bus.emit(ChangeKind.BALANCE)
        bus.emit(ChangeKind.SETTINGS)
    }

    /**
     * One-off conversion into the day-bound model, first thing in the transaction of every money
     * path. A rolling bank keeps its live minutes, but they now die at their day's midnight, and its
     * reserve starts a [RESERVE_DAYS]-day life today. A period bank had no lots, only a period sum:
     * that sum is closed with a RESET and a reserve share of it is kept, dated today; the rest is
     * announced in [NOTICE_KEY] and is gone. Runs once ever: the flag is written last, so a rolled
     * back transaction leaves the conversion to run again.
     */
    private suspend fun transitionIfNeeded(now: Long, s: Settings) {
        if (settings.rawGet(TRANSITION_KEY) != null) return // fast path: one settings read
        ledger.clampExpiries(midnightAfter(now))
        ledger.stampReserveExpiries(now + RESERVE_LIFE)
        if (s.resetPeriod != ResetPeriod.ROLLING) {
            // A period bank kept no lots at HEAD, so its money is the period's rows; a bank that came
            // through rolling has live lots instead, and those are the truth (a spent lot's row still
            // carries its gross minutes). Either way one settle, never both.
            val key = clampedKey(s, now)
            val live = lots(now)
            val held = if (live.isEmpty()) ledger.sum(key) else ExpiryLedger.balance(live, now)
            live.forEach { ledger.setRemaining(it.id, 0) }
            val settled = ledger.sum(key)
            if (settled != 0) ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESET, minutes = -settled, periodKey = key))
            val salvage = minOf(held.coerceAtLeast(0), s.reserveMax, bagCapacity(s, now))
            if (salvage > 0) {
                ledger.insert(LedgerEntryEntity(at = now, kind = LedgerKind.RESERVE, minutes = salvage,
                    periodKey = 0, expiresAt = now + RESERVE_LIFE, remaining = salvage))
            }
            val excess = held.coerceAtLeast(0) - salvage
            if (excess > 0) settings.rawPut(NOTICE_KEY, "$salvage:$excess")
            settings.rawPut(LAST_FLIP_KEY, now.toString())
        }
        settings.rawPut(TRANSITION_KEY, "1")
        bus.emit(ChangeKind.BALANCE)
    }

    /** When a lot minted at [at] dies: the sooner of its own window and the next local midnight. */
    private fun stamp(at: Long, s: Settings, premium: Boolean): Long {
        val window = if (premium) PREMIUM_LIFE else s.rollingExpiryHours * HOUR
        return minOf(midnightAfter(at), at + window)
    }

    private fun midnightAfter(at: Long): Long = clock.startOfDay(clock.localDate(at).plusDays(1))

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
        internal const val LAST_FLIP_KEY = "bank.lastFlipAtMillis"
        private const val BAG_CARRY_KEY = "bank.bagCarry"
        private const val BAG_SWEPT_KEY = "bank.bagSwept"
        private const val TRANSITION_KEY = "bank.earnDayBound.v1"
        /** "<kept>:<expired>" from the one-off conversion, read and deleted once by the home notice. */
        const val NOTICE_KEY = "bank.earnDayBound.notice"
        internal const val BAG_DIVISOR = 5
        private const val PREMIUM_LIFE = 6 * HOUR
        private const val DAY = 24 * HOUR
        private const val RESERVE_DAYS = 7L
        private const val RESERVE_LIFE = RESERVE_DAYS * DAY
        /** Period-carry ADJUST tag so readers can exclude carry from used/spent. Forward-only:
         *  pre-sentinel carry rows have sourceId=null, indistinguishable from genuine refunds. */
        const val PERIOD_CARRY_SOURCE_ID: Long = -1L

        fun bedtimeWindow(s: Settings): DailyWindow? =
            if (s.bedtimeEnabled) DailyWindow(s.bedtimeStartMin, s.bedtimeEndMin) else null
    }
}
