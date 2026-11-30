package io.github.weicheng14159.einknfc.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils

/** Small text/shape helpers shared by the page renderers. Everything is pure black on white. */
internal object Draw {
    val REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val BOLD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    val CONDENSED: Typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    val CONDENSED_BOLD: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)

    fun text(size: Float, face: Typeface = REGULAR, color: Int = Color.BLACK) =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            typeface = face
            this.color = color
        }

    fun fill(color: Int = Color.BLACK) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }

    /** Wrapped, ellipsized text block. */
    fun layout(
        text: CharSequence,
        paint: TextPaint,
        width: Float,
        maxLines: Int = 1,
        align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    ): StaticLayout = StaticLayout.Builder
        .obtain(text, 0, text.length, paint, width.toInt().coerceAtLeast(1))
        .setAlignment(align)
        .setMaxLines(maxLines)
        .setEllipsize(TextUtils.TruncateAt.END)
        .setIncludePad(false)
        .build()

    /** Height actually used by the (possibly truncated) layout. */
    val StaticLayout.usedHeight: Float
        get() = if (lineCount == 0) 0f else getLineBottom(lineCount - 1).toFloat()

    fun Canvas.draw(layout: StaticLayout, x: Float, y: Float): Float {
        save()
        translate(x, y)
        layout.draw(this)
        restore()
        return layout.usedHeight
    }

    /** Single line of text whose top edge is at [top]. Returns the line height. */
    fun Canvas.line(text: String, x: Float, top: Float, paint: TextPaint, maxWidth: Float = Float.MAX_VALUE): Float {
        val shown = if (maxWidth == Float.MAX_VALUE) text
        else TextUtils.ellipsize(text, paint, maxWidth, TextUtils.TruncateAt.END).toString()
        val fm = paint.fontMetrics
        drawText(shown, x, top - fm.ascent, paint)
        return fm.descent - fm.ascent
    }

    fun lineHeight(paint: TextPaint): Float = paint.fontMetrics.let { it.descent - it.ascent }
}
