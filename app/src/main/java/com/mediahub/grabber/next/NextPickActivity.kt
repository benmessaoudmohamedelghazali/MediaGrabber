package com.mediahub.grabber.next

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.mediahub.grabber.AppColors
import com.mediahub.grabber.Enqueuer
import com.mediahub.grabber.Failures
import com.mediahub.grabber.FormatRow
import com.mediahub.grabber.InfoCache
import com.mediahub.grabber.Kind
import com.mediahub.grabber.MediaInfo
import com.mediahub.grabber.MediaRequest
import com.mediahub.grabber.MediaRequestTransfer
import com.mediahub.grabber.MetadataRequest
import com.mediahub.grabber.Prefs
import com.mediahub.grabber.R
import com.mediahub.grabber.Thumbs
import com.mediahub.grabber.Ytdlp
import com.mediahub.grabber.data.downloads.DownloadRepositories
import com.mediahub.grabber.engine.FastMetaProbe
import com.mediahub.grabber.human
import com.mediahub.grabber.isPreset
import com.mediahub.grabber.ui.LiquidGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Next-native format/quality picker (replaces Classic PickActivity in the Next shell).
 * Uses the exact same probe -> refine (Ytdlp.inspect) -> photo discovery -> Enqueuer pipeline.
 */
class NextPickActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_TAB = "com.mediahub.grabber.extra.INITIAL_TAB"
        private const val STATE_TAB = "np.tab"
        private const val STATE_SELECTED_KIND = "np.selected_kind"
        private const val STATE_SELECTED_FORMAT_ID = "np.selected_format_id"
        private const val STATE_SELECTED_LABEL = "np.selected_label"
        private const val STATE_TO_MP3 = "np.to_mp3"
        private const val STATE_CLIP_OPEN = "np.clip_open"
        private const val STATE_CLIP_START = "np.clip_start"
        private const val STATE_CLIP_END = "np.clip_end"
    }

    private lateinit var adapter: QualityListAdapter
    private var tab: Kind = Kind.VIDEO
    private lateinit var mediaRequest: MediaRequest
    private var info: MediaInfo
        get() = mediaRequest.media
        set(value) { mediaRequest = mediaRequest.copy(media = value) }
    private var refined: Boolean
        get() = mediaRequest.refined
        set(value) { mediaRequest = mediaRequest.copy(refined = value) }

    private var refineJob: Job? = null
    private var probeJob: Job? = null
    private var photoJob: Job? = null
    private var photoFetchStarted = false
    private var toMp3 = false
    private var metadataRequest = MetadataRequest()
    private var accentListener: ((Int, Int) -> Unit)? = null

    private fun tv(id: Int): TextView = findViewById(id)
    private fun iv(id: Int): ImageView = findViewById(id)
    private fun vw(id: Int): View = findViewById(id)
    private fun ll(id: Int): LinearLayout = findViewById(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.next_pick_activity)
        LiquidGlass.enableEdgeToEdge(this, vw(R.id.pickRoot))

        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { DownloadRepositories.queue.load(applicationContext) }
        }

        mediaRequest = MediaRequestTransfer.read(savedInstanceState)
            ?: MediaRequestTransfer.read(intent)
            ?: run { finish(); return }

        adapter = QualityListAdapter { updateDownloadLabel() }
        findViewById<RecyclerView>(R.id.pickRecycler).apply {
            layoutManager = LinearLayoutManager(this@NextPickActivity)
            adapter = this@NextPickActivity.adapter
        }

        styleChrome()
        val lightShell = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) !=
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        runCatching {
            androidx.core.view.WindowInsetsControllerCompat(window, vw(R.id.pickRoot)).apply {
                isAppearanceLightStatusBars = lightShell
                isAppearanceLightNavigationBars = lightShell
            }
        }
        accentListener = AppColors.register { _, _ ->
            if (::adapter.isInitialized && !isFinishing && !isDestroyed) {
                styleChrome()
                applyTabPalette()
                adapter.notifyDataSetChanged()
            }
        }

        val url = mediaRequest.url
        val platform = FastMetaProbe.detectPlatform(url)
        tv(R.id.pickPlatformBadge).text = platform.displayName
        renderMediaTexts()

        vw(R.id.pickBack).setOnClickListener { finish() }

        info.thumbnail?.let { loadThumb(it) }

        if (Ytdlp.youtubeId(url) == null && !refined) {
            probeJob = lifecycleScope.launch {
                val probe = try {
                    FastMetaProbe.probe(url)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                }
                if (probe != null && !refined && isFinishing.not() && isDestroyed.not()) {
                    val newTitle = probe.title ?: info.title
                    val newUploader = probe.author ?: info.uploader
                    val newThumb = info.thumbnail ?: probe.thumbnail
                    info = MediaInfo.quick(newTitle, newUploader, newThumb, info.videos, info.audios, info.images)
                    renderMediaTexts()
                    if (newThumb != null) loadThumb(newThumb)
                }
            }
        }

        tv(R.id.pickTabVideo).setOnClickListener { switchTab(Kind.VIDEO) }
        tv(R.id.pickTabAudio).setOnClickListener { switchTab(Kind.AUDIO) }
        tv(R.id.pickTabPhoto).setOnClickListener { switchTab(Kind.IMAGE) }
        ll(R.id.pickBtnDownload).setOnClickListener { download() }
        ll(R.id.pickMp3Row).setOnClickListener { toggleMp3() }
        tv(R.id.pickClipToggle).setOnClickListener { toggleClipInputs() }
        tv(R.id.pickRefineCancel).setOnClickListener { stopRefine() }

        toMp3 = savedInstanceState?.getBoolean(STATE_TO_MP3) ?: Prefs.mp3Default(this)
        if (savedInstanceState?.getBoolean(STATE_CLIP_OPEN) == true) {
            vw(R.id.pickClipInputs).visibility = View.VISIBLE
        }
        findViewById<EditText>(R.id.pickClipStart).setText(savedInstanceState?.getString(STATE_CLIP_START).orEmpty())
        findViewById<EditText>(R.id.pickClipEnd).setText(savedInstanceState?.getString(STATE_CLIP_END).orEmpty())
        renderMp3()

        val restoredTab = savedInstanceState?.getString(STATE_TAB)
            ?.let { name -> runCatching { Kind.valueOf(name) }.getOrNull() }
        val requestedTab = intent.getStringExtra(EXTRA_INITIAL_TAB)
            ?.let { name -> runCatching { Kind.valueOf(name) }.getOrNull() }
        switchTab(
            restoredTab ?: requestedTab ?: when {
                info.images.isNotEmpty() && info.videos.isEmpty() -> Kind.IMAGE
                info.videos.isNotEmpty() -> Kind.VIDEO
                else -> Kind.AUDIO
            }
        )

        val savedKind = savedInstanceState?.getString(STATE_SELECTED_KIND)
            ?.let { name -> runCatching { Kind.valueOf(name) }.getOrNull() }
        val savedFormatId = savedInstanceState?.getString(STATE_SELECTED_FORMAT_ID)
        val savedLabel = savedInstanceState?.getString(STATE_SELECTED_LABEL)
        if (savedKind != null && savedFormatId != null && savedLabel != null) {
            adapter.selectByIdentity(savedKind, savedFormatId, savedLabel)
            updateDownloadLabel()
        }
        startRefine()
    }

    private fun styleChrome() {
        vw(R.id.pickRoot).setBackgroundColor(NextUi.bg(this))
        val accent = AppColors.currentAccent()
        NextUi.tint(iv(R.id.pickMp3Icon), NextUi.text(this))
        NextUi.tint(iv(R.id.pickBtnDownloadIcon), NextUi.ctaText(this))
        iv(R.id.pickThumbPlaceholder).background =
            NextUi.rect(this, NextUi.raised(this), 18f)
        NextUi.tint(iv(R.id.pickThumbPlaceholder), NextUi.muted(this))
        tv(R.id.pickPlatformBadge).background =
            NextUi.rect(this, NextUi.blend(NextUi.surface(this), accent, 0.22f), 12f)
        tv(R.id.pickPlatformBadge).setTextColor(NextUi.accentText(this))
        NextUi.tint(iv(R.id.pickBack), NextUi.text(this))

        ll(R.id.pickHeroCard).background =
            NextUi.rect(this, NextUi.surface(this), 22f, NextUi.stroke(this), 1f)
        ll(R.id.pickRefineRow).background =
            NextUi.rect(this, NextUi.surface(this), 18f, NextUi.stroke(this), 1f)
        ll(R.id.pickTabsBar).background =
            NextUi.rect(this, NextUi.input(this), 22f, NextUi.stroke(this), 1f)
        ll(R.id.pickMp3Row).background =
            NextUi.rect(this, NextUi.surface(this), 18f, NextUi.stroke(this), 1f)
        findViewById<EditText>(R.id.pickClipStart).background =
            NextUi.rect(this, NextUi.input(this), 14f, NextUi.stroke(this), 1f)
        findViewById<EditText>(R.id.pickClipEnd).background =
            NextUi.rect(this, NextUi.input(this), 14f, NextUi.stroke(this), 1f)
        findViewById<ProgressBar>(R.id.pickRefineSpinner).indeterminateTintList =
            ColorStateList.valueOf(accent)

        ll(R.id.pickBtnDownload).background =
            NextUi.ripple(this, NextUi.grad(this, NextUi.ctaColors(this), 26f), 26f, accent)
        ll(R.id.pickBtnDownload).isEnabled = true
    }

    private fun renderMediaTexts() {
        if (!::adapter.isInitialized) return
        val platform = FastMetaProbe.detectPlatform(mediaRequest.url)
        tv(R.id.pickMediaTitle).text = info.title.ifBlank { mediaRequest.url }
        tv(R.id.pickMediaMeta).text = buildString {
            append(info.uploader.ifEmpty { platform.displayName })
            if (info.durationSec > 0) append("  ·  ").append(fmtDur(info.durationSec))
            if (info.isCollection && info.collectionCount > 0) append("  ·  ${info.collectionCount}+")
        }
        tv(R.id.pickPlatformBadge).text = platform.displayName
    }

    private fun loadThumb(thumbUrl: String) {
        iv(R.id.pickThumbPlaceholder).visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val bmp = Thumbs.load(thumbUrl, 640)
                if (bmp != null && !isFinishing && !isDestroyed) {
                    iv(R.id.pickThumb).setImageDrawable(Thumbs.rounded(this@NextPickActivity, bmp, 18f))
                    iv(R.id.pickThumb).visibility = View.VISIBLE
                    iv(R.id.pickThumbPlaceholder).visibility = View.GONE
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Thumbnail is decorative; never fail the picker because of an image.
            }
        }
    }

    private fun audioRows(source: List<FormatRow>): List<FormatRow> =
        com.mediahub.grabber.AudioOptions.rows(source)

    private fun startRefine() {
        if (refined || !mediaRequest.url.startsWith("http") || FastMetaProbe.isDirectStream(mediaRequest.url)) {
            ll(R.id.pickRefineRow).visibility = View.GONE
            return
        }
        vw(R.id.pickRefineSpinner).visibility = View.VISIBLE
        tv(R.id.pickRefineCancel).visibility = View.VISIBLE
        tv(R.id.pickRefineLabel).setOnClickListener(null)
        refine()
    }

    private fun refine() {
        val url = mediaRequest.url
        val collection = mediaRequest.collectionMode
        metadataRequest = MetadataRequest()
        val started = System.currentTimeMillis()
        refineJob = lifecycleScope.launch {
            val ticker = launch(Dispatchers.Main) {
                while (true) {
                    val s = (System.currentTimeMillis() - started) / 1000
                    tv(R.id.pickRefineLabel).text = getString(R.string.exact_loading) + " · ${s}s"
                    delay(250)
                }
            }
            val result = withContext(Dispatchers.IO) {
                runCatching { Ytdlp.inspect(applicationContext, url, collection, request = metadataRequest) }
            }
            ticker.cancel()
            if (!::adapter.isInitialized || isFinishing || isDestroyed) return@launch
            result.onSuccess { full ->
                if (full.hasFormats) {
                    applyRefined(full)
                } else {
                    tv(R.id.pickRefineLabel).setText(R.string.next_pick_presets_note)
                    vw(R.id.pickRefineSpinner).visibility = View.INVISIBLE
                    tv(R.id.pickRefineCancel).visibility = View.GONE
                }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                runCatching { InfoCache.setFailed(url) }
                vw(R.id.pickRefineSpinner).visibility = View.INVISIBLE
                tv(R.id.pickRefineCancel).visibility = View.GONE
                tv(R.id.pickRefineLabel).text =
                    Failures.headline(e) + getString(R.string.next_tap_retry_suffix)
                tv(R.id.pickRefineLabel).setOnClickListener {
                    vw(R.id.pickRefineSpinner).visibility = View.VISIBLE
                    tv(R.id.pickRefineCancel).visibility = View.VISIBLE
                    tv(R.id.pickRefineLabel).setOnClickListener(null)
                    refine()
                }
            }
        }
    }

    private fun applyRefined(full: MediaInfo) {
        info = full
        refined = true
        ll(R.id.pickRefineRow).visibility = View.GONE
        renderMediaTexts()
        if (full.thumbnail != null) loadThumb(full.thumbnail)
        switchTab(if (full.images.isNotEmpty() && full.videos.isEmpty() && full.audios.isEmpty()) Kind.IMAGE else tab)
        if (tab == Kind.IMAGE && info.images.isEmpty()) fetchPhotoRows()
        updateDownloadLabel()
    }

    private fun stopRefine() {
        metadataRequest.cancel()
        refineJob?.cancel()
        ll(R.id.pickRefineRow).visibility = View.GONE
    }

    private fun switchTab(kind: Kind) {
        if (!::adapter.isInitialized) return
        val preserve = tab == kind
        tab = kind
        applyTabPalette()
        ll(R.id.pickMp3Row).visibility = if (kind == Kind.AUDIO) View.VISIBLE else View.GONE
        tv(R.id.pickClipToggle).visibility = if (kind == Kind.IMAGE) View.GONE else View.VISIBLE
        if (kind == Kind.IMAGE) vw(R.id.pickClipInputs).visibility = View.GONE
        val rows = when (kind) {
            Kind.VIDEO -> info.videos
            Kind.AUDIO -> audioRows(info.audios)
            Kind.IMAGE -> info.images
        }
        adapter.submit(rows, preserveSelection = preserve)
        tv(R.id.pickEmpty).setOnClickListener(null)
        tv(R.id.pickEmpty).text = when {
            kind == Kind.IMAGE -> getString(R.string.next_pick_photos_checking)
            else -> getString(R.string.next_pick_no_formats)
        }
        updateEmptyVisibility(adapter.itemCount == 0)
        updateDownloadLabel()
        if (kind == Kind.IMAGE && info.images.isEmpty()) fetchPhotoRows()
    }

    private fun updateEmptyVisibility(show: Boolean) {
        tv(R.id.pickEmpty).visibility = if (show) View.VISIBLE else View.GONE
        vw(R.id.pickRecycler).visibility = if (show) View.GONE else View.VISIBLE
    }

    private fun applyTabPalette() {
        val accent = AppColors.currentAccent()
        listOf(
            tv(R.id.pickTabVideo) to Kind.VIDEO,
            tv(R.id.pickTabAudio) to Kind.AUDIO,
            tv(R.id.pickTabPhoto) to Kind.IMAGE
        ).forEach { (view, value) ->
            val selected = tab == value
            view.background = if (selected) {
                NextUi.grad(this, NextUi.ctaColors(this), 18f)
            } else {
                NextUi.rect(this, Color.TRANSPARENT, 18f)
            }
            view.setTextColor(if (selected) NextUi.ctaText(this) else NextUi.muted(this))
            view.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
        findViewById<ProgressBar>(R.id.pickRefineSpinner).indeterminateTintList =
            ColorStateList.valueOf(accent)
    }

    private fun fetchPhotoRows() {
        if (photoFetchStarted || mediaRequest.url.isBlank()) return
        photoFetchStarted = true
        tv(R.id.pickEmpty).text = getString(R.string.next_pick_photos_finding)
        updateEmptyVisibility(true)
        photoJob = lifecycleScope.launch {
            val post = withContext(Dispatchers.IO) {
                runCatching {
                    com.mediahub.grabber.engine.PhotoPosts.extract(
                        mediaRequest.url,
                        timeoutMs = 8_000,
                        cancelled = { photoJob?.isActive != true }
                    )
                }.getOrNull()
            }
            if (isFinishing || isDestroyed) return@launch
            if (post?.photos?.isNotEmpty() == true) {
                val current = info
                val thumbnail = current.thumbnail ?: post.photos.first().url
                info = MediaInfo.quick(
                    title = current.title.ifBlank { post.title },
                    uploader = current.uploader,
                    thumbnail = thumbnail,
                    videos = current.videos,
                    audios = current.audios,
                    images = post.rows()
                )
                if (tab == Kind.IMAGE) {
                    adapter.submit(info.images, preserveSelection = false)
                    updateEmptyVisibility(adapter.itemCount == 0)
                    if (current.thumbnail.isNullOrBlank()) loadThumb(thumbnail)
                    updateDownloadLabel()
                }
            } else if (tab == Kind.IMAGE) {
                photoFetchStarted = false
                tv(R.id.pickEmpty).setText(R.string.next_pick_photos_none)
                updateEmptyVisibility(true)
                tv(R.id.pickEmpty).setOnClickListener {
                    tv(R.id.pickEmpty).setOnClickListener(null)
                    photoFetchStarted = false
                    tv(R.id.pickEmpty).setText(R.string.next_pick_photos_finding)
                    fetchPhotoRows()
                }
                updateDownloadLabel()
            }
        }
    }

    private fun toggleMp3() {
        toMp3 = !toMp3
        renderMp3()
        updateDownloadLabel()
    }

    private fun renderMp3() {
        val accent = AppColors.currentAccent()
        val sw = findViewById<SwitchMaterial>(R.id.pickMp3Switch)
        sw.isChecked = toMp3
        sw.thumbTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(Color.WHITE, NextUi.muted(this))
        )
        sw.trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(accent, NextUi.stroke(this))
        )
        tv(R.id.pickMp3Label).setText(if (toMp3) R.string.next_convert_mp3 else R.string.next_keep_audio)
    }

    private fun toggleClipInputs() {
        val box = vw(R.id.pickClipInputs)
        box.visibility = if (box.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun updateDownloadLabel() {
        if (!::adapter.isInitialized) return
        val row = adapter.selectedRow()
        val what = when {
            row != null -> row.label + if (tab == Kind.AUDIO && (row.audioFormat == "mp3" || toMp3)) "  ·  MP3" else ""
            tab == Kind.VIDEO -> getString(R.string.next_pick_best_video)
            else -> getString(R.string.next_pick_best_audio) + if (toMp3) "  ·  MP3" else ""
        }
        val canDownload = tab != Kind.IMAGE || row != null
        val btn = ll(R.id.pickBtnDownload)
        btn.isEnabled = canDownload
        btn.alpha = if (canDownload) 1f else 0.5f
        tv(R.id.pickDownloadLabel).text = if (tab == Kind.IMAGE && row == null) {
            getString(R.string.photos_empty)
        } else {
            "${getString(R.string.next_download_action)}  ·  $what"
        }
    }

    private fun download() {
        val row = adapter.selectedRow()
        if (tab == Kind.IMAGE && row == null) return
        stopRefine()
        probeJob?.cancel()
        val url = mediaRequest.url
        val playlist = mediaRequest.collectionMode && tab == Kind.VIDEO && row == null
        val label = row?.label ?: if (tab == Kind.VIDEO) getString(R.string.next_pick_best_video) else getString(R.string.next_pick_best_audio)
        val audioFmt = if (tab == Kind.AUDIO && (toMp3 || row?.audioFormat == "mp3")) "mp3" else null
        val usePreset = row != null && (row.isPreset || !refined)
        val clip = if (tab == Kind.IMAGE) "" else buildClipRange()
        val chosenTab = tab
        val titleTxt = info.title
        val uploaderTxt = info.uploader
        val btn = ll(R.id.pickBtnDownload)
        btn.isEnabled = false
        btn.alpha = 0.7f

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    Enqueuer.enqueue(
                        ctx = applicationContext,
                        url = url,
                        title = titleTxt,
                        uploader = uploaderTxt,
                        kind = chosenTab,
                        row = row,
                        label = label,
                        audioFormat = audioFmt,
                        playlist = playlist,
                        preset = usePreset,
                        clipRange = clip
                    )
                }
            }
            if (isFinishing || isDestroyed) return@launch
            btn.isEnabled = true
            btn.alpha = 1f
            val job = result.getOrNull()
            if (job != null) {
                runCatching {
                    Toast.makeText(this@NextPickActivity, getString(R.string.next_download_queued, job.qualityLabel), Toast.LENGTH_SHORT).show()
                    startActivity(
                        Intent(this@NextPickActivity, NextDesignActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            .putExtra(NextDesignActivity.EXTRA_OPEN_DOWNLOADS, true)
                    )
                    finish()
                }
            } else {
                Toast.makeText(this@NextPickActivity, getString(R.string.status_error), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun buildClipRange(): String {
        val s = findViewById<EditText>(R.id.pickClipStart).text?.toString()?.trim().orEmpty()
        val e = findViewById<EditText>(R.id.pickClipEnd).text?.toString()?.trim().orEmpty()
        if (s.isEmpty() && e.isEmpty()) return ""
        return "${s.ifEmpty { "0:00" }}-${e.ifEmpty { "inf" }}"
    }

    private fun fmtDur(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val r = s % 60
        return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, r)
        else String.format(java.util.Locale.US, "%d:%02d", m, r)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::mediaRequest.isInitialized) MediaRequestTransfer.save(outState, mediaRequest)
        outState.putString(STATE_TAB, tab.name)
        if (::adapter.isInitialized) {
            adapter.selectedRow()?.let { selected ->
                outState.putString(STATE_SELECTED_KIND, selected.kind.name)
                outState.putString(STATE_SELECTED_FORMAT_ID, selected.formatId)
                outState.putString(STATE_SELECTED_LABEL, selected.label)
            }
        }
        outState.putBoolean(STATE_TO_MP3, toMp3)
        outState.putBoolean(STATE_CLIP_OPEN, vw(R.id.pickClipInputs).visibility == View.VISIBLE)
        outState.putString(STATE_CLIP_START, findViewById<EditText>(R.id.pickClipStart).text?.toString())
        outState.putString(STATE_CLIP_END, findViewById<EditText>(R.id.pickClipEnd).text?.toString())
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        metadataRequest.cancel()
        photoJob?.cancel()
        accentListener?.let { AppColors.unregister(it) }
        accentListener = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ adapter

    private inner class QualityListAdapter(val onSelect: () -> Unit) :
        RecyclerView.Adapter<QualityListAdapter.VH>() {

        private var rows: List<FormatRow> = emptyList()
        var selected: Int = 0
            private set

        fun submit(list: List<FormatRow>, preserveSelection: Boolean = true) {
            val prev = if (preserveSelection) selectedRow() else null
            rows = list
            val matchById = if (prev != null) list.indexOfFirst { it.kind == prev.kind && it.formatId == prev.formatId } else -1
            val matchByLabel = if (prev != null) list.indexOfFirst { it.kind == prev.kind && it.label == prev.label } else -1
            selected = when {
                matchById >= 0 -> matchById
                matchByLabel >= 0 -> matchByLabel
                list.isEmpty() -> 0
                else -> selected.coerceIn(0, list.lastIndex)
            }
            notifyDataSetChanged()
        }

        fun selectedRow(): FormatRow? = rows.getOrNull(selected)

        fun selectByIdentity(kind: Kind, formatId: String, label: String) {
            val exact = rows.indexOfFirst { it.kind == kind && it.formatId == formatId }
            val pos = if (exact >= 0) exact else rows.indexOfFirst { it.kind == kind && it.label == label }
            if (pos >= 0) {
                val old = selected
                selected = pos
                notifyItemChanged(old)
                notifyItemChanged(pos)
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_next_quality, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = rows.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val row = rows[position]
            holder.bind(row, position == selected) {
                val old = selected
                selected = position
                notifyItemChanged(old)
                notifyItemChanged(selected)
                onSelect()
            }
        }

        inner class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val card: LinearLayout = itemView.findViewById(R.id.qCard)
            private val label: TextView = itemView.findViewById(R.id.qLabel)
            private val sub: TextView = itemView.findViewById(R.id.qSub)
            private val size: TextView = itemView.findViewById(R.id.qSize)
            private val tag: TextView = itemView.findViewById(R.id.qTag)
            private val radio: ImageView = itemView.findViewById(R.id.qRadio)

            fun bind(row: FormatRow, isSelected: Boolean, onTap: () -> Unit) {
                val ctx = itemView.context
                val accent = AppColors.currentAccent()
                label.text = row.label
                label.setTextColor(if (isSelected) NextUi.accentText(ctx) else NextUi.text(ctx))
                sub.text = row.sub
                sub.visibility = if (row.sub.isBlank()) View.GONE else View.VISIBLE
                size.text = if (row.size > 0) (if (row.estimated) "≈" else "") + human(row.size)
                    else ctx.getString(R.string.next_size_unknown)
                tag.text = when (row.kind) {
                    Kind.IMAGE -> ctx.getString(R.string.photos_tab)
                    Kind.AUDIO -> if (row.audioFormat == "mp3") "MP3" else ctx.getString(R.string.gallery_audio)
                    Kind.VIDEO -> if (row.progressive) ctx.getString(R.string.next_q_video_audio) else ctx.getString(R.string.next_q_video_only)
                }
                tag.background = NextUi.rect(ctx, NextUi.blend(NextUi.raised(ctx), accent, if (isSelected) 0.28f else 0.1f), 8f)
                tag.setTextColor(NextUi.accentText(ctx))

                if (isSelected) {
                    radio.setImageResource(R.drawable.ic_radio_on)
                    NextUi.tint(radio, accent)
                } else {
                    radio.setImageResource(R.drawable.ic_radio_off)
                    NextUi.tint(radio, NextUi.muted(ctx))
                }
                val fill = if (isSelected) NextUi.blend(NextUi.surface(ctx), accent, 0.18f) else NextUi.surface(ctx)
                card.background = NextUi.rect(ctx, fill, 18f, if (isSelected) accent else NextUi.stroke(ctx), if (isSelected) 1.8f else 1f)
                card.setOnClickListener { onTap() }
                itemView.setOnClickListener { onTap() }
            }
        }
    }
}
