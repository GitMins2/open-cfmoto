// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.zanderp.opencfmoto.aa.AaInput

/**
 * The custom dashboard, step 1: a coloured wallpaper, a large clock with the date, and one tile with
 * the ride in progress (distance, riding time, top speed — all from the phone's GPS via the shared
 * [TripRecorder]; the bike itself sends no vehicle data over this link).
 *
 * Built from plain framework views with explicit colours and pixel sizes, so it needs no app theme
 * (a Presentation on a VirtualDisplay does not reliably have one) and looks the same on the bike
 * ([VideoPipeline]) and in the phone preview ([DashboardPreviewActivity]). Every size is a design
 * unit of the web prototype's 960 x 480 bike screen multiplied by [scale], so the layout follows
 * whatever canvas the dash negotiates.
 *
 * Remote control: the phone's Controls pad and the handlebar buttons reach us through
 * [MapInputBridge] (the same hook the built-in map uses); a touch dash reaches us through
 * [DashboardSession]. For now every input simply changes the wallpaper.
 */
class DashboardUi(
    private val context: Context,
    private val canvasW: Int,
    private val canvasH: Int,
    private val log: (String) -> Unit,
    private val isAlive: () -> Boolean,
    /** True on the bike (inputs wired, screen margins honoured); false for the phone preview. */
    private val projected: Boolean = true,
) {
    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var released = false
    private var tick = 0
    private var use24h = true

    // Setup ▸ Screen margins keep content clear of the dash's own chrome (e.g. the 800NK Advanced
    // pull-down). The wallpaper still fills the whole canvas; only the content is inset.
    private val marginL = if (projected) ScreenMargins.left.coerceIn(0, canvasW / 4) else 0
    private val marginT = if (projected) ScreenMargins.top.coerceIn(0, canvasH / 4) else 0
    private val marginR = if (projected) ScreenMargins.right.coerceIn(0, canvasW / 4) else 0
    private val marginB = if (projected) ScreenMargins.bottom.coerceIn(0, canvasH / 4) else 0

    private val scale = DashboardFormat.scale(canvasW - marginL - marginR, canvasH - marginT - marginB)

    private var wallIndex = DashboardWalls.indexOf(prefs().getString(KEY_WALL, null))
    private val wallDrawable = DashboardWallDrawable(DashboardWalls.all[wallIndex])

    private val timeView: TextView
    private val dateView: TextView
    private val phoneView: TextView
    private val tripFooter: TextView
    private val distance: Metric
    private val riding: Metric
    private val topSpeed: Metric

    /** The view to hand to `Presentation.setContentView` (bike) or to add to a layout (preview). */
    val root: FrameLayout

    private val keySink: (Int) -> Unit = { code -> main.post { onKey(code) } }
    private val scrollSink: (Int) -> Unit = { delta -> main.post { stepWall(delta, "knob") } }

    private val ticker = object : Runnable {
        override fun run() {
            if (released || !isAlive()) return
            refresh()
            main.postDelayed(this, TICK_MS)
        }
    }

    init {
        timeView = label(184f, WHITE, FONT_LIGHT).apply { letterSpacing = -0.05f }
        dateView = label(24f, TEXT_2, FONT_MEDIUM)
        phoneView = label(22f, WHITE, FONT_MEDIUM)

        val clockColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(18f), 0, 0, px(12f))
            addView(timeView, wrap())
            addView(dateView, wrap(top = px(12f)))
            addView(phoneView, wrap(top = px(14f)))
        }

        distance = metric(R.string.tdb_trip_distance)
        riding = metric(R.string.tdb_trip_time)
        topSpeed = metric(R.string.tdb_trip_top_speed)
        distance.unit.setText(R.string.tdb_unit_km)
        topSpeed.unit.setText(R.string.tdb_unit_kmh)
        tripFooter = label(20f, TEXT_2, FONT_REGULAR)

        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 28f * scale
                setColor(CARD)
                setStroke(px(1f), CARD_LINE)
            }
            setPadding(px(24f), px(22f), px(24f), px(22f))
            addView(label(22f, WHITE, FONT_MEDIUM).apply { setText(R.string.tdb_trip_title) }, wrap())
            addView(distance.box, row())
            addView(riding.box, row())
            addView(topSpeed.box, row())
            addView(tripFooter, wrap())
            // A touch dash (or a tap in the phone preview) changes the wallpaper.
            isSoundEffectsEnabled = false
            setOnClickListener { stepWall(1, "touch") }
        }

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            setPadding(px(12f), px(12f), px(12f), px(12f))
            addView(
                clockColumn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f),
            )
            addView(
                tile,
                LinearLayout.LayoutParams(px(320f), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    leftMargin = px(12f)
                },
            )
        }

        root = FrameLayout(context).apply {
            background = wallDrawable
            setPadding(marginL, marginT, marginR, marginB)
            addView(
                content,
                FrameLayout.LayoutParams(
                    px(DashboardFormat.DESIGN_W.toFloat()),
                    px(DashboardFormat.DESIGN_H.toFloat()),
                    Gravity.CENTER,
                ),
            )
        }
        refresh()
    }

    /** Start the clock and (on the bike) take the remote-control inputs. Main thread only. */
    fun start() {
        if (started || released) return
        started = true
        if (projected) {
            DashboardSession.setTouchTarget(root)
            MapInputBridge.keySink = keySink
            MapInputBridge.scrollSink = scrollSink
        }
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, TICK_MS)
        log(
            "[DASH] dashboard up — canvas ${canvasW}x$canvasH, margins " +
                "$marginL/$marginT/$marginR/$marginB, scale $scale, " +
                "wallpaper ${DashboardWalls.all[wallIndex].id}, projected=$projected",
        )
    }

    /** Stop the clock and give the inputs back. Safe to call twice. Main thread only. */
    fun release() {
        if (released) return
        released = true
        main.removeCallbacks(ticker)
        if (projected) {
            if (MapInputBridge.keySink === keySink) MapInputBridge.keySink = null
            if (MapInputBridge.scrollSink === scrollSink) MapInputBridge.scrollSink = null
            DashboardSession.clearTouchTarget(root)
        }
    }

    private fun refresh() {
        if (tick % SLOW_EVERY == 0) {
            use24h = DateFormat.is24HourFormat(context)
            refreshPhone()
        }
        tick++
        val now = System.currentTimeMillis()
        setIfChanged(timeView, DashboardFormat.clock(now, use24h))
        setIfChanged(dateView, DashboardFormat.date(now))
        refreshTrip()
        // One fresh frame per tick even when nothing changed: a still Presentation emits no buffers
        // at all, and the bike drops a media link that stays silent for a few seconds.
        root.invalidate()
    }

    private fun refreshTrip() {
        val stats = TripLogger.current?.snapshot()
        val footer: Int
        if (stats != null && stats.recording) {
            setIfChanged(distance.value, DashboardFormat.distanceKm(stats.distanceMeters))
            val (value, unit) = DashboardFormat.duration(stats.movingTimeMs)
            setIfChanged(riding.value, value)
            setIfChanged(riding.unit, unit)
            setIfChanged(topSpeed.value, DashboardFormat.kmh(stats.maxSpeedMs).toString())
            footer = if (stats.hasFix) R.string.tdb_trip_source else R.string.tdb_trip_waiting_gps
        } else {
            setIfChanged(distance.value, DashboardFormat.distanceKm(0.0))
            val (value, unit) = DashboardFormat.duration(0L)
            setIfChanged(riding.value, value)
            setIfChanged(riding.unit, unit)
            setIfChanged(topSpeed.value, "0")
            footer = R.string.tdb_trip_idle
        }
        setIfChanged(tripFooter, context.getString(footer))
    }

    private fun refreshPhone() {
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val percent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val charging = battery?.isCharging == true
        val text = when {
            percent !in 0..100 -> ""
            charging -> context.getString(R.string.tdb_phone_charging, percent)
            else -> context.getString(R.string.tdb_phone_battery, percent)
        }
        setIfChanged(phoneView, text)
        phoneView.setTextColor(if (percent in 0..15 && !charging) WARN else WHITE)
    }

    private fun onKey(code: Int) {
        if (released || !isAlive()) return
        when (code) {
            AaInput.KEY_LEFT, AaInput.KEY_UP -> stepWall(-1, "key")
            AaInput.KEY_RIGHT, AaInput.KEY_DOWN, AaInput.KEY_ENTER -> stepWall(1, "key")
            else -> log("[DASH] key $code received (no action yet)")
        }
    }

    private fun stepWall(delta: Int, via: String) {
        if (released || !isAlive()) return
        wallIndex = DashboardFormat.wrapIndex(wallIndex, if (delta < 0) -1 else 1, DashboardWalls.all.size)
        val wall = DashboardWalls.all[wallIndex]
        wallDrawable.setWall(wall)
        prefs().edit().putString(KEY_WALL, wall.id).apply()
        root.invalidate()
        log("[DASH] wallpaper → ${wall.id} ($via)")
    }

    // ---- small view helpers -------------------------------------------------------------------

    private class Metric(val box: LinearLayout, val value: TextView, val unit: TextView)

    /** A big value with a small unit beside it and a caption underneath. */
    private fun metric(captionRes: Int): Metric {
        val value = label(44f, WHITE, FONT_MEDIUM).apply { letterSpacing = -0.03f }
        val unit = label(20f, TEXT_3, FONT_MEDIUM)
        val line = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL // children share a text baseline by default
            addView(value, wrap())
            addView(unit, wrap(left = px(5f)))
        }
        val caption = label(20f, TEXT_3, FONT_REGULAR).apply { setText(captionRes) }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(line, wrap())
            addView(caption, wrap(top = px(6f)))
        }
        return Metric(box, value, unit)
    }

    private fun label(designSize: Float, color: Int, family: String): TextView =
        TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, designSize * scale)
            setTextColor(color)
            typeface = Typeface.create(family, Typeface.NORMAL)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun setIfChanged(view: TextView, text: String) {
        if (!TextUtils.equals(view.text, text)) view.text = text
    }

    private fun px(design: Float): Int = DashboardFormat.px(design, scale)

    private fun wrap(top: Int = 0, left: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = top
            leftMargin = left
        }

    /** A tile row that takes an equal share of the free height. */
    private fun row(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

    private fun prefs() =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS = "tdb_dashboard"
        private const val KEY_WALL = "wall"

        /** Clock/redraw period. Twice a second keeps reconnects snappy at a negligible encode cost. */
        private const val TICK_MS = 500L
        /** Slow items (battery, 12/24 h setting) are re-read every this many ticks (10 s). */
        private const val SLOW_EVERY = 20

        // Colours of the web prototype's bike screen.
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val TEXT_2 = 0xFFD6D6DB.toInt()
        private const val TEXT_3 = 0xFFC2C2C8.toInt()
        private const val WARN = 0xFFFF9F0A.toInt()
        private const val CARD = 0x9428282C.toInt()      // rgba(40, 40, 44, .58)
        private const val CARD_LINE = 0x1AFFFFFF          // rgba(255, 255, 255, .10)

        private const val FONT_LIGHT = "sans-serif-light"
        private const val FONT_REGULAR = "sans-serif"
        private const val FONT_MEDIUM = "sans-serif-medium"
    }
}
