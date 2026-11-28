package app.vex.pet

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings

/**
 * Runs [PhoneAction]s for the visible activity. Risky ones (call, text, silent) ask on screen first.
 * Calls and texts only ever open the dialer / SMS app pre-filled: the user presses call or send.
 */
class PhoneActions(private val a: Activity, private val say: (String) -> Unit, private val askContacts: (() -> Unit) -> Unit) {

    fun run(list: List<PhoneAction>) { list.forEach { act -> if (act.risky) confirm(act) else exec(act) } }

    private fun confirm(act: PhoneAction) {
        val msg = when (act) {
            is PhoneAction.Call -> "Open the phone app ready to call ${act.who}? You press the call button yourself."
            is PhoneAction.Sms -> "Open Messages to ${act.who}" + (if (act.body.isNotBlank()) " with “${act.body.take(120)}”" else "") + "? You press send yourself."
            is PhoneAction.Volume -> "Put the phone on ${act.mode}?"
            else -> "Do it?"
        }
        AlertDialog.Builder(a).setTitle("Check first").setMessage(msg)
            .setPositiveButton("YES") { _, _ -> exec(act) }
            .setNegativeButton("NO") { _, _ -> say("Okay, cancelled.") }.show()
    }

    private fun start(i: Intent, fail: String): Boolean = try { a.startActivity(i); true } catch (_: ActivityNotFoundException) { say(fail); false } catch (_: SecurityException) { say(fail); false }

    fun exec(act: PhoneAction) {
        when (act) {
            is PhoneAction.Torch -> torch(act.on)
            is PhoneAction.Timer -> {
                val i = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, act.seconds)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, act.label).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                if (!start(i, "")) {
                    // no Clock app that takes timers: fall back to my own reminder
                    val app = VexApp.of(a)
                    app.planner.addReminder(System.currentTimeMillis() + act.seconds * 1000L, "⏱ ${act.label} done")
                    Alarms.sync(a); app.changed()
                    say("No Clock app took the timer, so I'll ping you myself when it's done.")
                }
            }
            is PhoneAction.Alarm -> {
                val i = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, act.hour).putExtra(AlarmClock.EXTRA_MINUTES, act.minute)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, act.label).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                if (!start(i, "")) {
                    val app = VexApp.of(a)
                    app.planner.addReminder(act.at, "⏰ ${act.label}"); Alarms.sync(a); app.changed()
                    say("No Clock app took the alarm, so I set a reminder notification instead.")
                }
            }
            is PhoneAction.OpenApp -> openApp(act.name)
            PhoneAction.Battery -> {
                val bm = a.getSystemService(BatteryManager::class.java)
                val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                val charging = bm.isCharging
                say("Battery is at $pct%${if (charging) " and charging" else ""}." + if (pct in 0..15 && !charging) " Feed it. Feed it now." else "")
            }
            is PhoneAction.Volume -> volume(act)
            is PhoneAction.SettingsPanel -> {
                val i = if (act.which == "bluetooth") Intent(Settings.ACTION_BLUETOOTH_SETTINGS) else Intent(Settings.Panel.ACTION_WIFI)
                start(i, "Couldn't open those settings.")
            }
            is PhoneAction.Call -> withNumber(act.who) { num ->
                start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(num ?: ""))), "No phone app found.")
                if (num == null) say("I couldn't find ${act.who} in your contacts, so the dialer is empty.")
            }
            is PhoneAction.Sms -> withNumber(act.who) { num ->
                val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(num ?: ""))).putExtra("sms_body", act.body)
                start(i, "No messaging app found.")
                if (num == null) say("I couldn't find ${act.who} in your contacts. Pick them in Messages.")
            }
        }
    }

    private fun torch(on: Boolean) {
        try {
            val cm = a.getSystemService(CameraManager::class.java)
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                ?: return say("This phone has no torch I can reach.")
            cm.setTorchMode(id, on)
        } catch (e: Exception) { say("Couldn't switch the torch (${e.javaClass.simpleName}). Is the camera in use?") }
    }

    private fun volume(v: PhoneAction.Volume) {
        val am = a.getSystemService(AudioManager::class.java)
        try {
            when {
                v.mode == "silent" || v.mode == "vibrate" -> {
                    val nm = a.getSystemService(NotificationManager::class.java)
                    if (v.mode == "silent" && !nm.isNotificationPolicyAccessGranted) {
                        say("Android only lets me switch to silent with \"Do Not Disturb\" access. I'll open that page: find Vex and allow it, then ask again.")
                        start(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), "Couldn't open that settings page.")
                        return
                    }
                    am.ringerMode = if (v.mode == "silent") AudioManager.RINGER_MODE_SILENT else AudioManager.RINGER_MODE_VIBRATE
                    say(if (v.mode == "silent") "Shh. Phone is on silent." else "Vibrate only.")
                }
                v.mode == "normal" -> { am.ringerMode = AudioManager.RINGER_MODE_NORMAL; say("Sound is back on.") }
                v.delta != 0 -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (v.delta > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); say("Media volume ${if (v.delta > 0) "up" else "down"}.") }
                v.percent != null -> {
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(max * v.percent / 100f), AudioManager.FLAG_SHOW_UI)
                    say("Media volume set to ${v.percent}%.")
                }
                else -> {
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC); val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    say("Media volume is ${cur * 100 / maxOf(1, max)}%.")
                }
            }
        } catch (_: SecurityException) {
            say("Android didn't let me change that. Opening sound settings.")
            start(Intent(Settings.ACTION_SOUND_SETTINGS), "Couldn't open sound settings.")
        }
    }

    private fun openApp(name: String) {
        val n = name.lowercase().trim()
        // a few that have proper system intents
        when (n) {
            "camera" -> if (start(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), "")) return
            "settings" -> if (start(Intent(Settings.ACTION_SETTINGS), "")) return
        }
        val pm = a.packageManager
        val launchers = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val apps = launchers.map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.filter { it.second != a.packageName }
        val pkg = AppMatcher.match(name, apps) ?: return say("I couldn't find an app called \"$name\" on this phone.")
        val i = pm.getLaunchIntentForPackage(pkg) ?: return say("That app can't be opened directly.")
        if (start(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Couldn't open it.")) say("Opening ${apps.first { it.second == pkg }.first}.")
    }

    /** Number typed/said directly, or looked up in contacts (asks for the Contacts permission the first time). */
    private fun withNumber(who: String, then: (String?) -> Unit) {
        val digits = who.filter { it.isDigit() || it == '+' }
        if (digits.length >= 3 && who.count { it.isLetter() } == 0) return then(digits)
        if (a.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            askContacts { then(if (a.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) lookup(who) else null) }
            return
        }
        then(lookup(who))
    }

    private fun lookup(who: String): String? = try {
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(who.trim()))
        a.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY), null, null,
            "${ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY} DESC")?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Exception) { null }
}
