// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * Process-global state for the custom dashboard → bike path (own-content [VideoPipeline]
 * Presentation, no Android Auto, no MediaProjection). Deliberately shaped like [GpxSession]:
 * [VideoPipeline.start] shows the dashboard when [active] is set and neither a mirror nor a map
 * session is armed, and [EasyConnProber] forwards dash touches here.
 */
object DashboardSession {

    @Volatile var active: Boolean = false
        private set

    @Volatile private var touchTarget: View? = null

    /** Arm the dashboard as the next own-content source (call after tearing the old mode down). */
    fun prepare() {
        active = true
    }

    fun clear() {
        active = false
        touchTarget = null
    }

    fun setTouchTarget(view: View?) {
        touchTarget = view
    }

    /** Forget [view] as the touch target, unless a newer dashboard already replaced it. */
    fun clearTouchTarget(view: View?) {
        if (touchTarget === view) touchTarget = null
    }

    /**
     * Bike touchscreen → dashboard. [action] is the prober's normalised code (0 = down, 1 = up,
     * 2 = move); coordinates are bike-canvas pixels, which are also the Presentation's pixels.
     * @return false when no dashboard is on the bike (the caller then logs the touch as dropped).
     */
    fun dispatchTouch(action: Int, canvasX: Int, canvasY: Int): Boolean {
        val target = touchTarget ?: return false
        val motion = when (action) {
            0 -> MotionEvent.ACTION_DOWN
            1 -> MotionEvent.ACTION_UP
            2 -> MotionEvent.ACTION_MOVE
            else -> return false
        }
        val x = canvasX.toFloat()
        val y = canvasY.toFloat()
        target.post {
            val t = SystemClock.uptimeMillis()
            val ev = MotionEvent.obtain(t, t, motion, x, y, 0)
            try {
                target.dispatchTouchEvent(ev)
            } finally {
                ev.recycle()
            }
        }
        return true
    }
}
