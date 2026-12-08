package com.mediahub.grabber.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.mediahub.grabber.R

/** Scrollable, labelled 48dp targets; no tiny icon-only destructive controls. */
class SelectionBar(ctx: Context, onEnter: () -> Unit, onAll: () -> Unit, onActions: () -> Unit, onDone: () -> Unit) : HorizontalScrollView(ctx) {
    private val line = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun control(label: Int, click: () -> Unit) = TextView(context).apply {
        text = context.getString(label); textSize = 13f; gravity = Gravity.CENTER
        minHeight = dp(48); setPadding(dp(12), dp(8), dp(12), dp(8)); setTextColor(context.getColor(R.color.text))
        setBackgroundResource(R.drawable.bg_pill); isFocusable = true; setOnClickListener { click() }
        line.addView(this, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
    }
    private val select = control(R.string.multi_select, onEnter)
    private val count = TextView(ctx).apply { setTextColor(ctx.getColor(R.color.accent)); setPadding(dp(8),0,dp(8),0) }
    private val all = control(R.string.multi_all, onAll)
    private val actions = control(R.string.media_actions, onActions)
    private val done = control(R.string.multi_done, onDone)
    init { isHorizontalScrollBarEnabled = false; line.addView(count, 1); addView(line); render(false, 0) }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    fun render(mode: Boolean, selected: Int) {
        select.visibility = if (mode) View.GONE else View.VISIBLE
        listOf(count, all, actions, done).forEach { it.visibility = if (mode) View.VISIBLE else View.GONE }
        count.text = context.getString(R.string.multi_count, selected)
        count.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        actions.isEnabled = selected > 0; actions.alpha = if (selected > 0) 1f else .45f
    }
}
