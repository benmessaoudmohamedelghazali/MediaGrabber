package com.mediahub.grabber.ui

/**
 * Pure gesture/seek policy for the built-in media player (JVM-only so unit tests can lock exact behavior).
 */
object PlayerControlsPolicy {
    const val SEEK_STEP_MS: Long = 10_000L
    const val HOLD_SPEED: Float = 2.0f
    val SPEED_OPTIONS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    fun seekBackward(currentMs: Long): Long = (currentMs - SEEK_STEP_MS).coerceAtLeast(0L)

    fun seekForward(currentMs: Long, durationMs: Long): Long {
        val target = if (currentMs > Long.MAX_VALUE - SEEK_STEP_MS) Long.MAX_VALUE else currentMs + SEEK_STEP_MS
        return if (durationMs > 0L) minOf(target, durationMs) else target
    }

    fun isVerticalSwipe(dx: Float, dy: Float): Boolean = kotlin.math.abs(dy) > kotlin.math.abs(dx)

    fun formatTime(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L)) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

    /** [upPx] is positive when dragging upward (startY - currentY). [fullRangePx] is travel for a 1.0 swing. */
    fun brightnessAfterDrag(startBrightness: Float, upPx: Float, fullRangePx: Float): Float {
        val span = fullRangePx.coerceAtLeast(1f)
        val base = startBrightness.coerceIn(0.02f, 1.0f)
        return (base + upPx / span).coerceIn(0.02f, 1.0f)
    }

    fun volumeAfterDrag(startVolume: Int, maxVolume: Int, upPx: Float, fullRangePx: Float): Int {
        val max = maxVolume.coerceAtLeast(1)
        val span = fullRangePx.coerceAtLeast(1f)
        val raw = startVolume.coerceIn(0, max) + (upPx / span) * max
        return kotlin.math.round(raw).toInt().coerceIn(0, max)
    }
}
