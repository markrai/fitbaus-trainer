// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

internal class IdleAthletePicker(
    context: Context,
    private val onSelect: (LocalAthlete) -> Unit,
    private val onCancel: () -> Unit,
) : FrameLayout(context) {
    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(16))
        background = GradientDrawable().apply {
            setColor(Color.rgb(26, 30, 36))
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Color.rgb(68, 78, 89))
        }
        isClickable = true
        isFocusable = true
    }
    private val heading = TextView(context).apply {
        text = "Who's riding?"
        textSize = 28f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
    }
    private val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val buttons = mutableListOf<Button>()
    private val cancel = Button(context).apply {
        text = "Cancel"
        setAllCaps(false)
        setOnClickListener { onCancel() }
    }
    val isShowing: Boolean get() = visibility == View.VISIBLE

    init {
        visibility = View.GONE
        setBackgroundColor(0x88000000.toInt())
        isClickable = true
        isFocusable = true
        setOnClickListener { if (cancel.isEnabled) onCancel() }
        panel.addView(heading, LinearLayout.LayoutParams(-1, -2))
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(grid, FrameLayout.LayoutParams(-1, -2))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12) })
        panel.addView(cancel, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(panel, LayoutParams(-1, -1, Gravity.CENTER))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        panel.layoutParams = LayoutParams((w * 0.88f).toInt(), (h * 0.82f).toInt(), Gravity.CENTER)
    }

    fun show(athletes: List<LocalAthlete>) {
        val rows = IdleAthleteLayout.rows(athletes.size)
        if (rows.isEmpty()) return
        grid.removeAllViews()
        buttons.clear()
        val columns = rows.maxOrNull() ?: return
        var offset = 0
        for (count in rows) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val sideWeight = (columns - count) / 2f
            if (sideWeight > 0) row.addView(View(context), LinearLayout.LayoutParams(0, 1, sideWeight))
            for (athlete in athletes.subList(offset, offset + count)) {
                val button = Button(context).apply {
                    text = if (athlete.active) "${athlete.name}\nCurrent rider" else athlete.name
                    contentDescription = if (athlete.active) "${athlete.name}, current rider" else "Switch to ${athlete.name}"
                    setAllCaps(false)
                    textSize = 22f
                    setTextColor(Color.WHITE)
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                    backgroundTintList = ColorStateList.valueOf(if (athlete.active) Color.rgb(38, 86, 129) else Color.rgb(53, 62, 73))
                    setOnClickListener { onSelect(athlete) }
                }
                buttons.add(button)
                row.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            if (sideWeight > 0) row.addView(View(context), LinearLayout.LayoutParams(0, 1, sideWeight))
            grid.addView(row, LinearLayout.LayoutParams(-1, dp(88), 1f))
            offset += count
        }
        setSwitching(false)
        visibility = View.VISIBLE
        requestFocus()
    }

    fun setSwitching(switching: Boolean) {
        heading.text = if (switching) "Switching athlete…" else "Who's riding?"
        cancel.isEnabled = !switching
        buttons.forEach { it.isEnabled = !switching }
    }

    fun hide() {
        if (!isShowing) return
        visibility = View.GONE
        grid.removeAllViews()
        buttons.clear()
    }

    private fun dp(value: Int): Int = BridgeUiStateMapper.dp(value, resources.displayMetrics.density)
}
