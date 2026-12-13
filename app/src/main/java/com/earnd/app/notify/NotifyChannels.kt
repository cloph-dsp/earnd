package com.earnd.app.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.earnd.app.R

/** Channels for the morning nudge, daily report and wind-down (separate from the alarms' channels). */
object NotifyChannels {
    const val MORNING = "notify_morning"
    const val REPORT = "notify_report"
    const val WIND_DOWN = "notify_winddown"

    // Not in the 4100s: those belong to the alarm notifications (ring, guard-off), which a nudge must never replace.
    const val ID_MORNING = 4301
    const val ID_REPORT = 4302
    const val ID_WIND_DOWN = 4303

    fun ensure(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(MORNING, context.getString(R.string.notify_channel_morning),
                    NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(REPORT, context.getString(R.string.notify_channel_report),
                    NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(WIND_DOWN, context.getString(R.string.notify_channel_winddown),
                    NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
    }
}
