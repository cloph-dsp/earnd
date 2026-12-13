package com.earnd.app.ui.home

import android.content.Context
import android.media.AudioManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.earnd.app.blocking.GuardWatch
import com.earnd.app.ui.onboarding.AppPermissions

/** What is silently stopping the app from doing its job right now (a revoked permission, a muted alarm stream, a listed-but-unbound guard). */
data class Health(val missing: List<String>, val alarmMuted: Boolean, val blockingPaused: Boolean = false, val probeFailed: Boolean = false) {
    val ok: Boolean get() = missing.isEmpty() && !alarmMuted && !blockingPaused && !probeFailed
}

object HealthCheck {
    /** Titles of the required (non-optional) permissions that are off, whether the alarm volume is zero, and whether the guard is listed but unbound. */
    fun read(context: Context, blockingEnabled: Boolean): Health {
        var probeFailed = false
        fun <T> probe(block: () -> T, fallback: T): T = runCatching(block).getOrElse {
            probeFailed = true; Log.e("Earnd", "Health probe failed", it); fallback
        }
        val missing = probe({ AppPermissions.all().filter { !it.optional && !it.granted(context) }.map { it.title } }, emptyList())
        val muted = probe({ context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) == 0 }, false)
        val paused = probe({
            GuardWatch.paused(
                enabled = blockingEnabled && AppPermissions.accessibilityOn(context),
                running = GuardWatch.running.value,
                processAgeMs = SystemClock.uptimeMillis() - Process.getStartUptimeMillis(),
            )
        }, false)
        return Health(missing, muted, paused, probeFailed)
    }
}
