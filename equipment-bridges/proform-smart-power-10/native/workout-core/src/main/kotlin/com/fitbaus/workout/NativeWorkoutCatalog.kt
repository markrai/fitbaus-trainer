// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public enum class NativePhaseKind { WARMUP, WORK, RECOVERY, COOLDOWN }

public data class NativeHeartRateTarget(
    public val display: String,
    public val min: Int,
    public val max: Int,
) {
    init { require(display.isNotBlank() && min >= 0 && max in 30..250 && min <= max) }
}

public data class NativePrescriptionPhase(
    public val phaseId: String,
    public val kind: NativePhaseKind,
    public val intensityId: String,
    public val detailName: String?,
    public val intervalIndex: Int?,
    public val activeStartSec: Int?,
    public val activeEndSec: Int?,
    public val heartRate: NativeHeartRateTarget,
) {
    init {
        require(phaseId.isNotBlank() && intensityId in INTENSITIES)
        require(detailName == null || detailName.isNotBlank())
        require(intervalIndex == null || intervalIndex > 0)
        require((activeStartSec == null) == (activeEndSec == null))
        if (activeStartSec != null) require(activeStartSec >= 0 && requireNotNull(activeEndSec) > activeStartSec)
    }

    private companion object {
        val INTENSITIES: Set<String> = setOf("warmup_easy", "aerobic_base", "threshold",
            "vo2_short", "vo2_long", "recovery", "cooldown", "strength_support")
    }
}

public data class NativeWorkoutPhaseState(
    public val phase: NativePrescriptionPhase,
    public val startMs: Long,
    public val endMs: Long,
    public val activeMs: Long,
) {
    public val remainingMs: Long get() = endMs - activeMs
}

public class NativeWorkoutPlan(
    public val id: String,
    public val day: String,
    public val variant: String?,
    public val name: String,
    public val intent: String,
    public val warmSec: Int,
    public val sustainSec: Int,
    public val coolSec: Int,
    phases: List<NativePrescriptionPhase>,
) {
    public val phases: List<NativePrescriptionPhase> = java.util.Collections.unmodifiableList(phases.toList())
    public val totalSec: Int get() = warmSec + sustainSec + coolSec

    private val warmup = requireNotNull(this.phases.firstOrNull())
    private val cooldown = requireNotNull(this.phases.lastOrNull())
    private val warmDetails = this.phases.filter { it.phaseId == "warmup" && it.activeStartSec != null }
    private val main = this.phases.filter { it.phaseId != "warmup" && it.phaseId != "cooldown" }

    init {
        require(id == if (variant == null) day else "$day:$variant")
        require(day in setOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday") ||
            (day == "VO2MaxEstimation" && variant == null && intent == "vo2_estimation" &&
                warmSec == 300 && sustainSec == 1200 && coolSec == 300))
        require(variant == null || variant.matches(Regex("[A-Za-z0-9_-]{1,32}")))
        require(name.isNotBlank() && intent.isNotBlank())
        require(warmSec in 1..86_400 && sustainSec in 1..86_400 && coolSec in 1..86_400 && totalSec <= 86_400)
        require(this.phases.size in 3..100)
        require(warmup.phaseId == "warmup" && warmup.kind == NativePhaseKind.WARMUP &&
            warmup.activeStartSec == null && warmup.intervalIndex == null && warmup.detailName == null)
        require(cooldown.phaseId == "cooldown" && cooldown.kind == NativePhaseKind.COOLDOWN &&
            cooldown.activeStartSec == null && cooldown.intervalIndex == null && cooldown.detailName == null)
        require(this.phases.count { it.phaseId == "warmup" } == warmDetails.size + 1)
        require(this.phases.count { it.phaseId == "cooldown" } == 1)
        require(this.phases == listOf(warmup) + warmDetails + main + listOf(cooldown))
        if (warmDetails.isNotEmpty()) {
            require(warmDetails.all { it.kind == NativePhaseKind.WARMUP && it.detailName != null && it.intervalIndex == null })
            validateCoverage(warmDetails, 0, warmSec)
        }
        require(main.isNotEmpty())
        require(main.all { it.kind == NativePhaseKind.WORK || it.kind == NativePhaseKind.RECOVERY })
        if (main.size == 1 && main.single().phaseId == "sustain") {
            require(main.single().activeStartSec == null && main.single().intervalIndex == null && main.single().detailName == null)
        } else {
            require(main.all { it.intervalIndex != null && it.detailName != null &&
                (it.phaseId.matches(Regex("sequence:[0-9]+")) || it.phaseId.matches(Regex("cycle:[0-9]+:[0-9]+"))) })
            require(main.map { it.phaseId }.distinct().size == main.size)
            validateCoverage(main, warmSec, warmSec + sustainSec)
        }
    }

    private fun validateCoverage(list: List<NativePrescriptionPhase>, first: Int, last: Int) {
        var cursor = first
        for (phase in list) {
            require(phase.activeStartSec == cursor)
            cursor = requireNotNull(phase.activeEndSec)
            require(cursor <= last)
        }
        require(cursor == last)
    }

    public fun phaseAt(activeMs: Long): NativeWorkoutPhaseState? {
        require(activeMs >= 0)
        val sec = activeMs / 1000L
        if (sec >= totalSec) return null
        if (sec < warmSec) {
            val phase = warmDetails.firstOrNull { sec >= requireNotNull(it.activeStartSec) && sec < requireNotNull(it.activeEndSec) }
                ?: warmup
            return NativeWorkoutPhaseState(phase, 0, warmSec * 1000L, activeMs)
        }
        val cooldownStart = warmSec + sustainSec
        if (sec >= cooldownStart) return NativeWorkoutPhaseState(cooldown, cooldownStart * 1000L, totalSec * 1000L, activeMs)
        val phase = if (main.size == 1 && main.single().phaseId == "sustain") main.single()
            else main.first { sec >= requireNotNull(it.activeStartSec) && sec < requireNotNull(it.activeEndSec) }
        return NativeWorkoutPhaseState(phase, (phase.activeStartSec ?: warmSec) * 1000L,
            (phase.activeEndSec ?: cooldownStart) * 1000L, activeMs)
    }
}

public class NativeWorkoutCatalog private constructor(
    public val sourceSha256: String,
    plans: List<NativeWorkoutPlan>,
) {
    public val plans: List<NativeWorkoutPlan> = java.util.Collections.unmodifiableList(plans.toList())

    public fun freeze(id: String): FrozenWorkoutPlan {
        val plan = plans.single { it.id == id }
        val rows = mutableListOf<List<Any>>(
            listOf("FITBAUS_NATIVE_CATALOG", SCHEMA_VERSION, RESOLVER_ID, RESOLVER_VERSION, sourceSha256),
            listOf("W", plan.id, plan.day, plan.variant ?: "-", plan.name, plan.intent,
                plan.warmSec, plan.sustainSec, plan.coolSec),
        )
        for (phase in plan.phases) {
            rows.add(listOf("P", phase.phaseId, phase.kind.name.lowercase(java.util.Locale.ROOT),
                phase.intensityId, phase.detailName ?: "-", phase.intervalIndex ?: "-",
                phase.activeStartSec ?: "-", phase.activeEndSec ?: "-", phase.heartRate.display,
                phase.heartRate.min, phase.heartRate.max))
        }
        return FrozenWorkoutPlan(rows.joinToString("\n", postfix = "\n") { it.joinToString("\t") })
    }

    public companion object {
        public const val SCHEMA_VERSION: Int = 1
        public const val RESOLVER_ID: String = "legacy-hr-target-resolver"
        public const val RESOLVER_VERSION: Int = 1

        public fun loadBundled(): NativeWorkoutCatalog {
            val stream = requireNotNull(NativeWorkoutCatalog::class.java.getResourceAsStream("/fitbaus/workout/catalog-v1.tsv"))
            return stream.bufferedReader(Charsets.UTF_8).use { parse(it.readText()) }
        }

        public fun parse(text: String): NativeWorkoutCatalog {
            require(text.length in 1..262_144)
            val lines = text.lineSequence().toList().let { if (it.lastOrNull() == "") it.dropLast(1) else it }
            val header = lines.first().split('\t')
            require(header.size == 5 && header.take(4) == listOf("FITBAUS_NATIVE_CATALOG", "1", RESOLVER_ID, "1"))
            require(header[4].matches(Regex("[a-f0-9]{64}")))
            val plans = mutableListOf<NativeWorkoutPlan>()
            var metadata: List<String>? = null
            val phases = mutableListOf<NativePrescriptionPhase>()
            fun finish() {
                val m = metadata ?: return
                plans.add(NativeWorkoutPlan(m[1], m[2], m[3].takeUnless { it == "-" }, m[4], m[5],
                    m[6].toInt(), m[7].toInt(), m[8].toInt(), phases.toList()))
                phases.clear()
            }
            fun optionalInt(value: String): Int? = value.takeUnless { it == "-" }?.toInt()
            for (line in lines.drop(1)) {
                val f = line.split('\t')
                require(f.none { it.isBlank() || it.length > 256 })
                when (f[0]) {
                    "W" -> {
                        require(f.size == 9)
                        finish()
                        require(plans.size < 32)
                        metadata = f
                    }
                    "P" -> {
                        require(metadata != null && f.size == 11 && phases.size < 100)
                        val kind = when (f[2]) {
                            "warmup" -> NativePhaseKind.WARMUP
                            "work" -> NativePhaseKind.WORK
                            "recovery" -> NativePhaseKind.RECOVERY
                            "cooldown" -> NativePhaseKind.COOLDOWN
                            else -> error("Unsupported phase kind")
                        }
                        phases.add(NativePrescriptionPhase(f[1], kind, f[3], f[4].takeUnless { it == "-" },
                            optionalInt(f[5]), optionalInt(f[6]), optionalInt(f[7]),
                            NativeHeartRateTarget(f[8], f[9].toInt(), f[10].toInt())))
                    }
                    else -> error("Unsupported catalog row")
                }
            }
            finish()
            require(plans.isNotEmpty() && plans.map { it.id }.distinct().size == plans.size)
            return NativeWorkoutCatalog(header[4], plans)
        }
    }
}
