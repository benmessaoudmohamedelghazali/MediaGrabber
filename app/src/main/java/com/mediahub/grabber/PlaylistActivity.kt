package com.mediahub.grabber

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.mediahub.grabber.databinding.ActivityPlaylistBinding
import com.mediahub.grabber.domain.intake.LinkIntake
import com.mediahub.grabber.engine.FastMetaProbe
import com.mediahub.grabber.ui.LiquidGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlaylistActivity : AppCompatActivity() {
    private val metadataRequest = MetadataRequest()

    private lateinit var b: ActivityPlaylistBinding
    private lateinit var adapter: PlaylistItemsAdapter
    private lateinit var selection: PlaylistSelection
    private lateinit var mediaRequest: MediaRequest
    private var items: List<Playlist.Item> = emptyList()
    private var restoredSelectionKeys: List<String> = emptyList()

    private var quality = "Best"
    private var isAudio = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPlaylistBinding.inflate(layoutInflater)
        setContentView(b.root)

        LiquidGlass.enableEdgeToEdge(this, b.root)
        LiquidGlass.attachPressSpring(b.back, b.btnSelectAll, b.btnBatch, b.qBest, b.q720, b.q480, b.qAudio)

        mediaRequest = MediaRequestTransfer.read(savedInstanceState)
            ?: MediaRequestTransfer.read(intent)
            ?: run { finish(); return }
        val url = mediaRequest.url
        restoredSelectionKeys = savedInstanceState?.getStringArrayList(STATE_SELECTED_KEYS).orEmpty()
        quality = savedInstanceState?.getString(STATE_QUALITY)?.takeIf { it in QUALITY_OPTIONS } ?: "Best"
        isAudio = quality == "Audio"

        b.title.text = mediaRequest.media.title.ifBlank { "Playlist" }
        selection = PlaylistSelection(emptyList())
        adapter = createAdapter()
        b.recycler.layoutManager = LinearLayoutManager(this)
        b.recycler.adapter = adapter

        b.back.setOnClickListener { finish() }
        b.btnSelectAll.setOnClickListener {
            selection.toggleAll()
            adapter.refresh()
            renderSelection()
        }
        b.btnBatch.setOnClickListener {
            val picked = selection.selected()
            when {
                items.isEmpty() -> toast("Nothing to download yet")
                picked.isEmpty() -> toast("Tick at least one video")
                else -> download(picked)
            }
        }

        b.qBest.setOnClickListener { setQuality("Best") }
        b.q720.setOnClickListener { setQuality("720p") }
        b.q480.setOnClickListener { setQuality("480p") }
        b.qAudio.setOnClickListener { setQuality("Audio") }
        setQuality(quality)

        load(url)
    }

    private fun load(url: String) {
        b.spinner.visibility = View.VISIBLE
        b.count.text = "Reading playlist…"
        lifecycleScope.launch {
            val started = System.currentTimeMillis()
            val result = withContext(Dispatchers.IO) {
                runCatching { Ytdlp.listPlaylist(applicationContext, url, request = metadataRequest) }
            }
            b.spinner.visibility = View.GONE
            result.onSuccess { list ->
                if (list.isEmpty()) {
                    installItems(emptyList())
                    restoredSelectionKeys = emptyList()
                    b.count.text = "This playlist returned no videos"
                    return@onSuccess
                }
                installItems(list, restoredSelectionKeys)
                restoredSelectionKeys = emptyList()
                val secs = (System.currentTimeMillis() - started) / 1000
                b.count.text = "${list.size} videos · read in ${secs}s · batch up to ${Prefs.parallelDownloads(this@PlaylistActivity)} at once"
            }.onFailure { e ->
                b.count.text = Failures.headline(e) + " — tap to retry"
                b.count.setOnClickListener { load(url) }
            }
        }
    }

    private fun createAdapter() = PlaylistItemsAdapter(
        selection = selection,
        onToggle = { item ->
            selection.toggle(item)
            adapter.refresh()
            renderSelection()
        },
        onDownloadOne = { item -> download(listOf(item)) },
        onPlayOne = { item -> openVideo(item) }
    )

    private fun installItems(list: List<Playlist.Item>, selectedKeys: Collection<String> = emptyList()) {
        items = list
        selection = PlaylistSelection(list).apply { restoreSelected(selectedKeys) }
        adapter = createAdapter()
        b.recycler.adapter = adapter
        adapter.submit(list)
        renderSelection()
    }

    private fun setQuality(q: String) {
        quality = q
        isAudio = q == "Audio"
        listOf(b.qBest to "Best", b.q720 to "720p", b.q480 to "480p", b.qAudio to "Audio")
            .forEach { (view, name) ->
                val on = name == q
                view.setBackgroundResource(if (on) R.drawable.bg_pill_active else R.drawable.bg_pill)
                view.setTextColor(getColor(if (on) R.color.accent2 else R.color.muted))
            }
        renderSelection()
    }

    private fun renderSelection() {
        val n = selection.selectedCount
        b.btnSelectAll.text = if (selection.allSelected) "Clear all" else "Select all"
        b.btnSelectAll.setTextColor(getColor(if (selection.allSelected) R.color.muted else R.color.accent2))
        b.selInfo.text = when {
            items.isEmpty() -> ""
            n == 0 -> "${items.size} videos · $quality"
            else -> "$n selected · $quality · ${fmtDur(selection.selectedDuration())}"
        }
        b.btnBatch.isEnabled = n > 0
        b.btnBatch.text = if (n == 0) "Select videos to download"
        else "Download $n ${if (n == 1) "video" else "videos"}  ·  $quality"
        b.btnBatch.alpha = if (n == 0) 0.5f else 1f
    }

    private fun download(picked: List<Playlist.Item>) {
        val row = presetRow()
        val parallel = Prefs.parallelDownloads(this).coerceIn(1, 10)
        var queued = 0
        for (item in picked) {
            Enqueuer.enqueue(
                ctx = this,
                url = item.url,
                title = item.title,
                uploader = mediaRequest.media.uploader,
                kind = if (isAudio) Kind.AUDIO else Kind.VIDEO,
                row = row,
                label = "${item.index}. ${row.label}",
                audioFormat = null,
                playlist = false,
                preset = true,
                parallel = parallel,
                playlistIndex = item.index
            )
            queued++
        }
        Toast.makeText(
            this,
            "Queued $queued · downloading $parallel at a time",
            Toast.LENGTH_SHORT
        ).show()
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_DOWNLOADS, true))
        finish()
    }

    private fun presetRow(): FormatRow = when {
        isAudio -> FormatRow(Kind.AUDIO, "ba/b", "Audio", "", 0, 0, 0, false, 100)
        quality == "720p" -> FormatRow(Kind.VIDEO, "bv*[height<=720]+ba/b[height<=720]/b", "720p", "", 0, 720, 0, false, 72)
        quality == "480p" -> FormatRow(Kind.VIDEO, "bv*[height<=480]+ba/b[height<=480]/b", "480p", "", 0, 480, 0, false, 48)
        else -> FormatRow(Kind.VIDEO, "bv*+ba/b", "Best", "", 0, 0, 0, false, 100)
    }

    private fun openVideo(item: Playlist.Item) {
        val link = LinkIntake.parse(item.url) ?: run {
            toast("This playlist item returned an invalid link")
            return
        }
        val request = MediaRequest(link = link, media = FastMetaProbe.quickInfoWithPlatform(link.url))
        startActivity(MediaRequestTransfer.attach(Intent(this, PickActivity::class.java), request))
    }

    private fun fmtDur(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        MediaRequestTransfer.save(outState, mediaRequest)
        outState.putString(STATE_QUALITY, quality)
        outState.putStringArrayList(STATE_SELECTED_KEYS, ArrayList(selection.selected().map { Playlist.key(it) }))
    }

    override fun onDestroy() {
        metadataRequest.cancel()
        super.onDestroy()
    }

    companion object {
        private const val STATE_QUALITY = "playlist.quality"
        private const val STATE_SELECTED_KEYS = "playlist.selected_keys"
        private val QUALITY_OPTIONS = setOf("Best", "720p", "480p", "Audio")
    }
}
