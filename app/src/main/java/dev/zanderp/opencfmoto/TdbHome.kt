// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject

/**
 * "Tableau de bord moto" home screen: the web UI (assets/tdb/index.html) shown full screen on top
 * of the original OpenCfMoto screen, inside [MainActivity]. It is an overlay, not a second
 * activity, on purpose: [MainActivity] owns the bike link and tears it down in onDestroy, so it
 * must stay alive under our UI. [hide] reveals the original screen (Android Auto / Waze, mirror,
 * setup, logs); the system Back key or its "Tableau de bord" button brings this one back.
 *
 * The page talks to native code through the `TdbNative` JavaScript interface ([Bridge]) and is told
 * about the link state through `window.__tdbConn(state, detail, isError)`. Main thread only, except
 * the [Bridge] methods, which WebView calls on its own thread.
 */
@SuppressLint("SetJavaScriptEnabled")
class TdbHome(
    private val activity: AppCompatActivity,
    private val log: (String) -> Unit,
    private val onConnect: () -> Unit,
    private val onStop: () -> Unit,
    /** Other things the page can ask for: "aa", "map", "mirror", "setup", "garage", "buttons", "trips", "source", "mediaAccess", "location", "gps", "notif", "forget". */
    private val onAction: (String) -> Unit,
    /** Android's file picker: kind of file (MIME type), then what to do with the choice. */
    private val pickFile: (String, (Uri?) -> Unit) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val container = FrameLayout(activity)
    private var web: WebView? = null
    private var pageReady = false
    private var lastSent = ""
    private var lastPhase: Phase = ConnectionState.phase
    private var lastTrip = ""
    private var lastTripIds: List<String>? = null
    private var lastDashLive = false
    private var tripService = false
    private var lastMedia = ""
    private var lastPos = ""
    private var lastWeather = ""
    private var lastPerm = ""
    private var lastNav = ""
    private var destroyed = false
    private var turn = 0

    private val poll = object : Runnable {
        override fun run() {
            if (destroyed) return
            // The position and the speed every second, like the GPS; the rest changes less often.
            publishTrip()
            publishPosition()
            publishGuidance()
            if (++turn % 2 == 0) {
                publish()
                publishExtras()
                publishPerm()
            }
            main.postDelayed(this, POLL_MS)
        }
    }

    val isShown: Boolean get() = container.visibility == View.VISIBLE

    /** Colours behind the system bars, as the page last asked, and whether their icons must be dark. */
    private class Bars(val top: Int, val bottom: Int, val darkTop: Boolean, val darkBottom: Boolean)

    private var bars: Bars? = null
    private var iconsBefore: Pair<Boolean, Boolean>? = null

    /** Null: back to what the original screens had. */
    private fun applyBars(b: Bars?) {
        try {
            val icons = WindowCompat.getInsetsController(activity.window, container)
            val before = iconsBefore ?: (icons.isAppearanceLightStatusBars to icons.isAppearanceLightNavigationBars).also { iconsBefore = it }
            // The page covers the middle: only the plain ends of this gradient ever show.
            if (b != null) container.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(b.top, b.top, b.bottom, b.bottom))
            icons.isAppearanceLightStatusBars = b?.darkTop ?: before.first
            icons.isAppearanceLightNavigationBars = b?.darkBottom ?: before.second
        } catch (e: Exception) {
            log("[TDB] system bars: $e")
        }
    }

    /** Calls one of the page's functions with a JSON value, from any thread. */
    private fun send(function: String, json: String) {
        main.post {
            if (pageReady && !destroyed) try { web?.evaluateJavascript("window.$function&&$function($json)", null) } catch (_: Exception) {}
        }
    }

    init {
        container.setBackgroundColor(Color.BLACK)
        container.isClickable = true // never let touches fall through to the screen underneath
        container.elevation = 64f * activity.resources.displayMetrics.density
        activity.addContentView(
            container,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        // The activity is edge-to-edge: keep the page clear of the system bars and above the keyboard.
        ViewCompat.setOnApplyWindowInsetsListener(container) { v, insets ->
            val b = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        try {
            val w = WebView(activity)
            w.setBackgroundColor(Color.BLACK)
            w.overScrollMode = View.OVER_SCROLL_NEVER
            w.isVerticalScrollBarEnabled = false
            w.isHorizontalScrollBarEnabled = false
            w.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true // the page keeps the rider's data in localStorage
                textZoom = 100
                allowFileAccess = false
                allowContentAccess = false
                setSupportZoom(false)
            }
            // Only our own bundled page may ever load here (it is the only one given the bridge).
            w.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    !request.url.toString().startsWith(ASSET_PREFIX)

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    TdbTiles.intercept(activity.applicationContext, request.url.toString())
            }
            w.webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView,
                    filePathCallback: ValueCallback<Array<Uri>>,
                    fileChooserParams: FileChooserParams,
                ): Boolean {
                    // A backup can carry any type depending on the app that kept it: the page checks its content.
                    val kind = if (fileChooserParams.acceptTypes.any { "json" in it }) "*/*" else "image/*"
                    try {
                        pickFile(kind) { uri -> filePathCallback.onReceiveValue(if (uri != null) arrayOf(uri) else null) }
                    } catch (e: Exception) {
                        log("[TDB] file picker: $e")
                        filePathCallback.onReceiveValue(null)
                    }
                    return true
                }

                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        log("[TDB] js: ${message.message()} @${message.lineNumber()}")
                    }
                    return true
                }
            }
            w.addJavascriptInterface(Bridge(), "TdbNative")
            container.addView(
                w,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            web = w
            // Text size chosen in Android's settings: the page enlarges its own texts, not the bike preview.
            val textSize = activity.resources.configuration.fontScale
            w.loadUrl(ASSET_PREFIX + "index.html?fs=" + String.format(java.util.Locale.US, "%.2f", textSize))
            TdbState.liveListener = { main.post { publish() } }
            TdbState.inputListener = { what -> main.post { onInput(what) } }
            TdbRiders.friendsListener = { json -> send("__tdbPotes", json) }
            TdbRiders.aroundListener = { json -> send("__tdbAutour", json) }
            main.postDelayed(poll, POLL_MS)
            log("[TDB] home screen loaded")
        } catch (e: Exception) {
            // No usable WebView on this phone: leave the original screen in charge.
            log("[TDB] home screen unavailable ($e) — original screen stays")
            container.visibility = View.GONE
        }
    }

    fun show() {
        if (web == null) return
        container.visibility = View.VISIBLE
        applyBars(bars)
        forcePublish()
    }

    /** Reveal the original OpenCfMoto screen underneath. */
    fun hide() {
        container.visibility = View.GONE
        applyBars(null)
    }

    /** Called from [MainActivity.renderStatus] on every connection-state change. */
    fun onPhase() = publish()

    fun onResume() = forcePublish()

    /**
     * System Back. Hidden → come back to our screen. Shown → let the page close what is open
     * (sheet, settings…); if it had nothing to close, [otherwise] runs.
     */
    fun handleBack(otherwise: () -> Unit) {
        val w = web
        if (w == null) { otherwise(); return }
        if (!isShown) { show(); return }
        if (!pageReady) { otherwise(); return }
        try {
            w.evaluateJavascript("(window.__tdbBack&&window.__tdbBack())===true") { handled ->
                if (handled != "true") otherwise()
            }
        } catch (_: Exception) {
            otherwise()
        }
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        main.removeCallbacks(poll)
        TdbNav.stop()
        TdbState.liveListener = null
        TdbState.inputListener = null
        TdbRiders.friendsListener = null
        TdbRiders.aroundListener = null
        Thread { dropFilm() }.start() // may wait for the picture being glued
        try {
            container.removeAllViews()
            web?.destroy()
        } catch (_: Exception) {
        }
        web = null
    }

    /** The film being made, if any. WebView's thread makes it; [destroy] may drop it. */
    private var film: TdbFilm? = null
    private val filmLock = Any()

    private fun dropFilm(): Unit = synchronized(filmLock) {
        film?.close()
        film = null
    }

    private fun forcePublish() {
        lastSent = ""
        publish()
        lastTrip = ""
        publishTrip()
        lastMedia = ""
        lastWeather = ""
        publishExtras()
        lastPos = ""
        publishPosition()
        lastPerm = ""
        publishPerm()
        lastNav = ""
        publishGuidance()
    }

    /** Guidance of Google Maps, for the preview on the phone. The bike gets it directly (see [TdbDashWeb]). */
    private fun publishGuidance() {
        TdbNav.sync(activity)
        val w = web ?: return
        if (!pageReady || destroyed) return
        val guidance = TdbNav.json
        if (guidance == lastNav) return
        lastNav = guidance
        try { w.evaluateJavascript("window.__tdbNav&&__tdbNav($guidance)", null) } catch (_: Exception) {}
    }

    /** A handlebar button or a tap on the bike's touchscreen (see [TdbState.input]): the page acts on it. */
    private fun onInput(what: String) {
        val w = web ?: return
        if (!pageReady || destroyed) return
        val js = if (what.startsWith("act:")) {
            val (name, arg) = what.removePrefix("act:").split("|", limit = 2) + ""
            "window.__tdbAct&&__tdbAct(${JSONObject.quote(name)},${JSONObject.quote(arg)})"
        } else {
            "window.__tdbPad&&__tdbPad(${JSONObject.quote(what)})"
        }
        try { w.evaluateJavascript(js, null) } catch (_: Exception) {}
    }

    /** What the page needs to say exactly what is missing: `{"loc":1,"gps":1,"notif":0}`. */
    private fun publishPerm() {
        val w = web ?: return
        if (!pageReady || destroyed) return
        try {
            val loc = activity.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val gps = (activity.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager)
                .isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
            val json = "{\"loc\":${if (loc) 1 else 0},\"gps\":${if (gps) 1 else 0},\"notif\":${if (TdbReminders.allowed(activity)) 1 else 0}}"
            if (json == lastPerm) return
            lastPerm = json
            w.evaluateJavascript("window.__tdbPerm&&__tdbPerm($json)", null)
        } catch (e: Exception) {
            log("[TDB] permissions: $e")
        }
    }

    /** Where to centre the map: the newest position the phone already knows. Never turns the GPS on by itself. */
    @SuppressLint("MissingPermission")
    private fun publishPosition() {
        val w = web ?: return
        if (!pageReady || destroyed) return
        try {
            val granted = activity.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val lm = activity.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
            val here = if (!granted) null else best(
                lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER),
                lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER),
            )
            val json = if (here == null) "null" else positionJson(here)
            if (json == lastPos) return
            lastPos = json
            w.evaluateJavascript("window.__tdbPos&&__tdbPos($json)", null)
        } catch (e: Exception) {
            log("[TDB] position: $e")
        }
    }

    /** Send the music being played and the weather, each only when it changed. */
    private fun publishExtras() {
        val w = web ?: return
        if (!pageReady || destroyed) return
        try {
            val media = TdbMedia.json(activity)
            if (media != lastMedia) {
                lastMedia = media
                w.evaluateJavascript("window.__tdbMedia&&__tdbMedia($media)", null)
            }
            TdbWeather.refresh(activity)
            val weather = TdbWeather.json
            if (weather.isNotEmpty() && weather != lastWeather) {
                lastWeather = weather
                w.evaluateJavascript("window.__tdbWx&&__tdbWx($weather)", null)
            }
        } catch (e: Exception) {
            log("[TDB] media/weather: $e")
        }
    }

    /** Send the ride in progress, and say when the list of saved trips changed (saved, deleted, split). */
    private fun publishTrip() {
        val w = web ?: return
        if (!pageReady || destroyed) return
        try {
            // Our dashboard went on or off the bike: start or bank the automatic recording.
            if (TdbState.dashLive != lastDashLive) {
                lastDashLive = TdbState.dashLive
                TripAutoLog.sync(activity)
            }
            val ids = TripStore.ids(activity)
            val changed = ids != lastTripIds
            val live = TdbTrips.liveJson()
            // Keep the GPS alive with the phone locked for as long as a ride is being recorded.
            val recording = TripLogger.current?.recording == true
            // The recorder stops the service itself. [tripService]: already asked for this one, do not insist.
            if (!recording || TripService.running) tripService = false
            else if (!tripService) {
                tripService = true
                TripService.start(activity)
            }
            if (!changed && live == lastTrip) return
            lastTripIds = ids
            lastTrip = live
            w.evaluateJavascript("window.__tdbTrip&&__tdbTrip($live,$changed)", null)
        } catch (e: Exception) {
            log("[TDB] trips: $e")
        }
    }

    /**
     * Tell the page what is really on the bike: "on" (our dashboard is live), "busy" (our dashboard
     * is connecting), "other" (Android Auto or mirror started from the original screen), "off".
     */
    private fun publish() {
        val w = web ?: return
        if (!pageReady || destroyed) return
        val phase = ConnectionState.phase
        val detail = ConnectionState.detail
        val ours = DashboardSession.active
        val idle = phase == Phase.ERROR || phase == Phase.STOPPED || phase == Phase.IDLE
        val state = when {
            ours && TdbState.dashLive -> "on"
            ours && !idle -> "busy"
            !ours && (phase == Phase.STREAMING || phase == Phase.MIRRORING || phase.busy) -> "other"
            else -> "off"
        }
        val isError = phase == Phase.ERROR && lastPhase != Phase.ERROR
        lastPhase = phase
        // While connecting, the page says which step we are at.
        val shown = if (state == "busy") phase.name else if (state == "on" || isError) detail else ""
        val sig = "$state|$shown"
        if (sig == lastSent && !isError) return
        lastSent = sig
        try {
            w.evaluateJavascript(
                "window.__tdbConn&&__tdbConn(${JSONObject.quote(state)},${JSONObject.quote(shown)},$isError)",
                null,
            )
        } catch (_: Exception) {
        }
    }

    /** Methods the page can call as `TdbNative.xxx(...)`. WebView runs them on a background thread. */
    private inner class Bridge {
        @JavascriptInterface
        fun ready() {
            main.post {
                pageReady = true
                forcePublish()
            }
        }

        @JavascriptInterface
        fun pushState(json: String) {
            TdbState.update(activity.applicationContext, json)
        }

        @JavascriptInterface
        fun connect() {
            main.post {
                try { onConnect() } catch (e: Exception) { log("[TDB] connect: $e") }
                // A cancelled QR scan or a refused prompt leaves no state change behind: re-send the
                // real state shortly after, so the page cannot stay on "Connexion…".
                main.postDelayed({ forcePublish() }, 900)
            }
        }

        @JavascriptInterface
        fun stop() {
            main.post {
                try { onStop() } catch (e: Exception) { log("[TDB] stop: $e") }
                main.postDelayed({ forcePublish() }, 900)
            }
        }

        @JavascriptInterface
        fun tech() {
            main.post { hide() }
        }

        /** Android Auto (Waze, Google Maps) on the bike, started from our screen. */
        @JavascriptInterface
        fun aa() = action("aa")

        /** The original built-in map / route hub. */
        @JavascriptInterface
        fun map() = action("map")

        /** Phone screen mirroring. */
        @JavascriptInterface
        fun mirror() = action("mirror")

        /** The original connection setup screen. */
        @JavascriptInterface
        fun setup() = action("setup")

        /** The original screen for the handlebar buttons (what each press does, or volume as usual). */
        @JavascriptInterface
        fun buttons() = action("buttons")

        /** The original saved-bikes screen. */
        @JavascriptInterface
        fun garage() = action("garage")

        /** Android's screen where the rider allows us to see what is playing. */
        @JavascriptInterface
        fun mediaAccess() = action("mediaAccess")

        /** Everything to remind the rider of later, as JSON (see [TdbReminders.update]). */
        @JavascriptInterface
        fun reminders(json: String) {
            try { TdbReminders.update(activity.applicationContext, json) } catch (e: Exception) { log("[TDB] reminders: $e") }
        }

        /** A ride just ended: tell the rider now, unless they are looking at our screen (the page shows it). */
        @JavascriptInterface
        fun remindNow(title: String, text: String) {
            main.post {
                if (!activity.hasWindowFocus()) TdbReminders.show(activity, "trajet", title.take(80), text.take(160))
            }
        }

        /** A trial reminder, asked for in our settings: shown even with our screen in front. */
        @JavascriptInterface
        fun notifTest(title: String, text: String) {
            main.post { TdbReminders.show(activity, "essai", title.take(80), text.take(160)) }
        }

        /** "loc": position (or the GPS switch when it is already allowed), "notif": notifications. */
        @JavascriptInterface
        fun askPerm(what: String) {
            main.post {
                val allowed = activity.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                try { onAction(if (what == "notif") "notif" else if (allowed) "gps" else "location") } catch (e: Exception) { log("[TDB] permission: $e") }
            }
        }

        /** The state we last received from the page, in case the page has lost its own copy. */
        @JavascriptInterface
        fun getState(): String = TdbState.json

        /** Maintenance log or backup, as a text file. */
        @JavascriptInterface
        fun shareFile(name: String, mime: String, text: String) {
            if (!TdbShare.textMime(mime) || text.length > 5_000_000) return
            main.post {
                try { TdbShare.send(activity, name, mime, text.toByteArray()) } catch (e: Exception) { log("[TDB] share: $e") }
            }
        }

        /** Picture of a ride, drawn by the page. */
        @JavascriptInterface
        fun shareImage(name: String, dataUrl: String) {
            val bytes = TdbShare.jpeg(dataUrl) ?: return
            main.post {
                try { TdbShare.send(activity, name, "image/jpeg", bytes) } catch (e: Exception) { log("[TDB] share: $e") }
            }
        }

        // ----- The film of a ride: the page draws, the phone glues (see TdbFilm) -----

        /** What to draw, "1080x1920"; "" when this phone cannot make a film. */
        @JavascriptInterface
        fun filmDebut(fps: Int): String = synchronized(filmLock) {
            film?.close()
            film = TdbFilm.start(TdbShare.place(activity, "motiq-film.part"), fps.coerceIn(10, 60), log)
            film?.let { "${it.width}x${it.height}" } ?: ""
        }

        /** The next picture. "ok", or "" when the film is lost. */
        @JavascriptInterface
        fun filmImage(dataUrl: String): String = synchronized(filmLock) {
            try {
                val bytes = TdbShare.jpeg(dataUrl)
                if (bytes != null && film?.add(bytes) == true) "ok" else ""
            } catch (e: Exception) {
                log("[TDB] film: $e")
                ""
            }
        }

        /** No more pictures: "ok" and Android's share screen, or "". */
        @JavascriptInterface
        fun filmFin(name: String): String = synchronized(filmLock) {
            val made = try { film?.finish() } catch (e: Exception) { log("[TDB] film: $e"); film?.close(); null }
            film = null
            if (made == null) return@synchronized ""
            val file = TdbShare.place(activity, name)
            if (!made.renameTo(file)) return@synchronized ""
            main.post {
                try { TdbShare.send(activity, file, "video/mp4") } catch (e: Exception) { log("[TDB] share: $e") }
            }
            "ok"
        }

        /** The rider changed their mind, or something went wrong. */
        @JavascriptInterface
        fun filmStop() = dropFilm()

        /** Print the page's paper layout (Android offers "Save as PDF"). */
        @JavascriptInterface
        fun print(title: String) {
            main.post {
                val w = web
                if (w != null) try { TdbShare.print(activity, w, title) } catch (e: Exception) { log("[TDB] print: $e") }
            }
        }

        /** Show the guidance of Google Maps on the bike, or do not even listen to it. */
        @JavascriptInterface
        fun navOn(on: Boolean) {
            TdbNav.wanted = on
        }

        /** "play", "next" or "prev". */
        @JavascriptInterface
        fun mediaKey(what: String) {
            main.post {
                try { TdbMedia.key(activity, what) } catch (e: Exception) { log("[TDB] media: $e") }
                main.postDelayed({ publishExtras() }, 400)
            }
        }

        /** Music volume, 0 to 10. */
        @JavascriptInterface
        fun mediaVolume(step: Int) {
            main.post { try { TdbMedia.volume(activity, step) } catch (e: Exception) { log("[TDB] volume: $e") } }
        }

        /** Source code and licence (the AGPL asks for an easy way to get them). */
        @JavascriptInterface
        fun source() = action("source")

        /** The original list of saved trips (map, GPX export, delete). */
        @JavascriptInterface
        fun allTrips() = action("trips")

        /** Track of one saved trip (see [TdbTrips.trackJson]). Runs on WebView's own thread. */
        @JavascriptInterface
        fun track(id: String): String =
            try { TdbTrips.trackJson(activity.applicationContext, id) } catch (_: Exception) { "[]" }

        /** The original map screen of one trip. */
        @JavascriptInterface
        fun tripMap(id: String) {
            if (id.isNotEmpty() && id.all { it.isDigit() }) main.post {
                try { TripMapActivity.start(activity, id) } catch (e: Exception) { log("[TDB] trip map: $e") }
            }
        }

        /** The rider confirmed it on the page. */
        @JavascriptInterface
        fun tripDelete(id: String) {
            if (id.isNotEmpty() && id.all { it.isDigit() }) TripStore.delete(activity.applicationContext, id)
        }

        /** Saved trips as JSON (see [TdbTrips.listJson]). Runs on WebView's own thread, not the main one. */
        @JavascriptInterface
        fun trips(): String =
            try { TdbTrips.listJson(activity.applicationContext) } catch (_: Exception) { "[]" }

        @JavascriptInterface
        fun tripStart() {
            main.post {
                val result = try { TripAutoLog.startManual(activity) } catch (e: Exception) { log("[TDB] trip: $e"); "err" }
                if (result == "perm") onAction("location")
                if (result != "ok") {
                    try { web?.evaluateJavascript("window.__tdbTripErr&&__tdbTripErr(${JSONObject.quote(result)})", null) } catch (_: Exception) {}
                }
                publishTrip()
            }
        }

        @JavascriptInterface
        fun tripStop() {
            main.post {
                try { TripAutoLog.stopManual() } catch (e: Exception) { log("[TDB] trip: $e") }
                publishTrip()
            }
        }

        /** The page went from its day look to its night look, or to another tab. Colours as "#RRGGBB". */
        @JavascriptInterface
        fun bars(top: String, bottom: String, darkTop: Boolean, darkBottom: Boolean) {
            val b = try { Bars(Color.parseColor(top), Color.parseColor(bottom), darkTop, darkBottom) } catch (_: Exception) { return }
            main.post {
                bars = b
                if (isShown) applyBars(b)
            }
        }

        /** Fuel prices around this place (see [TdbFuel]): the answer comes to `__tdbFuel`. */
        @JavascriptInterface
        fun fuel(lat: Double, lon: Double) = TdbFuel.ask(lat, lon) { json -> send("__tdbFuel", json) }

        /** Open this place in the rider's own navigation app (Waze, Google Maps…). */
        @JavascriptInterface
        fun goTo(lat: Double, lon: Double, name: String) {
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return
            val at = String.format(java.util.Locale.US, "%.6f,%.6f", lat, lon)
            openNavigation("geo:$at?q=$at(${Uri.encode(name.take(60))})")
        }

        /** Look for what the rider typed (a town, an address, a place) in that same navigation app. */
        @JavascriptInterface
        fun goFind(text: String) {
            val q = text.trim().take(80)
            if (q.isNotEmpty()) openNavigation("geo:0,0?q=${Uri.encode(q)}")
        }

        /** A road trip: a list of [lat, lon], opened in Google Maps with every stop. Waze takes one place only. */
        @JavascriptInterface
        fun goRoute(points: String) {
            val url = tripAddress(points) ?: return
            main.post {
                val view = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                try {
                    activity.startActivity(Intent(view).setPackage(TdbNav.MAPS))
                } catch (e: android.content.ActivityNotFoundException) {
                    try {
                        activity.startActivity(view)
                    } catch (e: Exception) {
                        log("[TDB] road trip: ${e.javaClass.simpleName}")
                        send("__tdbGoKo", "1")
                    }
                } catch (e: Exception) {
                    log("[TDB] road trip: ${e.javaClass.simpleName}")
                    send("__tdbGoKo", "1")
                }
            }
        }

        /** The stages of a road trip, sent with the app the rider picks. */
        @JavascriptInterface
        fun envoie(text: String) {
            val body = text.trim().take(4000)
            if (body.isEmpty()) return
            main.post {
                try {
                    activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body), null))
                } catch (e: Exception) {
                    log("[TDB] send the road trip: ${e.javaClass.simpleName}")
                }
            }
        }

        /** The page of one of the two Thermoride guides, in the browser: "road" for the road trips, "soin" for the upkeep. */
        @JavascriptInterface
        fun guide(which: String) {
            val url = GUIDES[which] ?: return
            main.post {
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (e: Exception) {
                    log("[TDB] guide: ${e.javaClass.simpleName}")
                }
            }
        }

        /** Start our dashboard by itself when the app is opened next to the bike (see MainActivity.maybeAutoConnect). */
        @JavascriptInterface
        fun autoco(): Boolean = AppSettings.autoConnect(activity)

        @JavascriptInterface
        fun autocoMet(on: Boolean) = AppSettings.setAutoConnect(activity, on)

        /** The step by step sheet: the screen stays on while the rider has both hands on the bike. */
        @JavascriptInterface
        fun veille(on: Boolean) {
            main.post {
                val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                if (on) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
            }
        }

        private fun openNavigation(geo: String) {
            main.post {
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(geo)))
                } catch (e: Exception) {
                    log("[TDB] navigation app: ${e.javaClass.simpleName}")
                    send("__tdbGoKo", "1")
                }
            }
        }

        /** True when the small server that links the phones is set (see [TdbRiders]). */
        @JavascriptInterface
        fun serveur(): Boolean = TdbRiders.ready(activity)

        /** A ride with friends: "cree", "rejoint", "quitte", or "envoie" to share the code. */
        @JavascriptInterface
        fun potes(what: String, code: String) {
            if (what != "envoie") {
                TdbRiders.friends(activity, what, code.take(20))
                return
            }
            main.post {
                try {
                    val text = activity.getString(R.string.tdb_ride_code, code.filter { it.isLetter() }.take(8).chunked(4).joinToString(" "))
                    activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
                } catch (e: Exception) {
                    log("[TDB] share the code: $e")
                }
            }
        }

        /** Show ourselves on the map, or not (see [TdbRiders.aroundSet]). */
        @JavascriptInterface
        fun autour(json: String) = TdbRiders.aroundSet(activity, json)

        @JavascriptInterface
        fun masque(id: String) = TdbRiders.mask(activity, id)

        @JavascriptInterface
        fun signale(id: String) = TdbRiders.report(activity, id)

        /** "Reset everything": stop the link and forget the saved bikes. */
        @JavascriptInterface
        fun forget() = action("forget")

        private fun action(what: String) {
            main.post {
                try { onAction(what) } catch (e: Exception) { log("[TDB] $what: $e") }
                main.postDelayed({ forcePublish() }, 900)
            }
        }

        @JavascriptInterface
        fun say(message: String) {
            TdbState.say(message.take(200))
        }
    }

    companion object {
        const val ASSET_PREFIX = "file:///android_asset/tdb/"
        private const val POLL_MS = 1000L
        /** Short addresses of the shop: they can be pointed elsewhere later without a new app. */
        private val GUIDES = mapOf("road" to "https://thermo-ride.com/guide", "soin" to "https://thermo-ride.com/carnet")

        /** Google Maps takes a destination and nine stops before it. */
        private const val TRIP_POINTS = 10

        /**
         * The Google Maps address of a road trip, from `[[lat,lon],…]`: from where the rider is, through every point,
         * to the last one. Null when the page sent anything else.
         */
        internal fun tripAddress(points: String): String? {
            val at = try {
                val list = org.json.JSONArray(points)
                if (list.length() !in 1..TRIP_POINTS) return null
                List(list.length()) { i ->
                    val p = list.getJSONArray(i)
                    val lat = p.getDouble(0)
                    val lon = p.getDouble(1)
                    if (p.length() != 2 || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
                    String.format(java.util.Locale.US, "%.5f,%.5f", lat, lon)
                }
            } catch (e: org.json.JSONException) {
                return null
            }
            val stops = if (at.size > 1) "&waypoints=" + at.dropLast(1).joinToString("%7C") else ""
            return "https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=${at.last()}$stops&dir_action=navigate"
        }

        /** A fix from the GPS is worth more than a newer one guessed from Wi-Fi and phone masts, unless it is getting old. */
        internal fun best(gps: Location?, network: Location?): Location? = when {
            gps == null -> network
            network == null || network.time - gps.time < 15_000L -> gps
            else -> network
        }

        /**
         * `{"la":…,"lo":…,"at":…,"ac":accuracy in m,"br":heading in degrees,"v":km/h}`. The last three only
         * when the phone knows them: the page announces no bend without a good fix.
         */
        internal fun positionJson(here: Location): String {
            val out = StringBuilder(
                String.format(java.util.Locale.US, "{\"la\":%.6f,\"lo\":%.6f,\"at\":%d", here.latitude, here.longitude, here.time),
            )
            if (here.hasAccuracy()) out.append(",\"ac\":").append(Math.round(here.accuracy))
            if (here.hasSpeed()) out.append(",\"v\":").append(Math.round(here.speed * 3.6f))
            if (here.hasBearing() && here.hasSpeed() && here.speed > 1.5f) out.append(",\"br\":").append(Math.round(here.bearing) % 360)
            return out.append('}').toString()
        }
    }
}
