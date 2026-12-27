// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.host.policy.TransmitAllowlist
import com.fitbaus.bikebridge.host.usb.ProbeTransport
import com.fitbaus.bikebridge.host.usb.TransportResult
import com.fitbaus.bikebridge.protocol.EquipmentDevice
import com.fitbaus.bikebridge.protocol.WorkoutMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class StagingWorkoutControlTest {
    private class Fixture {
        var now = 10_000L
        var phase = "warmup"
        var session = "ride"
        var strap = "strap"
        var owner = 1L
        var available = true
        var mode = WorkoutMode.RUNNING
        var busy = false
        val allowlist = TransmitAllowlist(true).apply {
            beginAwaitingConfirmation(EquipmentDevice.FITNESS_BIKE.id)
            confirmSessionPrimary(EquipmentDevice.FITNESS_BIKE.id)
        }
        val control = StagingWorkoutControl({
            if (!available) null else StagingWorkoutContext(session, phase, 0,
                ControllerWorkoutView(mode, true, busy, "", owner), strap,
                LocalActuationReading(120, "$strap-$now", now))
        }, { now }, LocalWorkoutActuation(LocalActuationEnvironment.OFFLINE_FIXTURE))
        var generation = control.beginUsb(allowlist, 83, 22)

        fun sample(level: Int?, rpm: Int? = 65, fieldTwo: Boolean = true) {
            now += 10
            control.sample(generation, now, rpm, fieldTwo, level, false, null)
        }

        fun noWriteStep(freshFieldTwo: Boolean = true, valid: Boolean = true, controllerPaused: Boolean = false) {
            var calls = 0
            val transport = object : ProbeTransport {
                override fun exchange(request: ByteArray): TransportResult {
                    calls++
                    error("Unexpected transport call")
                }
                override fun isAttached(): Boolean = true
                override fun close() = Unit
            }
            assertNull(control.advance(generation, freshFieldTwo, transport, { true }, { valid },
                { calls++; error("Unexpected spacing") }, { calls++; error("Unexpected exchange") }, controllerPaused))
            assertEquals(0, calls)
        }
    }

    @Test
    fun productionAndExplicitLifecycleStagingSupportNativeControl() {
        for (production in listOf(false, true)) {
            for (lifecycle in listOf(false, true)) {
                for (unlock in listOf("off", "auth", "lockout")) {
                    for (local in listOf(false, true)) {
                        assertEquals(production || (lifecycle && unlock == "auth" && local),
                            NativeLocalResistancePolicy.enabled(production, lifecycle, unlock, local))
                    }
                }
            }
        }
        assertFalse(NativeLocalResistancePolicy.enabled())
    }

    @Test
    fun offersOnlyOneBoundedStepFromLowObservedLoad() {
        val expected = mapOf(0 to 1, 1 to 2, 2 to 1, 3 to 2)
        for (level in 0..22) {
            val f = Fixture()
            f.sample(level)
            assertEquals(expected[level], f.control.offer()?.target)
        }
    }

    @Test
    fun scopeOrObservedLoadChangeRejectsDisplayedOffer() {
        val f = Fixture()
        f.sample(1)
        val offer = requireNotNull(f.control.offer())
        f.sample(2)
        assertFalse(f.control.queue(offer))
        val current = requireNotNull(f.control.offer())
        f.phase = "work"
        assertFalse(f.control.queue(current))
        val phaseOffer = requireNotNull(f.control.offer())
        f.strap = "new-strap"
        assertFalse(f.control.queue(phaseOffer))
    }

    @Test
    fun cancelConsumesTheSessionAttemptAndNeverReplays() {
        val f = Fixture()
        f.sample(1)
        val offer = requireNotNull(f.control.offer())
        assertTrue(f.control.queue(offer))
        f.control.cancel()
        f.sample(1)
        f.noWriteStep()
        assertNull(f.control.offer())
        assertFalse(f.control.queue(offer))
        f.session = "new-ride"
        f.owner++
        assertTrue(f.control.offer() != null)
    }

    @Test
    fun queueWaitsForActualFieldTwoAndExpiresWithoutRetry() {
        val f = Fixture()
        f.sample(0)
        assertTrue(f.control.queue(requireNotNull(f.control.offer())))
        f.sample(null, fieldTwo = false)
        f.noWriteStep(false)
        assertEquals(LocalActuationStatus.QUEUED, f.control.view().status)
        f.now += 1001
        f.sample(0)
        f.noWriteStep()
        assertEquals(LocalActuationStatus.UNAVAILABLE, f.control.view().status)
        assertNull(f.control.offer())
    }

    @Test
    fun contextLossAndPauseCancelQueuedWork() {
        for (loss in listOf("pause", "busy", "phase", "strap", "owner", "session", "missing")) {
            val f = Fixture()
            f.sample(1)
            assertTrue(f.control.queue(requireNotNull(f.control.offer())))
            when (loss) {
                "pause" -> f.mode = WorkoutMode.PAUSE
                "busy" -> f.busy = true
                "phase" -> f.phase = "work"
                "strap" -> f.strap = "other"
                "owner" -> f.owner++
                "session" -> f.session = "other"
                else -> f.available = false
            }
            f.sample(1)
            f.noWriteStep()
            assertTrue(f.control.view().status in setOf(LocalActuationStatus.UNAVAILABLE, LocalActuationStatus.MANUAL))
        }
    }

    @Test
    fun usbGenerationCannotReuseOldSamplesOrTicket() {
        val f = Fixture()
        f.sample(0)
        assertTrue(f.control.queue(requireNotNull(f.control.offer())))
        val old = f.generation
        f.control.disconnect()
        f.generation = f.control.beginUsb(f.allowlist, 83, 22)
        assertTrue(old != f.generation)
        f.control.sample(old, f.now, 65, true, 0, false, null)
        assertNull(f.control.offer())
        f.sample(0)
        f.noWriteStep()
        assertNull(f.control.offer())
    }

    @Test
    fun automaticIntentSurvivesAnOrdinaryPauseWithoutAuthorizingWrites() {
        val f = Fixture()
        f.sample(3)
        assertTrue(f.control.enableAutomatic())
        f.mode = WorkoutMode.PAUSE
        f.sample(3, rpm = 0)
        f.noWriteStep(valid = false, controllerPaused = true)
        assertTrue(f.control.automaticEnabled())
        assertTrue(f.control.isPausedForResume())
        f.available = false
        f.noWriteStep(valid = false, controllerPaused = true)
        f.available = true
        f.mode = WorkoutMode.RUNNING
        f.sample(3)
        f.noWriteStep()
        assertTrue(f.control.automaticEnabled())
        assertFalse(f.control.isPausedForResume())
    }

    @Test
    fun automaticIntentCanResumeAfterAConfirmedNewOwnerStartsAtZero() {
        val f = Fixture()
        f.sample(3)
        assertTrue(f.control.enableAutomatic())
        f.control.pauseAutomatic()
        f.mode = WorkoutMode.IDLE
        f.sample(0, rpm = 0)
        f.noWriteStep(valid = false, controllerPaused = true)
        assertTrue(f.control.automaticEnabled())
        f.owner++
        f.mode = WorkoutMode.RUNNING
        f.sample(0)
        f.noWriteStep()
        assertTrue(f.control.automaticEnabled())
        assertFalse(f.control.isPausedForResume())
    }

    @Test
    fun pauseDoesNotOverrideUnexpectedResistanceOrReconnectAfterFault() {
        val f = Fixture()
        f.sample(3)
        assertTrue(f.control.enableAutomatic())
        f.control.pauseAutomatic()
        f.sample(6)
        f.noWriteStep()
        assertFalse(f.control.automaticEnabled())
        assertEquals("Resistance changed during pause", f.control.automaticReason())
        f.sample(3)
        f.noWriteStep()
        assertFalse(f.control.automaticEnabled())
        assertTrue(f.control.enableAutomatic())
        f.control.pauseAutomatic()
        f.control.disconnect()
        f.generation = f.control.beginUsb(f.allowlist, 83, 22)
        f.sample(0)
        f.noWriteStep()
        assertFalse(f.control.automaticEnabled())
        assertEquals("Bike connection lost", f.control.automaticReason())
    }

    @Test
    fun productionServiceAndGatewayRetainSeparateGuards() {
        val root = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val service = root.resolve("NativeBridgeService.kt").readText()
        val usb = root.resolve("NativeUsbSession.kt").readText()
        val panel = root.resolve("NativeWorkoutPanel.kt").readText()
        val gateway = root.resolve("usb/AndroidUsbHostGateway.kt").readText()
        assertTrue(service.contains("if (NativeLocalResistancePolicy.enabled())"))
        assertTrue(service.contains("externalResistanceEnabled = false"))
        assertTrue(usb.contains("qualifiedWorkout != null && !externalResistanceEnabled && it.enabled()"))
        assertTrue(usb.contains("beforeExchange = { waitForRequestSpacing() }"))
        assertTrue(usb.contains("Thread.currentThread() === sessionThread"))
        assertTrue(gateway.contains("localResistanceQualification = NativeLocalResistancePolicy.enabled()"))
        assertFalse(panel.contains("cancelStagingControl()"))
        assertFalse(root.resolve("NativeBridgeActivity.kt").readText().contains("cancelStagingControl()"))
        assertFalse(panel.contains("resistanceMode"))
        assertFalse(root.resolve("NativeHttpServer.kt").readText().contains("StagingWorkoutControl"))
    }
}
