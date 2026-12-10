package com.mediahub.grabber

import android.animation.ValueAnimator
import android.content.Context

/**
 * Live accent-color controller.
 *
 * Holds the currently applied [Palette] and animates a smooth ARGB gradient
 * transition from the old accent to the new one whenever the palette changes.
 * Views register a listener and receive the interpolated accent + secondary
 * color on every animation frame, so the color switch happens live across the
 * whole app (nav, switches, chips, aurora glow) instead of a hard cut.
 */
object AppColors {

    private var accent = Palettes.DEFAULT_ACCENT
    private var accent2 = Palettes.DEFAULT_ACCENT2
    private var gradientStart = Palettes.DEFAULT_GRADIENT_START
    private var gradientEnd = Palettes.DEFAULT_GRADIENT_END

    private val listeners = mutableListOf<(Int, Int) -> Unit>()
    private var animator: ValueAnimator? = null

    /** Defaults mirror the Crimson palette so the controller is valid before init. */
    object Palettes {
        const val DEFAULT_ACCENT = 0xFFE0392B.toInt()
        const val DEFAULT_ACCENT2 = 0xFFFF6B5E.toInt()
        const val DEFAULT_GRADIENT_START = 0xFFE0392B.toInt()
        const val DEFAULT_GRADIENT_END = 0xFFFF6B5E.toInt()
    }

    fun currentAccent(): Int = accent
    fun currentAccent2(): Int = accent2
    fun currentGradient(): Pair<Int, Int> = gradientStart to gradientEnd

    /** Load the persisted palette and apply it immediately (no animation on init). */
    fun init(ctx: Context) {
        val p = PalettePrefs.selected(ctx)
        accent = p.accent
        accent2 = p.accent2
        gradientStart = p.gradientStart
        gradientEnd = p.gradientEnd
    }

    fun register(listener: (Int, Int) -> Unit) {
        if (listener !in listeners) listeners.add(listener)
        listener(accent, accent2)
    }

    fun unregister(listener: (Int, Int) -> Unit) {
        listeners.remove(listener)
    }

    /**
     * Apply a palette, animating a smooth gradient from the current accent to
     * the new one. The interpolated color is pushed to every registered view on
     * each frame, producing a live, fluid color switch.
     */
    fun applyPalette(p: Palette, ctx: Context, animate: Boolean) {
        val fromAccent = accent
        val fromAccent2 = accent2
        val fromStart = gradientStart
        val fromEnd = gradientEnd

        animator?.cancel()

        if (!animate) {
            accent = p.accent; accent2 = p.accent2
            gradientStart = p.gradientStart; gradientEnd = p.gradientEnd
            notifyAll()
            return
        }

        val a = ValueAnimator.ofInt(fromAccent, p.accent).apply {
            duration = 420L
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { accent = it.animatedValue as Int; notifyAll() }
        }
        val a2 = ValueAnimator.ofInt(fromAccent2, p.accent2).apply {
            duration = 420L
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { accent2 = it.animatedValue as Int; notifyAll() }
        }
        val gs = ValueAnimator.ofInt(fromStart, p.gradientStart).apply {
            duration = 420L
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { gradientStart = it.animatedValue as Int }
        }
        val ge = ValueAnimator.ofInt(fromEnd, p.gradientEnd).apply {
            duration = 420L
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { gradientEnd = it.animatedValue as Int }
        }
        animator = a
        a.start(); a2.start(); gs.start(); ge.start()
    }

    private fun notifyAll() {
        listeners.forEach { it(accent, accent2) }
    }

    /** Convert an ARGB int to a hex string, handy for dynamic gradients/glows. */
    fun hex(color: Int): String = String.format("#%08X", color)

    /** Build a translucent version of a color (alpha 0..255). */
    fun withAlpha(color: Int, alpha: Int): Int = (alpha shl 24) or (color and 0x00FFFFFF)

    /** Resolve a palette color as a gradient pair (start, end). */
    fun gradientColors(): IntArray = intArrayOf(gradientStart, gradientEnd)
}
