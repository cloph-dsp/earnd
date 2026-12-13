package com.earnd.app.data

import com.earnd.app.data.entity.ListDensity
import com.earnd.app.data.entity.PuzzleKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.RewardMode
import com.earnd.app.data.entity.ThemeMode
import com.earnd.app.domain.DateFormatPref
import com.earnd.app.domain.TimeFormatPref
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Typed user settings. Minute-of-day values are 0..1439 local time.
 *
 * Invariant: [SettingsCodec.decode] normalises every value into its legal band, so any reader may
 * rely on these ranges. A writer that persists without the codec is a bug.
 */
data class Settings(
    val resetPeriod: ResetPeriod = ResetPeriod.ROLLING,
    /** Lifetime of earned minutes in rolling mode. */
    val rollingExpiryHours: Int = 24,
    val weekStartsOn: DayOfWeek = DayOfWeek.MONDAY,
    val allDoneUnlock: Boolean = true,
    val hardMode: Boolean = false,
    val weakenCooldownMin: Int = 10,
    val bedtimeEnabled: Boolean = false,
    val bedtimeStartMin: Int = 23 * 60,
    val bedtimeEndMin: Int = 7 * 60,
    val bedtimeGraceMin: Int = 2,
    val vacationFromDay: Long? = null,
    val vacationToDay: Long? = null,
    val defaultTaskRewardMin: Int? = 5,
    val quietStartMin: Int = 0,
    val quietEndMin: Int = 8 * 60,
    val blockingEnabled: Boolean = true,
    /** Finishing the current segment's habits unlocks leisure apps until the next segment starts. */
    val segmentMode: Boolean = false,
    val morningStartMin: Int = 5 * 60,
    val afternoonStartMin: Int = 12 * 60,
    val eveningStartMin: Int = 18 * 60,
    val rewardMode: RewardMode = RewardMode.PER_CHECKIN,
    /** Minutes per check-in for habits without their own override. */
    val defaultHabitRewardMin: Int = 5,
    /** "I promise to prove it": new habits default to photo check-ins. */
    val photoRequiredDefault: Boolean = false,
    val morningNudgeEnabled: Boolean = false,
    val morningNudgeMin: Int = 8 * 60,
    val dailyReportEnabled: Boolean = false,
    val dailyReportMin: Int = 21 * 60,
    val windDownEnabled: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** Longest single unlock session in minutes, or null for no cap. Unused minutes stay banked. */
    val unlockCapMin: Int? = null,
    /** Buy a block of minutes before using (5/10/15/30/60). Off: leisure counts minute by minute as it is used. */
    val passes: Boolean = false,
    /**
     * Rolling mode: minutes the bank may advance when it cannot cover a session. The total owed never
     * exceeds this, and new earnings pay it first. 0 turns borrowing off.
     *
     * Fresh installs default on at 15: the advance is announced (lock screen "open N min", Home debt)
     * and bounded by this cap, the shortfall and the wake gate, so it is never a silent loan. A legacy
     * document predating the key decodes off (0) until the user opts in — unlike [reserveMax], which
     * keeps minutes and so defaults on for existing installs.
     */
    val borrowCapMin: Int = 15,
    /**
     * Rolling mode: minutes that would expire are kept (1 in 3) up to this, never more than a third of
     * the last week's earnings, and they drain to zero by Sunday. The emergency purse behind the gate.
     */
    val reserveMax: Int = 15,
    val removalPuzzle: PuzzleKind = PuzzleKind.NONE,
    val listDensity: ListDensity = ListDensity.COMFORTABLE,
    val dateFormat: DateFormatPref = DateFormatPref.DMY,
    val timeFormat: TimeFormatPref = TimeFormatPref.H24,
    /** First check-in after missed occasions earns a capped bonus (see Comeback). */
    val comebackBonus: Boolean = true,
    /** When the day starts on weekdays; the reference point for the weekend shift. */
    val dayStartWeekdayMin: Int = 8 * 60,
    /** When the day starts on Saturday and Sunday. */
    val dayStartWeekendMin: Int = 10 * 60,
    /** Shift habit reminders and nags later on weekends by weekend start minus weekday start. */
    val laterWeekendStart: Boolean = true,
    /** How long an alarm rings before it stops and is left pending, in seconds (1..600). */
    val ringSec: Int = 60,
    /** Alarm volume as a percentage (10..100) of the device alarm stream. */
    val alarmVolumePct: Int = 60,
    /** Volume ramps from 20% of the target to the target over 20 s. */
    val gentleStart: Boolean = true,
    /** Alarms on this day (epoch day) vibrate instead of playing a sound. */
    val offDayEpochDay: Long? = null,
    /** DayOfWeek values (1=Monday..7=Sunday) whose alarms vibrate every week. */
    val offDayWeekdays: Set<Int> = emptySet(),
    /** Total real reminders per local day across all items; null = no cap. */
    val nagCapPerDay: Int? = null,
    /** Day key (04:00 boundary, see WakeDay) the user has started, and when. */
    val wakeStartDay: Long? = null,
    val wakeStartedAt: Long? = null,
    /** Ask to start the day on the first unlock after 04:00; habit reminders wait for it. */
    val wakeGate: Boolean = false,
) {
    fun onOffDay(epochDay: Long): Boolean =
        offDayEpochDay == epochDay || LocalDate.ofEpochDay(epochDay).dayOfWeek.value in offDayWeekdays

    fun onVacation(epochDay: Long): Boolean {
        val from = vacationFromDay ?: return false
        val to = vacationToDay ?: return false
        if (to < from || to > from + 366) return false   // a corrupt span must not disable blocking
        return epochDay in from..to
    }

    companion object {
        /** Widest rolling expiry the codec accepts; a reader needing the worst case reads this. */
        const val MAX_ROLLING_EXPIRY_HOURS: Int = 24 * 14
    }
}
