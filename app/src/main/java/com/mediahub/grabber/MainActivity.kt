package com.mediahub.grabber

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mediahub.grabber.databinding.ActivityMainBinding
import com.mediahub.grabber.engine.AppUpdater
import com.mediahub.grabber.engine.FastMetaProbe
import com.mediahub.grabber.ui.ClipboardSheetDialog
import com.mediahub.grabber.ui.LiquidGlass
import com.mediahub.grabber.ui.PlayerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var activeAdapter: JobAdapter
    private lateinit var completedAdapter: JobAdapter
    private var showActive = true
    private var observedJobs = false
    private var seenIds = emptySet<String>()
    private var currentNav = 0
    private var webInitialized = false
    private var lastClipboardPrompted: String = ""
    private var lastHandled: String = ""

    private val adHosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "ads.yahoo.com", "adnxs.com", "taboola.com",
        "outbrain.com", "scorecardresearch.com"
    )

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pickBatchFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importBatchUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        LiquidGlass.enableEdgeToEdge(this, b.rootContainer)
        LiquidGlass.applyBackdropBlur(b.auroraBackdrop, 48f)
        LiquidGlass.attachPressSpring(
            b.btnPaste, b.btnBatchImport, b.btnFetch, b.btnSettings,
            b.destChip, b.btnMp3Quick, b.tabActive, b.tabDone,
            b.btnPasteFirst, b.navGrab, b.navBrowse, b.navDownloads, b.btnWebGrab
        )
        LiquidGlass.entranceFadeSlide(b.inputCard, 40L)

        askNotifications()
        JobQueue.load(this)
        if (JobQueue.queued().isNotEmpty()) DownloadService.start(this)

        activeAdapter = makeAdapter()
        completedAdapter = makeAdapter()
        b.recycler.layoutManager = LinearLayoutManager(this)
        b.recycler.adapter = activeAdapter

        b.navGrab.setOnClickListener { switchNav(0) }
        b.navBrowse.setOnClickListener { switchNav(1) }
        b.navDownloads.setOnClickListener { switchNav(2) }

        b.tabActive.setOnClickListener { showActive = true; renderDownloadTabs() }
        b.tabDone.setOnClickListener { showActive = false; renderDownloadTabs() }

        b.btnPaste.setOnClickListener { pasteFromClipboard() }
        b.btnBatchImport.setOnClickListener {
            pickBatchFile.launch(arrayOf("text/*", "application/vnd.apple.mpegurl", "audio/x-mpegurl", "*/*"))
        }
        b.btnFetch.setOnClickListener { fetch() }
        b.btnClear.setOnClickListener {
            JobQueue.clearFinished(); JobQueue.saveAsync(this)
            toast("History cleared")
        }
        b.btnPasteFirst.setOnClickListener { pasteFromClipboard() }
        b.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        b.destChip.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        b.btnMp3Quick.setOnClickListener {
            val now = !Prefs.mp3Default(this)
            Prefs.setMp3Default(this, now)
            renderMp3Quick()
            toast(if (now) "Audio downloads will be MP3" else "Audio downloads keep original stream")
        }

        setupPlatformShortcuts()
        renderMp3Quick()
        renderRecent()
        b.destLabel.text = Prefs.destinationLabel(this)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                JobQueue.jobs.collect { jobs ->
                    val active = jobs.filter { it.status != JobStatus.DONE }
                    val completed = jobs.filter { it.status == JobStatus.DONE }.sortedByDescending { it.finishedAt }
                    val added = if (observedJobs) active.firstOrNull { it.id !in seenIds && (it.status == JobStatus.QUEUED || it.status == JobStatus.RUNNING) } else null
                    observedJobs = true
                    seenIds = jobs.mapTo(mutableSetOf()) { it.id }
                    if (added != null) {
                        showActive = true
                        switchNav(2)
                    }
                    activeAdapter.submit(active, if (added != null) Runnable {
                        val index = activeAdapter.currentList.indexOfFirst { it.id == added.id }
                        if (showActive && index >= 0) b.recycler.smoothScrollToPosition(index)
                    } else null)
                    completedAdapter.submit(completed)
                    b.tabActive.text = getString(R.string.tab_active_count, active.size)
                    b.tabDone.text = getString(R.string.tab_downloaded_count, completed.size)
                    b.navDownloads.text = if (active.isNotEmpty()) "${getString(R.string.nav_downloads)} (${active.size})" else getString(R.string.nav_downloads)
                    renderDownloadTabs(active.size, completed.size)
                    val running = active.any { it.status == JobStatus.RUNNING || it.status == JobStatus.QUEUED }
                    b.activeBar.visibility = if (running) View.VISIBLE else View.GONE
                    renderRecent()
                }
            }
        }

        // Silent background engine init + auto-update (once every 24h, zero UI clutter)
        lifecycleScope.launch(Dispatchers.IO) {
            val ctx = applicationContext
            runCatching { Ytdlp.initCore(ctx) }
            val now = System.currentTimeMillis()
            if (now - Prefs.lastEngineCheckMs(ctx) > 24L * 60 * 60 * 1000) {
                Prefs.setLastEngineCheckMs(ctx, now)
                runCatching { Ytdlp.updateEngine(ctx) }
            }
        }

        handleShareIntent(intent)
        maybeStartClipWatcher()
        lifecycleScope.launch {
            AppUpdater.checkForUpdate(this@MainActivity)?.let {
                AppUpdater.showUpdateDialog(this@MainActivity, it)
            }
        }
    }

    private fun switchNav(index: Int) {
        currentNav = index
        b.viewFlipper.displayedChild = index
        val tabs = listOf(b.navGrab, b.navBrowse, b.navDownloads)
        tabs.forEachIndexed { i, tv ->
            val on = i == index
            tv.setBackgroundResource(if (on) R.drawable.bg_pill_active else R.drawable.bg_pill)
            tv.setTextColor(getColor(if (on) R.color.text else R.color.muted))
        }
        if (index == 1 && !webInitialized) {
            initBrowser()
        }
    }

    private fun setupPlatformShortcuts() {
        val sites = listOf(
            "YouTube" to "https://m.youtube.com",
            "TikTok" to "https://www.tiktok.com",
            "Instagram" to "https://www.instagram.com",
            "X" to "https://x.com",
            "Facebook" to "https://m.facebook.com",
            "Reddit" to "https://www.reddit.com",
            "SoundCloud" to "https://m.soundcloud.com"
        )
        val pad = (10 * resources.displayMetrics.density).toInt()
        for ((name, url) in sites) {
            val chip = TextView(this).apply {
                text = name
                setTextColor(getColor(R.color.text))
                textSize = 12f
                setBackgroundResource(R.drawable.bg_pill)
                setPadding(pad * 2, pad, pad * 2, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = pad }
                setOnClickListener {
                    switchNav(1)
                    b.webView.loadUrl(url)
                }
            }
            LiquidGlass.attachPressSpring(chip)
            b.platformShortcuts.addView(chip)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initBrowser() {
        webInitialized = true
        b.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }
        b.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                b.webProgress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                b.webProgress.progress = newProgress
            }
        }
        b.webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val host = request?.url?.host?.lowercase().orEmpty()
                if (adHosts.any { host == it || host.endsWith(".$it") }) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank()) b.webUrlInput.setText(url)
            }
        }
        b.webBack.setOnClickListener { if (b.webView.canGoBack()) b.webView.goBack() }
        b.webReload.setOnClickListener { b.webView.reload() }
        b.webUrlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                val raw = b.webUrlInput.text?.toString()?.trim().orEmpty()
                val target = if (raw.startsWith("http")) raw else "https://$raw"
                b.webView.loadUrl(target)
                hideKeyboard()
                true
            } else false
        }
        b.btnWebGrab.setOnClickListener {
            val currentUrl = b.webView.url ?: b.webUrlInput.text?.toString()?.trim().orEmpty()
            if (currentUrl.startsWith("http")) {
                openUrlInPicker(currentUrl)
            } else {
                toast("Open a video page first")
            }
        }
        b.webView.loadUrl("https://m.youtube.com")
    }

    private fun maybeStartClipWatcher() {
        if (!Prefs.watchClipboard(this)) {
            ClipWatch.stop(applicationContext)
            ClipWatch.dismiss(this)
            return
        }
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) return
        ClipWatch.start(applicationContext)
    }

    private fun makeAdapter() = JobAdapter(
        onOpen = { openFile(it) },
        onCancel = { job ->
            startService(Intent(this, DownloadService::class.java).apply {
                action = DownloadService.ACTION_CANCEL
                putExtra("jobId", job.id)
            })
        },
        onPause = { job ->
            startService(Intent(this, DownloadService::class.java).apply {
                action = DownloadService.ACTION_PAUSE
                putExtra("jobId", job.id)
            })
        },
        onResume = { job ->
            startService(Intent(this, DownloadService::class.java).apply {
                action = DownloadService.ACTION_RESUME
                putExtra("jobId", job.id)
            })
        }
    )

    private fun renderDownloadTabs(
        activeCount: Int = JobQueue.jobs.value.count { it.status != JobStatus.DONE },
        doneCount: Int = JobQueue.jobs.value.count { it.status == JobStatus.DONE }
    ) {
        val selectedAdapter = if (showActive) activeAdapter else completedAdapter
        if (b.recycler.adapter !== selectedAdapter) b.recycler.adapter = selectedAdapter
        b.tabActive.setBackgroundResource(if (showActive) R.drawable.bg_pill_active else R.drawable.bg_pill)
        b.tabDone.setBackgroundResource(if (showActive) R.drawable.bg_pill else R.drawable.bg_pill_active)
        b.tabActive.setTextColor(getColor(if (showActive) R.color.text else R.color.muted))
        b.tabDone.setTextColor(getColor(if (!showActive) R.color.text else R.color.muted))
        b.empty.visibility = if ((if (showActive) activeCount else doneCount) == 0) View.VISIBLE else View.GONE
    }

    override fun onResume() {
        super.onResume()
        if (::b.isInitialized) {
            b.destLabel.text = Prefs.destinationLabel(this)
            maybeStartClipWatcher()
            maybeShowClipboardPopup()
        }
    }

    /** Auto-detects copied links and shows the resizable Liquid Glass pop-up sheet. */
    private fun maybeShowClipboardPopup() {
        if (!Prefs.watchClipboard(this)) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = runCatching {
            cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        }.getOrDefault("")
        val url = Regex("https?://\\S+").find(text)?.value ?: return
        val current = b.urlInput.text?.toString()?.trim().orEmpty()
        if (url == lastClipboardPrompted || url == lastHandled || url == current) return
        lastClipboardPrompted = url
        if (supportFragmentManager.findFragmentByTag("clip_sheet") == null) {
            ClipboardSheetDialog.newInstance(url).show(supportFragmentManager, "clip_sheet")
        }
    }

    private fun importBatchUri(uri: Uri) {
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val content = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("Could not read file")
                    val name = uri.lastPathSegment ?: "batch.txt"
                    val jsonStr = if (Native.isNative()) Native.parseBatchFile(content, name)
                    else error("Batch parser requires native core")
                    JSONObject(jsonStr)
                }
            }
            res.onSuccess { obj ->
                if (obj.has("error")) { toast(obj.optString("error", "Parse failed")); return@onSuccess }
                val entries = obj.optJSONArray("entries")
                val count = entries?.length() ?: 0
                if (count == 0) { toast("No downloadable links found in file"); return@onSuccess }
                val skipped = obj.optJSONArray("skipped_items")?.length() ?: 0
                val dupes = obj.optInt("duplicate_count", 0)
                val fmt = obj.optString("format", "TXT")
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Import $count $fmt links?")
                    .setMessage("Found $count valid media links ($dupes duplicates, $skipped skipped). Queue all with Best quality?")
                    .setPositiveButton("Queue $count") { _, _ ->
                        val parallel = Prefs.parallelDownloads(this@MainActivity).coerceIn(1, 10)
                        val row = FormatRow(Kind.VIDEO, "bv*+ba/b", "Best", "", 0, 0, 0, false, 100)
                        for (i in 0 until count) {
                            val e = entries!!.getJSONObject(i)
                            Enqueuer.enqueue(
                                ctx = this@MainActivity,
                                url = e.getString("url"),
                                title = e.optString("title").ifBlank { e.getString("url") },
                                uploader = e.optString("group"),
                                kind = Kind.VIDEO,
                                row = row,
                                label = "Best",
                                audioFormat = if (Prefs.mp3Default(this@MainActivity)) "mp3" else null,
                                playlist = false,
                                preset = true,
                                parallel = parallel,
                                playlistIndex = i + 1
                            )
                        }
                        toast("Queued $count downloads ($parallel parallel)")
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }.onFailure {
                toast("Batch import failed: ${it.message?.take(60)}")
            }
        }
    }

    private fun renderMp3Quick() {
        val on = Prefs.mp3Default(this)
        b.btnMp3Quick.text = if (on) "MP3 · on" else "+ MP3"
        b.btnMp3Quick.setTextColor(getColor(if (on) R.color.accent2 else R.color.muted))
        b.btnMp3Quick.setBackgroundResource(if (on) R.drawable.bg_pill_active else R.drawable.bg_pill)
    }

    private fun renderRecent() {
        val jobs = JobQueue.jobs.value
        val links = jobs.map { it.url to it.title }.distinctBy { it.first }.take(6)
        b.recentRow.removeAllViews()
        b.recentScroll.visibility = if (links.size < 2) View.GONE else View.VISIBLE
        if (links.size < 2) return
        val pad = (8 * resources.displayMetrics.density).toInt()
        for ((url, title) in links) {
            val chip = TextView(this).apply {
                text = title.take(22)
                setTextColor(getColor(R.color.text))
                textSize = 11f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setBackgroundResource(R.drawable.bg_pill)
                setPadding(pad * 2, pad, pad * 2, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = pad }
                setOnClickListener { openUrlInPicker(url) }
            }
            LiquidGlass.attachPressSpring(chip)
            b.recentRow.addView(chip)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
        maybeStartClipWatcher()
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val url = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString ?: return
            else -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                Regex("https?://\\S+").find(text)?.value ?: return
            }
        }
        b.urlInput.setText(url)
        if (url == lastHandled) return
        lastHandled = url
        if (Prefs.askOnLink(this)) {
            startActivity(Intent(this, AskActivity::class.java).putExtra(AskActivity.EXTRA_URL, url))
        } else openUrlInPicker(url)
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        val url = Regex("https?://\\S+").find(text)?.value
        if (url != null) {
            b.urlInput.setText(url)
            toast("Link pasted")
        } else {
            toast("Clipboard has no link")
        }
    }

    private fun fetch() {
        val url = b.urlInput.text?.toString()?.trim().orEmpty()
        if (!url.startsWith("http")) { toast("Paste a full link starting with http"); return }
        openUrlInPicker(url)
    }

    private fun openUrlInPicker(url: String) {
        hideKeyboard()
        Ytdlp.pauseWarmUp()
        lastHandled = url
        val cached = InfoCache.get(this, url)
        val quick = cached ?: FastMetaProbe.quickInfoWithPlatform(url)
        Selection.url = url
        Selection.media = quick
        Selection.refined = cached != null
        Selection.collectionMode = looksLikeCollection(url) || quick.isCollection
        Selection.thumbJob = quick.thumbnail?.takeIf { it.startsWith("http") }?.let {
            lifecycleScope.async(Dispatchers.IO) { Thumbs.load(it, 640) }
        }
        val playlist = Playlist.looksLikePlaylist(url) && !url.contains("watch?v=")
        Selection.playlistMode = playlist
        startActivity(
            Intent(this, if (playlist) PlaylistActivity::class.java else PickActivity::class.java)
        )
    }

    private fun looksLikeCollection(url: String): Boolean {
        val u = url.lowercase()
        return u.contains("list=") || u.contains("/playlist") || u.contains("/sets/") ||
            u.contains("/channel/") || u.contains("/@") || u.contains("/user/") ||
            u.contains("/c/") || Regex("/(videos|shorts|reels)/?$").containsMatchIn(u)
    }

    private fun openFile(job: Job) {
        val uriStr = job.mediaUri
        if (uriStr != null) {
            val mime = if (job.kind == Kind.AUDIO) "audio/*" else "video/*"
            startActivity(Intent(this, PlayerActivity::class.java).apply {
                putExtra("uri", uriStr)
                putExtra("title", job.title)
                putExtra("mime", mime)
            })
            return
        }
        val path = job.filePath
        if (path == null) { toast("File no longer available"); return }
        val f = java.io.File(path)
        if (!f.exists()) { toast("File was moved or deleted"); return }
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra("uri", Uri.fromFile(f).toString())
            putExtra("title", job.title)
            putExtra("mime", if (job.kind == Kind.AUDIO) "audio/*" else "video/*")
        })
    }

    private fun hideKeyboard() {
        runCatching {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(b.urlInput.windowToken, 0)
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
