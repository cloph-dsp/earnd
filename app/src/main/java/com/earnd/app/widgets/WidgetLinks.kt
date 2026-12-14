package com.earnd.app.widgets

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.earnd.app.data.SettingsRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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

    /** Device home screen (leaving the lock goes home, never back into the blocked app). */
    fun deviceHome(): Intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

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
    private val mutex = Mutex()
    fun key(habitId: Long, ts: Long) = "tapnonce.$habitId.$ts"

    suspend fun claim(settings: SettingsRepository, habitId: Long, ts: Long, now: Long): Boolean =
        mutex.withLock {
            if (ts <= 0L) return@withLock false
            // rawDays (not pruneRaw): suffixes here are ts millis, not epochDay; pruneRaw never parses them.
            val rows = settings.rawDays("tapnonce.$habitId.")
            if (rows.values.any { kotlin.math.abs(now - it) <= COOLDOWN_MS }) return@withLock false
            val first = settings.rawPutIfAbsent(key(habitId, ts), now.toString()) != -1L
            // Prune by stored claim time (value), not the ts suffix (key): an ancient ts newly
            // claimed stores now, so key-pruning would delete it and replay would pay again.
            settings.rawDays("tapnonce.$habitId.").entries.filter { it.value < now - WINDOW_MS }
                .forEach { settings.rawDelete(key(habitId, it.key)) }
            first
        }
}
