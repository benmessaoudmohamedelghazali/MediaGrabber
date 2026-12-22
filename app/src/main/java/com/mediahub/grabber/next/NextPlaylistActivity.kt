package com.mediahub.grabber.next

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mediahub.grabber.AppColors
import com.mediahub.grabber.Enqueuer
import com.mediahub.grabber.Failures
import com.mediahub.grabber.FormatRow
import com.mediahub.grabber.Kind
import com.mediahub.grabber.MediaRequest
import com.mediahub.grabber.MediaRequestTransfer
import com.mediahub.grabber.MetadataRequest
import com.mediahub.grabber.Playlist
import com.mediahub.grabber.PlaylistSelection
import com.mediahub.grabber.Prefs
import com.mediahub.grabber.R
import com.mediahub.grabber.Thumbs
import com.mediahub.grabber.Ytdlp
import com.mediahub.grabber.data.downloads.DownloadRepositories
import com.mediahub.grabber.domain.intake.LinkIntake
import com.mediahub.grabber.engine.FastMetaProbe
import com.mediahub.grabber.ui.LiquidGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Next-native playlist picker (replaces Classic PlaylistActivity in the Next shell).
 * Uses Playlist.listPlaylist, PlaylistSelection, and Enqueuer just like the original screen.
 */
class NextPlaylistActivity : AppCompatActivity() {

    companion object {
        private const val STATE_QUALITY = "next_pl.quality"
        private const val STATE_SELECTED_KEYS = "next_pl.selected_keys"
        private const val STATE_LOADED_ONCE = "next_pl.loaded_once"
        private val QUALITY_OPTIONS = setOf("Best", "720p", "480p", "Audio")
    }

    private val metadataRequest = MetadataRequest()
    private lateinit var adapter: PlaylistListAdapter
    private lateinit var selection: PlaylistSelection
    private lateinit var mediaRequest: MediaRequest
    private var items: List<Playlist.Item> = emptyList()
    private var restoredSelectionKeys: List<String> = emptyList()
    private var quality = "Best"
    private var isAudio = false
    private var openingItem = false
    private var accentListener: ((Int, Int) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.next_playlist_activity)
        LiquidGlass.enableEdgeToEdge(this, findViewById(R.id.plRoot))

        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { DownloadRepositories.queue.load(applicationContext) }
        }

        mediaRequest = MediaRequestTransfer.read(savedInstanceState)
            ?: MediaRequestTransfer.read(intent)
            ?: run { finish(); return }
        val url = mediaRequest.url
        restoredSelectionKeys = savedInstanceState?.getStringArrayList(STATE_SELECTED_KEYS).orEmpty()
        quality = savedInstanceState?.getString(STATE_QUALITY)?.takeIf { it in QUALITY_OPTIONS } ?: "Best"
        isAudio = quality == "Audio"

        selection = PlaylistSelection(emptyList())
        adapter = PlaylistListAdapter(
            onToggle = { item ->
                selection.toggle(item)
                adapter.notifyDataSetChanged()
                renderSelection()
            },
            onOpenOne = { item -> openItemInNextPicker(item) }
        )
        findViewById<RecyclerView>(R.id.plRecycler).apply {
            layoutManager = LinearLayoutManager(this@NextPlaylistActivity)
            adapter = this@NextPlaylistActivity.adapter
        }

        findViewById<View>(R.id.plBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.plBtnSelectAll).setOnClickListener {
            selection.toggleAll()
            adapter.notifyDataSetChanged()
            renderSelection()
        }
        findViewById<View>(R.id.plBtnBatch).setOnClickListener {
            val picked = selection.selected()
            when {
                items.isEmpty() -> toast(getString(R.string.next_playlist_empty))
                picked.isEmpty() -> toast(getString(R.string.import_nothing_selected))
                else -> download(picked)
            }
        }

        findViewById<TextView>(R.id.plQBest).setOnClickListener { setQuality("Best") }
        findViewById<TextView>(R.id.plQ720).setOnClickListener { setQuality("720p") }
        findViewById<TextView>(R.id.plQ480).setOnClickListener { setQuality("480p") }
        findViewById<TextView>(R.id.plQAudio).setOnClickListener { setQuality("Audio") }

        accentListener = AppColors.register { _, _ ->
            if (!isFinishing && !isDestroyed) {
                styleChrome()
                setQuality(quality)
            }
        }
        styleChrome()
        if (mediaRequest.media.title.isNotBlank() && mediaRequest.media.title != "Playlist") {
            findViewById<TextView>(R.id.plTitle).text = mediaRequest.media.title
        }

        setQuality(quality)
        renderSelection()
        load(url)
    }

    private fun styleChrome() {
        val accent = AppColors.currentAccent()
        findViewById<LinearLayout>(R.id.plRoot).setBackgroundColor(NextUi.bg(this))
        findViewById<LinearLayout>(R.id.plStatusCard).background =
            NextUi.rect(this, NextUi.surface(this), 20f, NextUi.stroke(this), 1f)
        findViewById<ProgressBar>(R.id.plSpinner).indeterminateTintList = ColorStateList.valueOf(accent)
        NextUi.tint(findViewById<ImageView>(R.id.plBack), NextUi.text(this))
        findViewById<LinearLayout>(R.id.plBtnBatch).background =
            NextUi.ripple(this, NextUi.grad(this, NextUi.ctaColors(this), 26f), 26f, accent)
    }

    private fun load(url: String) {
        val spinner = findViewById<ProgressBar>(R.id.plSpinner)
        spinner.visibility = View.VISIBLE
        findViewById<TextView>(R.id.plCount).text = getString(R.string.import_reading)
        findViewById<View>(R.id.plStatusCard).setOnClickListener(null)
        val started = System.currentTimeMillis()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { Ytdlp.listPlaylist(applicationContext, url, request = metadataRequest) }
            }
            if (isFinishing || isDestroyed) return@launch
            spinner.visibility = View.GONE
            result.onSuccess { list ->
                if (list.isEmpty()) {
                    installItems(emptyList(), selectAllByDefault = false)
                    restoredSelectionKeys = emptyList()
                    findViewById<TextView>(R.id.plCount).text = getString(R.string.next_playlist_empty)
                    return@onSuccess
                }
                val hadSaved = restoredSelectionKeys.isNotEmpty()
                installItems(list, selectAllByDefault = !hadSaved)
                if (hadSaved) selection.restoreSelected(restoredSelectionKeys)
                adapter.submit(list)
                restoredSelectionKeys = emptyList()
                val secs = (System.currentTimeMillis() - started) / 1000
                val count = list.size
                findViewById<TextView>(R.id.plCount).text =
                    "$count · ${secs}s · ${Prefs.parallelDownloads(this@NextPlaylistActivity)}×"
                findViewById<TextView>(R.id.plCount).setTextColor(NextUi.muted(this@NextPlaylistActivity))
                renderSelection()
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                findViewById<TextView>(R.id.plCount).text =
                    Failures.headline(e) + getString(R.string.next_tap_retry_suffix)
                findViewById<TextView>(R.id.plCount).setTextColor(NextUi.text(this@NextPlaylistActivity))
                findViewById<View>(R.id.plStatusCard).setOnClickListener { load(url) }
            }
        }
    }

    private fun installItems(list: List<Playlist.Item>, selectAllByDefault: Boolean) {
        items = list
        selection = PlaylistSelection(list)
        if (selectAllByDefault && list.isNotEmpty()) {
            selection.toggleAll()
        } else if (restoredSelectionKeys.isNotEmpty()) {
            selection.restoreSelected(restoredSelectionKeys)
        }
        adapter.submit(list)
        renderSelection()
    }

    private fun setQuality(q: String) {
        quality = q
        isAudio = q == "Audio"
        val accent = AppColors.currentAccent()
        listOf(
            findViewById<TextView>(R.id.plQBest) to "Best",
            findViewById<TextView>(R.id.plQ720) to "720p",
            findViewById<TextView>(R.id.plQ480) to "480p",
            findViewById<TextView>(R.id.plQAudio) to "Audio"
        ).forEach { (view, name) ->
            val on = name == q
            view.background = if (on) {
                NextUi.rect(this, accent, 17f)
            } else {
                NextUi.rect(this, NextUi.surface(this), 17f, NextUi.stroke(this), 1f)
            }
            view.setTextColor(if (on) NextUi.ctaText(this) else NextUi.muted(this))
        }
        renderSelection()
    }

    private fun renderSelection() {
        val n = selection.selectedCount
        val selAllBtn = findViewById<TextView>(R.id.plBtnSelectAll)
        selAllBtn.setText(
            if (selection.allSelected) R.string.import_clear_selection else R.string.import_select_all
        )
        selAllBtn.setTextColor(NextUi.accentText(this))

        val qLabel = when (quality) {
            "Best" -> getString(R.string.next_pl_best_short)
            "Audio" -> getString(R.string.gallery_audio)
            else -> quality
        }
        findViewById<TextView>(R.id.plSelInfo).text = when {
            items.isEmpty() -> ""
            n == 0 -> "${items.size} · $qLabel"
            else -> "$n · $qLabel · ${fmtDurShort(selection.selectedDuration())}"
        }

        val btn = findViewById<LinearLayout>(R.id.plBtnBatch)
        btn.isEnabled = n > 0
        btn.alpha = if (n == 0) 0.5f else 1f
        findViewById<TextView>(R.id.plBtnBatchLabel).text = if (n == 0) {
            getString(R.string.import_nothing_selected)
        } else {
            "${getString(R.string.next_download_action)} $n  ·  $qLabel"
        }
    }

    private fun download(picked: List<Playlist.Item>) {
        if (picked.isEmpty()) return
        val row = presetRow()
        val parallel = Prefs.parallelDownloads(this).coerceIn(1, 10)
        val uploader = mediaRequest.media.uploader
        val audio = isAudio
        val batchBtn = findViewById<LinearLayout>(R.id.plBtnBatch)
        batchBtn.isEnabled = false
        lifecycleScope.launch {
            val queuedCount = withContext(Dispatchers.IO) {
                var count = 0
                try {
                    for (item in picked) {
                        Enqueuer.enqueue(
                            ctx = applicationContext,
                            url = item.url,
                            title = item.title,
                            uploader = uploader,
                            kind = if (audio) Kind.AUDIO else Kind.VIDEO,
                            row = row,
                            label = "${item.index}. ${row.label}",
                            audioFormat = null,
                            playlist = false,
                            preset = true,
                            parallel = parallel,
                            playlistIndex = item.index
                        )
                        count++
                    }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Keep items already enqueued; report partial count gracefully.
                }
                count
            }
            batchBtn.isEnabled = true
            if (isFinishing || isDestroyed) return@launch
            if (queuedCount > 0) {
                runCatching {
                    toast(getString(R.string.import_queued, queuedCount, parallel))
                    startActivity(
                        Intent(this@NextPlaylistActivity, NextDesignActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            .putExtra(NextDesignActivity.EXTRA_OPEN_DOWNLOADS, true)
                    )
                    finish()
                }
            } else {
                toast(getString(R.string.status_error))
                renderSelection()
            }
        }
    }

    private fun presetRow(): FormatRow = when {
        isAudio -> FormatRow(Kind.AUDIO, "ba/b", getString(R.string.gallery_audio), "", 0, 0, 0, false, 100)
        quality == "720p" -> FormatRow(Kind.VIDEO, "bv*[height<=720]+ba/b[height<=720]/b", "720p", "", 0, 720, 0, false, 72)
        quality == "480p" -> FormatRow(Kind.VIDEO, "bv*[height<=480]+ba/b[height<=480]/b", "480p", "", 0, 480, 0, false, 48)
        else -> FormatRow(Kind.VIDEO, "bv*+ba/b", getString(R.string.next_pl_best_short), "", 0, 0, 0, false, 100)
    }

    private fun openItemInNextPicker(item: Playlist.Item) {
        if (openingItem) return
        val link = LinkIntake.parse(item.url)
        if (link == null) {
            toast(getString(R.string.status_error))
            return
        }
        openingItem = true
        Ytdlp.pauseWarmUp()
        lifecycleScope.launch {
            val request = withContext(Dispatchers.IO) {
                runCatching {
                    val cached = runCatching { com.mediahub.grabber.InfoCache.get(applicationContext, link.url) }.getOrNull()
                    val quick = cached ?: FastMetaProbe.quickInfoWithPlatform(link.url)
                    MediaRequest(link = link, media = quick, refined = cached != null)
                }.getOrNull()
            }
            openingItem = false
            if (isFinishing || isDestroyed) return@launch
            if (request == null) {
                toast(getString(R.string.status_error))
            } else {
                runCatching { startActivity(MediaRequestTransfer.attach(Intent(this@NextPlaylistActivity, NextPickActivity::class.java), request)) }
            }
        }
    }

    private fun fmtDurShort(sec: Int): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    override fun onSaveInstanceState(outState: Bundle) {
        if (::mediaRequest.isInitialized) MediaRequestTransfer.save(outState, mediaRequest)
        outState.putString(STATE_QUALITY, quality)
        if (::selection.isInitialized) {
            outState.putStringArrayList(
                STATE_SELECTED_KEYS,
                ArrayList(selection.selected().map { Playlist.key(it) })
            )
        }
        outState.putBoolean(STATE_LOADED_ONCE, true)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        metadataRequest.cancel()
        accentListener?.let { AppColors.unregister(it) }
        accentListener = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ adapter

    private inner class PlaylistListAdapter(
        val onToggle: (Playlist.Item) -> Unit,
        val onOpenOne: (Playlist.Item) -> Unit
    ) : RecyclerView.Adapter<PlaylistListAdapter.VH>() {

        private var items: List<Playlist.Item> = emptyList()

        fun submit(list: List<Playlist.Item>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_next_playlist_item, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.bind(item, selection.isSelected(item), onToggle, onOpenOne)
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            private val row: LinearLayout = v.findViewById(R.id.plRow)
            private val thumb: ImageView = v.findViewById(R.id.plThumb)
            private val idx: TextView = v.findViewById(R.id.plIndex)
            private val title: TextView = v.findViewById(R.id.plItemTitle)
            private val dur: TextView = v.findViewById(R.id.plItemDur)
            private val play: ImageView = v.findViewById(R.id.plItemPlay)
            private val check: ImageView = v.findViewById(R.id.plCheck)

            fun bind(
                item: Playlist.Item,
                selected: Boolean,
                onToggle: (Playlist.Item) -> Unit,
                onOpenOne: (Playlist.Item) -> Unit
            ) {
                val ctx = itemView.context
                val accent = AppColors.currentAccent()
                title.text = item.title
                dur.text = if (item.duration > 0) fmtDurShort(item.duration) else "#${item.index}"
                idx.text = item.index.toString()
                idx.background = NextUi.rect(ctx, Color.parseColor("#990B1120"), 8f)
                idx.setTextColor(Color.WHITE)

                thumb.tag = item.url
                thumb.setImageDrawable(null)
                thumb.background = NextUi.rect(ctx, NextUi.raised(ctx), 12f)
                val tUrl = item.thumb
                if (!tUrl.isNullOrBlank()) {
                    (ctx as? AppCompatActivity)?.lifecycleScope?.launch {
                        val bmp = Thumbs.load(tUrl, 240)
                        if (bmp != null && thumb.tag == item.url) {
                            thumb.background = null
                            thumb.setImageDrawable(Thumbs.rounded(ctx, bmp, 12f))
                        }
                    }
                }

                if (selected) {
                    check.setImageResource(R.drawable.ic_radio_on)
                    NextUi.tint(check, accent)
                } else {
                    check.setImageResource(R.drawable.ic_radio_off)
                    NextUi.tint(check, NextUi.muted(ctx))
                }
                val fill = if (selected) NextUi.blend(NextUi.surface(ctx), accent, 0.18f) else NextUi.surface(ctx)
                row.background = NextUi.rect(
                    ctx, fill, 18f,
                    if (selected) accent else NextUi.stroke(ctx),
                    if (selected) 1.6f else 1f
                )
                NextUi.tint(play, NextUi.accentText(ctx))
                play.setOnClickListener { onOpenOne(item) }
                row.setOnClickListener { onToggle(item) }
                check.setOnClickListener { onToggle(item) }
            }
        }
    }
}
