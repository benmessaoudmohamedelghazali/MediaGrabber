package com.mediahub.grabber

import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.mediahub.grabber.databinding.ActivityAskBinding
import com.mediahub.grabber.domain.intake.LinkIntake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Start this download now?" — shown when the user taps a link notification or
 * shares a link while the *ask before downloading* option is on.
 *
 * Deliberately one screen with one decision: the normal picker is still one tap
 * away, and nothing is downloaded before the user says so.
 */
class AskActivity : AppCompatActivity() {
    private val metadataRequest = MetadataRequest()
    private var refined = false

    private lateinit var b: ActivityAskBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityAskBinding.inflate(layoutInflater)
        setContentView(b.root)

        // Dismiss whatever notification opened us.
        ClipWatch.dismiss(this)

        val link = LinkIntake.parse(intent?.getStringExtra(EXTRA_URL))
            ?: LinkIntake.extract(intent?.getStringExtra(Intent.EXTRA_TEXT))
        if (link == null) { finish(); return }
        val url = link.url

        var info = InfoCache.get(this, url) ?: Ytdlp.quickInfo(url)
        refined = InfoCache.get(this, url) != null
        b.btnGo.visibility = if (link.isCollection) View.GONE else View.VISIBLE
        b.title.text = info.title
        b.meta.text = buildString {
            append(url.substringAfter("://").take(46))
            append("\n").append("Quality presets — no waiting")
        }

        val thumb = info.thumbnail
        if (thumb != null) {
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) { Thumbs.load(thumb, 640) }
                if (bmp != null) {
                    b.thumb.setImageDrawable(Thumbs.rounded(this@AskActivity, bmp, 14f))
                    b.thumb.visibility = View.VISIBLE
                    b.thumbPlaceholder.visibility = View.GONE
                }
            }
        }

        val rows = info.videos + AudioOptions.rows(info.audios) + info.images
        val adapter = QualityAdapter { }
        b.recycler.layoutManager = LinearLayoutManager(this)
        b.recycler.adapter = adapter
        adapter.submit(rows)
        if (!link.isCollection && !refined && !com.mediahub.grabber.engine.FastMetaProbe.isDirectStream(url)) lifecycleScope.launch {
            b.meta.setText(R.string.exact_loading)
            try {
                val full = Ytdlp.inspect(applicationContext, url, request = metadataRequest)
                if (full.hasFormats) {
                    info = full; refined = true; b.title.text = full.title
                    b.meta.text = full.uploader
                    if (full.isCollection && !link.isVideoPage) b.btnGo.visibility = View.GONE
                    adapter.submit(full.videos + AudioOptions.rows(full.audios) + full.images)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                b.meta.setText(R.string.exact_retry)
            }
        }

        b.btnCancel.setOnClickListener { finish() }
        b.btnPick.setOnClickListener {
            val request = MediaRequest(link = link, media = info, refined = refined)
            val destination = if (request.playlistMode) PlaylistActivity::class.java else PickActivity::class.java
            startActivity(MediaRequestTransfer.attach(Intent(this, destination), request))
            finish()
        }
        b.btnGo.setOnClickListener {
            if (link.isCollection || (info.isCollection && !link.isVideoPage)) return@setOnClickListener
            val row = adapter.selectedRow() ?: return@setOnClickListener
            Enqueuer.enqueue(
                ctx = this,
                url = url,
                title = info.title,
                uploader = info.uploader,
                kind = row.kind,
                row = row,
                label = row.label,
                audioFormat = null,
                playlist = false,
                preset = row.isPreset || !refined
            )
            toast("Started · ${row.label}")
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
        }
    }

    override fun onDestroy() { metadataRequest.cancel(); super.onDestroy() }

    private fun toast(m: String) =
        android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_SHORT).show()

    companion object {
        const val EXTRA_URL = "url"
        const val NOTIF_ID = 77
    }
}
