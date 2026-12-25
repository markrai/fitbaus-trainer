// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativeHeartRateTest {
    @Test
    fun sharedTypeScriptReferencePackets() {
        val rows = requireNotNull(javaClass.getResourceAsStream("/measurements.tsv"))
            .bufferedReader().use { it.readLines() }
        assertEquals(13, rows.size)
        for (row in rows) {
            val (id, hex, bpm, flags, energy) = row.split('\t')
            val fields = row.split('\t')
            val bytes = hex.split(' ').map { it.toInt(16).toByte() }.toByteArray()
            if (bpm == "ERROR") {
                assertThrows(IllegalArgumentException::class.java, { HeartRateMeasurementParser.parse(bytes) }, id)
            } else {
                val result = HeartRateMeasurementParser.parse(bytes)
                assertEquals(bpm.toInt(), result.bpm, id)
                assertEquals(flags.toInt(), result.flags, id)
                assertEquals(energy.takeUnless { it == "-" }?.toInt(), result.energyExpendedKj, id)
                assertEquals(if (fields[5] == "-") emptyList<Double>() else fields[5].split(',').map(String::toDouble),
                    result.rrIntervalsMs, id)
                assertEquals(fields[6].takeUnless { it == "-" }, result.optionalFieldError, id)
            }
        }
    }

    @Test
    fun readingExpiresAndDisconnectInvalidatesGeneration() {
        val evidence = NativeHeartRateEvidence { "device-epoch" }
        val first = evidence.begin()
        assertTrue(evidence.accept(first, 140, 1000))
        val reading = requireNotNull(evidence.fresh(1000))
        assertEquals(reading, evidence.fresh(4000))
        assertNull(evidence.fresh(4001))
        assertNull(evidence.fresh(999))
        val second = evidence.begin()
        assertNull(evidence.fresh(4000))
        assertFalse(evidence.accept(first, 141, 4000))
        assertTrue(evidence.accept(second, 142, 4000))
        assertNotEquals(reading.sourceSampleId, evidence.fresh(4000)?.sourceSampleId)
    }

    @Test
    fun invalidAndOutOfOrderReadingsCannotRefreshEvidence() {
        val evidence = NativeHeartRateEvidence { "epoch" }
        val token = evidence.begin()
        assertTrue(evidence.accept(token, 120, 100))
        val original = evidence.fresh(100)
        assertFalse(evidence.accept(token, 300, 101))
        assertFalse(evidence.accept(token, 29, 102))
        assertFalse(evidence.accept(token, 120, 99))
        assertEquals(original, evidence.fresh(102))
        assertTrue(evidence.accept(token, 120, 103))
        assertNotEquals(original?.sourceSampleId, evidence.fresh(103)?.sourceSampleId)
    }

    @Test
    fun retryBudgetIsBoundedAndResetBySuccessfulMeasurementOrUser() {
        val budget = HeartRateReconnectBudget()
        assertEquals(listOf(2000L, 5000L, 10_000L, 20_000L, 30_000L, 30_000L, null),
            List(7) { budget.nextDelayMs() })
        assertNull(budget.nextDelayMs())
        budget.reset()
        assertEquals(2000L, budget.nextDelayMs())
    }
}
