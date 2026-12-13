package com.earnd.app.alarms

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import com.earnd.app.R
import com.earnd.app.alarms.AlarmKeys.putOwner
import com.earnd.app.data.entity.OwnerKind
import java.time.Instant
import java.time.ZoneId
import java.util.Date

/** Heads-up reminder shown at an "offset before" time. Replaced per item, cleared when done. */
internal object UpcomingNotifier {
    fun show(context: Context, kind: OwnerKind, id: Long, label: String, dueAt: Long, silent: Boolean, needsApp: Boolean = false, nagCount: Int = 0) {
        AlarmChannels.ensure(context)
        val time = DateFormat.getTimeFormat(context).format(Date(dueAt))
        val epochDay = Instant.ofEpochMilli(dueAt).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
        // Photo, focus and amount habits cannot be completed from the shade: the action opens their check-in flow.
        val done = if (needsApp && kind == OwnerKind.HABIT) {
            PendingIntent.getActivity(
                // Request code 0 is safe: checkIn() carries a per-habit data URI (earnd://checkin?habitId=),
                // so PendingIntents for two habits are never equal.
                context, 0, com.earnd.app.blocking.BlockingIntents.checkIn(context, id),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else PendingIntent.getBroadcast(
            context, 0,
            Intent(context, DoneActionReceiver::class.java).setAction(AlarmKeys.ACTION_DONE)
                .setData(AlarmKeys.uri(kind, id, "done-upcoming")).putOwner(kind, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, AlarmChannels.UPCOMING_V2)
            .setSmallIcon(R.drawable.alarms_ic_notification)
            .setColor(context.getColor(R.color.alarms_accent))
            .setContentTitle(label)
            .setContentText(NagCopy.upcomingLine(epochDay, nagCount) + " " + context.getString(R.string.alarms_upcoming_text, time))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setSilent(silent)
            .setAutoCancel(true)
            .setTimeoutAfter((dueAt - System.currentTimeMillis()).coerceAtLeast(60_000L))
            .addAction(0, context.getString(R.string.alarms_done_action, PendingNotifier.ellipsize(label, 22)), done)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(upcomingTag(kind, id), 0, n)
    }

    fun cancel(context: Context, kind: OwnerKind, id: Long) =
        context.getSystemService(NotificationManager::class.java).cancel(upcomingTag(kind, id), 0)

    /**
     * Notification tag for one item's heads-up. Tags are opaque strings, so there is no numeric band to
     * overflow: Room autoincrement ids are unbounded, and an int formula would let task 10 000 overwrite
     * habit 0's reminder. The id slot stays 0.
     */
    internal fun upcomingTag(kind: OwnerKind, id: Long): String = "${kind.name}:$id"
}
