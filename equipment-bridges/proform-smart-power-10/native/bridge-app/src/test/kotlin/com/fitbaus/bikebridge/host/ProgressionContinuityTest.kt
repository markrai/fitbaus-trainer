// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ProgressionContinuityTest {
    @Test
    fun allowsSixtySecondsButNotMoreAndExplainsOtherRejections() {
        fun reason(paused: Long, gap: Boolean = false, equipment: Boolean = true) =
            ProgressionContinuity.rejection(gap, false, paused, 2_274_000L,
                2_274_000L + paused, equipment, true)
        assertNull(reason(11_600))
        assertNull(reason(60_000))
        assertEquals("More than 60 seconds paused", reason(60_001))
        assertEquals("Unknown recording gap", reason(0, gap = true))
        assertEquals("Outside confirmed equipment period", reason(0, equipment = false))
    }

    @Test
    fun splitsAtReceiptClockDiscontinuitiesAndExcludesSixtySecondsAfterResume() {
        val power = mutableMapOf<Long, AerobicReading>()
        val cadence = mutableMapOf<Long, AerobicReading>()
        for (second in 0L..600L) {
            val offset = if (second < 250) 0 else 11_600
            val received = second * 1000 + offset
            power[second] = AerobicReading(90.0, received, "run:1:$second")
            cadence[second] = AerobicReading(70.0, received, "run:1:$second")
        }
        val safe = ProgressionContinuity.safeRanges(power, cadence)
        assertEquals(listOf(60L..249L, 310L..600L), safe)
        assertEquals(listOf(100L..249L, 310L..500L),
            ProgressionContinuity.intersect(listOf(100L..500L), safe))
        assertFalse(safe.any { 240L in it && 320L in it })
    }

    @Test
    fun sourceGenerationChangeSplitsEvenWithoutAnOffsetJump() {
        val power = (0L..300L).associateWith {
            val generation = if (it < 150L) 1 else 2
            AerobicReading(90.0, it * 1000, "run:$generation:$it")
        }
        val cadence = power.mapValues { (_, reading) -> reading.copy(value = 70.0) }
        assertEquals(listOf(60L..149L, 210L..300L), ProgressionContinuity.safeRanges(power, cadence))
    }

    @Test
    fun unknownGapsAndSourceMismatchCannotCreateContinuousEvidence() {
        val power = (0L..200L).associateWith { AerobicReading(90.0, it * 1000, "run:1:$it") }
        val cadence = power.filterKeys { it !in 80L..110L }.mapValues { (_, reading) -> reading.copy(value = 70.0) }
        assertEquals(listOf(60L..79L, 171L..200L), ProgressionContinuity.safeRanges(power, cadence))
        assertTrue(ProgressionContinuity.safeRanges(power, cadence.mapValues { (_, reading) ->
            reading.copy(sourceId = "wrong")
        }).isEmpty())
    }
}
