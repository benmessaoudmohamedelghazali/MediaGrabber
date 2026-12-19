package com.mediahub.grabber

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.mediahub.grabber.engine.FastMetaProbe
import com.mediahub.grabber.engine.LogReporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/**
 * Native v6 entry point. Existing download engines and format selection stay intact
 * while the home and queue surfaces move to a native Android experience.
 */
class V6HomeActivity : AppCompatActivity() {

    private lateinit var page: LinearLayout
    private lateinit var pageContent: LinearLayout
    private lateinit var urlInput: TextInputEditText
    private lateinit var fetchButton: MaterialButton
    private lateinit var queueSummary: TextView
    private var activeTab = Tab.HOME
    private var loadingLink = false

    private enum class Tab { HOME, QUEUE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = getColor(R.color.bg)
        window.navigationBarColor = getColor(R.color.bg)

        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
        }
        page.addView(buildHeader(), LinearLayout.LayoutParams(-1, dp(76)))

        val scroll = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
            setPadding(0, 0, 0, dp(12))
        }
        pageContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(22))
        }
        scroll.addView(pageContent, android.widget.FrameLayout.LayoutParams(-1, -2))
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(buildBottomNavigation(), LinearLayout.LayoutParams(-1, dp(68)))
        setContentView(page)

        renderHome()
        handleIncomingIntent(intent)

        lifecycleScope.launch(Dispatchers.IO) {
            JobQueue.load(applicationContext)
            runCatching { MediaCatalog.backfill(applicationContext, JobQueue.jobs.value) }
            if (JobQueue.queued().isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) DownloadService.start(this@V6HomeActivity)
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                JobQueue.jobs.collect { jobs ->
                    if (activeTab == Tab.HOME) renderQueueSummary(jobs) else renderQueue(jobs)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val shared = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }.orEmpty()
        val url = Regex("https?://[^\\s<>\\\"']+").find(shared)?.value?.trimEnd('.', ',', ')', ']')
        if (!url.isNullOrBlank()) {
            if (::urlInput.isInitialized) urlInput.setText(url)
            window.decorView.post { resolveLink(url) }
        }
    }

    private fun buildHeader(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(20), dp(10), dp(20), dp(4))
        val mark = TextView(this@V6HomeActivity).apply {
            text = "M"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.cta_text))
            background = rounded(getColor(R.color.accent), 16)
        }
        addView(mark, LinearLayout.LayoutParams(dp(48), dp(48)))
        val labels = LinearLayout(this@V6HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        labels.addView(text("MediaGrabber", 19f, R.color.text, true))
        labels.addView(text("A faster, calmer download flow", 11f, R.color.muted))
        addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        val preview = TextView(this@V6HomeActivity).apply {
            text = "V6 PREVIEW"
            textSize = 10f
            letterSpacing = .08f
            setTextColor(getColor(R.color.accent))
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = rounded(getColor(R.color.glass_fill_active), 30)
        }
        addView(preview)
    }

    private fun buildBottomNavigation(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(6), dp(8), dp(8))
        setBackgroundColor(getColor(R.color.surface))
        addView(navItem("⌂", "Home", activeTab == Tab.HOME) { showTab(Tab.HOME) }, LinearLayout.LayoutParams(0, -1, 1f))
        addView(navItem("≋", "Queue", activeTab == Tab.QUEUE) { showTab(Tab.QUEUE) }, LinearLayout.LayoutParams(0, -1, 1f))
        addView(navItem("▦", "Library", false) {
            startActivity(Intent(this@V6HomeActivity, GalleryActivity::class.java))
        }, LinearLayout.LayoutParams(0, -1, 1f))
        addView(navItem("⚙", "Settings", false) {
            startActivity(Intent(this@V6HomeActivity, SettingsActivity::class.java))
        }, LinearLayout.LayoutParams(0, -1, 1f))
    }

    private fun navItem(symbol: String, label: String, selected: Boolean, click: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
            addView(text(symbol, 21f, if (selected) R.color.accent else R.color.muted, true))
            addView(text(label, 10f, if (selected) R.color.accent else R.color.muted, selected))
        }

    private fun renderHome() {
        activeTab = Tab.HOME
        pageContent.removeAllViews()
        pageContent.addView(text("Your media.\nReady when you are.", 31f, R.color.text, true))
        pageContent.addView(text(
            "Paste a link or share it from another app. Choose the quality, then let the queue handle the rest.",
            14f, R.color.muted
        ), lp(-1, -2, 10))

        val downloadCard = card(R.color.surface)
        val cardBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        cardBody.addView(text("NEW DOWNLOAD", 11f, R.color.accent, true))
        cardBody.addView(text("Add a media link", 19f, R.color.text, true), lp(-1, -2, 5))
        cardBody.addView(text("Video, audio, photos and playlists", 12f, R.color.muted), lp(-1, -2, 3))

        val inputLayout = TextInputLayout(this).apply {
            hint = "Paste a link here"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            boxStrokeColor = getColor(R.color.input_stroke)
            setBoxCornerRadii(dp(14).toFloat(), dp(14).toFloat(), dp(14).toFloat(), dp(14).toFloat())
            setBoxBackgroundColor(getColor(R.color.surface))
        }
        urlInput = TextInputEditText(this).apply {
            isSingleLine = true
            textSize = 14f
            setTextColor(getColor(R.color.text))
            setHintTextColor(getColor(R.color.muted))
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    hideKeyboard()
                    resolveLink(urlInput.text?.toString().orEmpty())
                    true
                } else false
            }
        }
        inputLayout.addView(urlInput)
        cardBody.addView(inputLayout, lp(-1, -2, 16))

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(button("Paste", R.color.glass_fill_strong, R.color.text) {
            pasteFromClipboard()
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(8) })
        fetchButton = button("Find media  →", R.color.accent, R.color.cta_text) {
            hideKeyboard()
            resolveLink(urlInput.text?.toString().orEmpty())
        }
        buttons.addView(fetchButton, LinearLayout.LayoutParams(0, dp(52), 1.6f))
        cardBody.addView(buttons, lp(-1, dp(52), 12))
        downloadCard.addView(cardBody)
        pageContent.addView(downloadCard, lp(-1, -2, 22))

        pageContent.addView(text("BUILT FOR THE WAY YOU DOWNLOAD", 11f, R.color.muted, true), lp(-1, -2, 24))
        val featureRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        featureRow.addView(featureCard("⚡", "Quick link\ninspection"), LinearLayout.LayoutParams(0, dp(106), 1f).apply { marginEnd = dp(8) })
        featureRow.addView(featureCard("↗", "Playlist\nbatch queue"), LinearLayout.LayoutParams(0, dp(106), 1f).apply { marginEnd = dp(8) })
        featureRow.addView(featureCard("↻", "Pause &\nresume"), LinearLayout.LayoutParams(0, dp(106), 1f))
        pageContent.addView(featureRow, lp(-1, dp(106), 10))

        pageContent.addView(text("YOUR DOWNLOADS", 11f, R.color.muted, true), lp(-1, -2, 25))
        queueSummary = text("Loading your queue…", 14f, R.color.text)
        pageContent.addView(queueSummary, lp(-1, -2, 8))
        pageContent.addView(button("Open download queue", R.color.glass_fill_strong, R.color.accent) {
            showTab(Tab.QUEUE)
        }, lp(-1, dp(48), 10))

        val communityCard = card(R.color.surface)
        val communityBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(15))
        }
        communityBody.addView(text("Need a hand?", 17f, R.color.text, true))
        communityBody.addView(text("Join the community or send an optional, redacted bug report.", 12f, R.color.muted), lp(-1, -2, 4))
        val communityButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        communityButtons.addView(button("Telegram group", R.color.glass_fill_strong, R.color.text) {
            CommunityLinks.openTelegram(this@V6HomeActivity)
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) })
        communityButtons.addView(button("Report a bug", R.color.accent, R.color.cta_text) {
            confirmBugReport()
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        communityBody.addView(communityButtons, lp(-1, dp(44), 12))
        communityCard.addView(communityBody)
        pageContent.addView(communityCard, lp(-1, -2, 24))
        renderQueueSummary(JobQueue.jobs.value)
    }

    private fun featureCard(symbol: String, label: String): MaterialCardView = card(R.color.surface).apply {
        val body = LinearLayout(this@V6HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(8), dp(10))
        }
        body.addView(text(symbol, 22f, R.color.accent, true))
        body.addView(text(label, 11f, R.color.text, true), lp(-1, -2, 6))
        addView(body)
    }

    private fun renderQueueSummary(jobs: List<Job>) {
        if (!::queueSummary.isInitialized) return
        val active = jobs.count { it.status == JobStatus.RUNNING || it.status == JobStatus.QUEUED || it.status == JobStatus.PAUSED }
        val done = jobs.count { it.status == JobStatus.DONE }
        queueSummary.text = when {
            active == 0 && done == 0 -> "Nothing in your queue yet. Add a link to get started."
            active == 0 -> "$done completed download" + if (done == 1) "" else "s"
            else -> "$active active · $done completed"
        }
    }

    private fun showTab(tab: Tab) {
        if (tab == activeTab && tab == Tab.QUEUE) return
        when (tab) {
            Tab.HOME -> renderHome()
            Tab.QUEUE -> {
                activeTab = Tab.QUEUE
                renderQueue(JobQueue.jobs.value)
            }
        }
        page.removeViewAt(page.childCount - 1)
        page.addView(buildBottomNavigation(), LinearLayout.LayoutParams(-1, dp(68)))
    }

    private fun renderQueue(jobs: List<Job>) {
        if (activeTab != Tab.QUEUE || !::pageContent.isInitialized) return
        pageContent.removeAllViews()
        pageContent.addView(text("Download queue", 28f, R.color.text, true))
        pageContent.addView(text("Track progress and manage downloads.", 13f, R.color.muted), lp(-1, -2, 5))
        val active = jobs.count { it.status == JobStatus.RUNNING || it.status == JobStatus.QUEUED || it.status == JobStatus.PAUSED }
        val done = jobs.count { it.status == JobStatus.DONE }
        val failed = jobs.count { it.status == JobStatus.FAILED }
        pageContent.addView(text("$active active  ·  $done completed  ·  $failed failed", 12f, R.color.accent, true), lp(-1, -2, 18))

        if (jobs.isEmpty()) {
            val empty = card(R.color.surface)
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(22), dp(28), dp(22), dp(28))
            }
            inner.addView(text("↓", 36f, R.color.accent, true))
            inner.addView(text("Your queue is clear", 18f, R.color.text, true), lp(-1, -2, 8))
            inner.addView(text("Add a link from Home to start your first download.", 12f, R.color.muted), lp(-1, -2, 4))
            empty.addView(inner)
            pageContent.addView(empty, lp(-1, -2, 20))
            return
        }

        pageContent.addView(button("Clear completed history", R.color.glass_fill_strong, R.color.text) {
            lifecycleScope.launch(Dispatchers.IO) { JobQueue.clearFinished() }
        }, lp(-1, dp(44), 14))

        jobs.sortedWith(compareBy<Job> { it.isFinished }.thenByDescending { it.createdAt }).forEach { job ->
            pageContent.addView(jobCard(job), lp(-1, -2, 12))
        }
    }

    private fun jobCard(job: Job): MaterialCardView {
        val item = card(R.color.surface)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(14), dp(15), dp(14))
        }
        body.addView(text(job.title.ifBlank { "Untitled media" }, 15f, R.color.text, true))
        val host = runCatching { Uri.parse(job.url).host.orEmpty() }.getOrDefault("")
        val type = when (job.kind) {
            Kind.VIDEO -> "Video"
            Kind.AUDIO -> "Audio"
            Kind.IMAGE -> "Photos"
        }
        body.addView(text(listOf(type, job.qualityLabel, host).filter { it.isNotBlank() }.joinToString("  ·  "), 11f, R.color.muted), lp(-1, -2, 4))

        val state = when (job.status) {
            JobStatus.QUEUED -> "Waiting"
            JobStatus.RUNNING -> if (job.speed.isNotBlank()) "Downloading · " + job.speed else "Downloading"
            JobStatus.PAUSED -> "Paused"
            JobStatus.DONE -> "Completed"
            JobStatus.FAILED -> "Failed · " + DiagnosticRedaction.redact(job.error.orEmpty()).take(90)
            JobStatus.CANCELED -> "Canceled"
        }
        body.addView(text(state, 12f, if (job.status == JobStatus.FAILED) R.color.danger else R.color.accent, true), lp(-1, -2, 10))

        if (job.status == JobStatus.RUNNING || job.status == JobStatus.QUEUED) {
            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = (job.progress * 100).toInt().coerceIn(0, 100)
                progressTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
            }
            body.addView(progress, lp(-1, dp(6), 8))
            val percent = if (job.status == JobStatus.RUNNING) (job.progress * 100).toInt().coerceIn(0, 100).toString() + "%" else "In queue"
            body.addView(text(percent, 10f, R.color.muted), lp(-1, -2, 4))
        }

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        when (job.status) {
            JobStatus.RUNNING -> {
                actions.addView(smallButton("Pause") { sendQueueAction(DownloadService.ACTION_PAUSE, job.id) }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(7) })
                actions.addView(smallButton("Cancel") { sendQueueAction(DownloadService.ACTION_CANCEL, job.id) }, LinearLayout.LayoutParams(0, dp(40), 1f))
            }
            JobStatus.QUEUED -> actions.addView(smallButton("Cancel") { sendQueueAction(DownloadService.ACTION_CANCEL, job.id) }, LinearLayout.LayoutParams(0, dp(40), 1f))
            JobStatus.PAUSED -> {
                actions.addView(smallButton("Resume") { sendQueueAction(DownloadService.ACTION_RESUME, job.id) }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(7) })
                actions.addView(smallButton("Cancel") { sendQueueAction(DownloadService.ACTION_CANCEL, job.id) }, LinearLayout.LayoutParams(0, dp(40), 1f))
            }
            JobStatus.FAILED -> {
                actions.addView(smallButton("Retry") { sendQueueAction(DownloadService.ACTION_RETRY, job.id) }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(7) })
                actions.addView(smallButton("Remove") { removeHistory(job.id) }, LinearLayout.LayoutParams(0, dp(40), 1f))
            }
            JobStatus.DONE, JobStatus.CANCELED -> actions.addView(smallButton("Remove from history") {
                JobQueue.removeHistory(job.id)
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        body.addView(actions, lp(-1, dp(40), 12))
        item.addView(body)
        return item
    }

    private fun removeHistory(jobId: String) {
        lifecycleScope.launch(Dispatchers.IO) { JobQueue.removeHistory(jobId) }
    }

    private fun sendQueueAction(action: String, jobId: String) {
        val intent = Intent(this, DownloadService::class.java).apply {
            this.action = action
            putExtra("jobId", jobId)
        }
        runCatching { ContextCompat.startForegroundService(this, intent) }
            .onFailure { Toast.makeText(this, "Could not update this download", Toast.LENGTH_SHORT).show() }
    }

    private fun resolveLink(raw: String) {
        if (loadingLink) return
        val candidate = raw.trim()
        val parsed = runCatching { Uri.parse(candidate) }.getOrNull()
        if (parsed == null || parsed.scheme !in setOf("http", "https") || parsed.host.isNullOrBlank()) {
            Toast.makeText(this, "Enter a valid http or https media link", Toast.LENGTH_SHORT).show()
            return
        }
        loadingLink = true
        fetchButton.isEnabled = false
        fetchButton.text = "Checking link…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val cached = InfoCache.get(applicationContext, candidate)
                    (cached ?: FastMetaProbe.quickInfoWithPlatform(candidate)) to (cached != null)
                }
            }
            loadingLink = false
            fetchButton.isEnabled = true
            fetchButton.text = "Find media  →"
            result.onSuccess { (media, fromCache) ->
                Selection.url = candidate
                Selection.media = media
                Selection.refined = fromCache
                val lower = candidate.lowercase()
                Selection.collectionMode = media.isCollection || lower.contains("list=") ||
                    lower.contains("/playlist") || lower.contains("/sets/") || lower.contains("/channel/") ||
                    lower.contains("/@") || lower.contains("/user/") || lower.contains("/c/") ||
                    Regex("/(videos|shorts|reels)/?$").containsMatchIn(lower)
                val playlist = Playlist.looksLikePlaylist(candidate) && !candidate.contains("watch?v=")
                Selection.playlistMode = playlist
                Selection.thumbJob = media.thumbnail?.takeIf { it.startsWith("http") }?.let { thumb ->
                    lifecycleScope.async(Dispatchers.IO) { Thumbs.load(thumb, 640) }
                }
                hideKeyboard()
                startActivity(Intent(this@V6HomeActivity,
                    if (playlist) PlaylistActivity::class.java else PickActivity::class.java))
            }.onFailure { error ->
                val message = DiagnosticRedaction.redact(Failures.headline(error))
                Toast.makeText(this@V6HomeActivity, "Could not inspect this link: " + message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun pasteFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val content = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        val url = Regex("https?://[^\\s<>\\\"']+").find(content)?.value
        if (url.isNullOrBlank()) {
            Toast.makeText(this, "No link found in clipboard", Toast.LENGTH_SHORT).show()
            return
        }
        urlInput.setText(url.trimEnd('.', ',', ')', ']'))
        urlInput.setSelection(urlInput.text?.length ?: 0)
    }

    private fun confirmBugReport() {
        if (!LogReporter.isConfigured) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Report a problem")
                .setMessage("Automatic diagnostic reporting is not configured in this build. You can still contact the community on Telegram.")
                .setNegativeButton("Close", null)
                .setPositiveButton("Open Telegram") { _, _ -> CommunityLinks.openTelegram(this) }
                .show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Send a diagnostic report?")
            .setMessage("This sends a short diagnostic log, app version and device model. Links, cookies, authentication headers and IP addresses are redacted. No report is sent unless you confirm.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send report") { _, _ ->
                lifecycleScope.launch {
                    val result = LogReporter.pushLog(this@V6HomeActivity, "User-reported issue from v6 preview")
                    result.onSuccess {
                        Toast.makeText(this@V6HomeActivity, "Report sent. Thank you!", Toast.LENGTH_LONG).show()
                    }.onFailure {
                        Toast.makeText(this@V6HomeActivity, "Could not send report. Try Telegram instead.", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    private fun card(color: Int): MaterialCardView = MaterialCardView(this).apply {
        radius = dp(22).toFloat()
        cardElevation = 0f
        strokeWidth = dp(1)
        strokeColor = getColor(R.color.glass_stroke_dim)
        setCardBackgroundColor(getColor(color))
        isClickable = false
        isFocusable = false
    }

    private fun button(label: String, backgroundColor: Int, foregroundColor: Int, click: () -> Unit): MaterialButton =
        MaterialButton(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            cornerRadius = dp(15)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(12), 0, dp(12), 0)
            backgroundTintList = android.content.res.ColorStateList.valueOf(getColor(backgroundColor))
            setTextColor(getColor(foregroundColor))
            setOnClickListener { click() }
        }

    private fun smallButton(label: String, click: () -> Unit): MaterialButton =
        button(label, R.color.glass_fill_strong, R.color.text, click).apply {
            textSize = 12f
            cornerRadius = dp(12)
        }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(getColor(color))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
        }

    private fun lp(width: Int, height: Int, top: Int = 0) =
        LinearLayout.LayoutParams(width, height).apply { topMargin = dp(top) }

    private fun rounded(color: Int, radiusDp: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun hideKeyboard() {
        runCatching {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(if (::urlInput.isInitialized) urlInput.windowToken else page.windowToken, 0)
        }
    }
}
