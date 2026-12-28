// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * Keeps the shared [TripRecorder] aligned with whatever ride surface is live:
 *  - Android Auto projection ([Phase.STREAMING]), and/or
 *  - the built-in map UI on the dash / phone ([mapUiLive]), and/or
 *  - our own dashboard on the bike ([TdbState.dashLive]) or a trip started by hand ([manual]).
 *
 * Same store, same min-distance filter, same idle split as a projected AA ride — so Map / GPX / Nav
 * journeys show up next to AA rides in Saved trips. Honour Setup ▸ *Log trips automatically*.
 */
object TripAutoLog {
    /** True while [GpxDashUi] is bound (Presentation or in-app map). Cleared on [GpxDashUi.release]. */
    @Volatile var mapUiLive: Boolean = false
        private set

    /** The rider started a trip by hand from our screen: keep recording until they stop it. */
    @Volatile var manual: Boolean = false
        private set

    /** The rider pressed Stop while the bike is connected: do not restart until it disconnects. */
    @Volatile private var held: Boolean = false

    private const val FORGOTTEN_MS = 20 * 60_000L

    /** "ok", or why recording could not start: "perm" (no location permission), "gps" (GPS off), "err". */
    fun startManual(context: Context): String {
        val app = context.applicationContext
        val rec = TripLogger.get(app)
        if (!rec.recording) {
            if (app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) return "perm"
            if (!rec.gpsAvailable()) return "gps"
            if (!rec.start()) return "err"
        }
        manual = true
        held = false
        return "ok"
    }

    /** Something is on the bike's screen: rides are recorded without asking. */
    private fun live() = ConnectionState.phase == Phase.STREAMING || mapUiLive || TdbState.dashLive

    fun stopManual() {
        manual = false
        held = live()
        TripLogger.current?.let { if (it.recording) it.stopAndSave() }
    }

    /** A trip started by hand and forgotten: the bike has not moved for 20 minutes. Saves it and frees the GPS. */
    fun stopIfForgotten(context: Context) {
        if (!manual || (TripLogger.current?.snapshot()?.idleMs ?: 0L) < FORGOTTEN_MS) return
        manual = false
        sync(context)
        LogBus.log("[trip] stopped by itself after 20 minutes without moving")
    }

    fun setMapUiLive(context: Context, live: Boolean) {
        mapUiLive = live
        sync(context)
    }

    /**
     * Start recording when a ride surface is up; stop+save when none are. Safe to call often
     * (AA watchdog tick, map bind/release, session teardown).
     */
    fun sync(context: Context) {
        val app = context.applicationContext
        if (!AppSettings.logTrips(app) && !manual) {
            val rec = TripLogger.current
            if (rec != null && rec.recording) rec.stopAndSave()
            return
        }
        val live = live()
        if (!live) held = false
        if (held && live && !manual) return
        val shouldRecord = live || manual
        val rec = TripLogger.get(app)
        if (shouldRecord) {
            if (!rec.recording && rec.start()) {
                val via = when {
                    ConnectionState.phase == Phase.STREAMING && mapUiLive -> "AA + map"
                    mapUiLive -> "map"
                    else -> "AA"
                }
                LogBus.log("[trip] auto-logging this ride ($via)")
            }
        } else if (rec.recording) {
            rec.stopAndSave()
        }
    }
}
