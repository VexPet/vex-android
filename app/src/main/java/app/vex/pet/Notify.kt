package app.vex.pet

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** Plain-framework notification helper (the app has no AndroidX). */
object NotificationCompatLite {
    fun show(c: Context, nm: NotificationManager, id: Int, channel: String, title: String, text: String,
             tap: PendingIntent, actions: List<Pair<String, String>>, extraId: Int) {
        if (!nm.areNotificationsEnabled()) return
        val b = Notification.Builder(c, channel)
            .setSmallIcon(R.drawable.ic_stat_vex)
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(tap).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
        actions.forEachIndexed { i, (label, action) ->
            val pi = PendingIntent.getBroadcast(c, extraId * 4 + i + 1,
                Intent(c, ReminderReceiver::class.java).setAction(action).putExtra("id", extraId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null, label, pi).build())
        }
        nm.notify(id, b.build())
    }
}
