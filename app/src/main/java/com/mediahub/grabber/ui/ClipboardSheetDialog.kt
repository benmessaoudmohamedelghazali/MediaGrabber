package com.mediahub.grabber.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.mediahub.grabber.AudioOptions
import com.mediahub.grabber.Enqueuer
import com.mediahub.grabber.InfoCache
import com.mediahub.grabber.Kind
import com.mediahub.grabber.MediaInfo
import com.mediahub.grabber.MediaRequest
import com.mediahub.grabber.MediaRequestTransfer
import com.mediahub.grabber.Prefs
import com.mediahub.grabber.MetadataRequest
import com.mediahub.grabber.PickActivity
import com.mediahub.grabber.PlaylistActivity
import com.mediahub.grabber.domain.intake.LinkIntake
import com.mediahub.grabber.domain.intake.MediaLinkRequest
import com.mediahub.grabber.QualityAdapter
import com.mediahub.grabber.R
import com.mediahub.grabber.Thumbs
import com.mediahub.grabber.Ytdlp
import com.mediahub.grabber.databinding.DialogClipboardSheetBinding
import com.mediahub.grabber.engine.FastMetaProbe
import com.mediahub.grabber.isPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Apple-style Liquid Glass Bottom Sheet pop-up triggered when a copied media
 * link is detected on the clipboard. Shows title, thumbnail, a resizable list
 * of all available Video/Audio qualities, and Download / Cancel buttons.
 */
class ClipboardSheetDialog : BottomSheetDialogFragment() {

    private var _b: DialogClipboardSheetBinding? = null
    private val b get() = _b!!

    private lateinit var adapter: QualityAdapter
    private var tab: Kind = Kind.VIDEO
    private var info: MediaInfo? = null
    private var refined = false
    private var metadataRequest = MetadataRequest()
    private var linkRequest: MediaLinkRequest? = null
    private var url: String = ""

    companion object {
        fun newInstance(url: String): ClipboardSheetDialog = ClipboardSheetDialog().apply {
            arguments = Bundle().apply { putString("url", url) }
        }
    }

    override fun onStart() {
        super.onStart()
        val sheet = dialog?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        if (sheet != null) {
            sheet.setBackgroundResource(android.R.color.transparent)
            val behavior = BottomSheetBehavior.from(sheet)
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.isDraggable = true
            behavior.skipCollapsed = true
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = DialogClipboardSheetBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        metadataRequest = MetadataRequest()
        val request = LinkIntake.parse(arguments?.getString("url"))
        if (request == null) { dismiss(); return }
        linkRequest = request
        url = request.url

        LiquidGlass.attachPressSpring(b.tabVideo, b.tabAudio, b.tabPhoto, b.btnCancel, b.btnDownload)

        val ctx = requireContext()
        val platform = FastMetaProbe.detectPlatform(url)
        val cached = InfoCache.get(ctx, url)
        val initial = cached ?: FastMetaProbe.quickInfoWithPlatform(url)
        info = initial
        refined = cached != null

        b.platformBadge.text = platform.displayName
        b.platformBadge.setTextColor(requireContext().getColor(com.mediahub.grabber.R.color.accent))
        b.title.text = initial.title
        b.urlText.text = url

        adapter = QualityAdapter { updateDownloadText() }
        b.recycler.layoutManager = LinearLayoutManager(ctx)
        b.recycler.adapter = adapter

        initial.thumbnail?.let { loadThumb(it) }

        b.tabVideo.setOnClickListener { switchTab(Kind.VIDEO) }
        b.tabAudio.setOnClickListener { switchTab(Kind.AUDIO) }
        b.tabPhoto.setOnClickListener { switchTab(Kind.IMAGE) }
        b.btnCancel.setOnClickListener { dismiss() }
        b.btnDownload.setOnClickListener { startDownload() }

        renderCollectionAction()
        switchTab(if (initial.images.isNotEmpty() && initial.videos.isEmpty()) Kind.IMAGE else Kind.VIDEO)

        if (!isCollectionAction() && !refined && Ytdlp.youtubeId(url) == null) {
            viewLifecycleOwner.lifecycleScope.launch {
                val probe = FastMetaProbe.probe(url)
                if (probe != null && !refined && _b != null) {
                    val cur = info ?: return@launch
                    val t = probe.title ?: cur.title
                    val u = probe.author ?: cur.uploader
                    val th = cur.thumbnail ?: probe.thumbnail
                    b.title.text = t
                    info = MediaInfo.quick(t, u, th, cur.videos, cur.audios, cur.images)
                    if (th != null) loadThumb(th)
                }
            }
        }

        if (!isCollectionAction() && !refined && !FastMetaProbe.isDirectStream(url)) {
            viewLifecycleOwner.lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching { Ytdlp.inspect(ctx.applicationContext, url, false, request = metadataRequest) }
                }
                res.onSuccess { full ->
                    if (_b != null && full.hasFormats) {
                        refined = true
                        info = full
                        b.title.text = full.title.ifEmpty { b.title.text }
                        b.refineBar.visibility = View.GONE
                        renderCollectionAction()
                        switchTab(if (full.images.isNotEmpty() && full.videos.isEmpty() && full.audios.isEmpty()) Kind.IMAGE else tab)
                    } else if (_b != null) {
                        b.refineBar.visibility = View.GONE
                    }
                }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    if (_b != null) b.refineBar.visibility = View.GONE
                }
            }
        } else {
            b.refineBar.visibility = View.GONE
        }
    }

    private fun loadThumb(thumbUrl: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { Thumbs.load(thumbUrl, 480) }
            if (bmp != null && _b != null) {
                b.thumb.setImageDrawable(Thumbs.rounded(requireContext(), bmp, 16f))
            }
        }
    }

    private fun switchTab(kind: Kind) {
        val preserve = tab == kind
        tab = kind
        listOf(b.tabVideo to Kind.VIDEO, b.tabAudio to Kind.AUDIO, b.tabPhoto to Kind.IMAGE).forEach { (view, value) ->
            view.setBackgroundResource(if (value == kind) R.drawable.bg_pill_active else R.drawable.bg_pill)
            view.setTextColor(requireContext().getColor(if (value == kind) R.color.text else R.color.muted))
        }
        val rows = when (kind) {
            Kind.VIDEO -> info?.videos.orEmpty()
            Kind.AUDIO -> AudioOptions.rows(info?.audios.orEmpty())
            Kind.IMAGE -> info?.images.orEmpty()
        }
        adapter.submit(rows, preserveSelection = preserve)
        updateDownloadText()
    }

    private fun isCollectionAction(): Boolean {
        val link = linkRequest ?: return false
        return link.isCollection || (info?.isCollection == true && !link.isVideoPage)
    }

    private fun renderCollectionAction() {
        if (!isCollectionAction()) return
        b.tabVideo.visibility = View.GONE
        b.tabAudio.visibility = View.GONE
        b.tabPhoto.visibility = View.GONE
        b.recycler.visibility = View.GONE
        b.refineBar.visibility = View.GONE
        b.btnDownload.text = getString(R.string.action_get_formats)
    }

    private fun updateDownloadText() {
        if (isCollectionAction()) {
            b.btnDownload.isEnabled = true
            b.btnDownload.text = getString(R.string.action_get_formats)
            return
        }
        val row = adapter.selectedRow()
        b.btnDownload.isEnabled = tab != Kind.IMAGE || row != null
        val label = row?.label ?: if (tab == Kind.VIDEO) "Best" else "Best audio"
        b.btnDownload.text = if (tab == Kind.IMAGE && row == null) getString(R.string.photos_empty) else getString(R.string.action_download_fmt, label)
    }

    private fun startDownload() {
        val ctx = requireContext()
        val cur = info ?: return
        if (isCollectionAction()) {
            val link = linkRequest ?: return
            val request = MediaRequest(link = link, media = cur, refined = refined)
            val destination = if (request.playlistMode) PlaylistActivity::class.java else PickActivity::class.java
            startActivity(MediaRequestTransfer.attach(Intent(ctx, destination), request))
            dismiss()
            return
        }
        val row = adapter.selectedRow()
        if (tab == Kind.IMAGE && row == null) return
        val mp3 = tab == Kind.AUDIO && (Prefs.mp3Default(ctx) || row?.audioFormat == "mp3")
        val job = Enqueuer.enqueue(
            ctx = ctx,
            url = url,
            title = cur.title,
            uploader = cur.uploader,
            kind = tab,
            row = row,
            label = row?.label ?: if (tab == Kind.VIDEO) "Best" else "Audio",
            audioFormat = if (mp3) "mp3" else null,
            playlist = false,
            preset = row != null && (row.isPreset || !refined),
            parallel = Prefs.parallelDownloads(ctx)
        )
        Toast.makeText(ctx, "Queued · ${job.qualityLabel}", Toast.LENGTH_SHORT).show()
        dismiss()
    }

    override fun onDestroyView() {
        metadataRequest.cancel()
        _b = null
        super.onDestroyView()
    }
}
