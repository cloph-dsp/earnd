package com.earnd.app

import android.app.Application
import android.util.Log
import com.earnd.app.alarms.AlarmsModule
import com.earnd.app.backup.WeeklyBackup
import com.earnd.app.widgets.WidgetRefresher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.earnd.app.domain.ChangeKind
import com.earnd.app.domain.DateTimeFormats
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter

class EarndApp : Application() {
    /** Lives as long as the process; feature modules hang their ChangeBus listeners here. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        com.earnd.app.i18n.Str.init(this)
        ServiceLocator.init(this)
        ServiceLocator.timeBank // registers the period-change hook on settings before anything edits them
        appScope.launch { // keeps DateTimeFormats.current in sync for non-UI text (lock screen, alarms, widgets)
            ServiceLocator.settings.settings.collect { s ->
                DateTimeFormats.current = DateTimeFormats(s.dateFormat, s.timeFormat, android.text.format.DateFormat.is24HourFormat(this@EarndApp))
            }
        }
        appScope.launch {
            ServiceLocator.changeBus.events.filter { it == ChangeKind.SETTINGS }.debounce(600)
                .collect { try { com.earnd.app.notify.Notify.init(this@EarndApp) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { android.util.Log.e("Earnd", "Notify re-arm failed", e) } }
        }
        appScope.launch { runCatching { com.earnd.app.notify.Notify.init(this@EarndApp) }.onFailure { Log.e("Earnd", "Notify.init failed", it) } } // nudge and report survive a force-stop
        AlarmsModule.start(this, appScope)     // re-plans alarms on task/habit/settings changes
        WidgetRefresher.start(this, appScope)  // refreshes widgets on balance/session/task changes
        WeeklyBackup.ensure(this)              // silent weekly backup into Downloads (idempotent, KEEP policy)
        appScope.launch {                      // the app must not lie about its own state after a restart
            runCatching { com.earnd.app.blocking.GuardWatch.check(this@EarndApp) }.onFailure { Log.e("Earnd", "GuardWatch.check failed", it) }
            com.earnd.app.alarms.AlarmRingService.sweepStaleNotification(this@EarndApp)
            // A ring interrupted by process death left its deadline persisted: re-ring the
            // remainder while at least 10s remain, else (under 10s, past, or reached) leave
            // the missed notice it never posted — decides in RingRecovery.decide.
            runCatching {
                val now = System.currentTimeMillis()
                val raw = ServiceLocator.settings.rawGet(com.earnd.app.alarms.RingRecovery.KEY)
                val stored = com.earnd.app.alarms.RingRecovery.parse(raw)
                val label = stored?.let {
                    AlarmsModule.actions.labelOf(it.kind, it.id).ifBlank { getString(R.string.alarms_ring_fallback) }
                }.orEmpty()
                when (com.earnd.app.alarms.RingRecovery.decide(stored, now)) {
                    com.earnd.app.alarms.RingRecovery.Decision.RERING -> {
                        ServiceLocator.settings.rawDelete(com.earnd.app.alarms.RingRecovery.KEY)
                        if (!com.earnd.app.alarms.AlarmRingService.start(this@EarndApp, stored!!.kind, stored.id, label, stored.deadline - now)) {
                            com.earnd.app.alarms.AlarmChannels.ensure(this@EarndApp)
                            com.earnd.app.alarms.Ringing.missed(this@EarndApp, label)
                        }
                    }
                    com.earnd.app.alarms.RingRecovery.Decision.MISSED -> {
                        com.earnd.app.alarms.AlarmChannels.ensure(this@EarndApp)
                        com.earnd.app.alarms.Ringing.missed(this@EarndApp, label)
                        ServiceLocator.settings.rawDelete(com.earnd.app.alarms.RingRecovery.KEY)
                    }
                    com.earnd.app.alarms.RingRecovery.Decision.NOOP ->
                        if (raw != null) ServiceLocator.settings.rawDelete(com.earnd.app.alarms.RingRecovery.KEY)
                }
            }.onFailure { Log.e("Earnd", "ring recovery failed", it) }
        }
        appScope.launch { runCatching { ServiceLocator.focus.restore() }.onFailure { Log.e("Earnd", "focus.restore failed", it) } } // finish or re-arm a focus session after restart
        appScope.launch(Dispatchers.IO) { // capture orphans from a force-stop mid-capture; 60s guard spares an in-flight write
            try {
                val keep = ServiceLocator.db.openHelper.writableDatabase.query(
                    "SELECT photoPath FROM habit_checkin WHERE photoPath IS NOT NULL AND photoPath <> ''")
                    .use { c -> buildSet { while (c.moveToNext()) add(java.io.File(c.getString(0)).name) } }
                ServiceLocator.photoStore.sweep(keep, System.currentTimeMillis() - 60_000)
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) { android.util.Log.e("Earnd", "Startup photo sweep failed", e) }
        }
    }
}
