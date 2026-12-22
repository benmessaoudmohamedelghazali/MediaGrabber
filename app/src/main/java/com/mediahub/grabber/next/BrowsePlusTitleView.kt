package com.mediahub.grabber.next

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView
import com.mediahub.grabber.AppColors

/**
 * Custom wordmark for the Browse start screen: "Browse+" drawn as gradient text art in the
 * active app palette, with a soft accent glow and a tilted signature "+" accent.
 */
class BrowsePlusTitleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private val word = "Browse"
    private val plus = "+"
    private var measuredWordWidth = 0f
    private var measuredPlusWidth = 0f

    init {
        typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        setSingleLine(true)
        includeFontPadding = false
        letterSpacing = 0.02f
        gravity = android.view.Gravity.CENTER
    }

    private fun preparePaint() {
        paint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        measuredWordWidth = paint.measureText(word)
        measuredPlusWidth = paint.measureText(plus)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Measure plain word widths; shaders only apply during drawing.
        paint.shader = null
        preparePaint()
        val gap = NextUi.px(context, 6f)
        val w = measuredWordWidth + gap + measuredPlusWidth + paddingLeft + paddingRight
        val fm = paint.fontMetrics
        val h = (fm.descent - fm.ascent) + paddingTop + paddingBottom + NextUi.px(context, 10f)
        setMeasuredDimension(
            resolveSize(w.toInt(), widthMeasureSpec),
            resolveSize(h.toInt(), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        preparePaint()
        val gap = NextUi.px(context, 6f)
        val totalW = measuredWordWidth + gap + measuredPlusWidth
        val startX = (width - totalW) / 2f
        val fm = paint.fontMetrics
        val baseline = height / 2f - (fm.top + fm.bottom) / 2f

        val accent = AppColors.currentAccent()
        val accent2 = AppColors.currentAccent2()
        val gPair = AppColors.currentGradient()
        val dark = AppColors.isNight()

        // Gradient "Browse" with a soft palette-colored glow behind it.
        paint.setShadowLayer(
            NextUi.px(context, 14f),
            0f,
            NextUi.px(context, 2f),
            if (dark) NextUi.fade(accent, 90) else NextUi.fade(accent, 52)
        )
        paint.shader = LinearGradient(
            startX,
            baseline - NextUi.px(context, 34f),
            startX + measuredWordWidth,
            baseline,
            intArrayOf(
                if (dark) gPair.first else accent,
                accent2,
                if (dark) gPair.second else accent
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.alpha = 255
        canvas.drawText(word, startX, baseline, paint)
        paint.shader = null

        // Tilted "+" accent in the vivid primary accent color.
        paint.setShadowLayer(
            NextUi.px(context, 10f),
            0f,
            0f,
            if (dark) NextUi.fade(accent, 110) else NextUi.fade(accent, 60)
        )
        val plusCx = startX + measuredWordWidth + gap + measuredPlusWidth / 2f
        val plusCy = baseline - NextUi.px(context, 15f)
        canvas.save()
        canvas.rotate(-10f, plusCx, plusCy)
        paint.color = accent
        canvas.drawText(plus, startX + measuredWordWidth + gap, baseline, paint)
        canvas.restore()
        paint.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        paint.alpha = 255
    }
}
