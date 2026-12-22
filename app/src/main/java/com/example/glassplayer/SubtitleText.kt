package com.example.glassplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.LightingColorFilter
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import kotlin.math.ceil

private const val BLACK = 0xFF000000.toInt()

/**
 * Subtitle text with a black border, drawn the same way for every colour.
 * Two separate layouts with their own fixed paints: a black stroke underneath and the
 * coloured fill on top, so [borderPx] pixels of black stay visible around the letters.
 */
class OutlinedSubtitleView(context: Context) : View(context) {
    private val strokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var strokeLayout: StaticLayout? = null
    private var fillLayout: StaticLayout? = null
    private var text: String = ""
    private var borderPx = 3f

    init {
        // phone-wide "dark mode for all apps" (MIUI etc.) would invert the black border to white
        if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
        // Keep the custom black outline independent from the device's forced-dark
        // implementation (some OEM skins also transform custom-drawn views).
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    fun set(text: CharSequence, sizePx: Float, typeface: Typeface, color: Int, borderPx: Float) {
        // Drop incoming character styling so cue/theme spans cannot recolour the outline.
        this.text = text.toString()
        this.borderPx = borderPx
        for (p in listOf(strokePaint, fillPaint)) {
            p.textSize = sizePx
            p.typeface = typeface
        }
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeJoin = Paint.Join.ROUND
        strokePaint.strokeWidth = borderPx * 2f   // half of the stroke is hidden under the fill
        strokePaint.color = BLACK
        // Force every non-transparent outline pixel to pure black, regardless of system theme.
        strokePaint.colorFilter = LightingColorFilter(0x000000, 0x000000)
        fillPaint.style = Paint.Style.FILL
        fillPaint.color = color
        requestLayout()
        invalidate()
    }

    private fun pad() = ceil(borderPx).toInt() + 2

    private fun build(paint: TextPaint, width: Int) =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.2f)
            .build()

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val mode = MeasureSpec.getMode(widthSpec)
        val avail = if (mode == MeasureSpec.UNSPECIFIED) 4096 else MeasureSpec.getSize(widthSpec)
        var inner = (avail - pad() * 2).coerceAtLeast(1)
        var fill = build(fillPaint, inner)
        var w = avail
        if (mode != MeasureSpec.EXACTLY) {
            // wrap the text: the view is only as wide as its longest line, so touches next to a
            // short subtitle still reach the video and subtitle dragging has an exact hit area
            var longest = 0f
            for (i in 0 until fill.lineCount) longest = maxOf(longest, fill.getLineWidth(i))
            val narrow = (ceil(longest).toInt() + 2).coerceIn(1, inner)
            if (narrow < inner) {
                inner = narrow
                fill = build(fillPaint, inner)
            }
            w = inner + pad() * 2
        }
        fillLayout = fill
        strokeLayout = if (borderPx > 0f) build(strokePaint, inner) else null
        setMeasuredDimension(w, fill.height + pad() * 2)
    }

    override fun onDraw(canvas: Canvas) {
        // Reassert fixed colour at draw time in case a device theme/OEM modifies the paint.
        strokePaint.color = BLACK
        strokePaint.colorFilter = LightingColorFilter(0x000000, 0x000000)
        canvas.translate(pad().toFloat(), pad().toFloat())
        strokeLayout?.draw(canvas)
        fillLayout?.draw(canvas)
    }
}
