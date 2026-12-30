// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Base64
import android.webkit.WebView
import androidx.core.content.FileProvider
import java.io.File

/**
 * What the rider can take out of the app: the maintenance log (PDF, CSV), a backup, the picture or the
 * film of a ride. The page prepares the content; this hands it to Android's own print and share screens. Nothing
 * leaves the phone unless the rider then picks an app or a place to save it.
 */
object TdbShare {
    private const val DIR = "trip-export" // already allowed in res/xml/file_paths.xml
    private const val KEEP_MS = 24 * 3600 * 1000L
    private const val MAX_BYTES = 12_000_000

    fun send(activity: Activity, name: String, mime: String, bytes: ByteArray) {
        val file = place(activity, name)
        file.writeBytes(bytes)
        send(activity, file, mime)
    }

    /** Where to put a file before sharing it. What was shared more than a day ago goes away. */
    fun place(context: Context, name: String, now: Long = System.currentTimeMillis()): File {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        dir.listFiles()?.filter { now - it.lastModified() > KEEP_MS }?.forEach { it.delete() }
        return File(dir, safeName(name))
    }

    /** A file made with [place]. */
    fun send(activity: Activity, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(mime)
            .putExtra(Intent.EXTRA_SUBJECT, file.name)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newUri(activity.contentResolver, file.name, uri)
        activity.startActivity(Intent.createChooser(send, null))
    }

    /** Android's print screen, where "Save as PDF" is a printer. The page has a layout made for paper. */
    fun print(activity: Activity, web: WebView, title: String) {
        val name = safeName(title)
        (activity.getSystemService(Context.PRINT_SERVICE) as PrintManager).print(
            name,
            web.createPrintDocumentAdapter(name),
            PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build(),
        )
    }

    /** Only letters, digits, dash, dot and underscore: the name becomes a file in our cache. */
    internal fun safeName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]+"), "-").trimStart('.', '-').take(80).ifEmpty { "motiq" }

    /** The bytes of a `data:image/jpeg;base64,…` address made by the page, or null if it is anything else. */
    internal fun jpeg(dataUrl: String): ByteArray? {
        val prefix = "data:image/jpeg;base64,"
        if (!dataUrl.startsWith(prefix) || dataUrl.length > MAX_BYTES * 4 / 3) return null
        val bytes = try { Base64.decode(dataUrl.substring(prefix.length), Base64.DEFAULT) } catch (_: IllegalArgumentException) { return null }
        return bytes.takeIf { it.size > 100 && it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() }
    }

    /** Text files the page may hand over. Anything else is refused. */
    internal fun textMime(mime: String): Boolean = mime == "text/csv" || mime == "application/json"
}
