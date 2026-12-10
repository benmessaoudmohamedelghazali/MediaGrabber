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
     */
    fun applyBackdropBlur(view: View, radiusPx: Float = 42f) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(
                RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
            )
        }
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
 * Fluid, finger-following glass navigation bar (Apple liquid-glass style).
 *
 * The bottom pill translates smoothly with the finger while dragging, then
 * springs back to rest and "drops" onto the nearest section — so the motion
 * always follows the swipe direction. A tap (no drag) is left untouched so the
 * normal press-spring + click handling still works.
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
    private val maxOffset: Float get() = tabWidth * 1.4f

    fun setCurrent(index: Int) { current = index.coerceIn(0, tabs.size - 1) }

    @SuppressLint("ClickableViewAccessibility")
    fun attach() {
        container.setOnTouchListener { v, event ->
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
                    offsetX = dx.coerceIn(-maxOffset, maxOffset)
                    v.translationX = offsetX
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = dragging
                    if (dragging) {
                        // Dragging right pulls the next section in; dragging left
                        // pulls the previous one. Snap to the section reached.
                        val steps = (offsetX / tabWidth).roundToInt()
                        val target = (current + steps).coerceIn(0, tabs.size - 1)
                        v.animate()
                            .translationX(0f)
                            .setDuration(280L)
                            .setInterpolator(OvershootInterpolator(1.5f))
                            .start()
                        offsetX = 0f
                        dragging = false
                        if (target != current) onStep(target)
                    }
                    dragging = false
                    return wasDragging
                }
            }
            dragging
        }
    }
}
