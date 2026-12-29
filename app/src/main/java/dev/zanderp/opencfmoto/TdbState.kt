// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Process-global link between the two copies of the web UI (assets/tdb/index.html):
 * the phone screen ([TdbHome], the source of truth) and the bike screen ([TdbDashWeb], read-only).
 * The phone page pushes its state as JSON on every change; the bike page reads it at start and is
 * told about each update. Kept in SharedPreferences so the bike page still has something to show
 * if the process was restarted since the phone page last ran.
 */
object TdbState {
    private const val PREFS = "tdb_state"
    private const val KEY_JSON = "state_json"
    private const val MAX_JSON = 1_000_000

    /** The state changes every second while riding: written to the phone's storage every ten seconds at most. */
    private const val SAVE_EVERY_MS = 10_000L
    private val later by lazy { Handler(Looper.getMainLooper()) }
    private var savedAt = -SAVE_EVERY_MS
    private var waiting = false

    /** Latest `{"s":…, "t":…}` pushed by the phone page ("" until the first push or [load]). */
    @Volatile var json: String = ""
        private set

    /** True while our dashboard Presentation is actually up on the bike. */
    @Volatile var dashLive: Boolean = false
        private set

    /** Bike page: the phone state changed (any thread). */
    @Volatile var dashListener: ((String) -> Unit)? = null

    /** Bike page: show a short message on the dash (any thread). */
    @Volatile var sayListener: ((String) -> Unit)? = null

    /**
     * Phone page: the rider pressed something on the bike (any thread). A handlebar button ("next",
     * "prev", "ok", "back", "menu", "left"…) or a tap on the bike's touchscreen ("act:mode|moto").
     */
    @Volatile var inputListener: ((String) -> Unit)? = null

    fun input(what: String) {
        try { inputListener?.invoke(what) } catch (_: Exception) {}
    }

    /** Phone page: [dashLive] changed (any thread). */
    @Volatile var liveListener: (() -> Unit)? = null

    fun load(context: Context) {
        if (json.isNotEmpty()) return
        try {
            json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_JSON, "") ?: ""
        } catch (_: Exception) {
        }
    }

    fun update(context: Context, newJson: String) {
        if (newJson.isEmpty() || newJson.length > MAX_JSON || newJson == json) return
        json = newJson
        try { dashListener?.invoke(newJson) } catch (_: Exception) {}
        keep(context.applicationContext)
    }

    /** Now if the last time is far enough, otherwise once, a little later, with whatever the state is then. */
    @Synchronized
    private fun keep(context: Context) {
        val wait = savedAt + SAVE_EVERY_MS - SystemClock.elapsedRealtime()
        if (wait <= 0) save(context)
        else if (!waiting) {
            waiting = true
            later.postDelayed({ save(context) }, wait)
        }
    }

    @Synchronized
    private fun save(context: Context) {
        waiting = false
        savedAt = SystemClock.elapsedRealtime()
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_JSON, json).apply()
        } catch (_: Exception) {
        }
    }

    fun say(message: String) {
        try { sayListener?.invoke(message) } catch (_: Exception) {}
    }

    fun setDashLive(live: Boolean) {
        if (dashLive == live) return
        dashLive = live
        try { liveListener?.invoke() } catch (_: Exception) {}
    }
}
