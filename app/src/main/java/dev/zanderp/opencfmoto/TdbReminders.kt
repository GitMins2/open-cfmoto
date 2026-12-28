// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real phone notifications for the web UI: insurance, inspection, tyre pressure (on their date) and
 * the most urgent job after a ride. The page works out the whole list and sends it on every change
 * ([update]); this keeps it, sets one alarm for the next date and shows what is due. Nothing exact is
 * needed, so no "exact alarm" permission: Android may deliver a few minutes late.
 */
object TdbReminders {
    private const val PREFS = "tdb_reminders"
    private const val KEY = "list"
    private const val CHANNEL = "tdb_reminders"
    private const val LATE_MS = 3L * 24 * 3600 * 1000
    const val ACTION_DUE = "dev.zanderp.opencfmoto.REMINDER_DUE"

    internal class Item(val id: String, val at: Long, val title: String, val text: String)

    /** [json]: `[{"id":"assur30","at":ms,"title":…,"text":…}, …]`, future dates only. Replaces the old list. */
    fun update(context: Context, json: String) {
        if (json.length > 20_000) return
        prefs(context).edit().putString(KEY, write(read(json))).apply()
        arm(context)
    }

    /** The alarm rang, the phone restarted or the app was updated: show what is due, wait for the next. */
    fun check(context: Context, now: Long = System.currentTimeMillis()) {
        val (due, later) = read(prefs(context).getString(KEY, "") ?: "").partition { it.at <= now + 60_000 }
        prefs(context).edit().putString(KEY, write(later)).apply()
        // After days with the phone off, an old reminder is noise: the page shows it anyway.
        due.filter { now - it.at < LATE_MS }.forEach { show(context, it.id, it.title, it.text) }
        arm(context)
    }

    /** False when the rider (or Android) blocks our notifications: the page then says so. */
    fun allowed(context: Context): Boolean = try {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).areNotificationsEnabled()
    } catch (_: Exception) {
        true
    }

    fun show(context: Context, id: String, title: String, text: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.tdb_reminders_channel), NotificationManager.IMPORTANCE_DEFAULT),
            )
            val open = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            nm.notify(
                id.trimEnd { it.isDigit() }, 4208, // the 30-day, 7-day and same-day notices of one item replace each other
                Notification.Builder(context, CHANNEL)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setContentIntent(PendingIntent.getActivity(context, 0, open, FLAGS))
                    .setAutoCancel(true)
                    .build(),
            )
        } catch (e: Exception) {
            LogBus.log("[TDB] reminder: $e")
        }
    }

    private fun arm(context: Context) {
        try {
            val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val ring = PendingIntent.getBroadcast(
                context, 0, Intent(context, TdbReminderReceiver::class.java).setAction(ACTION_DUE), FLAGS,
            )
            val next = read(prefs(context).getString(KEY, "") ?: "").minOfOrNull { it.at }
            if (next == null) alarms.cancel(ring) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, ring)
        } catch (e: Exception) {
            LogBus.log("[TDB] reminder alarm: $e")
        }
    }

    internal fun read(json: String): List<Item> = try {
        val a = JSONArray(json.ifEmpty { "[]" })
        (0 until minOf(a.length(), 20)).mapNotNull { a.optJSONObject(it) }
            .map { Item(it.optString("id"), it.optLong("at"), it.optString("title").take(80), it.optString("text").take(160)) }
            .filter { it.id.isNotEmpty() && it.at > 0 && it.title.isNotEmpty() }
    } catch (_: Exception) {
        emptyList()
    }

    private fun write(items: List<Item>): String {
        val a = JSONArray()
        items.forEach { a.put(JSONObject().put("id", it.id).put("at", it.at).put("title", it.title).put("text", it.text)) }
        return a.toString()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
}

/** Alarm, phone restart, app update. Other actions are ignored. */
class TdbReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            TdbReminders.ACTION_DUE, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED ->
                TdbReminders.check(context.applicationContext)
        }
    }
}
