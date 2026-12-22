package com.mediahub.grabber

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.mediahub.grabber.databinding.ActivityPickBinding
import com.mediahub.grabber.engine.FastMetaProbe
import com.mediahub.grabber.ui.LiquidGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Liquid Glass Quality Picker:
 * - Instant platform badge + oEmbed/OpenGraph preview in <300 ms
 * - Progressive background refinement via yt-dlp without blocking downloads
 * - Spring-animated glass cards and floating mint-cyan CTA
 */
class PickActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_TAB = "com.mediahub.grabber.extra.INITIAL_TAB"
        private const val STATE_SELECTED_KIND = "picker.selected_kind"
        private const val STATE_SELECTED_FORMAT_ID = "picker.selected_format_id"
        private const val STATE_SELECTED_LABEL = "picker.selected_label"
    }

    private lateinit var b: ActivityPickBinding
    private lateinit var adapter: QualityAdapter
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
    private var toMp3 = false
    private var metadataRequest = MetadataRequest()
    private var photoJob: Job? = null
    private var photoFetchStarted = false
    private var accentListener: ((Int, Int) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPickBinding.inflate(layoutInflater)
        setContentView(b.root)

        LiquidGlass.enableEdgeToEdge(this, b.rootContainer)
        accentListener = AppColors.register { accent, accent2 ->
            PaletteStyler.apply(b.root, this@PickActivity, accent, accent2)
            applyTabPalette()
        }
        LiquidGlass.attachPressSpring(b.back, b.tabVideo, b.tabAudio, b.tabPhoto, b.mp3Row, b.btnDownload, b.refineCancel)
        // No RenderEffect here: `thumbBox` holds the poster preview and `tabs` holds
        // the Video/Audio/Photos labels, so blurring either would smear content the
        // user needs to read. Glass depth comes from the aurora backdrop instead.

        mediaRequest = MediaRequestTransfer.read(savedInstanceState)
            ?: MediaRequestTransfer.read(intent)
            ?: run { finish(); return }
        val url = mediaRequest.url

        val platform = FastMetaProbe.detectPlatform(url)
        b.platformBadge.text = platform.displayName
        b.platformBadge.setTextColor(getColor(R.color.accent))

        b.back.setOnClickListener { finish() }
        b.title.text = info.title
        b.meta.text = buildString {
            append(info.uploader.ifEmpty { platform.displayName })
            if (info.durationSec > 0) append("  ·  ").append(fmtDur(info.durationSec))
            if (info.isCollection) append("  ·  collection of ").append(info.collectionCount).append("+")
        }

        adapter = QualityAdapter { updateDownloadLabel() }
        b.recycler.layoutManager = LinearLayoutManager(this)
        b.recycler.adapter = adapter

        val thumb = info.thumbnail
        if (thumb != null) {
            loadThumb(thumb)
        } else {
            b.thumbPlaceholder.visibility = View.VISIBLE
        }

        // Fast oEmbed/OpenGraph probe in parallel so non-YouTube links get real
        // titles & thumbnails in ~250 ms while yt-dlp extracts full formats.
        if (Ytdlp.youtubeId(url) == null && !refined) {
            probeJob = lifecycleScope.launch {
                val probe = FastMetaProbe.probe(url)
                if (probe != null && !refined) {
                    val newTitle = probe.title ?: info.title
                    val newUploader = probe.author ?: info.uploader
                    val newThumb = info.thumbnail ?: probe.thumbnail
                    probe.title?.let { b.title.text = it }
                    probe.author?.let { b.meta.text = "$it  ·  ${platform.displayName}" }
                    info = MediaInfo.quick(newTitle, newUploader, newThumb, info.videos, info.audios, info.images)
                    if (info.thumbnail == null && probe.thumbnail != null) {
                        loadThumb(probe.thumbnail)
                    }
                }
            }
        }

        b.tabVideo.setOnClickListener { switchTab(Kind.VIDEO) }
        b.tabAudio.setOnClickListener { switchTab(Kind.AUDIO) }
        b.tabPhoto.setOnClickListener { switchTab(Kind.IMAGE) }
        b.btnDownload.setOnClickListener { download() }
        b.mp3Row.setOnClickListener { toggleMp3() }
        b.clipToggle.setOnClickListener {
            val open = b.clipInputs.visibility != View.VISIBLE
            b.clipInputs.visibility = if (open) View.VISIBLE else View.GONE
        }

        toMp3 = savedInstanceState?.getBoolean("toMp3") ?: Prefs.mp3Default(this)
        val restoredTab = savedInstanceState?.getString("tab")?.let { runCatching { Kind.valueOf(it) }.getOrNull() }
        if (savedInstanceState?.getBoolean("clipOpen") == true) {
            b.clipInputs.visibility = View.VISIBLE
        }
        renderMp3()
        val requestedTab = intent.getStringExtra(EXTRA_INITIAL_TAB)
            ?.let { name -> runCatching { Kind.valueOf(name) }.getOrNull() }
        switchTab(restoredTab ?: requestedTab ?: if (info.images.isNotEmpty() && info.videos.isEmpty()) Kind.IMAGE else if (info.videos.isNotEmpty()) Kind.VIDEO else Kind.AUDIO)
        val savedKind = savedInstanceState?.getString(STATE_SELECTED_KIND)
            ?.let { runCatching { Kind.valueOf(it) }.getOrNull() }
        val savedFormatId = savedInstanceState?.getString(STATE_SELECTED_FORMAT_ID)
        val savedLabel = savedInstanceState?.getString(STATE_SELECTED_LABEL)
        if (savedKind != null && savedFormatId != null && savedLabel != null) {
            adapter.selectByIdentity(savedKind, savedFormatId, savedLabel)
            updateDownloadLabel()
        }
        b.refineCancel.setOnClickListener { stopRefine() }
        startRefine()
    }

    private fun loadThumb(thumbUrl: String) {
        b.thumbPlaceholder.visibility = View.VISIBLE
        lifecycleScope.launch {
            val bmp = Thumbs.load(thumbUrl, 640)
            if (bmp != null) {
                b.thumb.setImageDrawable(Thumbs.rounded(this@PickActivity, bmp, 22f))
                b.thumb.visibility = View.VISIBLE
                b.thumbPlaceholder.visibility = View.GONE
            }
        }
    }

    private fun startRefine() {
        if (refined || !mediaRequest.url.startsWith("http") || FastMetaProbe.isDirectStream(mediaRequest.url)) {
            b.refineRow.visibility = View.GONE
            return
        }
        b.refineSpinner.visibility = View.VISIBLE
        b.refineCancel.visibility = View.VISIBLE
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
                    b.refineLabel.text = getString(R.string.exact_loading) + " · ${s}s"
                    delay(250)
                }
            }
            val result = withContext(Dispatchers.IO) {
                runCatching { Ytdlp.inspect(applicationContext, url, collection, request = metadataRequest) }
            }
            ticker.cancel()
            result.onSuccess { full ->
                if (full.hasFormats) {
                    applyRefined(full)
                } else {
                    b.refineLabel.text = "Using preset qualities — this link gave no list"
                    b.refineSpinner.visibility = View.INVISIBLE
                    b.refineCancel.visibility = View.GONE
                }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                InfoCache.setFailed(url)
                b.refineSpinner.visibility = View.INVISIBLE
                b.refineCancel.visibility = View.GONE
                b.refineLabel.text = Failures.headline(e) + " — tap to retry; presets still work"
                b.refineRow.setOnClickListener {
                    b.refineRow.setOnClickListener(null)
                    b.refineSpinner.visibility = View.VISIBLE
                    b.refineCancel.visibility = View.VISIBLE
                    refine()
                }
            }
        }
    }

    private fun applyRefined(full: MediaInfo) {
        info = full
        refined = true

        b.title.text = full.title.ifEmpty { b.title.text }
        b.meta.text = buildString {
            append(full.uploader.ifEmpty { "unknown" })
            if (full.durationSec > 0) append("  ·  ").append(fmtDur(full.durationSec))
            if (full.isCollection) append("  ·  collection of ").append(full.collectionCount).append("+")
        }
        b.refineRow.visibility = View.GONE
        switchTab(if (full.images.isNotEmpty() && full.videos.isEmpty() && full.audios.isEmpty()) Kind.IMAGE else tab)
        updateDownloadLabel()
    }

    private fun stopRefine() {
        metadataRequest.cancel()
        refineJob?.cancel()
        b.refineRow.visibility = View.GONE
        b.refineLabel.text = "Using preset qualities"
        b.refineSpinner.visibility = View.INVISIBLE
    }

    private fun switchTab(kind: Kind) {
        val preserve = tab == kind
        tab = kind
        applyTabPalette()
        b.mp3Row.visibility = if (kind == Kind.AUDIO) View.VISIBLE else View.GONE
        b.clipToggle.visibility = if (kind == Kind.IMAGE) View.GONE else View.VISIBLE
        if (kind == Kind.IMAGE) b.clipInputs.visibility = View.GONE
        val rows = when (kind) {
            Kind.VIDEO -> info.videos
            Kind.AUDIO -> AudioOptions.rows(info.audios)
            Kind.IMAGE -> info.images
        }
        adapter.submit(rows, preserveSelection = preserve)
        b.empty.setOnClickListener(null)
        b.empty.text = if (kind == Kind.IMAGE) "Checking for public photos…" else "This link returned no format list. Download will use best quality automatically."
        b.empty.visibility = if (adapter.itemCount == 0) View.VISIBLE else View.GONE
        b.recycler.visibility = if (adapter.itemCount == 0) View.GONE else View.VISIBLE
        updateDownloadLabel()
        if (kind == Kind.IMAGE && info.images.isEmpty()) fetchPhotoRows()
    }

    private fun applyTabPalette() {
        if (!::b.isInitialized) return
        val selectedBackground = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            setColor(AppColors.currentAccent())
            cornerRadius = resources.getDimension(R.dimen.r_pill)
        }
        listOf(b.tabVideo to Kind.VIDEO, b.tabAudio to Kind.AUDIO, b.tabPhoto to Kind.IMAGE).forEach { (view, value) ->
            val selected = tab == value
            view.background = if (selected) selectedBackground else getDrawable(R.drawable.bg_pill)
            view.setTextColor(getColor(if (selected) R.color.cta_text else R.color.muted))
            view.isSelected = selected
        }
    }

    /**
     * Photo discovery is independent from video/audio format refinement. It runs when
     * Photos is opened, so an Instagram video quality request cannot block image posts.
     */
    private fun fetchPhotoRows() {
        if (photoFetchStarted || mediaRequest.url.isBlank()) return
        photoFetchStarted = true
        b.empty.text = "Finding public photos in this post…"
        b.empty.visibility = View.VISIBLE
        b.recycler.visibility = View.GONE
        photoJob = lifecycleScope.launch {
            val post = withContext(Dispatchers.IO) {
                com.mediahub.grabber.engine.PhotoPosts.extract(
                    mediaRequest.url,
                    timeoutMs = 8_000,
                    cancelled = { photoJob?.isActive != true }
                )
            }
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
                adapter.submit(info.images, preserveSelection = false)
                b.empty.visibility = if (adapter.itemCount == 0) View.VISIBLE else View.GONE
                b.recycler.visibility = if (adapter.itemCount == 0) View.GONE else View.VISIBLE
                if (current.thumbnail.isNullOrBlank()) loadThumb(thumbnail)
                updateDownloadLabel()
            } else {
                b.empty.text = "No public photos were found. This post may require login or use an unsupported layout. Tap to try again."
                b.empty.visibility = View.VISIBLE
                b.recycler.visibility = View.GONE
                b.empty.isClickable = true
                b.empty.setOnClickListener {
                    photoFetchStarted = false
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
        b.mp3Switch.setImageResource(if (toMp3) R.drawable.ic_radio_on else R.drawable.ic_radio_off)
        b.mp3Label.text = if (toMp3) "Convert to MP3" else "Keep original audio format"
    }

    private fun updateDownloadLabel() {
        val row = adapter.selectedRow()
        val what = when {
            row != null -> row.label + if (tab == Kind.AUDIO && (row.audioFormat == "mp3" || toMp3)) "  ·  MP3" else ""
            tab == Kind.VIDEO -> "best quality"
            else -> "best audio" + if (toMp3) "  ·  MP3" else ""
        }
        b.btnDownload.isEnabled = tab != Kind.IMAGE || row != null
        b.btnDownload.text = if (tab == Kind.IMAGE && row == null) getString(R.string.photos_empty) else "Download  $what"
    }

    private fun download() {
        stopRefine()
        probeJob?.cancel()
        val row = adapter.selectedRow()
        val url = mediaRequest.url
        if (tab == Kind.IMAGE && row == null) return
        val playlist = mediaRequest.collectionMode && tab == Kind.VIDEO && row == null
        val job = Enqueuer.enqueue(
            ctx = this,
            url = url,
            title = info.title,
            uploader = info.uploader,
            kind = tab,
            row = row,
            label = row?.label ?: if (tab == Kind.VIDEO) "best available" else "best audio",
            audioFormat = if (tab == Kind.AUDIO && (toMp3 || row?.audioFormat == "mp3")) "mp3" else null,
            playlist = playlist,
            preset = row != null && (row.isPreset || !refined),
            clipRange = if (tab == Kind.IMAGE) "" else buildClipRange()
        )
        Toast.makeText(this, "Queued · ${job.qualityLabel}", Toast.LENGTH_SHORT).show()
        startActivity(
            android.content.Intent(this, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_DOWNLOADS, true)
        )
        finish()
    }

    private fun buildClipRange(): String {
        val s = b.clipStart.text?.toString()?.trim().orEmpty()
        val e = b.clipEnd.text?.toString()?.trim().orEmpty()
        if (s.isEmpty() && e.isEmpty()) return ""
        return "${s.ifEmpty { "0:00" }}-${e.ifEmpty { "inf" }}"
    }

    private fun fmtDur(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val r = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        MediaRequestTransfer.save(outState, mediaRequest)
        outState.putString("tab", tab.name)
        adapter.selectedRow()?.let { selected ->
            outState.putString(STATE_SELECTED_KIND, selected.kind.name)
            outState.putString(STATE_SELECTED_FORMAT_ID, selected.formatId)
            outState.putString(STATE_SELECTED_LABEL, selected.label)
        }
        outState.putBoolean("toMp3", toMp3)
        outState.putBoolean("clipOpen", b.clipInputs.visibility == View.VISIBLE)
    }

    override fun onDestroy() {
        metadataRequest.cancel()
        photoJob?.cancel()
        accentListener?.let { AppColors.unregister(it) }
        accentListener = null
        super.onDestroy()
    }

}
