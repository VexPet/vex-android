package app.vex.pet

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/** Schedules reminder + morning check-in alarms with AlarmManager. Exact when allowed, otherwise inexact. */
object Alarms {
    const val ACTION_REMIND = "app.vex.pet.REMIND"
    const val ACTION_SNOOZE = "app.vex.pet.SNOOZE"
    const val ACTION_DONE = "app.vex.pet.DONE"
    const val ACTION_CHECKIN = "app.vex.pet.CHECKIN"
    const val CH_REMIND = "reminders"
    const val CH_CHECKIN = "checkin"
    private const val CHECKIN_REQ = 900_000_001
    const val BACKUP_OFFSET = 500_000_000
    private val scheduledIds = java.util.Collections.synchronizedSet(mutableSetOf<Int>())

    fun canExact(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_REMIND, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply { description = "Reminders you asked Vex for" })
        nm.createNotificationChannel(NotificationChannel(CH_CHECKIN, "Morning check-in", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Daily summary of to-dos and reminders" })
    }

    private fun pi(c: Context, action: String, id: Int): PendingIntent =
        PendingIntent.getBroadcast(c, id, Intent(c, ReminderReceiver::class.java).setAction(action).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /**
     * Exact if allowed. Otherwise two inexact alarms: a 10-minute window (keeps far-off reminders close to time)
     * and a doze-proof backup. Whichever fires first shows it; the planner ignores the second.
     */
    private fun set(c: Context, at: Long, p: PendingIntent, backup: PendingIntent?) {
        val am = c.getSystemService(AlarmManager::class.java)
        try {
            if (canExact(c)) { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p); backup?.let { am.cancel(it) }; return }
        } catch (_: SecurityException) { }
        am.setWindow(AlarmManager.RTC_WAKEUP, at, 10 * 60_000L, p)
        backup?.let { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, it) }
    }

    /** (Re)schedule everything from the planner. Stale alarms are harmless: the receiver re-checks the planner. */
    fun sync(c: Context) {
        val app = VexApp.of(c); val planner = app.planner
        val now = System.currentTimeMillis()
        val live = planner.upcoming().map { it.id }.toSet()
        // Cancel alarms for reminders that were edited or deleted, so they don't wake the phone for nothing.
        (scheduledIds - live).forEach { cancel(c, it) }
        scheduledIds.clear(); scheduledIds += live
        for (r in planner.upcoming()) set(c, if (r.at <= now) now + 3_000 else r.at, pi(c, ACTION_REMIND, r.id), pi(c, ACTION_REMIND, BACKUP_OFFSET + r.id))
        val am = c.getSystemService(AlarmManager::class.java)
        val cp = pi(c, ACTION_CHECKIN, CHECKIN_REQ)
        if (planner.checkinOn) set(c, planner.nextCheckin(now), cp, null) else am.cancel(cp)
        planner.dirty = false
    }

    fun cancel(c: Context, id: Int) {
        val am = c.getSystemService(AlarmManager::class.java)
        am.cancel(pi(c, ACTION_REMIND, id)); am.cancel(pi(c, ACTION_REMIND, BACKUP_OFFSET + id))
    }

    fun openAppIntent(c: Context, tab: Int): PendingIntent = PendingIntent.getActivity(c, 7000 + tab,
        Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, tab),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = VexApp.of(c); val planner = app.planner
        val id = i.getIntExtra("id", -1).let { if (it >= Alarms.BACKUP_OFFSET && it < 900_000_000) it - Alarms.BACKUP_OFFSET else it }
        val nm = c.getSystemService(NotificationManager::class.java)
        Alarms.channels(c)
        when (i.action) {
            Alarms.ACTION_REMIND -> {
                val r = planner.fire(id) ?: return
                val late = System.currentTimeMillis() - r.at > 5 * 60_000
                NotificationCompatLite.show(c, nm, id, Alarms.CH_REMIND, "${app.store.state.name}: reminder", (if (late) "(missed earlier) " else "") + r.text,
                    Alarms.openAppIntent(c, MainActivity.TAB_PLAN),
                    listOf("Snooze 10 min" to Alarms.ACTION_SNOOZE, "Done" to Alarms.ACTION_DONE), id)
                app.changed()
            }
            Alarms.ACTION_SNOOZE -> { nm.cancel(id); planner.snooze(id); Alarms.sync(c); app.changed() }
            Alarms.ACTION_DONE -> nm.cancel(id)
            Alarms.ACTION_CHECKIN -> {
                val now = System.currentTimeMillis()
                if (planner.checkinOn && (planner.open().isNotEmpty() || planner.today(now).isNotEmpty())) {
                    NotificationCompatLite.show(c, nm, 900_000_002, Alarms.CH_CHECKIN, "Morning! ${app.store.state.name} here",
                        planner.summary(now), Alarms.openAppIntent(c, MainActivity.TAB_PLAN), emptyList(), 0)
                }
                Alarms.sync(c) // schedules tomorrow's
            }
        }
    }
}

/** Re-arms alarms after a reboot, an app update, or a clock/time-zone change. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, "android.intent.action.TIME_SET",
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> Alarms.sync(c)
        }
    }
}
