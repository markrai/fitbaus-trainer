// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

internal class WorkoutProgressView(context: Context) : LinearLayout(context) {
    private val bar = TimelineBar(context)
    private val legend = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
    }
    private var categories = emptyList<WorkoutTimelineKind>()

    init {
        orientation = VERTICAL
        visibility = GONE
        addView(bar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12)))
        addView(legend, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
    }

    fun bind(timeline: WorkoutTimeline?) {
        visibility = if (timeline == null) GONE else VISIBLE
        bar.bind(timeline)
        val next = timeline?.legend.orEmpty()
        if (categories == next) return
        categories = next
        legend.removeAllViews()
        for (kind in categories) {
            val item = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            item.addView(View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(kind.color)
                }
            }, LayoutParams(dp(6), dp(6)).apply { rightMargin = dp(3) })
            item.addView(TextView(context).apply {
                text = kind.caption
                textSize = 10f
                setTextColor(Color.LTGRAY)
                isSingleLine = true
            })
            legend.addView(item, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(5)
                rightMargin = dp(5)
            })
        }
    }

    private fun dp(value: Int): Int = BridgeUiStateMapper.dp(value, resources.displayMetrics.density)

    private class TimelineBar(context: Context) : View(context) {
        private var timeline: WorkoutTimeline? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val outline = Path()
        private val bounds = RectF()

        fun bind(next: WorkoutTimeline?) {
            if (timeline == next) return
            timeline = next
            contentDescription = next?.let {
                "Workout progress: ${it.completedMs * 100 / it.totalMs}% completed"
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val value = timeline ?: return
            if (width <= 0 || height <= 0) return
            val w = width.toFloat()
            val h = height.toFloat()
            val scale = w.toDouble() / value.totalMs
            bounds.set(0f, 0f, w, h)
            outline.reset()
            outline.addRoundRect(bounds, h / 2f, h / 2f, Path.Direction.CW)
            val save = canvas.save()
            canvas.clipPath(outline)
            for (segment in value.segments) {
                val left = (segment.startMs * scale).toFloat()
                val right = (segment.endMs * scale).toFloat()
                val completed = ((segment.startMs + value.completedIn(segment)) * scale).toFloat()
                val color = segment.kind.color
                paint.color = Color.rgb(
                    (Color.red(color) * 0.45f).toInt(),
                    (Color.green(color) * 0.45f).toInt(),
                    (Color.blue(color) * 0.45f).toInt(),
                )
                canvas.drawRect(left, 0f, right, h, paint)
                if (completed > left) {
                    paint.color = color
                    canvas.drawRect(left, 0f, completed, h, paint)
                }
            }
            paint.color = Color.rgb(20, 20, 20)
            val dividerWidth = resources.displayMetrics.density
            for (segment in value.segments.drop(1)) {
                val x = (segment.startMs * scale).toFloat()
                canvas.drawRect(x - dividerWidth / 2f, 0f, x + dividerWidth / 2f, h, paint)
            }
            canvas.restoreToCount(save)
        }
    }
}
