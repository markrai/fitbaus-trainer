// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.fitbaus.bikebridge.protocol.BridgeHttpJson
import com.fitbaus.bikebridge.protocol.NativeTelemetrySnapshot

internal class BridgeDiagnosticsView(context: Context) : LinearLayout(context) {
    private lateinit var statusValue: TextView
    private lateinit var usbValue: TextView
    private lateinit var initValue: TextView
    private lateinit var bikeValue: TextView
    private lateinit var controlValue: TextView
    private lateinit var requestedValue: TextView
    private lateinit var observedValue: TextView
    private lateinit var machineValue: TextView
    private lateinit var bridgeValue: TextView
    private lateinit var httpValue: TextView
    private val storagePanel = ConsoleStoragePanel(context)
    private val endpoint = DashboardEndpointState { LanEndpointDisplay.format(BridgeHttpJson.DEFAULT_PORT) }

    init {
        orientation = VERTICAL
        addView(buildDiagnostics())
        addView(storagePanel)
    }

    fun refresh(force: Boolean = false) {
        val service = NativeBridgeService.instance
        val session = service?.session()
        val telemetry = session?.snapshot()
        val state = if (session == null || telemetry == null) BridgeUiStateMapper.starting()
            else BridgeUiStateMapper.map(session.phase(), session.statusLine(), telemetry)
        bind(state, telemetry)
        bindHttpEndpoint(force, service?.isHttpListening(), service?.httpError())
        storagePanel.refresh(force)
    }

    private fun bind(state: BridgeUiState, telemetry: NativeTelemetrySnapshot?) {
        setIfChanged(statusValue, BridgeUiStateMapper.statusRow(state))
        setIfChanged(usbValue, state.usbText)
        setIfChanged(initValue, state.initText)
        setIfChanged(bikeValue, BridgeUiStateMapper.bikeRow(telemetry))
        setIfChanged(controlValue, BridgeUiStateMapper.controlRow(telemetry))
        setIfChanged(requestedValue, BridgeUiStateMapper.formatGrid(telemetry?.requestedResistance))
        setIfChanged(observedValue, BridgeUiStateMapper.formatGrid(BridgeUiStateMapper.currentValue(telemetry?.resistance)))
        setIfChanged(machineValue, state.machineText)
        setIfChanged(bridgeValue, BridgeHttpJson.VERSION)
    }

    private fun bindHttpEndpoint(force: Boolean, listening: Boolean?, error: String?) {
        setIfChanged(httpValue, endpoint.refresh(force, listening, error))
    }

    private fun setIfChanged(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    private fun buildDiagnostics(): View {
        val block = LinearLayout(context)
        block.orientation = LinearLayout.VERTICAL
        block.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )

        val heading = label("DIAGNOSTICS", 11f, MUTE)
        heading.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        heading.letterSpacing = 0.12f
        val headingLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        headingLp.bottomMargin = dp(4)
        heading.layoutParams = headingLp
        block.addView(heading)

        val columns = LinearLayout(context)
        columns.orientation = LinearLayout.HORIZONTAL

        val left = LinearLayout(context)
        left.orientation = LinearLayout.VERTICAL
        val right = LinearLayout(context)
        right.orientation = LinearLayout.VERTICAL
        left.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        val rightLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        rightLp.leftMargin = dp(16)
        right.layoutParams = rightLp

        statusValue = addDiagRow(left, "STATUS")
        usbValue = addDiagRow(left, "USB")
        initValue = addDiagRow(left, "INIT")
        bikeValue = addDiagRow(left, "BIKE")
        controlValue = addDiagRow(left, "CONTROL")

        requestedValue = addDiagRow(right, "REQUESTED")
        observedValue = addDiagRow(right, "OBSERVED")
        machineValue = addDiagRow(right, "MACHINE")
        bridgeValue = addDiagRow(right, "BRIDGE")
        httpValue = addDiagRow(right, "HTTP")

        columns.addView(left)
        columns.addView(right)
        block.addView(columns)
        return block
    }

    private fun addDiagRow(column: LinearLayout, caption: String): TextView {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val rowLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        rowLp.bottomMargin = dp(2)
        row.layoutParams = rowLp

        val cap = label(caption, 12f, MUTE)
        cap.setTypeface(Typeface.DEFAULT_BOLD, Typeface.NORMAL)
        cap.layoutParams = LinearLayout.LayoutParams(dp(108), ViewGroup.LayoutParams.WRAP_CONTENT)
        row.addView(cap)

        val value = label(BridgeUiStateMapper.GRID_UNKNOWN, 12f, PRIMARY)
        value.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL)
        value.maxLines = 2
        row.addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        column.addView(row)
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
        val PRIMARY: Int = Color.WHITE
        val MUTE: Int = Color.rgb(140, 140, 140)
    }
}
