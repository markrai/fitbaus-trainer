// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativeWorkoutCatalogTest {
    private val catalog = NativeWorkoutCatalog.loadBundled()
    private fun plan(id: String): NativeWorkoutPlan = catalog.plans.single { it.id == id }

    @Test
    fun onlyExplicitBikeRoutinesAndBothVariants() {
        assertEquals(listOf("Monday", "Thursday", "Friday:A", "Friday:B", "Sunday", "Tuesday:bike-aerobic-base-v1", "Saturday:bike-aerobic-volume-v1"), catalog.plans.map { it.id })
        assertEquals(listOf(2220, 2100, 2520, 2340, 2160, 4380, 6300), catalog.plans.map { it.totalSec })
        assertEquals(20 * 60, plan("Thursday").sustainSec)
        assertEquals(30 * 60, plan("Sunday").sustainSec)
        val base = plan("Tuesday:bike-aerobic-base-v1")
        val volume = plan("Saturday:bike-aerobic-volume-v1")
        assertEquals("Aerobic Base", base.name)
        assertEquals("Long Aerobic Volume", volume.name)
        assertEquals(60 * 60, base.sustainSec)
        assertEquals(90 * 60, volume.sustainSec)
        for (p in listOf(base, volume)) {
            assertEquals(NativeHeartRateTarget("115–130", 115, 130), p.phaseAt(p.warmSec * 1000L)?.phase?.heartRate)
            assertEquals(114, p.phaseAt((p.warmSec + p.sustainSec) * 1000L)?.phase?.heartRate?.max)
        }
    }

    @Test
    fun everyMillisecondBoundaryUsesHalfOpenPhasesAndCompletesExactly() {
        for (p in catalog.plans) {
            for (sec in 0 until p.totalSec) {
                val state = requireNotNull(p.phaseAt(sec * 1000L))
                assertTrue(state.remainingMs > 0)
                assertTrue(state.startMs <= sec * 1000L)
                assertTrue(state.endMs > sec * 1000L)
                assertEquals(state.phase, p.phaseAt(sec * 1000L + 999)?.phase)
            }
            assertNull(p.phaseAt(p.totalSec * 1000L))
        }
    }

    @Test
    fun repeatedAndExplicitIntervalsRetainIdentityAndTarget() {
        val monday = plan("Monday")
        val hard = requireNotNull(monday.phaseAt(720_000))
        assertEquals("cycle:0:0", hard.phase.phaseId)
        assertEquals(NativeHeartRateTarget("≥160 (cap 170)", 160, 170), hard.phase.heartRate)
        assertEquals("cycle:9:1", monday.phaseAt(1_919_999)?.phase?.phaseId)
        assertEquals("cooldown", monday.phaseAt(1_920_000)?.phase?.phaseId)
        val friday = plan("Friday:A")
        assertEquals("Very Easy", friday.phaseAt(179_999)?.phase?.detailName)
        val build = requireNotNull(friday.phaseAt(180_000))
        assertEquals("Easy Steady", build.phase.detailName)
        assertEquals(540_000L, build.remainingMs)
        assertEquals("sequence:6", friday.phaseAt(2_219_999)?.phase?.phaseId)
        assertEquals(4, friday.phaseAt(2_219_999)?.phase?.intervalIndex)
        assertEquals("cooldown", friday.phaseAt(2_220_000)?.phase?.phaseId)
        assertEquals("cycle:7:1", plan("Friday:B").phaseAt(2_039_999)?.phase?.phaseId)
        assertEquals(NativePhaseKind.RECOVERY, plan("Sunday").phaseAt(180_000)?.phase?.kind)
        assertEquals(114, plan("Friday:A").phaseAt(2_220_000)?.phase?.heartRate?.max)
    }

    @Test
    fun invalidSchemaDuplicateIdentityAndInvalidCoverageAreRejected() {
        val raw = requireNotNull(javaClass.getResourceAsStream("/fitbaus/workout/catalog-v1.tsv"))
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertThrows(IllegalArgumentException::class.java) { NativeWorkoutCatalog.parse(raw.replaceFirst("FITBAUS_NATIVE_CATALOG\t1", "FITBAUS_NATIVE_CATALOG\t2")) }
        assertThrows(IllegalArgumentException::class.java) { NativeWorkoutCatalog.parse(raw.replaceFirst("\t720\t780\t", "\t721\t780\t")) }
        assertThrows(IllegalArgumentException::class.java) { NativeWorkoutCatalog.parse(raw + raw.substringAfter('\n').substringBefore("W\tThursday")) }
        assertThrows(IllegalArgumentException::class.java) { NativeWorkoutCatalog.parse(raw.replaceFirst("≥160 (cap 170)\t160\t170", "≥160 (cap 170)\t171\t170")) }
    }
}
