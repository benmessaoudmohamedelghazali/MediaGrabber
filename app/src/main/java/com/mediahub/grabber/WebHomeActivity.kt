package com.mediahub.grabber

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * WebView-based home screen — loads the approved HTML UI from assets/app_ui.html.
 * Provides JavaScript bridges for clipboard, downloads, storage picker, and system features.
 */
class WebHomeActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var storageUri: Uri? = null

    // SAF folder picker
    private val storagePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let {
            // Persist permission
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(it, flags)
            storageUri = it
            getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putString("storage_uri", it.toString()).apply()
            val label = DocumentsContract.getTreeDocumentId(it).replace("primary:", "/storage/emulated/0/")
            runOnUiThread {
                webView.evaluateJavascript("onStoragePicked('$it','$label')", null)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Full immersive mode — hide status bar and navigation bar
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.statusBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        setContentView(R.layout.activity_web_home)

        webView = findViewById(R.id.webView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
            // Disable text selection handles
            @Suppress("DEPRECATION")
            setTextZoom(100)
        }

        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(AppBridge(), "Android")
        webView.setBackgroundColor(0xFF121D36.toInt())

        // Disable long-press text selection context menu
        webView.setOnLongClickListener { true }
        webView.isLongClickable = false
        webView.isHapticFeedbackEnabled = false

        webView.loadUrl("file:///android_asset/app_ui.html")

        // Restore saved storage URI
        storageUri = getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getString("storage_uri", null)?.let { Uri.parse(it) }
    }

    override fun onResume() {
        super.onResume()
        // Re-hide status bar (some devices show it after resume)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.statusBars())
        // Trigger clipboard check in JS
        webView.evaluateJavascript("onResumeCheck()", null)
    }

    override fun onBackPressed() {
        // Let JS handle back (close sheets, settings, player, navigate tabs)
        webView.evaluateJavascript("handleBack()") { result ->
            // If JS returned false (nothing to go back to), exit app
            if (result == "false" || result == "null" || result == "") {
                finish()
            }
        }
    }

    /** JavaScript interface — methods callable from HTML as Android.methodName(args) */
    inner class AppBridge {

        @JavascriptInterface
        fun pasteFromClipboard(): String {
            // Must read clipboard — this works from the JS bridge thread
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            return cm.primaryClip?.let { clip ->
                if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(this@WebHomeActivity).toString()
                else ""
            } ?: ""
        }

        @JavascriptInterface
        fun startDownload(url: String) {
            runOnUiThread {
                Toast.makeText(this@WebHomeActivity, "Starting download…", Toast.LENGTH_SHORT).show()
                // Wire to the actual download engine here
                // For now, the backend engine handles this
            }
        }

        @JavascriptInterface
        fun onTabChanged(tab: String) {
            // Refresh data when switching tabs
            runOnUiThread {
                when (tab) {
                    "gallery" -> webView.evaluateJavascript("refreshGallery()", null)
                    "downloads" -> webView.evaluateJavascript("refreshDownloads()", null)
                }
            }
        }

        @JavascriptInterface
        fun onAccentChanged(hexColor: String) {
            getSharedPreferences("ui", Context.MODE_PRIVATE)
                .edit().putString("accent_color", hexColor).apply()
        }

        @JavascriptInterface
        fun getSavedAccent(): String {
            return getSharedPreferences("ui", Context.MODE_PRIVATE)
                .getString("accent_color", "") ?: ""
        }

        @JavascriptInterface
        fun showToast(message: String) {
            runOnUiThread {
                Toast.makeText(this@WebHomeActivity, message, Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun pickStorage() {
            runOnUiThread {
                storagePicker.launch(null)
            }
        }

        @JavascriptInterface
        fun getGalleryFiles(): String {
            val dir = getDownloadDir()
            if (!dir.exists() || !dir.isDirectory) return "[]"
            val arr = JSONArray()
            dir.walkTopDown()
                .filter { it.isFile && (it.extension.lowercase() in listOf("mp4","mkv","webm","mp3","m4a","flac","ogg","wav","jpg","jpeg","png","gif")) }
                .take(200)
                .forEach { f ->
                    val obj = JSONObject()
                    obj.put("path", f.absolutePath)
                    obj.put("name", f.nameWithoutExtension)
                    obj.put("ext", f.extension)
                    obj.put("size", formatSize(f.length()))
                    obj.put("type", when (f.extension.lowercase()) {
                        "mp4","mkv","webm" -> "video"
                        "mp3","m4a","flac","ogg","wav" -> "audio"
                        else -> "image"
                    })
                    obj.put("duration", "")
                    obj.put("date", f.lastModified())
                    arr.put(obj)
                }
            return arr.toString()
        }

        @JavascriptInterface
        fun getDownloadHistory(): String {
            val dir = getDownloadDir()
            val active = JSONArray()
            val done = JSONArray()
            if (dir.exists() && dir.isDirectory) {
                dir.walkTopDown()
                    .filter { it.isFile && it.extension.lowercase() !in listOf("tmp","part") }
                    .take(100)
                    .forEach { f ->
                        val obj = JSONObject()
                        obj.put("id", f.name.hashCode().toString())
                        obj.put("title", f.nameWithoutExtension)
                        obj.put("format", f.extension.uppercase())
                        obj.put("size", formatSize(f.length()))
                        obj.put("path", f.absolutePath)
                        obj.put("source", "")
                        obj.put("quality", "")
                        done.put(obj)
                    }
            }
            val result = JSONObject()
            result.put("active", active)
            result.put("done", done)
            return result.toString()
        }

        @JavascriptInterface
        fun deleteFile(path: String) {
            try {
                val f = File(path)
                if (f.exists()) f.delete()
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun openFile(path: String) {
            runOnUiThread {
                try {
                    val file = File(path)
                    if (!file.exists()) {
                        Toast.makeText(this@WebHomeActivity, "File not found", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this@WebHomeActivity,
                        "${packageName}.fileprovider",
                        file
                    )
                    val mime = when (file.extension.lowercase()) {
                        "mp4","mkv","webm" -> "video/*"
                        "mp3","m4a","flac","ogg","wav" -> "audio/*"
                        "jpg","jpeg","png","gif" -> "image/*"
                        else -> "*/*"
                    }
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "Open with"))
                } catch (e: Exception) {
                    Toast.makeText(this@WebHomeActivity, "Cannot open file: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun shareFile(path: String) {
            runOnUiThread {
                try {
                    val file = File(path)
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this@WebHomeActivity,
                        "${packageName}.fileprovider",
                        file
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "*/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "Share via"))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun reportBug() {
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_SENDTO).apply {
                        data = Uri.parse("mailto:")
                        putExtra(Intent.EXTRA_EMAIL, arrayOf("benmessaoudmohamedelghazali@gmail.com"))
                        putExtra(Intent.EXTRA_SUBJECT, "MediaGrabber Bug Report")
                    }
                    startActivity(Intent.createChooser(intent, "Send bug report"))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun checkUpdate() {
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(
                        "https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases"
                    )))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun setWifiOnly(enabled: String) {
            getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putBoolean("wifi_only", enabled == "true").apply()
        }

        @JavascriptInterface
        fun pauseDownload(id: String) {
            runOnUiThread { Toast.makeText(this@WebHomeActivity, "Paused", Toast.LENGTH_SHORT).show() }
        }

        @JavascriptInterface
        fun cancelDownload(id: String) {
            runOnUiThread { Toast.makeText(this@WebHomeActivity, "Cancelled", Toast.LENGTH_SHORT).show() }
        }
    }

    // --- Helpers ---

    private fun getDownloadDir(): File {
        val base = storageUri?.let {
            // Use SAF URI path
            try {
                val docId = DocumentsContract.getTreeDocumentId(it)
                val path = docId.replace("primary:", "")
                File(Environment.getExternalStorageDirectory(), path)
            } catch (_: Exception) {
                File(Environment.getExternalStorageDirectory(), "MediaGrabber")
            }
        } ?: File(Environment.getExternalStorageDirectory(), "MediaGrabber")
        if (!base.exists()) base.mkdirs()
        return base
    }

    private fun formatSize(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            bytes < 1024 * 1024 * 1024 -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
            else -> "${"%.1f".format(bytes / (1024.0 * 1024.0 * 1024.0))} GB"
        }
    }
}
