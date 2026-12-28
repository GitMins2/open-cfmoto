// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Keeps the GPS running while a ride is being recorded with the phone locked or in a pocket.
 *
 * Without a foreground service Android stops location updates shortly after the app leaves the
 * screen, and the ride would be cut short. This service records nothing itself: the shared
 * [TripRecorder] does. It only shows "ride in progress" with a Stop button. Always started from our
 * own screen, so it is allowed to use location ("while in use" is enough, no background permission).
 */
class TripService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private val watch = object : Runnable {
        override fun run() {
            TripAutoLog.stopIfForgotten(applicationContext)
            main.postDelayed(this, 60_000L)
        }
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacks(watch)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            TripAutoLog.stopManual()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            running = true
            main.removeCallbacks(watch)
            main.postDelayed(watch, 60_000L)
        } catch (e: Exception) {
            // Recording goes on while the app is on screen; only the background part is lost.
            LogBus.log("[trip] background recording unavailable: $e")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.tdb_trip_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val stop = Intent(this, TripService::class.java).setAction(ACTION_STOP)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.tdb_trip_title))
            .setContentText(getString(R.string.tdb_trip_text))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, flags))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stop),
                    getString(R.string.tdb_trip_stop),
                    PendingIntent.getService(this, 1, stop, flags),
                ).build(),
            )
            .build()
    }

    companion object {
        /** True once Android accepted the service, until it is destroyed. */
        @Volatile var running = false
            private set

        private const val CHANNEL_ID = "tdb_trip"
        private const val NOTIF_ID = 4207
        private const val ACTION_STOP = "dev.zanderp.opencfmoto.TRIP_STOP"

        /** Call while our screen is visible. A plain startService: it cannot crash if stopped at once. */
        fun start(context: Context) {
            try {
                context.startService(Intent(context, TripService::class.java))
            } catch (e: Exception) {
                LogBus.log("[trip] service not started: $e")
            }
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, TripService::class.java)) } catch (_: Exception) {}
        }
    }
}
