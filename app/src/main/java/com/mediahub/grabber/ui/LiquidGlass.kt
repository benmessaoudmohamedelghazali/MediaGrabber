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
import kotlin.math.roundToInt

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
    fun motionAllowed(view: View): Boolean {
        val ctx = view.context
        if (ctx.getSharedPreferences("motion", android.content.Context.MODE_PRIVATE).getBoolean("reduce", false)) return false
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return false
        if (ctx.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true) return false
        if (ctx.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode == true) return false
        return true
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
}

/**
 * Fluid glass navigation gesture (Apple liquid-glass style).
 *
 * A horizontal drag across the nav switches to the section reached; a tap is left untouched so the
 * normal press-spring + click handling still works. The bar itself is **not** translated any more:
 * moving the whole capsule slid it off-screen mid-drag (v3.9.2 fix), so the drag now gives tactile
 * scale feedback and the section snaps on release.
 *
 * Respects the app-wide motion policy via [LiquidGlass.motionAllowed] (reduced motion, low-RAM and
 * battery-saver devices get no scale animation, only the section switch).
 */
class LiquidNavBar(
    private val container: View,
    private val tabs: List<View>,
    private val onStep: (Int) -> Unit
) {
    private var startX = 0f
    private var dragging = false
    private var offsetX = 0f
    private var current = 0
    private val tabWidth: Float get() = (container.width.coerceAtLeast(1) / tabs.size.coerceAtLeast(1)).toFloat()

    fun setCurrent(index: Int) { current = index.coerceIn(0, tabs.size - 1) }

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
                        v.scaleX = 1f - (0.02f * (kotlin.math.abs(dx) / tabWidth).coerceIn(0f, 1f))
                        v.scaleY = v.scaleX
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = dragging
                    if (dragging) {
                        val steps = (offsetX / tabWidth).roundToInt()
                        val target = (current + steps).coerceIn(0, tabs.size - 1)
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
                        if (target != current) onStep(target)
                    }
                    dragging = false
                    consumed = wasDragging
                }
            }
            consumed
        }
    }
}
