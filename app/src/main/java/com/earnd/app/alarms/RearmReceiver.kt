package com.earnd.app.alarms

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.earnd.app.ServiceLocator
import com.earnd.app.notify.Notify

/** Re-arms every alarm after boot, app update, clock or timezone change, or exact-alarm grant. */
class RearmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED) return
        launchAsync {
            AlarmChannels.ensure(context)
            AlarmPermissions.refresh(context)
            AlarmsModule.resync()
            // A new exact-alarm grant (or a new day) changes what Notify/Focus may arm exactly; re-init both.
            if (intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ||
                intent.action == Intent.ACTION_DATE_CHANGED
            ) {
                runCatching { ServiceLocator.init(context.applicationContext) }
                    .onFailure { Log.e("Earnd", "ServiceLocator init on rearm failed", it) }
                runCatching { Notify.init(context) }
                    .onFailure { Log.e("Earnd", "Notify re-init on rearm failed", it) }
                runCatching { ServiceLocator.focus.restore() }
                    .onFailure { Log.e("Earnd", "Focus restore on rearm failed", it) }
            }
            com.earnd.app.blocking.GuardWatch.check(context)
            // The midnight refresh was armed against the old clock/zone: re-arm, don't wait for the
            // wrong fire. DATE_CHANGED is excluded: it arrives right after the midnight run.
            if (intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED ||
                intent.action == Intent.ACTION_BOOT_COMPLETED) {
                runCatching {
                    com.earnd.app.widgets.WidgetRefresher.scheduleMidnight(
                        context,
                        androidx.work.ExistingWorkPolicy.REPLACE,
                    )
                }.onFailure { Log.e("Earnd", "scheduleMidnight failed", it) }
            }
            // A new day (or a clock change): daily progress on the widgets starts from zero.
            com.earnd.app.widgets.WidgetRefresher.updateAll(context)
        }
    }

    private companion object {
        val HANDLED = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}
