package com.earnd.app.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.earnd.app.alarms.DayStart
import com.earnd.app.data.Settings
import com.earnd.app.domain.Clock
import java.time.LocalDate

/** Arms one alarm each for the next morning nudge and daily report. Independent of AlarmPlanner. */
class NotifyScheduler(private val context: Context, private val clock: Clock) {

    fun reschedule(p: NotifyPrefs, s: Settings = Settings()) {
        // Per kind: one kind's failure must not stop the others from arming.
        runCatching { set(NotifyReceiver.ACTION_MORNING, REQ_MORNING, p.morningEnabled) { d -> DayStart.morningNudgeMin(s, d, p.morningMin) } }
            .onFailure { Log.e("Earnd", "Morning nudge arm failed", it) }
        runCatching { set(NotifyReceiver.ACTION_REPORT, REQ_REPORT, p.reportEnabled) { p.reportMin } }
            .onFailure { Log.e("Earnd", "Daily report arm failed", it) }
        runCatching { set(NotifyReceiver.ACTION_WIND_DOWN, REQ_WIND_DOWN, s.windDownEnabled && s.bedtimeEnabled) { WindDown.minuteOfDay(s) } }
            .onFailure { Log.e("Earnd", "Wind-down arm failed", it) }
    }

    private fun set(action: String, requestCode: Int, enabled: Boolean, minuteFor: (LocalDate) -> Int) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context, requestCode,
            Intent(context, NotifyReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (!enabled) {
            am.cancel(pi)
            return
        }
        val at = NotifyTimes.nextAt(clock.now(), clock.zone(), minuteFor)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (!exact) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: SecurityException) {
            // The grant can race the check above; an inexact alarm beats no alarm.
            Log.e("Earnd", "Exact alarm denied; arming inexact", e)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    private companion object {
        const val REQ_MORNING = 41
        const val REQ_REPORT = 42
        const val REQ_WIND_DOWN = 43
    }
}
