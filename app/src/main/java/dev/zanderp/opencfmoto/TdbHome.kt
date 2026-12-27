// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.annotation.SuppressLint
import android.graphics.Color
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
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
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
    /** Other things the page can ask for: "aa", "map", "mirror", "setup", "garage", "forget". */
    private val onAction: (String) -> Unit,
    private val pickImage: ((Uri?) -> Unit) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val container = FrameLayout(activity)
    private var web: WebView? = null
    private var pageReady = false
    private var lastSent = ""
    private var lastPhase: Phase = ConnectionState.phase
    private var destroyed = false

    private val poll = object : Runnable {
        override fun run() {
            if (destroyed) return
            publish()
            main.postDelayed(this, POLL_MS)
        }
    }

    val isShown: Boolean get() = container.visibility == View.VISIBLE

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
            }
            w.webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView,
                    filePathCallback: ValueCallback<Array<Uri>>,
                    fileChooserParams: FileChooserParams,
                ): Boolean {
                    try {
                        pickImage { uri -> filePathCallback.onReceiveValue(if (uri != null) arrayOf(uri) else null) }
                    } catch (e: Exception) {
                        log("[TDB] image picker: $e")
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
            w.loadUrl(ASSET_PREFIX + "index.html")
            TdbState.liveListener = { main.post { publish() } }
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
        forcePublish()
    }

    /** Reveal the original OpenCfMoto screen underneath. */
    fun hide() {
        container.visibility = View.GONE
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
        TdbState.liveListener = null
        try {
            container.removeAllViews()
            web?.destroy()
        } catch (_: Exception) {
        }
        web = null
    }

    private fun forcePublish() {
        lastSent = ""
        publish()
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
        val shown = if (state == "on" || isError) detail else ""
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

        /** The original saved-bikes screen. */
        @JavascriptInterface
        fun garage() = action("garage")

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
        private const val POLL_MS = 1500L
    }
}
