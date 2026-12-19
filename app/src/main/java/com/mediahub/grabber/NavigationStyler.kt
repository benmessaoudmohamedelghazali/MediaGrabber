package com.mediahub.grabber

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.widget.TextView

/**
 * One navigation treatment for the main XML shell and the gallery activity.
 * Keeps the active pill, icon tint, typography and inactive color identical.
 */
object NavigationStyler {

    fun apply(tabs: List<TextView>, activeIndex: Int, context: Context, accent: Int) {
        val density = context.resources.displayMetrics.density
        val activeBackground = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(accent)
            cornerRadius = 22f * density
        }

        tabs.forEachIndexed { index, tab ->
            val active = index == activeIndex
            val color = if (active) android.graphics.Color.WHITE else context.getColor(R.color.muted)
            tab.compoundDrawableTintList = ColorStateList.valueOf(color)
            tab.setTextColor(color)
            tab.setTypeface(
                null,
                if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
            )
            tab.background = if (active) {
                activeBackground.constantState?.newDrawable()?.mutate() ?: activeBackground
            } else {
                null
            }
            tab.isSelected = active
        }
    }
}
