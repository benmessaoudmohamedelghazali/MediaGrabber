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
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mediahub.grabber.databinding.ActivityMainBinding
import com.mediahub.grabber.engine.AppUpdater
import com.mediahub.grabber.engine.AppUpdateUi
import com.mediahub.grabber.engine.AppUpdateViewModel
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
    private val appUpdateViewModel by lazy { ViewModelProvider(this)[AppUpdateViewModel::class.java] }
    private lateinit var appUpdateUi: AppUpdateUi
    private lateinit var mediaActions: MediaActions
    private lateinit var activeAdapter: JobAdapter
    private lateinit var completedAdapter: JobAdapter
    private var showActive = true
    private var observedJobs = false
    private var seenIds = emptySet<String>()
    private var currentNav = 0
    private var createdNightMode = 0
    private var createdPaletteKey = "" 
    private val selectedJobs = MediaSelection()
    private var selectingJobs = false
    private lateinit var selectionBar: com.mediahub.grabber.ui.SelectionBar
    private lateinit var retryAll: TextView
    private var tabSwipe: com.mediahub.grabber.ui.TabSwipe? = null
    private var accentListener: ((Int, Int) -> Unit)? = null

    /** nav order [Grab, Browse, Gallery, Downloads] -> switchNav index. Self-inverse. */
    private val navSwap = intArrayOf(0, 1, 3, 2)
    private val selectionBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { clearJobSelection() }
    }
    private val galleryLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val destination = result.data?.getIntExtra("nav", -1) ?: -1
        if (destination in 0..2) switchNav(destination)
    }
    private var webInitialized = false
    private var webView: WebView? = null
    private var pendingWebUrl: String? = null
    private var lastRecentLinks: List<Pair<String, String>> = emptyList()
    private var lastClipboardPrompted: String = ""
    private var lastHandled: String = ""
    private var importingBatch = false
    private var notificationPromptPending = false
    private var telegramEligible = false
    private var telegramDialog: androidx.appcompat.app.AlertDialog? = null
    private val communityPrompt = Runnable { showTelegramGroupPopup() }
    private fun queueCommunityPrompt() {
        if (::b.isInitialized) { b.root.removeCallbacks(communityPrompt); b.root.postDelayed(communityPrompt, 500) }
    }

    private val adHosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "ads.yahoo.com", "adnxs.com", "taboola.com",
        "outbrain.com", "scorecardresearch.com"
    )

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationPromptPending = false
        queueCommunityPrompt()
    }

    private val pickBatchFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importBatchUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createdNightMode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        createdPaletteKey = PalettePrefs.selected(this).key
        if (AppColors.isNight() != AppColors.isNightMode(this)) AppColors.init(applicationContext)
        mediaActions = MediaActions(this, savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        appUpdateUi = AppUpdateUi(this, appUpdateViewModel)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                appUpdateViewModel.state.collect(appUpdateUi::render)
            }
        }

        LiquidGlass.enableEdgeToEdge(this, b.rootContainer)
        LiquidGlass.applyBackdropBlur(b.auroraBackdrop, 24f)
        LiquidGlass.attachPressSpring(
            b.btnPaste, b.btnBatchImport, b.btnFetch, b.btnSettings,
            b.destChip, b.btnMp3Quick, b.tabActive, b.tabDone,
            b.btnPasteFirst, b.navGrab, b.navBrowse, b.navGallery, b.navDownloads, b.btnWebGrab
        )
        LiquidGlass.attachCardRipple(b.inputCard)

        // Live accent color. AppColors.init() already ran in GrabberApp; here we only
        // subscribe, keeping the exact reference so onDestroy can unregister it (the
        // listener captures this Activity — leaking it in the static list would keep
        // the whole screen alive after rotation/back).
        accentListener = AppColors.register { accent, accent2 -> applyNavAccent(accent, accent2) }

        // LiquidNavBar drag handler removed — caused touch interception issues.
        // Tab switching is handled by individual click listeners below.

        // Place the sliding indicator on the initial tab once the nav has laid out (the pill
        // must start over the active tab, not at width 0).
        b.bottomGlassNav.post { moveNavIndicator(navSwap[currentNav], animate = false) }

        telegramEligible = savedInstanceState == null && intent?.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW)
        askNotifications()
        lifecycleScope.launch(Dispatchers.IO) {
            JobQueue.load(applicationContext)
            runCatching { MediaCatalog.backfill(applicationContext, JobQueue.jobs.value) }
            if (JobQueue.queued().isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        val result = DownloadService.start(this@MainActivity)
                        ServiceStartFeedback.show(
                            b.root,
                            result,
                            retry = { DownloadService.start(this@MainActivity) }
                        )
                    }
                }
            }
        }

        activeAdapter = makeAdapter()
        completedAdapter = makeAdapter()
        b.recycler.layoutManager = LinearLayoutManager(this)
        b.recycler.adapter = activeAdapter

        b.navGrab.setOnClickListener { switchNav(0) }
        b.navBrowse.setOnClickListener { switchNav(1) }
        b.navGallery.setOnClickListener { switchNav(3) }
        b.navDownloads.setOnClickListener { switchNav(2) }

        b.tabActive.setOnClickListener { clearJobSelection(); showActive = true; renderDownloadTabs() }
        b.tabDone.setOnClickListener { clearJobSelection(); showActive = false; renderDownloadTabs() }
        setupQueueTools(savedInstanceState)
        tabSwipe = com.mediahub.grabber.ui.TabSwipe(b.root, { !selectingJobs }) { step, _, _ ->
            // Browser swipes switch tabs too. The WebView keeps vertical scroll
            // because TabSwipe only captures horizontal-dominant gestures.
            switchNav(TabNavigation.next(currentNav, step))
        }

        b.btnPaste.setOnClickListener { pasteFromClipboard() }
        b.btnBatchImport.setOnClickListener {
            if (!importingBatch) pickBatchFile.launch(arrayOf("*/*"))
        }
        b.btnFetch.setOnClickListener { fetch() }
        b.btnClear.setOnClickListener {
            lifecycleScope.launch {
                runCatching { withContext(Dispatchers.IO) { JobQueue.clearFinished() } }
                    .onSuccess { toast(getString(R.string.history_remove)) }
                    .onFailure { toast(getString(R.string.catalog_failed)) }
            }
        }
        b.btnPasteFirst.setOnClickListener { switchNav(0) }
        b.btnRecentAll.setOnClickListener {
            galleryLauncher.launch(Intent(this, GalleryActivity::class.java))
        }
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
                    selectedJobs.retain(jobs.filter { (it.status != JobStatus.DONE) == showActive }.map { it.id })
                    renderJobSelection()
                    val failed = active.count { it.status == JobStatus.FAILED }
                    retryAll.text = getString(R.string.retry_failed_all, failed)
                    retryAll.visibility = if (failed > 0) View.VISIBLE else View.GONE
                    renderDownloadTabs(active.size, completed.size)
                    val running = active.any { it.status == JobStatus.RUNNING || it.status == JobStatus.QUEUED }
                    b.activeBar.visibility = if (running) View.VISIBLE else View.GONE
                    renderRecent()
                }
            }
        }

        // Defer background engine auto-update so startup/first paste stays instant.
        lifecycleScope.launch(Dispatchers.IO) {
            val ctx = applicationContext
            kotlinx.coroutines.delay(8_000L)
            runCatching { Ytdlp.initCore(ctx) }
            val now = System.currentTimeMillis()
            if (EngineUpdatePolicy.shouldAttempt(
                    now,
                    Prefs.lastEngineCheckMs(ctx),
                    Prefs.engineUpdateRetryAtMs(ctx)
                )
            ) {
                val result = Ytdlp.updateEngine(ctx)
                if (result.success) {
                    Prefs.recordEngineUpdateSuccess(ctx, now, result.detail)
                } else {
                    val retryAt = Prefs.recordEngineUpdateFailure(ctx, now, result.detail)
                    Diag.add("engine", "automatic update retry available after $retryAt")
                }
            }
        }

        if (savedInstanceState == null) handleShareIntent(intent)
        else {
            showActive = savedInstanceState.getBoolean("showActive", true)
            lastClipboardPrompted = savedInstanceState.getString("lastClip", "")
            switchNav(savedInstanceState.getInt("currentNav", 0))
            renderDownloadTabs()
        }
        maybeStartClipWatcher()
        lifecycleScope.launch {
            when (val result = AppUpdater.checkForUpdate(applicationContext)) {
                is AppUpdater.CheckResult.Available -> {
                    AppUpdater.showUpdateDialog(this@MainActivity, result.release) { release ->
                        appUpdateViewModel.download(applicationContext, release)
                    }
                }
                AppUpdater.CheckResult.UpToDate -> Unit
                is AppUpdater.CheckResult.Failed -> Diag.add("app-update", result.detail)
            }
        }
    }

    private fun switchNav(index: Int) {
        if (index == 3) {
            clearJobSelection()
            galleryLauncher.launch(Intent(this, GalleryActivity::class.java))
            return
        }
        if (index !in 0..2) return
        if (currentNav != index) clearJobSelection()
        val fromIndex = currentNav
        currentNav = index
        val changed = b.viewFlipper.displayedChild != index
        // Swap the page first (the state change), then slide it in. The new screen enters from
        // the side of the destination: forward (higher index) from the right, backward (lower
        // index) from the left, mirrored for RTL. Reduced-motion keeps the swap, drops the movement.
        b.viewFlipper.displayedChild = index
        if (changed && fromIndex != 1 && index != 1) slideContentTo(b.viewFlipper, fromIndex, index) else if (changed) { b.viewFlipper.animate().cancel(); b.viewFlipper.translationX = 0f }
        // The glass pill slides to the destination tab on every switch, both directions.
        // Reduced-motion jumps it (state change kept, movement dropped).
        moveNavIndicator(navSwap[index], animate = changed && LiquidGlass.motionAllowed(b.bottomGlassNav))
        val tabs = listOf(b.navGrab, b.navBrowse, b.navGallery, b.navDownloads)
        val activeVisual = navSwap[index]
        tabs.forEachIndexed { i, tv ->
            val on = i == activeVisual
            tv.isSelected = on
            tv.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(getColor(if (on) R.color.accent else R.color.muted))
            // All tab backgrounds are transparent: the sliding indicator (navIndicator) carries the
            // single active pill, so it stays visible over the glass bar while it slides.
            tv.setTextColor(getColor(if (on) R.color.text else R.color.muted))
        }
        b.brand.text = getString(
            when (index) {
                1 -> R.string.nav_browse
                2 -> R.string.nav_downloads
                else -> R.string.app_name
            }
        )
        b.brandIcon.visibility = if (index == 0) View.VISIBLE else View.GONE
        b.brandSubtitle.setText(R.string.design_tagline)
        if (index == 1 && !webInitialized) {
            b.webContainer.post {
                if (!isFinishing && !isDestroyed && !webInitialized) initBrowser()
            }
        }
    }

    /**
     * Slide [flipper] to the page shown at [toIndex]. The new page enters from the side of the
     * destination: forward (toIndex > fromIndex) slides in from the right, backward from the left,
     * mirrored for RTL. Reduced-motion (or an unlaid-out view) keeps the instant page swap and
     * drops the movement — the state change always happens, the slide never does.
     */
    private fun slideContentTo(flipper: android.widget.ViewFlipper, fromIndex: Int, toIndex: Int) {
        if (!LiquidGlass.motionAllowed(flipper) || flipper.width <= 0) {
            flipper.translationX = 0f
            return
        }
        flipper.animate().cancel()
        val forward = if (toIndex > fromIndex) 1 else -1
        val rtl = flipper.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val sign = if (rtl) -forward else forward
        flipper.translationX = sign * flipper.width.toFloat()
        flipper.animate()
            .translationX(0f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .start()
    }

    /**
     * Move the sliding glass pill to the nav tab at [visualIndex] (0=Grab, 1=Browse, 2=Gallery,
     * 3=Downloads). Sizes the indicator to the tab cell and translates it to the tab's left edge so
     * it slides to the destination every time, in both directions. [animate] false (or reduced
     * motion) jumps it to the destination — the indicator still arrives, just without movement.
     */
    private fun moveNavIndicator(visualIndex: Int, animate: Boolean) {
        val nav = b.bottomGlassNav
        val indicator = b.navIndicator
        val tabs = listOf(b.navGrab, b.navBrowse, b.navGallery, b.navDownloads)
        if (visualIndex !in tabs.indices) return
        runCatching {
            val tab = tabs[visualIndex]
            // Guard: if the tab hasn't been laid out yet, skip (width == 0 would make
            // the indicator invisible; a stale width could make it oversized).
            val tabWidth = tab.width
            val indicatorHeight = (nav.height - nav.paddingTop - nav.paddingBottom).coerceAtLeast(0)
            if (tabWidth <= 0 || tabWidth > nav.width || indicatorHeight <= 0) return
            if (indicator.layoutParams.width != tabWidth || indicator.layoutParams.height != indicatorHeight) {
                indicator.layoutParams = android.widget.FrameLayout.LayoutParams(
                    tabWidth, indicatorHeight
                ).apply { gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL }
            }
            val targetX = tab.left.toFloat()
            indicator.animate().cancel()
            if (animate && LiquidGlass.motionAllowed(nav)) {
                indicator.animate()
                    .translationX(targetX)
                    .setDuration(200L)
                    .setInterpolator(DecelerateInterpolator(1.5f))
                    .start()
            } else {
                indicator.translationX = targetX
            }
        }
    }

    /** Apply the live interpolated accent color to the nav icons + destination label. */
    private fun applyNavAccent(accent: Int, accent2: Int) {
        val activeTab = navSwap[currentNav]
        listOf(b.navGrab, b.navBrowse, b.navGallery, b.navDownloads).forEachIndexed { i, tv ->
            val active = i == activeTab
            val col = if (active) android.graphics.Color.WHITE else getColor(R.color.muted)
            tv.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(col)
            tv.setTextColor(col)
            tv.setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        val (gStart, gEnd) = AppColors.currentGradient()
        b.navIndicator.background = LiquidGlass.gradientPill(this, gStart, gEnd, 26f, 0x4DFFFFFF)
        b.btnFetch.background = LiquidGlass.gradientPill(this, gStart, gEnd, 28f, 0x33FFFFFF)
        b.btnWebGrab.background = LiquidGlass.gradientPill(this, gStart, gEnd, 28f, 0x33FFFFFF)
        b.destLabel.setTextColor(accent2)
    }


    @SuppressLint("SetJavaScriptEnabled")
    private fun initBrowser() {
        if (webInitialized) return
        webInitialized = true
        val wv = runCatching {
            WebView(this).also {
                b.webContainer.addView(
                    it,
                    0,
                    android.widget.FrameLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }
        }.getOrElse {
            toast("Browser engine unavailable on this device")
            return
        }
        webView = wv
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                b.webProgress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                b.webProgress.progress = newProgress
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                b.browserEmpty.visibility = View.GONE
                b.btnWebGrab.visibility = View.VISIBLE
            }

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
        b.webBack.setOnClickListener { if (wv.canGoBack()) wv.goBack() }
        fun openAddress() {
            val raw = b.webUrlInput.text?.toString()?.trim().orEmpty()
            if (raw.isBlank()) return
            val target = when {
                raw.startsWith("http://") || raw.startsWith("https://") -> raw
                android.util.Patterns.WEB_URL.matcher(raw).matches() -> "https://$raw"
                else -> "https://duckduckgo.com/?q=${Uri.encode(raw)}"
            }
            b.browserEmpty.visibility = View.GONE
            b.btnWebGrab.visibility = View.VISIBLE
            wv.loadUrl(target)
            hideKeyboard()
        }
        b.webReload.setOnClickListener { openAddress() }
        b.webUrlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                openAddress()
                true
            } else false
        }
        b.btnPasteOpen.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            val url = Regex("https?://\\S+").find(text)?.value
            if (url == null) {
                b.webUrlInput.requestFocus()
                toast("Clipboard has no link")
            } else {
                b.webUrlInput.setText(url)
                openAddress()
            }
        }
        b.btnWebGrab.setOnClickListener {
            val currentUrl = wv.url ?: b.webUrlInput.text?.toString()?.trim().orEmpty()
            if (currentUrl.startsWith("http")) {
                openUrlInPicker(currentUrl)
            } else {
                toast("Open a video page first")
            }
        }
        val initialUrl = pendingWebUrl
        pendingWebUrl = null
        initialUrl?.let { url -> wv.post { if (!isFinishing && !isDestroyed) wv.loadUrl(url) } }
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

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean =
        tabSwipe?.dispatch(event) { super.dispatchTouchEvent(it) } ?: super.dispatchTouchEvent(event)

    private fun setupQueueTools(state: Bundle?) {
        selectingJobs = state?.getBoolean("selectingJobs") ?: false
        selectedJobs.all(state?.getStringArrayList("selectedJobs").orEmpty())
        onBackPressedDispatcher.addCallback(this, selectionBack)
        selectionBar = com.mediahub.grabber.ui.SelectionBar(this,
            { selectingJobs = true; renderJobSelection() },
            { selectedJobs.all(JobQueue.jobs.value.filter { (it.status != JobStatus.DONE) == showActive }.map { it.id }); renderJobSelection() },
            { showQueueActions() }, { clearJobSelection() })
        b.queueTools.addView(selectionBar)
        retryAll = TextView(this).apply {
            setTextColor(getColor(R.color.accent)); minHeight = (48*resources.displayMetrics.density).toInt()
            gravity = android.view.Gravity.CENTER; setBackgroundResource(R.drawable.bg_pill)
            visibility = View.GONE
            setOnClickListener { queueAction(QueueAction.RETRY, JobQueue.jobs.value.filter { it.status == JobStatus.FAILED }.map { it.id }.toSet()) }
        }
        b.queueTools.addView(retryAll)
        renderJobSelection()
    }
    private fun clearJobSelection() {
        selectingJobs = false; selectedJobs.clear()
        if (::selectionBar.isInitialized) renderJobSelection()
    }
    private fun renderJobSelection() {
        selectionBack.isEnabled = selectingJobs
        selectionBar.render(selectingJobs, selectedJobs.ids.size)
        activeAdapter.selection(selectingJobs, selectedJobs.ids)
        completedAdapter.selection(selectingJobs, selectedJobs.ids)
    }
    private fun showQueueActions() {
        val actions = QueueAction.values().toList()
        val labels = listOf(R.string.bulk_retry, R.string.bulk_pause, R.string.bulk_resume, R.string.bulk_cancel, R.string.bulk_history)
        MaterialAlertDialogBuilder(this).setTitle(getString(R.string.multi_count, selectedJobs.ids.size))
            .setItems(labels.map { getString(it) }.toTypedArray()) { _, which -> queueAction(actions[which], selectedJobs.ids) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
    private fun queueAction(action: QueueAction, ids: Set<String>) {
        val eligible = JobQueue.jobs.value.filter { it.id in ids && QueueActions.eligible(it, action) }.map { it.id }.toSet()
        if (eligible.isEmpty()) { toast(getString(R.string.bulk_none)); return }
        val apply = {
            if (action == QueueAction.REMOVE_HISTORY) {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching {
                        MediaCatalog.backfill(this@MainActivity, JobQueue.jobs.value)
                        eligible.forEach { JobQueue.removeHistory(it) }
                    }.onFailure { withContext(Dispatchers.Main) { toast(getString(R.string.catalog_failed)) } }
                }
            } else {
                val command = when (action) {
                    QueueAction.RETRY -> DownloadService.ACTION_RETRY
                    QueueAction.PAUSE -> DownloadService.ACTION_PAUSE
                    QueueAction.RESUME -> DownloadService.ACTION_RESUME
                    else -> DownloadService.ACTION_CANCEL
                }
                ContextCompat.startForegroundService(this, Intent(this, DownloadService::class.java).apply {
                    this.action = command; putStringArrayListExtra("jobIds", ArrayList(eligible))
                })
            }
            clearJobSelection()
        }
        if (action == QueueAction.CANCEL || action == QueueAction.REMOVE_HISTORY)
            MaterialAlertDialogBuilder(this).setMessage(getString(R.string.bulk_confirm, eligible.size))
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok) { _, _ -> apply() }.show()
        else apply()
    }

    private fun makeAdapter() = JobAdapter(
        onOpen = { openFile(it) },
        onManage = { mediaActions.history(it) },
        onRetry = { queueAction(QueueAction.RETRY, setOf(it.id)) },
        onSelect = { selectingJobs = true; selectedJobs.toggle(it.id); renderJobSelection() },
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
        val (gradientStart, gradientEnd) = AppColors.currentGradient()
        val activeSegment = LiquidGlass.gradientPill(this, gradientStart, gradientEnd, 24f, 0x4DFFFFFF)
        b.tabActive.background = if (showActive) activeSegment else null
        b.tabDone.background = if (showActive) null else activeSegment
        b.tabActive.setTextColor(getColor(if (showActive) R.color.text else R.color.muted))
        b.tabDone.setTextColor(getColor(if (!showActive) R.color.text else R.color.muted))
        b.tabActive.isSelected = showActive
        b.tabDone.isSelected = !showActive
        b.btnClear.visibility = if (showActive) View.GONE else View.VISIBLE
        b.emptyTitle.setText(if (showActive) R.string.queue_empty_active else R.string.queue_empty_completed)
        b.emptySubtitle.setText(if (showActive) R.string.queue_empty_active_sub else R.string.queue_empty_completed_sub)
        b.empty.visibility = if ((if (showActive) activeCount else doneCount) == 0) View.VISIBLE else View.GONE
    }

    override fun onResume() {
        super.onResume()
        val nowNight = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        if (nowNight != createdNightMode || PalettePrefs.selected(this).key != createdPaletteKey) {
            AppColors.init(applicationContext)
            recreate()
            return
        }
        if (::b.isInitialized) {
            b.destLabel.text = Prefs.destinationLabel(this)
            maybeStartClipWatcher()
            maybeShowClipboardPopup()
            queueCommunityPrompt()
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
        if (importingBatch) return
        importingBatch = true
        b.btnBatchImport.isEnabled = false
        b.btnBatchImport.setText(R.string.import_reading)
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val name = runCatching {
                            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                                if (cursor.moveToFirst()) cursor.getString(0) else null
                            }
                        }.getOrNull()?.takeIf { it.isNotBlank() } ?: (uri.lastPathSegment ?: "playlist")
                        val content = contentResolver.openInputStream(uri)?.use { BatchImport.readText(it) }
                            ?: error("Could not read the selected document")
                        check(Native.isNative()) { "Playlist import needs the native core. Reinstall the ARM64 app build." }
                        name to BatchImport.preview(Native.parseBatchFile(content, name))
                    }
                }
                result.onSuccess { (name, preview) ->
                    if (preview.entries.isEmpty()) {
                        MaterialAlertDialogBuilder(this@MainActivity)
                            .setTitle(R.string.import_failed)
                            .setMessage(getString(R.string.import_empty) +
                                preview.reasons.joinToString(separator = "\n", prefix = if (preview.reasons.isEmpty()) "" else "\n"))
                            .setPositiveButton(android.R.string.ok, null).show()
                    } else showBatchPreview(name, preview)
                }.onFailure { error ->
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(R.string.import_failed)
                        .setMessage(DiagnosticRedaction.redact(error.message ?: error.javaClass.simpleName))
                        .setPositiveButton(android.R.string.ok, null).show()
                }
            } finally {
                importingBatch = false
                b.btnBatchImport.isEnabled = true
                b.btnBatchImport.setText(R.string.action_import_playlist)
            }
        }
    }

    private fun showBatchPreview(name: String, preview: BatchImport.Preview) {
        val flags = BooleanArray(preview.entries.size) { true }
        val modes = BatchImport.Mode.values()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
        }
        fun label(text: String, size: Float = 13f) = TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(getColor(R.color.text))
            setPadding(0, 4, 0, 6)
        }.also { header.addView(it) }
        label(getString(R.string.import_preview_title), 20f)
        label(name.filterNot { it.isISOControl() }.take(100))
        label(getString(R.string.import_summary, preview.format, preview.entries.size, preview.duplicates, preview.skipped))
        label(getString(R.string.import_choose_mode))
        val output = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(getString(R.string.import_best_video), getString(R.string.import_1080), getString(R.string.import_720),
                    getString(R.string.import_audio), getString(R.string.import_mp3)))
        }
        header.addView(output)
        label(getString(R.string.import_mode_override), 12f)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val all = com.google.android.material.button.MaterialButton(this).apply { setText(R.string.import_select_all) }
        val none = com.google.android.material.button.MaterialButton(this).apply { setText(R.string.import_clear_selection) }
        buttons.addView(all, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(none, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(buttons)
        val labels = preview.entries.map { entry ->
            "${entry.sourceIndex}. ${entry.title.take(100)}" + if (entry.group.isBlank()) "" else " · ${entry.group.take(50)}"
        }.toTypedArray()
        val dialog = MaterialAlertDialogBuilder(this)
            .setCustomTitle(header)
            .setMultiChoiceItems(labels, flags) { dialog, position, checked ->
                flags[position] = checked
                (dialog as androidx.appcompat.app.AlertDialog).getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).apply {
                    text = getString(R.string.import_queue_count, flags.count { it })
                    isEnabled = flags.any { it }
                }
            }
            .setPositiveButton(getString(R.string.import_queue_count, flags.size), null)
            .setNegativeButton(R.string.import_cancel, null)
            .create()
        dialog.setOnShowListener {
            fun updateSelection(select: Boolean) {
                flags.fill(select)
                flags.indices.forEach { dialog.listView.setItemChecked(it, select) }
                dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).apply {
                    text = getString(R.string.import_queue_count, flags.count { it })
                    isEnabled = select
                }
            }
            all.setOnClickListener { updateSelection(true) }
            none.setOnClickListener { updateSelection(false) }
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val selected = BatchImport.selected(preview, flags)
                if (selected.isEmpty()) { toast(getString(R.string.import_nothing_selected)); return@setOnClickListener }
                val mode = modes[output.selectedItemPosition]
                dialog.dismiss()
                queueImportedBatch(selected, mode)
            }
        }
        dialog.show()
    }

    private fun queueImportedBatch(entries: List<BatchImport.Entry>, mode: BatchImport.Mode) {
        if (importingBatch) return
        importingBatch = true
        b.btnBatchImport.isEnabled = false
        b.btnBatchImport.setText(R.string.import_queueing)
        val ctx = applicationContext
        val parallel = Prefs.parallelDownloads(this)
        lifecycleScope.launch {
            try {
                // Build the full plan first. The live queue sees one append/write, not one per row.
                val jobs = withContext(Dispatchers.IO) {
                    val row = BatchImport.row(mode)
                    entries.map { entry ->
                        Enqueuer.buildJob(url = entry.url, title = entry.title, uploader = entry.group,
                            kind = row.kind, row = row, label = row.label, audioFormat = row.audioFormat,
                            preset = true, parallel = parallel, playlistIndex = entry.sourceIndex)
                    }
                }
                // Cancellation before this point leaves the queue untouched. Once committed,
                // finish append + service wake-up even if the Activity is recreated meanwhile.
                val serviceStart = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    JobQueue.load(ctx)
                    JobQueue.addAll(jobs)
                    DownloadService.start(ctx)
                }
                toast(getString(R.string.import_queued, jobs.size, parallel))
                showActive = true
                switchNav(2)
                ServiceStartFeedback.show(
                    b.root,
                    serviceStart,
                    retry = { DownloadService.start(ctx) }
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(getString(R.string.import_failed) + ": " + DiagnosticRedaction.redact(e.message ?: e.javaClass.simpleName))
            } finally {
                importingBatch = false
                b.btnBatchImport.isEnabled = true
                b.btnBatchImport.setText(R.string.action_import_playlist)
            }
        }
    }

    private fun renderMp3Quick() {
        val on = Prefs.mp3Default(this)
        b.btnMp3Quick.text = if (on) "MP3 · on" else "+ MP3"
        b.btnMp3Quick.setTextColor(getColor(if (on) R.color.cta_text else R.color.muted))
        b.btnMp3Quick.setBackgroundResource(if (on) R.drawable.bg_pill_active else R.drawable.bg_pill)
    }

    private fun renderRecent() {
        val jobs = JobQueue.jobs.value
        val recentJobs = jobs.distinctBy { it.url }.take(3)
        val links = recentJobs.map { it.url to it.title }
        if (links == lastRecentLinks) return
        lastRecentLinks = links
        b.recentRow.removeAllViews()
        b.recentScroll.visibility = if (links.size < 2) View.GONE else View.VISIBLE
        if (links.size < 2) return
        val density = resources.displayMetrics.density
        val gap = (10 * density).toInt()
        for (job in recentJobs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_glass_card)
                setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
                isFocusable = true
                isClickable = true
                setOnClickListener { openUrlInPicker(job.url) }
            }
            val thumb = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams((70 * density).toInt(), (56 * density).toInt()).apply {
                    marginEnd = (10 * density).toInt()
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundResource(R.drawable.bg_pill)
                clipToOutline = true
                contentDescription = null
                setImageResource(R.drawable.ic_placeholder_media)
                tag = job.thumbnail
            }
            row.addView(thumb)

            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val title = TextView(this).apply {
                text = job.title
                setTextColor(getColor(R.color.text))
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            details.addView(title)
            val kind = when (job.kind) {
                Kind.VIDEO -> "VIDEO"
                Kind.AUDIO -> "AUDIO"
                Kind.IMAGE -> "IMAGE"
            }
            val subtitle = TextView(this).apply {
                text = listOf(kind, job.qualityLabel.takeIf(String::isNotBlank) ?: job.uploader)
                    .filter(String::isNotBlank).joinToString("  ·  ")
                setTextColor(getColor(R.color.muted))
                textSize = 11f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            details.addView(subtitle)
            row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))

            val action = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams((44 * density).toInt(), (44 * density).toInt()).apply {
                    marginStart = (8 * density).toInt()
                }
                setImageResource(R.drawable.ic_nav_downloads)
                imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.cta_text))
                setBackgroundResource(R.drawable.bg_pill_active)
                contentDescription = getString(R.string.action_download) + " " + job.title
                setOnClickListener { openUrlInPicker(job.url) }
            }
            row.addView(action)
            LiquidGlass.attachPressSpring(row)
            LiquidGlass.attachCardRipple(row)
            b.recentRow.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = gap
            })

            job.thumbnail?.takeIf { it.startsWith("http") }?.let { thumbnailUrl ->
                lifecycleScope.launch {
                    val bitmap = Thumbs.load(thumbnailUrl, (180 * density).toInt())
                    if (thumb.tag == thumbnailUrl && bitmap != null) thumb.setImageBitmap(bitmap)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        mediaActions.save(outState)
        outState.putBoolean("selectingJobs", selectingJobs)
        outState.putStringArrayList("selectedJobs", ArrayList(selectedJobs.ids))
        outState.putInt("currentNav", currentNav)
        outState.putBoolean("showActive", showActive)
        outState.putString("lastClip", lastClipboardPrompted)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
        maybeStartClipWatcher()
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW)) {
            telegramEligible = false
            telegramDialog?.dismiss()
        }
        val url = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString ?: return
            else -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                LinkIntakePolicy.extractUrl(text) ?: return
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
        ) {
            notificationPromptPending = true
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        val url = LinkIntakePolicy.extractUrl(text)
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
        Selection.collectionMode = LinkIntakePolicy.looksLikeCollection(url) || quick.isCollection
        Selection.thumbJob = quick.thumbnail?.takeIf { it.startsWith("http") }?.let {
            lifecycleScope.async(Dispatchers.IO) { Thumbs.load(it, 640) }
        }
        val playlist = Playlist.looksLikePlaylist(url) && !url.contains("watch?v=")
        Selection.playlistMode = playlist
        startActivity(
            Intent(this, if (playlist) PlaylistActivity::class.java else PickActivity::class.java)
        )
    }

    private fun openFile(job: Job) {
        val uriStr = job.mediaUri
        if (job.kind == Kind.IMAGE && uriStr != null) {
            val view = MediaSaver.openIntent(this, uriStr) ?: return
            runCatching { startActivity(view) }.onFailure { toast(getString(R.string.media_unavailable)) }
            return
        }
        if (uriStr != null) {
            val mime = if (job.kind == Kind.AUDIO) "audio/*" else if (job.kind == Kind.IMAGE) "image/*" else "video/*"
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
            putExtra("mime", if (job.kind == Kind.AUDIO) "audio/*" else if (job.kind == Kind.IMAGE) "image/*" else "video/*")
        })
    }

    private fun hideKeyboard() {
        runCatching {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(b.urlInput.windowToken, 0)
        }
    }

    override fun onDestroy() {
        accentListener?.let { AppColors.unregister(it) }
        accentListener = null
        b.root.removeCallbacks(communityPrompt)
        telegramDialog?.dismiss()
        telegramDialog = null
        webView?.let { wv ->
            runCatching {
                wv.stopLoading()
                b.webContainer.removeView(wv)
                wv.removeAllViews()
                wv.destroy()
            }
        }
        webView = null
        super.onDestroy()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun showTelegramGroupPopup() {
        if (isFinishing || isDestroyed || Prefs.telegramPromptDismissed(this)) return
        if (!telegramEligible || notificationPromptPending || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            telegramDialog?.isShowing == true || lastClipboardPrompted.isNotEmpty() || importingBatch) return
        telegramEligible = false
        telegramDialog = MaterialAlertDialogBuilder(this)
            .setIcon(R.drawable.ic_telegram)
            .setTitle(R.string.telegram_popup_title)
            .setMessage(R.string.telegram_popup_msg)
            .setPositiveButton(R.string.telegram_join) { _, _ ->
                if (CommunityLinks.openTelegram(this)) Prefs.setTelegramPromptDismissed(this, true)
            }
            .setNegativeButton(R.string.telegram_never_ask) { _, _ ->
                Prefs.setTelegramPromptDismissed(this, true)
            }
            .show()
    }
}
