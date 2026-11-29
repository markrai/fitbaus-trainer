package com.fitbaus.bikebridge.host.books

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ReplacementSpan
import kotlin.math.ceil

internal object BooksNotationText {
    fun render(text: String, overlays: List<BooksNotationOverlay>, width: Int): CharSequence {
        if (width <= 0 || overlays.isEmpty()) return text
        val result = SpannableString(text)
        for (overlay in overlays) {
            val span = overlay.span
            if (span.start < 0 || span.end > text.length || span.start >= span.end ||
                text.substring(span.start, span.end) != span.sourceText) continue
            result.setSpan(EquationSpan(overlay.bitmap, width), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return result
    }

    private class EquationSpan(private val bitmap: Bitmap, private val maxWidth: Int) : ReplacementSpan() {
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        private fun dimensions(paint: Paint): Pair<Float, Float> {
            val aspect = bitmap.width.toFloat() / bitmap.height
            val height = minOf(paint.textSize * if (aspect < 2f) 1.65f else 1.15f, maxWidth / aspect)
                .coerceAtLeast(1f)
            return minOf(maxWidth.toFloat(), height * aspect).coerceAtLeast(1f) to height
        }

        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int,
                             fm: Paint.FontMetricsInt?): Int {
            val (width, height) = dimensions(paint)
            if (fm != null) {
                val font = paint.fontMetricsInt
                val center = (font.ascent + font.descent) / 2f
                val upper = kotlin.math.floor(center - height / 2).toInt()
                val lower = ceil(center + height / 2).toInt()
                fm.ascent = minOf(font.ascent, upper)
                fm.descent = maxOf(font.descent, lower)
                fm.top = minOf(font.top, fm.ascent)
                fm.bottom = maxOf(font.bottom, fm.descent)
            }
            return ceil(width).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float,
                          top: Int, y: Int, bottom: Int, paint: Paint) {
            val (width, height) = dimensions(paint)
            val font = paint.fontMetricsInt
            val center = y + (font.ascent + font.descent) / 2f
            canvas.drawBitmap(bitmap, null, RectF(x, center - height / 2, x + width, center + height / 2), bitmapPaint)
        }
    }
}
