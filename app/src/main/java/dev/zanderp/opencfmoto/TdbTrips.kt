// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real rides for the web UI (assets/tdb/index.html): the saved trips of the original recorder
 * ([TripStore]) as a short list without the GPS track, and the ride being recorded right now
 * ([TripRecorder.snapshot]). The page works out the week, the totals and the odometer from the list.
 */
object TdbTrips {
    /** Without a position for this long (tunnel, GPS switched off), the page shows no speed rather than an old one. */
    private const val FIX_LOST_MS = 5_000L

    private class Ride(val start: Long, val km: Double, val minutes: Double, val maxKmh: Int)

    /**
     * A saved trip never changes, and reading one parses its whole GPS track: keep the summaries, here
     * and in a small preferences file, so that opening the app stays quick after hundreds of rides.
     */
    private val cache = HashMap<String, Ride>()
    private var loaded = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("tdb_trips", Context.MODE_PRIVATE)

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        for ((id, text) in prefs(context).all) {
            val f = (text as? String)?.split("|") ?: continue
            if (f.size != 4) continue
            cache[id] = Ride(f[0].toLongOrNull() ?: continue, f[1].toDoubleOrNull() ?: continue,
                f[2].toDoubleOrNull() ?: continue, f[3].toIntOrNull() ?: continue)
        }
    }

    private fun store(context: Context) {
        val edit = prefs(context).edit().clear()
        for ((id, r) in cache) edit.putString(id, "${r.start}|${r.km}|${r.minutes}|${r.maxKmh}")
        edit.apply()
    }

    /** For tests: as after the app was closed and opened again. */
    @Synchronized
    internal fun forgetMemory() { cache.clear(); loaded = false }

    /** `[{"id":…,"t":start ms,"km":…,"min":…,"max":…}, …]`. Reads files: call it off the main thread. */
    @Synchronized
    fun listJson(context: Context): String {
        val ids = TripStore.ids(context)
        load(context)
        var changed = cache.keys.retainAll(ids.toSet())
        val out = JSONArray()
        for (id in ids) {
            val ride = cache[id] ?: TripStore.get(context, id)?.let { trip ->
                Ride(trip.start, trip.distanceKm, trip.movingTimeMs / 60_000.0, trip.maxKmh)
                    .also { cache[id] = it; changed = true }
            } ?: continue
            if (ride.km.isNaN() || ride.km.isInfinite()) continue
            out.put(
                JSONObject().put("id", id).put("t", ride.start).put("km", ride.km)
                    .put("min", ride.minutes).put("max", ride.maxKmh),
            )
        }
        if (changed) store(context)
        return out.toString()
    }

    /**
     * Track of one saved trip as `[[lat,lon],…]`, thinned to what a drawing on a phone needs. Reads a
     * file: call it off the main thread.
     */
    fun trackJson(context: Context, id: String): String {
        if (id.isEmpty() || !id.all { it.isDigit() }) return "[]" // the id is a file name
        val points = TripStore.get(context, id)?.points ?: return "[]"
        val out = JSONArray()
        for (p in thin(points)) out.put(JSONArray().put(Math.round(p.lat * 1e5) / 1e5).put(Math.round(p.lon * 1e5) / 1e5))
        return out.toString()
    }

    /**
     * Douglas-Peucker: drops the points that do not change the shape by more than 1/800 of its size.
     * With an explicit stack, because a long ride has thousands of points.
     */
    internal fun thin(points: List<TrackPoint>): List<TrackPoint> {
        if (points.size < 3) return points
        val k = Math.cos(Math.toRadians(points[0].lat))
        val x = DoubleArray(points.size) { points[it].lon * k }
        val y = DoubleArray(points.size) { points[it].lat }
        val size = maxOf(x.max() - x.min(), y.max() - y.min())
        val limit = size / 800
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(0, points.size - 1))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            val dx = x[b] - x[a]
            val dy = y[b] - y[a]
            val length = Math.hypot(dx, dy)
            var far = -1
            var best = limit
            for (i in a + 1 until b) {
                val d = if (length == 0.0) Math.hypot(x[i] - x[a], y[i] - y[a])
                    else Math.abs(dy * (x[i] - x[a]) - dx * (y[i] - y[a])) / length
                if (d > best) { best = d; far = i }
            }
            if (far > 0) {
                keep[far] = true
                stack.addLast(intArrayOf(a, far))
                stack.addLast(intArrayOf(far, b))
            }
        }
        val kept = points.filterIndexed { i, _ -> keep[i] }
        val step = Math.ceil(kept.size / 900.0).toInt()
        return if (step <= 1) kept else kept.filterIndexed { i, _ -> i % step == 0 || i == kept.size - 1 }
    }

    /** The ride in progress, or `{"rec":false}`. Cheap: safe to call from the main thread. */
    fun liveJson(): String {
        val s = TripLogger.current?.snapshot()
        if (s == null || !s.recording) return JSONObject().put("rec", false).toString()
        val km = s.distanceMeters / 1000.0
        val hours = s.movingTimeMs / 3_600_000.0
        return JSONObject()
            .put("rec", true)
            .put("start", s.startedAt)
            .put("fix", s.hasFix && s.fixAgeMs < FIX_LOST_MS)
            .put("kmh", s.speedKmh)
            .put("km", km)
            .put("min", s.movingTimeMs / 60_000.0)
            .put("avg", if (hours > 0) km / hours else 0.0)
            .put("max", (s.maxSpeedMs * 3.6f).toInt())
            .toString()
    }
}
