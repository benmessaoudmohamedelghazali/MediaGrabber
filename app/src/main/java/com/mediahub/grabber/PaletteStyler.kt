package com.mediahub.grabber

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton

/** Reapplies the selected palette to XML widgets whose tints use the app accent resources. */
object PaletteStyler {
    fun apply(root: View, context: Context, accent: Int, accent2: Int) {
        val baseAccent = context.getColor(R.color.accent)
        val baseAccent2 = context.getColor(R.color.accent2)

        fun recolor(list: ColorStateList?, onAccent: Int, onAccent2: Int): ColorStateList? {
            val color = list?.defaultColor ?: return list
            return when (color) {
                baseAccent -> ColorStateList.valueOf(onAccent)
                baseAccent2 -> ColorStateList.valueOf(onAccent2)
                else -> list
            }
        }

        fun visit(view: View) {
            when (view) {
                is TextView -> {
                    val current = view.textColors.defaultColor
                    when (current) {
                        baseAccent -> view.setTextColor(accent)
                        baseAccent2 -> view.setTextColor(accent2)
                    }
                    view.compoundDrawableTintList = recolor(view.compoundDrawableTintList, accent, accent2)
                    if (view is MaterialButton) {
                        view.backgroundTintList = recolor(view.backgroundTintList, accent, accent2)
                        view.strokeColor = recolor(view.strokeColor, accent, accent2)
                    }
                }
                is ImageView -> view.imageTintList = recolor(view.imageTintList, accent, accent2)
                is CompoundButton -> view.buttonTintList = recolor(view.buttonTintList, accent, accent2)
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) visit(view.getChildAt(index))
            }
        }
        visit(root)
    }
}
