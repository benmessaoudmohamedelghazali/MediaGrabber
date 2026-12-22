package com.mediahub.grabber.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * BotGuard WebPoToken rescue via a real `https://www.youtube.com` WebView origin.
 *
 * STRICTLY rescue-only: callers may invoke this ONLY after bot-gates / HTTP 403, NEVER on the happy path.
 *  - Uses the WebView's DEFAULT User-Agent (never desktop/Safari spoofed).
 *  - WebView is measured and laid out at non-zero dimensions >= 320x480.
 *  - Finds `wpc` dynamically by scanning `Object.getOwnPropertyNames(window)` for an object exposing
 *    `.bevasrs.wpc` (never hardcodes random minified window keys).
 *  - Retries `SDF:notready` (and transient readiness errors) after ~1s inside a bounded budget.
 *  - Reuses ONE WebView / BotGuard VM minter: NEVER calls `shutdown()` or `destroy()` on the reused minter.
 *  - Returns only a plain token string; NEVER hands `Cookie` or `Authorization` headers to downloader/aria2.
 *  - Bounded budget and graceful null return on any failure so callers continue without PoToken.
 */
object WebViewPoTokenProvider {
    const val YOUTUBE_HOME_URL = "https://www.youtube.com/"
    private const val JS_BRIDGE_NAME = PoTokenScript.BRIDGE_NAME
    private const val VIEW_WIDTH = 360   // >= 320
    private const val VIEW_HEIGHT = 640  // >= 480
    const val DEFAULT_BUDGET_MS = 12_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mintLock = ReentrantLock()

    @Volatile private var sharedWebView: WebView? = null
    @Volatile private var activeNonce: String? = null
    @Volatile private var activeFuture: CompletableFuture<String?>? = null

    private class PotBridge {
        @JavascriptInterface
        fun onToken(nonce: String?, value: String?) {
            val expected = activeNonce
            if (nonce == null || expected == null || nonce != expected) return
            val f = activeFuture ?: return
            f.complete(if (PoTokenScript.isValidToken(value)) value?.trim() else null)
        }
    }

    private val bridge: PotBridge by lazy { PotBridge() }

    /** Synchronous rescue entry point — call from an IO background thread only. */
    fun getPotToken(
        context: Context,
        contentBinding: String,
        budgetMs: Long = DEFAULT_BUDGET_MS
    ): String? = potToken(context, contentBinding, budgetMs)

    /** Synchronous rescue entry point — call from an IO background thread only. */
    fun potToken(
        context: Context,
        contentBinding: String,
        budgetMs: Long = DEFAULT_BUDGET_MS
    ): String? {
        if (contentBinding.isBlank() || contentBinding.length > 256) return null
        if (Looper.myLooper() == Looper.getMainLooper()) return null // never block the main thread
        val budget = budgetMs.coerceIn(1_500L, 25_000L)
        if (!mintLock.tryLock(budget, TimeUnit.MILLISECONDS)) return null
        val future = CompletableFuture<String?>()
        val nonce = UUID.randomUUID().toString().replace("-", "")
        try {
            val jsDeadline = System.currentTimeMillis() + budget - 250L
            activeNonce = nonce
            activeFuture = future
            val appContext = context.applicationContext ?: context
            mainHandler.post {
                try {
                    val wv = sharedWebView ?: createSharedWebView(appContext)
                    ensureLaidOut(wv)
                    val currentUrl = wv.url.orEmpty()
                    if (!currentUrl.startsWith(YOUTUBE_HOME_URL)) {
                        wv.loadUrl(YOUTUBE_HOME_URL)
                    }
                    mainHandler.postDelayed({
                        try {
                            // Re-check same WebView before evaluating JS in its real https://www.youtube.com context.
                            val target = sharedWebView ?: return@postDelayed
                            ensureLaidOut(target)
                            target.evaluateJavascript(PoTokenScript.buildMintJs(nonce, contentBinding, jsDeadline), null)
                        } catch (_: Throwable) { /* graceful: future timeout returns null */ }
                    }, 450L)
                } catch (_: Throwable) { /* graceful: future timeout returns null */ }
            }
            return try {
                val remaining = (jsDeadline - System.currentTimeMillis()).coerceAtLeast(250L)
                future.get(remaining, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
                null // TimeoutException / InterruptedException / any error -> continue gracefully
            }
        } finally {
            if (activeNonce == nonce) {
                activeNonce = null
                activeFuture = null
            }
            mintLock.unlock()
        }
    }

    private fun createSharedWebView(appContext: Context): WebView {
        val themed = ContextThemeWrapper(appContext, android.R.style.Theme_Material_NoActionBar)
        val wv = WebView(themed)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        // Deliberately DO NOT touch settings.userAgentString (default WebView UA required by BotGuard).
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                // Keep the page and its VM/minter warm for reuse; never reload unnecessarily.
            }
        }
        wv.addJavascriptInterface(bridge, JS_BRIDGE_NAME)
        wv.visibility = View.VISIBLE
        sharedWebView = wv
        return wv
    }

    /** Lays out the WebView at a fixed non-zero size >= 320x480 so innerWidth/innerHeight are non-zero. */
    private fun ensureLaidOut(wv: WebView) {
        val w = VIEW_WIDTH
        val h = VIEW_HEIGHT
        wv.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        wv.layout(0, 0, w, h)
    }
}
