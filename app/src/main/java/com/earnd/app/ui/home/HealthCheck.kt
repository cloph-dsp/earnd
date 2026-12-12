package com.earnd.app.ui.home

import android.content.Context
import android.media.AudioManager
import android.os.Process
import android.os.SystemClock
import com.earnd.app.blocking.GuardWatch
import com.earnd.app.ui.onboarding.AppPermissions

/** What is silently stopping the app from doing its job right now (a revoked permission, a muted alarm stream, a listed-but-unbound guard). */
data class Health(val missing: List<String>, val alarmMuted: Boolean, val blockingPaused: Boolean = false) {
    val ok: Boolean get() = missing.isEmpty() && !alarmMuted && !blockingPaused
}

object HealthCheck {
    /** Titles of the required (non-optional) permissions that are off, whether the alarm volume is zero, and whether the guard is listed but unbound. */
    fun read(context: Context, blockingEnabled: Boolean): Health {
        val missing = runCatching {
            AppPermissions.all().filter { !it.optional && !it.granted(context) }.map { it.title }
        }.getOrDefault(emptyList())
        val muted = runCatching {
            context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) == 0
        }.getOrDefault(false)
        val paused = runCatching {
            GuardWatch.paused(
                enabled = blockingEnabled && AppPermissions.accessibilityOn(context),
                running = GuardWatch.running.value,
                processAgeMs = SystemClock.uptimeMillis() - Process.getStartUptimeMillis(),
            )
        }.getOrDefault(false)
        return Health(missing, muted, paused)
    }
}
