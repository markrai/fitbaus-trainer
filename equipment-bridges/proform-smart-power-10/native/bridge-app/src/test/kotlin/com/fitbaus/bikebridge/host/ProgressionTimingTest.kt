// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ProgressionTimingTest {
    @Test
    fun reportsAggregateElapsedTimesAndCountsWithoutWorkoutIdentity() {
        var time = 0L
        val timing = ProgressionTiming { time }
        assertEquals(42, timing.measure("imported_hr") { time += 12_000_000; 42 })
        timing.rows("imported_hr", 100)
        timing.measure("imported_hr") { time += 8_000_000 }
        timing.rows("imported_hr", 50)
        assertThrows(IllegalStateException::class.java) {
            timing.measure("native_samples") { time += 5_000_000; error("private-athlete") }
        }
        time += 3_000_000
        val report = timing.report(false, true)
        assertTrue(report.contains("completed=false detailed=true total_ms=28"))
        assertTrue(report.contains("imported_hr_ms=20 imported_hr_calls=2 imported_hr_rows=150"))
        assertTrue(report.contains("native_samples_ms=5 native_samples_calls=1"))
        assertFalse(report.contains("private-athlete"))
    }
}
