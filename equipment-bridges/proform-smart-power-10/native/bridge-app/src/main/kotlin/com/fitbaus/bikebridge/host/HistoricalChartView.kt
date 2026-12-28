// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import java.time.LocalDate
import java.util.Locale
import kotlin.math.max

internal data class HistoricalChartMark(val date: LocalDate, val value: Double, val secondary: Double = 0.0)

internal class HistoricalChartView(context: Context, marks: List<HistoricalChartMark>,
    private val unit: String, private val bars: Boolean = false) : View(context) {
    private val data = marks.sortedBy { it.date }.takeLast(if (bars) 52 else 120)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val blue = Color.rgb(118, 177, 236)
    private val amber = Color.rgb(224, 176, 99)
    private fun dp(value: Float): Float = value * density

    init {
        contentDescription = data.joinToString("; ") {
            "${it.date}: ${HistoryPresentation.number(it.value)} $unit" +
                if (bars && it.secondary > 0) ", additional reported duration ${HistoryPresentation.number(it.secondary)} $unit" else ""
        }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (data.isEmpty()) return
        val left = dp(54f)
        val right = width - dp(12f)
        val top = dp(13f)
        val bottom = height - dp(26f)
        if (right <= left || bottom <= top) return
        val low = data.minOf { it.value }
        val high = data.maxOf { it.value + if (bars) it.secondary else 0.0 }
        val padding = max(2.0, (high - low) * 0.1)
        val min = if (bars) 0.0 else low - padding
        val maximum = if (bars) max(1.0, high) else high + padding
        val first = data.first().date.toEpochDay()
        val last = data.last().date.toEpochDay()
        val span = max(1L, last - first)
        val barWidth = if (bars) minOf(dp(32f), (right - left) * 6f / max(7L, span + 7).toFloat()) else 0f
        fun x(day: Long): Float = if (last == first) (left + right) / 2
            else left + barWidth / 2 + (right - left - barWidth) * ((day - first).toDouble() / span).toFloat()
        fun y(value: Double): Float = bottom - (bottom - top) * ((value - min) / (maximum - min)).toFloat()
        paint.textSize = dp(11f)
        paint.strokeWidth = dp(1f)
        for (i in 0..2) {
            val value = min + (maximum - min) * i / 2
            val yy = y(value)
            paint.color = Color.rgb(64, 72, 81)
            canvas.drawLine(left, yy, right, yy, paint)
            paint.color = Color.LTGRAY
            paint.textAlign = Paint.Align.RIGHT
            canvas.drawText(String.format(Locale.US, "%.0f", value), left - dp(5f), yy + dp(4f), paint)
        }
        for (mark in data) {
            val xx = x(mark.date.toEpochDay())
            paint.color = blue
            if (bars) {
                canvas.drawRect(xx - barWidth / 2, y(mark.value), xx + barWidth / 2, y(0.0), paint)
                paint.color = amber
                canvas.drawRect(xx - barWidth / 2, y(mark.value + mark.secondary), xx + barWidth / 2, y(mark.value), paint)
            } else {
                canvas.drawCircle(xx, y(mark.value), dp(3.5f), paint)
            }
        }
        paint.color = Color.LTGRAY
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(data.first().date.toString(), left, height - dp(6f), paint)
        if (last != first) {
            paint.textAlign = Paint.Align.RIGHT
            canvas.drawText(data.last().date.toString(), right, height - dp(6f), paint)
        }
    }
}
