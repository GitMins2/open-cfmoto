// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-30).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Fuel prices around a place, from the French State's open data ("Prix des carburants en France, flux
 * instantané v2", Licence Ouverte): free, no key, renewed every ten minutes or so by the stations'
 * own declarations. Asked for only when the rider opens the map. The place is rounded to about 1 km
 * before it leaves the phone. Outside France the answer is an empty list: the page then shows the
 * stations of the map, without prices.
 */
object TdbFuel {
    private const val HOST = "data.economie.gouv.fr"
    private const val DATASET =
        "https://$HOST/api/explore/v2.1/catalog/datasets/prix-des-carburants-en-france-flux-instantane-v2/records"
    /** What a petrol motorcycle can use; the names are those of the State's file. */
    internal val FUELS = listOf("e10", "sp98", "sp95", "e85")
    private val FIELDS = (
        listOf("id", "adresse", "ville", "geom", "latitude", "longitude", "horaires_automate_24_24") +
            FUELS.flatMap { listOf("${it}_prix", "${it}_maj") }
        ).joinToString(",")
    /** The most the service gives in one answer. */
    private const val MAX = 100
    private const val FRESH_MS = 10 * 60_000L

    private val worker = Executors.newSingleThreadExecutor { job -> Thread(job, "tdb-fuel").apply { isDaemon = true } }
    private var lastPlace = ""
    private var lastJson = ""
    private var lastAt = 0L

    /** [answer] gets `{"la":…,"lo":…,"l":[…]}` or `{"err":"net"}`, on the worker's thread. */
    fun ask(lat: Double, lon: Double, answer: (String) -> Unit) {
        if (lat !in -85.0..85.0 || lon !in -180.0..180.0) return
        worker.execute { answer(around(lat, lon, System.currentTimeMillis())) }
    }

    internal fun around(lat: Double, lon: Double, now: Long): String {
        val place = String.format(Locale.US, "%.2f %.2f", lon, lat)
        if (place == lastPlace && now - lastAt in 0 until FRESH_MS) return lastJson
        return try {
            var body = fetch(place, 12)
            val found = JSONObject(body).optInt("total_count", 0)
            // In a big city there are more than one answer can hold: look closer. In the country, look further.
            if (found > MAX) body = fetch(place, 5) else if (found < 6) body = fetch(place, 35)
            val json = parse(body, lat, lon)
            lastPlace = place
            lastJson = json
            lastAt = now
            json
        } catch (e: Exception) {
            LogBus.log("[TDB] fuel prices: $e")
            """{"err":"net"}"""
        }
    }

    private fun fetch(place: String, km: Int): String = try {
        AppHttp.getText(url(place, km, true), readTimeoutMs = 15_000)
    } catch (e: AppHttp.HttpError) {
        // A field was renamed in the State's file: ask for everything and take what we recognise.
        if (e.code != 400) throw e
        AppHttp.getText(url(place, km, false), readTimeoutMs = 20_000)
    }

    internal fun url(place: String, km: Int, short: Boolean): String =
        "$DATASET?limit=$MAX&where=" + AppHttp.encode("within_distance(geom, geom'POINT($place)', ${km}km)") +
            if (short) "&select=" + AppHttp.encode(FIELDS) else ""

    /** Throws if this is not an answer of the service. A station without place or without any price is left out. */
    internal fun parse(body: String, lat: Double, lon: Double): String {
        val rows = JSONObject(body).getJSONArray("results")
        val list = JSONArray()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val geom = row.optJSONObject("geom")
            val la = number(geom?.opt("lat")) ?: number(row.opt("latitude"))?.let { if (it > 90 || it < -90) it / 100_000 else it } ?: continue
            val lo = number(geom?.opt("lon")) ?: number(row.opt("longitude"))?.let { if (it > 180 || it < -180) it / 100_000 else it } ?: continue
            if (la !in -85.0..85.0 || lo !in -180.0..180.0) continue
            val prices = JSONObject()
            for (fuel in FUELS) {
                val price = number(row.opt("${fuel}_prix")) ?: continue
                if (price in 0.3..6.0) prices.put(fuel, JSONArray().put(price).put(moment(row.optString("${fuel}_maj"))))
            }
            if (prices.length() == 0) continue
            list.put(
                JSONObject()
                    .put("id", row.opt("id")?.toString().orEmpty().ifEmpty { "$la,$lo" })
                    .put("la", la)
                    .put("lo", lo)
                    .put("a", tidy(row.optString("adresse")))
                    .put("v", tidy(row.optString("ville")))
                    .put("h24", row.optString("horaires_automate_24_24").equals("oui", ignoreCase = true))
                    .put("p", prices),
            )
        }
        return JSONObject().put("la", lat).put("lo", lon).put("l", list).toString()
    }

    private fun number(value: Any?): Double? = when (value) {
        is Number -> value.toDouble()
        is String -> value.trim().replace(',', '.').toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }

    /** "2026-12-30T07:52:00+00:00", or the same without its zone. 0 when it cannot be read. */
    internal fun moment(text: String): Long {
        val t = text.trim().replace(' ', 'T')
        if (t.length < 16) return 0
        return try {
            OffsetDateTime.parse(t).toInstant().toEpochMilli()
        } catch (_: Exception) {
            try {
                Instant.parse(t).toEpochMilli()
            } catch (_: Exception) {
                try { LocalDateTime.parse(t).atZone(ZoneId.of("Europe/Paris")).toInstant().toEpochMilli() } catch (_: Exception) { 0 }
            }
        }
    }

    /** Stations write their address in capitals, in small letters, or both: "12 RUE DU PORT" becomes "12 Rue du Port". */
    internal fun tidy(text: String): String {
        if (text == "null") return ""
        val small = setOf("de", "du", "des", "la", "le", "les", "et", "a", "au", "aux", "en", "sur", "sous", "d", "l")
        val words = text.trim().replace(Regex("\\s+"), " ").lowercase(Locale.FRENCH).split(" ")
        return words.mapIndexed { i, w ->
            if (i > 0 && w in small) w
            else if (Regex("[a-z]{1,2}\\.?\\d+[a-z]?").matches(w)) w.uppercase(Locale.FRENCH) // D617, N7, RN20
            else Regex("(^|[-'’])(\\p{L})").replace(w) { it.groupValues[1] + it.groupValues[2].uppercase(Locale.FRENCH) }
        }.joinToString(" ").take(60)
    }
}
