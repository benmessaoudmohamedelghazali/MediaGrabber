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
        view.alpha = 0f
        view.translationY = 18f
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(320L)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .start()
    }
}
