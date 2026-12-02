package com.mediahub.grabber

import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.mediahub.grabber.databinding.ActivityAskBinding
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

    private lateinit var b: ActivityAskBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityAskBinding.inflate(layoutInflater)
        setContentView(b.root)

        // Dismiss whatever notification opened us.
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)

        val url = intent?.getStringExtra(EXTRA_URL)
            ?: Regex("https?://\\S+").find(intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty())?.value
            ?: ""
        if (url.isEmpty()) { finish(); return }

        val info = Ytdlp.quickInfo(url)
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

        val rows = info.videos + info.audios
        var chosen = rows.firstOrNull()
        val adapter = QualityAdapter { pos -> chosen = rows.getOrNull(pos) }
        b.recycler.layoutManager = LinearLayoutManager(this)
        b.recycler.adapter = adapter
        adapter.submit(rows)

        b.btnCancel.setOnClickListener { finish() }
        b.btnPick.setOnClickListener {
            Selection.url = url
            Selection.media = info
            Selection.refined = false
            Selection.collectionMode = false
            startActivity(Intent(this, PickActivity::class.java))
            finish()
        }
        b.btnGo.setOnClickListener {
            val row = chosen ?: return@setOnClickListener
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
                preset = true
            )
            toast("Started · ${row.label}")
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
        }
    }

    private fun toast(m: String) =
        android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_SHORT).show()

    companion object {
        const val EXTRA_URL = "url"
        const val NOTIF_ID = 77
    }
}
