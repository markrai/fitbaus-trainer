// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.fitbaus.bikebridge.protocol.NativeTelemetrySnapshot

internal class BridgeDashboardView(context: Context) : LinearLayout(context) {
    private data class StatTile(val value: TextView, val up: TargetTriangle, val down: TargetTriangle)

    private lateinit var rpmValue: StatTile
    private lateinit var wattsValue: StatTile
    private lateinit var resistanceValue: StatTile
    private lateinit var hrValue: StatTile
    private val hrvValue: TextView = label("", 10f, LABEL_COLOR).apply {
        visibility = View.GONE
        includeFontPadding = false
        gravity = Gravity.END
        maxLines = 1
    }
    private val warning: TextView = label("", 13f, WARNING_COLOR)
    private val workoutHost = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
    }
    private val workoutArea = FrameLayout(context)

    init {
        orientation = VERTICAL

        addView(
            buildStatGrid(),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        warning.gravity = Gravity.CENTER
        warning.visibility = View.GONE
        addView(warning, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val rule = View(context)
        rule.setBackgroundColor(DIVIDER)
        val ruleLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        ruleLp.topMargin = dp(8)
        ruleLp.bottomMargin = dp(8)
        workoutHost.addView(rule, ruleLp)
        workoutHost.addView(workoutArea, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(workoutHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun setWorkoutContent(content: View?) {
        if (workoutArea.childCount == 1 && workoutArea.getChildAt(0) === content) return
        workoutArea.removeAllViews()
        if (content != null) workoutArea.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        workoutHost.visibility = if (content == null) View.GONE else View.VISIBLE
    }

    fun bind(state: BridgeUiState, telemetry: NativeTelemetrySnapshot?, heartRate: HeartRateView?,
        httpError: String?, targets: DashboardWorkoutTargets? = null) {
        val activeTargets = targets?.takeIf {
            state.phase == UsbPhase.Streaming && telemetry?.connected == true && telemetry.initialized
        }
        val rpm = BridgeUiStateMapper.currentValue(telemetry?.rpm)
        val hr = heartRate?.takeIf { it.fresh }?.bpm
        bindGridValue(rpmValue, rpm, RPM_COLOR, activeTargets?.rpmDirection(rpm) ?: MetricDirection.None)
        bindGridValue(wattsValue, BridgeUiStateMapper.currentValue(telemetry?.watts), WATTS_COLOR)
        bindGridValue(resistanceValue, BridgeUiStateMapper.currentValue(telemetry?.resistance), RESISTANCE_COLOR)
        bindGridValue(hrValue, heartRate?.bpm, if (heartRate?.fresh == true) HR_COLOR else MUTE,
            activeTargets?.hrDirection(hr) ?: MetricDirection.None)
        val hrv = heartRate?.takeIf { it.fresh }?.hrv?.displayValue
        setIfChanged(hrvValue, hrv?.let { "HRV $it" }.orEmpty())
        val hrvVisibility = if (hrv == null) View.GONE else View.VISIBLE
        if (hrvValue.visibility != hrvVisibility) hrvValue.visibility = hrvVisibility
        hrvValue.contentDescription = hrv?.let { "Heart rate variability $it milliseconds, RMSSD" }
        val notice = BridgeUiStateMapper.dashboardNotice(state, telemetry, httpError)
        setIfChanged(warning, notice.orEmpty())
        val visibility = if (notice == null) View.GONE else View.VISIBLE
        if (warning.visibility != visibility) warning.visibility = visibility
    }

    private fun bindGridValue(tile: StatTile, value: Int?, live: Int,
        direction: MetricDirection = MetricDirection.None) {
        setIfChanged(tile.value, BridgeUiStateMapper.formatGrid(value))
        val color = when {
            value == null -> MUTE
            direction != MetricDirection.None -> Color.rgb(
                (Color.red(live) * 0.55f).toInt(),
                (Color.green(live) * 0.55f).toInt(),
                (Color.blue(live) * 0.55f).toInt(),
            )
            else -> live
        }
        if (tile.value.currentTextColor != color) tile.value.setTextColor(color)
        tile.up.bind(direction == MetricDirection.Up, live)
        tile.down.bind(direction == MetricDirection.Down, live)
    }

    private fun setIfChanged(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    private fun buildStatGrid(): View {
        val grid = LinearLayout(context)
        grid.orientation = LinearLayout.HORIZONTAL
        grid.gravity = Gravity.CENTER_VERTICAL

        val metrics = resources.displayMetrics
        @Suppress("DEPRECATION")
        val scaledDensity = metrics.scaledDensity
        val valueSp = BridgeUiStateMapper.gridValueSp(
            metrics.widthPixels,
            metrics.heightPixels,
            metrics.density,
            scaledDensity,
        )
        val labelSp = 16f
        rpmValue = addStatTile(grid, "RPM", valueSp, labelSp, true)
        wattsValue = addStatTile(grid, "WATTS", valueSp, labelSp, true)
        resistanceValue = addStatTile(grid, "RESISTANCE", valueSp, labelSp, true)
        hrValue = addStatTile(grid, "HR", valueSp, labelSp, false, hrvValue)
        return grid
    }

    private fun addStatTile(
        grid: LinearLayout,
        caption: String,
        valueSp: Float,
        labelSp: Float,
        showDivider: Boolean,
        corner: TextView? = null,
    ): StatTile {
        val tile = LinearLayout(context)
        tile.orientation = LinearLayout.VERTICAL
        tile.gravity = Gravity.CENTER
        tile.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)

        val up = TargetTriangle(context, true).apply { contentDescription = "Increase $caption" }
        val down = TargetTriangle(context, false).apply { contentDescription = "Reduce $caption" }
        tile.addView(up, LinearLayout.LayoutParams(dp(22), dp(14)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })

        val value = label(BridgeUiStateMapper.GRID_UNKNOWN, valueSp, MUTE)
        value.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        value.includeFontPadding = false
        value.gravity = Gravity.CENTER
        value.maxLines = 1
        tile.addView(value)

        val label = label(caption, labelSp, LABEL_COLOR)
        label.setTypeface(Typeface.DEFAULT_BOLD, Typeface.NORMAL)
        label.gravity = Gravity.CENTER_HORIZONTAL
        label.includeFontPadding = false
        val labelLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        labelLp.topMargin = dp(6)
        labelLp.gravity = Gravity.CENTER_HORIZONTAL
        tile.addView(label, labelLp)
        tile.addView(down, LinearLayout.LayoutParams(dp(22), dp(14)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })

        if (corner == null) grid.addView(tile)
        else {
            val frame = FrameLayout(context)
            frame.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            frame.addView(tile, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            frame.addView(corner, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END,
            ).apply {
                rightMargin = dp(6)
                bottomMargin = dp(4)
            })
            grid.addView(frame)
        }

        if (showDivider) {
            val divider = View(context)
            divider.setBackgroundColor(DIVIDER)
            grid.addView(divider, LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT))
        }

        return StatTile(value, up, down)
    }

    private class TargetTriangle(context: Context, private val pointsUp: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private var cueColor = Color.WHITE

        init {
            visibility = INVISIBLE
        }

        fun bind(active: Boolean, color: Int) {
            val nextVisibility = if (active) VISIBLE else INVISIBLE
            if (cueColor == color && visibility == nextVisibility) return
            cueColor = color
            visibility = nextVisibility
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!isShown || windowVisibility != VISIBLE) return
            val w = width.toFloat()
            val h = height.toFloat()
            val tip = if (pointsUp) h * 0.15f else h * 0.85f
            val base = if (pointsUp) h * 0.85f else h * 0.15f
            path.reset()
            path.moveTo(w / 2f, tip)
            path.lineTo(w * 0.12f, base)
            path.lineTo(w * 0.88f, base)
            path.close()
            val phase = (SystemClock.uptimeMillis() % 1600L) / 1600.0
            paint.color = cueColor
            paint.alpha = (166.0 + 89.0 * kotlin.math.cos(2.0 * Math.PI * phase)).toInt()
            canvas.drawPath(path, paint)
            postInvalidateDelayed(50L)
        }
    }

    private fun label(text: String, sizeSp: Float, color: Int): TextView {
        val view = TextView(context)
        view.text = text
        view.textSize = sizeSp
        view.setTextColor(color)
        return view
    }

    private fun dp(value: Int): Int = BridgeUiStateMapper.dp(value, resources.displayMetrics.density)

    private companion object {
        val WARNING_COLOR: Int = Color.rgb(255, 199, 87)
        val LABEL_COLOR: Int = Color.rgb(180, 180, 180)
        val MUTE: Int = Color.rgb(140, 140, 140)
        val DIVIDER: Int = Color.rgb(48, 48, 48)
        val RPM_COLOR: Int = Color.rgb(255, 0, 255)
        val WATTS_COLOR: Int = Color.rgb(0, 150, 255)
        val RESISTANCE_COLOR: Int = Color.rgb(255, 140, 0)
        val HR_COLOR: Int = Color.rgb(255, 40, 40)
    }
}
