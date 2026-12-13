package com.earnd.app.widgets

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.earnd.app.data.SettingsRepository

/** Deep links into the app, handled by MainActivity. */
internal object WidgetLinks {
    fun task(context: Context, id: Long): Intent = view(context, "earnd://task?id=$id")
    fun checkIn(context: Context, habitId: Long): Intent =
        view(context, "earnd://checkin?habitId=$habitId&ts=${System.currentTimeMillis()}")
    fun addTask(context: Context): Intent = view(context, "earnd://add-task")

    fun home(context: Context): Intent =
        context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: Intent(context, com.earnd.app.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun view(context: Context, uri: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            .setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
}

/**
 * One tap intent pays once: a replayed link/callback carrying the same ts is refused, and the same
 * habit cannot claim twice within [COOLDOWN_MS] of the stored claim time. Legacy ts<=0 never claims:
 * widget renders mint ts>0, so a ts<=0 deep link (e.g. the nav default -1) pays nothing.
 */
internal object TapNonce {
    private const val WINDOW_MS = 7L * 24 * 3600 * 1000
    private const val COOLDOWN_MS = 2_000L
    fun key(habitId: Long, ts: Long) = "tapnonce.$habitId.$ts"

    suspend fun claim(settings: SettingsRepository, habitId: Long, ts: Long, now: Long): Boolean {
        if (ts <= 0L) return false
        // rawDays (not pruneRaw): suffixes here are ts millis, not epochDay; pruneRaw never parses them.
        val rows = settings.rawDays("tapnonce.$habitId.")
        if (rows.values.any { kotlin.math.abs(now - it) <= COOLDOWN_MS }) return false
        val first = settings.rawPutIfAbsent(key(habitId, ts), now.toString()) != -1L
        settings.rawDays("tapnonce.$habitId.").keys.filter { it < now - WINDOW_MS }
            .forEach { settings.rawDelete(key(habitId, it)) }
        return first
    }
}
