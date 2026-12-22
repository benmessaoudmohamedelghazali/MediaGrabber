package com.mediahub.grabber.next

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import com.mediahub.grabber.R
import kotlin.math.roundToInt

/** Shared visual helpers for the MediaGrabber Next alpha 4 shell (navy + pink from Designer.png). */
internal object NextUi {
    fun bg(c: Context): Int = c.getColor(R.color.next_bg)
    fun surface(c: Context): Int = c.getColor(R.color.next_surface)
    fun raised(c: Context): Int = c.getColor(R.color.next_raised)
    fun input(c: Context): Int = c.getColor(R.color.next_input)
    fun text(c: Context): Int = c.getColor(R.color.next_text)
    fun muted(c: Context): Int = c.getColor(R.color.next_muted)
    fun stroke(c: Context): Int = c.getColor(R.color.next_stroke)
    fun accentText(c: Context): Int = com.mediahub.grabber.AppColors.currentAccent()
    fun ctaText(c: Context): Int = c.getColor(R.color.cta_text)

    fun px(c: Context, dp: Float): Float = dp * c.resources.displayMetrics.density
    fun pxInt(c: Context, dp: Float): Int = px(c, dp).roundToInt().coerceAtLeast(0)

    fun tint(iv: ImageView, color: Int) {
        iv.setColorFilter(color, PorterDuff.Mode.SRC_IN)
    }

    fun untint(iv: ImageView) {
        iv.clearColorFilter()
    }

    fun rect(
        c: Context,
        fill: Int,
        radiusDp: Float = 18f,
        strokeColor: Int? = null,
        strokeDp: Float = 1f
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = px(c, radiusDp)
        setColor(fill)
        if (strokeColor != null && strokeDp > 0f) {
            setStroke(pxInt(c, strokeDp).coerceAtLeast(1), strokeColor)
        }
    }

    fun circle(c: Context, fill: Int, strokeColor: Int? = null, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            if (strokeColor != null && strokeDp > 0f) {
                setStroke(pxInt(c, strokeDp).coerceAtLeast(1), strokeColor)
            }
        }

    fun grad(
        c: Context,
        colors: IntArray,
        radiusDp: Float = 28f,
        orientation: GradientDrawable.Orientation = GradientDrawable.Orientation.LEFT_RIGHT,
        strokeColor: Int? = null
    ): GradientDrawable = GradientDrawable(orientation, colors).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = px(c, radiusDp)
        if (strokeColor != null) {
            setStroke(pxInt(c, 1f).coerceAtLeast(1), strokeColor)
        }
    }

    fun ripple(c: Context, content: Drawable, radiusDp: Float, rippleColor: Int): Drawable =
        RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(rippleColor, 56)),
            content,
            rect(c, Color.WHITE, radiusDp)
        )

    /** Accent-tinted pink hero gradient (deep rose -> warm pink) for CTA pills. */
    fun ctaColors(c: Context): IntArray {
        val accent = com.mediahub.grabber.AppColors.currentAccent()
        val night = com.mediahub.grabber.AppColors.isNight()
        val start = if (night) blend(accent, 0xFFE38AA8.toInt(), 0.25f) else accent
        val end = if (night) accent else blend(accent, 0xFF8E2A52.toInt(), 0.22f)
        return intArrayOf(start, end)
    }

    fun blend(a: Int, b: Int, ratio: Float): Int = ColorUtils.blendARGB(a, b, ratio.coerceIn(0f, 1f))

    fun fade(color: Int, alpha: Int): Int = ColorUtils.setAlphaComponent(color, alpha.coerceIn(0, 255))

    /** Parse "2.4MiB/s" / "1.2 MB/s" style values out of a job's speed string (e.g. "Downloading · 2.4MiB/s"). */
    private val speedRegex = Regex("""(\d+(?:[.,]\d+)?)\s*([KMGT])?i?B/s""", RegexOption.IGNORE_CASE)

    fun jobSpeedBps(jobSpeed: String): Double? {
        val m = speedRegex.find(jobSpeed) ?: return null
        val value = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2].uppercase()) {
            "K" -> 1024.0
            "M" -> 1024.0 * 1024.0
            "G" -> 1024.0 * 1024.0 * 1024.0
            "T" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
            else -> 1.0
        }
        return value * mult
    }

    fun shortSpeedText(jobSpeed: String): String {
        if (jobSpeed.isBlank()) return ""
        if (speedRegex.containsMatchIn(jobSpeed)) {
            return speedRegex.find(jobSpeed)!!.value
        }
        return jobSpeed.substringAfter('·').trim().ifBlank { jobSpeed }
    }

    fun formatBps(bps: Double): String {
        if (bps <= 0.0) return "0 KB/s"
        val units = listOf("B/s", "KB/s", "MB/s", "GB/s")
        var v = bps
        var i = 0
        while (v >= 1024 && i < units.lastIndex) {
            v /= 1024.0
            i++
        }
        return String.format(java.util.Locale.US, "%.1f %s", v, units[i])
    }
}
