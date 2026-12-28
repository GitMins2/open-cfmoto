// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import java.io.File
import java.util.concurrent.Executors

/**
 * Safety copy of the ride being recorded. The recorder keeps the ride in memory until it ends, so a
 * crash or an app killed by Android would lose it, and its kilometres. The copy is written every two
 * minutes on its own thread, removed when the ride is saved, and turned into a saved trip at the next
 * start if it is still there. One thread for everything: a late write can never follow the removal.
 */
object TripCheckpoint {
    private val io = Executors.newSingleThreadExecutor()

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "trajet-en-cours.json")

    fun write(ctx: Context, trip: Trip) = io.execute {
        try {
            val part = File(file(ctx).path + ".part")
            part.writeText(TripStore.encode(trip))
            if (!part.renameTo(file(ctx))) part.delete()
        } catch (e: Exception) {
            LogBus.log("[trip] safety copy: $e")
        }
    }

    fun clear(ctx: Context) = io.execute { file(ctx).delete() }

    /** Same id as the ride itself: recovering one that was saved after all changes nothing. */
    fun recover(ctx: Context) {
        val f = file(ctx)
        if (!f.exists()) return
        val trip = TripStore.parse(f)
        if (trip != null && trip.id.isNotEmpty() && TripStore.get(ctx, trip.id) == null) {
            TripStore.save(ctx, trip)
            LogBus.log("[trip] recovered a ride cut short: ${trip.distanceText()}")
        }
        f.delete()
    }
}
