package com.mediahub.grabber

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.mediahub.grabber.engine.AppUpdater
import com.mediahub.grabber.engine.LogReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * WebView-based home screen — loads the approved HTML UI from assets/app_ui.html.
 * All bridge methods are wired to the real backend: JobQueue, MediaCatalog, Prefs,
 * DownloadService, Enqueuer, CommunityLinks, AppUpdater, LogReporter.
 */
class WebHomeActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var hasWindowFocus = false

    // SAF folder picker
    private val storagePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(it, flags)
            val label = try {
                DocumentsContract.getTreeDocumentId(it)
                    .replace("primary:", "/storage/emulated/0/")
            } catch (_: Exception) { it.lastPathSegment ?: "Custom folder" }
            Prefs.setTree(this, it.toString(), label)
            runOnUiThread {
                val safeLabel = JSONObject.quote(label)
                val safeUri = JSONObject.quote(it.toString())
                webView.evaluateJavascript("onStoragePicked($safeUri,$safeLabel)", null)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Full immersive mode — hide status bar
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
            // PR 1: Restrictive WebView defaults
            mediaPlaybackRequiresUserGesture = true
            allowFileAccess = true  // needed for android_asset
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            @Suppress("DEPRECATION")
            databaseEnabled = false
            setGeolocationEnabled(false)
            // Disable built-in zoom to prevent UI distortion
            builtInZoomControls = false
            displayZoomControls = false
        }
        // Disable third-party cookies
        android.webkit.CookieManager.getInstance().apply {
            setAcceptThirdPartyCookies(webView, false)
        }

        // URL allowlist — only load local asset files
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("file:///android_asset/")) return false
                // Open external links via intent, not in WebView
                runOnUiThread {
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) {}
                }
                return true
            }
        }
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(AppBridge(), "Android")
        webView.setBackgroundColor(0xFF121D36.toInt())

        // Disable long-press text selection context menu
        webView.setOnLongClickListener { true }
        webView.isLongClickable = false
        webView.isHapticFeedbackEnabled = false

        webView.loadUrl("file:///android_asset/app_ui.html")

        // Load job queue and catalog so bridge methods can serve data
        JobQueue.load(applicationContext)
        MediaCatalog.load(applicationContext)

        // Handle back press through JS navigation stack
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("handleBack()") { result ->
                    if (result == "false" || result == "null" || result == "") {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        hasWindowFocus = hasFocus
        if (hasFocus) {
            // Re-hide status bar
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.statusBars())
            // PR 1: Only check clipboard if user has consented
            if (Prefs.watchClipboard(this)) {
                webView.evaluateJavascript("onResumeCheck()", null)
            }
        }
    }

    /** JavaScript interface — all methods wired to real backend */
    inner class AppBridge {

        @JavascriptInterface
        fun pasteFromClipboard(): String {
            if (!hasWindowFocus) return "" // Android 10+ blocks unfocused clipboard
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            return cm.primaryClip?.let { clip ->
                if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(this@WebHomeActivity).toString()
                else ""
            } ?: ""
        }

        @JavascriptInterface
        fun startDownload(url: String) {
            val parsed = runCatching { Uri.parse(url.trim()) }.getOrNull() ?: return
            if (parsed.scheme !in setOf("http", "https") || parsed.host.isNullOrBlank()) {
                runOnUiThread { Toast.makeText(this@WebHomeActivity, "Enter a valid HTTP or HTTPS media URL", Toast.LENGTH_SHORT).show() }
                return
            }
            val safeUrl = parsed.toString()
            ioScope.launch {
                val cached = InfoCache.get(applicationContext, safeUrl)
                val media = runCatching { cached ?: FastMetaProbe.quickInfoWithPlatform(safeUrl) }
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    val info = media.getOrElse {
                        Toast.makeText(this@WebHomeActivity, "Could not inspect this link", Toast.LENGTH_SHORT).show()
                        return@withContext
                    }
                    Selection.url = safeUrl
                    Selection.media = info
                    Selection.refined = cached != null
                    val lower = safeUrl.lowercase()
                    Selection.collectionMode = info.isCollection || lower.contains("list=") ||
                        lower.contains("/playlist") || lower.contains("/sets/") ||
                        lower.contains("/channel/") || lower.contains("/@") ||
                        lower.contains("/user/") || lower.contains("/c/") ||
                        Regex("/(videos|shorts|reels)/?$").containsMatchIn(lower)
                    val playlist = Playlist.looksLikePlaylist(safeUrl) && !safeUrl.contains("watch?v=")
                    Selection.playlistMode = playlist
                    startActivity(Intent(this@WebHomeActivity,
                        if (playlist) PlaylistActivity::class.java else PickActivity::class.java))
                }
            }
        }

        @JavascriptInterface
        fun onTabChanged(tab: String) {
            runOnUiThread {
                when (tab) {
                    "gallery" -> webView.evaluateJavascript("refreshGallery()", null)
                    "downloads" -> webView.evaluateJavascript("refreshDownloads()", null)
                }
            }
        }

        @JavascriptInterface
        fun onAccentChanged(hexColor: String) {
            // Map hex color back to palette key
            val key = Palettes.ALL.find {
                val r = (it.accent shr 16) and 0xFF; val g = (it.accent shr 8) and 0xFF; val b2 = it.accent and 0xFF
                "#%02X%02X%02X".format(r, g, b2) == hexColor.uppercase()
            }?.key ?: Palettes.DEFAULT
            Prefs.setPaletteKey(this@WebHomeActivity, key)
        }

        @JavascriptInterface
        fun getSavedAccent(): String {
            val key = Prefs.paletteKey(this@WebHomeActivity)
            val palette = Palettes.ALL.find { it.key == key }
            return if (palette != null) {
                val r = (palette.accent shr 16) and 0xFF
                val g = (palette.accent shr 8) and 0xFF
                val b2 = palette.accent and 0xFF
                "#%02X%02X%02X".format(r, g, b2)
            } else ""
        }

        @JavascriptInterface
        fun showToast(message: String) {
            runOnUiThread { Toast.makeText(this@WebHomeActivity, message, Toast.LENGTH_SHORT).show() }
        }

        @JavascriptInterface
        fun pickStorage() {
            runOnUiThread { storagePicker.launch(null) }
        }

        @JavascriptInterface
        fun getGalleryFiles(): String {
            MediaCatalog.load(applicationContext)
            val items = MediaCatalog.items.value
            val arr = JSONArray()
            items.forEach { m ->
                val obj = JSONObject()
                obj.put("id", m.id)
                obj.put("path", m.sourcePath)
                obj.put("uri", m.uri)
                obj.put("name", m.title.ifBlank { m.name })
                obj.put("ext", m.mime.substringAfter('/'))
                obj.put("size", formatSize(m.bytes))
                obj.put("type", when {
                    m.mime.startsWith("video/") -> "video"
                    m.mime.startsWith("audio/") -> "audio"
                    m.mime.startsWith("image/") -> "image"
                    else -> "video"
                })
                obj.put("duration", "")
                obj.put("date", m.savedAt)
                arr.put(obj)
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun getDownloadHistory(): String {
            JobQueue.load(applicationContext)
            val jobs = JobQueue.jobs.value
            val active = JSONArray()
            val done = JSONArray()
            jobs.forEach { j ->
                val obj = JSONObject()
                obj.put("id", j.id)
                obj.put("title", j.title)
                obj.put("format", j.qualityLabel)
                obj.put("source", try { Uri.parse(j.url).host ?: j.url } catch (_: Exception) { j.url })
                obj.put("quality", j.qualityLabel)
                obj.put("path", j.filePath ?: "")
                obj.put("size", if (j.bytes > 0) formatSize(j.bytes) else "")
                when (j.status) {
                    JobStatus.RUNNING, JobStatus.QUEUED, JobStatus.PAUSED -> {
                        obj.put("progress", (j.progress * 100).toInt())
                        active.put(obj)
                    }
                    JobStatus.DONE -> done.put(obj)
                    else -> {} // FAILED, CANCELED — skip
                }
            }
            val result = JSONObject()
            result.put("active", active)
            result.put("done", done)
            return result.toString()
        }

        @JavascriptInterface
        fun deleteFile(path: String) {
            runOnUiThread {
                val file = managedFile(path) ?: return@runOnUiThread
                val downloadRoot = runCatching { getDownloadDir().canonicalFile }.getOrNull()
                    ?: return@runOnUiThread
                if (!isChildOf(downloadRoot, file)) return@runOnUiThread
                val entry = MediaCatalog.items.value.firstOrNull {
                    it.sourcePath.isNotBlank() && canonicalPathEquals(it.sourcePath, file)
                } ?: return@runOnUiThread
                if (JobQueue.jobs.value.any { it.id == entry.jobId && !it.isFinished }) return@runOnUiThread
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    MediaCatalog.forgetDeleted(this@WebHomeActivity, entry.id)
                    val remaining = MediaCatalog.items.value.filter { it.jobId == entry.jobId }
                    if (remaining.isEmpty()) JobQueue.removeHistory(entry.jobId)
                    else JobQueue.update(entry.jobId) { it.copy(mediaUri = remaining.last().uri) }
                    MediaCatalog.load(this@WebHomeActivity)
                    Toast.makeText(this@WebHomeActivity, "Deleted", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun openFile(path: String) {
            runOnUiThread {
                val file = managedFile(path)
                if (file == null) {
                    Toast.makeText(this@WebHomeActivity, "This file is not in the MediaGrabber library", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                try {
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this@WebHomeActivity, "${packageName}.fileprovider", file
                    )
                    val mime = MediaSaver.guessMime(file) ?: "*/*"
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "Open with"))
                } catch (e: Exception) {
                    Toast.makeText(this@WebHomeActivity, "Cannot open this media file", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun shareFile(path: String) {
            runOnUiThread {
                val file = managedFile(path) ?: return@runOnUiThread
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this@WebHomeActivity, "${packageName}.fileprovider", file
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = MediaSaver.guessMime(file) ?: "*/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "Share via"))
                }
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun reportBug() {
            // Use LogReporter if configured, otherwise open Telegram
            if (LogReporter.isConfigured) {
                ioScope.launch {
                    LogReporter.pushLog(this@WebHomeActivity, "User-reported bug via WebView UI")
                    runOnUiThread { Toast.makeText(this@WebHomeActivity, "Bug report sent", Toast.LENGTH_SHORT).show() }
                }
            } else {
                CommunityLinks.openTelegram(this@WebHomeActivity)
            }
        }

        @JavascriptInterface
        fun checkUpdate() {
            ioScope.launch {
                withContext(Dispatchers.Main) {
                    AppUpdater.checkForUpdate(this@WebHomeActivity, force = true)
                }
            }
        }

        @JavascriptInterface
        fun setWifiOnly(enabled: String) {
            Prefs.setWifiOnly(this@WebHomeActivity, enabled == "true")
        }

        @JavascriptInterface
        fun getClipboardConsent(): String {
            return if (Prefs.watchClipboard(this@WebHomeActivity)) "true" else "false"
        }

        @JavascriptInterface
        fun setClipboardConsent(enabled: String) {
            Prefs.setWatchClipboard(this@WebHomeActivity, enabled == "true")
        }

        @JavascriptInterface
        fun pauseDownload(id: String) {
            val intent = Intent(this@WebHomeActivity, DownloadService::class.java).apply {
                action = DownloadService.ACTION_PAUSE
                putExtra("jobId", id)
            }
            startService(intent)
        }

        @JavascriptInterface
        fun cancelDownload(id: String) {
            val intent = Intent(this@WebHomeActivity, DownloadService::class.java).apply {
                action = DownloadService.ACTION_CANCEL
                putExtra("jobId", id)
            }
            startService(intent)
        }

        @JavascriptInterface
        fun getAppVersion(): String = "${BuildConfig.VERSION_NAME} (vc${BuildConfig.VERSION_CODE})"
    
        @JavascriptInterface
        fun isDebugBuild(): String = BuildConfig.DEBUG.toString()
    
        @JavascriptInterface
        fun runDeveloperDiagnostics() {
            if (!BuildConfig.DEBUG) return
            ioScope.launch {
                val report = runCatching { DeveloperDiagnostics.run(applicationContext) }
                    .getOrElse { "Developer self-check failed: ${DiagnosticRedaction.redact(it.message ?: it.javaClass.simpleName)}" }
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    val body = TextView(this@WebHomeActivity).apply {
                        text = report
                        textSize = 12f
                        setTextIsSelectable(true)
                        setPadding(24, 16, 24, 16)
                    }
                    val scroll = ScrollView(this@WebHomeActivity).apply { addView(body) }
                    AlertDialog.Builder(this@WebHomeActivity)
                        .setTitle("Developer self-checks")
                        .setView(scroll)
                        .setNeutralButton("Copy report") { _, _ ->
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("MediaGrabber diagnostics", report))
                            Toast.makeText(this@WebHomeActivity, "Report copied", Toast.LENGTH_SHORT).show()
                        }
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    // --- Helpers ---

    private fun managedFile(path: String): File? {
        if (path.isBlank()) return null
        val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        if (!file.isFile) return null
        val queueOwns = JobQueue.jobs.value.any { job ->
            job.isFinished && !job.filePath.isNullOrBlank() && canonicalPathEquals(job.filePath!!, file)
        }
        val catalogOwns = MediaCatalog.items.value.any { item ->
            item.sourcePath.isNotBlank() && canonicalPathEquals(item.sourcePath, file)
        }
        return file.takeIf { queueOwns || catalogOwns }
    }

    private fun canonicalPathEquals(path: String, file: File): Boolean =
        runCatching { File(path).canonicalFile == file }.getOrDefault(false)

    private fun isChildOf(root: File, file: File): Boolean {
        val rootPath = root.canonicalPath
        val filePath = file.canonicalPath
        return filePath.startsWith(rootPath + File.separator)
    }

    private fun getDownloadDir(): File {
        val uri = Prefs.treeUri(this)
        val base = if (uri.isNotEmpty()) {
            try {
                val docId = DocumentsContract.getTreeDocumentId(Uri.parse(uri))
                val path = docId.replace("primary:", "")
                File(android.os.Environment.getExternalStorageDirectory(), path)
            } catch (_: Exception) {
                File(android.os.Environment.getExternalStorageDirectory(), "MediaGrabber")
            }
        } else {
            File(android.os.Environment.getExternalStorageDirectory(), "MediaGrabber")
        }
        if (!base.exists()) base.mkdirs()
        return base
    }

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        bytes < 1024 * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        else -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    }
}
