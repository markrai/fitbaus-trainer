// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.fitbaus.bikebridge.protocol.NativeTelemetrySnapshot

internal class BridgeDashboardView(context: Context) : LinearLayout(context) {
    private lateinit var rpmValue: TextView
    private lateinit var wattsValue: TextView
    private lateinit var resistanceValue: TextView
    private lateinit var hrValue: TextView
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

    fun bind(state: BridgeUiState, telemetry: NativeTelemetrySnapshot?, heartRate: HeartRateView?, httpError: String?) {
        bindGridValue(rpmValue, BridgeUiStateMapper.currentValue(telemetry?.rpm), RPM_COLOR)
        bindGridValue(wattsValue, BridgeUiStateMapper.currentValue(telemetry?.watts), WATTS_COLOR)
        bindGridValue(resistanceValue, BridgeUiStateMapper.currentValue(telemetry?.resistance), RESISTANCE_COLOR)
        bindGridValue(hrValue, heartRate?.bpm, if (heartRate?.fresh == true) HR_COLOR else MUTE)
        val notice = BridgeUiStateMapper.dashboardNotice(state, telemetry, httpError)
        setIfChanged(warning, notice.orEmpty())
        val visibility = if (notice == null) View.GONE else View.VISIBLE
        if (warning.visibility != visibility) warning.visibility = visibility
    }

    private fun bindGridValue(view: TextView, value: Int?, live: Int) {
        setIfChanged(view, BridgeUiStateMapper.formatGrid(value))
        val color = if (value != null) live else MUTE
        if (view.currentTextColor != color) view.setTextColor(color)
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
        hrValue = addStatTile(grid, "HR", valueSp, labelSp, false)
        return grid
    }

    private fun addStatTile(
        grid: LinearLayout,
        caption: String,
        valueSp: Float,
        labelSp: Float,
        showDivider: Boolean,
    ): TextView {
        val tile = LinearLayout(context)
        tile.orientation = LinearLayout.VERTICAL
        tile.gravity = Gravity.CENTER
        tile.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)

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

        grid.addView(tile)

        if (showDivider) {
            val divider = View(context)
            divider.setBackgroundColor(DIVIDER)
            grid.addView(divider, LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT))
        }

        return value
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
