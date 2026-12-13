package com.earnd.app.ui.settings

import com.earnd.app.R
import com.earnd.app.data.Settings
import com.earnd.app.data.SettingsCodec
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.RewardMode
import com.earnd.app.domain.DailyWindow
import com.earnd.app.domain.UnlockCap
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Decides whether a settings edit loosens blocking (and so must wait out the hard-mode cooldown). */
object SettingsChanges {
    fun isWeakening(old: Settings, new: Settings): Boolean =
        (old.hardMode && !new.hardMode) ||
            (old.blockingEnabled && !new.blockingEnabled) ||
            (!old.allDoneUnlock && new.allDoneUnlock) ||
            (old.resetPeriod != ResetPeriod.ROLLING && new.resetPeriod == ResetPeriod.ROLLING) ||
            new.rollingExpiryHours > old.rollingExpiryHours ||
            (old.resetPeriod != ResetPeriod.WEEKLY && new.resetPeriod == ResetPeriod.WEEKLY) ||
            (old.resetPeriod == ResetPeriod.WEEKLY && new.resetPeriod == ResetPeriod.WEEKLY && old.weekStartsOn != new.weekStartsOn) ||
            new.weakenCooldownMin < old.weakenCooldownMin ||
            new.bedtimeGraceMin > old.bedtimeGraceMin ||
            bedtimeLoosened(old, new) ||
            vacationLoosened(old, new) ||
            (new.defaultTaskRewardMin ?: 0) > (old.defaultTaskRewardMin ?: 0) ||
            new.defaultHabitRewardMin > old.defaultHabitRewardMin ||
            (old.rewardMode == RewardMode.ALL_DONE && new.rewardMode != RewardMode.ALL_DONE) ||
            (old.photoRequiredDefault && !new.photoRequiredDefault) ||
            segmentLoosened(old, new) ||
            capLoosened(old.unlockCapMin, new.unlockCapMin) ||
            new.borrowCapMin > old.borrowCapMin ||
            new.reserveMax > old.reserveMax ||
            new.removalPuzzle.ordinal < old.removalPuzzle.ordinal ||
            (!old.comebackBonus && new.comebackBonus) ||
            (old.wakeGate && !new.wakeGate) ||
            (new.offDayEpochDay != null && new.offDayEpochDay != old.offDayEpochDay) ||
            (new.offDayWeekdays - old.offDayWeekdays).isNotEmpty() ||
            (old.segmentMode && !new.segmentMode) ||
            quietLoosened(old, new) ||
            weekendShift(new) > weekendShift(old) ||
            (new.nagCapPerDay ?: Int.MAX_VALUE) < (old.nagCapPerDay ?: Int.MAX_VALUE) ||
            (old.morningNudgeEnabled && !new.morningNudgeEnabled) ||
            (old.morningNudgeEnabled && new.morningNudgeMin > old.morningNudgeMin) ||
            (old.dailyReportEnabled && !new.dailyReportEnabled) ||
            (old.dailyReportEnabled && new.dailyReportMin > old.dailyReportMin) ||
            (old.windDownEnabled && !new.windDownEnabled) ||
            (old.passes && !new.passes) ||
            new.ringSec < old.ringSec

    /** Codec keys this edit touches that have a banner label, sorted. Direction is [isWeakening]'s job. */
    fun weakeningKeys(old: Settings, new: Settings): List<String> {
        val before = SettingsCodec.encode(old)
        return SettingsCodec.encode(new)
            .filter { (k, v) -> before[k] != v && k in WEAKENING_LABELS }
            .keys.sorted()
    }

    /** First two labelled keys named by [label] plus "+N" for the rest, comma-joined; "" when none is labelled. */
    inline fun namedKeys(keys: List<String>, label: (Int) -> String): String {
        val labelled = keys.filter { it in WEAKENING_LABELS }
        val named = labelled.take(2).map { label(WEAKENING_LABELS.getValue(it)) }
        val overflow = labelled.size - named.size
        return (named + if (overflow > 0) listOf("+$overflow") else emptyList()).joinToString(", ")
    }

    /** Whole local days from [today] to the day containing [atMs] in [zone] (0 = today, 1 = tomorrow). */
    fun bannerDayOffset(atMs: Long, today: LocalDate, zone: ZoneId): Long =
        Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate().toEpochDay() - today.toEpochDay()

    // Keep in sync with isWeakening — a weakening field without an entry counts but does not name.
    val WEAKENING_LABELS: Map<String, Int> = mapOf(
        "hardMode" to R.string.settings_blocking_hard_mode,
        "blockingEnabled" to R.string.settings_blocking_lock_leisure,
        "allDoneUnlock" to R.string.settings_bank_all_done_unlock,
        "resetPeriod" to R.string.settings_bank_reset_label,
        "rollingExpiryHours" to R.string.settings_bank_expire_label,
        "weekStartsOn" to R.string.settings_bank_week_starts,
        "weakenCooldownMin" to R.string.settings_blocking_cooldown,
        "bedtimeEnabled" to R.string.settings_sched_bedtime_lock,
        "bedtimeStartMin" to R.string.settings_banner_bedtime_start,
        "bedtimeEndMin" to R.string.settings_banner_bedtime_end,
        "bedtimeGraceMin" to R.string.settings_sched_bedtime_grace,
        "vacationFromDay" to R.string.settings_vacation_from,
        "vacationToDay" to R.string.settings_vacation_to,
        "defaultTaskRewardMin" to R.string.settings_bank_default_task_reward,
        "defaultHabitRewardMin" to R.string.settings_bank_default_habit_min,
        "rewardMode" to R.string.settings_bank_habit_paid,
        "photoRequiredDefault" to R.string.settings_bank_promise,
        "segmentMode" to R.string.settings_sched_parts_switch,
        "morningStartMin" to R.string.settings_sched_morning,
        "afternoonStartMin" to R.string.settings_sched_afternoon,
        "eveningStartMin" to R.string.settings_sched_evening,
        "unlockCapMin" to R.string.settings_blocking_longest,
        "borrowCapMin" to R.string.settings_bank_credit_label,
        "reserveMax" to R.string.settings_bank_reserve_label,
        "removalPuzzle" to R.string.settings_blocking_puzzle_label,
        "comebackBonus" to R.string.settings_bank_comeback_bonus,
        "wakeGate" to R.string.settings_wake_gate,
        "offDayEpochDay" to R.string.settings_rem_off_day,
        "offDayWeekdays" to R.string.settings_rem_off_day_weekdays,
        "quietStartMin" to R.string.settings_banner_quiet_start,
        "quietEndMin" to R.string.settings_banner_quiet_end,
        "dayStartWeekdayMin" to R.string.settings_sched_day_starts_weekdays,
        "dayStartWeekendMin" to R.string.settings_sched_day_starts_weekends,
        "laterWeekendStart" to R.string.settings_sched_later_weekend,
        "nagCapPerDay" to R.string.settings_rem_cap_per_day,
        "morningNudgeEnabled" to R.string.settings_rem_morning_nudge,
        "morningNudgeMin" to R.string.settings_banner_nudge_at,
        "dailyReportEnabled" to R.string.settings_rem_daily_report,
        "dailyReportMin" to R.string.settings_banner_report_at,
        "windDownEnabled" to R.string.settings_rem_winddown,
        "passes" to R.string.settings_blocking_passes,
        "ringSec" to R.string.settings_rem_ring_for,
    )

    /** Removing the session cap or raising it lets one unlock run longer. Compared on canonicals. */
    private fun capLoosened(old: Int?, new: Int?): Boolean = when (val o = UnlockCap.canonical(old)) {
        null -> false
        else -> UnlockCap.canonical(new)?.let { it > o } ?: true
    }

    /** Turning segment mode on, or moving a segment start, can open apps earlier than before. */
    private fun segmentLoosened(old: Settings, new: Settings): Boolean {
        if (!old.segmentMode) return new.segmentMode // off -> on; on -> off is a clause above
        return new.morningStartMin != old.morningStartMin ||
            new.afternoonStartMin != old.afternoonStartMin ||
            new.eveningStartMin != old.eveningStartMin
    }

    private fun bedtimeLoosened(old: Settings, new: Settings): Boolean {
        if (!old.bedtimeEnabled) return false
        if (!new.bedtimeEnabled) return true
        // Any minute that was locked and no longer is counts as loosening.
        val o = DailyWindow(old.bedtimeStartMin, old.bedtimeEndMin)
        val n = DailyWindow(new.bedtimeStartMin, new.bedtimeEndMin)
        return (0 until 24 * 60).any { o.contains(it) && !n.contains(it) }
    }

    // Direction inverted vs bedtime: a minute newly inside quiet hours is loosening (wrap-safe).
    private fun quietLoosened(old: Settings, new: Settings): Boolean {
        val o = DailyWindow(old.quietStartMin, old.quietEndMin)
        val n = DailyWindow(new.quietStartMin, new.quietEndMin)
        return (0 until 24 * 60).any { n.contains(it) && !o.contains(it) }
    }

    /** Effective weekend shift: raw weekday/weekend starts only matter through this. */
    private fun weekendShift(s: Settings): Int =
        if (s.laterWeekendStart) (s.dayStartWeekendMin - s.dayStartWeekdayMin).coerceAtLeast(0) else 0

    private fun vacationLoosened(old: Settings, new: Settings): Boolean {
        val nf = new.vacationFromDay ?: return false
        val nt = new.vacationToDay ?: return false
        if (nt - nf > 3660) return true
        return (nf..nt).any { !old.onVacation(it) }
    }
}
