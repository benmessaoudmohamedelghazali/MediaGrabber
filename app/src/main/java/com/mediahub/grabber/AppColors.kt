package com.mediahub.grabber

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration

/**
 * Live accent-color controller.
 *
 * Holds the currently applied accent pair (resolved for the active night mode) and animates a
 * smooth ARGB transition from the old colors to the new ones whenever the palette changes. Views
 * register a listener and receive the interpolated accent + secondary color on every frame, so the
 * switch happens live (nav icons, switches, chips) instead of a hard cut.
 *
 * Lifecycle: a listener captures its host Activity, so callers MUST unregister in `onDestroy`
 * ([register] returns the same instance it stored to make that easy). Animators are cancelled
 * before a new run and on [release].
 */
object AppColors {

    /** Fallback values mirror the default (Crimson) palette so the controller is valid before init. */
    private object Defaults {
        const val ACCENT = 0xFFE0392B.toInt()
        const val ACCENT2 = 0xFFFF6B5E.toInt()
        const val GRADIENT_START = 0xFFE0392B.toInt()
        const val GRADIENT_END = 0xFFFF6B5E.toInt()
    }

    private var accent = Defaults.ACCENT
    private var accent2 = Defaults.ACCENT2
    private var gradientStart = Defaults.GRADIENT_START
    private var gradientEnd = Defaults.GRADIENT_END
    private var night = true

    private val listeners = mutableListOf<(Int, Int) -> Unit>()
    private val animators = mutableListOf<ValueAnimator>()

    fun currentAccent(): Int = accent
    fun currentAccent2(): Int = accent2
    fun currentGradient(): Pair<Int, Int> = gradientStart to gradientEnd
    fun isNight(): Boolean = night

    /** Load the persisted palette and apply it immediately (no animation on init). */
    fun init(ctx: Context) {
        night = isNightMode(ctx)
        applyPalette(PalettePrefs.selected(ctx), ctx, animate = false)
    }

    /**
     * Registers a listener and returns it, so the caller can hold the exact reference and pass it
     * back to [unregister] in `onDestroy`. The listener fires immediately with the current colors.
     */
    fun register(listener: (Int, Int) -> Unit): (Int, Int) -> Unit {
        if (listener !in listeners) listeners.add(listener)
        listener(accent, accent2)
        return listener
    }

    fun unregister(listener: (Int, Int) -> Unit) {
        listeners.remove(listener)
    }

    /** Cancels running transitions and drops every listener (used when the process UI tears down). */
    fun release() {
        animators.forEach { it.cancel() }
        animators.clear()
        listeners.clear()
    }

    /**
     * Apply a palette, animating a smooth transition from the current colors to the new ones.
     * The colors are resolved for the active night mode first; a light-theme switch therefore
     * lands on the palette's AA-safe light pair instead of a bright color on a pale background.
     */
    fun applyPalette(p: Palette, ctx: Context, animate: Boolean) {
        night = isNightMode(ctx)
        val targetAccent = p.accentFor(night)
        val targetAccent2 = p.accent2For(night)
        val targetStart = if (night) p.gradientStart else p.accentLight
        val targetEnd = if (night) p.gradientEnd else p.accent2Light

        animators.forEach { it.cancel() }
        animators.clear()

        if (!animate) {
            accent = targetAccent
            accent2 = targetAccent2
            gradientStart = targetStart
            gradientEnd = targetEnd
            notifyListeners()
            return
        }

        animators += animatorOf(accent, targetAccent) { accent = it; notifyListeners() }
        animators += animatorOf(accent2, targetAccent2) { accent2 = it; notifyListeners() }
        animators += animatorOf(gradientStart, targetStart) { gradientStart = it }
        animators += animatorOf(gradientEnd, targetEnd) { gradientEnd = it }
        animators.forEach { it.start() }
    }

    private fun animatorOf(from: Int, to: Int, onFrame: (Int) -> Unit): ValueAnimator =
        ValueAnimator.ofArgb(from, to).apply {
            duration = 420L
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { onFrame(it.animatedValue as Int) }
        }

    private fun notifyListeners() {
        // Iterate a snapshot: a listener may unregister itself from inside the callback.
        listeners.toList().forEach { it(accent, accent2) }
    }

    private fun isNightMode(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** Convert an ARGB int to a hex string, handy for dynamic gradients/glows. */
    fun hex(color: Int): String = String.format("#%08X", color)

    /** Build a translucent version of a color (alpha 0..255). */
    fun withAlpha(color: Int, alpha: Int): Int = (alpha shl 24) or (color and 0x00FFFFFF)

    /** Resolve a palette color as a gradient pair (start, end). */
    fun gradientColors(): IntArray = intArrayOf(gradientStart, gradientEnd)
}
