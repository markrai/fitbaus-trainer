// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal class ProgressionTiming(private val nanoTime: () -> Long = System::nanoTime) {
    private data class Stage(var nanos: Long = 0, var calls: Int = 0, var rows: Long = 0)
    private val started = nanoTime()
    private val stages = linkedMapOf<String, Stage>()

    fun <T> measure(name: String, block: () -> T): T {
        val stage = stages.getOrPut(name) { Stage() }
        val start = nanoTime()
        try {
            return block()
        } finally {
            stage.nanos += (nanoTime() - start).coerceAtLeast(0L)
            stage.calls++
        }
    }

    fun rows(name: String, count: Long) {
        stages.getOrPut(name) { Stage() }.rows += count
    }

    fun report(completed: Boolean, detailed: Boolean): String = buildString {
        append("progression-analysis completed=").append(completed)
        append(" detailed=").append(detailed)
        append(" total_ms=").append((nanoTime() - started).coerceAtLeast(0L) / 1_000_000L)
        for ((name, stage) in stages) {
            append(' ').append(name).append("_ms=").append(stage.nanos / 1_000_000L)
            append(' ').append(name).append("_calls=").append(stage.calls)
            if (stage.rows > 0) append(' ').append(name).append("_rows=").append(stage.rows)
        }
    }
}
