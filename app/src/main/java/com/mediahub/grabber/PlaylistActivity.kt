package com.mediahub.grabber

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.mediahub.grabber.databinding.ActivityPlaylistBinding
import com.mediahub.grabber.ui.LiquidGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlaylistActivity : AppCompatActivity() {
    private val metadataRequest = MetadataRequest()

    private lateinit var b: ActivityPlaylistBinding
    private lateinit var adapter: PlaylistItemsAdapter
    private lateinit var selection: PlaylistSelection
    private var items: List<Playlist.Item> = emptyList()

    private var quality = "best"
    private var isAudio = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPlaylistBinding.inflate(layoutInflater)
        setContentView(b.root)

        LiquidGlass.enableEdgeToEdge(this, b.root)
        LiquidGlass.attachPressSpring(b.back, b.btnSelectAll, b.btnBatch, b.qBest, b.q720, b.q480, b.qAudio)

        val url = Selection.url
        if (url.isEmpty()) { finish(); return }

        b.title.text = Selection.media?.title ?: getString(R.string.playlist_title)
        selection = PlaylistSelection(emptyList())
        adapter = PlaylistItemsAdapter(
            selection = selection,
            onToggle = { item ->
                selection.toggle(item)
                adapter.refresh()
                renderSelection()
            },
            onDownloadOne = { item -> download(listOf(item)) },
            onPlayOne = { item -> openVideo(item) }
        )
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
                items.isEmpty() -> toast(getString(R.string.playlist_nothing))
                picked.isEmpty() -> toast(getString(R.string.playlist_select_at_least_one))
                else -> download(picked)
            }
        }

        b.qBest.setOnClickListener { setQuality("best") }
        b.q720.setOnClickListener { setQuality("720p") }
        b.q480.setOnClickListener { setQuality("480p") }
        b.qAudio.setOnClickListener { setQuality("audio") }

        setQuality(quality)
        load(url)
    }

    private fun load(url: String) {
        b.spinner.visibility = View.VISIBLE
        b.count.setText(R.string.playlist_loading)
        lifecycleScope.launch {
            val started = System.currentTimeMillis()
            val result = withContext(Dispatchers.IO) {
                runCatching { Ytdlp.listPlaylist(applicationContext, url, request = metadataRequest) }
            }
            b.spinner.visibility = View.GONE
            result.onSuccess { list ->
                items = list
                if (list.isEmpty()) {
                    b.count.setText(R.string.playlist_empty)
                    return@onSuccess
                }
                selection = PlaylistSelection(list)
                adapter = PlaylistItemsAdapter(
                    selection = selection,
                    onToggle = { item ->
                        selection.toggle(item); adapter.refresh(); renderSelection()
                    },
                    onDownloadOne = { item -> download(listOf(item)) },
                    onPlayOne = { item -> openVideo(item) }
                )
                b.recycler.adapter = adapter
                adapter.submit(list)
                val secs = (System.currentTimeMillis() - started) / 1000
                b.count.text = getString(
                    R.string.playlist_summary,
                    list.size,
                    secs,
                    Prefs.parallelDownloads(this@PlaylistActivity)
                )
                renderSelection()
            }.onFailure { e ->
                b.count.text = getString(R.string.playlist_load_failed, Failures.headline(e))
                b.count.setOnClickListener { load(url) }
                b.count.contentDescription = getString(R.string.playlist_tap_retry)
            }
        }
    }

    private fun setQuality(q: String) {
        quality = q
        isAudio = q == "audio"
        val options = listOf(
            b.qBest to ("best" to R.string.quality_best),
            b.q720 to ("720p" to R.string.quality_720p),
            b.q480 to ("480p" to R.string.quality_480p),
            b.qAudio to ("audio" to R.string.quality_audio)
        )
        options.forEach { (view, option) ->
                val on = option.first == q
                view.setBackgroundResource(if (on) R.drawable.bg_pill_active else R.drawable.bg_pill)
                view.setTextColor(getColor(if (on) R.color.accent2 else R.color.muted))
                view.isSelected = on
                ViewCompat.setStateDescription(
                    view,
                    getString(if (on) R.string.state_selected else R.string.state_not_selected)
                )
            }
        renderSelection()
    }

    private fun renderSelection() {
        val n = selection.selectedCount
        b.btnSelectAll.setText(if (selection.allSelected) R.string.playlist_clear_all else R.string.playlist_select_all)
        b.btnSelectAll.setTextColor(getColor(if (selection.allSelected) R.color.muted else R.color.accent2))
        b.btnSelectAll.isSelected = selection.allSelected
        ViewCompat.setStateDescription(
            b.btnSelectAll,
            getString(if (selection.allSelected) R.string.state_selected else R.string.state_not_selected)
        )
        val qualityLabel = getString(
            when (quality) {
                "720p" -> R.string.quality_720p
                "480p" -> R.string.quality_480p
                "audio" -> R.string.quality_audio
                else -> R.string.quality_best
            }
        )
        b.selInfo.text = when {
            items.isEmpty() -> ""
            n == 0 -> getString(R.string.playlist_selection_info, items.size, qualityLabel)
            else -> getString(
                R.string.playlist_selection_info_selected,
                n,
                qualityLabel,
                fmtDur(selection.selectedDuration())
            )
        }
        b.btnBatch.isEnabled = n > 0
        b.btnBatch.text = if (n == 0) {
            getString(R.string.playlist_download_hint)
        } else {
            getString(
                R.string.playlist_download_count,
                n,
                getString(if (n == 1) R.string.playlist_video_one else R.string.playlist_video_many),
                qualityLabel
            )
        }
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
                uploader = Selection.media?.uploader.orEmpty(),
                kind = if (isAudio) Kind.AUDIO else Kind.VIDEO,
                row = row,
                label = "${item.index}. ${row.label}",
                audioFormat = null,
                playlist = false,
                preset = true,
                parallel = parallel,
                playlistIndex = item.index,
                startService = false
            )
            queued++
        }
        val serviceStart = DownloadService.start(this)
        if (serviceStart is ServiceStartResult.Failed) {
            ServiceStartFeedback.show(
                b.root,
                serviceStart,
                retry = { DownloadService.start(this) },
                onRetryStarted = { openDownloads() }
            )
            return
        }
        Toast.makeText(
            this,
            "Queued $queued · downloading $parallel at a time",
            Toast.LENGTH_SHORT
        ).show()
        openDownloads()
    }

    private fun openDownloads() {
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    private fun presetRow(): FormatRow = when {
        isAudio -> FormatRow(Kind.AUDIO, "ba/b", getString(R.string.quality_audio), "", 0, 0, 0, false, 100)
        quality == "720p" -> FormatRow(Kind.VIDEO, "bv*[height<=720]+ba/b[height<=720]/b", getString(R.string.quality_720p), "", 0, 720, 0, false, 72)
        quality == "480p" -> FormatRow(Kind.VIDEO, "bv*[height<=480]+ba/b[height<=480]/b", getString(R.string.quality_480p), "", 0, 480, 0, false, 48)
        else -> FormatRow(Kind.VIDEO, "bv*+ba/b", getString(R.string.quality_best), "", 0, 0, 0, false, 100)
    }

    private fun openVideo(item: Playlist.Item) {
        Selection.url = item.url
        Selection.media = Selection.media?.let { Ytdlp.quickInfo(item.url) }
        Selection.playlistMode = false
        startActivity(Intent(this, PickActivity::class.java))
    }

    private fun fmtDur(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
    override fun onDestroy() {
        metadataRequest.cancel()
        super.onDestroy()
    }

}
