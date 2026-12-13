package com.mediahub.grabber.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Liquid Glass Design System Helpers.
 *
 * Provides:
 * - Edge-to-edge translucent system bars with safe WindowInsets padding.
 * - Hardware-accelerated backdrop blur via RenderEffect on Android 12+ (API 31+)
 *   with graceful translucent glass fallback on Android 11 (API 30).
 * - Tactile spring press physics and subtle haptics for every glass pill/card.
 */
object LiquidGlass {
    @Volatile private var cachedLowRam: Boolean? = null
    @Volatile private var lastPowerCheckMs = 0L
    @Volatile private var cachedPowerSave = false

    fun motionAllowed(view: View): Boolean {
        val ctx = view.context.applicationContext
        if (ctx.getSharedPreferences("motion", android.content.Context.MODE_PRIVATE).getBoolean("reduce", false)) return false
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return false
        val lowRam = cachedLowRam ?: (ctx.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true).also { cachedLowRam = it }
        if (lowRam) return false
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPowerCheckMs > 5_000L) {
            lastPowerCheckMs = now
            cachedPowerSave = ctx.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode == true
        }
        return !cachedPowerSave
    }


    fun gradientPill(
        ctx: android.content.Context,
        startColor: Int,
        endColor: Int,
        radiusDp: Float = 28f,
        strokeColor: Int = 0x33FFFFFF
    ): android.graphics.drawable.GradientDrawable {
        val d = ctx.resources.displayMetrics.density
        return android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(startColor, endColor)
        ).apply {
            cornerRadius = radiusDp * d
            setStroke((1 * d).toInt().coerceAtLeast(1), strokeColor)
        }
    }

    fun enableEdgeToEdge(activity: Activity, rootView: View) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        val light = (activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) != android.content.res.Configuration.UI_MODE_NIGHT_YES
        val controller = androidx.core.view.WindowInsetsControllerCompat(activity.window, rootView)
        val videoPlayer = activity is PlayerActivity
        controller.isAppearanceLightStatusBars = light && !videoPlayer
        controller.isAppearanceLightNavigationBars = light && !videoPlayer
        val baseLeft = rootView.paddingLeft
        val baseTop = rootView.paddingTop
        val baseRight = rootView.paddingRight
        val baseBottom = rootView.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(
                baseLeft + bars.left,
                baseTop + bars.top,
                baseRight + bars.right,
                baseBottom + bars.bottom
            )
            insets
        }
    }

    /**
     * Applies real GPU RenderEffect blur on Android 12+ (API 31+) to background
     * ambient layers so foreground glass cards sit over genuine frosted depth.
     *
     * CONTRACT — pass a purely decorative layer only (aurora backdrop, gradient scrim,
     * image-only diffusion layer). RenderEffect blurs the *entire subtree* of a ViewGroup, so
     * blurring a container that holds text, icons, chips or an EditText smears that content.
     * That was the v3.9.1 regression on Home (PR #14); guarded twice since v3.9.2:
     *  - at runtime by [hostsTextualContent], which refuses the effect and logs;
     *  - at review time by `scripts/liquid_glass_test.py`, which fails CI when a text-bearing
     *    binding is passed here.
     */
    fun applyBackdropBlur(view: View, radiusPx: Float = 42f) {
        if (hostsTextualContent(view)) {
            val name = if (view.id != View.NO_ID) {
                runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
            } else null
            android.util.Log.w(
                "LiquidGlass",
                "Refusing backdrop blur on ${name ?: view.javaClass.simpleName}: " +
                    "the view hosts text/icons and RenderEffect would smear them."
            )
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(
                RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
            )
        }
    }

    /** True when [view] is, or contains, any text-bearing widget. */
    private fun hostsTextualContent(view: View): Boolean {
        if (view is android.widget.TextView) return true
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) {
                if (hostsTextualContent(view.getChildAt(index))) return true
            }
        }
        return false
    }

    /**
     * Attaches Apple/iOS-style tactile spring compression (0.96x) + overshoot
     * release + subtle haptic tick to any interactive glass surface.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachPressSpring(vararg views: View) {
        for (view in views) {
            view.setOnTouchListener { v, event ->
                if (!motionAllowed(v)) {
                    v.animate().cancel(); v.scaleX = 1f; v.scaleY = 1f; v.alpha = 1f
                    return@setOnTouchListener false
                }
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        v.animate()
                            .scaleX(0.96f)
                            .scaleY(0.96f)
                            .alpha(0.90f)
                            .setDuration(90L)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(220L)
                            .setInterpolator(OvershootInterpolator(1.6f))
                            .start()
                    }
                }
                false
            }
        }
    }

    fun entranceFadeSlide(view: View, delayMs: Long = 0L) {
        view.animate().cancel()
        if (!motionAllowed(view)) { view.alpha = 1f; view.translationY = 0f; return }
        view.alpha = 0f
        view.translationY = 8f * view.resources.displayMetrics.density
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .start()
    }

    /**
     * Adds a ripple clipped to the view's corner radius, layered over its existing card
     * background. The mask is a rounded shape so the ripple never bleeds past `r_card`/`r_pill`.
     * No-op when motion is gated off, so reduced-motion devices keep the plain surface.
     *
     * Composes with [attachPressSpring] (scale + haptics) rather than replacing it.
     */
    fun attachCardRipple(view: View, radiusDp: Float = 20f) {
        if (!motionAllowed(view)) return
        if (view.background is android.graphics.drawable.RippleDrawable) return
        val density = view.resources.displayMetrics.density
        val mask = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            setCornerRadius(radiusDp * density)
        }
        val base = view.background
        val ripple = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33FFFFFF), base, mask
        )
        view.background = ripple
    }
}

/**
 * Fluid glass navigation gesture (Apple liquid-glass style).
 *
 * A horizontal drag across the nav switches to the section reached; a tap is left untouched so the
 * normal press-spring + click handling still works. The bar itself is **not** translated any more:
 * moving the whole capsule slid it off-screen mid-drag (v3.9.2 fix), so the drag now gives tactile
 * scale feedback and the section snaps on release.
 *
 * Direction is resolved by the pure [com.mediahub.grabber.TabNavigation.navDragStep] so the sign
 * convention (the finger travels with the content: dragging right reveals the *previous* section)
 * is fixed in one place and unit tested, never re-derived here. RTL mirrors the step. Drag targets
 * are restricted to real pager pages — [dragTargets] excludes tap-only surfaces (Gallery) so a
 * drag can never launch one or jump across it. Rubber-band resistance is applied at the first/last
 * drag target so the user sees the boundary instead of the offset being silently swallowed.
 *
 * Respects the app-wide motion policy via [LiquidGlass.motionAllowed] (reduced motion, low-RAM and
 * battery-saver devices get no scale animation, only the section switch).
 */
class LiquidNavBar(
    private val container: View,
    private val tabs: List<View>,
    private val onStep: (Int) -> Unit,
    private val dragTargets: Set<Int> = tabs.indices.toSet()
) {
    private var startX = 0f
    private var dragging = false
    private var offsetX = 0f
    private var current = 0
    private val tabWidth: Float get() = (container.width.coerceAtLeast(1) / tabs.size.coerceAtLeast(1)).toFloat()
    private val rtl: Boolean get() = container.layoutDirection == View.LAYOUT_DIRECTION_RTL

    /** Ordered drag targets — Gallery (tap-only) is excluded so a drag can never launch it. */
    private val targets: List<Int> get() = dragTargets.toList().sorted()

    fun setCurrent(index: Int) { current = index.coerceIn(0, tabs.size - 1) }

    /** Nearest drag target to [current], so a stale index snaps onto a real pager page. */
    private fun resolveCurrent(): Int =
        com.mediahub.grabber.TabNavigation.resolveNearestTarget(current, targets)

    @SuppressLint("ClickableViewAccessibility")
    fun attach() {
        var consumed = false
        container.setOnTouchListener { v, event ->
            consumed = false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    offsetX = 0f
                    dragging = false
                    v.animate().cancel()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    if (!dragging && kotlin.math.abs(dx) > 10f) dragging = true
                    offsetX = dx
                    if (dragging && LiquidGlass.motionAllowed(v)) {
                        val t = targets
                        val first = t.firstOrNull() ?: 0
                        val last = t.lastOrNull() ?: 0
                        val cur = resolveCurrent()
                        // Rubber-band: at the ends the scale compresses instead of jumping past.
                        // dx > 0 is a rightward drag, and rightward means "previous" (see
                        // navDragStep). So over-dragging past the first target is dx > 0 and past
                        // the last target is dx < 0. The inverse resisted only the *valid*
                        // direction and never the ends, so nothing actually felt rubber-banded.
                        val atFirst = cur == first && dx > 0f
                        val atLast = cur == last && dx < 0f
                        val resist = if (atFirst || atLast) 0.4f else 1f
                        val mag = (kotlin.math.abs(dx) / tabWidth).coerceIn(0f, 1f) * resist
                        v.scaleX = 1f - (0.02f * mag)
                        v.scaleY = v.scaleX
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = dragging
                    if (dragging) {
                        // Pure, unit-tested direction maths: right => previous, RTL mirrored.
                        val step = com.mediahub.grabber.TabNavigation.navDragStep(offsetX, tabWidth, rtl)
                        val cur = resolveCurrent()
                        // Step by position in the sorted target list so an excluded index
                        // (Gallery = 2) is stepped *over*, not treated as a neighbour.
                        val target = com.mediahub.grabber.TabNavigation.stepTarget(cur, step, targets)
                        if (LiquidGlass.motionAllowed(v)) {
                            v.animate()
                                .scaleX(1f).scaleY(1f)
                                .setDuration(180L)
                                .setInterpolator(OvershootInterpolator(1.4f))
                                .start()
                        } else {
                            v.scaleX = 1f; v.scaleY = 1f
                        }
                        offsetX = 0f
                        if (target != cur) onStep(target)
                    }
                    dragging = false
                    consumed = wasDragging
                }
            }
            consumed
        }
    }
}
