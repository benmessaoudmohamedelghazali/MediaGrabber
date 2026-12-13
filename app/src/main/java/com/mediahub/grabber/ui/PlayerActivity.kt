package com.mediahub.grabber.ui

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import com.mediahub.grabber.databinding.ActivityPlayerBinding

/**
 * Built-in Media3 (ExoPlayer) player with Picture-in-Picture and speed controls.
 */
class PlayerActivity : AppCompatActivity() {

    private lateinit var b: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private var speedIndex = 1
    private val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)

        LiquidGlass.enableEdgeToEdge(this, b.rootContainer)
        LiquidGlass.attachPressSpring(b.btnBack, b.btnSpeed, b.btnPip, b.btnExternal)

        val uriStr = intent.getStringExtra("uri").orEmpty()
        val title = intent.getStringExtra("title").orEmpty().ifEmpty { "Media Player" }
        val mime = intent.getStringExtra("mime").orEmpty()
        if (uriStr.isEmpty()) { finish(); return }

        b.title.text = title
        b.btnBack.setOnClickListener { finish() }
        b.btnSpeed.contentDescription = getString(R.string.player_speed, b.btnSpeed.text)
        b.btnPip.contentDescription = getString(R.string.player_pip)
        b.btnExternal.contentDescription = getString(R.string.player_open_external)

        val uri = Uri.parse(uriStr)
        val exo = ExoPlayer.Builder(this).build().also {
            b.playerView.player = it
            it.setMediaItem(MediaItem.fromUri(uri))
            it.prepare()
            it.playWhenReady = true
        }
        player = exo

        b.btnSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % speeds.size
            val sp = speeds[speedIndex]
            exo.playbackParameters = PlaybackParameters(sp)
            b.btnSpeed.text = "${sp}x"
            b.btnSpeed.contentDescription = getString(R.string.player_speed, b.btnSpeed.text)
        }

        val canPip = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        b.btnPip.visibility = if (canPip && !mime.startsWith("audio/")) View.VISIBLE else View.GONE
        b.btnPip.setOnClickListener { enterPip() }

        b.btnExternal.setOnClickListener {
            val ext = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime.ifEmpty { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(ext) }.onFailure {
                Toast.makeText(this, R.string.player_no_external_app, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        b.topBar.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        b.playerView.useController = !isInPictureInPictureMode
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (player?.isPlaying == true && b.btnPip.visibility == View.VISIBLE) {
            enterPip()
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isInPictureInPictureMode) {
            player?.pause()
        }
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
