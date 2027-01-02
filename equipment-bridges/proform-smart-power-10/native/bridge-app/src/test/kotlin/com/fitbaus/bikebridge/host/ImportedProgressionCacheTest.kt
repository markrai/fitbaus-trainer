// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ImportedProgressionCacheTest {
    private val day = LocalDate.of(2026, 12, 29)
    private val inventory = listOf(listOf("ride", "source", "archive", "hash", 1L, 2L, null, null, 1.5, "bike", 0L))
    private val value = ImportedProgressionContribution(
        listOf(HistoricalTrainingRide(day, 10.5, null, listOf(1.0, 2.0, 3.0, 0.0, 0.0)),
            HistoricalTrainingRide(day.plusDays(1), null, 7.0, null)),
        listOf(HistoricalWindow(day, "machine", 6, 87.0, 135.0),
            HistoricalWindow(day, "machine", 6, 87.0, 134.0, 2.5)),
        listOf(ObservedBandPoint(day, "imported", 80, 133.25, 120)),
        listOf(ObservedBandPoint(day, "imported", 130, 87.0, 90)),
        mapOf("1 min · raw HR" to listOf(HistoricalPoint(day, 24.0), HistoricalPoint(day.plusDays(1), -1.0))),
        mapOf("Excluded" to 2),
        Vo2Progression(listOf(HistoricalVo2Observation(1798500000000L, 42.0, 2, 3, "high", 3,
            Vo2ReplayStatus.AGREES), HistoricalVo2Observation(1798600000000L, null, null, null, null, null,
            Vo2ReplayStatus.INCONSISTENT)), 5, 1),
    )

    @Test
    fun cacheKeyTracksAthleteDetailAndEveryImportedInventoryField() {
        fun key(athlete: String = "a", detailed: Boolean = true, rows: List<List<Any?>> = inventory) =
            ImportedProgressionCodec.key(athlete, detailed, rows)
        val original = key()
        assertEquals(original, key())
        assertNotEquals(original, key(athlete = "b"))
        assertNotEquals(original, key(detailed = false))
        assertNotEquals(original, key(rows = emptyList()))
        assertNotEquals(original, key(rows = inventory + listOf(listOf("new"))))
        for (index in inventory.single().indices) {
            val changed = inventory.single().toMutableList()
            changed[index] = "changed"
            assertNotEquals(original, key(rows = listOf(changed)))
        }
    }

    @Test
    fun roundTripPreservesUnaggregatedContributionsAndRejectsStaleOrDamagedCache() {
        val payload = ImportedProgressionCodec.encode(value)
        assertEquals(value, ImportedProgressionCodec.decode(payload))
        val key = ImportedProgressionCodec.key("a", true, inventory)
        val out = ByteArrayOutputStream()
        ImportedProgressionCodec.write(DataOutputStream(out), key, payload)
        val bytes = out.toByteArray()
        fun read(expected: String, data: ByteArray = bytes) =
            DataInputStream(ByteArrayInputStream(data)).use { ImportedProgressionCodec.read(it, expected) }
        assertEquals(value, read(key))
        assertNull(read("other"))
        assertThrows(Exception::class.java) { read(key, bytes.copyOf(bytes.size - 1)) }
        val damaged = bytes.copyOf()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { read(key, damaged) }
        assertThrows(IllegalArgumentException::class.java) {
            ImportedProgressionCodec.write(DataOutputStream(ByteArrayOutputStream()), key,
                ByteArray(ImportedProgressionCodec.MAX_BYTES + 1))
        }
    }

    @Test
    fun nativeAggregationCanAppendToCachedEvidenceWithoutMutatingIt() {
        val restored = ImportedProgressionCodec.decode(ImportedProgressionCodec.encode(value))
        val native = HistoricalTrainingRide(day, 20.0, null, null)
        val combined = restored.training.toMutableList().apply { add(native) }
        assertEquals(HistoricalProgressionPolicy.weeks(value.training + native),
            HistoricalProgressionPolicy.weeks(combined))
        assertEquals(value.training, restored.training)
    }
}
