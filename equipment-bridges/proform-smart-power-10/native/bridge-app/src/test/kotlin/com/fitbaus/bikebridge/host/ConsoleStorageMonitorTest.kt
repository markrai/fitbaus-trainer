// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConsoleStorageMonitorTest {
    private val mib = ConsoleStorageMonitor.MIB
    private val normal = ConsoleStorageLevel.Normal
    private val low = ConsoleStorageLevel.Low
    private val critical = ConsoleStorageLevel.Critical
    private val unknown = ConsoleStorageLevel.Unknown

    @Test
    fun classifiesThresholdBoundariesInBytes() {
        assertEquals(normal, ConsoleStorageMonitor.classify(512 * mib, normal))
        assertEquals(low, ConsoleStorageMonitor.classify(512 * mib - 1, normal))
        assertEquals(low, ConsoleStorageMonitor.classify(256 * mib, normal))
        assertEquals(critical, ConsoleStorageMonitor.classify(256 * mib - 1, normal))
        assertEquals(critical, ConsoleStorageMonitor.classify(0, normal))
        assertEquals(normal, ConsoleStorageMonitor.classify(Long.MAX_VALUE, normal))
    }

    @Test
    fun appliesHysteresisOnRecoveryButNotDeterioration() {
        assertEquals(critical, ConsoleStorageMonitor.classify(319 * mib, critical))
        assertEquals(low, ConsoleStorageMonitor.classify(320 * mib, critical))
        assertEquals(low, ConsoleStorageMonitor.classify(575 * mib, low))
        assertEquals(normal, ConsoleStorageMonitor.classify(576 * mib, low))
        assertEquals(normal, ConsoleStorageMonitor.classify(576 * mib, critical))
        assertEquals(critical, ConsoleStorageMonitor.classify(200 * mib, low))
    }

    @Test
    fun unknownIsNeverReportedAsHealthy() {
        assertEquals(unknown, ConsoleStorageMonitor.classify(null, normal))
        assertEquals(unknown, ConsoleStorageMonitor.classify(-1, critical))
        val monitor = ConsoleStorageMonitor()
        val reading = monitor.sample(0) { throw IllegalStateException("stat failed") }!!
        assertEquals(unknown, reading.level)
        assertNull(reading.availableMiB)
        assertTrue(reading.warning.isNotEmpty())
    }

    @Test
    fun throttlesSamplingAndAllowsImmediateResumeCheck() {
        val monitor = ConsoleStorageMonitor()
        var reads = 0
        fun read(): Long { reads++; return 1024 * mib }
        assertEquals(normal, monitor.sample(0, readAvailableBytes = ::read)!!.level)
        assertNull(monitor.sample(59_999, readAvailableBytes = ::read))
        assertEquals(1, reads)
        assertEquals(normal, monitor.sample(59_999, true, ::read)!!.level)
        assertNull(monitor.sample(119_998, readAvailableBytes = ::read))
        assertEquals(normal, monitor.sample(119_999, readAvailableBytes = ::read)!!.level)
        assertEquals(3, reads)
    }

    @Test
    fun reportsTransitionsAndClearsWarningAfterRecovery() {
        val monitor = ConsoleStorageMonitor()
        assertTrue(monitor.sample(0) { 1400 * mib }!!.changed)
        val warning = monitor.sample(60_000) { 400 * mib }!!
        assertTrue(warning.changed)
        assertEquals("Low internal storage: 400 MiB free. Check crash logs.", warning.warning)
        assertFalse(monitor.sample(120_000) { 390 * mib }!!.changed)
        assertTrue(monitor.sample(180_000) { 230 * mib }!!.changed)
        val recovered = monitor.sample(240_000) { 1400 * mib }!!
        assertTrue(recovered.changed)
        assertEquals("", recovered.warning)
    }
}
