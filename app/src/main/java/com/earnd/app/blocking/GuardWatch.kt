package com.earnd.app.blocking

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.alarms.AlarmChannels
import com.earnd.app.alarms.GuardReminder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Blocking is off" safeguard. When blocking is enabled in Earnd but the accessibility service
 * is not (switched off by the user, or reset by an update), posts a persistent notification that
 * opens Accessibility settings, and asks [GuardReminder] to check again in ~30 minutes.
 *
 * [running] is process-local on purpose: the service lives in the app's own process, so "listed in
 * settings but unbound" is exactly "not running while the process lives". A persisted heartbeat
 * would be stale at every cold start, which is the only time [check] runs.
 */
object GuardWatch {
    const val REMIND_AFTER_MS = 30 * 60_000L

    /** A cold start needs a moment to rebind; 15 s is longer than any real bind, shorter than a first tap. */
    const val START_GRACE_MS = 15_000L

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    fun setRunning(v: Boolean) {
        _running.value = v
    }

    /**
     * Listed but unbound: blocking is wanted, the secure setting says the service is on, yet nothing
     * connected. Residual: a service that connects and then goes inert internally is not detected —
     * revisit only if the service ever moves to its own process.
     */
    fun paused(enabled: Boolean, running: Boolean, processAgeMs: Long, grace: Long = START_GRACE_MS): Boolean =
        enabled && !running && processAgeMs > grace

    fun isServiceEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val cn = ComponentName(context, GuardAccessibilityService::class.java)
        return enabled.split(':').any {
            it.equals(cn.flattenToString(), ignoreCase = true) || it.equals(cn.flattenToShortString(), ignoreCase = true)
        }
    }

    /** Pure rule: warn when the user wants blocking but the service is not running. */
    fun shouldWarn(blockingEnabled: Boolean, serviceEnabled: Boolean): Boolean = blockingEnabled && !serviceEnabled

    /**
     * Re-evaluates the guard state. [alert] makes the notification sound again (the 30-minute
     * reminder); routine checks keep an already-posted notification silent.
     */
    suspend fun check(context: Context, alert: Boolean = false) {
        val blocking = runCatching { ServiceLocator.settings.current().blockingEnabled }.getOrDefault(true)
        if (shouldWarn(blocking, isServiceEnabled(context))) {
            post(context, alert)
            GuardReminder.schedule(context, ServiceLocator.clock.now() + REMIND_AFTER_MS, replace = alert)
        } else {
            clear(context)
        }
    }

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(GuardReminder.NOTIFICATION_ID)
        GuardReminder.cancel(context)
    }

    private fun post(context: Context, alert: Boolean) {
        AlarmChannels.ensure(context)
        val open = PendingIntent.getActivity(
            context, 7, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, AlarmChannels.GUARD)
            .setSmallIcon(R.drawable.alarms_ic_notification)
            .setColor(context.getColor(R.color.alarms_accent))
            .setContentTitle(context.getString(R.string.blocking_guard_off_title))
            .setContentText(context.getString(R.string.blocking_guard_off_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.blocking_guard_off_text)))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(!alert)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(GuardReminder.NOTIFICATION_ID, n)
        }
    }
}
