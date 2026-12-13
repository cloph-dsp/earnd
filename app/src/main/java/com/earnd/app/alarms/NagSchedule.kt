package com.earnd.app.alarms

import com.earnd.app.data.entity.AlarmConfigEntity
import com.earnd.app.data.entity.NagMode
import com.earnd.app.data.entity.NagStateEntity
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.domain.DailyWindow
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Pure nag cadence: progressive/fixed gaps, max count, weekly-overdue digest, quiet hours. */
object NagSchedule {
    /** Gap in minutes before nag #n (n = nagCount so far); last value repeats. */
    val PROGRESSIVE_GAPS_MIN = listOf(10, 15, 25, 40, 60, 90, 120, 180, 240)
    /**
     * After this many nags, an item falls to the once-a-day digest slot even when it is not a week
     * overdue: six unanswered prompts is enough, and repeated buzzing stops paying attention.
     */
    const val DIGEST_AFTER_NAGS = 6
    const val DIGEST_AFTER_MS = 7L * 24 * 60 * 60 * 1000
    const val SNOOZE_MIN = 10
    /** Choices on the ringing screen; each one uses a snooze. */
    val SNOOZE_CHOICES_MIN = listOf(10, 30, 60, 120)
    private const val MINUTE = 60_000L

    fun gapMin(nagCount: Int, cfg: AlarmConfigEntity?): Int? = when (cfg?.nagMode ?: NagMode.PROGRESSIVE) {
        NagMode.OFF -> null
        NagMode.FIXED -> cfg!!.nagEveryMin.coerceAtLeast(1)
        NagMode.PROGRESSIVE -> PROGRESSIVE_GAPS_MIN[nagCount.coerceAtMost(PROGRESSIVE_GAPS_MIN.lastIndex)]
    }

    fun isDigest(state: NagStateEntity, now: Long): Boolean = now - state.dueAt > DIGEST_AFTER_MS

    /**
     * Next time to nag, or null when nagging is off or the max count is reached. Items more than
     * a week overdue move to one shared daily digest slot (quiet end), so they fire together.
     */
    fun next(state: NagStateEntity, cfg: AlarmConfigEntity?, now: Long, zone: ZoneId, quiet: DailyWindow): Long? =
        next(state, cfg, now, zone) { quiet }

    /** Same, with quiet hours that may differ per day (later end on weekends). */
    fun next(state: NagStateEntity, cfg: AlarmConfigEntity?, now: Long, zone: ZoneId, quietFor: (LocalDate) -> DailyWindow): Long? {
        val gap = gapMin(state.nagCount, cfg) ?: return null
        cfg?.nagMaxCount?.let { if (state.nagCount >= it) return null }
        if (isDigest(state, now) || state.nagCount >= DIGEST_AFTER_NAGS) {
            val after = maxOf(now, (state.lastNagAt ?: 0L) + 1)
            return nextDigestSlot(after, zone, quietFor, onlyAfterLast = state.lastNagAt)
        }
        val base = state.lastNagAt ?: state.dueAt
        val candidate = maxOf(base + gap * MINUTE, now)
        return shiftOutOfQuiet(candidate, zone, quietFor)
    }

    fun shiftOutOfQuiet(at: Long, zone: ZoneId, quiet: DailyWindow): Long = quiet.endOf(at, zone) ?: at

    /** Moves [at] out of quiet hours; the end minute is the one that applies on the day the window ends. */
    fun shiftOutOfQuiet(at: Long, zone: ZoneId, quietFor: (LocalDate) -> DailyWindow): Long {
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val w = quietFor(day)
        val end = w.endOf(at, zone) ?: return at
        val endDay = Instant.ofEpochMilli(end).atZone(zone).toLocalDate()
        val endMin = quietFor(endDay).endMin
        return DailyWindow.boundInstant(endDay.atTime(LocalTime.of(endMin / 60, endMin % 60)), zone, at)
    }

    /** Earliest daily digest time (quiet end) at or after [after], at most one per calendar day. */
    fun nextDigestSlot(after: Long, zone: ZoneId, quiet: DailyWindow, onlyAfterLast: Long? = null): Long =
        nextDigestSlot(after, zone, { quiet }, onlyAfterLast)

    fun nextDigestSlot(after: Long, zone: ZoneId, quietFor: (LocalDate) -> DailyWindow, onlyAfterLast: Long? = null): Long {
        var day = Instant.ofEpochMilli(after).atZone(zone).toLocalDate()
        val lastDay = onlyAfterLast?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        while (true) {
            val quiet = quietFor(day)
            val slotMin = if (quiet.startMin == quiet.endMin) 9 * 60 else quiet.endMin
            val slot = DailyWindow.boundInstant(day.atTime(LocalTime.of(slotMin / 60, slotMin % 60)), zone, after)
            if (slot >= after && (lastDay == null || day.isAfter(lastDay))) return slot
            day = day.plusDays(1)
        }
    }

    /**
     * True when a check-in at [latestCheckInAt] is progress made after the last nag (or the due time), so the escalation
     * should start over. A silenced or exhausted item (no next nag) stays as it is: Stop must not be undone by a check-in.
     */
    fun progressedSinceLastNag(state: NagStateEntity, latestCheckInAt: Long?): Boolean =
        latestCheckInAt != null && state.nextNagAt != null && latestCheckInAt > (state.lastNagAt ?: state.dueAt)

    /** Snooze exists only on the full-screen alarm and is capped by `snoozeMaxCount`. */
    fun canSnooze(state: NagStateEntity, cfg: AlarmConfigEntity?): Boolean =
        state.snoozeCount < (cfg?.snoozeMaxCount ?: 2)

    /**
     * Earliest armable nag: states with a slot, by (nextNagAt, dueAt), skipping a pre-wake gated
     * habit nag so it cannot block every later nag that morning.
     */
    fun firstArmableNag(states: List<NagStateEntity>, wakeGate: Boolean, dayStarted: Boolean): NagStateEntity? =
        states.filter { it.nextNagAt != null }
            .sortedWith(compareBy({ it.nextNagAt!! }, { it.dueAt }))
            .firstOrNull { !(it.ownerKind == OwnerKind.HABIT && wakeGate && !dayStarted) }

    /** Most-nagged first, then the longest overdue. */
    fun order(states: List<NagStateEntity>): List<NagStateEntity> =
        states.sortedWith(compareByDescending<NagStateEntity> { it.nagCount }.thenBy { it.dueAt })
}
