// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.NativeVo2Frame
import com.fitbaus.workout.NativeVo2Phase
import com.fitbaus.workout.NativeVo2Protocol
import com.fitbaus.workout.NativeVo2View
import com.fitbaus.workout.Vo2Assessment
import com.fitbaus.workout.Vo2ProfileInputs
import com.fitbaus.workout.WorkoutMetricReading
import com.fitbaus.workout.WorkoutEvidenceSource
import java.security.MessageDigest

internal object NativeVo2Workout {
    const val ID = "VO2MaxEstimation"
    const val ENABLED = false

    val frozen: FrozenWorkoutPlan by lazy {
        val body = listOf(
            listOf("W", ID, ID, "-", "VO₂ Max Estimation", "vo2_estimation", "300", "1200", "300"),
            listOf("P", "warmup", "warmup", "warmup_easy", "-", "-", "-", "-", "Assessment", "30", "250"),
            listOf("P", "sustain", "work", "aerobic_base", "-", "-", "-", "-", "Assessment", "30", "250"),
            listOf("P", "cooldown", "cooldown", "cooldown", "-", "-", "-", "-", "Assessment", "30", "250")
        ).joinToString("\n", postfix = "\n") { it.joinToString("\t") }
        val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        FrozenWorkoutPlan("FITBAUS_NATIVE_CATALOG\t1\tlegacy-hr-target-resolver\t1\t$digest\n$body")
    }

    fun isAssessment(plan: FrozenWorkoutPlan?): Boolean = plan?.plan?.id == ID

    fun inputs(age: Double?, massLbs: Double?): Vo2ProfileInputs? {
        if (age == null || age !in 10.0..100.0 || massLbs == null) return null
        val kg = massLbs * 0.45359237
        if (kg !in 20.0..250.0) return null
        return Vo2ProfileInputs(age, kg)
    }
}

internal data class NativeVo2Publication(
    val sessionId: String,
    val scope: AthleteScope,
    val continuity: String,
    val strapGeneration: String,
    val ownershipGeneration: Long,
    val issuedMs: Long,
    val hardCeiling: Double,
    val view: NativeVo2View,
) {
    fun target(now: Long, observed: WorkoutMetricReading?, hr: WorkoutMetricReading?): Int? {
        if (now - issuedMs !in 0L..1500L || observed == null ||
            observed.evidenceSource != WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK ||
            now - observed.receivedElapsedMs !in 0L..2500L || observed.value !in 0..10) return null
        val requested = view.targetResistance?.takeIf { it in 1..10 } ?: return null
        if (view.phase == NativeVo2Phase.COOLDOWN) return requested.takeIf { it <= observed.value }
        if (view.phase == NativeVo2Phase.COMPLETE || hr == null ||
            hr.evidenceSource != WorkoutEvidenceSource.DIRECT_HR ||
            hr.sourceId.substringBeforeLast('-') != strapGeneration ||
            now - hr.receivedElapsedMs !in 0L..2500L || hr.value !in 30..250 ||
            hr.value >= hardCeiling) return null
        if (requested > observed.value && hr.value >= hardCeiling - 12) return null
        return requested
    }
}

internal class NativeVo2Ride(
    private val sessionId: String,
    private val scope: AthleteScope,
    private val continuity: String,
    private val strapGeneration: String,
    private val ownershipGeneration: Long,
    val profile: Vo2ProfileInputs,
) {
    private val engine = NativeVo2Protocol(profile, NativeVo2Protocol.proFormNominalLevels(), continuity)
    private val hardCeiling = Vo2Assessment.submaxCeiling(Vo2Assessment.predictedHrMax(requireNotNull(profile.ageYears)))

    fun advance(frame: NativeVo2Frame): NativeVo2Publication =
        publication(engine.advance(frame), frame.nowElapsedMs)

    fun stop(reason: String, now: Long): NativeVo2Publication = publication(engine.stop(reason), now)

    fun matches(id: String, owner: AthleteScope?): Boolean = id == sessionId && owner == scope

    fun matchesSources(token: String, generation: String?, ownership: Long): Boolean =
        token == continuity && generation == strapGeneration && ownership == ownershipGeneration

    private fun publication(view: NativeVo2View, now: Long) =
        NativeVo2Publication(sessionId, scope, continuity, strapGeneration, ownershipGeneration, now, hardCeiling, view)
}
