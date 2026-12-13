package com.earnd.app.notify

import android.content.Context
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.today

/** Entry points for app start and the settings screen. */
object Notify {
    /** Creates channels and arms the next nudge/report. Call on app start; idempotent. */
    suspend fun init(context: Context) {
        NotifyChannels.ensure(context)
        // Drop posted-today claims older than a week (per kind, so the epoch-day suffix parses).
        val today = ServiceLocator.clock.today()
        listOf(NotifyTimes.KIND_MORNING, NotifyTimes.KIND_REPORT, NotifyTimes.KIND_WIND_DOWN).forEach { kind ->
            ServiceLocator.settings.pruneRaw(NotifyTimes.postPrefix(kind), 7, today)
        }
        reschedule(context)
    }

    suspend fun prefs(): NotifyPrefs = ServiceLocator.settings.current().let {
        NotifyPrefs(it.morningNudgeEnabled, it.morningNudgeMin, it.dailyReportEnabled, it.dailyReportMin)
    }

    suspend fun reschedule(context: Context) {
        NotifyScheduler(context.applicationContext, ServiceLocator.clock).reschedule(prefs(), ServiceLocator.settings.current())
    }
}
