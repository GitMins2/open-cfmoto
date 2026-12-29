// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-29).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * What Google Maps says while it guides: the next turn, its street, the time of arrival. Read from the
 * notification Maps keeps up during navigation: the only one this app ever looks at, and only while our
 * dashboard is on the bike and the rider wants it. Kept in memory, never written down, never sent.
 *
 * Google does not document this notification. The form read here is the one two free projects rely on,
 * Gadgetbridge (GoogleMapsNotificationHandler) and GMapsParser: title "300 m", text "Rue X", sub-text
 * "12 min · 4,6 km · 18:42", large icon = the arrow. The words are never translated nor understood; only
 * numbers are. Anything else shows nothing: no direction is better than a wrong one. The "Live Updates" of
 * Android 16 (Pixel phones first) take another form, which is not read.
 */
object TdbNav {
    const val MAPS = "com.google.android.apps.maps"
    private const val NONE = "null"
    private const val EVERY_MS = 950L
    private const val ASK_AGAIN_MS = 30_000L
    private const val ICON_PX = 144

    /** `{"d":"300 m","m":300,"r":"Rue X","e":"18:42","k":"4,6 km","i":arrow id,"at":ms}`, or `null` without guidance. */
    @Volatile var json: String = NONE
        private set

    /** Bike page: the guidance changed. Once a second at most, on the main thread. */
    @Volatile var listener: ((String) -> Unit)? = null

    /** The rider can switch it off on the phone page: then we do not even listen. */
    @Volatile var wanted: Boolean = true

    private val later by lazy { Handler(Looper.getMainLooper()) }
    private var service: TdbMediaAccess? = null
    private var askedAt = -ASK_AGAIN_MS
    private var sentAt = -EVERY_MS
    private var waiting = false
    private var key: String? = null
    @Volatile private var arrow: Pair<String, ByteArray>? = null

    /** Picture of the arrow, asked for by both pages by its id (see [TdbTiles]). */
    fun arrow(id: String): ByteArray? = arrow?.takeIf { it.first == id }?.second

    fun wants(context: Context): Boolean = wanted && TdbState.dashLive && TdbMedia.allowed(context)

    /** Called every second by the phone screen: listen while it is useful, let go as soon as it is not. */
    fun sync(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (!wants(context)) {
            stop()
            askedAt = now - ASK_AGAIN_MS
        } else if (service == null && now - askedAt >= ASK_AGAIN_MS) {
            askedAt = now
            try {
                NotificationListenerService.requestRebind(ComponentName(context, TdbMediaAccess::class.java))
            } catch (e: Exception) {
                LogBus.log("[TDB] guidance: $e")
            }
        }
    }

    /** The phone screen is closing: nobody is left to call [sync]. */
    fun stop() {
        service?.leave()
        service = null
        clear()
    }

    fun connected(by: TdbMediaAccess) {
        service = by
    }

    fun disconnected(by: TdbMediaAccess) {
        if (service === by) service = null
        clear()
    }

    /** Every other app's notification stops at the first line. */
    fun onPosted(context: Context, sbn: StatusBarNotification?, now: Long = System.currentTimeMillis()) {
        if (sbn == null || sbn.packageName != MAPS || !sbn.isOngoing) return
        try {
            val n = sbn.notification
            val x = n.extras
            val g = read(
                x.getCharSequence(Notification.EXTRA_TITLE),
                x.getCharSequence(Notification.EXTRA_TEXT),
                x.getCharSequence(Notification.EXTRA_SUB_TEXT),
            )
            if (g == null) {
                // The guidance itself stopped making sense (new route being worked out…), or this is another Maps notification.
                if (sbn.key == key) clear()
                return
            }
            key = sbn.key
            arrow = draw(context, n)
            publish(
                JSONObject()
                    .put("d", g.distance).put("m", g.metres).put("r", g.street)
                    .put("e", g.arrival).put("k", g.left).put("i", arrow?.first.orEmpty())
                    .put("at", now / 10_000 * 10_000) // to ten seconds: an unchanged screen is not sent again each time
                    .toString(),
            )
        } catch (e: Exception) {
            LogBus.log("[TDB] guidance: $e")
            clear()
        }
    }

    fun onRemoved(sbn: StatusBarNotification?) {
        if (sbn != null && sbn.packageName == MAPS && sbn.key == key) clear()
    }

    private fun clear() {
        key = null
        arrow = null
        publish(NONE)
    }

    private fun publish(next: String) {
        if (next == json) return
        json = next
        val wait = sentAt + EVERY_MS - SystemClock.elapsedRealtime()
        if (next == NONE || wait <= 0) send()
        else if (!waiting) {
            waiting = true
            later.postDelayed({ if (waiting) send() }, wait)
        }
    }

    private fun send() {
        waiting = false
        sentAt = SystemClock.elapsedRealtime()
        try { listener?.invoke(json) } catch (_: Exception) {}
    }

    // ----- Reading -----

    internal class Guide(val distance: String, val metres: Int, val street: String, val arrival: String, val left: String)

    private val SPACES = Regex("[\\s\\u00A0\\u2007\\u2009\\u202F]+")
    private val MARKS = Regex("[\\p{Cc}\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")
    private val DISTANCE = Regex("(\\d{1,3}(?: \\d{3})?|\\d{4})(?:[.,](\\d{1,2}))? ?(km|m|mi|ft|yd)", RegexOption.IGNORE_CASE)
    private val CLOCK = Regex("(?<![\\d:.,])([01]?\\d|2[0-3]):([0-5]\\d)(?![\\d:])(?: ?[ap]\\.? ?m\\b)?", RegexOption.IGNORE_CASE)
    private val METRES = mapOf("km" to 1000.0, "m" to 1.0, "mi" to 1609.344, "ft" to 0.3048, "yd" to 0.9144)

    private fun clean(s: CharSequence?): String =
        s?.toString().orEmpty().take(300).replace(SPACES, " ").replace(MARKS, "").trim()

    private fun metres(s: String): Int? {
        val m = DISTANCE.matchEntire(s) ?: return null
        val number = (m.groupValues[1].replace(" ", "") + "." + m.groupValues[2].ifEmpty { "0" }).toDouble()
        return Math.round(number * METRES.getValue(m.groupValues[3].lowercase())).toInt()
    }

    /** Null at the slightest doubt: the title must be a distance, and the third line hold one distance and one time, no more. */
    internal fun read(title: CharSequence?, text: CharSequence?, sub: CharSequence?): Guide? {
        val distance = clean(title)
        val ahead = metres(distance) ?: return null
        val parts = clean(sub).split("·").map { it.trim() }
        if (parts.size !in 3..5) return null
        val left = parts.singleOrNull { metres(it) != null } ?: return null
        val times = parts.flatMap { CLOCK.findAll(it).toList() }
        val arrival = times.singleOrNull()?.value ?: return null
        // Nearer to the end than to the next turn (roundings aside): we misread something.
        if (checkNotNull(metres(left)) < ahead * 0.85 - 100) return null
        return Guide(distance, ahead, clean(text).take(80), arrival, left)
    }

    /**
     * The arrow as Maps drew it: only its outline is kept, in white, so that it shows on our banner whatever
     * the colours of the phone. Never larger than [ICON_PX]. Null when there is nothing to see.
     */
    private fun draw(context: Context, n: Notification): Pair<String, ByteArray>? {
        val picture = n.getLargeIcon()?.loadDrawable(context) ?: return null
        val w = picture.intrinsicWidth.coerceAtLeast(1)
        val h = picture.intrinsicHeight.coerceAtLeast(1)
        val k = ICON_PX / maxOf(w, h).toFloat()
        val pw = (w * k).toInt().coerceAtLeast(1)
        val ph = (h * k).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        picture.setBounds((ICON_PX - pw) / 2, (ICON_PX - ph) / 2, (ICON_PX + pw) / 2, (ICON_PX + ph) / 2)
        picture.draw(Canvas(out))
        val px = IntArray(ICON_PX * ICON_PX)
        out.getPixels(px, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX)
        val ink = px.count { it ushr 24 > 127 }
        // Nearly empty, or a full picture without a transparent background: not an arrow we can show.
        if (ink < px.size / 100 || ink > px.size * 7 / 10) return null
        for (i in px.indices) px[i] = (px[i] and 0xFF000000.toInt()) or 0xFFFFFF
        val id = Integer.toHexString(px.contentHashCode())
        arrow?.takeIf { it.first == id }?.let { return it }
        out.setPixels(px, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX)
        return id to ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
}
