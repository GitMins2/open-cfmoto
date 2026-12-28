// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

/**
 * Weather where the phone is, from MET Norway (api.met.no): free, also for a paid app, as long as we
 * name ourselves (User-Agent, see [AppHttp]), credit them and do not ask too often.
 * The position is rounded to about 1 km before it leaves the phone.
 */
object TdbWeather {
    private const val HOST = "api.met.no"
    private const val FRESH_MS = 30 * 60_000L
    private const val RETRY_MS = 3 * 60_000L

    /**
     * Last answer for the page: `{"c":12,"k":"rain","n":false,"mm":0.4,"w":18,"h":[…],"at":ms}`, or
     * `{"err":"perm"}`. `w` is the wind in km/h, `h` the coming hours as `[start ms,°C,mm,km/h,kind]`.
     */
    @Volatile var json: String = ""
        private set

    @Volatile private var okAt = 0L
    @Volatile private var triedAt = 0L
    @Volatile private var busy = false

    /** Call often: it only goes online when the last answer is old. Works on its own thread. */
    fun refresh(context: Context, now: Long = System.currentTimeMillis()) {
        if (busy || now - okAt < FRESH_MS || now - triedAt < RETRY_MS) return
        val app = context.applicationContext
        if (app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            json = JSONObject().put("err", "perm").toString()
            return
        }
        busy = true
        triedAt = now
        Thread({
            try {
                val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                val here = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                    .mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: Exception) { null } }
                    .maxByOrNull { it.time }
                if (here != null) {
                    json = parse(AppHttp.getText(url(here.latitude, here.longitude)), now)
                    okAt = now
                }
            } catch (e: Exception) {
                LogBus.log("[TDB] weather: $e") // no network on the road: the page keeps the last answer
            } finally {
                busy = false
            }
        }, "tdb-weather").start()
    }

    internal fun url(lat: Double, lon: Double): String =
        String.format(Locale.US, "https://%s/weatherapi/locationforecast/2.0/compact?lat=%.2f&lon=%.2f", HOST, lat, lon)

    /** A "locationforecast/2.0/compact" answer: now, and the next hours. Throws if it is not one. */
    internal fun parse(body: String, now: Long): String {
        val series = JSONObject(body).getJSONObject("properties").getJSONArray("timeseries")
        val data = series.getJSONObject(0).getJSONObject("data")
        val details = data.getJSONObject("instant").getJSONObject("details")
        val temp = details.getDouble("air_temperature")
        val next = data.optJSONObject("next_1_hours")
        val symbol = next?.optJSONObject("summary")?.optString("symbol_code").orEmpty()
        return JSONObject()
            .put("c", Math.round(temp).toInt())
            .put("k", kind(symbol))
            .put("n", symbol.endsWith("_night"))
            .put("mm", next?.optJSONObject("details")?.optDouble("precipitation_amount", 0.0) ?: 0.0)
            .put("w", kmh(details))
            .put("h", hours(series))
            .put("at", now)
            .toString()
    }

    private fun kmh(details: JSONObject): Int = Math.round(details.optDouble("wind_speed", 0.0) * 3.6).toInt()

    /** The hourly part of the forecast, twelve steps at most. A step we cannot read is left out. */
    private fun hours(series: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 1 until minOf(series.length(), 13)) {
            try {
                val step = series.getJSONObject(i)
                val data = step.getJSONObject("data")
                val details = data.getJSONObject("instant").getJSONObject("details")
                val next = data.optJSONObject("next_1_hours") ?: break // further away the steps are 6 hours long
                out.put(
                    JSONArray()
                        .put(Instant.parse(step.optString("time")).toEpochMilli())
                        .put(Math.round(details.getDouble("air_temperature")).toInt())
                        .put(next.optJSONObject("details")?.optDouble("precipitation_amount", 0.0) ?: 0.0)
                        .put(kmh(details))
                        .put(kind(next.optJSONObject("summary")?.optString("symbol_code").orEmpty())),
                )
            } catch (_: Exception) {
            }
        }
        return out
    }

    /** MET Norway symbol ("lightrainshowers_day") → one of the page's pictures. */
    internal fun kind(symbol: String): String = when {
        "thunder" in symbol -> "storm"
        "snow" in symbol || "sleet" in symbol -> "snow"
        "rain" in symbol -> "rain"
        symbol.startsWith("fog") -> "fog"
        symbol.startsWith("cloudy") -> "cloud"
        symbol.startsWith("partlycloudy") || symbol.startsWith("fair") -> "part"
        else -> "clear"
    }
}
