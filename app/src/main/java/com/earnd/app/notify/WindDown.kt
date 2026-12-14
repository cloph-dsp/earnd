package com.earnd.app.notify

import com.earnd.app.alarms.DayStart
import com.earnd.app.data.Settings
import java.time.LocalDate

/** All of the judgement for the wind-down nudge, none of the Android. */
object WindDown {
    const val LEAD_MIN = 30          // before the lock, on the clock: the lock does not shift for weekends
    const val REPORT_GAP_MIN = 60    // two evening alerts is noise

    fun minuteOfDay(s: Settings): Int = Math.floorMod(s.bedtimeStartMin - LEAD_MIN, 24 * 60)

    /** Judged at delivery: quiet hours and the report time both move after the alarm is armed. */
    fun shouldPost(s: Settings, day: LocalDate, minuteNow: Int): Boolean =
        s.windDownEnabled && s.bedtimeEnabled && !s.onVacation(day.toEpochDay()) &&
            // A declared day off is the whole-day escape: no wind-down nudge either.
            !s.onOffDay(day.toEpochDay()) &&
            !DayStart.quietWindow(s, day).contains(minuteNow) &&
            !(s.dailyReportEnabled && near(minuteNow, s.dailyReportMin, REPORT_GAP_MIN))

    /** Circular distance: 23:40 is 50 min from 00:30, not 1390. */
    fun near(a: Int, b: Int, within: Int): Boolean {
        val d = Math.abs(a - b)
        return minOf(d, 24 * 60 - d) <= within
    }
}
