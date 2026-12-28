// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.Executors

internal class ConsoleStoragePanel(context: Context) : LinearLayout(context) {
    private val dataDirectory = File(context.applicationInfo.dataDir)
    private val systemDirectory = Environment.getRootDirectory()
    private val workoutDatabase = context.getDatabasePath("fitbaus-workouts.db")
    private val main = Handler(Looper.getMainLooper())
    private var lastSampleMs: Long? = null
    private var sampling = false
    private val internalVolume = VolumeView(context, "Internal storage")
    private val systemVolume = VolumeView(context, "System partition")
    private val status = text("Measuring storage…", 12f, MUTE)

    init {
        orientation = VERTICAL
        setPadding(0, dp(16), 0, dp(8))
        addView(text("STORAGE", 11f, MUTE).apply {
            setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
            letterSpacing = 0.12f
        })
        addView(internalVolume)
        addView(systemVolume, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        addView(status)
    }

    fun refresh(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        val previous = lastSampleMs
        if (sampling || (!force && previous != null && now - previous in 0L until REFRESH_MS)) return
        sampling = true
        lastSampleMs = now
        executor.execute {
            val data = partition(dataDirectory)
            val privateUsage = if (data != null) privateStorage(dataDirectory, workoutDatabase) else null
            val system = partition(systemDirectory)
            main.post {
                sampling = false
                if (!isAttachedToWindow || !isShown) {
                    lastSampleMs = null
                    return@post
                }
                val breakdown = data?.let { StorageBreakdown.internal(it, privateUsage) }
                internalVolume.bind(breakdown, data?.let {
                    "${StorageBreakdown.formatBytes(it.available)} available of ${StorageBreakdown.formatBytes(it.total)}"
                } ?: "Unavailable")
                systemVolume.bind(system?.let { StorageBreakdown.system(it) }, system?.let {
                    "${StorageBreakdown.formatBytes(it.used)} used of ${StorageBreakdown.formatBytes(it.total)} · Read-only"
                } ?: "Unavailable")
                val detail = if (data != null && breakdown?.segments?.none { it.label == "FitBaus data" } == true)
                    "FitBaus breakdown unavailable; total usage is measured."
                else if (data == null || system == null) "Some storage measurements are unavailable."
                else ""
                status.text = detail
                status.visibility = if (detail.isEmpty()) GONE else VISIBLE
            }
        }
    }

    private fun text(value: String, size: Float, color: Int): TextView = TextView(context).apply {
        this.text = value
        textSize = size
        setTextColor(color)
    }

    private fun dp(value: Int): Int = BridgeUiStateMapper.dp(value, resources.displayMetrics.density)

    private inner class VolumeView(context: Context, title: String) : LinearLayout(context) {
        private val capacity = text("Measuring…", 15f, Color.WHITE)
        private val bar = SegmentedBar(context)
        private val legend = LinearLayout(context).apply { orientation = VERTICAL }

        init {
            orientation = VERTICAL
            addView(text(title, 13f, Color.WHITE).apply { setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD) })
            addView(capacity)
            addView(bar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(20)).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            })
            addView(legend)
        }

        fun bind(value: StorageBreakdown?, caption: String) {
            capacity.text = caption
            bar.bind(value)
            legend.removeAllViews()
            if (value == null) return
            for (segment in value.segments) {
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(View(context).apply { setBackgroundColor(segmentColor(segment.label)) },
                    LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(8) })
                row.addView(text(segment.label, 12f, Color.LTGRAY),
                    LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(text(StorageBreakdown.formatBytes(segment.bytes), 12f, Color.LTGRAY))
                legend.addView(row)
            }
        }
    }

    private class SegmentedBar(context: Context) : View(context) {
        private var value: StorageBreakdown? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shape = RectF()
        private val clip = Path()

        fun bind(next: StorageBreakdown?) {
            value = next
            visibility = if (next == null) GONE else VISIBLE
            contentDescription = next?.segments?.joinToString(", ") {
                "${it.label}: ${StorageBreakdown.formatBytes(it.bytes)}"
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val reading = value ?: return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            shape.set(0f, 0f, w, h)
            val radius = 4f * resources.displayMetrics.density
            clip.reset()
            clip.addRoundRect(shape, radius, radius, Path.Direction.CW)
            val save = canvas.save()
            canvas.clipPath(clip)
            var offset = 0L
            for (segment in reading.segments) {
                val left = (offset.toDouble() / reading.total * w).toFloat()
                offset += segment.bytes
                val right = (offset.toDouble() / reading.total * w).toFloat()
                paint.color = segmentColor(segment.label)
                canvas.drawRect(left, 0f, right, h, paint)
            }
            canvas.restoreToCount(save)
        }
    }

    companion object {
        private const val REFRESH_MS = 60_000L
        private const val MAX_ENTRIES = 20_000
        private const val SCAN_MS = 1500L
        private val MUTE = Color.rgb(140, 140, 140)
        private val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "fitbaus-storage-diagnostics").apply { isDaemon = true }
        }

        private fun segmentColor(label: String): Int = when (label) {
            "FitBaus data" -> Color.rgb(96, 165, 250)
            "FitBaus cache" -> Color.rgb(251, 191, 36)
            "Workouts" -> Color.rgb(52, 211, 153)
            "Other used space" -> Color.rgb(167, 139, 250)
            "Reserved" -> Color.rgb(113, 113, 122)
            "Available", "Unused" -> Color.rgb(54, 54, 54)
            else -> Color.rgb(100, 116, 139)
        }

        private fun partition(path: File): StoragePartition? = runCatching {
            val stat = StatFs(path.absolutePath)
            StoragePartition(stat.totalBytes, stat.freeBytes, stat.availableBytes)
        }.getOrNull()

        private fun privateStorage(root: File, workoutDatabase: File): PrivateStorageUsage? = runCatching {
            val device = Os.lstat(root.absolutePath).st_dev
            val start = SystemClock.elapsedRealtime()
            val pending = ArrayDeque<Pair<File, Boolean>>()
            val seen = HashSet<Long>()
            var entries = 0
            var data = 0L
            var cache = 0L
            var workouts = 0L
            val workoutFiles = setOf(workoutDatabase.name, workoutDatabase.name + "-wal",
                workoutDatabase.name + "-shm", workoutDatabase.name + "-journal")
            pending.add(root to false)
            while (pending.isNotEmpty()) {
                if (++entries > MAX_ENTRIES || SystemClock.elapsedRealtime() - start > SCAN_MS) {
                    return null
                }
                val (file, isCache) = pending.removeLast()
                val stat = Os.lstat(file.absolutePath)
                if (stat.st_dev != device || OsConstants.S_ISLNK(stat.st_mode) || !seen.add(stat.st_ino)) continue
                val bytes = stat.st_blocks * 512L
                if (bytes < 0) return null
                if (isCache) cache += bytes else {
                    data += bytes
                    if (OsConstants.S_ISREG(stat.st_mode) && file.parentFile == workoutDatabase.parentFile &&
                        file.name in workoutFiles) workouts += bytes
                }
                if (OsConstants.S_ISDIR(stat.st_mode)) {
                    val children = file.listFiles() ?: return null
                    if (children.size > MAX_ENTRIES - entries - pending.size) return null
                    for (child in children) {
                        val childCache = isCache || (file == root && child.name in setOf("cache", "code_cache"))
                        pending.add(child to childCache)
                    }
                }
            }
            PrivateStorageUsage(data, cache, workouts)
        }.getOrNull()
    }
}
