// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.TypedValue
import android.view.View
import com.fitbaus.workout.WorkoutMetric

internal class HistoryRecoveryView(context: Context, private val recovery: HistoryRecovery) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
    }
    private val points = (recovery.points + listOfNotNull(recovery.baseline) +
        recovery.readings.map { it.observation }).distinctBy { it.second }.sortedBy { it.second }

    init {
        contentDescription = (listOf("Heart rate recovery chart") + recovery.readings.map {
            "${it.targetSecond / 60} minute recovery: " +
                HistoryPresentation.observationLabel(WorkoutMetric.HR, kotlin.math.abs(it.drop)) +
                if (it.drop < 0) " increase" else if (it.drop > 0) " decrease" else " unchanged"
        }).joinToString(". ")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (points.isEmpty() || width <= 0 || height <= 0) return
        val left = 8f
        val right = width - 8f
        val font = textPaint.fontMetrics
        val lineHeight = font.descent - font.ascent
        val top = lineHeight + 12f
        val bottom = height - lineHeight - 10f
        if (right <= left || bottom <= top) return
        val start = minOf(0L, points.first().second)
        val end = maxOf(120L, points.last().second)
        val min = points.minOf { it.bpm }
        val max = points.maxOf { it.bpm }
        val low = min - 3.0
        val high = max + 3.0
        fun x(second: Long): Float = left + ((second - start).toDouble() / (end - start)).toFloat() * (right - left)
        fun y(bpm: Double): Float = bottom - ((bpm - low) / (high - low)).toFloat() * (bottom - top)
        paint.color = Color.DKGRAY
        paint.strokeWidth = 1f
        canvas.drawLine(left, bottom, right, bottom, paint)
        for (second in listOf(0L, 60L, 120L)) {
            val tickX = x(second)
            canvas.drawLine(tickX, top, tickX, bottom, paint)
            val caption = "${second / 60}:00"
            val textWidth = textPaint.measureText(caption)
            val textX = (tickX - textWidth / 2).coerceIn(left, (right - textWidth).coerceAtLeast(left))
            canvas.drawText(caption, textX, bottom + 5f - font.ascent, textPaint)
        }
        paint.color = Color.rgb(255, 100, 100)
        paint.strokeWidth = 2f
        var previous: RecoveryObservation? = null
        for (point in points) {
            val prior = previous
            if (prior != null && point.second - prior.second <= if (recovery.trace) 60L else 5L) {
                canvas.drawLine(x(prior.second), y(prior.bpm), x(point.second), y(point.bpm), paint)
            }
            canvas.drawCircle(x(point.second), y(point.bpm), 2f, paint)
            previous = point
        }
        val markers = listOfNotNull(recovery.baseline) + recovery.readings.map { it.observation }
        for (point in markers.distinctBy { it.second }) {
            val px = x(point.second)
            val py = y(point.bpm)
            canvas.drawCircle(px, py, 4f, paint)
            val text = HistoryPresentation.observationLabel(WorkoutMetric.HR, point.bpm)
            val textWidth = textPaint.measureText(text)
            val labelX = (if (px + 6f + textWidth <= right) px + 6f else px - 6f - textWidth)
                .coerceIn(left, (right - textWidth).coerceAtLeast(left))
            canvas.drawText(text, labelX, py - 5f - font.descent, textPaint)
        }
    }
}
