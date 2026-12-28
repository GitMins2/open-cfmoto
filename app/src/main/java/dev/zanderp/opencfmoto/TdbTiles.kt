// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Street map pictures for the web dashboard. The page asks for `https://tuiles.motiq.invalid/z/x/y.png`,
 * an address that does not exist; both WebViews hand it to [intercept], which answers from the phone's
 * own store or fetches the picture with [AppHttp]. That way it goes out over mobile data (while the
 * phone is on the bike's Wi-Fi, a WebView alone has no internet) and carries our User-Agent.
 *
 * Pictures come from OpenStreetMap: fine for tests and a few riders, kept for two weeks as their rules
 * ask. A public release with many users needs another provider: change [url] only.
 */
object TdbTiles {
    const val PREFIX = "https://tuiles.motiq.invalid/"
    /** Cover of the track being played, kept in memory by [TdbMedia]. */
    private const val COVER = PREFIX + "pochette/"
    private const val FRESH_MS = 14L * 24 * 3600 * 1000
    private const val MAX_FILES = 4000
    private const val MAX_BYTES = 300_000
    private val PATH = Regex("""(\d{1,2})/(\d{1,7})/(\d{1,7})\.png""")
    @Volatile private var trimmed = false

    private fun url(z: Int, x: Int, y: Int) = "https://tile.openstreetmap.org/$z/$x/$y.png"

    /** Null when the request is not for us. Called on WebView's own thread: it may wait for the network. */
    fun intercept(context: Context, address: String): WebResourceResponse? {
        if (!address.startsWith(PREFIX)) return null
        if (address.startsWith(COVER)) {
            val picture = TdbMedia.cover(address.removePrefix(COVER).removeSuffix(".jpg"))
            return if (picture != null) WebResourceResponse("image/jpeg", null, ByteArrayInputStream(picture)) else missing()
        }
        val bytes = parse(address)?.let { (z, x, y) -> load(context, z, x, y) }
        return if (bytes != null) WebResourceResponse("image/png", null, ByteArrayInputStream(bytes))
        else missing()
    }

    private fun missing() =
        WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    /** Zoom 3 to 17, and only tiles that exist: the page cannot make us ask for anything else. */
    internal fun parse(address: String): Triple<Int, Int, Int>? {
        val m = PATH.matchEntire(address.removePrefix(PREFIX)) ?: return null
        val (z, x, y) = m.destructured.toList().map { it.toInt() }
        val side = if (z in 3..17) 1 shl z else return null
        return if (x < side && y < side) Triple(z, x, y) else null
    }

    private fun load(context: Context, z: Int, x: Int, y: Int): ByteArray? {
        val dir = File(context.cacheDir, "tuiles").apply { mkdirs() }
        trim(dir)
        val file = File(dir, "${z}_${x}_$y.png")
        val old = file.exists()
        if (old && System.currentTimeMillis() - file.lastModified() < FRESH_MS) return read(file)
        return try {
            val bytes = download(url(z, x, y))
            val part = File(dir, "${file.name}.${Thread.currentThread().id}.part")
            part.writeBytes(bytes)
            if (!part.renameTo(file)) part.delete()
            bytes
        } catch (_: Exception) {
            if (old) read(file) else null // no network: an old map beats no map
        }
    }

    private fun read(file: File): ByteArray? = try { file.readBytes() } catch (_: Exception) { null }

    private fun download(url: String): ByteArray {
        AppHttp.ensureCellularUplink()
        val conn = AppHttp.openUrl(url)
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.setRequestProperty("User-Agent", AppHttp.USER_AGENT)
            check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
            val bytes = conn.inputStream.use { it.readBytes() }
            check(bytes.size in 60..MAX_BYTES && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte()) { "not a picture" }
            return bytes
        } finally {
            conn.disconnect()
        }
    }

    /** Once per run: drop the oldest pictures when there are too many (about 60 MB). */
    private fun trim(dir: File) {
        if (trimmed) return
        trimmed = true
        val files = dir.listFiles() ?: return
        files.filter { it.name.endsWith(".part") }.forEach { it.delete() }
        if (files.size > MAX_FILES) files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES * 3 / 4).forEach { it.delete() }
    }
}
