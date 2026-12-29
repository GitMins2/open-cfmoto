// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.webkit.WebResourceResponse
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.Semaphore
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Map data for the web dashboard. The page asks for `https://tuiles.motiq.invalid/14/x/y.pbf`, an
 * address that does not exist; both WebViews hand it to [intercept], which answers from the phone's own
 * store or fetches the tile with [AppHttp]. That way it goes out over mobile data (while the phone is on
 * the bike's Wi-Fi, a WebView alone has no internet) and carries our User-Agent.
 *
 * Vector tiles come from OpenFreeMap (free, no key, commercial use allowed; attribution shown by the
 * page). Only what the screen needs is asked for: a tile at a time around the rider and along the road
 * ahead, or a dozen at a small scale behind a saved ride; never a whole area in advance. If that service does not answer, the page falls back on `z/x/y.png`,
 * pictures from OpenStreetMap: their rules only allow light use, so they are the exception.
 */
object TdbTiles {
    const val PREFIX = "https://tuiles.motiq.invalid/"
    /** Cover of the track being played, kept in memory by [TdbMedia]. */
    private const val COVER = PREFIX + "pochette/"
    /** Arrow of the next turn, from Google Maps, kept in memory by [TdbNav]. */
    private const val ARROW = PREFIX + "fleche/"

    /** Says where the tiles are this week: the address changes with each new map of the world. */
    private const val CATALOGUE = "https://tiles.openfreemap.org/planet"
    private const val HOST = "https://tiles.openfreemap.org/"
    private const val DAY_MS = 24L * 3600 * 1000
    private const val ADDRESS_FRESH_MS = DAY_MS
    private const val VECTOR_FRESH_MS = 30 * DAY_MS
    private const val PICTURE_FRESH_MS = 14 * DAY_MS
    /** 14 for the map around the rider (the finest there is), less for the map behind a whole ride. */
    private val VECTOR_ZOOMS = 6..14

    private const val MAX_VECTOR_PACKED = 2_000_000
    private const val MAX_VECTOR = 8_000_000
    private const val MAX_PICTURE = 300_000
    private const val STORE_VECTOR = 80_000_000L
    private const val STORE_PICTURES = 40_000_000L

    private val PATH = Regex("""(\d{1,2})/(\d{1,7})/(\d{1,7})\.(pbf|png)""")
    private val trimmed = HashSet<String>()
    /** Both pages ask at the same time: never more than four requests to the tile server at once. */
    private val slots = Semaphore(4)

    /** A page opened from the app's own files may only read an answer that says so. */
    private val HEADERS = mapOf("Access-Control-Allow-Origin" to "*")

    internal class Tile(val z: Int, val x: Int, val y: Int, val vector: Boolean)

    /** Null when the request is not for us. Called on WebView's own thread: it may wait for the network. */
    fun intercept(context: Context, address: String): WebResourceResponse? {
        if (!address.startsWith(PREFIX)) return null
        if (address.startsWith(COVER)) {
            val picture = TdbMedia.cover(address.removePrefix(COVER).removeSuffix(".jpg"))
            return if (picture != null) answer("image/jpeg", picture) else missing()
        }
        if (address.startsWith(ARROW)) {
            val picture = TdbNav.arrow(address.removePrefix(ARROW).removeSuffix(".png"))
            return if (picture != null) answer("image/png", picture) else missing()
        }
        val tile = parse(address) ?: return missing()
        val bytes = if (tile.vector) vector(context, tile) else picture(context, tile)
        return if (bytes == null) missing() else answer(if (tile.vector) "application/x-protobuf" else "image/png", bytes)
    }

    private fun answer(type: String, bytes: ByteArray) =
        WebResourceResponse(type, null, 200, "OK", HEADERS, ByteArrayInputStream(bytes))

    private fun missing() =
        WebResourceResponse("text/plain", "utf-8", 404, "Not Found", HEADERS, ByteArrayInputStream(ByteArray(0)))

    /** Vector tiles from zoom 6 to 14, pictures from 3 to 17, and only tiles that exist: the page cannot make us ask for anything else. */
    internal fun parse(address: String): Tile? {
        val m = PATH.matchEntire(address.removePrefix(PREFIX)) ?: return null
        val (z, x, y) = m.destructured.toList().take(3).map { it.toInt() }
        val vector = m.groupValues[4] == "pbf"
        val side = if (if (vector) z in VECTOR_ZOOMS else z in 3..17) 1 shl z else return null
        return if (x < side && y < side) Tile(z, x, y, vector) else null
    }

    // ----- Vector tiles: kept packed (gzip), as they arrive -----

    private fun vector(context: Context, t: Tile): ByteArray? {
        val dir = store(context, "routes", STORE_VECTOR)
        val file = File(dir, "${t.z}_${t.x}_${t.y}.pbf.gz")
        val old = file.exists()
        if (old && age(file) < VECTOR_FRESH_MS) read(file)?.let { unpack(it) }?.let { return it }
        slots.acquireUninterruptibly()
        try {
            // The other page may have fetched it while we were waiting.
            if (file.exists() && age(file) < VECTOR_FRESH_MS) read(file)?.let { unpack(it) }?.let { return it }
            val packed = fetchVector(context, t)
            val bytes = checkNotNull(unpack(packed)) { "not a map tile" }
            check(isTile(bytes)) { "not a map tile" }
            write(dir, file, packed)
            return bytes
        } catch (_: Exception) {
            return if (old) read(file)?.let { unpack(it) } else null // no network: an old map beats no map
        } finally {
            slots.release()
        }
    }

    private fun fetchVector(context: Context, t: Tile): ByteArray {
        val address = address(context, renew = false)
        return try {
            download(fill(address, t), MAX_VECTOR_PACKED)
        } catch (e: Gone) {
            // This week's map replaced the one we knew: ask where it is, once.
            val now = address(context, renew = true)
            if (now == address) throw e
            download(fill(now, t), MAX_VECTOR_PACKED)
        }
    }

    internal fun fill(address: String, t: Tile) =
        address.replace("{z}", t.z.toString()).replace("{x}", t.x.toString()).replace("{y}", t.y.toString())

    /** Where the tiles are: kept for a day, and for as long as the service does not say otherwise. */
    @Synchronized
    private fun address(context: Context, renew: Boolean): String {
        val prefs = context.applicationContext.getSharedPreferences("tdb_tiles", Context.MODE_PRIVATE)
        val known = readAddress(prefs.getString("json", null))
        val since = System.currentTimeMillis() - prefs.getLong("at", 0L)
        if (known != null && since in 0 until (if (renew) 600_000L else ADDRESS_FRESH_MS)) return known
        return try {
            val json = String(download(CATALOGUE, 1_000_000), Charsets.UTF_8)
            val fresh = checkNotNull(readAddress(json)) { "no address" }
            prefs.edit().putString("json", """{"tiles":[${JSONObject.quote(fresh)}]}""").putLong("at", System.currentTimeMillis()).apply()
            fresh
        } catch (e: Exception) {
            known ?: throw e
        }
    }

    /** The first address of a TileJSON, if it is one of the tile server's own. */
    internal fun readAddress(json: String?): String? = try {
        val a = JSONObject(json ?: "").getJSONArray("tiles").getString(0)
        if (a.startsWith(HOST) && a.endsWith(".pbf") && listOf("{z}", "{x}", "{y}").all { it in a }) a else null
    } catch (_: Exception) {
        null
    }

    /** Unpacked bytes, or null if they do not unpack or grow beyond any real tile. */
    internal fun unpack(bytes: ByteArray): ByteArray? = try {
        if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { readAtMost(it, MAX_VECTOR) }
        } else bytes
    } catch (_: Exception) {
        null
    }

    /**
     * A vector tile is a list of layers, each announced by the byte 0x1A and its length, and nothing else.
     * An error page, a login page of a public Wi-Fi or half a tile does not pass. Empty is fine: open sea.
     */
    internal fun isTile(b: ByteArray): Boolean {
        var p = 0
        while (p < b.size) {
            if (b[p++] != 0x1A.toByte()) return false
            var length = 0L
            var shift = 0
            while (true) {
                if (p >= b.size || shift > 28) return false
                val c = b[p++].toInt()
                length = length or ((c and 0x7F).toLong() shl shift)
                if (c and 0x80 == 0) break
                shift += 7
            }
            if (length < 2 || length > b.size - p) return false
            p += length.toInt()
        }
        return true
    }

    // ----- Pictures: only when the vector service does not answer -----

    private fun picture(context: Context, t: Tile): ByteArray? {
        val dir = store(context, "tuiles", STORE_PICTURES)
        val file = File(dir, "${t.z}_${t.x}_${t.y}.png")
        val old = file.exists()
        if (old && age(file) < PICTURE_FRESH_MS) return read(file)
        return try {
            val bytes = download("https://tile.openstreetmap.org/${t.z}/${t.x}/${t.y}.png", MAX_PICTURE)
            check(bytes.size >= 60 && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte()) { "not a picture" }
            write(dir, file, bytes)
            bytes
        } catch (_: Exception) {
            if (old) read(file) else null
        }
    }

    // ----- Store and network -----

    private class Gone : Exception("HTTP 404")

    private fun download(url: String, limit: Int): ByteArray {
        AppHttp.ensureCellularUplink()
        val conn = AppHttp.openUrl(url)
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.setRequestProperty("User-Agent", AppHttp.USER_AGENT)
            // Asked for by hand, so the answer stays packed: that is how it is stored.
            conn.setRequestProperty("Accept-Encoding", "gzip")
            val code = conn.responseCode
            if (code == 404 || code == 410) throw Gone()
            if (code == 204) return ByteArray(0)
            check(code == 200) { "HTTP $code" }
            val bytes = conn.inputStream.use { readAtMost(it, limit) }
            return if (url.endsWith(".pbf")) bytes else checkNotNull(unpack(bytes)) { "unreadable" }
        } finally {
            conn.disconnect()
        }
    }

    private fun readAtMost(from: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        while (true) {
            val n = from.read(buffer)
            if (n < 0) return out.toByteArray()
            check(out.size() + n <= limit) { "too big" }
            out.write(buffer, 0, n)
        }
    }

    private fun age(file: File) = System.currentTimeMillis() - file.lastModified()

    private fun read(file: File): ByteArray? = try { file.readBytes() } catch (_: Exception) { null }

    /** Vector tiles are stored packed even if the server sent them plain. */
    private fun write(dir: File, file: File, bytes: ByteArray) {
        try {
            val packed = if (!file.name.endsWith(".gz") || (bytes.size > 2 && bytes[0] == 0x1f.toByte())) bytes
                else ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(bytes) } }.toByteArray()
            val part = File(dir, "${file.name}.${Thread.currentThread().id}.part")
            part.writeBytes(packed)
            if (!part.renameTo(file)) part.delete()
        } catch (_: Exception) {
            // No room left: the tile is still shown, only not kept.
        }
    }

    /** The folder, and once per run: drop the oldest files when it has grown beyond [limit] bytes. */
    @Synchronized
    private fun store(context: Context, name: String, limit: Long): File {
        val dir = File(context.cacheDir, name).apply { mkdirs() }
        if (!trimmed.add(name)) return dir
        val files = dir.listFiles() ?: return dir
        files.filter { it.name.endsWith(".part") }.forEach { it.delete() }
        var total = files.sumOf { it.length() }
        if (total > limit) for (f in files.sortedBy { it.lastModified() }) {
            total -= f.length()
            f.delete()
            if (total < limit * 3 / 4) break
        }
        return dir
    }
}
