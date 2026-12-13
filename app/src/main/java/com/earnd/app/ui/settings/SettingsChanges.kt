package com.earnd.app.ui.settings

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.RewardMode
import com.earnd.app.domain.DailyWindow
import com.earnd.app.domain.UnlockCap

/** Decides whether a settings edit loosens blocking (and so must wait out the hard-mode cooldown). */
object SettingsChanges {
    fun isWeakening(old: Settings, new: Settings): Boolean =
        (old.hardMode && !new.hardMode) ||
            (old.blockingEnabled && !new.blockingEnabled) ||
            (!old.allDoneUnlock && new.allDoneUnlock) ||
            (old.resetPeriod != ResetPeriod.ROLLING && new.resetPeriod == ResetPeriod.ROLLING) ||
            (new.resetPeriod == ResetPeriod.ROLLING && new.rollingExpiryHours > old.rollingExpiryHours) ||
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
            (old.segmentMode && !new.segmentMode)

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
        return (0 until 24 * 60 step 5).any { o.contains(it) && !n.contains(it) }
    }

    private fun vacationLoosened(old: Settings, new: Settings): Boolean {
        val nf = new.vacationFromDay ?: return false
        val nt = new.vacationToDay ?: return false
        if (nt - nf > 3660) return true
        return (nf..nt).any { !old.onVacation(it) }
    }
}
