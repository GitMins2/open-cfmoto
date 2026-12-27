// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Paints one [DashboardWalls.Wall]: a base colour, its elliptical colour glows, then a black veil.
 *
 * Each glow is the CSS `radial-gradient(RX% RY% at CX% CY%, colour, transparent STOP%)` of the web
 * prototype. Android only has circular radial gradients, so a unit-radius gradient is drawn under a
 * canvas scale of (RX x width, RY x height) centred on the glow, which turns the circle into the
 * same ellipse at any screen size.
 */
class DashboardWallDrawable(initial: DashboardWalls.Wall) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var wall: DashboardWalls.Wall = initial
    private var shaders: List<Shader> = buildShaders(initial)

    fun setWall(next: DashboardWalls.Wall) {
        wall = next
        shaders = buildShaders(next)
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return

        val outer = canvas.save()
        canvas.clipRect(b)

        paint.shader = null
        paint.color = wall.base
        canvas.drawRect(b, paint)

        // CSS paints the first listed layer on top, so walk the list back to front.
        for (i in wall.blobs.indices.reversed()) {
            val blob = wall.blobs[i]
            val inner = canvas.save()
            canvas.translate(b.left + blob.cx * w, b.top + blob.cy * h)
            canvas.scale(blob.rx * w, blob.ry * h)
            paint.shader = shaders[i]
            canvas.drawPaint(paint)
            canvas.restoreToCount(inner)
        }

        paint.shader = null
        if (wall.veil > 0) {
            paint.color = wall.veil.coerceIn(0, 255) shl 24 // black at the veil's alpha
            canvas.drawRect(b, paint)
        }
        canvas.restoreToCount(outer)
    }

    override fun setAlpha(alpha: Int) {
        // Always drawn opaque: it is the bottom layer of the bike screen.
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        // Not supported (not needed for a wallpaper).
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE

    private fun buildShaders(w: DashboardWalls.Wall): List<Shader> = w.blobs.map { blob ->
        RadialGradient(
            0f, 0f, 1f,
            intArrayOf(blob.color, blob.color and 0x00FFFFFF), // same hue, alpha 255 → 0
            floatArrayOf(0f, blob.stop.coerceIn(0.01f, 1f)),
            Shader.TileMode.CLAMP,
        )
    }
}
