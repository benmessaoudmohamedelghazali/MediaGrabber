package com.mediahub.grabber

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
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

    private lateinit var b: ActivityPickBinding
    private lateinit var adapter: QualityAdapter
    private var tab: Kind = Kind.VIDEO
    private lateinit var info: MediaInfo
    private var refineJob: Job? = null
    private var refined = false
    private var probeJob: Job? = null
    private var toMp3 = false
    private var metadataRequest = MetadataRequest()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPickBinding.inflate(layoutInflater)
        setContentView(b.root)

        LiquidGlass.enableEdgeToEdge(this, b.rootContainer)
        LiquidGlass.attachPressSpring(b.back, b.tabVideo, b.tabAudio, b.tabPhoto, b.mp3Row, b.btnDownload, b.refineCancel)
        // No RenderEffect here: `thumbBox` holds the poster preview and `tabs` holds
        // the Video/Audio/Photos labels, so blurring either would smear content the
        // user needs to read. Glass depth comes from the aurora backdrop instead.

        val media = Selection.media
        val url = Selection.url
        if (media == null || url.isEmpty()) { finish(); return }
        info = media
        refined = Selection.refined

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
        switchTab(restoredTab ?: if (info.images.isNotEmpty() && info.videos.isEmpty()) Kind.IMAGE else if (info.videos.isNotEmpty()) Kind.VIDEO else Kind.AUDIO)
        b.refineCancel.setOnClickListener { stopRefine() }
        startRefine()
    }

    private fun loadThumb(thumbUrl: String) {
        b.thumbPlaceholder.visibility = View.VISIBLE
        lifecycleScope.launch {
            val bmp = Selection.thumbJob?.let { runCatching { it.await() }.getOrNull() }
                ?: withContext(Dispatchers.IO) { Thumbs.load(thumbUrl, 640) }
            if (bmp != null) {
                b.thumb.setImageDrawable(Thumbs.rounded(this@PickActivity, bmp, 22f))
                b.thumb.visibility = View.VISIBLE
                b.thumbPlaceholder.visibility = View.GONE
            }
        }
    }

    private fun startRefine() {
        if (refined || Selection.refined || !Selection.url.startsWith("http") || FastMetaProbe.isDirectStream(Selection.url)) {
            b.refineRow.visibility = View.GONE
            return
        }
        b.refineSpinner.visibility = View.VISIBLE
        b.refineCancel.visibility = View.VISIBLE
        refine()
    }

    private fun refine() {
        val url = Selection.url
        val collection = Selection.collectionMode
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
        Selection.media = full
        refined = true
        Selection.refined = true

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
        listOf(b.tabVideo to Kind.VIDEO, b.tabAudio to Kind.AUDIO, b.tabPhoto to Kind.IMAGE).forEach { (view, value) ->
            val selected = kind == value
            view.setTextColor(getColor(if (selected) R.color.text else R.color.muted))
            view.setBackgroundResource(if (selected) R.drawable.bg_pill_active else R.drawable.bg_pill)
            view.isSelected = selected
            ViewCompat.setStateDescription(
                view,
                getString(if (selected) R.string.state_selected else R.string.state_not_selected)
            )
        }
        b.mp3Row.visibility = if (kind == Kind.AUDIO) View.VISIBLE else View.GONE
        b.clipToggle.visibility = if (kind == Kind.IMAGE) View.GONE else View.VISIBLE
        if (kind == Kind.IMAGE) b.clipInputs.visibility = View.GONE
        val rows = when (kind) {
            Kind.VIDEO -> info.videos
            Kind.AUDIO -> AudioOptions.rows(info.audios)
            Kind.IMAGE -> info.images
        }
        adapter.submit(rows, preserveSelection = preserve)
        b.empty.text = if (kind == Kind.IMAGE) getString(R.string.photos_unavailable) else "This link returned no format list. Download will use best quality automatically."
        b.empty.visibility = if (adapter.itemCount == 0) View.VISIBLE else View.GONE
        b.recycler.visibility = if (adapter.itemCount == 0) View.GONE else View.VISIBLE
        updateDownloadLabel()
    }

    private fun toggleMp3() {
        toMp3 = !toMp3
        renderMp3()
        updateDownloadLabel()
    }

    private fun renderMp3() {
        b.mp3Switch.setImageResource(if (toMp3) R.drawable.ic_radio_on else R.drawable.ic_radio_off)
        b.mp3Label.text = getString(if (toMp3) R.string.pick_convert_mp3 else R.string.pick_keep_original_audio)
        b.mp3Row.isSelected = toMp3
        ViewCompat.setStateDescription(
            b.mp3Row,
            getString(if (toMp3) R.string.state_selected else R.string.state_not_selected)
        )
    }

    private fun updateDownloadLabel() {
        val row = adapter.selectedRow()
        val what = when {
            row != null -> row.label + if (tab == Kind.AUDIO && (row.audioFormat == "mp3" || toMp3)) "  ·  MP3" else ""
            tab == Kind.VIDEO -> getString(R.string.quality_best_available)
            else -> getString(R.string.quality_best_audio) + if (toMp3) "  ·  MP3" else ""
        }
        b.btnDownload.isEnabled = tab != Kind.IMAGE || row != null
        b.btnDownload.text = if (tab == Kind.IMAGE && row == null) getString(R.string.photos_empty)
        else getString(R.string.action_download_fmt, what)
    }

    private fun download() {
        stopRefine()
        probeJob?.cancel()
        val row = adapter.selectedRow()
        val url = Selection.url
        if (tab == Kind.IMAGE && row == null) return
        val playlist = Selection.collectionMode && tab == Kind.VIDEO && row == null
        val enqueueResult = Enqueuer.enqueue(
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
        val job = enqueueResult.job
        Toast.makeText(
            this,
            if (enqueueResult.serviceStart == ServiceStartResult.Started) "Queued · ${job.qualityLabel}"
            else getString(R.string.queued_waiting_service),
            Toast.LENGTH_SHORT
        ).show()
        Selection.clear()
        startActivity(
            android.content.Intent(this, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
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
        outState.putString("tab", tab.name)
        outState.putBoolean("toMp3", toMp3)
        outState.putBoolean("clipOpen", b.clipInputs.visibility == View.VISIBLE)
    }

    override fun onDestroy() {
        metadataRequest.cancel()
        super.onDestroy()
    }

    @Deprecated("kept for API < 33 compatibility")
    override fun onBackPressed() {
        Selection.clear()
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }
}
