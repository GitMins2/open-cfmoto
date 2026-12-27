// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Shows the custom dashboard on the phone, without a bike: the same [DashboardUi] the bike gets,
 * drawn as the largest 2:1 band that fits the screen. Lets the rider check the look (and pick a
 * wallpaper by tapping the tile) right after installing, before going to the garage.
 */
class DashboardPreviewActivity : Activity() {

    private lateinit var host: FrameLayout
    private var ui: DashboardUi? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        host = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(host)
    }

    override fun onStart() {
        super.onStart()
        val metrics = resources.displayMetrics
        val width = minOf(metrics.widthPixels, metrics.heightPixels * 2).coerceAtLeast(2)
        val height = width / 2
        val built = DashboardUi(
            context = this,
            canvasW = width,
            canvasH = height,
            log = LogBus::log,
            isAlive = { !isFinishing && !isDestroyed },
            projected = false,
        )
        host.removeAllViews()
        host.addView(built.root, FrameLayout.LayoutParams(width, height, Gravity.CENTER))

        val density = metrics.density
        val hint = TextView(this).apply {
            setText(R.string.tdb_preview_hint)
            setTextColor(HINT_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            val pad = (24 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        host.addView(
            hint,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ).apply {
                bottomMargin = (40 * density).toInt() // stay clear of the gesture / navigation bar
            },
        )

        built.start()
        ui = built
    }

    override fun onStop() {
        ui?.release()
        ui = null
        host.removeAllViews()
        super.onStop()
    }

    companion object {
        private const val HINT_COLOR = 0xFF9AA4B2.toInt()

        fun start(ctx: Context) {
            ctx.startActivity(Intent(ctx, DashboardPreviewActivity::class.java))
        }
    }
}
