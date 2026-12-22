package com.mediahub.grabber.ui

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Rational
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.mediahub.grabber.R
import com.mediahub.grabber.databinding.ActivityPlayerBinding
import kotlin.math.roundToInt

/**
 * YouTube-style edge-to-edge media player:
 * - Immersive system bars, video edge-to-edge, Media3 built-in controller disabled so bars never overlap.
 * - Overlay controls hide on single tap and auto-hide ~3s while playing.
 * - Double-tap left half rewinds 10s, double-tap right half advances 10s.
 * - Press and hold for 2x speed, restoring the previous speed on release.
 * - Vertical swipe on the left half adjusts brightness; on the right half adjusts volume.
 */
class PlayerActivity : AppCompatActivity() {

    private lateinit var b: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private var speedIndex = 1
    private val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    private val handler = Handler(Looper.getMainLooper())
    private var controlsVisible = true
    private var holdingSpeed = false
    private var speedBeforeHold = 1.0f
    private var verticalActive = false
    private var leftHalfSwipe = true
    private var downX = 0f
    private var downY = 0f
    private var startBrightness = 0.5f
    private var startVolume = 0
    private var ignoreGestureSeq = false
    private var touchSlop = 18f
    private var audioManager: AudioManager? = null

    private val autoHideRunnable = Runnable {
        if (controlsVisible && player?.isPlaying == true && !isInPictureInPictureModeCompat()) {
            hideControls()
        }
    }
    private val hidePillRunnable = Runnable { b.gesturePill.visibility = View.GONE }
    private val hideLeftSeekRunnable = Runnable { b.seekLeftHint.visibility = View.GONE }
    private val hideRightSeekRunnable = Runnable { b.seekRightHint.visibility = View.GONE }

    private val seekTick = object : Runnable {
        override fun run() {
            val exo = player
            if (exo != null && !isFinishing) {
                val dur = exo.duration.takeIf { it > 0L } ?: 0L
                val pos = exo.currentPosition.coerceAtLeast(0L)
                b.posTime.text = PlayerControlsPolicy.formatTime(pos)
                b.durTime.text = PlayerControlsPolicy.formatTime(dur)
                if (dur > 0L && !seekBarDragging) {
                    b.seekBar.progress = ((pos.coerceAtMost(dur) * 1000L) / dur).toInt().coerceIn(0, 1000)
                }
            }
            handler.postDelayed(this, 400L)
        }
    }
    @Volatile private var seekBarDragging = false

    private fun isInPictureInPictureModeCompat(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)

        window.setBackgroundDrawableResource(android.R.color.black)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // No LiquidGlass.enableEdgeToEdge here: it pads rootView by system-bar heights, which prevents edge-to-edge video.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        b.rootContainer.setPadding(0, 0, 0, 0)

        b.topBar.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xA6000000.toInt(), Color.TRANSPARENT)
        )
        b.bottomBar.background = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(0xA6000000.toInt(), Color.TRANSPARENT)
        )

        // Always white pills on dark scrim so text stays legible in DayNight light mode too.
        fun pillBg() = GradientDrawable().apply {
            setColor(0x59000000)
            cornerRadius = 18f * resources.displayMetrics.density
        }
        b.btnSpeed.background = pillBg()
        b.btnPip.background = pillBg()
        b.btnExternal.background = pillBg()
        b.gesturePill.background = pillBg()
        b.speedHoldPill.background = pillBg()
        b.seekLeftHint.background = pillBg()
        b.seekRightHint.background = pillBg()
        listOf(b.seekLeftHint, b.seekRightHint).forEach { tv ->
            tv.textSize = 16f
        }

        touchSlop = (10f * resources.displayMetrics.density).coerceAtLeast(16f)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        val uriStr = intent.getStringExtra("uri").orEmpty()
        val title = intent.getStringExtra("title").orEmpty().ifEmpty { getString(R.string.app_name) }
        val mime = intent.getStringExtra("mime").orEmpty()
        if (uriStr.isEmpty()) {
            finish()
            return
        }

        b.title.text = title
        b.btnBack.setOnClickListener { finish() }
        b.btnPlayPause.setOnClickListener {
            player?.let { exo ->
                if (exo.isPlaying) exo.pause() else exo.play()
            }
            showControls()
        }

        // Make overlay containers absorb stray touches outside their buttons so gestures don't fall through.
        b.topBar.setOnTouchListener { _, _ -> true }
        b.bottomBar.setOnTouchListener { _, _ -> true }

        val uri = Uri.parse(uriStr)
        val exo = ExoPlayer.Builder(this).build().also {
            it.setMediaItem(MediaItem.fromUri(uri))
            it.prepare()
            it.playWhenReady = true
        }
        b.playerView.player = exo
        // Never enable Media3's own controller — our overlays replace it so two bars never stack.
        b.playerView.useController = false
        player = exo

        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayPauseIcon()
                if (isPlaying && controlsVisible) scheduleAutoHide() else handler.removeCallbacks(autoHideRunnable)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                updatePlayPauseIcon()
            }
        })

        b.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val dur = player?.duration ?: 0L
                if (fromUser && dur > 0L) {
                    val target = (progress * dur / 1000L)
                    b.posTime.text = PlayerControlsPolicy.formatTime(target)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {
                seekBarDragging = true
                showControls()
            }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                val dur = player?.duration ?: 0L
                val p = sb?.progress ?: 0
                if (dur > 0L) player?.seekTo(p * dur / 1000L)
                seekBarDragging = false
                scheduleAutoHide()
            }
        })

        setupGestures()

        b.btnSpeed.setOnClickListener {
            holdingSpeed = false
            b.speedHoldPill.visibility = View.GONE
            speedIndex = (speedIndex + 1) % speeds.size
            val sp = speeds[speedIndex]
            exo.playbackParameters = PlaybackParameters(sp)
            b.btnSpeed.text = "${sp}x"
            showControls()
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
                Toast.makeText(this, R.string.player_external_err, Toast.LENGTH_SHORT).show()
            }
        }

        updatePlayPauseIcon()
        showControls()
        enterImmersive()
        handler.post(seekTick)
    }

    private fun updatePlayPauseIcon() {
        val playing = player?.isPlaying == true
        b.btnPlayPause.setImageResource(if (playing) R.drawable.next_ic_pause else R.drawable.next_ic_play)
        b.btnPlayPause.contentDescription = if (playing) "Pause" else "Play"
    }

    private fun enterImmersive() {
        if (isInPictureInPictureModeCompat()) return
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, b.rootContainer).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun showControls() {
        if (isInPictureInPictureModeCompat()) return
        handler.removeCallbacks(autoHideRunnable)
        controlsVisible = true
        b.topBar.apply { visibility = View.VISIBLE; animate().cancel(); animate().alpha(1f).setDuration(150L).start() }
        b.bottomBar.apply { visibility = View.VISIBLE; animate().cancel(); animate().alpha(1f).setDuration(150L).start() }
        scheduleAutoHide()
    }

    private fun hideControls() {
        if (!controlsVisible) return
        handler.removeCallbacks(autoHideRunnable)
        controlsVisible = false
        b.topBar.animate().cancel()
        b.bottomBar.animate().cancel()
        b.topBar.animate().alpha(0f).setDuration(160L).withEndAction {
            if (!controlsVisible) b.topBar.visibility = View.GONE
        }.start()
        b.bottomBar.animate().alpha(0f).setDuration(160L).withEndAction {
            if (!controlsVisible) b.bottomBar.visibility = View.GONE
        }.start()
    }

    private fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideRunnable)
        if (controlsVisible && player?.isPlaying == true) {
            handler.postDelayed(autoHideRunnable, 3000L)
        }
    }

    private fun toggleControls() {
        if (controlsVisible) hideControls() else showControls()
    }

    private fun currentBrightness(): Float {
        val attr = window.attributes.screenBrightness
        if (attr >= 0.01f) return attr.coerceIn(0.02f, 1f)
        return runCatching {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
        }.getOrDefault(0.5f).coerceIn(0.02f, 1f)
    }

    private fun applyBrightness(value: Float) {
        val lp = window.attributes
        lp.screenBrightness = value.coerceIn(0.02f, 1f)
        window.attributes = lp
    }

    private fun showPill(text: String) {
        handler.removeCallbacks(hidePillRunnable)
        b.gesturePill.text = text
        b.gesturePill.visibility = View.VISIBLE
    }

    private fun cancelDetector(ev: MotionEvent) {
        val c = MotionEvent.obtain(ev)
        c.action = MotionEvent.ACTION_CANCEL
        gestureDetector.onTouchEvent(c)
        c.recycle()
    }

    private val gestureDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                toggleControls()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (holdingSpeed || verticalActive) return true
                val exo = player ?: return true
                val left = e.x < b.gestureLayer.width / 2f
                if (left) {
                    exo.seekTo(PlayerControlsPolicy.seekBackward(exo.currentPosition))
                    b.seekLeftHint.visibility = View.VISIBLE
                    b.seekLeftHint.animate().alpha(1f).setDuration(0L).start()
                    handler.removeCallbacks(hideLeftSeekRunnable)
                    handler.postDelayed(hideLeftSeekRunnable, 650L)
                } else {
                    exo.seekTo(PlayerControlsPolicy.seekForward(exo.currentPosition, exo.duration))
                    b.seekRightHint.visibility = View.VISIBLE
                    b.seekRightHint.animate().alpha(1f).setDuration(0L).start()
                    handler.removeCallbacks(hideRightSeekRunnable)
                    handler.postDelayed(hideRightSeekRunnable, 650L)
                }
                if (controlsVisible) scheduleAutoHide()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (verticalActive || isInPictureInPictureModeCompat()) return
                val exo = player ?: return
                holdingSpeed = true
                speedBeforeHold = exo.playbackParameters.speed
                exo.playbackParameters = PlaybackParameters(PlayerControlsPolicy.HOLD_SPEED)
                b.speedHoldPill.text = getString(R.string.player_speed_hold)
                b.speedHoldPill.visibility = View.VISIBLE
            }
        })
    }

    private fun restoreHoldSpeed() {
        if (!holdingSpeed) return
        holdingSpeed = false
        player?.let { exo ->
            exo.playbackParameters = PlaybackParameters(speedBeforeHold)
            b.btnSpeed.text = "${speedBeforeHold}x"
            speeds.indexOf(speedBeforeHold).let { idx -> if (idx >= 0) speedIndex = idx }
        }
        b.speedHoldPill.visibility = View.GONE
    }

    private fun setupGestures() {
        b.gestureLayer.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    restoreHoldSpeed()
                    downX = ev.x
                    downY = ev.y
                    leftHalfSwipe = ev.x < b.gestureLayer.width / 2f
                    verticalActive = false
                    ignoreGestureSeq = false
                    startBrightness = currentBrightness()
                    startVolume = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
                    if (controlsVisible) {
                        // Keep overlays state clean; single tap still toggles them.
                    }
                }
            }

            // Detect a vertical-dominant drag on left half (brightness) or right half (volume).
            if (!ignoreGestureSeq && !holdingSpeed && ev.actionMasked == MotionEvent.ACTION_MOVE) {
                val dx = ev.x - downX
                val up = downY - ev.y
                if (kotlin.math.abs(up) > touchSlop && kotlin.math.abs(up) > kotlin.math.abs(dx) * 1.2f) {
                    verticalActive = true
                    ignoreGestureSeq = true
                    cancelDetector(ev)
                }
            }

            if (verticalActive) {
                if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
                    val up = downY - ev.y
                    val span = (b.gestureLayer.height.coerceAtLeast(360) * 0.55f)
                    if (leftHalfSwipe) {
                        val v = PlayerControlsPolicy.brightnessAfterDrag(startBrightness, up, span)
                        applyBrightness(v)
                        showPill(getString(R.string.player_brightness_label) + ": " + (v * 100f).roundToInt() + "%")
                    } else {
                        val am = audioManager
                        val maxVol = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
                        val vol = PlayerControlsPolicy.volumeAfterDrag(startVolume, maxVol, up, span)
                        runCatching { am?.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0) }
                        showPill(getString(R.string.player_volume_label) + ": " + (vol * 100f / maxVol).roundToInt() + "%")
                    }
                } else if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    verticalActive = false
                    handler.postDelayed(hidePillRunnable, 450L)
                }
            }

            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                restoreHoldSpeed()
                verticalActive = false
            }

            if (ignoreGestureSeq) {
                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    ignoreGestureSeq = false
                }
                return@setOnTouchListener true
            }

            gestureDetector.onTouchEvent(ev)
            true
        }
    }

    private fun enterPip() {
        restoreHoldSpeed()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            runCatching { enterPictureInPictureMode(params) }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        handler.removeCallbacks(autoHideRunnable)
        restoreHoldSpeed()
        if (isInPictureInPictureMode) {
            b.topBar.visibility = View.GONE
            b.bottomBar.visibility = View.GONE
            b.gestureLayer.visibility = View.GONE
            b.gesturePill.visibility = View.GONE
            b.seekLeftHint.visibility = View.GONE
            b.seekRightHint.visibility = View.GONE
        } else {
            b.gestureLayer.visibility = View.VISIBLE
            b.playerView.useController = false
            showControls()
            enterImmersive()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isInPictureInPictureModeCompat()) enterImmersive()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (player?.isPlaying == true && b.btnPip.visibility == View.VISIBLE) {
            enterPip()
        }
    }

    override fun onResume() {
        super.onResume()
        enterImmersive()
        player?.let { b.playerView.player = it }
    }

    override fun onStop() {
        super.onStop()
        restoreHoldSpeed()
        if (!isInPictureInPictureModeCompat()) {
            player?.pause()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player?.let { it.release() }
        player = null
        b.playerView.player = null
        super.onDestroy()
    }
}
