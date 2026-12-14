package com.earnd.app.notify

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.domain.HabitSchedule
import com.earnd.app.domain.TimeBank
import com.earnd.app.domain.minuteOfDay
import com.earnd.app.domain.startOfDay
import com.earnd.app.domain.today
import com.earnd.app.ui.habits.HabitRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Posts the morning nudge and the daily report, then arms the next one. Also re-arms after boot,
 * app update and clock/timezone changes. Reads habits and the ledger; never writes them.
 */
class NotifyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                // The chain re-arms itself, so a failure while posting must not stop it.
                runCatching {
                    when (intent.action) {
                        ACTION_MORNING -> morning(app)
                        ACTION_REPORT -> report(app)
                        ACTION_WIND_DOWN -> windDown(app)
                    }
                }.onFailure { android.util.Log.e("Earnd", "Nudge or report failed", it) }
                runCatching { Notify.init(app) }.onFailure { android.util.Log.e("Earnd", "Re-arming nudge and report failed", it) }
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun todayLines(): List<HabitLine>? {
        val today = ServiceLocator.clock.today()
        val settings = ServiceLocator.settings.current()
        if (quietDay(settings, today.toEpochDay())) return null
        val lump = settings.rewardMode == com.earnd.app.data.entity.RewardMode.ALL_DONE
        // Bonus habits are extras: not listed as missed (the all-done lump-sum mode still counts every habit).
        return ServiceLocator.habitService.daySummary(today).filter { lump || !it.habit.bonus }
            .map { HabitLine(it.habit.name, it.done, it.required) }
    }

    private suspend fun morning(context: Context) {
        val lines = todayLines() ?: return
        val msg = NotifyText.morning(ServiceLocator.clock.today().toEpochDay(), lines) ?: return
        if (!claim(NotifyTimes.KIND_MORNING)) return
        post(context, NotifyChannels.MORNING, NotifyChannels.ID_MORNING, msg)
    }

    private suspend fun report(context: Context) {
        val lines = todayLines() ?: return
        val clock = ServiceLocator.clock
        val since = clock.startOfDay(clock.today())
        val until = clock.startOfDay(clock.today().plusDays(1))
        val today = ServiceLocator.db.ledgerDao().observeSince(since).first()
        val used = usedMinutes(today, since, until)
        val earned = earnedMinutes(today, since, until)
        val raw = (ServiceLocator.db.meterUseDao().sumRawSince(since, until) / 60_000).toInt()
        val kept = keptMinutes(today, since, until)
        val msg = NotifyText.report(lines, used, earned, raw, kept) ?: return
        if (!claim(NotifyTimes.KIND_REPORT)) return
        post(context, NotifyChannels.REPORT, NotifyChannels.ID_REPORT, msg)
    }

    private suspend fun windDown(context: Context) {
        val clock = ServiceLocator.clock
        val s = ServiceLocator.settings.current()
        val today = clock.today()
        if (!WindDown.shouldPost(s, today, clock.minuteOfDay(clock.now()))) return
        val summary = ServiceLocator.habitService.daySummary(today)
        // Bonus habits are extras, as in todayLines: naming one would nag for a habit the day does not need.
        val lump = s.rewardMode == com.earnd.app.data.entity.RewardMode.ALL_DONE
        val open = summary.filter { lump || !it.habit.bonus }.firstOrNull { !it.complete }
            ?: return       // all core habits done: silence, not a "well done"
        if (!claim(NotifyTimes.KIND_WIND_DOWN)) return
        post(context, NotifyChannels.WIND_DOWN, NotifyChannels.ID_WIND_DOWN,
            NotifyText.windDown(WindDown.LEAD_MIN, open.habit.name, HabitRules.nextRewardOfDay(open, s, summary)))
    }

    /** Claims today's slot for [kind] after suppression, before posting: a duplicate delivery posts nothing. */
    private suspend fun claim(kind: String): Boolean = NotifyTimes.firstPost(
        ServiceLocator.settings.rawPutIfAbsent(
            NotifyTimes.postKey(kind, ServiceLocator.clock.today().toEpochDay()), "1",
        ),
    )

    private fun post(context: Context, channel: String, id: Int, msg: NotifyMessage) {
        NotifyChannels.ensure(context)
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) {
            Log.e("Earnd", "Notifications disabled; nudge/report dropped")
            return
        }
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, id, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val n = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.alarms_ic_notification)
            .setColor(context.getColor(R.color.alarms_accent))
            .setContentTitle(msg.title)
            .setContentText(msg.body.lineSequence().first())
            .setStyle(Notification.BigTextStyle().bigText(msg.body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(id, n)
    }

    companion object {
        const val ACTION_MORNING = "com.earnd.app.notify.MORNING"
        const val ACTION_REPORT = "com.earnd.app.notify.REPORT"
        const val ACTION_WIND_DOWN = "com.earnd.app.notify.WIND_DOWN"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val EARN_KINDS = setOf(LedgerKind.EARN_HABIT, LedgerKind.EARN_TASK, LedgerKind.EARN_BONUS,
            LedgerKind.COMEBACK, LedgerKind.UNDO)

        /** A declared day off is silence, like a vacation: no nudge, no report, no accusation (the
         *  alarms already honour it by only vibrating). */
        internal fun quietDay(s: Settings, epochDay: Long): Boolean =
            s.onVacation(epochDay) || s.onOffDay(epochDay)

        /** A session spend and metered app use both count as leisure time; ADJUST refunds net against them.
         *  Period-carry adjustments (sentinel source) are moved balance, not refunds — excluded. */
        internal fun usedMinutes(entries: List<LedgerEntryEntity>, since: Long, until: Long = Long.MAX_VALUE): Int =
            (-entries.filter { it.at >= since && it.at < until && (it.kind == LedgerKind.SPEND || it.kind == LedgerKind.METER || it.kind == LedgerKind.ADJUST) && !(it.kind == LedgerKind.ADJUST && it.sourceId == TimeBank.PERIOD_CARRY_SOURCE_ID) }.sumOf { it.minutes }).coerceAtLeast(0)

        internal fun earnedMinutes(entries: List<LedgerEntryEntity>, since: Long, until: Long = Long.MAX_VALUE): Int =
            entries.filter { it.at >= since && it.at < until && it.kind in EARN_KINDS }.sumOf { it.minutes }

        /** Minutes kept into the reserve today: the report says where some of the waste went. */
        internal fun keptMinutes(entries: List<LedgerEntryEntity>, since: Long, until: Long = Long.MAX_VALUE): Int =
            entries.filter { it.at >= since && it.at < until && it.kind == LedgerKind.RESERVE }.sumOf { it.minutes }
    }
}
