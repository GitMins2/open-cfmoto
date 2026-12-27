// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure (Android-free) text + geometry helpers for the custom dashboard ([DashboardUi]).
 *
 * Kept free of `android.*` on purpose so every rule here is covered by plain JVM unit tests
 * (`DashboardFormatTest`) — the dashboard is checked on a real bike far less often than it is built.
 */
object DashboardFormat {

    /** The web prototype draws the bike screen on a 960 x 480 grid; all sizes below use that grid. */
    const val DESIGN_W = 960
    const val DESIGN_H = 480

    /**
     * Factor from design units to pixels so the whole 960 x 480 grid fits inside [usableW] x [usableH]
     * (letterboxed, never cropped). Floors at 0.25 so a bogus tiny canvas cannot produce 0-px text.
     */
    fun scale(usableW: Int, usableH: Int): Float {
        if (usableW <= 0 || usableH <= 0) return MIN_SCALE
        val s = minOf(usableW / DESIGN_W.toFloat(), usableH / DESIGN_H.toFloat())
        return if (s < MIN_SCALE) MIN_SCALE else s
    }

    /** Design units → whole pixels (at least 1 px for any positive design size). */
    fun px(design: Float, scale: Float): Int {
        if (design <= 0f) return 0
        val v = Math.round(design * scale)
        return if (v < 1) 1 else v
    }

    /** "08:05" (24 h) or "8:05" (12 h, no AM/PM — the big clock has no room for a suffix). */
    fun clock(epochMs: Long, use24h: Boolean, tz: TimeZone = TimeZone.getDefault()): String {
        val cal = Calendar.getInstance(tz)
        cal.timeInMillis = epochMs
        val minute = cal.get(Calendar.MINUTE)
        return if (use24h) {
            String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), minute)
        } else {
            val h = cal.get(Calendar.HOUR)
            String.format(Locale.US, "%d:%02d", if (h == 0) 12 else h, minute)
        }
    }

    /** "Dimanche 27 décembre" — weekday, day, month in [locale], first letter capitalised. */
    fun date(epochMs: Long, locale: Locale = Locale.getDefault(), tz: TimeZone = TimeZone.getDefault()): String {
        val fmt = SimpleDateFormat("EEEE d MMMM", locale)
        fmt.timeZone = tz
        val s = fmt.format(Date(epochMs))
        return if (s.isEmpty()) s else s.substring(0, 1).uppercase(locale) + s.substring(1)
    }

    /** Distance for the tile: one decimal below 100 km ("38,4" in French), whole km above. */
    fun distanceKm(meters: Double, locale: Locale = Locale.getDefault()): String {
        val km = if (meters.isNaN() || meters < 0.0) 0.0 else meters / 1000.0
        return if (km < 100.0) String.format(locale, "%.1f", km) else String.format(locale, "%.0f", km)
    }

    /** Riding time split for the tile: value + unit, e.g. ("47", "min") or ("1:05", "h"). */
    fun duration(movingMs: Long): Pair<String, String> {
        val totalMin = (if (movingMs < 0L) 0L else movingMs) / 60_000L
        return if (totalMin < 60L) {
            totalMin.toString() to "min"
        } else {
            String.format(Locale.US, "%d:%02d", totalMin / 60L, totalMin % 60L) to "h"
        }
    }

    /** m/s (as the GPS reports it) → whole km/h, never negative. */
    fun kmh(speedMs: Float): Int {
        if (speedMs.isNaN() || speedMs <= 0f) return 0
        return Math.round(speedMs * 3.6f)
    }

    /** Step [index] by [delta] inside 0 until [count], wrapping both ways. */
    fun wrapIndex(index: Int, delta: Int, count: Int): Int {
        if (count <= 0) return 0
        val m = (index + delta) % count
        return if (m < 0) m + count else m
    }

    private const val MIN_SCALE = 0.25f
}

/**
 * Background wallpapers of the bike screen, transcribed from the web prototype's CSS
 * (`radial-gradient(RX% RY% at CX% CY%, COLOR 0%, transparent STOP%)` layers over a base colour).
 * Fractions are relative to the screen: [Blob.rx]/[Blob.cx] to its width, [Blob.ry]/[Blob.cy] to its
 * height. [Wall.blobs] are listed top-most first, exactly like the CSS `background` list.
 */
object DashboardWalls {

    /** One elliptical glow: full [color] at the centre fading to transparent at [stop] of the radius. */
    data class Blob(
        val rx: Float,
        val ry: Float,
        val cx: Float,
        val cy: Float,
        val color: Int,
        val stop: Float,
    )

    /** [veil] is the black dimming layer drawn over the glows, 0..255 (keeps white text readable). */
    data class Wall(val id: String, val base: Int, val veil: Int, val blobs: List<Blob>)

    private const val VEIL_DEFAULT = 115 // the prototype's default "dim" of 45 %

    val all: List<Wall> = listOf(
        Wall(
            "braise", rgb(0x14060F), VEIL_DEFAULT,
            listOf(
                Blob(1.20f, 0.90f, 0.85f, 0.10f, rgb(0xFF7A1A), 0.55f),
                Blob(0.90f, 1.20f, 0.10f, 0.90f, rgb(0xC2185B), 0.60f),
                Blob(0.80f, 0.80f, 0.50f, 0.40f, rgb(0x5B1A6E), 0.70f),
            ),
        ),
        Wall(
            "ocean", rgb(0x030A1A), VEIL_DEFAULT,
            listOf(
                Blob(1.10f, 0.90f, 0.15f, 0.15f, rgb(0x0A84FF), 0.55f),
                Blob(0.90f, 1.10f, 0.90f, 0.85f, rgb(0x12C2C9), 0.55f),
                Blob(0.70f, 0.70f, 0.55f, 0.45f, rgb(0x1B2A6B), 0.70f),
            ),
        ),
        Wall(
            "aurore", rgb(0x04100F), VEIL_DEFAULT,
            listOf(
                Blob(1.00f, 0.80f, 0.20f, 0.85f, rgb(0x1FD17A), 0.55f),
                Blob(0.90f, 1.00f, 0.85f, 0.20f, rgb(0x7B4DFF), 0.55f),
                Blob(0.70f, 0.70f, 0.50f, 0.50f, rgb(0x0E5C6B), 0.70f),
            ),
        ),
        Wall(
            "neon", rgb(0x0A0416), VEIL_DEFAULT,
            listOf(
                Blob(1.00f, 0.90f, 0.10f, 0.20f, rgb(0xFF2D95), 0.50f),
                Blob(1.00f, 1.00f, 0.90f, 0.80f, rgb(0x3D5BFF), 0.55f),
                Blob(0.60f, 0.60f, 0.55f, 0.40f, rgb(0x8A2BE2), 0.70f),
            ),
        ),
        Wall(
            "foret", rgb(0x06120B), VEIL_DEFAULT,
            listOf(
                Blob(1.10f, 0.90f, 0.80f, 0.15f, rgb(0xB7D64A), 0.50f),
                Blob(1.00f, 1.10f, 0.15f, 0.85f, rgb(0x1E7A4B), 0.60f),
            ),
        ),
        Wall("nuit", rgb(0x000000), 0, emptyList()),
    )

    /** Position of the wall called [id] in [all]; the first wall when [id] is unknown or null. */
    fun indexOf(id: String?): Int {
        val i = all.indexOfFirst { it.id == id }
        return if (i < 0) 0 else i
    }

    /** 0xRRGGBB → opaque ARGB int. */
    private fun rgb(v: Int): Int = v or (0xFF shl 24)
}
