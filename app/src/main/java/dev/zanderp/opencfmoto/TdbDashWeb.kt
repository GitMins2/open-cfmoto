// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONObject

/**
 * The bike screen as a web page: the same UI file as the phone ([TdbHome]) opened with `?dash=1`,
 * which draws only the dashboard and follows the state pushed by the phone page ([TdbState]).
 * Lives inside the dashboard Presentation ([VideoPipeline.setupDashboardPresentation]).
 *
 * The page decides nothing: handlebar buttons ([MapInputBridge], fed by [MediaButtonBridge]) and taps on
 * the bike's touchscreen ([DashboardSession]) go to the phone page through [TdbState.input], and the new
 * state comes back like any other change. Main thread only.
 */
@SuppressLint("SetJavaScriptEnabled")
class TdbDashWeb(
    displayContext: Context,
    private val appContext: Context,
    private val log: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    val root: FrameLayout = FrameLayout(displayContext).apply { setBackgroundColor(Color.BLACK) }
    private val web: WebView = WebView(displayContext)
    @Volatile private var ready = false
    private var released = false

    /**
     * Two pixels in a corner, almost clear, that change once a second. The encoder only gives an image when the screen
     * changes, and Android repeats the last one ten times at most (kRepeatLastFrameCount in its GraphicBufferSource):
     * about nine seconds for us. With the bike parked our page only changes with the clock, once a minute. The bike,
     * left without an image, hung up, and the link came back with the next minute.
     *
     * A plain view and not something in the page: Android can freeze the timers of a page, never this one.
     */
    private val pulse = View(displayContext)
    private var lit = false
    private val beat = object : Runnable {
        override fun run() {
            if (released) return
            lit = !lit
            pulse.setBackgroundColor(if (lit) PULSE_ON else PULSE_OFF)
            main.postDelayed(this, PULSE_MS)
        }
    }

    private val keySink: (Int) -> Unit = { code -> buttonName(code)?.let { TdbState.input(it) } }
    private val scrollSink: (Int) -> Unit = { delta -> TdbState.input(if (delta > 0) "next" else "prev") }

    init {
        web.setBackgroundColor(Color.BLACK)
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            textZoom = 100
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
        }
        // Only our own bundled page may ever load here.
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !request.url.toString().startsWith(TdbHome.ASSET_PREFIX)

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                TdbTiles.intercept(appContext, request.url.toString())
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    log("[DASH] js: ${message.message()} @${message.lineNumber()}")
                }
                return true
            }
        }
        web.addJavascriptInterface(Bridge(), "TdbNative")
        root.addView(
            web,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        root.addView(pulse, FrameLayout.LayoutParams(PULSE_PX, PULSE_PX))
    }

    /**
     * Load the page. [onNotReady] runs once if the page has not reported in after a few seconds
     * (blank WebView on this virtual display, missing WebView…), so the caller can fall back.
     */
    fun start(onNotReady: () -> Unit) {
        main.postDelayed(beat, PULSE_MS) // before the page is there: its first seconds are a still black screen
        TdbState.load(appContext)
        TdbState.dashListener = { json -> main.post { apply(json) } }
        TdbState.sayListener = { msg ->
            main.post {
                if (!released && ready) {
                    web.evaluateJavascript("window.__tdbSay&&__tdbSay(${JSONObject.quote(msg)})", null)
                }
            }
        }
        TdbNav.listener = { json -> main.post { guide(json) } }
        web.loadUrl(TdbHome.ASSET_PREFIX + "index.html?dash=1")
        DashboardSession.setTouchTarget(root)
        MapInputBridge.keySink = keySink
        MapInputBridge.scrollSink = scrollSink
        main.postDelayed({
            if (!released && !ready) {
                log("[DASH] web dashboard not ready after ${READY_TIMEOUT_MS} ms")
                try { onNotReady() } catch (e: Exception) { log("[DASH] fallback failed: $e") }
            }
        }, READY_TIMEOUT_MS)
    }

    private fun apply(json: String) {
        if (released || !ready) return
        web.evaluateJavascript("window.__tdbApply&&__tdbApply(${JSONObject.quote(json)})", null)
    }

    /** Guidance of Google Maps goes straight to the bike: it must never enter the state that is written to storage. */
    private fun guide(json: String) {
        if (released || !ready) return
        web.evaluateJavascript("window.__tdbNav&&__tdbNav($json)", null)
    }

    fun release() {
        if (released) return
        released = true
        main.removeCallbacks(beat)
        TdbNav.listener = null
        TdbState.dashListener = null
        TdbState.sayListener = null
        DashboardSession.clearTouchTarget(root)
        if (MapInputBridge.keySink === keySink) MapInputBridge.keySink = null
        if (MapInputBridge.scrollSink === scrollSink) MapInputBridge.scrollSink = null
        try {
            root.removeAllViews()
            web.destroy()
        } catch (_: Exception) {
        }
    }

    private inner class Bridge {
        @JavascriptInterface
        fun getState(): String = TdbState.json

        /** A tap on the bike's touchscreen: "mode", "app", "trk" or "play", checked again by the phone page. */
        @JavascriptInterface
        fun act(name: String, arg: String) = TdbState.input("act:" + name.take(20) + "|" + arg.take(40))

        @JavascriptInterface
        fun dashReady() {
            ready = true
            log("[DASH] web dashboard ready")
            main.post { guide(TdbNav.json) }
        }
    }

    internal companion object {
        private const val READY_TIMEOUT_MS = 6000L

        /** See [pulse]. Well under the ten repeats of the encoder (ten times [VideoPipeline.IDLE_ENCODER_REPEAT_US]). */
        const val PULSE_MS = 1000L
        private const val PULSE_PX = 2
        private const val PULSE_ON = 0x06000000 // black, 2 % and 1 %: not seen on any theme
        private const val PULSE_OFF = 0x03000000

        /** Handlebar key (see [dev.zanderp.opencfmoto.aa.AaInput]) → the names the page knows. */
        fun buttonName(code: Int): String? = when (code) {
            19 -> "up"
            20 -> "down"
            21 -> "left"
            22 -> "right"
            23 -> "ok"
            4 -> "back"
            3 -> "menu"
            else -> null // the Assistant key: our dashboard has no voice command
        }
    }
}
