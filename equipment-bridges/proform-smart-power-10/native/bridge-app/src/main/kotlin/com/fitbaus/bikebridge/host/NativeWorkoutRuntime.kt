// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.fitbaus.workout.NativeHeartRateObservation
import com.fitbaus.workout.NativeVo2Frame
import com.fitbaus.workout.NativeVo2Phase
import com.fitbaus.workout.NativeVo2View
import com.fitbaus.workout.Vo2Assessment
import com.fitbaus.workout.NativeWorkoutCatalog
import com.fitbaus.workout.NativeWorkoutPlan
import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.WorkoutClock
import com.fitbaus.workout.WorkoutHistoryEntry
import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.WorkoutEvidenceSource
import com.fitbaus.workout.WorkoutMetricReading
import com.fitbaus.workout.WorkoutCoordinator
import com.fitbaus.workout.WorkoutResult
import com.fitbaus.workout.WorkoutStatus
import com.fitbaus.workout.WorkoutView
import com.fitbaus.workout.WorkoutPhaseCue
import com.fitbaus.workout.WorkoutPhaseProjection
import com.fitbaus.workout.WorkoutPhaseCueTracker
import com.fitbaus.workout.NativeWorkoutAdvisory
import com.fitbaus.workout.AdvisoryBikeEvidence
import com.fitbaus.workout.WorkoutAdvisory
import com.fitbaus.bikebridge.protocol.WorkoutMode
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

internal class NativeWorkoutRuntime(
    context: Context,
    private val readHeartRate: () -> NativeHeartRateObservation? = { null },
    private val bikeReady: () -> Boolean = { false },
    private val controllerWorkout: ControllerWorkoutLifecycle? = null,
    private val stagingControl: StagingWorkoutControl? = null,
    private val onAthleteSelected: (AthleteScope, Boolean) -> Unit = { _, _ -> },
    private val readHrv: (AthleteScope) -> com.fitbaus.workout.NativeHrvSnapshot? = { null },
) : AutoCloseable {
    private val epoch = UUID.randomUUID().toString()
    private val sequence = AtomicLong()
    private val stagingMutations = AtomicInteger()
    private data class BikeReadings(
        val rpm: WorkoutMetricReading?,
        val watts: WorkoutMetricReading?,
        val resistance: WorkoutMetricReading?,
        val continuity: Long = 0L,
        val actualResistance: WorkoutMetricReading? = null,
    )
    private val bike = AtomicReference(BikeReadings(null, null, null))
    private val database = NativeWorkoutDatabase(context)
    private val preWorkoutHrv = PreWorkoutHrvCapture()
    private var vo2Ride: NativeVo2Ride? = null
    @Volatile private var vo2Publication: NativeVo2Publication? = null
    private val preferences = AthleteWorkoutPreferences(context)
    private val recommendationLoader = WorkoutRecommendationLoader(context)
    private val progressionService = AthleteProgressionService(
        available = { scope -> !closed && athleteScope() == scope && !importState.get().running },
        load = { scope ->
            val db = NativeWorkoutDatabase(context.applicationContext)
            try {
                db.readForAthlete(scope.athleteId) {
                    val progression = db.historicalProgression(detailed = true)
                    progression.copy(
                        hrv = HrvProgression.build(db.preWorkoutHrvHistory(scope.athleteId)),
                        vo2 = progression.vo2.copy(manual = HistoricalVo2Projection.manual(db.loadAthleteProfile())))
                }
            }
            finally { db.close() }
        },
    )
    @Volatile private var preferredWorkout: AthleteWorkoutPreference? = null
    @Volatile private var adaptivePreference: Pair<String, Boolean>? = null
    private val importDirectory = context.applicationContext.cacheDir
    private val importState = AtomicReference(HistoryImportStatus())
    private val capacityAvailable = { StatFs(context.filesDir.absolutePath).availableBytes >= ConsoleStorageMonitor.LOW_BYTES }
    private val coordinator = WorkoutCoordinator(database,
        newId = { UUID.randomUUID().toString() },
        clock = { WorkoutClock(SystemClock.elapsedRealtime(), System.currentTimeMillis()) },
        hasCapacity = capacityAvailable,
    )
    @Volatile private var selection: AthleteSelection? = null
    @Volatile private var localAthleteRoster: List<LocalAthlete> = emptyList()
    private val selectedAthlete: LocalAthlete? get() = selection?.athlete
    @Volatile private var closed = false
    @Volatile private var latest = WorkoutView(null, false, false)
    private var checkpoint: ScheduledFuture<*>? = null
    private var sampling: ScheduledFuture<*>? = null
    private val cueTracker = WorkoutPhaseCueTracker()
    @Volatile private var latestCue: WorkoutPhaseCue? = null
    private val advisoryEngine = NativeWorkoutAdvisory()
    private val recordingPolicy = ControllerRecordingPolicy()
    private data class AdvisoryPublication(
        val value: WorkoutAdvisory,
        val continuity: Long,
        val strapGeneration: String?,
    )
    @Volatile private var latestAdvisory: AdvisoryPublication? = null
    private var lastAdvisoryTrace: String? = null
    @Volatile private var catalog: NativeWorkoutCatalog? = null

    init {
        worker.execute {
            if (!closed) catalog = runCatching { NativeWorkoutCatalog.loadBundled() }.getOrElse {
                Log.e(TAG, "Structured workout catalog unavailable", it)
                null
            }
        }
        restore()
    }

    fun activeAthlete(): LocalAthlete? = selectedAthlete

    fun athleteRoster(): List<LocalAthlete> = if (closed) emptyList() else localAthleteRoster

    private fun withAvatar(athlete: LocalAthlete): LocalAthlete =
        athlete.copy(avatar = runCatching { preferences.avatar(athlete.id) }.getOrNull())

    fun setAthleteAvatar(scope: AthleteScope, icon: AthleteAvatarIcon, onResult: (WorkoutResult) -> Unit) {
        if (closed) { onResult(WorkoutResult.STORAGE_FAILED); return }
        worker.execute {
            val result = when {
                closed || !coordinator.view().ready -> WorkoutResult.STORAGE_FAILED
                athleteScope() != scope -> WorkoutResult.REJECTED
                else -> try {
                    val saved = preferences.saveAvatar(scope.athleteId, icon)
                    localAthleteRoster = localAthleteRoster.map {
                        if (it.id == scope.athleteId) it.copy(avatar = saved) else it
                    }
                    selection = selection?.let { it.copy(athlete = it.athlete.copy(avatar = saved)) }
                    WorkoutResult.APPLIED
                } catch (_: Exception) { WorkoutResult.STORAGE_FAILED }
            }
            try { onResult(result) } catch (_: Exception) { Log.w(TAG, "Avatar setting callback failed") }
        }
    }

    fun athleteScope(): AthleteScope? = selection?.scope

    fun preferredPlanId(athleteId: String): String? = preferredWorkout?.takeIf { it.athleteId == athleteId }?.planId

    fun adaptiveEnabled(): Boolean = adaptivePreference?.let {
        it.first == athleteScope()?.athleteId && it.second
    } == true

    fun setAdaptiveEnabled(scope: AthleteScope, enabled: Boolean, onResult: (WorkoutResult) -> Unit) {
        if (closed) { onResult(WorkoutResult.STORAGE_FAILED); return }
        worker.execute {
            val current = coordinator.view()
            val result = if (closed || !current.ready || current.session?.terminal == false ||
                importState.get().running || athleteScope() != scope) WorkoutResult.REJECTED
            else try {
                preferences.setAdaptiveEnabled(scope.athleteId, enabled)
                adaptivePreference = scope.athleteId to enabled
                invalidateRecommendation()
                WorkoutResult.APPLIED
            } catch (_: Exception) { WorkoutResult.STORAGE_FAILED }
            try { onResult(result) } catch (_: Exception) { Log.w(TAG, "Adaptive setting callback failed") }
        }
    }

    fun adaptivePreview(id: String): FrozenWorkoutPlan? {
        val scope = athleteScope() ?: return null
        if (!adaptiveEnabled()) return null
        return recommendationLoader.adaptive(scope)?.takeUnless { it.failed }?.plans?.get(id)
    }

    fun adaptiveEvidenceReason(id: String): String = athleteScope()?.let(recommendationLoader::adaptive)
        ?.reasons?.get(id) ?: "No usable current-period attempt or historical response for this workout"

    fun adaptiveEvidenceReady(): Boolean = athleteScope()?.let(recommendationLoader::adaptive) != null

    fun adaptiveEvidenceFailed(): Boolean = athleteScope()?.let(recommendationLoader::adaptive)?.failed == true

    fun recommendation(): RecommendationPublication? = athleteScope()?.let(recommendationLoader::current)

    fun invalidateRecommendation() = recommendationLoader.invalidate()

    fun readProgression(scope: AthleteScope): AthleteProgressionSnapshot = progressionService.read(scope)

    fun currentProgression(scope: AthleteScope): AthleteProgressionSnapshot? = progressionService.current(scope)

    fun requestProgression(scope: AthleteScope): ProgressionRequestState = progressionService.request(scope)

    fun invalidateProgression() = progressionService.invalidate()

    fun requestRecommendation() {
        val scope = athleteScope() ?: return
        val available = catalog ?: return
        if (available.plans.isEmpty()) return
        fun eligible(): Boolean {
            val current = view()
            return !closed && athleteScope() == scope && current.ready && !current.storageError &&
                current.session?.terminal != false && !importState.get().running
        }
        if (eligible()) recommendationLoader.request(scope, available, adaptiveEnabled(), ::eligible)
    }

    private fun publishAthlete(athlete: LocalAthlete, onlyAthlete: Boolean) {
        val previous = selectedAthlete?.id
        if (previous != athlete.id) {
            invalidateRecommendation()
            preferredWorkout = runCatching { preferences.read(athlete.id) }.getOrNull()
            adaptivePreference = athlete.id to runCatching { preferences.adaptiveEnabled(athlete.id) }.getOrDefault(false)
            database.clearPending()
            preWorkoutHrv.reset()
            vo2Ride = null
            vo2Publication = null
            resetBikeReadings()
            advisoryEngine.reset()
            recordingPolicy.clear()
            lastAdvisoryTrace = null
        }
        val scope = selection?.scope?.takeIf { it.athleteId == athlete.id }
            ?: AthleteScope(athlete.id, UUID.randomUUID().toString())
        selection = AthleteSelection(withAvatar(athlete), scope)
        if (previous != athlete.id) invalidateProgression()
        if (previous != athlete.id) runCatching { onAthleteSelected(scope, onlyAthlete) }
            .onFailure { Log.w(TAG, "Athlete peripheral binding unavailable") }
    }

    fun choosePreferredWorkout(expectedAthlete: String, planId: String?, onResult: (WorkoutResult) -> Unit,
        expectedScope: AthleteScope? = null) {
        if (closed) {
            onResult(WorkoutResult.STORAGE_FAILED)
            return
        }
        worker.execute {
            val current = coordinator.view()
            val result = when {
                closed || !current.ready -> WorkoutResult.STORAGE_FAILED
                current.session?.terminal == false || importState.get().running || selectedAthlete?.id != expectedAthlete ||
                    (expectedScope != null && athleteScope() != expectedScope) ||
                    (planId != null && selectablePlans().none { it.id == planId }) -> WorkoutResult.REJECTED
                else -> try {
                    preferredWorkout = preferences.save(expectedAthlete, planId)
                    WorkoutResult.APPLIED
                } catch (_: Exception) { WorkoutResult.STORAGE_FAILED }
            }
            try { onResult(result) } catch (_: Exception) { Log.w(TAG, "Workout preference callback failed") }
        }
    }

    fun view(): WorkoutView = latest

    fun changeAthlete(expectedId: String, change: LocalAthleteChange, expectedScope: AthleteScope? = null,
        onResult: (Result<LocalAthlete>) -> Unit) {
        if (closed) {
            onResult(Result.failure(IllegalStateException("Workout service unavailable")))
            return
        }
        worker.execute {
            val result = runCatching {
                val current = coordinator.view()
                check(!closed && current.ready && !current.storageError &&
                    current.session?.terminal != false && !importState.get().running) {
                    "Finish or discard the workout and wait for imports to finish"
                }
                check(controllerWorkout == null || controllerWorkout.view().canStart) {
                    "End the bike session before switching athletes"
                }
                check(expectedScope == null || athleteScope() == expectedScope) { "Selected athlete changed; try again" }
                database.changeAthlete(expectedId, change).also {
                    publishAthlete(it, onlyAthlete = false)
                    localAthleteRoster = runCatching { database.localAthletes() }.getOrDefault(emptyList()).map(::withAvatar)
                }
            }
            try { onResult(result) } catch (_: Exception) { Log.w(TAG, "Athlete selection callback failed") }
        }
    }

    fun historyImportStatus(): HistoryImportStatus = importState.get()

    fun importHistory(source: HistoryImportSource, linkConfirmed: Boolean, expectedScope: AthleteScope): Boolean {
        val current = view()
        if (closed || !current.ready || current.storageError || current.session?.terminal == false) return false
        if (athleteScope() != expectedScope) return false
        val expectedAthlete = expectedScope.athleteId
        val previous = importState.get()
        if (previous.running || !importState.compareAndSet(previous,
                HistoryImportStatus(running = true, message = "Verifying archive…"))) return false
        invalidateProgression()
        worker.execute {
            var copy: java.io.File? = null
            try {
                val durable = coordinator.view()
                historyRequire(!closed && durable.ready && !durable.storageError && durable.session?.terminal != false,
                    "Finish or discard the current workout before importing")
                historyRequire(athleteScope() == expectedScope && database.athleteId() == expectedAthlete,
                    "Selected athlete changed; confirm import again")
                copy = source.privateCopy(importDirectory)
                val result = database.importHistory(copy, source.expectedSha, linkConfirmed) { processed, total ->
                    importState.set(HistoryImportStatus(true, processed, total,
                        if (processed == total) "Verifying and committing history…" else "Importing history…"))
                }
                invalidateProgression()
                val count = result.receipt.counts.getValue(HistoryStore.WORKOUTS)
                val total = result.receipt.counts.values.sum()
                importState.set(HistoryImportStatus(false, total, total,
                    if (result.outcome == HistoryImportOutcome.ALREADY_IMPORTED) "$count workouts already imported"
                    else "$count workouts imported", succeeded = true))
            } catch (error: Exception) {
                val reason = if (error is HistoryFormatException) error.message else null
                importState.set(HistoryImportStatus(message = reason ?: "History import failed. Check storage and archive."))
                Log.w(TAG, "History import failed: " + error.javaClass.simpleName)
            } finally {
                invalidateProgression()
                invalidateRecommendation()
                copy?.delete()
            }
        }
        return true
    }

    fun controllerWorkoutView(): ControllerWorkoutView? = controllerWorkout?.view()

    fun stagingView(): LocalActuationView? = stagingControl?.view()

    fun automaticResistanceEnabled(): Boolean = stagingControl?.automaticEnabled() == true

    fun automaticResistanceReason(): String? = stagingControl?.automaticReason()

    fun canEnableAutomaticResistance(): Boolean = !NativeVo2Workout.isAssessment(latest.session?.frozenPlan) &&
        stagingControl?.canEnableAutomatic() == true

    fun enableAutomaticResistance(): Boolean = !NativeVo2Workout.isAssessment(latest.session?.frozenPlan) &&
        stagingControl?.enableAutomatic() == true

    fun stagingMutationInProgress(): Boolean = stagingMutations.get() != 0

    fun stagingOffer(): StagingResistanceOffer? =
        if (NativeVo2Workout.isAssessment(latest.session?.frozenPlan)) null else stagingControl?.offer()

    fun queueStagingTest(offer: StagingResistanceOffer): Boolean =
        !NativeVo2Workout.isAssessment(latest.session?.frozenPlan) && stagingControl?.queue(offer) == true

    fun cancelStagingTest() {
        stagingControl?.cancel()
    }

    fun stagingContext(): StagingWorkoutContext? {
        if (stagingControl == null || closed || stagingMutations.get() != 0) return null
        val current = latest
        val session = current.session ?: return null
        if (!current.ready || current.storageError || session.status != WorkoutStatus.RUNNING ||
            session.frozenPlan == null || !bikeReady()) return null
        val now = SystemClock.elapsedRealtime()
        val active = session.activeAt(now)
        val end = session.plannedEndMs ?: return null
        if (active >= end) return null
        val phase = WorkoutPhaseProjection.project(session, active)?.key ?: return null
        val controller = controllerWorkout?.view() ?: return null
        val hr = readHeartRate()?.takeIf { it.bpm in 30..250 &&
            now - it.receivedElapsedMs in 0L..2500L && it.sourceSampleId.isNotBlank() }
        val generation = hr?.sourceSampleId?.substringBeforeLast('-') ?: "no-strap"
        if (generation.isBlank() || latest !== current || stagingMutations.get() != 0 || closed) return null
        if (NativeVo2Workout.isAssessment(session.frozenPlan)) {
            val publication = vo2Publication ?: return null
            val observations = bike.get()
            if (publication.sessionId != session.id || publication.scope != athleteScope() ||
                publication.continuity != vo2Continuity(observations) ||
                publication.ownershipGeneration != controller.ownershipGeneration ||
                (publication.strapGeneration != generation && publication.view.phase != NativeVo2Phase.COOLDOWN) ||
                now - publication.issuedMs !in 0L..1500L || latest !== current) return null
            val reading = hr?.let {
                WorkoutMetricReading(it.bpm, it.sourceSampleId, it.receivedElapsedMs, WorkoutEvidenceSource.DIRECT_HR)
            }
            val target = publication.target(now, observations.resistance, reading)
            val stage = publication.view
            return StagingWorkoutContext(session.id, "vo2:" + stage.phase.name + ":" + stage.phaseStartSecond,
                stage.phaseStartSecond * 1000, controller, publication.strapGeneration,
                hr?.let { LocalActuationReading(it.bpm, it.sourceSampleId, it.receivedElapsedMs) },
                target, observations.resistance?.value, publication.issuedMs,
                referenceRequiresHr = stage.phase != NativeVo2Phase.COOLDOWN)
        }
        val reference = advisory()?.takeIf { it.visibleFor(phase, now) }
        return StagingWorkoutContext(session.id, phase.phaseId, phase.startMs, controller, generation,
            hr?.let { LocalActuationReading(it.bpm, it.sourceSampleId, it.receivedElapsedMs) },
            reference?.referenceResistance, reference?.observedResistance, reference?.issuedElapsedMs,
            referenceRequiresHr = reference?.requiresFreshHeartRate == true)
    }

    fun isControllerPaused(id: String?): Boolean = recordingPolicy.isAutomaticPause(id)

    fun phaseCue(): WorkoutPhaseCue? = if (closed) null else latestCue

    fun equipmentStateObservationActive(): Boolean {
        val current = latest
        val session = current.session ?: return false
        return !closed && current.ready && session.status == WorkoutStatus.RUNNING &&
            session.plannedEndMs?.let { session.activeAt(SystemClock.elapsedRealtime()) >= it } != true
    }

    fun advisory(): WorkoutAdvisory? {
        if (closed || !bikeReady() || NativeVo2Workout.isAssessment(latest.session?.frozenPlan)) return null
        val published = latestAdvisory ?: return null
        val observations = bike.get()
        val hr = readHeartRate()
        val now = SystemClock.elapsedRealtime()
        val resistance = observations.resistance ?: return null
        val cadence = observations.rpm ?: return null
        val needsHr = stagingControl == null || published.value.requiresFreshHeartRate
        if (needsHr && (hr == null || hr.bpm !in 30..250 ||
                published.strapGeneration != hr.sourceSampleId.substringBeforeLast('-') ||
                now - hr.receivedElapsedMs !in 0L..2500L)) return null
        if (published.continuity != observations.continuity ||
            now - resistance.receivedElapsedMs !in 0L..2500L ||
            now - cadence.receivedElapsedMs !in 0L..2500L ||
            resistance.value != published.value.observedResistance || cadence.value !in 5..250) return null
        return published.value
    }

    private fun updateAdvisory() {
        if (NativeVo2Workout.isAssessment(coordinator.view().session?.frozenPlan)) {
            latestAdvisory = null
            advisoryEngine.reset()
            return
        }
        val observations = bike.get()
        val hr = readHeartRate()
        val value = advisoryEngine.update(coordinator.view(),
            AdvisoryBikeEvidence(bikeReady(), observations.continuity, observations.resistance, observations.rpm),
            hr, SystemClock.elapsedRealtime(), allowZeroBootstrap = stagingControl != null,
            allowBaselineWithoutHr = stagingControl != null)
        latestAdvisory = AdvisoryPublication(value, observations.continuity, hr?.sourceSampleId?.substringBeforeLast('-'))
        val key = value.key
        if (key == null) {
            lastAdvisoryTrace = null
            return
        }
        val trace = "phase=${key.phaseId} status=${value.status} observedR=${value.observedResistance} " +
            "referenceR=${value.referenceResistance} rpm=${value.observedCadence} referenceRpm=${value.referenceCadence}"
        val signature = "${key.sessionId}:${key.startMs}:${value.status}:${value.observedResistance}:${value.referenceResistance}"
        val evaluation = value.evaluation?.takeUnless { it.deferred }
        if (signature != lastAdvisoryTrace || evaluation != null) {
            lastAdvisoryTrace = signature
            Log.i(TAG, "Workout guidance: $trace evaluation=${evaluation?.classification?.reason ?: "-"}")
        }
    }

    fun observeBike(rpm: Int?, watts: Int?, resistance: Int?, resistancePolled: Boolean,
        actual: Int? = null, actualPolled: Boolean = false) {
        if (closed) return
        val now = SystemClock.elapsedRealtime()
        val current = latest
        val owner = athleteScope()
        val wall = System.currentTimeMillis()
        val recentlyFinished = current.session?.endedWallMs?.let {
            wall - it < PreWorkoutHrvCapture.POST_WORKOUT_QUIET_MS
        } == true
        val stationary = current.ready && !current.storageError && current.session?.terminal != false &&
            !importState.get().running && !recentlyFinished && controllerWorkout?.view()?.canStart == true &&
            rpm == 0 && watts == 0 && owner != null
        if (stationary) {
            val hr = readHeartRate()
            val reading = if (hr == null) null else readHrv(owner)
            preWorkoutHrv.observe(owner, hr?.sourceSampleId?.substringBeforeLast('-'), athleteScope() == owner,
                SystemClock.elapsedRealtime(), System.currentTimeMillis(), reading)
        } else preWorkoutHrv.reset()
        if (current.session?.status != WorkoutStatus.RUNNING || !current.ready) return
        val old = bike.get()
        val id = "$epoch:${old.continuity}:${sequence.incrementAndGet()}"
        bike.compareAndSet(old, BikeReadings(rpm?.let { WorkoutMetricReading(it, id, now, WorkoutEvidenceSource.CONTROLLER_CADENCE) },
            watts?.let { WorkoutMetricReading(it, id, now, WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS) },
            if (resistancePolled) resistance?.let { WorkoutMetricReading(it, id, now, WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK) } else old.resistance,
            old.continuity,
            if (actualPolled) actual?.let { WorkoutMetricReading(it, id, now, WorkoutEvidenceSource.CONTROLLER_ACTUAL_LEVEL_READBACK) }
            else old.actualResistance))
    }

    fun clearBike() {
        preWorkoutHrv.reset()
        stagingControl?.cancel("Bike telemetry lost")
        resetBikeReadings()
    }

    private fun resetBikeReadings() {
        while (true) {
            val old = bike.get()
            if (bike.compareAndSet(old, BikeReadings(null, null, null, old.continuity + 1))) break
        }
        latestAdvisory = null
    }

    fun deleteHistory(key: HistoryKey, expectedScope: AthleteScope, onResult: (WorkoutResult) -> Unit) {
        worker.execute {
            val current = coordinator.view()
            val result = when {
                closed || !current.ready -> WorkoutResult.STORAGE_FAILED
                importState.get().running || current.session?.terminal == false -> WorkoutResult.REJECTED
                athleteScope() != expectedScope -> WorkoutResult.REJECTED
                key.origin == HistoryOrigin.NATIVE -> coordinator.deleteCompletedHistory(key.sessionId) {
                    database.deleteHistory(key)
                }.also { publish() }
                else -> try {
                    if (database.deleteHistory(key)) WorkoutResult.APPLIED else WorkoutResult.NO_OP
                } catch (_: Exception) {
                    WorkoutResult.STORAGE_FAILED
                }
            }
            if (result == WorkoutResult.APPLIED) invalidateRecommendation()
            if (result == WorkoutResult.APPLIED) invalidateProgression()
            try { onResult(result) } catch (_: Exception) { Log.w(TAG, "History deletion callback failed") }
        }
    }

    fun history(offset: Int, onResult: (Result<List<WorkoutHistoryEntry>>) -> Unit) {
        if (closed) {
            onResult(Result.failure(IllegalStateException("Workout runtime closed")))
            return
        }
        worker.execute {
            val result = runCatching {
                check(!closed)
                database.history(offset)
            }
            try { onResult(result) } catch (_: Exception) { Log.w(TAG, "History callback failed") }
        }
    }

    fun restore(onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        if (!view().ready) database.clearPending()
        this.restore()
    }

    fun plans(): List<NativeWorkoutPlan> = catalog?.plans.orEmpty()

    fun selectablePlans(): List<NativeWorkoutPlan> =
        if (NativeVo2Workout.ENABLED) plans() + NativeVo2Workout.frozen.plan else plans()

    fun assessmentView(id: String?): NativeVo2View? =
        vo2Publication?.takeIf { it.sessionId == id && it.scope == athleteScope() }?.view

    private fun vo2Continuity(observations: BikeReadings): String = epoch + ":" + observations.continuity

    private fun WorkoutCoordinator.startVo2(expectedAthlete: String): WorkoutResult {
        if (!NativeVo2Workout.ENABLED || selectedAthlete?.id != expectedAthlete || !bikeReady() ||
            stagingControl?.enabled() != true || controllerWorkout?.view()?.canStart != true)
            return WorkoutResult.REJECTED
        val owner = athleteScope() ?: return WorkoutResult.REJECTED
        val profile = database.loadAthleteProfile()?.takeIf { it.athleteId == owner.athleteId }
            ?: return WorkoutResult.REJECTED
        val inputs = NativeVo2Workout.inputs(profile.demographics.ageYears, profile.demographics.bodyMassLbs)
            ?: return WorkoutResult.REJECTED
        val now = SystemClock.elapsedRealtime()
        val hr = readHeartRate()?.takeIf {
            it.bpm in 30..250 && now - it.receivedElapsedMs in 0L..2500L &&
                it.bpm < Vo2Assessment.submaxCeiling(Vo2Assessment.predictedHrMax(requireNotNull(inputs.ageYears))) - 12
        } ?: return WorkoutResult.REJECTED
        val generation = hr.sourceSampleId.substringBeforeLast('-').takeIf { it.isNotBlank() }
            ?: return WorkoutResult.REJECTED
        val result = startControllerWorkout(NativeVo2Workout.frozen)
        if (result == WorkoutResult.APPLIED) {
            val session = requireNotNull(view().session)
            val controller = requireNotNull(controllerWorkout).view()
            vo2Ride = NativeVo2Ride(session.id, owner, vo2Continuity(bike.get()), generation,
                controller.ownershipGeneration, inputs)
            vo2Publication = null
        }
        return result
    }

    fun start(expectedAthlete: String, onResult: (WorkoutResult) -> Unit) = submit(onResult) {
        if (selectedAthlete?.id != expectedAthlete) WorkoutResult.REJECTED else startControllerWorkout(null)
    }

    fun startStructured(id: String, expectedAthlete: String, onResult: (WorkoutResult) -> Unit,
        expectedPreview: FrozenWorkoutPlan? = null) = submit(onResult) {
        if (selectedAthlete?.id != expectedAthlete) return@submit WorkoutResult.REJECTED
        if (id == NativeVo2Workout.ID) return@submit startVo2(expectedAthlete)
        val plan: FrozenWorkoutPlan = catalog?.let { available ->
            if (available.plans.none { it.id == id }) null else available.freeze(id)
        } ?: return@submit WorkoutResult.REJECTED
        val preview = adaptivePreview(id)
        if (expectedPreview?.adaptiveReceipt != null && preview != expectedPreview) return@submit WorkoutResult.REJECTED
        val frozen = if (expectedPreview?.adaptiveReceipt != null) expectedPreview else plan
        startControllerWorkout(frozen)
    }

    fun earlyCooldown(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult, preserveAutomatic = true) {
        if (controllerWorkout != null && (view().session?.status != WorkoutStatus.RUNNING ||
            !controllerWorkout.view().canResumeRecording || controllerWorkout.view().mode != WorkoutMode.RUNNING))
            WorkoutResult.REJECTED else {
            if (NativeVo2Workout.isAssessment(view().session?.frozenPlan) && view().session?.id == id) {
                vo2Ride?.let { vo2Publication = it.stop("early_cooldown", SystemClock.elapsedRealtime()) }
            }
            this.earlyCooldown(id)
        }
    }

    fun pause(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult, preservePause = true) {
        val current = view().session
        if (current?.id == id && current.status == WorkoutStatus.PAUSED && recordingPolicy.isAutomaticPause(id)) {
            recordingPolicy.clear()
            WorkoutResult.APPLIED
        } else {
            if (current?.id == id) recordingPolicy.clear()
            this.pause(id)
        }
    }

    fun resume(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult, preservePause = true) {
        if (NativeVo2Workout.isAssessment(view().session?.frozenPlan)) return@submit WorkoutResult.REJECTED
        val controller = controllerWorkout
        if (controller == null) this.resume(id)
        else recordingPolicy.resume(this, id, controller.view(), controller::start,
            controller::endWhenStationary, { closed })
    }

    fun finish(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        this.finish(id)
    }

    fun retrySave(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) { this.retrySave(id) }

    fun discard(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        this.discard(id)
    }

    fun endBikeSession(onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        if (controllerWorkout?.end() == true) WorkoutResult.APPLIED else WorkoutResult.REJECTED
    }

    private fun WorkoutCoordinator.startControllerWorkout(plan: FrozenWorkoutPlan?): WorkoutResult {
        if (importState.get().running) return WorkoutResult.REJECTED
        val controller = controllerWorkout ?: return start(plan)
        val current = view()
        if (!current.ready) return WorkoutResult.STORAGE_FAILED
        if (current.session?.terminal == false || closed || !runCatching { capacityAvailable() }.getOrDefault(false))
            return WorkoutResult.REJECTED
        val owner = athleteScope()
        val candidate = preWorkoutHrv.take(owner, SystemClock.elapsedRealtime())
        if (!controller.start()) return WorkoutResult.REJECTED
        if (closed) {
            controller.endWhenStationary()
            return WorkoutResult.REJECTED
        }
        recordingPolicy.clear()
        val result = start(plan)
        if (result != WorkoutResult.APPLIED) controller.endWhenStationary()
        else view().session?.let { session ->
            if (candidate != null && athleteScope() == owner && candidate.scope == owner) {
                runCatching { database.attachPreWorkoutHrv(session, candidate) }
                    .onFailure { Log.w(TAG, "Pre-workout HRV could not be saved") }
            }
            if (plan != null) stagingControl?.startAutomatic(session.id)
        }
        return result
    }

    private fun submit(onResult: (WorkoutResult) -> Unit = {}, preserveAutomatic: Boolean = false,
        preservePause: Boolean = false, action: WorkoutCoordinator.() -> WorkoutResult) {
        if (closed) {
            onResult(WorkoutResult.STORAGE_FAILED)
            return
        }
        if (importState.get().running) {
            onResult(WorkoutResult.REJECTED)
            return
        }
        if (stagingControl != null) {
            stagingMutations.incrementAndGet()
            if (preserveAutomatic) stagingControl.phaseChange()
            else if (!preservePause) cancelStagingTest()
        }
        worker.execute {
            try {
                if (closed) {
                    onResult(WorkoutResult.STORAGE_FAILED)
                    return@execute
                }
                if (importState.get().running) {
                    onResult(WorkoutResult.REJECTED)
                    return@execute
                }
                reconcileControllerRecording()
                collect()
                val result = coordinator.action()
                reconcileControllerRecording()
                publish()
                try { onResult(result) } catch (_: Exception) {
                    Log.w(TAG, "Workout callback failed")
                }
            } finally {
                if (stagingControl != null) stagingMutations.decrementAndGet()
            }
        }
    }

    private fun reconcileControllerRecording(): Boolean {
        val controller = controllerWorkout?.view() ?: return false
        val current = coordinator.view()
        val session = current.session
        if (!current.ready || session == null) {
            recordingPolicy.clear()
            return false
        }
        if (NativeVo2Workout.isAssessment(session.frozenPlan) && session.status != WorkoutStatus.RUNNING) {
            recordingPolicy.clear()
            return false
        }
        val adjustment = recordingPolicy.reconcile(session.id, session.status, controller)
        if (adjustment == RecordingAdjustment.Pause) {
            val normalPause = (controller.owned && controller.mode == WorkoutMode.PAUSE) ||
                (stagingControl?.isPausedForResume() == true &&
                    (controller.mode == WorkoutMode.IDLE || (controller.owned && controller.mode == WorkoutMode.RESULTS)))
            if (normalPause) stagingControl?.pauseAutomatic()
            else stagingControl?.cancel("Bike session unavailable")
        }
        val result = when (adjustment) {
            RecordingAdjustment.None -> return false
            RecordingAdjustment.Pause -> coordinator.pause(session.id)
            RecordingAdjustment.Resume -> coordinator.resume(session.id)
        }
        if (result != WorkoutResult.APPLIED || coordinator.view().session?.status !in
            setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED)) recordingPolicy.clear()
        Log.i(TAG, "Controller recording adjustment=$adjustment result=$result mode=${controller.mode}")
        return true
    }

    private fun collect() {
        val view = coordinator.view()
        val session = view.session ?: return
        if (!view.ready || session.status != WorkoutStatus.RUNNING) return
        val controller = controllerWorkout?.view()
        if (controller != null && (!controller.canResumeRecording || controller.mode != WorkoutMode.RUNNING)) return
        val now = SystemClock.elapsedRealtime()
        val observations = bike.get()
        observations.rpm?.let { database.observe(session, WorkoutMetric.RPM, it, now) }
        observations.watts?.let { database.observe(session, WorkoutMetric.WATTS, it, now) }
        observations.resistance?.let { database.observe(session, WorkoutMetric.RESISTANCE, it, now) }
        observations.actualResistance?.let { database.observe(session, WorkoutMetric.ACTUAL_RESISTANCE, it, now) }
        readHeartRate()?.let {
            database.observe(session, WorkoutMetric.HR,
                WorkoutMetricReading(it.bpm, it.sourceSampleId, it.receivedElapsedMs, WorkoutEvidenceSource.DIRECT_HR), now)
        }
    }

    private fun tickVo2(): Boolean {
        val current = coordinator.view()
        val session = current.session ?: return false
        if (!NativeVo2Workout.isAssessment(session.frozenPlan) || session.status != WorkoutStatus.RUNNING) return false
        val ride = vo2Ride?.takeIf { it.matches(session.id, athleteScope()) }
        if (ride == null || current.storageError || !current.ready || session.unknownGap || session.pausedMs != 0L) {
            stagingControl?.cancel("Assessment interrupted")
            vo2Publication = null
            return coordinator.finish(session.id) != WorkoutResult.NO_OP
        }
        val now = SystemClock.elapsedRealtime()
        val observations = bike.get()
        val controller = controllerWorkout?.view()
        val hr = readHeartRate()?.let {
            WorkoutMetricReading(it.bpm, it.sourceSampleId, it.receivedElapsedMs, WorkoutEvidenceSource.DIRECT_HR)
        }
        val sourcesMatch = ride.matchesSources(vo2Continuity(observations),
            hr?.sourceId?.substringBeforeLast('-'), controller?.ownershipGeneration ?: -1L)
        val prior = vo2Publication?.view
        val frame = NativeVo2Frame(session.activeAt(now) / 1000, now, vo2Continuity(observations),
            bikeReady() && controller?.canResumeRecording == true && controller.mode == WorkoutMode.RUNNING,
            hr, observations.rpm, observations.watts, observations.resistance)
        val publication = if (!sourcesMatch && prior?.phase != NativeVo2Phase.COOLDOWN && hr != null)
            ride.stop("interrupted", now)
        else if (stagingControl?.automaticEnabled() != true && prior != null && prior.phase != NativeVo2Phase.COOLDOWN)
            ride.stop("controller_lost", now)
        else ride.advance(frame)
        vo2Publication = publication
        val stage = publication.view
        if (stage.phase == NativeVo2Phase.COOLDOWN && prior?.phase != NativeVo2Phase.COOLDOWN &&
            session.earlyCooldownMs == null && session.activeAt(now) < requireNotNull(session.frozenPlan).scheduledCooldownMs) {
            stagingControl?.phaseChange()
            return coordinator.earlyCooldown(session.id) != WorkoutResult.NO_OP
        }
        return false
    }

    private fun publish() {
        val previous = latest
        val next = coordinator.view()
        if (NativeVo2Workout.isAssessment(next.session?.frozenPlan) && next.session?.status != WorkoutStatus.RUNNING) {
            stagingControl?.cancel("Assessment ended or interrupted")
            vo2Ride = null
            vo2Publication = null
        } else if (!NativeVo2Workout.isAssessment(next.session?.frozenPlan)) {
            vo2Ride = null
            vo2Publication = null
        }
        if (next.ready && next.session?.status == WorkoutStatus.PAUSED) stagingControl?.pauseAutomatic()
        latest = next
        if (next.session?.status == WorkoutStatus.COMPLETED &&
            (previous.session?.id != next.session?.id || previous.session?.status != WorkoutStatus.COMPLETED))
            invalidateProgression()
        if (previous.session?.id != next.session?.id || previous.session?.status != next.session?.status || previous.ready != next.ready)
            invalidateRecommendation()
        if (next.ready && selectedAthlete == null) {
            runCatching {
                val athletes = database.localAthletes()
                publishAthlete(athletes.single { it.active }, athletes.size == 1)
                localAthleteRoster = athletes.map(::withAvatar)
            }.onFailure { Log.w(TAG, "Athlete publication unavailable") }
        }
        latestCue = cueTracker.update(latest, SystemClock.elapsedRealtime())
        updateAdvisory()
        if (latest.storageError && !previous.storageError) Log.e(TAG, "Workout persistence unavailable; restore required")
        val session = latest.session
        if (controllerWorkout != null && (latest.storageError || (previous.session?.terminal == false &&
            (session == null || session.terminal || session.status in setOf(WorkoutStatus.FINALIZING, WorkoutStatus.SAVE_FAILED))))) {
            controllerWorkout.endWhenStationary()
        }
        val recording = !closed && latest.ready && session?.status == WorkoutStatus.RUNNING
        if (!recording) {
            if (!latest.ready || session?.status != WorkoutStatus.PAUSED) cancelStagingTest()
            resetBikeReadings()
        }
        val monitor = recording || (!closed && latest.ready && controllerWorkout != null &&
            session?.status == WorkoutStatus.PAUSED)
        if (!monitor) {
            sampling?.cancel(false)
            sampling = null
            recordingPolicy.clear()
        } else if (sampling == null) {
            sampling = worker.scheduleWithFixedDelay({
                if (!closed) {
                    if (reconcileControllerRecording()) {
                        publish()
                        return@scheduleWithFixedDelay
                    }
                    collect()
                    if (tickVo2()) {
                        publish()
                        return@scheduleWithFixedDelay
                    }
                    val current = coordinator.view().session
                    if (current?.plannedEndMs != null && current.status == WorkoutStatus.RUNNING) {
                        val result = coordinator.completeIfDue(current.id)
                        if (result != WorkoutResult.NO_OP) publish()
                        else {
                            latestCue = cueTracker.update(coordinator.view(), SystemClock.elapsedRealtime())
                            updateAdvisory()
                        }
                    }
                }
            }, 0L, 500L, TimeUnit.MILLISECONDS)
        }
        val needsCheckpoint = !closed && latest.ready && session != null &&
            session.status in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED)
        if (!needsCheckpoint || previous.session?.id != session?.id) {
            checkpoint?.cancel(false)
            checkpoint = null
        }
        if (needsCheckpoint && checkpoint == null) {
            val id = requireNotNull(session).id
            checkpoint = worker.schedule({
                checkpoint = null
                if (!closed) {
                    reconcileControllerRecording()
                    collect()
                    if (stagingControl != null) stagingMutations.incrementAndGet()
                    try {
                        coordinator.checkpoint(id)
                        publish()
                    } finally {
                        if (stagingControl != null) stagingMutations.decrementAndGet()
                    }
                }
            }, CHECKPOINT_MS, TimeUnit.MILLISECONDS)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        preWorkoutHrv.reset()
        recommendationLoader.close()
        progressionService.close()
        cancelStagingTest()
        worker.execute {
            sampling?.cancel(false)
            sampling = null
            checkpoint?.cancel(false)
            checkpoint = null
            val session = coordinator.view().session
            if (session != null && !coordinator.view().storageError &&
                session.status in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED)) {
                collect()
                coordinator.checkpoint(session.id)
            }
            database.close()
        }
    }

    companion object {
        private const val TAG = "FitBausWorkouts"
        private const val CHECKPOINT_MS = 5_000L
        private val worker = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "fitbaus-workouts").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
