package com.mediahub.grabber

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat

/**
 * WebView-based home screen. Loads the approved HTML/CSS/JS UI from assets/app_ui.html.
 * The HTML handles all visual UI (tabs, nav, color picker, player, quality sheet).
 * This activity provides native bridges for clipboard, downloads, and system features.
 */
class WebHomeActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_web_home)

        webView = findViewById(R.id.webView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
        }
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(AppBridge(), "Android")
        webView.setBackgroundColor(0xFF121D36.toInt())
        webView.loadUrl("file:///android_asset/app_ui.html")
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack()
        else super.onBackPressed()
    }

    /** JavaScript interface — methods callable from HTML as Android.methodName(args) */
    inner class AppBridge {

        @JavascriptInterface
        fun pasteFromClipboard(): String {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            return cm.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
        }

        @JavascriptInterface
        fun startDownload(url: String) {
            runOnUiThread {
                Toast.makeText(this@WebHomeActivity, "Starting: $url", Toast.LENGTH_SHORT).show()
                // TODO: wire to the actual download engine (GrabEngine / yt-dlp)
            }
        }

        @JavascriptInterface
        fun onTabChanged(tab: String) {
            // Analytics / state tracking hook
        }

        @JavascriptInterface
        fun onAccentChanged(hexColor: String) {
            // Persist the selected accent color
            val prefs = getSharedPreferences("ui", Context.MODE_PRIVATE)
            prefs.edit().putString("accent_color", hexColor).apply()
        }

        @JavascriptInterface
        fun showToast(message: String) {
            runOnUiThread {
                Toast.makeText(this@WebHomeActivity, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
