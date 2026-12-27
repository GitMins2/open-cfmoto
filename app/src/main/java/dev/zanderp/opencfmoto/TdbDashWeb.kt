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
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONObject

/**
 * The bike screen as a web page: the same UI file as the phone ([TdbHome]) opened with `?dash=1`,
 * which draws only the dashboard and follows the state pushed by the phone page ([TdbState]).
 * Lives inside the dashboard Presentation ([VideoPipeline.setupDashboardPresentation]).
 * Read-only: touches are not forwarded yet (the phone is the remote control). Main thread only.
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
    }

    /**
     * Load the page. [onNotReady] runs once if the page has not reported in after a few seconds
     * (blank WebView on this virtual display, missing WebView…), so the caller can fall back.
     */
    fun start(onNotReady: () -> Unit) {
        TdbState.load(appContext)
        TdbState.dashListener = { json -> main.post { apply(json) } }
        TdbState.sayListener = { msg ->
            main.post {
                if (!released && ready) {
                    web.evaluateJavascript("window.__tdbSay&&__tdbSay(${JSONObject.quote(msg)})", null)
                }
            }
        }
        web.loadUrl(TdbHome.ASSET_PREFIX + "index.html?dash=1")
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

    fun release() {
        if (released) return
        released = true
        TdbState.dashListener = null
        TdbState.sayListener = null
        try {
            root.removeAllViews()
            web.destroy()
        } catch (_: Exception) {
        }
    }

    private inner class Bridge {
        @JavascriptInterface
        fun getState(): String = TdbState.json

        @JavascriptInterface
        fun dashReady() {
            ready = true
            log("[DASH] web dashboard ready")
        }
    }

    private companion object {
        const val READY_TIMEOUT_MS = 6000L
    }
}
