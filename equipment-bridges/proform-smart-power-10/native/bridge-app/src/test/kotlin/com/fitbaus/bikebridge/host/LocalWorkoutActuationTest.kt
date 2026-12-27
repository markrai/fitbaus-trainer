// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.host.policy.SessionTransmitAuthorization
import com.fitbaus.bikebridge.protocol.EquipmentDevice
import com.fitbaus.bikebridge.protocol.EquipmentRequests
import com.fitbaus.bikebridge.protocol.WorkoutMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class LocalWorkoutActuationTest {
    private val bike = EquipmentDevice.FITNESS_BIKE
    private val scope = LocalActuationScope("ride", "warmup", 0, 1, 1, "strap")
    private val auth = SessionTransmitAuthorization.Confirmed(bike.id)
    private val t = 10_000L

    private fun evidence(level: Int = 5, at: Long = t, scope: LocalActuationScope = this.scope) =
        LocalActuationEvidence(scope, true, true, true, WorkoutMode.RUNNING, false, true, 83, 22, auth,
            LocalActuationReading(level, "r-$at", at),
            LocalActuationReading(65, "c-$at", at),
            LocalActuationReading(120, "h-$at", at),
            hrResponseQualified = true)

    private fun executor() = LocalWorkoutActuation(LocalActuationEnvironment.OFFLINE_FIXTURE)

    private fun ticket(controller: LocalWorkoutActuation, initial: LocalActuationEvidence = evidence(),
        target: Int = 6, kind: LocalTargetKind = LocalTargetKind.BASELINE): LocalActuationTicket {
        assertTrue(controller.arm(initial, t))
        return requireNotNull(controller.request(target, kind, initial, t))
    }

    private fun accepted(controller: LocalWorkoutActuation, ticket: LocalActuationTicket,
        initial: LocalActuationEvidence = evidence()): LocalActuationView =
        controller.dispatch(ticket, { initial }, { t }, OfflineLocalResistanceTransport { packet, permit ->
            assertTrue(packet.contentEquals(EquipmentRequests.writeResistance(bike, ticket.target, 22).encode()))
            assertTrue(permit(packet))
            assertFalse(permit(packet))
            LocalExchangeResult.ACCEPTED
        })

    @Test
    fun authorityHasOnlyTheExplicitStagingControlCaller() {
        val root = File("src/main/kotlin")
        assertTrue(root.isDirectory)
        val callers = root.walkTopDown().filter { it.isFile && it.extension == "kt" &&
            it.name != "LocalWorkoutActuation.kt" }.filter {
            val source = it.readText()
            source.contains("LocalWorkoutActuation") || source.contains("OfflineLocalResistanceTransport")
        }.toList()
        assertEquals(listOf("StagingWorkoutControl.kt"), callers.map { it.name })
        assertFalse(callers.single().readText().contains("LocalActuationEnvironment.OFFLINE_FIXTURE"))
    }

    @Test
    fun productionAndUnqualifiedStagingAreInert() {
        for (controller in listOf(LocalWorkoutActuation(),
            LocalWorkoutActuation(LocalActuationEnvironment.PRODUCTION),
            LocalWorkoutActuation(LocalActuationEnvironment.STAGING),
            LocalWorkoutActuation(LocalActuationEnvironment.STAGING_QUALIFICATION))) {
            assertEquals(LocalActuationStatus.DISABLED, controller.view().status)
            assertFalse(controller.arm(evidence(), t))
            assertNull(controller.request(6, LocalTargetKind.BASELINE, evidence(), t))
            val foreign = ticket(executor())
            var calls = 0
            controller.dispatch(foreign, { evidence() }, { t }, OfflineLocalResistanceTransport { _, _ ->
                calls++
                LocalExchangeResult.ACCEPTED
            })
            assertEquals(0, calls)
            controller.release()
            assertEquals(LocalActuationStatus.DISABLED, controller.view().status)
        }
    }

    @Test
    fun oneExplicitArmAndOneExactPermitThenIndependentReadback() {
        val controller = executor()
        assertNull(controller.request(6, LocalTargetKind.BASELINE, evidence(), t))
        val first = ticket(controller)
        assertFalse(controller.arm(evidence(), t))
        assertNull(controller.request(7, LocalTargetKind.BASELINE, evidence(), t))
        assertEquals(LocalActuationStatus.AWAITING_READBACK, accepted(controller, first).status)
        assertNull(controller.view().requestedReadback)
        assertFalse(controller.arm(evidence(), t))
        assertEquals(LocalActuationStatus.AWAITING_READBACK,
            controller.observe(evidence().copy(actualResistance = LocalActuationReading(6, "a", t + 100)), t + 100).status)
        val readback = evidence(6, t + 200)
        val actual = LocalActuationReading(5, "actual", t + 200)
        val confirmed = controller.observe(readback.copy(actualResistance = actual), t + 200)
        assertEquals(LocalActuationStatus.CONFIRMED, confirmed.status)
        assertEquals(6, confirmed.requestedReadback?.value)
        assertEquals(5, confirmed.actualReadback?.value)
        assertEquals(LocalExchangeResult.ACCEPTED, confirmed.exchange)
        assertNull(controller.request(7, LocalTargetKind.BASELINE, readback, t + 200))
        var replay = false
        controller.dispatch(first, { readback }, { t + 200 }, OfflineLocalResistanceTransport { _, _ ->
            replay = true
            LocalExchangeResult.ACCEPTED
        })
        assertFalse(replay)
    }

    @Test
    fun zeroIsOnlyAnExplicitLowBaselineNeverHrResponse() {
        val controller = executor()
        val zero = evidence(0)
        assertTrue(controller.arm(zero, t))
        for (level in listOf(-1, 0, 4, 15, 16, 22)) {
            assertNull(controller.request(level, LocalTargetKind.BASELINE, zero, t))
        }
        assertNull(controller.request(2, LocalTargetKind.HR_ADJUSTMENT, zero, t))
        assertNotNull(controller.request(3, LocalTargetKind.BASELINE, zero, t))
        val manual = executor()
        assertTrue(manual.arm(evidence(), t))
        assertNull(manual.request(5, LocalTargetKind.BASELINE, evidence(), t))
        assertNull(manual.request(16, LocalTargetKind.BASELINE, evidence(), t))
        assertNull(manual.request(6, LocalTargetKind.HR_ADJUSTMENT, evidence().copy(hrResponseQualified = false), t))
        assertNotNull(manual.request(6, LocalTargetKind.HR_ADJUSTMENT, evidence(), t))
    }

    @Test
    fun wrongLifecycleIdentityOrCompetingPermitCannotArm() {
        val e = evidence()
        val invalid = listOf(e.copy(structured = false), e.copy(durableRunning = false),
            e.copy(owned = false), e.copy(mode = WorkoutMode.IDLE), e.copy(mode = WorkoutMode.PAUSE),
            e.copy(mode = WorkoutMode.RESULTS), e.copy(mode = null), e.copy(busy = true),
            e.copy(authenticated = false), e.copy(firmware = 82), e.copy(maxResistance = 24),
            e.copy(authorization = SessionTransmitAuthorization.MainOnly),
            e.copy(authorization = auth.copy(primaryDeviceId = EquipmentDevice.MAIN.id)),
            e.copy(authorization = auth.copy(allowVerifySecurity = true)),
            e.copy(authorization = auth.copy(allowResistanceWrite = true)),
            e.copy(authorization = auth.copy(allowIdleModeLockout = true)),
            e.copy(authorization = auth.copy(workoutModeWrite = WorkoutMode.IDLE)),
            e.copy(heartRate = null), e.copy(cadence = null), e.copy(requestedLevel = null),
            e.copy(cadence = LocalActuationReading(0, "zero", t)),
            e.copy(heartRate = LocalActuationReading(120, "stale", t - 2501)),
            e.copy(requestedLevel = LocalActuationReading(16, "manual", t)),
            e.copy(requestedLevel = LocalActuationReading(5, "", t)),
            e.copy(requestedLevel = LocalActuationReading(5, "future", t + 1)))
        for (bad in invalid) {
            val controller = executor()
            assertFalse(controller.arm(bad, t), bad.toString())
            assertEquals(LocalActuationStatus.UNAVAILABLE, controller.view().status)
        }
    }

    @Test
    fun staleDecisionAndForeignTicketNeverReachTransport() {
        val controller = executor()
        val own = ticket(controller)
        val foreign = ticket(executor())
        var writes = 0
        val transport = OfflineLocalResistanceTransport { _, _ ->
            writes++
            LocalExchangeResult.ACCEPTED
        }
        controller.dispatch(foreign, { evidence() }, { t }, transport)
        assertEquals(LocalActuationStatus.QUEUED, controller.view().status)
        controller.dispatch(own, { evidence(at = t + 1001) }, { t + 1001 }, transport)
        assertEquals(0, writes)
        assertEquals(LocalActuationStatus.UNAVAILABLE, controller.view().status)
    }

    @Test
    fun dispatchRechecksFreshnessAndIdentityAfterTransportDelay() {
        val e = evidence()
        val bad = listOf(e.copy(scope = scope.copy(phaseId = "work")),
            e.copy(scope = scope.copy(phaseStartMs = 1000)),
            e.copy(scope = scope.copy(sessionId = "other")),
            e.copy(scope = scope.copy(usbGeneration = 2)),
            e.copy(scope = scope.copy(ownershipGeneration = 2)),
            e.copy(scope = scope.copy(strapGeneration = "other")),
            e.copy(mode = WorkoutMode.PAUSE), e.copy(busy = true), e.copy(durableRunning = false),
            e.copy(heartRate = null), e.copy(requestedLevel = e.requestedLevel?.copy(value = 4)),
            e.copy(authorization = auth.copy(workoutModeWrite = WorkoutMode.RESULTS)),
            e.copy(hrResponseQualified = false))
        for (next in bad) {
            val controller = executor()
            val own = ticket(controller, kind = LocalTargetKind.HR_ADJUSTMENT)
            var snapshot = e
            val result = controller.dispatch(own, { snapshot }, { t }, OfflineLocalResistanceTransport { packet, permit ->
                snapshot = next
                assertFalse(permit(packet))
                LocalExchangeResult.NOT_SENT
            })
            assertEquals(LocalActuationStatus.UNAVAILABLE, result.status)
            assertNull(controller.request(6, LocalTargetKind.BASELINE, e, t))
        }
    }

    @Test
    fun staleAndAlteredPacketsAreRejectedAtPermitBoundary() {
        val controller = executor()
        val own = ticket(controller)
        var now = t
        val stale = controller.dispatch(own, { evidence() }, { now }, OfflineLocalResistanceTransport { packet, permit ->
            now += 1001
            assertFalse(permit(packet))
            LocalExchangeResult.NOT_SENT
        })
        assertEquals(LocalActuationStatus.UNAVAILABLE, stale.status)

        val alternatives = listOf(EquipmentRequests.writeResistance(bike, 7, 22).encode(),
            EquipmentRequests.writeWorkoutMode(bike, WorkoutMode.RESULTS).encode(),
            byteArrayOf(1, 2, 3))
        for (other in alternatives) {
            val guarded = executor()
            val queued = ticket(guarded)
            guarded.dispatch(queued, { evidence() }, { t }, OfflineLocalResistanceTransport { packet, permit ->
                assertFalse(permit(other))
                assertFalse(permit(packet))
                LocalExchangeResult.NOT_SENT
            })
            assertEquals(LocalActuationStatus.UNAVAILABLE, guarded.view().status)
        }
    }

    @Test
    fun releaseBeforePermitCancelsAndReleaseAfterPermitCannotRearmInFlight() {
        val before = executor()
        val first = ticket(before)
        before.dispatch(first, { evidence() }, { t }, OfflineLocalResistanceTransport { packet, permit ->
            before.release()
            assertFalse(permit(packet))
            assertFalse(before.arm(evidence(), t))
            LocalExchangeResult.NOT_SENT
        })
        assertEquals(LocalActuationStatus.MANUAL, before.view().status)

        val after = executor()
        val second = ticket(after)
        after.dispatch(second, { evidence() }, { t }, OfflineLocalResistanceTransport { packet, permit ->
            assertTrue(permit(packet))
            after.release()
            assertFalse(permit(packet))
            assertFalse(after.arm(evidence(), t))
            LocalExchangeResult.ACCEPTED
        })
        assertEquals(LocalActuationStatus.UNAVAILABLE, after.view().status)
        assertFalse(after.arm(evidence(), t))
        assertTrue(after.arm(evidence(6, t + 200), t + 200))
    }

    @Test
    fun failuresAreNotRetriedAndSecurityBlockLatchesGeneration() {
        for (failure in listOf(LocalExchangeResult.REJECTED, LocalExchangeResult.UNCERTAIN,
            LocalExchangeResult.SECURITY_BLOCKED, LocalExchangeResult.NOT_SENT)) {
            val controller = executor()
            val own = ticket(controller)
            val view = controller.dispatch(own, { evidence() }, { t }, OfflineLocalResistanceTransport { packet, permit ->
                assertTrue(permit(packet))
                failure
            })
            assertEquals(LocalActuationStatus.UNAVAILABLE, view.status)
            assertNull(controller.request(6, LocalTargetKind.BASELINE, evidence(), t))
            assertFalse(controller.arm(evidence(), t))
            if (failure == LocalExchangeResult.SECURITY_BLOCKED) {
                assertFalse(controller.arm(evidence(6, t + 100), t + 100))
                assertTrue(controller.arm(evidence(6, t + 100, scope.copy(usbGeneration = 2)), t + 100))
            }
        }
    }

    @Test
    fun acceptanceWithoutConsumedPermitCannotConfirm() {
        val controller = executor()
        val own = ticket(controller)
        val view = controller.dispatch(own, { evidence() }, { t }, OfflineLocalResistanceTransport { _, _ ->
            LocalExchangeResult.ACCEPTED
        })
        assertEquals(LocalActuationStatus.UNAVAILABLE, view.status)
        assertEquals(LocalExchangeResult.UNCERTAIN, view.exchange)
    }

    @Test
    fun observedOverrideAndReadbackTimeoutNeverGenerateRestoration() {
        val queued = executor()
        val first = ticket(queued)
        queued.observe(evidence(4, t + 100), t + 100)
        assertEquals(LocalActuationStatus.UNAVAILABLE, queued.view().status)
        queued.dispatch(first, { evidence() }, { t + 100 }, OfflineLocalResistanceTransport { _, _ ->
            error("Cancelled ticket reached transport")
        })

        val waiting = executor()
        accepted(waiting, ticket(waiting))
        val override = waiting.observe(evidence(7, t + 100), t + 100)
        assertEquals(LocalActuationStatus.UNAVAILABLE, override.status)
        assertNull(waiting.request(6, LocalTargetKind.BASELINE, evidence(7, t + 100), t + 100))

        val timeout = executor()
        accepted(timeout, ticket(timeout))
        val repeated = evidence(5, t + 100)
        assertEquals(LocalActuationStatus.AWAITING_READBACK, timeout.observe(repeated, t + 100).status)
        assertEquals(LocalActuationStatus.UNAVAILABLE, timeout.observe(evidence(5, t + 3001), t + 3001).status)
    }

    @Test
    fun readbackMustBeNewFieldTwoObservationAndPauseDisarms() {
        val controller = executor()
        accepted(controller, ticket(controller))
        val reused = evidence(6).copy(requestedLevel = LocalActuationReading(6, "r-$t", t + 100))
        assertEquals(LocalActuationStatus.AWAITING_READBACK, controller.observe(reused, t + 100).status)
        assertEquals(LocalActuationStatus.UNAVAILABLE,
            controller.observe(evidence(6, t + 200).copy(mode = WorkoutMode.PAUSE), t + 200).status)
        assertNull(controller.request(7, LocalTargetKind.BASELINE, evidence(6, t + 300), t + 300))
    }

    @Test
    fun expiredArmAndRegressingObservationCannotAuthorize() {
        val old = executor()
        assertTrue(old.arm(evidence(), t))
        assertNull(old.request(6, LocalTargetKind.BASELINE, evidence(at = t + 2501), t + 2501))
        val controller = executor()
        val own = ticket(controller)
        val bad = evidence().copy(cadence = LocalActuationReading(65, "earlier", t - 1))
        controller.dispatch(own, { bad }, { t }, OfflineLocalResistanceTransport { _, _ ->
            error("Regressing evidence reached transport")
        })
        assertEquals(LocalActuationStatus.UNAVAILABLE, controller.view().status)
    }
}
