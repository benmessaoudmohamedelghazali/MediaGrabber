package com.mediahub.grabber.next

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.provider.OpenableColumns
import android.text.TextUtils
import android.util.Patterns
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import androidx.documentfile.provider.DocumentFile
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mediahub.grabber.AppColors
import com.mediahub.grabber.BatchImport
import com.mediahub.grabber.CatalogRules
import com.mediahub.grabber.DownloadService
import com.mediahub.grabber.Enqueuer
import com.mediahub.grabber.BuildInfo
import com.mediahub.grabber.ClipWatch
import com.mediahub.grabber.InfoCache
import com.mediahub.grabber.Job
import com.mediahub.grabber.JobStatus
import com.mediahub.grabber.Kind
import com.mediahub.grabber.MediaCatalog
import com.mediahub.grabber.MediaRequest
import com.mediahub.grabber.MediaRequestTransfer
import com.mediahub.grabber.MediaSaver
import com.mediahub.grabber.Native
import com.mediahub.grabber.Prefs
import com.mediahub.grabber.R
import com.mediahub.grabber.SavedMedia
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.ByteArrayInputStream
import java.util.Locale
import com.mediahub.grabber.Ytdlp
import com.mediahub.grabber.data.downloads.DownloadRepositories
import com.mediahub.grabber.databinding.ActivityNextBinding
import com.mediahub.grabber.domain.intake.LinkIntake
import com.mediahub.grabber.domain.intake.MediaLinkRequest
import com.mediahub.grabber.engine.FastMetaProbe
import android.view.MotionEvent
import com.mediahub.grabber.MediaActions
import com.mediahub.grabber.MediaSelection
import com.mediahub.grabber.TabNavigation
import com.mediahub.grabber.ui.LiquidGlass
import com.mediahub.grabber.ui.PlayerActivity
import com.mediahub.grabber.ui.TabSwipe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MediaGrabber Next shell (stable 6.0.0).
 *
 * Implements the five screens from Designer.png in native Android Views on top of the app's real
 * pipeline (DownloadRepositories.queue, MediaCatalog, LinkIntake / FastMetaProbe / MediaRequestTransfer
 * picker handoff, DownloadService controls and BatchImport native playlist import).
 */
class NextDesignActivity : AppCompatActivity() {

    companion object {
        const val MEDIA_HOOK_JS = "(function(){try{if(window.__mgHooked)return;window.__mgHooked=true;var ping=function(){window.__mgLastPlay=Date.now();};document.addEventListener('play',ping,true);document.addEventListener('playing',ping,true);if(typeof HTMLMediaElement!=='undefined'&&HTMLMediaElement.prototype&&HTMLMediaElement.prototype.play){var op=HTMLMediaElement.prototype.play;HTMLMediaElement.prototype.play=function(){ping();return op.apply(this,arguments);};}}catch(e){}})();"
        const val MEDIA_POLL_JS = "(function(){function scan(doc,d){try{var l=doc.querySelectorAll('video, audio');for(var i=0;i<l.length;i++){var m=l[i];if(m&&!m.paused&&!m.ended&&m.readyState>=2)return true;}}catch(e){}if(d<3){try{var w=doc.defaultView;if(w&&w.frames){for(var f=0;f<w.frames.length&&f<25;f++){try{var cd=w.frames[f].document;if(cd&&scan(cd,d+1))return true;}catch(e){}}}}}catch(e){}}return false;}try{if(typeof document!=='undefined'&&document.pictureInPictureElement)return true;return scan(document,0);}catch(e){return false;}})()"
        const val EXTRA_OPEN_DOWNLOADS = "com.mediahub.grabber.extra.OPEN_DOWNLOADS"
        const val EXTRA_INTAKE_URL = "com.mediahub.grabber.extra.INTAKE_URL"
        @Volatile private var startupMaintenanceDone = false
    }

    private enum class GrabMode(val kind: Kind?) {
        VIDEO(Kind.VIDEO),
        AUDIO(Kind.AUDIO),
        IMAGE(Kind.IMAGE),
        PLAYLIST(null)
    }

    private object Tab {
        const val GRAB = 0
        const val BROWSE = 1
        const val DOWNLOADS = 2
        const val GALLERY = 3
        const val SETTINGS = 4
    }

    private object Seg {
        const val ACTIVE = 0
        const val DONE = 1
        const val FAILED = 2
    }

    private lateinit var b: ActivityNextBinding
    private var currentTab = Tab.GRAB
    private var lastContentTab = Tab.GRAB
    private var grabMode = GrabMode.VIDEO
    private var dlSegment = Seg.ACTIVE
    private var queueExpanded = false
    private var dlSearchOpen = false
    private var galSearchOpen = false
    private var settingsSearchOpen = false
    private var galType = "all"
    private var galSort = "newest"
    private var galGrid = true
    private var importingBatch = false
    private var linkOpening = false
    private var settingsSectionOpen: String? = null
    private var accentListener: ((Int, Int) -> Unit)? = null
    private var createdNightMode = 0
    private var createdPaletteKey = ""

    private var webView: WebView? = null
    private var webInitialized = false
    private var webShowing = false

    private val browserPollHandler = Handler(Looper.getMainLooper())

    private var foregroundClipListener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var clipPopupUrl: String? = null
    private var lastPromptedClipUrl: String = ""
    private var lastHandledClipUrl: String = ""
    private val clipCheckHandler = Handler(Looper.getMainLooper())
    private var browserMediaPlaying = false
    private var browserTopInset = 0
    private var browserBottomInset = 0
    private var browseIntroAnimator: android.animation.AnimatorSet? = null
    private var browseTypeAnimator: ValueAnimator? = null
    private var lastBrowseTypeAnimAt = 0L

    private val browserAdHosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "ads.yahoo.com", "adnxs.com", "taboola.com",
        "outbrain.com", "scorecardresearch.com", "googletagservices.com",
        "adform.net", "criteo.com", "zedo.com", "moatads.com", "pubmatic.com",
        "rubiconproject.com", "openx.net", "casalemedia.com", "indexexchange.com",
        "sovrn.com", "sharethrough.com", "triplelift.com", "teads.tv",
        "popads.net", "popcash.net", "propellerads.com", "adsterra.com",
        "exoclick.com", "trafficjunky.net", "media.net", "spotxchange.com",
        "springserve.com", "adcolony.com", "inmobi.com", "mopub.com",
        "smartadserver.com", "quantserve.com"
    )

    private val browserPollRunnable = object : Runnable {
        override fun run() {
            val overlay = findViewById<FrameLayout>(R.id.browserOverlayRoot)
            if (!webShowing || overlay?.visibility != View.VISIBLE || isFinishing || isDestroyed) return
            val wv = webView ?: return
            runCatching {
                wv.evaluateJavascript(MEDIA_POLL_JS) { value ->
                    if (webShowing && overlay.visibility == View.VISIBLE) {
                        applyBrowserGrabVisibility(value?.trim() == "true")
                    }
                }
            }
            browserPollHandler.postDelayed(this, 1200L)
        }
    }

    private val jobAdapter by lazy {
        NextJobAdapter(
            scope = lifecycleScope,
            onPrimary = ::onJobPrimary,
            onSecondary = ::onJobSecondary,
            onMore = ::showJobMenu
        )
    }
    private val queueAdapter by lazy {
        NextQueueAdapter { job ->
            serviceCmd(DownloadService.ACTION_CANCEL, listOf(job.id))
        }
    }
    private val galleryAdapter by lazy {
        NextGalleryAdapter(
            scope = lifecycleScope,
            resolver = contentResolver,
            onOpen = ::openSavedMedia,
            onFav = { m ->
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching { MediaCatalog.favorite(applicationContext, m.id) }
                }
            },
            onMore = ::showMediaMenu,
            onLongPress = { m -> if (galSelectMode) toggleGallerySelected(m.id) else enterGallerySelection(m.id) },
            onToggleSelect = { m -> toggleGallerySelected(m.id) }
        )
    }

    private var mediaActions: MediaActions? = null
    private val galSelection = MediaSelection()
    private var galSelectMode: Boolean = false
    private var galVisibleIds: List<String> = emptyList()
    private var nextTabSwipe: TabSwipe? = null
    private var shellReadyForAnim: Boolean = false

    private val pickBatchFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importBatchUri(uri)
    }

    private val pickFolderLauncher: androidx.activity.result.ActivityResultLauncher<android.net.Uri?> = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        val name = DocumentFile.fromTreeUri(this, uri)?.name ?: getString(R.string.next_set_folder_title)
        Prefs.setTree(this, uri.toString(), name)
        toast(name)
        if (settingsSectionOpen != null) settingsPanel.refresh()
    }

    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val settingsPanel: NextSettingsPanel by lazy { NextSettingsPanel(this, onPickFolder = { pickFolderLauncher.launch(null) }) }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            when {
                galSelectMode && currentTab == Tab.GALLERY -> exitGallerySelection()
                webShowing -> {
                    val wv = webView
                    if (wv != null && wv.canGoBack()) wv.goBack() else exitBrowserToApp()
                }
                settingsSectionOpen != null -> closeSettingsSection()
                dlSearchOpen && currentTab == Tab.DOWNLOADS -> {
                    dlSearchOpen = false
                    findViewById<EditText>(R.id.dlSearchInput).text?.clear()
                    findViewById<EditText>(R.id.dlSearchInput).visibility = View.GONE
                    hideKeyboard()
                    renderDownloadsData()
                }
                galSearchOpen && currentTab == Tab.GALLERY -> {
                    galSearchOpen = false
                    findViewById<EditText>(R.id.galSearchInput).text?.clear()
                    findViewById<EditText>(R.id.galSearchInput).visibility = View.GONE
                    hideKeyboard()
                    renderGalleryItems()
                }
                settingsSearchOpen && currentTab == Tab.SETTINGS -> {
                    settingsSearchOpen = false
                    findViewById<EditText>(R.id.settingsFilterInput).text?.clear()
                    findViewById<EditText>(R.id.settingsFilterInput).visibility = View.GONE
                    hideKeyboard()
                    filterSettingsRows("")
                }
                currentTab == Tab.SETTINGS -> switchTab(lastContentTab.takeIf { it != Tab.SETTINGS } ?: Tab.GRAB)
                currentTab != Tab.GRAB -> switchTab(Tab.GRAB)
                else -> {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createdNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        createdPaletteKey = Prefs.paletteKey(this)
        if (AppColors.isNight() != AppColors.isNightMode(this)) AppColors.init(applicationContext)

        b = ActivityNextBinding.inflate(layoutInflater)
        setContentView(b.root)
        LiquidGlass.enableEdgeToEdge(this, b.nextRoot)
        // Register MediaActions (and its consent result launcher) before the activity reaches STARTED.
        mediaActions = MediaActions(this, savedInstanceState)

        savedInstanceState?.let { s ->
            currentTab = s.getInt("next_tab", Tab.GRAB).coerceIn(0, Tab.SETTINGS)
            grabMode = GrabMode.values().getOrElse(s.getInt("next_grab_mode", 0)) { GrabMode.VIDEO }
            dlSegment = s.getInt("next_dl_seg", Seg.ACTIVE).coerceIn(0, Seg.FAILED)
            galType = s.getString("next_gal_type") ?: "all"
            galSort = s.getString("next_gal_sort") ?: "newest"
            galGrid = s.getBoolean("next_gal_grid", true)
        }

        // Restore persisted queue and media catalog so Downloads, Recent links and Gallery are real.
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { DownloadRepositories.queue.load(applicationContext) }
                runCatching { MediaCatalog.load(applicationContext) }
                runCatching { MediaCatalog.backfill(applicationContext, DownloadRepositories.queue.jobs.value) }
            }
            if (DownloadRepositories.queue.queued().isNotEmpty()) {
                runCatching { DownloadService.start(applicationContext) }
            }
        }
        if (!startupMaintenanceDone) {
            startupMaintenanceDone = true
            lifecycleScope.launch(Dispatchers.IO) {
                delay(8_000L)
                // initCore restores the bundled yt-dlp locally; never auto-update yt-dlp from network.
                runCatching { Ytdlp.initCore(applicationContext) }
            }
        }

        setupAdapters()
        setupBottomNav()
        setupGrab()
        setupClipboardPopup()
        setupBrowse()
        setupDownloads()
        setupGallery()
        setupSettings()
        nextTabSwipe = TabSwipe(b.nextRoot, enabled = { tabSwipeAllowed() }) { step, _, _ ->
            performTabSwipe(step)
        }
        b.root.post { shellReadyForAnim = true }
        onBackPressedDispatcher.addCallback(this, backCallback)

        accentListener = AppColors.register { accent, _ -> applyPaletteAccents(accent) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DownloadRepositories.queue.jobs.collect {
                    if (!isFinishing) {
                        if (currentTab == Tab.DOWNLOADS || currentTab == Tab.GRAB) renderDownloadsData()
                        if (currentTab == Tab.GRAB) renderRecentLinks()
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                MediaCatalog.items.collect { if (!isFinishing) renderGalleryItems() }
            }
        }

        switchTab(savedInstanceState?.getInt("next_tab", Tab.GRAB) ?: resolveStartTab(intent), applyState = true)
        handleIntentExtras(intent)
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    private fun resolveStartTab(intent: Intent?): Int {
        if (intent?.getBooleanExtra(EXTRA_OPEN_DOWNLOADS, false) == true) {
            intent.removeExtra(EXTRA_OPEN_DOWNLOADS)
            return Tab.DOWNLOADS
        }
        return Tab.GRAB
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentExtras(intent)
    }

    private fun handleIntentExtras(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra(EXTRA_OPEN_DOWNLOADS, false)) {
            dlSegment = Seg.ACTIVE
            intent.removeExtra(EXTRA_OPEN_DOWNLOADS)
            switchTab(Tab.DOWNLOADS)
        }
        val rawIntake: String? = when {
            intent.hasExtra(EXTRA_INTAKE_URL) -> intent.getStringExtra(EXTRA_INTAKE_URL)
            intent.action == Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            intent.action == Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
        intent.removeExtra(EXTRA_INTAKE_URL)
        if (!rawIntake.isNullOrBlank()) {
            val link = LinkIntake.parse(rawIntake) ?: LinkIntake.extract(rawIntake)
            if (link != null) {
                ClipWatch.dismiss(this)
                switchTab(Tab.GRAB)
                grabMode = if (link.isPlaylist) GrabMode.PLAYLIST else GrabMode.VIDEO
                renderGrabModes()
                val input = findViewById<EditText>(R.id.grabUrlInput)
                input.setText(link.url)
                input.setSelection(link.url.length)
                if (Prefs.askOnLink(this) && !link.isPlaylist) {
                    val opts = arrayOf(getString(R.string.import_best_video), getString(R.string.import_audio))
                    MaterialAlertDialogBuilder(this)
                        .setTitle(getString(R.string.next_pick_title))
                        .setMessage(link.url)
                        .setItems(opts) { _, which ->
                            openLink(link, if (which == 1) GrabMode.AUDIO else GrabMode.VIDEO)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    openLink(link, grabMode)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::b.isInitialized) return
        val nowNight = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (nowNight != createdNightMode || Prefs.paletteKey(this) != createdPaletteKey) {
            AppColors.init(applicationContext)
            recreate()
            return
        }
        renderDownloadsData()
        renderRecentLinks()
        renderGalleryItems()
        if (settingsSectionOpen != null) settingsPanel.refresh()
        ClipWatch.stop(applicationContext)
        syncClipboardWatcher()
    }

    override fun onPause() {
        stopForegroundClipListener()
        clipCheckHandler.removeCallbacksAndMessages(null)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("next_tab", currentTab)
        outState.putInt("next_grab_mode", grabMode.ordinal)
        outState.putInt("next_dl_seg", dlSegment)
        outState.putString("next_gal_type", galType)
        outState.putString("next_gal_sort", galSort)
        outState.putBoolean("next_gal_grid", galGrid)
        mediaActions?.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        accentListener?.let { AppColors.unregister(it) }
        accentListener = null
        webView?.let { wv ->
            runCatching {
                wv.stopLoading()
                (wv.parent as? android.view.ViewGroup)?.removeView(wv)
                wv.removeAllViews()
                wv.destroy()
            }
        }
        webView = null
        webInitialized = false
        webShowing = false
        browserPollHandler.removeCallbacksAndMessages(null)
        stopForegroundClipListener()
        clipCheckHandler.removeCallbacksAndMessages(null)
        cancelBrowseIntro()
        browseTypeAnimator?.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ shell / bottom bar

    private fun setupBottomNav() {
        b.nextBottomNavBar.background = NextUi.rect(this, NextUi.input(this), 32f, NextUi.stroke(this), 1f)
        val items = listOf(
            Triple(findViewById<View>(R.id.navGrabItem), Tab.GRAB, getString(R.string.nav_grab)),
            Triple(findViewById<View>(R.id.navBrowseItem), Tab.BROWSE, getString(R.string.nav_browse)),
            Triple(findViewById<View>(R.id.navGalleryItem), Tab.GALLERY, getString(R.string.nav_gallery)),
            Triple(findViewById<View>(R.id.navDownloadsItem), Tab.DOWNLOADS, getString(R.string.nav_downloads))
        )
        LiquidGlass.attachPressSpring(*items.map { it.first }.toTypedArray())
        items.forEach { (root, tabId, _) ->
            root.setOnClickListener { switchTab(tabId) }
        }
        renderBottomNav()
    }

    private fun renderBottomNav() {
        val accent = AppColors.currentAccent()
        val surface = NextUi.surface(this)
        val inactiveColor = NextUi.blend(NextUi.muted(this), NextUi.text(this), 0.35f)
        b.nextBottomNavBar.background = NextUi.rect(this, NextUi.input(this), 32f, NextUi.stroke(this), 1f)

        fun bindItem(rootId: Int, iconRes: Int, labelRes: Int, tabId: Int) {
            val root = findViewById<LinearLayout>(rootId)
            val icon = root.getChildAt(0) as ImageView
            val label = root.getChildAt(1) as TextView
            val active = currentTab == tabId
            label.text = getString(labelRes)
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f)
            icon.setImageResource(iconRes)
            if (active) {
                root.background = NextUi.ripple(this, NextUi.rect(this, accent, 20f), 20f, accent)
                NextUi.tint(icon, Color.WHITE)
                label.setTextColor(Color.WHITE)
            } else {
                root.background = NextUi.ripple(this, NextUi.rect(this, Color.TRANSPARENT, 20f), 20f, accent)
                NextUi.tint(icon, inactiveColor)
                label.setTextColor(inactiveColor)
            }
        }

        bindItem(R.id.navGrabItem, R.drawable.ic_nav_grab, R.string.nav_grab, Tab.GRAB)
        bindItem(R.id.navBrowseItem, R.drawable.ic_nav_browse, R.string.nav_browse, Tab.BROWSE)
        bindItem(R.id.navGalleryItem, R.drawable.ic_nav_gallery, R.string.nav_gallery, Tab.GALLERY)
        bindItem(R.id.navDownloadsItem, R.drawable.ic_nav_downloads, R.string.nav_downloads, Tab.DOWNLOADS)
    }

    private fun switchTab(index: Int, applyState: Boolean = false) {
        if (index !in 0..Tab.SETTINGS) return
        val previousTab = currentTab
        val wasOverlay = webShowing
        val enteringBrowse = index == Tab.BROWSE && (currentTab != Tab.BROWSE || wasOverlay)
        if (webShowing) dismissBrowserOverlay()
        if (index != Tab.GALLERY && galSelectMode) {
            galSelectMode = false
            galSelection.clear()
        }
        b.nextBottomNavBar.visibility = View.VISIBLE
        if (index != Tab.SETTINGS || currentTab != index) closeSettingsSection()
        currentTab = index
        b.nextFlipper.displayedChild = index
        renderBottomNav()
        if (shellReadyForAnim && index != previousTab && !(index == Tab.BROWSE && enteringBrowse)) {
            animateShellTabChange(previousTab, index)
        }
        when (index) {
            Tab.GRAB -> {
                renderGrabModes()
                renderRecentLinks()
            }
            Tab.DOWNLOADS -> renderDownloadsData()
            Tab.GALLERY -> {
                renderGalleryControls()
                renderGalleryItems()
            }
            Tab.SETTINGS -> renderSettingsControls()
        }
        if (index == Tab.BROWSE && enteringBrowse) {
            b.nextFlipper.post { if (currentTab == Tab.BROWSE && !webShowing) playBrowseOpeningAnimation() }
        } else if (index != Tab.BROWSE) {
            cancelBrowseIntro()
        }
        updateBrowseSettingsGear()
        updateShellStatusBarIcons()
    }

    private fun updateShellStatusBarIcons() {
        val lightIcons = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
            Configuration.UI_MODE_NIGHT_YES
        runCatching {
            WindowInsetsControllerCompat(window, b.root).apply {
                isAppearanceLightStatusBars = lightIcons
                isAppearanceLightNavigationBars = lightIcons
            }
        }
    }

    private fun updateBrowseSettingsGear() {
        findViewById<View>(R.id.btnBrowseSettings)?.visibility =
            if (currentTab == Tab.BROWSE && !webShowing) View.VISIBLE else View.GONE
    }

    private fun openSettingsPage() {
        if (currentTab != Tab.SETTINGS) lastContentTab = currentTab
        switchTab(Tab.SETTINGS)
    }

    private fun applyPaletteAccents(accent: Int) {
        renderBottomNav()
        renderGrabModes()
        renderDownloadsData()
        renderGalleryControls()
        renderSettingsControls()
        jobAdapter.refreshPalette(accent)
        galleryAdapter.refreshPalette(accent)
        val btnContinue = findViewById<LinearLayout>(R.id.btnGrabContinue)
        btnContinue.background = NextUi.ripple(this, NextUi.grad(this, NextUi.ctaColors(this), 28f), 28f, accent)
        val brandIcon = findViewById<ImageView>(R.id.grabBrandIcon)
        brandIcon.background = NextUi.circle(this, accent)
        NextUi.tint(brandIcon, Color.WHITE)
        findViewById<TextView>(R.id.grabNextBadge).background =
            NextUi.rect(this, NextUi.blend(accent, Color.BLACK, 0.38f), 9f)
        findViewById<TextView>(R.id.grabNextBadge).visibility =
            if (BuildInfo.isDebug) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.btnSeeAllRecent).setTextColor(NextUi.accentText(this))
        styleBrowseChrome()
        styleClipPopup()
        findViewById<View>(R.id.browseTitle)?.invalidate()
        if (webShowing) {
            findViewById<FrameLayout>(R.id.browserOverlayRoot)?.setBackgroundColor(NextUi.bg(this))
            applyBrowserGrabVisibility(browserMediaPlaying)
        }
    }

    // ------------------------------------------------------------------ Grab

    private fun setupGrab() {
        LiquidGlass.attachPressSpring(
            findViewById<View>(R.id.modeTileVideo),
            findViewById<View>(R.id.modeTileAudio),
            findViewById<View>(R.id.modeTilePhotos),
            findViewById<View>(R.id.modeTilePlaylist)
        )
        findViewById<ImageView>(R.id.btnGrabSettings).apply {
            NextUi.tint(this, NextUi.text(this@NextDesignActivity))
            setOnClickListener { openSettingsPage() }
        }
        findViewById<LinearLayout>(R.id.grabInputRow).background =
            NextUi.rect(this, NextUi.input(this), 28f, NextUi.stroke(this), 1.1f)

        val grabUrlInput = findViewById<EditText>(R.id.grabUrlInput)
        grabUrlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                continueGrab()
                true
            } else false
        }
        grabUrlInput.setOnFocusChangeListener { _, hasFocus ->
            findViewById<LinearLayout>(R.id.grabInputRow).background =
                NextUi.rect(
                    this,
                    NextUi.input(this),
                    28f,
                    if (hasFocus) AppColors.currentAccent() else NextUi.blend(NextUi.stroke(this), NextUi.accentText(this), 0.3f),
                    if (hasFocus) 1.6f else 1.1f
                )
        }
        NextUi.tint(findViewById<ImageView>(R.id.grabLinkIcon), NextUi.blend(NextUi.muted(this), NextUi.text(this), 0.3f))

        findViewById<ImageView>(R.id.btnGrabPaste).apply {
            NextUi.tint(this, NextUi.blend(NextUi.muted(this@NextDesignActivity), NextUi.text(this@NextDesignActivity), 0.3f))
            setOnClickListener { pasteIntoGrab() }
        }

        findViewById<View>(R.id.modeTileVideo).setOnClickListener { grabMode = GrabMode.VIDEO; renderGrabModes() }
        findViewById<View>(R.id.modeTileAudio).setOnClickListener { grabMode = GrabMode.AUDIO; renderGrabModes() }
        findViewById<View>(R.id.modeTilePhotos).setOnClickListener { grabMode = GrabMode.IMAGE; renderGrabModes() }
        findViewById<View>(R.id.modeTilePlaylist).setOnClickListener { grabMode = GrabMode.PLAYLIST; renderGrabModes() }

        findViewById<LinearLayout>(R.id.btnGrabContinue).setOnClickListener { continueGrab() }
        findViewById<LinearLayout>(R.id.btnImportFile).apply {
            background = NextUi.ripple(this@NextDesignActivity, NextUi.rect(this@NextDesignActivity, NextUi.surface(this@NextDesignActivity), 20f, NextUi.stroke(this@NextDesignActivity), 1f), 20f, AppColors.currentAccent())
            setOnClickListener {
                if (!importingBatch) pickBatchFile.launch(arrayOf("*/*"))
            }
        }
        NextUi.tint(findViewById<ImageView>(R.id.importIcon), NextUi.text(this))
        findViewById<ImageView>(R.id.importIcon).background = NextUi.rect(this, NextUi.raised(this), 12f)

        findViewById<TextView>(R.id.btnSeeAllRecent).apply {
            setTextColor(NextUi.accentText(this@NextDesignActivity))
            setOnClickListener { showAllRecentLinks() }
        }

        renderGrabModes()
        renderRecentLinks()
    }

    private fun renderGrabModes() {
        val accent = AppColors.currentAccent()
        val surface = NextUi.surface(this)
        val mutedIcon = NextUi.blend(NextUi.muted(this), NextUi.text(this), 0.4f)
        val items = listOf(
            Quad(GrabMode.VIDEO, R.id.modeTileVideo, R.id.modeIconVideo, R.id.modeLabelVideo),
            Quad(GrabMode.AUDIO, R.id.modeTileAudio, R.id.modeIconAudio, R.id.modeLabelAudio),
            Quad(GrabMode.IMAGE, R.id.modeTilePhotos, R.id.modeIconPhotos, R.id.modeLabelPhotos),
            Quad(GrabMode.PLAYLIST, R.id.modeTilePlaylist, R.id.modeIconPlaylist, R.id.modeLabelPlaylist)
        )
        for (it in items) {
            val tile = findViewById<LinearLayout>(it.tileId)
            val icon = findViewById<ImageView>(it.iconId)
            val label = findViewById<TextView>(it.labelId)
            val selected = grabMode == it.mode
            val fill = if (selected) NextUi.blend(surface, accent, 0.26f) else surface
            tile.background = NextUi.ripple(
                this,
                NextUi.rect(this, fill, 18f, if (selected) accent else NextUi.stroke(this), if (selected) 1.6f else 1f),
                18f,
                accent
            )
            NextUi.tint(icon, if (selected) accent else mutedIcon)
            label.setTextColor(if (selected) NextUi.text(this) else mutedIcon)
        }
    }

    private data class Quad(val mode: GrabMode, val tileId: Int, val iconId: Int, val labelId: Int)

    private fun clipboardLink(): MediaLinkRequest? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = runCatching {
            cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        }.getOrNull()
        return LinkIntake.extract(text)
    }

    private fun pasteIntoGrab() {
        val link = clipboardLink()
        val input = findViewById<EditText>(R.id.grabUrlInput)
        if (link != null) {
            input.setText(link.url)
            input.setSelection(input.text?.length ?: 0)
            toast(getString(R.string.next_toast_pasted))
        } else {
            input.requestFocus()
            toast(getString(R.string.next_toast_no_link))
        }
    }

    private fun continueGrab() {
        val input = findViewById<EditText>(R.id.grabUrlInput)
        val raw = input.text?.toString()?.trim().orEmpty()
        var link = LinkIntake.parse(raw) ?: LinkIntake.extract(raw)
        if (link == null && raw.isBlank()) {
            link = clipboardLink()
            if (link != null) input.setText(link.url)
        }
        if (link == null) {
            toast(getString(R.string.status_error))
            input.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            return
        }
        hideKeyboard()
        dismissClipPopup()
        lastHandledClipUrl = link.url
        openLink(link, grabMode)
    }

    private fun openLink(link: MediaLinkRequest, mode: GrabMode) {
        recordRecent(link.url)
        val openPlaylistMode = mode == GrabMode.PLAYLIST || link.isPlaylist
        if (openPlaylistMode) {
            openPlaylist(link)
        } else {
            openPicker(link, mode.kind ?: Kind.VIDEO)
        }
    }

    private fun openPicker(link: MediaLinkRequest, kind: Kind) {
        if (linkOpening) return
        linkOpening = true
        Ytdlp.pauseWarmUp()
        lifecycleScope.launch {
            val request = withContext(Dispatchers.IO) {
                runCatching {
                    val cached = runCatching { InfoCache.get(applicationContext, link.url) }.getOrNull()
                    val quick = cached ?: FastMetaProbe.quickInfoWithPlatform(link.url)
                    MediaRequest(link = link, media = quick, refined = cached != null)
                }.getOrNull()
            }
            linkOpening = false
            if (isFinishing || isDestroyed) return@launch
            if (request == null) {
                toast(getString(R.string.status_error))
            } else {
                runCatching {
                    startActivity(
                        MediaRequestTransfer.attach(Intent(this@NextDesignActivity, NextPickActivity::class.java), request)
                            .putExtra(NextPickActivity.EXTRA_INITIAL_TAB, kind.name)
                    )
                }.onFailure { toast(getString(R.string.status_error)) }
            }
        }
    }

    private fun openPlaylist(link: MediaLinkRequest) {
        if (linkOpening) return
        linkOpening = true
        Ytdlp.pauseWarmUp()
        lifecycleScope.launch {
            val request = withContext(Dispatchers.IO) {
                runCatching {
                    val cached = runCatching { InfoCache.get(applicationContext, link.url) }.getOrNull()
                    val quick = cached ?: FastMetaProbe.quickInfoWithPlatform(link.url)
                    MediaRequest(link = link, media = quick, refined = cached != null)
                }.getOrNull()
            }
            linkOpening = false
            if (isFinishing || isDestroyed) return@launch
            if (request == null) {
                toast(getString(R.string.status_error))
            } else {
                runCatching {
                    startActivity(
                        MediaRequestTransfer.attach(Intent(this@NextDesignActivity, NextPlaylistActivity::class.java), request)
                    )
                }.onFailure { toast(getString(R.string.status_error)) }
            }
        }
    }

    // Recent links storage (supplements queue history even after history cleared).
    private fun sp() = getSharedPreferences("next_shell_prefs", Context.MODE_PRIVATE)

    private fun readRecentUrls(): MutableList<String> {
        val raw = sp().getString("recent_urls", "").orEmpty()
        return raw.split('\n').map { it.trim() }.filter { it.startsWith("http") }.toMutableList()
    }

    private fun recordRecent(url: String) {
        if (!Prefs.keepHistory(this)) return
        val cur = readRecentUrls()
        cur.remove(url)
        cur.add(0, url)
        sp().edit().putString("recent_urls", cur.take(30).joinToString("\n")).apply()
    }

    private data class RecentEntry(val url: String, val label: String, val subtitle: String)

    private fun collectRecentEntries(): List<RecentEntry> {
        val jobs = DownloadRepositories.queue.jobs.value.sortedByDescending { it.createdAt }
        val byUrl = LinkedHashMap<String, RecentEntry>()
        for (j in jobs) {
            if (j.url.isBlank() || byUrl.containsKey(j.url)) continue
            val kindLabel = getString(
                when (j.kind) {
                    Kind.AUDIO -> R.string.gallery_audio
                    Kind.IMAGE -> R.string.photos_tab
                    Kind.VIDEO -> R.string.tab_video
                }
            )
            val sub = if (j.qualityLabel.isNotBlank()) "$kindLabel · ${j.qualityLabel}" else kindLabel
            val clean = j.url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
            byUrl[j.url] = RecentEntry(j.url, clean, sub)
        }
        if (Prefs.keepHistory(this)) {
            for (u in readRecentUrls()) {
                if (!byUrl.containsKey(u)) {
                    val clean = u.removePrefix("https://").removePrefix("http://").removePrefix("www.")
                    val host = LinkIntake.parse(u)?.host ?: u
                    byUrl[u] = RecentEntry(u, clean, host)
                }
            }
        }
        return byUrl.values.toList()
    }

    private fun brandDrawableFor(url: String): Int? {
        val host = LinkIntake.parse(url)?.host.orEmpty()
        return when {
            "youtube" in host || "youtu.be" in host -> R.drawable.next_brand_youtube
            "instagram" in host -> R.drawable.next_brand_instagram
            "tiktok" in host -> R.drawable.next_brand_tiktok
            "facebook" in host || "fb.watch" in host -> R.drawable.next_brand_facebook
            else -> null
        }
    }

    private fun renderRecentLinks() {
        val container = findViewById<LinearLayout>(R.id.recentLinksContainer)
        container.removeAllViews()
        val entries = collectRecentEntries()
        if (entries.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.next_recent_empty)
                setTextColor(NextUi.muted(this@NextDesignActivity))
                textSize = 12.5f
                setPadding(NextUi.pxInt(this@NextDesignActivity, 16f), NextUi.pxInt(this@NextDesignActivity, 14f), NextUi.pxInt(this@NextDesignActivity, 16f), NextUi.pxInt(this@NextDesignActivity, 14f))
                background = NextUi.rect(this@NextDesignActivity, NextUi.surface(this@NextDesignActivity), 18f, NextUi.stroke(this@NextDesignActivity), 1f)
            }
            container.addView(empty)
            return
        }
        val accent = AppColors.currentAccent()
        for (e in entries.take(4)) {
            container.addView(buildRecentRow(e, accent))
        }
    }

    private fun buildRecentRow(e: RecentEntry, accent: Int): View {
        val d = resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(66f)
            setPadding(dp(10f), dp(10f), dp(14f), dp(10f))
            background = NextUi.ripple(this@NextDesignActivity, NextUi.rect(this@NextDesignActivity, NextUi.surface(this@NextDesignActivity), 18f, NextUi.stroke(this@NextDesignActivity), 1f), 18f, accent)
        }
        val icon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38f), dp(38f))
            val pad = dp(6f)
            setPadding(pad, pad, pad, pad)
            background = NextUi.rect(this@NextDesignActivity, NextUi.raised(this@NextDesignActivity), 11f)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        val brand = brandDrawableFor(e.url)
        if (brand != null) {
            icon.setImageResource(brand)
            NextUi.untint(icon)
        } else {
            icon.setImageResource(R.drawable.ic_nav_grab)
            NextUi.tint(icon, accent)
        }
        row.addView(icon)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12f)
                marginEnd = dp(8f)
            }
        }
        val title = TextView(this).apply {
            text = e.label
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(NextUi.text(this@NextDesignActivity))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val sub = TextView(this).apply {
            text = e.subtitle
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(NextUi.muted(this@NextDesignActivity))
            setPadding(0, dp(3f), 0, 0)
        }
        textCol.addView(title)
        textCol.addView(sub)
        row.addView(textCol)

        val clock = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f))
            setImageResource(R.drawable.ic_history)
            NextUi.tint(this, NextUi.muted(this@NextDesignActivity))
        }
        row.addView(clock)

        row.setOnClickListener {
            val input = findViewById<EditText>(R.id.grabUrlInput)
            input.setText(e.url)
            input.setSelection(input.text?.length ?: 0)
            findViewById<ScrollView>(R.id.grabScroll).smoothScrollTo(0, 0)
            hideKeyboard()
        }
        return row
    }

    private fun showAllRecentLinks() {
        val entries = collectRecentEntries().take(20)
        if (entries.isEmpty()) {
            toast(getString(R.string.next_recent_empty))
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recent_links)
            .setItems(entries.map { e -> "${e.label.take(34)}\n${e.subtitle}" }.toTypedArray()) { _, which ->
                val e = entries[which]
                val input = findViewById<EditText>(R.id.grabUrlInput)
                input.setText(e.url)
                input.setSelection(input.text?.length ?: 0)
                switchTab(Tab.GRAB)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ Import (native CSV/M3U/JSON via BatchImport)

    private fun importBatchUri(uri: Uri) {
        if (importingBatch) return
        importingBatch = true
        toast(getString(R.string.import_reading))
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val name = runCatching {
                            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                                if (cursor.moveToFirst()) cursor.getString(0) else null
                            }
                        }.getOrNull()?.takeIf { it.isNotBlank() } ?: (uri.lastPathSegment ?: "playlist")
                        val content = contentResolver.openInputStream(uri)?.use { BatchImport.readText(it) }
                            ?: error("Could not read the selected document")
                        val json = if (Native.isNative()) {
                            Native.parseBatchFile(content, name)
                        } else {
                            content
                        }
                        name to BatchImport.preview(json)
                    }
                }
                result.onSuccess { (name, preview) ->
                    if (preview.entries.isEmpty()) {
                        MaterialAlertDialogBuilder(this@NextDesignActivity)
                            .setTitle(R.string.import_failed)
                            .setMessage(getString(R.string.import_empty) +
                                preview.reasons.joinToString(separator = "\n", prefix = if (preview.reasons.isEmpty()) "" else "\n"))
                            .setPositiveButton(android.R.string.ok, null).show()
                    } else showBatchPreview(name, preview)
                }.onFailure { error ->
                    MaterialAlertDialogBuilder(this@NextDesignActivity)
                        .setTitle(R.string.import_failed)
                        .setMessage((error.message ?: error.javaClass.simpleName).take(500))
                        .setPositiveButton(android.R.string.ok, null).show()
                }
            } finally {
                importingBatch = false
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
            setTextColor(NextUi.text(this@NextDesignActivity))
            setPadding(0, 4, 0, 6)
        }
        label(getString(R.string.import_preview_title), 20f)
        label(name.filterNot { it.isISOControl() }.take(100))
        label(getString(R.string.import_summary, preview.format, preview.entries.size, preview.duplicates, preview.skipped))
        label(getString(R.string.import_choose_mode))
        val output = Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@NextDesignActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(getString(R.string.import_best_video), getString(R.string.import_1080), getString(R.string.import_720),
                    getString(R.string.import_audio), getString(R.string.import_mp3)))
        }
        header.addView(output)
        label(getString(R.string.import_mode_override), 12f)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val all = MaterialButton(this).apply { setText(R.string.import_select_all) }
        val none = MaterialButton(this).apply { setText(R.string.import_clear_selection) }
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
        val ctx = applicationContext
        val parallel = Prefs.parallelDownloads(this)
        lifecycleScope.launch {
            try {
                val jobs = withContext(Dispatchers.IO) {
                    val row = BatchImport.row(mode)
                    entries.map { entry ->
                        Enqueuer.buildJob(url = entry.url, title = entry.title, uploader = entry.group,
                            kind = row.kind, row = row, label = row.label, audioFormat = row.audioFormat,
                            preset = true, parallel = parallel, playlistIndex = entry.sourceIndex)
                    }
                }
                withContext(NonCancellable + Dispatchers.IO) {
                    DownloadRepositories.queue.load(ctx)
                    DownloadRepositories.queue.addAll(jobs)
                    DownloadService.start(ctx)
                }
                toast(getString(R.string.import_queued, jobs.size, parallel))
                dlSegment = Seg.ACTIVE
                switchTab(Tab.DOWNLOADS)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(getString(R.string.import_failed) + ": " + (e.message ?: e.javaClass.simpleName).take(160))
            } finally {
                importingBatch = false
            }
        }
    }

    // ------------------------------------------------------------------ Downloads

    private fun setupDownloads() {
        val dlRecycler = findViewById<RecyclerView>(R.id.dlRecycler)
        dlRecycler.layoutManager = LinearLayoutManager(this)
        dlRecycler.adapter = jobAdapter

        val queueRecycler = findViewById<RecyclerView>(R.id.queueRecycler)
        queueRecycler.layoutManager = LinearLayoutManager(this)
        queueRecycler.adapter = queueAdapter

        findViewById<View>(R.id.segActive).setOnClickListener { dlSegment = Seg.ACTIVE; renderDownloadsData() }
        findViewById<View>(R.id.segCompleted).setOnClickListener { dlSegment = Seg.DONE; renderDownloadsData() }
        findViewById<View>(R.id.segFailed).setOnClickListener { dlSegment = Seg.FAILED; renderDownloadsData() }
        findViewById<View>(R.id.btnQueueToggle).setOnClickListener {
            queueExpanded = !queueExpanded
            renderDownloadsData()
        }

        val searchInput = findViewById<EditText>(R.id.dlSearchInput)
        searchInput.background = NextUi.rect(this, NextUi.input(this), 23f, NextUi.stroke(this), 1f)
        searchInput.doAfterTextChanged { renderDownloadsData() }

        findViewById<ImageView>(R.id.btnDlSearch).apply {
            NextUi.tint(this, NextUi.text(this@NextDesignActivity))
            setOnClickListener {
                dlSearchOpen = !dlSearchOpen
                searchInput.visibility = if (dlSearchOpen) View.VISIBLE else View.GONE
                if (dlSearchOpen) {
                    searchInput.requestFocus()
                    showKeyboard(searchInput)
                } else {
                    searchInput.text?.clear()
                    hideKeyboard()
                    renderDownloadsData()
                }
            }
        }
        findViewById<ImageView>(R.id.btnDlSettings).apply {
            NextUi.tint(this, NextUi.text(this@NextDesignActivity))
            setOnClickListener { openSettingsPage() }
        }
        findViewById<ImageView>(R.id.btnDlMenu).apply {
            NextUi.tint(this, NextUi.text(this@NextDesignActivity))
            setOnClickListener { showDownloadsMenu() }
        }

        findViewById<ImageView>(R.id.summaryGaugeIcon).let { NextUi.tint(it, AppColors.currentAccent()) }
        renderDownloadsData()
    }

    private fun showDownloadsMenu() {
        val failedJobs = DownloadRepositories.queue.jobs.value.filter { it.status == JobStatus.FAILED }
        val labels = mutableListOf(getString(R.string.next_clear_done_title))
        if (failedJobs.isNotEmpty()) labels.add(getString(R.string.retry_failed_all, failedJobs.size))
        MaterialAlertDialogBuilder(this)
            .setItems(labels.toTypedArray()) { _, which ->
                when (which) {
                    0 -> {
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) { DownloadRepositories.queue.clearFinished() }
                            renderDownloadsData()
                            renderRecentLinks()
                        }
                    }
                    1 -> if (failedJobs.isNotEmpty()) {
                        serviceCmd(DownloadService.ACTION_RETRY, failedJobs.map { it.id })
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderDownloadsData() {
        if (!::b.isInitialized) return
        val accent = AppColors.currentAccent()
        val surface = NextUi.surface(this)
        val all = DownloadRepositories.queue.jobs.value
        val running = all.filter { it.status == JobStatus.RUNNING }
        val activeList = all.filter { it.status == JobStatus.RUNNING || it.status == JobStatus.PAUSED }
        val doneList = all.filter { it.status == JobStatus.DONE }
        val failedList = all.filter { it.status == JobStatus.FAILED || it.status == JobStatus.CANCELED }
        val queuedList = all.filter { it.status == JobStatus.QUEUED }

        val totalBps = running.sumOf { NextUi.jobSpeedBps(it.speed) ?: 0.0 }
        findViewById<TextView>(R.id.dlSubtitle).text = if (totalBps > 0.0) {
            getString(R.string.next_dl_subtitle_speed, running.size, NextUi.formatBps(totalBps))
        } else {
            getString(R.string.next_dl_subtitle, running.size)
        }

        findViewById<LinearLayout>(R.id.dlSegmentsBar).background =
            NextUi.rect(this, surface, 24f, NextUi.stroke(this), 1f)
        styleSeg(findViewById(R.id.segActive), getString(R.string.next_seg_active, activeList.size), dlSegment == Seg.ACTIVE, accent)
        styleSeg(findViewById(R.id.segCompleted), getString(R.string.next_seg_completed, doneList.size), dlSegment == Seg.DONE, accent)
        styleSeg(findViewById(R.id.segFailed), getString(R.string.next_seg_failed, failedList.size), dlSegment == Seg.FAILED, accent)

        val q = findViewById<EditText>(R.id.dlSearchInput).text?.toString()?.trim().orEmpty()
        val base = when (dlSegment) {
            Seg.ACTIVE -> activeList
            Seg.DONE -> doneList
            else -> failedList
        }
        val visible = if (q.isBlank()) base else base.filter { (it.title + " " + it.url + " " + it.uploader).contains(q, true) }
        jobAdapter.submitList(visible)

        findViewById<LinearLayout>(R.id.dlEmptyView).visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.dlEmptyTitle).text = getString(
            if (dlSegment == Seg.FAILED) R.string.next_empty_failed else R.string.next_empty_downloads
        )
        findViewById<TextView>(R.id.dlEmptySub).text = getString(
            if (dlSegment == Seg.FAILED) R.string.next_empty_failed_sub else R.string.next_empty_downloads_sub
        )

        findViewById<LinearLayout>(R.id.btnQueueToggle).background =
            NextUi.ripple(this, NextUi.rect(this, surface, 20f, NextUi.stroke(this), 1f), 20f, accent)
        findViewById<TextView>(R.id.queueHeaderLabel).text = getString(R.string.next_queue_header, queuedList.size)
        findViewById<ImageView>(R.id.queueChevron).let {
            NextUi.tint(it, NextUi.muted(this))
            it.rotation = if (queueExpanded) 180f else 0f
        }
        findViewById<RecyclerView>(R.id.queueRecycler).visibility =
            if (queueExpanded && queuedList.isNotEmpty()) View.VISIBLE else View.GONE
        queueAdapter.submit(queuedList)

        findViewById<LinearLayout>(R.id.summaryCard).background =
            NextUi.rect(this, surface, 22f, NextUi.stroke(this), 1f)
        NextUi.tint(findViewById(R.id.summaryGaugeIcon), accent)
        findViewById<TextView>(R.id.summarySpeed).text =
            if (totalBps > 0.0) NextUi.formatBps(totalBps) else getString(R.string.next_idle)
        findViewById<TextView>(R.id.summaryActive).text = "${running.size} / ${Prefs.parallelDownloads(this)}"
    }

    private fun styleSeg(tv: TextView, label: String, selected: Boolean, accent: Int) {
        tv.text = label
        if (selected) {
            tv.background = NextUi.rect(this, accent, 20f)
            tv.setTextColor(Color.WHITE)
        } else {
            tv.background = NextUi.rect(this, Color.TRANSPARENT, 20f)
            tv.setTextColor(NextUi.text(this))
        }
    }

    private fun serviceCmd(action: String, ids: List<String>) {
        if (ids.isEmpty()) return
        runCatching {
            ContextCompat.startForegroundService(
                this,
                Intent(this, DownloadService::class.java).apply {
                    this.action = action
                    putStringArrayListExtra("jobIds", ArrayList(ids))
                }
            )
        }
    }

    private fun onJobPrimary(job: Job) {
        when (job.status) {
            JobStatus.RUNNING, JobStatus.QUEUED -> serviceCmd(DownloadService.ACTION_PAUSE, listOf(job.id))
            JobStatus.PAUSED -> serviceCmd(DownloadService.ACTION_RESUME, listOf(job.id))
            JobStatus.DONE -> openJobFile(job)
            JobStatus.FAILED -> serviceCmd(DownloadService.ACTION_RETRY, listOf(job.id))
            JobStatus.CANCELED -> {
                LinkIntake.parse(job.url)?.let { openPicker(it, job.kind) }
                    ?: run { switchTab(Tab.GRAB); findViewById<EditText>(R.id.grabUrlInput).setText(job.url) }
            }
        }
    }

    private fun onJobSecondary(job: Job) {
        if (job.isFinished) {
            DownloadRepositories.queue.removeHistory(job.id)
        } else {
            serviceCmd(DownloadService.ACTION_CANCEL, listOf(job.id))
        }
    }

    private fun openJobFile(job: Job) {
        val uriStr = job.mediaUri
        if (job.kind == Kind.IMAGE && uriStr != null) {
            val view = MediaSaver.openIntent(this, uriStr)
            if (view != null) {
                runCatching { startActivity(view) }.onFailure { toast(getString(R.string.media_unavailable)) }
                return
            }
        }
        if (uriStr != null) {
            val mime = if (job.kind == Kind.AUDIO) "audio/*" else if (job.kind == Kind.IMAGE) "image/*" else "video/*"
            runCatching {
                startActivity(Intent(this, PlayerActivity::class.java).apply {
                    putExtra("uri", uriStr)
                    putExtra("title", job.title)
                    putExtra("mime", mime)
                })
            }.onFailure { toast(getString(R.string.media_unavailable)) }
            return
        }
        val path = job.filePath
        if (path == null) { toast(getString(R.string.media_unavailable)); return }
        val f = java.io.File(path)
        if (!f.exists()) { toast(getString(R.string.media_unavailable)); return }
        runCatching {
            startActivity(Intent(this, PlayerActivity::class.java).apply {
                putExtra("uri", Uri.fromFile(f).toString())
                putExtra("title", job.title)
                putExtra("mime", if (job.kind == Kind.AUDIO) "audio/*" else if (job.kind == Kind.IMAGE) "image/*" else "video/*")
            })
        }.onFailure { toast(getString(R.string.media_unavailable)) }
    }

    private fun showJobMenu(job: Job, @Suppress("UNUSED_PARAMETER") anchor: View) {
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        if (job.status == JobStatus.DONE) {
            labels += getString(R.string.next_open_file)
            actions += { openJobFile(job) }
            if (job.mediaUri != null) {
                labels += getString(R.string.media_share)
                actions += {
                    runCatching {
                        val mime = contentResolver.getType(Uri.parse(job.mediaUri)) ?: when (job.kind) {
                            Kind.AUDIO -> "audio/*"
                            Kind.IMAGE -> "image/*"
                            Kind.VIDEO -> "video/*"
                        }
                        startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).apply {
                                    type = mime
                                    putExtra(Intent.EXTRA_STREAM, Uri.parse(job.mediaUri))
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                },
                                getString(R.string.media_share)
                            )
                        )
                    }.onFailure { toast(getString(R.string.media_unavailable)) }
                }
            }
        } else {
            labels += getString(if (job.status == JobStatus.PAUSED) R.string.action_resume else R.string.action_pause)
            actions += {
                if (job.status == JobStatus.PAUSED) serviceCmd(DownloadService.ACTION_RESUME, listOf(job.id))
                else serviceCmd(DownloadService.ACTION_PAUSE, listOf(job.id))
            }
            if (!job.isFinished) {
                labels += getString(R.string.action_cancel)
                actions += { serviceCmd(DownloadService.ACTION_CANCEL, listOf(job.id)) }
            }
        }

        labels += getString(R.string.history_remove)
        actions += { DownloadRepositories.queue.removeHistory(job.id) }

        MaterialAlertDialogBuilder(this)
            .setTitle(job.title.ifBlank { job.url }.take(60))
            .setItems(labels.toTypedArray()) { _, i -> actions[i].invoke() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ Gallery

    private fun setupAdapters() {
        val grid = GridLayoutManager(this, 2)
        findViewById<RecyclerView>(R.id.galRecycler).apply {
            layoutManager = grid
            adapter = galleryAdapter
        }
        galleryAdapter.gridMode = galGrid
    }

    private fun setupGallery() {
        val chips = listOf(
            R.id.chipAll to "all",
            R.id.chipVideo to "video",
            R.id.chipAudio to "audio",
            R.id.chipImage to "image",
            R.id.chipFav to "favorites"
        )
        for ((id, key) in chips) {
            findViewById<TextView>(id).setOnClickListener {
                galType = key
                renderGalleryControls()
                renderGalleryItems()
            }
        }

        val searchInput = findViewById<EditText>(R.id.galSearchInput)
        searchInput.background = NextUi.rect(this, NextUi.input(this), 22f, NextUi.stroke(this), 1f)
        searchInput.doAfterTextChanged { renderGalleryItems() }

        findViewById<ImageView>(R.id.btnGalSearch).apply {
            NextUi.tint(this, NextUi.text(this@NextDesignActivity))
            setOnClickListener {
                galSearchOpen = !galSearchOpen
                searchInput.visibility = if (galSearchOpen) View.VISIBLE else View.GONE
                if (galSearchOpen) {
                    searchInput.requestFocus()
                    showKeyboard(searchInput)
                } else {
                    searchInput.text?.clear()
                    hideKeyboard()
                    renderGalleryItems()
                }
            }
        }
        findViewById<ImageView>(R.id.btnGalSettings).apply {
            NextUi.tint(this, NextUi.text(this@NextDesignActivity))
            setOnClickListener { openSettingsPage() }
        }
        findViewById<ImageView>(R.id.btnGalMenu).apply {
            NextUi.tint(this, NextUi.text(this@NextDesignActivity))
            setOnClickListener { showGalleryMenu() }
        }

        findViewById<LinearLayout>(R.id.btnGalSort).apply {
            background = NextUi.rect(this@NextDesignActivity, NextUi.surface(this@NextDesignActivity), 22f, NextUi.stroke(this@NextDesignActivity), 1f)
            setOnClickListener { chooseGallerySort() }
        }
        findViewById<ImageView>(R.id.btnGalGrid).setOnClickListener {
            galGrid = true
            renderGalleryControls()
            renderGalleryItems()
        }
        findViewById<ImageView>(R.id.btnGalList).setOnClickListener {
            galGrid = false
            renderGalleryControls()
            renderGalleryItems()
        }

        findViewById<TextView>(R.id.btnGalSelect).setOnClickListener {
            if (galSelectMode) exitGallerySelection() else enterGallerySelection()
        }
        findViewById<TextView>(R.id.btnGalSelCancel).setOnClickListener { exitGallerySelection() }
        findViewById<TextView>(R.id.btnGalSelAll).setOnClickListener {
            val allVisibleChosen = galVisibleIds.isNotEmpty() && galVisibleIds.all { id -> id in galSelection.ids }
            if (allVisibleChosen) galSelection.clear() else galSelection.all(galVisibleIds)
            renderGalleryItems()
        }
        findViewById<TextView>(R.id.btnGalFavBatch).setOnClickListener { applyGalleryBatchFavorite() }
        findViewById<TextView>(R.id.btnGalDeleteBatch).setOnClickListener { confirmGalleryBatchDelete() }

        renderGalleryControls()
        renderGalleryItems()
    }

    private fun showGalleryMenu() {
        val labels = listOf(
            getString(R.string.gallery_favorites),
            getString(R.string.gallery_all),
            getString(R.string.gallery_select_multiple)
        )
        MaterialAlertDialogBuilder(this)
            .setItems(labels.toTypedArray()) { _, which ->
                when (which) {
                    0 -> { galType = "favorites"; renderGalleryControls(); renderGalleryItems() }
                    1 -> { galType = "all"; renderGalleryControls(); renderGalleryItems() }
                    2 -> enterGallerySelection()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseGallerySort() {
        val ids = listOf("newest", "oldest", "name", "size")
        val labels = listOf(
            getString(R.string.sort_newest),
            getString(R.string.sort_oldest),
            getString(R.string.sort_name),
            getString(R.string.sort_size)
        )
        val checked = ids.indexOf(galSort).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.gallery_sort)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                galSort = ids[which]
                findViewById<TextView>(R.id.galSortLabel).text = labels[which]
                dialog.dismiss()
                renderGalleryItems()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderGalleryControls() {
        val accent = AppColors.currentAccent()
        val surface = NextUi.surface(this)
        val chips = listOf(
            R.id.chipAll to "all",
            R.id.chipVideo to "video",
            R.id.chipAudio to "audio",
            R.id.chipImage to "image",
            R.id.chipFav to "favorites"
        )
        for ((id, key) in chips) {
            val tv = findViewById<TextView>(id)
            val selected = galType == key
            tv.background = NextUi.ripple(
                this,
                if (selected) NextUi.rect(this, accent, 20f)
                else NextUi.rect(this, surface, 20f, NextUi.stroke(this), 1f),
                20f,
                accent
            )
            tv.setTextColor(if (selected) Color.WHITE else NextUi.text(this))
            tv.compoundDrawableTintList = ColorStateList.valueOf(if (selected) Color.WHITE else NextUi.text(this))
        }

        val sortIdx = listOf("newest", "oldest", "name", "size").indexOf(galSort).coerceAtLeast(0)
        val sortRes = listOf(R.string.sort_newest, R.string.sort_oldest, R.string.sort_name, R.string.sort_size)[sortIdx]
        findViewById<TextView>(R.id.galSortLabel).setText(sortRes)
        findViewById<LinearLayout>(R.id.btnGalSort).background =
            NextUi.ripple(this, NextUi.rect(this, surface, 22f, NextUi.stroke(this), 1f), 22f, accent)

        styleViewToggle(findViewById(R.id.btnGalGrid), galGrid, accent)
        styleViewToggle(findViewById(R.id.btnGalList), !galGrid, accent)

        findViewById<TextView>(R.id.btnGalSelect).apply {
            text = getString(if (galSelectMode) R.string.multi_done else R.string.multi_select)
            setTextColor(if (galSelectMode) Color.WHITE else NextUi.text(this@NextDesignActivity))
            background = NextUi.ripple(
                this@NextDesignActivity,
                NextUi.rect(
                    this@NextDesignActivity,
                    if (galSelectMode) accent else surface,
                    16f,
                    if (galSelectMode) null else NextUi.stroke(this@NextDesignActivity),
                    1f
                ),
                16f,
                accent
            )
        }

        val gl = findViewById<RecyclerView>(R.id.galRecycler)
        if (galGrid) {
            if (gl.layoutManager !is GridLayoutManager) gl.layoutManager = GridLayoutManager(this, 2)
        } else {
            if (gl.layoutManager !is LinearLayoutManager) gl.layoutManager = LinearLayoutManager(this)
        }
        galleryAdapter.gridMode = galGrid
        galleryAdapter.accentColor = accent
    }

    private fun styleViewToggle(iv: ImageView, selected: Boolean, accent: Int) {
        iv.background = NextUi.rect(
            this,
            if (selected) accent else NextUi.surface(this),
            13f,
            if (selected) null else NextUi.stroke(this),
            1f
        )
        NextUi.tint(iv, if (selected) Color.WHITE else NextUi.muted(this))
    }

    private fun renderGalleryItems() {
        if (!::b.isInitialized) return
        val search = findViewById<EditText>(R.id.galSearchInput)?.text?.toString().orEmpty()
        val items = CatalogRules.query(MediaCatalog.items.value, galType, search, galSort)
        galVisibleIds = items.map { it.id }
        galSelection.retain(MediaCatalog.items.value.map { it.id })
        galleryAdapter.updateSelection(galSelectMode, galSelection.ids)
        galleryAdapter.submitList(items)
        renderGallerySelectionBar()
        findViewById<LinearLayout>(R.id.galEmptyView).visibility =
            if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ Gallery multi-select

    private fun enterGallerySelection(initialId: String? = null) {
        galSelectMode = true
        if (!initialId.isNullOrBlank() && initialId !in galSelection.ids) galSelection.toggle(initialId)
        hideKeyboard()
        renderGalleryControls()
        renderGalleryItems()
    }

    private fun exitGallerySelection() {
        galSelectMode = false
        galSelection.clear()
        renderGalleryControls()
        renderGalleryItems()
    }

    private fun toggleGallerySelected(id: String) {
        galSelection.toggle(id)
        galleryAdapter.updateSelection(galSelectMode, galSelection.ids)
        renderGallerySelectionBar()
    }

    private fun renderGallerySelectionBar() {
        val bar = findViewById<LinearLayout>(R.id.galSelectionBar) ?: return
        bar.visibility = if (galSelectMode) View.VISIBLE else View.GONE
        val accent = AppColors.currentAccent()
        val surface = NextUi.surface(this)
        val count = galSelection.ids.size
        val chosenItems = MediaCatalog.items.value.filter { it.id in galSelection.ids }
        val favTarget = CatalogRules.batchFavoriteTarget(chosenItems.map { it.favorite })

        findViewById<TextView>(R.id.galSelCount).apply {
            text = getString(R.string.multi_count, count)
            setTextColor(NextUi.text(this@NextDesignActivity))
        }
        findViewById<TextView>(R.id.btnGalSelCancel).setTextColor(NextUi.muted(this))
        findViewById<TextView>(R.id.btnGalSelAll).apply {
            text = getString(R.string.multi_all)
            setTextColor(NextUi.accentText(this@NextDesignActivity))
            background = NextUi.ripple(this@NextDesignActivity, NextUi.rect(this@NextDesignActivity, surface, 16f), 16f, accent)
        }
        findViewById<TextView>(R.id.btnGalFavBatch).apply {
            text = getString(if (favTarget) R.string.favorite_add else R.string.favorite_remove)
            alpha = if (count == 0) 0.45f else 1f
            setTextColor(NextUi.text(this@NextDesignActivity))
            background = NextUi.ripple(
                this@NextDesignActivity,
                NextUi.rect(this@NextDesignActivity, NextUi.raised(this@NextDesignActivity), 14f, NextUi.stroke(this@NextDesignActivity), 1f),
                14f,
                accent
            )
        }
        findViewById<TextView>(R.id.btnGalDeleteBatch).apply {
            text = getString(R.string.media_delete)
            alpha = if (count == 0) 0.45f else 1f
            setTextColor(Color.WHITE)
            background = NextUi.ripple(this@NextDesignActivity, NextUi.rect(this@NextDesignActivity, 0xFFC62828.toInt(), 14f), 14f, accent)
        }
    }

    private fun applyGalleryBatchFavorite() {
        val chosen = MediaCatalog.items.value.filter { it.id in galSelection.ids }
        if (chosen.isEmpty()) {
            toast(getString(R.string.multi_hint))
            return
        }
        val ids = chosen.map { it.id }
        val target = CatalogRules.batchFavoriteTarget(chosen.map { it.favorite })
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { MediaCatalog.setFavorite(applicationContext, ids, target) }
        }
    }

    private fun confirmGalleryBatchDelete() {
        val chosen = MediaCatalog.items.value.filter { it.id in galSelection.ids }
        if (chosen.isEmpty()) {
            toast(getString(R.string.multi_hint))
            return
        }
        mediaActions?.confirmBatch(chosen) {
            runOnUiThread { if (!isFinishing) exitGallerySelection() }
        }
    }

    // ------------------------------------------------------------------ Shell tab swipe

    private fun tabSwipeAllowed(): Boolean {
        if (!::b.isInitialized) return false
        if (webShowing || settingsSectionOpen != null || settingsSearchOpen || galSelectMode) return false
        return currentTab in TabNavigation.order && currentTab != Tab.SETTINGS
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val swipe = nextTabSwipe
        if (swipe != null && tabSwipeAllowed()) {
            return swipe.dispatch(ev) { e -> super.dispatchTouchEvent(e) }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun performTabSwipe(step: Int) {
        if (!tabSwipeAllowed() || step == 0) return
        val target = TabNavigation.next(currentTab, step)
        if (target != currentTab && target in TabNavigation.order) {
            hideKeyboard()
            switchTab(target)
        }
    }

    private fun animateShellTabChange(fromTab: Int, toTab: Int) {
        val reduced = getSharedPreferences("motion", MODE_PRIVATE).getBoolean("reduce", false)
        if (reduced) return
        val oldPos = TabNavigation.order.indexOf(fromTab)
        val newPos = TabNavigation.order.indexOf(toTab)
        val direction = if (newPos >= oldPos) 1f else -1f
        val distance = b.nextFlipper.width.takeIf { it > 0 }?.toFloat() ?: NextUi.px(this, 260f)
        b.nextFlipper.animate().cancel()
        b.nextFlipper.translationX = distance * 0.28f * direction
        b.nextFlipper.alpha = 0.35f
        b.nextFlipper.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(210L)
            .setInterpolator(DecelerateInterpolator(1.4f))
            .start()
    }

    internal fun onHistoryPrefToggled() {
        if (isFinishing || isDestroyed) return
        renderRecentLinks()
    }

    /** Used by Settings -> Delete download history: removes finished history + recent links, never files or Gallery. */
    internal fun clearDownloadHistoryAndRefresh() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { Prefs.clearDownloadHistory(applicationContext) }
            if (isFinishing || isDestroyed) return@launch
            renderRecentLinks()
            if (currentTab == Tab.DOWNLOADS) renderDownloadsData()
            toast(getString(R.string.history_clear_done))
        }
    }

    private fun openSavedMedia(m: SavedMedia) {
        runCatching {
            if (m.image) {
                val intent = MediaSaver.openIntent(this, m.uri)
                if (intent != null) startActivity(intent)
            } else {
                startActivity(Intent(this, PlayerActivity::class.java).apply {
                    putExtra("uri", m.uri)
                    putExtra("title", m.title)
                    putExtra("mime", m.mime.ifBlank { if (m.audio) "audio/*" else "video/*" })
                })
            }
        }.onFailure { toast(getString(R.string.media_unavailable)) }
    }

    private fun showMediaMenu(m: SavedMedia, @Suppress("UNUSED_PARAMETER") anchor: View) {
        val labels = listOf(
            getString(R.string.next_open_file),
            getString(R.string.media_share),
            getString(if (m.favorite) R.string.favorite_remove else R.string.favorite_add),
            getString(R.string.gallery_select_multiple),
            getString(R.string.media_delete)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(m.title.ifBlank { m.name }.take(60))
            .setItems(labels.toTypedArray()) { _, which ->
                when (which) {
                    0 -> openSavedMedia(m)
                    1 -> shareSavedMedia(m)
                    2 -> lifecycleScope.launch(Dispatchers.IO) {
                        runCatching { MediaCatalog.favorite(applicationContext, m.id) }
                    }
                    3 -> enterGallerySelection(m.id)
                    4 -> mediaActions?.confirm(listOf(m))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun shareSavedMedia(m: SavedMedia) {
        runCatching {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = m.mime.ifBlank { if (m.audio) "audio/*" else if (m.image) "image/*" else "video/*" }
                        putExtra(Intent.EXTRA_STREAM, Uri.parse(m.uri))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    getString(R.string.media_share)
                )
            )
        }.onFailure { toast(getString(R.string.media_unavailable)) }
    }

    // ------------------------------------------------------------------ Browse (real WebView)

    // ------------------------- Clipboard detection & Next bottom popup -------------------------

    private fun styleClipPopup() {
        val accent = AppColors.currentAccent()
        val card = findViewById<LinearLayout>(R.id.clipBottomPopup) ?: return
        card.background = NextUi.rect(this, NextUi.surface(this), 24f, NextUi.blend(accent, NextUi.stroke(this), 0.5f), 1.2f)
        card.elevation = NextUi.px(this, 14f)
        findViewById<TextView>(R.id.clipPopupTitle)?.setTextColor(NextUi.text(this))
        findViewById<TextView>(R.id.clipPopupUrl)?.setTextColor(NextUi.muted(this))
        findViewById<ImageView>(R.id.clipPopupIcon)?.let { iv ->
            iv.background = NextUi.circle(this, accent)
            NextUi.tint(iv, Color.WHITE)
        }
        findViewById<ImageView>(R.id.btnClipPopupClose)?.let { NextUi.tint(it, NextUi.muted(this)) }
        findViewById<TextView>(R.id.btnClipPopupGrab)?.apply {
            background = NextUi.ripple(
                this@NextDesignActivity,
                NextUi.grad(
                    this@NextDesignActivity,
                    intArrayOf(accent, NextUi.blend(accent, AppColors.currentAccent2(), 0.35f)),
                    22f,
                    GradientDrawable.Orientation.LEFT_RIGHT
                ),
                22f,
                accent
            )
            setTextColor(Color.WHITE)
        }
        findViewById<TextView>(R.id.btnClipPopupPaste)?.apply {
            background = NextUi.ripple(
                this@NextDesignActivity,
                NextUi.rect(this@NextDesignActivity, NextUi.input(this@NextDesignActivity), 22f, NextUi.stroke(this@NextDesignActivity), 1f),
                22f,
                accent
            )
            setTextColor(NextUi.text(this@NextDesignActivity))
        }
    }

    private fun setupClipboardPopup() {
        styleClipPopup()
        findViewById<ImageView>(R.id.btnClipPopupClose).setOnClickListener { dismissClipPopup() }
        findViewById<TextView>(R.id.btnClipPopupGrab).setOnClickListener { openClipboardPopupLink() }
        findViewById<TextView>(R.id.btnClipPopupPaste).setOnClickListener {
            val u = clipPopupUrl ?: return@setOnClickListener
            val link = LinkIntake.parse(u) ?: LinkIntake.extract(u)
            dismissClipPopup()
            if (link != null) {
                lastHandledClipUrl = link.url
                ClipWatch.dismiss(this)
                switchTab(Tab.GRAB)
                val input = findViewById<EditText>(R.id.grabUrlInput)
                input.setText(link.url)
                input.setSelection(link.url.length)
            }
        }
    }

    internal fun updateClipboardWatchSetting() {
        if (!::b.isInitialized) return
        syncClipboardWatcher()
    }

    private fun syncClipboardWatcher() {
        if (isFinishing || isDestroyed) return
        // Never show the old Classic sheet in Next; only the Next bottom popup.
        if (!Prefs.watchClipboard(this)) {
            stopForegroundClipListener()
            findViewById<View>(R.id.clipBottomPopup)?.visibility = View.GONE
            return
        }
        startForegroundClipListener()
        clipCheckHandler.removeCallbacksAndMessages(null)
        clipCheckHandler.postDelayed({ maybeShowClipboardPopup(fromResume = true) }, 250L)
    }

    private fun startForegroundClipListener() {
        if (foregroundClipListener != null) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            if (Prefs.watchClipboard(this) && !isFinishing && !isDestroyed) {
                clipCheckHandler.removeCallbacksAndMessages(null)
                clipCheckHandler.postDelayed({ maybeShowClipboardPopup(fromResume = false) }, 180L)
            }
        }
        runCatching { cm.addPrimaryClipChangedListener(listener) }
        foregroundClipListener = listener
    }

    private fun stopForegroundClipListener() {
        val l = foregroundClipListener ?: return
        runCatching {
            (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.removePrimaryClipChangedListener(l)
        }
        foregroundClipListener = null
    }

    private fun currentClipboardLink(): MediaLinkRequest? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val text = runCatching {
            cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        }.getOrNull() ?: return null
        return LinkIntake.extract(text)
    }

    private fun maybeShowClipboardPopup(fromResume: Boolean) {
        if (!Prefs.watchClipboard(this) || isFinishing || isDestroyed) return
        val link = currentClipboardLink() ?: return
        val url = link.url
        if (url.isBlank() || url == lastPromptedClipUrl || url == lastHandledClipUrl) return
        val card = findViewById<View>(R.id.clipBottomPopup) ?: return
        if (card.visibility == View.VISIBLE && clipPopupUrl == url) return
        val inputUrl = findViewById<EditText>(R.id.grabUrlInput)?.text?.toString()?.trim().orEmpty()
        if (inputUrl.isNotEmpty() && inputUrl == url) return
        lastPromptedClipUrl = url
        showClipPopup(link)
    }

    private fun showClipPopup(link: MediaLinkRequest) {
        val card = findViewById<LinearLayout>(R.id.clipBottomPopup) ?: return
        clipPopupUrl = link.url
        styleClipPopup()
        findViewById<TextView>(R.id.clipPopupUrl)?.text = link.url
        // Float neatly above the bottom navigation bar when it is shown.
        val lp = card.layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            val navVisible = findViewById<View>(R.id.nextBottomNavBar)?.visibility == View.VISIBLE
            val navH = findViewById<View>(R.id.nextBottomNavBar)?.height ?: 0
            lp.bottomMargin = (if (navVisible) maxOf(navH, NextUi.pxInt(this, 72f)) else NextUi.pxInt(this, 16f)) + NextUi.pxInt(this, 12f)
            card.layoutParams = lp
        }
        card.animate().cancel()
        card.alpha = 0f
        card.translationY = NextUi.px(this, 28f)
        card.visibility = View.VISIBLE
        card.bringToFront()
        card.animate().alpha(1f).translationY(0f).setDuration(240L).start()
    }

    private fun dismissClipPopup() {
        val card = findViewById<View>(R.id.clipBottomPopup) ?: return
        card.animate().cancel()
        card.visibility = View.GONE
        clipPopupUrl = null
    }

    private fun openClipboardPopupLink() {
        val u = clipPopupUrl ?: return
        val link = LinkIntake.parse(u) ?: LinkIntake.extract(u)
        dismissClipPopup()
        if (link == null) {
            toast(getString(R.string.status_error))
            return
        }
        lastHandledClipUrl = link.url
        ClipWatch.dismiss(this)
        val input = findViewById<EditText>(R.id.grabUrlInput)
        input?.setText(link.url)
        link.url.let { input?.setSelection(it.length) }
        val mode = when {
            link.isPlaylist -> GrabMode.PLAYLIST
            grabMode == GrabMode.AUDIO -> GrabMode.AUDIO
            grabMode == GrabMode.IMAGE -> GrabMode.IMAGE
            else -> GrabMode.VIDEO
        }
        openLink(link, mode)
    }

    private fun styleBrowseChrome() {
        val accent = AppColors.currentAccent()
        val bar = findViewById<LinearLayout>(R.id.browseUrlBar) ?: return
        bar.background = NextUi.ripple(
            this,
            NextUi.rect(this, NextUi.surface(this), 30f, NextUi.blend(accent, NextUi.stroke(this), 0.55f), 1.2f),
            30f,
            accent
        )
        bar.elevation = NextUi.px(this, 3f)
        findViewById<ImageView>(R.id.browseSearchIcon)?.let { NextUi.tint(it, accent) }
        findViewById<TextView>(R.id.btnBrowseGo)?.apply {
            background = NextUi.ripple(
                this@NextDesignActivity,
                NextUi.grad(
                    this@NextDesignActivity,
                    intArrayOf(accent, NextUi.blend(accent, AppColors.currentAccent2(), 0.35f)),
                    21f,
                    GradientDrawable.Orientation.LEFT_RIGHT
                ),
                21f,
                accent
            )
            setTextColor(Color.WHITE)
        }
        findViewById<ImageView>(R.id.browseStartIcon)?.let { icon ->
            icon.background = NextUi.circle(this, NextUi.fade(accent, 36))
            NextUi.tint(icon, accent)
        }
    }

    private fun setupBrowse() {
        styleBrowseChrome()

        val input = findViewById<EditText>(R.id.browseUrlInput)
        input.setTextColor(NextUi.text(this))
        input.setHintTextColor(NextUi.muted(this))
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_SEARCH) {
                openBrowseAddress(null)
                true
            } else false
        }
        // Long-tap pastes directly from clipboard (one gesture, instant paste).
        input.setOnLongClickListener {
            pasteIntoBrowseInput()
            true
        }
        input.doAfterTextChanged {
            if (!webShowing) pulseBrowseTyping()
        }
        findViewById<TextView>(R.id.btnBrowseGo).setOnClickListener { openBrowseAddress(null) }
        findViewById<ImageView>(R.id.btnBrowseSettings).apply {
            NextUi.tint(this, NextUi.text(this@NextDesignActivity))
            setOnClickListener { openSettingsPage() }
        }
        updateBrowseSettingsGear()

        // Five known-site shortcuts beneath the search bar.
        findViewById<View>(R.id.siteYoutube).setOnClickListener { openKnownSite("https://www.youtube.com/") }
        findViewById<View>(R.id.siteX).setOnClickListener { openKnownSite("https://x.com/") }
        findViewById<View>(R.id.siteFacebook).setOnClickListener { openKnownSite("https://www.facebook.com/") }
        findViewById<View>(R.id.siteInstagram).setOnClickListener { openKnownSite("https://www.instagram.com/") }
        findViewById<View>(R.id.siteReddit).setOnClickListener { openKnownSite("https://www.reddit.com/") }

        // Browser overlay: hidden until a website is opened.
        val overlay = findViewById<FrameLayout>(R.id.browserOverlayRoot)
        overlay.visibility = View.GONE
        overlay.setBackgroundColor(NextUi.bg(this))

        // Fallback status-bar / notch height until real window insets arrive.
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resId > 0) browserTopInset = resources.getDimensionPixelSize(resId)
        applyBrowserWindowMargins()

        ViewCompat.setOnApplyWindowInsetsListener(overlay) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            browserTopInset = bars.top
            browserBottomInset = bars.bottom
            applyBrowserWindowMargins()
            insets
        }
        ViewCompat.requestApplyInsets(overlay)

        // Calm grey X always on top while browsing (below clock/notch, never annoying).
        findViewById<ImageView>(R.id.btnBrowserClose).apply {
            val greyBg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xA6CFCFD4.toInt())
            }
            background = greyBg
            NextUi.tint(this, 0xFF55555B.toInt())
            alpha = 0.9f
            setOnClickListener { exitBrowserToApp() }
        }

        // Floating Grab pill (visible ONLY while media plays AND enabled in Settings).
        findViewById<LinearLayout>(R.id.btnBrowserGrab).apply {
            background = NextUi.ripple(
                this@NextDesignActivity,
                NextUi.grad(
                    this@NextDesignActivity,
                    intArrayOf(AppColors.currentAccent(), AppColors.currentAccent2()),
                    24f,
                    GradientDrawable.Orientation.LEFT_RIGHT
                ),
                24f,
                Color.WHITE
            )
            elevation = NextUi.px(this@NextDesignActivity, 8f)
            visibility = View.GONE
            (getChildAt(0) as? ImageView)?.let { NextUi.tint(it, Color.WHITE) }
            setOnClickListener { grabFromBrowser() }
        }
    }

    private fun pasteIntoBrowseInput() {
        val input = findViewById<EditText>(R.id.browseUrlInput)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = runCatching {
            cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        }.getOrNull()
        if (!text.isNullOrBlank()) {
            input.setText(text.trim())
            input.setSelection(input.text?.length ?: 0)
            input.requestFocus()
            toast(getString(R.string.next_toast_pasted))
        } else {
            toast(getString(R.string.next_toast_no_link))
        }
    }

    private fun openKnownSite(homeUrl: String) {
        findViewById<EditText>(R.id.browseUrlInput).setText(homeUrl)
        openBrowseAddress(homeUrl)
    }

    /** Subtle bounce/shimmer on the bar and icon while typing — never touches text or cursor. */
    private fun pulseBrowseTyping() {
        val now = System.currentTimeMillis()
        if (now - lastBrowseTypeAnimAt < 110L) return
        lastBrowseTypeAnimAt = now
        browseTypeAnimator?.cancel()
        val bar = findViewById<LinearLayout>(R.id.browseUrlBar) ?: return
        bar.pivotX = NextUi.px(this, 30f)
        bar.pivotY = bar.height / 2f
        browseTypeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                val wave = kotlin.math.sin(t * Math.PI.toFloat()).coerceIn(0f, 1f)
                bar.scaleX = 1f + 0.028f * wave
                bar.scaleY = 1f + 0.05f * wave
                findViewById<ImageView>(R.id.browseSearchIcon)?.let { icon ->
                    icon.scaleX = 1f + 0.22f * wave
                    icon.scaleY = 1f + 0.22f * wave
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    bar.scaleX = 1f
                    bar.scaleY = 1f
                    findViewById<ImageView>(R.id.browseSearchIcon)?.let { icon ->
                        icon.scaleX = 1f
                        icon.scaleY = 1f
                    }
                }
            })
            start()
        }
    }

    /**
     * Opening choreography for the Browse tab:
     *  1. A search icon appears right in the middle of the screen.
     *  2. It expands into the full rounded search bar.
     *  3. The five social-media icons spread out underneath it and "Browse+" settles above.
     */
    private fun playBrowseOpeningAnimation() {
        cancelBrowseIntro()
        val title = findViewById<View>(R.id.browseTitle) ?: return
        val centerCol = findViewById<LinearLayout>(R.id.browseCenterColumn) ?: return
        val bar = findViewById<LinearLayout>(R.id.browseUrlBar) ?: return
        val barIcon = findViewById<ImageView>(R.id.browseSearchIcon) ?: return
        val sitesRow = findViewById<LinearLayout>(R.id.browseSitesRow) ?: return
        val startIcon = findViewById<ImageView>(R.id.browseStartIcon) ?: return

        styleBrowseChrome()
        title.alpha = 0f
        title.translationY = -NextUi.px(this, 18f)
        centerCol.alpha = 0f
        bar.pivotX = NextUi.px(this, 28f)
        bar.pivotY = bar.height / 2f
        bar.scaleX = 0.22f
        bar.scaleY = 0.72f
        barIcon.alpha = 0f

        val cells = (0 until sitesRow.childCount).map { sitesRow.getChildAt(it) }
        cells.forEach { cell ->
            cell.alpha = 0f
            cell.translationX = 0f
            cell.translationY = -NextUi.px(this, 46f)
        }

        startIcon.visibility = View.VISIBLE
        startIcon.alpha = 0f
        startIcon.scaleX = 0.5f
        startIcon.scaleY = 0.5f
        startIcon.translationX = 0f
        startIcon.translationY = 0f

        // 1) Search icon appears in the middle of the screen.
        val iconAppear = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 290L
            interpolator = OvershootInterpolator(1.25f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                startIcon.alpha = f.coerceIn(0f, 1f)
                val sc = 0.5f + 0.7f * f
                startIcon.scaleX = sc
                startIcon.scaleY = sc
            }
        }

        // 2) Icon expands and settles into the full search bar.
        val iconToBar = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 430L
            interpolator = DecelerateInterpolator(1.25f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                // Fly smoothly from screen center into the bar's leading search-icon slot.
                val targetX = centerCol.left + bar.left + barIcon.left + barIcon.width / 2f
                val targetY = centerCol.top + bar.top + barIcon.top + barIcon.height / 2f
                val homeX = startIcon.left + startIcon.width / 2f
                val homeY = startIcon.top + startIcon.height / 2f
                startIcon.translationX = (targetX - homeX) * f
                startIcon.translationY = (targetY - homeY) * f
                startIcon.alpha = (1f - f * 1.45f).coerceIn(0f, 1f)
                val sc = (1.2f - 0.65f * f).coerceAtLeast(0.55f)
                startIcon.scaleX = sc
                startIcon.scaleY = sc

                bar.pivotX = NextUi.px(this@NextDesignActivity, 28f)
                bar.pivotY = bar.height / 2f
                bar.scaleX = 0.22f + 0.78f * f
                bar.scaleY = 0.72f + 0.28f * f
                centerCol.alpha = (f * 1.5f).coerceAtMost(1f)
                barIcon.alpha = ((f - 0.5f) / 0.5f).coerceIn(0f, 1f)
            }
        }

        // 3) "Browse+" settles in and the 5 social icons spread underneath the bar.
        val titleIn = android.animation.ObjectAnimator.ofFloat(title, "translationY", -NextUi.px(this, 18f), 0f).apply {
            duration = 420L
            interpolator = DecelerateInterpolator()
        }
        val titleFade = android.animation.ObjectAnimator.ofFloat(title, "alpha", 0f, 1f).apply {
            duration = 360L
            interpolator = DecelerateInterpolator()
        }

        val phase2Parts = mutableListOf<Animator>(iconToBar, titleIn, titleFade)
        cells.forEachIndexed { idx, cell ->
            val slotsFromCenter = (2 - idx).toFloat()
            val spreadOut = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 500L
                interpolator = OvershootInterpolator(0.7f)
                startDelay = 40L + idx * 38L
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    val cellW = if (sitesRow.width > 0) sitesRow.width / 5f else NextUi.px(this@NextDesignActivity, 68f)
                    cell.translationX = slotsFromCenter * cellW * 0.85f * (1f - f)
                    cell.translationY = -NextUi.px(this@NextDesignActivity, 46f) * (1f - f)
                    cell.alpha = (f * 1.5f).coerceIn(0f, 1f)
                }
            }
            phase2Parts.add(spreadOut)
        }
        val phase2 = android.animation.AnimatorSet().apply { playTogether(phase2Parts) }

        val chain = android.animation.AnimatorSet()
        chain.playSequentially(iconAppear, phase2)
        chain.addListener(object : AnimatorListenerAdapter() {
            private var done = false
            private fun finish() {
                if (done) return
                done = true
                if (browseIntroAnimator === chain) browseIntroAnimator = null
                finishBrowseIntroVisuals(title, centerCol, bar, barIcon, sitesRow, startIcon)
            }
            override fun onAnimationEnd(animation: Animator) = finish()
            override fun onAnimationCancel(animation: Animator) = finish()
        })
        browseIntroAnimator = chain
        b.nextFlipper.post {
            if (browseIntroAnimator === chain) {
                if (currentTab == Tab.BROWSE && !webShowing) chain.start() else cancelBrowseIntro()
            }
        }
    }

    private fun finishBrowseIntroVisuals(
        title: View,
        centerCol: LinearLayout,
        bar: LinearLayout,
        barIcon: ImageView,
        sitesRow: LinearLayout,
        startIcon: ImageView
    ) {
        title.alpha = 1f
        title.translationY = 0f
        centerCol.alpha = 1f
        bar.scaleX = 1f
        bar.scaleY = 1f
        barIcon.alpha = 1f
        barIcon.scaleX = 1f
        barIcon.scaleY = 1f
        for (i in 0 until sitesRow.childCount) {
            sitesRow.getChildAt(i).apply {
                alpha = 1f
                translationX = 0f
                translationY = 0f
            }
        }
        startIcon.visibility = View.GONE
        startIcon.alpha = 0f
        startIcon.translationX = 0f
        startIcon.translationY = 0f
        startIcon.scaleX = 1f
        startIcon.scaleY = 1f
    }

    private fun cancelBrowseIntro() {
        browseIntroAnimator?.let {
            browseIntroAnimator = null
            runCatching { it.cancel() }
        }
        val title = findViewById<View>(R.id.browseTitle) ?: return
        finishBrowseIntroVisuals(
            title,
            findViewById<LinearLayout>(R.id.browseCenterColumn),
            findViewById<LinearLayout>(R.id.browseUrlBar),
            findViewById<ImageView>(R.id.browseSearchIcon),
            findViewById<LinearLayout>(R.id.browseSitesRow),
            findViewById<ImageView>(R.id.browseStartIcon)
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(): WebView? {
        webView?.let { return it }
        val container = findViewById<FrameLayout>(R.id.webContainer)
        val wv = runCatching {
            WebView(this).also { view ->
                container.addView(
                    view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
            }
        }.getOrNull() ?: run {
            toast(getString(R.string.media_unavailable))
            return null
        }
        webInitialized = true
        wv.setBackgroundColor(NextUi.bg(this))
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            allowFileAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            databaseEnabled = false
            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
        }
        runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(wv, false) }
        wv.webChromeClient = object : WebChromeClient() {}
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val u = url.orEmpty()
                return !(u.startsWith("http://") || u.startsWith("https://"))
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme?.lowercase(Locale.ROOT).orEmpty()
                return scheme != "http" && scheme != "https"
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url
                val scheme = uri?.scheme?.lowercase(Locale.ROOT).orEmpty()
                if (scheme == "http" || scheme == "https") {
                    val host = uri?.host?.lowercase(Locale.ROOT).orEmpty()
                    if (host.isNotEmpty() && browserAdHosts.any { host == it || host.endsWith(".$it") }) {
                        val path = uri?.path.orEmpty().lowercase(Locale.ROOT)
                        val mime = when {
                            path.endsWith(".js") -> "application/javascript"
                            path.endsWith(".css") -> "text/css"
                            else -> "text/plain"
                        }
                        return WebResourceResponse(mime, "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                browserMediaPlaying = false
                applyBrowserGrabVisibility(false)
                view?.evaluateJavascript(MEDIA_HOOK_JS, null)
                if (webShowing) showBrowseWebState()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                view?.evaluateJavascript(MEDIA_HOOK_JS, null)
                if (webShowing && !url.isNullOrBlank()) {
                    val input = findViewById<EditText>(R.id.browseUrlInput)
                    if (!input.hasFocus()) {
                        input.setText(url)
                        input.setSelection(input.text?.length ?: 0)
                    }
                }
            }
        }
        webView = wv
        return wv
    }

    private fun openBrowseAddress(explicit: String?) {
        val input = findViewById<EditText>(R.id.browseUrlInput)
        val raw = (explicit ?: input.text?.toString()).orEmpty().trim()
        if (raw.isBlank()) {
            input.requestFocus()
            showKeyboard(input)
            return
        }
        val target = when {
            raw.startsWith("http://") || raw.startsWith("https://") -> raw
            Patterns.WEB_URL.matcher(raw).matches() -> "https://$raw"
            else -> "https://duckduckgo.com/?q=${Uri.encode(raw)}"
        }
        val wv = ensureWebView() ?: return
        input.clearFocus()
        hideKeyboard()
        browserPollHandler.removeCallbacks(browserPollRunnable)
        showBrowseWebState()
        wv.loadUrl(target)
        browserPollHandler.postDelayed(browserPollRunnable, 1400L)
    }

    private fun showBrowseWebState() {
        currentTab = Tab.BROWSE
        webShowing = true
        updateBrowseSettingsGear()
        b.nextFlipper.displayedChild = Tab.BROWSE
        b.nextBottomNavBar.visibility = View.GONE
        val overlay = findViewById<FrameLayout>(R.id.browserOverlayRoot)
        overlay.setBackgroundColor(NextUi.bg(this))
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
        ViewCompat.requestApplyInsets(overlay)
        applyBrowserWindowMargins()
        webView?.onResume()
        // Status strip sits above padded webContainer — keep clock/notification icons legible on it.
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        runCatching {
            WindowInsetsControllerCompat(window, overlay).apply {
                isAppearanceLightStatusBars = !isNight
                isAppearanceLightNavigationBars = !isNight
            }
        }
        applyBrowserGrabVisibility(false)
        browserPollHandler.removeCallbacks(browserPollRunnable)
        browserPollHandler.postDelayed(browserPollRunnable, 900L)
    }

    /** Keep webpage strictly below status bar / notch and above gesture bar; X and Grab inside safe zone. */
    private fun applyBrowserWindowMargins() {
        findViewById<FrameLayout>(R.id.webContainer)?.let { wc ->
            val lp = wc.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && (lp.topMargin != browserTopInset || lp.bottomMargin != browserBottomInset)) {
                lp.topMargin = browserTopInset
                lp.bottomMargin = browserBottomInset
                wc.layoutParams = lp
            }
        }
        findViewById<ImageView>(R.id.btnBrowserClose)?.let { closeBtn ->
            val lp = closeBtn.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.topMargin = browserTopInset + NextUi.pxInt(this, 8f)
                closeBtn.layoutParams = lp
            }
        }
        findViewById<LinearLayout>(R.id.btnBrowserGrab)?.let { grab ->
            val lp = grab.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.bottomMargin = browserBottomInset + NextUi.pxInt(this, 22f)
                grab.layoutParams = lp
            }
        }
    }

    private fun applyBrowserGrabVisibility(playing: Boolean) {
        browserMediaPlaying = playing
        findViewById<LinearLayout>(R.id.btnBrowserGrab)?.let { btn ->
            val shouldShow = playing && Prefs.browserGrabButton(this)
            if (shouldShow) {
                if (btn.visibility != View.VISIBLE) {
                    btn.alpha = 0f
                    btn.translationY = NextUi.px(this, 16f)
                    btn.visibility = View.VISIBLE
                    btn.animate().alpha(1f).translationY(0f).setDuration(220L).start()
                }
            } else {
                btn.animate().cancel()
                btn.visibility = View.GONE
            }
        }
    }

    internal fun updateBrowserGrabSetting() {
        applyBrowserGrabVisibility(browserMediaPlaying)
    }

    private fun grabFromBrowser() {
        val pageUrl = webView?.url?.trim().orEmpty()
        val usable = pageUrl.startsWith("http://") || pageUrl.startsWith("https://")
        if (!usable) {
            toast(getString(R.string.next_toast_no_link))
            return
        }
        val link = LinkIntake.parse(pageUrl) ?: LinkIntake.extract(pageUrl)
        dismissBrowserOverlay()
        switchTab(Tab.GRAB)
        findViewById<EditText>(R.id.grabUrlInput).setText(pageUrl)
        if (link != null) {
            openLink(link, grabMode)
        } else {
            toast(getString(R.string.status_error))
        }
    }

    internal fun onPaletteSelectedInNextSettings() {
        createdPaletteKey = Prefs.paletteKey(this)
        styleBrowseChrome()
        styleClipPopup()
        findViewById<View>(R.id.browseTitle)?.invalidate()
        renderSettingsControls()
        settingsPanel.refresh()
    }

    private fun dismissBrowserOverlay() {
        webShowing = false
        updateBrowseSettingsGear()
        browserPollHandler.removeCallbacks(browserPollRunnable)
        browserMediaPlaying = false
        findViewById<LinearLayout>(R.id.btnBrowserGrab)?.visibility = View.GONE
        webView?.let { wv ->
            runCatching { wv.stopLoading() }
            runCatching { wv.onPause() }
        }
        findViewById<FrameLayout>(R.id.browserOverlayRoot)?.visibility = View.GONE
        if (::b.isInitialized) {
            b.nextBottomNavBar.visibility = View.VISIBLE
        }
        hideKeyboard()
        val lightShellIcons = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
            Configuration.UI_MODE_NIGHT_YES
        runCatching {
            WindowInsetsControllerCompat(window, b.root).apply {
                isAppearanceLightStatusBars = lightShellIcons
                isAppearanceLightNavigationBars = lightShellIcons
            }
        }
    }

    private fun exitBrowserToApp() {
        dismissBrowserOverlay()
        switchTab(Tab.BROWSE)
    }

    // ------------------------------------------------------------------ Settings (Next screen)

    private val settingsRowSpecs by lazy {
        listOf(
            Quad2(R.id.rowSetAppearance, R.string.settings_appearance, R.string.next_settings_appearance_sub, R.id.iconSetAppearance),
            Quad2(R.id.rowSetDownloads, R.string.settings_downloads, R.string.next_settings_downloads_sub, R.id.iconSetDownloads),
            Quad2(R.id.rowSetMedia, R.string.next_settings_media, R.string.next_settings_media_sub, R.id.iconSetMedia),
            Quad2(R.id.rowSetAdvanced, R.string.next_settings_advanced, R.string.next_settings_advanced_sub, R.id.iconSetAdvanced),
            Quad2(R.id.rowSetAbout, R.string.next_settings_about, R.string.next_settings_about_sub, R.id.iconSetAbout)
        )
    }

    private data class Quad2(val rowId: Int, val titleRes: Int, val subRes: Int, val iconId: Int)

    private fun setupSettings() {
        findViewById<ImageView>(R.id.btnSettingsBack).apply {
            NextUi.tint(this, NextUi.text(this@NextDesignActivity))
            setOnClickListener { switchTab(lastContentTab.takeIf { it != Tab.SETTINGS } ?: Tab.GRAB) }
        }
        findViewById<ImageView>(R.id.btnSettingsSearch).apply {
            NextUi.tint(this, NextUi.text(this@NextDesignActivity))
            setOnClickListener {
                settingsSearchOpen = !settingsSearchOpen
                val input = findViewById<EditText>(R.id.settingsFilterInput)
                input.visibility = if (settingsSearchOpen) View.VISIBLE else View.GONE
                if (settingsSearchOpen) {
                    input.requestFocus()
                    showKeyboard(input)
                } else {
                    input.text?.clear()
                    filterSettingsRows("")
                    hideKeyboard()
                }
            }
        }
        val filterInput = findViewById<EditText>(R.id.settingsFilterInput)
        filterInput.background = NextUi.rect(this, NextUi.input(this), 23f, NextUi.stroke(this), 1f)
        filterInput.doAfterTextChanged { filterSettingsRows(it?.toString().orEmpty()) }

        findViewById<View>(R.id.rowSetAppearance).setOnClickListener { openSettingsSection("appearance") }
        findViewById<View>(R.id.rowSetDownloads).setOnClickListener { openSettingsSection("downloads") }
        findViewById<View>(R.id.rowSetMedia).setOnClickListener { openSettingsSection("media") }
        findViewById<View>(R.id.rowSetAdvanced).setOnClickListener { openSettingsSection("advanced") }
        findViewById<View>(R.id.rowSetAbout).setOnClickListener { openSettingsSection("about") }
        findViewById<ImageView>(R.id.btnSetDetailBack).setOnClickListener { closeSettingsSection() }
        NextUi.tint(findViewById<ImageView>(R.id.btnSetDetailBack), NextUi.text(this))

        renderSettingsControls()
    }

    private fun renderSettingsControls() {
        if (!::b.isInitialized) return
        val surface = NextUi.surface(this)
        val accent = AppColors.currentAccent()

        findViewById<TextView>(R.id.settingsVersionText).text =
            "v${BuildInfo.version} (${BuildInfo.code})"
        findViewById<LinearLayout>(R.id.settingsHeroCard).background = NextUi.grad(
            this,
            intArrayOf(NextUi.blend(accent, 0xFFB52E68.toInt(), 0.45f), NextUi.blend(accent, 0xFF7B1F4B.toInt(), 0.5f)),
            24f,
            GradientDrawable.Orientation.TL_BR
        )
        findViewById<ImageView>(R.id.settingsHeroIcon).apply {
            background = NextUi.circle(this@NextDesignActivity, NextUi.fade(Color.WHITE, 52))
            NextUi.tint(this, Color.WHITE)
        }
        findViewById<TextView>(R.id.settingsNextBadge).background =
            NextUi.rect(this, NextUi.blend(accent, Color.BLACK, 0.3f), 8f)

        for (spec in settingsRowSpecs) {
            findViewById<LinearLayout>(spec.rowId).background = NextUi.ripple(
                this,
                NextUi.rect(this, surface, 20f, NextUi.stroke(this), 1f),
                20f,
                accent
            )
            val icon = findViewById<ImageView>(spec.iconId)
            icon.background = NextUi.rect(this, NextUi.raised(this), 12f)
            NextUi.tint(icon, NextUi.text(this))
        }
    }

    private fun filterSettingsRows(query: String) {
        val tokens = query.trim().lowercase(java.util.Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        for (spec in settingsRowSpecs) {
            val hay = (getString(spec.titleRes) + " " + getString(spec.subRes)).lowercase(java.util.Locale.ROOT)
            findViewById<View>(spec.rowId).visibility =
                if (tokens.all { hay.contains(it) }) View.VISIBLE else View.GONE
        }
    }

    private fun openSettingsSection(section: String) {
        settingsSectionOpen = section
        val titleRes = when (section) {
            "appearance" -> R.string.settings_appearance
            "downloads" -> R.string.settings_downloads
            "media" -> R.string.next_settings_media
            "advanced" -> R.string.settings_engine
            else -> R.string.next_settings_about
        }
        findViewById<TextView>(R.id.setDetailTitle).text = getString(titleRes)
        NextUi.tint(findViewById<ImageView>(R.id.btnSetDetailBack), NextUi.text(this))
        findViewById<ScrollView>(R.id.setDetailScroll).scrollTo(0, 0)
        findViewById<View>(R.id.settingsNextScroll).visibility = View.GONE
        findViewById<LinearLayout>(R.id.settingsDetailView).visibility = View.VISIBLE
        settingsPanel.render(section, findViewById<LinearLayout>(R.id.setDetailContainer))
    }

    private fun closeSettingsSection(): Boolean {
        if (settingsSectionOpen == null) return false
        settingsSectionOpen = null
        val detail = findViewById<View>(R.id.settingsDetailView) ?: return false
        detail.visibility = View.GONE
        findViewById<View>(R.id.settingsNextScroll)?.visibility = View.VISIBLE
        hideKeyboard()
        return true
    }

    // ------------------------------------------------------------------ misc helpers

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun hideKeyboard() {
        runCatching {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val win = currentFocus ?: window.decorView
            imm.hideSoftInputFromWindow(win.windowToken, 0)
        }
    }

    private fun showKeyboard(v: View) {
        v.post {
            runCatching {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }
}
