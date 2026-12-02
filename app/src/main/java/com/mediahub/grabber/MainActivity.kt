package com.mediahub.grabber

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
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
import com.mediahub.grabber.ui.LiquidGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var activeAdapter: JobAdapter
    private lateinit var completedAdapter: JobAdapter
    private var showActive = true
    private var observedJobs = false
    private var seenIds = emptySet<String>()
    private var clipboardCandidate: String? = null

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pickBatchFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importBatchUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        // Liquid Glass setup: edge-to-edge insets, API 31+ backdrop blur, spring physics
        LiquidGlass.enableEdgeToEdge(this, b.rootContainer)
        LiquidGlass.applyBackdropBlur(b.auroraBackdrop, 48f)
        LiquidGlass.attachPressSpring(
            b.btnPaste, b.btnBatchImport, b.btnFetch,
            b.btnSettings, b.btnLog, b.btnEngine,
            b.destChip, b.btnMp3Quick, b.tabActive, b.tabDone,
            b.btnPasteFirst, b.clipBanner
        )
        LiquidGlass.entranceFadeSlide(b.inputCard, 40L)
        LiquidGlass.entranceFadeSlide(b.downloadTabs, 90L)

        askNotifications()
        JobQueue.load(this)

        activeAdapter = makeAdapter()
        completedAdapter = makeAdapter()
        b.recycler.layoutManager = LinearLayoutManager(this)
        b.recycler.adapter = activeAdapter
        b.tabActive.setOnClickListener { showActive = true; renderDownloadTabs() }
        b.tabDone.setOnClickListener { showActive = false; renderDownloadTabs() }

        b.btnPaste.setOnClickListener { pasteFromClipboard() }
        b.btnBatchImport.setOnClickListener {
            pickBatchFile.launch(arrayOf("text/*", "application/vnd.apple.mpegurl", "audio/x-mpegurl", "*/*"))
        }
        b.btnFetch.setOnClickListener { fetch() }
        b.clipBanner.setOnClickListener {
            val url = clipboardCandidate ?: return@setOnClickListener
            b.urlInput.setText(url)
            b.clipBanner.visibility = View.GONE
            fetch()
        }
        b.btnClear.setOnClickListener {
            JobQueue.clearFinished(); JobQueue.saveAsync(this)
            toast("History cleared")
        }
        b.btnPasteFirst.setOnClickListener { pasteFromClipboard() }
        b.btnEngine.setOnClickListener { updateEngine() }
        b.btnLog.setOnClickListener { showLog() }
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
            toast(if (now) "Audio downloads will be MP3" else "Audio downloads keep the original stream")
        }
        renderMp3Quick()
        renderRecent()
        b.destLabel.text = Prefs.destinationLabel(this)
        b.supportLine.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                JobQueue.jobs.collect { jobs ->
                    val active = jobs.filter { it.status != JobStatus.DONE }
                    val completed = jobs.filter { it.status == JobStatus.DONE }.sortedByDescending { it.finishedAt }
                    val added = if (observedJobs) active.firstOrNull { it.id !in seenIds && (it.status == JobStatus.QUEUED || it.status == JobStatus.RUNNING) } else null
                    observedJobs = true
                    seenIds = jobs.mapTo(mutableSetOf()) { it.id }
                    if (added != null) showActive = true
                    activeAdapter.submit(active, if (added != null) Runnable {
                        val index = activeAdapter.currentList.indexOfFirst { it.id == added.id }
                        if (showActive && index >= 0) b.recycler.smoothScrollToPosition(index)
                    } else null)
                    completedAdapter.submit(completed)
                    b.tabActive.text = getString(R.string.tab_active_count, active.size)
                    b.tabDone.text = getString(R.string.tab_downloaded_count, completed.size)
                    renderDownloadTabs(active.size, completed.size)
                    val running = active.any { it.status == JobStatus.RUNNING || it.status == JobStatus.QUEUED }
                    b.activeBar.visibility = if (running) View.VISIBLE else View.GONE
                    renderRecent()
                }
            }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val ctx = applicationContext
            runCatching { Ytdlp.initCore(ctx) { msg ->
                runOnUiThread { b.engineStatus.text = msg }
            } }
            runOnUiThread {
                b.engineStatus.text = buildString {
                    append("Ready · yt-dlp ").append(Ytdlp.version.ifEmpty { "?" })
                    append(" · ").append(if (Native.isNative()) "rust-turbo" else "kotlin-turbo")
                    if (Ytdlp.warmStats.isNotEmpty()) append(" · ").append(Ytdlp.warmStats)
                }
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

    private fun maybeStartClipWatcher()
        lifecycleScope.launch {
            AppUpdater.checkForUpdate(this@MainActivity)?.let {
                AppUpdater.showUpdateDialog(this@MainActivity, it)
            }
        } {
        if (!Prefs.watchClipboard(this)) return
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
            checkClipboardBanner()
        }
    }

    private fun checkClipboardBanner() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = runCatching {
            cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        }.getOrDefault("")
        val url = Regex("https?://\\S+").find(text)?.value
        val current = b.urlInput.text?.toString()?.trim().orEmpty()
        if (url != null && url != lastHandled && url != current) {
            clipboardCandidate = url
            val platform = FastMetaProbe.detectPlatform(url)
            b.clipBannerText.text = "${platform.displayName} link on clipboard"
            b.clipBanner.visibility = View.VISIBLE
        } else {
            clipboardCandidate = null
            b.clipBanner.visibility = View.GONE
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
                if (obj.has("error")) {
                    toast(obj.optString("error", "Parse failed"))
                    return@onSuccess
                }
                val entries = obj.optJSONArray("entries")
                val count = entries?.length() ?: 0
                if (count == 0) {
                    toast("No downloadable links found in file")
                    return@onSuccess
                }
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
        b.btnMp3Quick.text = if (on) "MP3 mode · on" else "+ MP3 mode"
        b.btnMp3Quick.setTextColor(getColor(if (on) R.color.accent2 else R.color.muted))
        b.btnMp3Quick.setBackgroundResource(if (on) R.drawable.bg_pill_active else R.drawable.bg_pill)
    }

    private fun renderRecent() {
        val jobs = JobQueue.jobs.value
        val links = jobs.map { it.url to it.title }
            .distinctBy { it.first }
            .take(6)
        b.recentRow.removeAllViews()
        b.recentScroll.visibility = if (links.size < 2) View.GONE else View.VISIBLE
        if (links.size < 2) return
        val pad = (8 * resources.displayMetrics.density).toInt()
        for ((url, title) in links) {
            val chip = TextView(this)
            chip.text = title.take(22)
            chip.setTextColor(getColor(R.color.text))
            chip.textSize = 11f
            chip.maxLines = 1
            chip.ellipsize = android.text.TextUtils.TruncateAt.END
            chip.setBackgroundResource(R.drawable.bg_pill)
            chip.setPadding(pad * 2, pad, pad * 2, pad)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = pad
            chip.layoutParams = lp
            LiquidGlass.attachPressSpring(chip)
            chip.setOnClickListener {
                b.urlInput.setText(url)
                fetch()
            }
            b.recentRow.addView(chip)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
        maybeStartClipWatcher()
        lifecycleScope.launch {
            AppUpdater.checkForUpdate(this@MainActivity)?.let {
                AppUpdater.showUpdateDialog(this@MainActivity, it)
            }
        }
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
        fetch()
    }

    private var lastHandled: String = ""

    private fun showLog() {
        val text = Diag.dump(this)
        MaterialAlertDialogBuilder(this)
            .setTitle("Diagnostics")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("grabber-log", text))
                toast("Log copied")
            }
            .setNegativeButton("Clear") { _, _ ->
                InfoCache.clear(this); toast("Cache cleared")
            }
            .show()
    }

    private fun updateEngine() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Update download engine")
            .setMessage("Fetches the latest yt-dlp release (a few MB). Do this whenever a site stops working.")
            .setPositiveButton("Update") { _, _ ->
                b.engineStatus.text = "Updating engine…"
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            Ytdlp.init(applicationContext)
                            Ytdlp.updateEngine(applicationContext)
                        }
                    }
                    res.onSuccess { status ->
                        b.engineStatus.text = "Engine ready · yt-dlp ${Ytdlp.version.ifEmpty { "?" }}"
                        MaterialAlertDialogBuilder(this@MainActivity)
                            .setTitle("Engine updated")
                            .setMessage("Status: $status\nyt-dlp: ${Ytdlp.version}\nrust core: ${Native.version()}")
                            .setPositiveButton("OK", null).show()
                    }.onFailure {
                        b.engineStatus.text = "Update failed"
                        toast("Update failed: ${it.message?.take(80)}")
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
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
            b.clipBanner.visibility = View.GONE
            toast("Link pasted")
        } else {
            toast("Clipboard has no link")
        }
    }

    private fun fetch() {
        val url = b.urlInput.text?.toString()?.trim().orEmpty()
        if (!url.startsWith("http")) { toast("Paste a full link starting with http"); return }

        hideKeyboard()
        Ytdlp.pauseWarmUp()
        lastHandled = url
        b.clipBanner.visibility = View.GONE

        val started = System.currentTimeMillis()
        val cached = InfoCache.get(this, url)
        val quick = cached ?: FastMetaProbe.quickInfoWithPlatform(url)

        b.engineStatus.text = if (cached != null)
            "Ready · from cache in ${System.currentTimeMillis() - started} ms"
        else
            "Ready · opened in ${System.currentTimeMillis() - started} ms"
        showOptions(url, quick)
    }

    private fun looksLikeCollection(url: String): Boolean {
        val u = url.lowercase()
        return u.contains("list=") || u.contains("/playlist") || u.contains("/sets/") ||
            u.contains("/channel/") || u.contains("/@") || u.contains("/user/") ||
            u.contains("/c/") || Regex("/(videos|shorts|reels)/?$").containsMatchIn(u)
    }

    private fun showOptions(url: String, info: MediaInfo) {
        Selection.url = url
        Selection.media = info
        Selection.refined = false
        Selection.collectionMode = looksLikeCollection(url) || info.isCollection
        Selection.thumbJob = info.thumbnail?.takeIf { it.startsWith("http") }?.let {
            lifecycleScope.async(Dispatchers.IO) { Thumbs.load(it, 640) }
        }
        val playlist = Playlist.looksLikePlaylist(url) && !url.contains("watch?v=")
        Selection.playlistMode = playlist
        startActivity(
            Intent(this, if (playlist) PlaylistActivity::class.java else PickActivity::class.java)
        )
    }

    private fun openFile(job: Job) {
        val i = MediaSaver.openIntent(this, job.mediaUri)
        if (i == null) {
            val path = job.filePath
            if (path == null) { toast("File no longer available"); return }
            val f = java.io.File(path)
            if (!f.exists()) { toast("File was moved or deleted"); return }
            toast("Saving to Gallery…")
            lifecycleScope.launch(Dispatchers.IO) {
                val uri = MediaSaver.publish(applicationContext, f, job.kind)
                withContext(Dispatchers.Main) {
                    if (uri != null) runCatching { startActivity(MediaSaver.openIntent(this@MainActivity, uri.toString())) }
                    else toast("Could not open file")
                }
            }
            return
        }
        runCatching { startActivity(i) }.onFailure { toast("No app can open this file") }
    }

    private fun hideKeyboard() {
        runCatching {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(b.urlInput.windowToken, 0)
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
