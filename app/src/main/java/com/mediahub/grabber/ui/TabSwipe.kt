package com.mediahub.grabber.ui

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.SeekBar
import com.mediahub.grabber.TabNavigation

/** Observes dispatch without stealing vertical scroll, system-edge/back, text or website gestures. */
class TabSwipe(private val root: View, private val enabled: () -> Boolean = { true },
               private val onStep: (Int, Float, Float) -> Unit) {
    private var x = 0f; private var y = 0f
    private var eligible = false; private var captured = false; private var step = 0
    fun dispatch(event: MotionEvent, child: (MotionEvent) -> Boolean): Boolean {
        val density = root.resources.displayMetrics.density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x = event.rawX; y = event.rawY; captured = false; step = 0
                val location = IntArray(2); root.getLocationOnScreen(location)
                eligible = enabled() && x > location[0] + 24*density && x < location[0]+root.width-24*density && !blocked(root,x,y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                eligible = false
                // Once the child received CANCEL, keep consuming this gesture until all fingers lift.
                if (captured) return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX-x; val dy = event.rawY-y
                if (!captured && kotlin.math.abs(dy) > 24*density && kotlin.math.abs(dy) > kotlin.math.abs(dx)) eligible=false
                if (eligible && event.pointerCount == 1 && !captured) {
                    step = TabNavigation.swipe(dx,dy,density,root.layoutDirection==View.LAYOUT_DIRECTION_RTL)
                    if (step != 0) {
                        captured = true
                        val cancel = MotionEvent.obtain(event); cancel.action=MotionEvent.ACTION_CANCEL
                        child(cancel); cancel.recycle()
                    }
                }
                if (captured) return true
            }
            MotionEvent.ACTION_UP -> {
                if (captured) {
                    val endStep = TabNavigation.swipe(event.rawX-x, event.rawY-y, density, root.layoutDirection==View.LAYOUT_DIRECTION_RTL)
                    if (eligible && enabled() && endStep == step) onStep(step,x,y)
                    captured=false;eligible=false;return true
                }
                eligible=false
            }
            MotionEvent.ACTION_CANCEL -> { val handled=captured; captured=false;eligible=false; if(handled) return true }
        }
        if (captured) return true
        return child(event)
    }
    private fun blocked(view: View, rawX: Float, rawY: Float): Boolean {
        if (!hit(view,rawX,rawY)) return false
        // WebView is intentionally NOT blocked: horizontal swipes on the browser
        // switch tabs, while vertical scrolling still passes through because
        // TabSwipe only captures horizontal-dominant gestures.
        if (view is EditText || view is HorizontalScrollView || view is SeekBar) return true
        if (view is ViewGroup) for (i in view.childCount-1 downTo 0) {
            val v=view.getChildAt(i)
            if (v.visibility==View.VISIBLE && hit(v,rawX,rawY)) return blocked(v,rawX,rawY)
        }
        return false
    }
    companion object {
        fun hit(view: View, x: Float, y: Float): Boolean {
            val loc=IntArray(2);view.getLocationOnScreen(loc)
            return view.visibility==View.VISIBLE && x>=loc[0] && x<loc[0]+view.width && y>=loc[1] && y<loc[1]+view.height
        }
    }
}
