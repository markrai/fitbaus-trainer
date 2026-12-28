# NW.0 — Native Workouts architecture and migration decision

Status: architecture baseline, no runtime implementation.
Audited source: `3e567aae126ed53c7a33d3d3401ba0434ef53a95` (main).
Reference paths in this document are relative to the repository root unless
otherwise stated. All new schemas, package names and acceptance thresholds below
are design proposals for subsequent implementation, not claims of completed work.

## NW.5C.1 — Post-M2F reconciliation (2026-12-27)

Status: proposed implementation contract, documentation only. Audited main
`03b0c31f0d51f37cedd5a9bb7d6d28cb4ccf3001` (PR #255).
This section supersedes the original roadmap's NW.5C.0 manual hold prerequisite,
its proposed `NativeUsbSession.setResistance` execution adapter, and its
assumption that the existing remote resistance endpoint remains available.
The original NW.0 design and historical qualification guides are retained as
history. Do not interpret this update as actuation permission.

### Evidence and current boundary

- [M2F production contract](../native/M2F-PRODUCTION.md) is authoritative:
  native controller workout lifecycle, physical console resistance selection,
  external resistance disabled, no manual hold or zero restoration, no
  direct-resistance fallback. Keep the established primary FITNESS_BIKE,
  firmware 83, max level 22, authenticated bootstrap and stationary transition
  preconditions. Do not change authentication, lockout, timeout or mode
  semantics to enable automatic control.
- [M2E results](../native/M2E-RESULTS.md) and
  [M2F.3 results](../native/M2F3-RESULTS.md) establish mode-only lifecycle
  writes, sustained rider-selected resistance, pause/expiry and unloading,
  and recording reconciliation on their specified APKs. They do not establish
  programmatic resistance control inside an owned Running workout. The
  M2F.4 presentation delta needs the operator's targeted smoke check. USB
  reconnect still requires reopening; physical unplug, moving Finish, direct
  strap and actual audiobook/game playback were not covered by M2F.3.
- NW.4 already supplies seven structured cycling routines, a canonical
  generated catalog, frozen plans, phase projection, visual cues and
  completion. NW.5A already supplies shared TypeScript/Kotlin baseline
  guidance replay. NW.5B already computes a conservative live advisory
  from native HR and bike observations. No new workout definitions,
  physiology, learned loads or generic science port are required.
- Legacy field-2 writes are a candidate protocol mechanism, not a proven
  M2F mechanism. Do not infer permission or persistence from historical
  acceptance or from physical-key operation. No search over unknown
  commands or firmware behavior.

### Source audit and required changes for subsequent slices

Paths below are relative to `native/` unless indicated. Host sources are
under `bridge-app/src/main/kotlin/com/fitbaus/bikebridge/host/`; the pure
guidance sources are under `workout-core/src/main/kotlin/com/fitbaus/workout/`.

| Current source / behavior | Reconciliation |
| --- | --- |
| `NativeBridgeService.kt` instantiates the service-owned lifecycle and runtime, sets `externalResistanceEnabled = false`, supplies direct strap readings and readiness. | Keep one service-owned session and existing worker; add local authority separately from remote availability. No HTTP loopback or phone dependency. |
| `NativeWorkoutRuntime.kt` starts the controller then records a frozen session; reconciles automatic vs explicit recording pause; natural completion and storage failure request stationary termination. | Keep these transitions and persistence. Automatic actuation must additionally require the same durable, ready, running structured session and fresh owned controller Running. Invalidate outstanding decisions before pause, early cooldown, finish, discard, natural completion, interruption, storage error or replacement. |
| `ControllerWorkoutLifecycle.kt` exposes current mode, ownership and busy/deferred-end state; `canResumeRecording` allows both Running and Pause. | Do not use `canResumeRecording` alone as write authorization. Require fresh Running, ownership and no transition/deferred end. Preserve stationary Start/End, independent readback and no adoption/replay after disconnect. |
| `NativeUsbSession.kt` rejects `setResistance` when external control is disabled or the lifecycle exists; the retired manual hold path is excluded under M2F. | Do not remove these checks. A future local-only staging path must use the existing serialized USB worker, never an exposed HTTP writer or a second USB owner. |
| `NativeUsbSession.transmitResistance` is legacy-oriented; on acceptance it publishes `machine.canSetResistance = true`, updates requested level and returns an HTTP-shaped outcome. | Do not call it wholesale for local execution. Preserve remote unavailable even after local acceptance. Reuse only verified encoding, transport and decoding primitives; use typed local outcomes and independent readback. |
| `policy/TransmitAllowlist.kt` and `policy/ReadOnlyTransmitGate.kt` enforce a mode-specific one-shot permit and a separate historical resistance permit. | Preserve existing mode gate; design a separate exact-target, single-use local resistance permit, mutually exclusive with mode, unlock and lockout writes. Fail closed; no broadened legacy permit or arbitrary command path. |
| `NativeWorkoutAdvisory.kt` accepts only fresh observed resistance 1–15, cadence 5–250, and direct HR; it maintains hypothetical baseline state and separate matching-load response evidence. | Advisory output is not a command. Fresh zero after a legitimate Start cannot enter this advisory engine; explicitly resolve first-load admission without treating zero as a valid HR-response load or restoring a historic target. Until that contract and physical evidence exist, use manual selection. Do not relax response admission to make control appear functional. |
| `ProFormBaselineGuidance` and `GuidanceHrQuality` already have shared reference fixtures; the live advisory withholds adaptation on mismatch and lacks live short-work fallback. | Keep the pure baseline algorithm and fixtures. Separate baseline phase entry from HR adjustment and from actual delivery. Qualify missing, late and duplicate samples, matching-load wait and short-interval boundary behavior; no speculative response from a late or missed interval. |

### Authority and execution invariants

Future production automation is explicit per structured session; Freestyle
remains manual. Activation is a separate, reviewed release gate. Automatic
targets remain within the original 1–15 policy, not the firmware maximum of
22. An observed manual value outside the automatic range is not to be
clamped automatically. Treat unexpected load changes as loss of automatic
authority, not proven rider key intent: cancel automation, show manual state
and require deliberate re-arm with fresh evidence. Do not fight a rider
selection or use periodic reassertion. The exact initial-target, override
and re-arm UI/policy must be covered by NW.5C.2 tests before physical use.

Bind every proposed adjustment to a durable session, phase/subsection,
connection/ownership generation and fresh observation identity; revalidate
all authority and freshness at the USB dispatch boundary after any queue
or transport delay. One outstanding local write at most, no catch-up
bursts, automatic retries, replay on reconnect, or writes while paused,
stationary, interrupted, terminating, unowned, unauthorized or uncertain.
Do not change controller motion-pause behavior. Do not automatically
re-arm after pause, stale HR, loss of continuity or failure. Explicit
resume of recording alone is not an automation re-arm.

Distinguish recommendation, submitted target, accepted response,
independent requested-level readback (field 2), actual-resistance evidence
(field 18) and physical load. No acknowledgement constitutes proof of
applied load; do not feed a command into physiological evidence. Retain
the NW.5B native HR freshness and matching-load rules. In particular
field-2 and field-18 are independently sampled; do not assume every USB
cycle provides either. Measure observation ages and command latency under
real load before changing polling cadence or timeouts.

On stale/missing HR or telemetry, unexpected resistance, rejected/uncertain
exchange or authorization loss, suppress further automatic changes and
surface the manual/unavailable reason. Preserve M2F security latch,
termination, expiry and safe stationary recovery semantics; do not
invent a direct zero write or a new emergency-mode operation. An
already-started transport operation cannot be recalled; require no
subsequent write and reconcile independently. Verify unloading using
existing qualified lifecycle, and distinguish reported level from
physical load.

### Revised delivery and evidence gates

| Slice | Scope and exit gate |
| --- | --- |
| NW.5C.1 | This audit; docs-only contract and explicit open questions. No hardware write, production change, new test claim or activation. |
| NW.5C.2A | Offline staging-only local execution contract and fake transport qualification: prove disabled-by-default production/HTTP paths, exact one-shot authorization, stale ticket cancellation, no overlap with mode transitions, explicit arm and release, zero bootstrap policy, override, bounds, distinct acceptance/readback outcomes and no replay. Re-run existing lifecycle and TypeScript/Kotlin parity tests. |
| NW.5C.2B | Operator-supervised staging gate, only after offline review and explicit approval: establish whether the candidate field-2 operation works inside a confirmed owned Running workout with a bounded comfortable load, independent observations and termination. Capture exact APK, actual readbacks, manual selection/override, no repeated correction and recovery. First confirm direct native strap and advisory evidence (NW.5Q/NW.5B outstanding physical gate). If mechanism, freshness, safe release or override is not demonstrated, mark PARTIAL/FAIL and stop; no alternate writes or expanded exploration by default. |
| NW.5C.3 | Connect proven local execution to existing baseline/advisory logic. Use deterministic replay across all seven frozen plans, and supervised short representative continuous and interval rides rather than requiring seven full rides. Confirm pause, early cooldown, natural completion and stationary end, HR loss, manual override, storage failure and simulated USB loss without replay; verify saved history, preserved Freestyle and unavailable remote actuation. Physical disconnect only if separately approved and safe, nobody riding. No live science expansion. |
| NW.5C.4 | Production-signed APK activation and final regression review, operator approval and exact APK evidence. Validate M2F.4 presentation on the deployed baseline first; record limitations without silently extending M2F claims. No version/tag unless separately requested. |
| NW.6 | Service-owned persistent workout HUD and visual cues across Books, YouTube and compatible games; separately qualify spoken cues/TTS and audio focus on API 22, actual audiobook playback/gameplay, resource use and uninterrupted recording. |
| IR.0–4 | After NW.6, fast-track iFit retirement: inventory packages/services/reinstallation sources and dependencies; preserve verified recovery media and rollback instructions; reversible quarantine/disable first, cold power-cycle and qualify FitBaus standalone, then remove confirmed unnecessary components and repeat qualification. No firmware or Android platform deletion. Stop if any dependency or restoration path is unresolved. |
| NW.7–9 | Resume athlete profile, separately qualified fitness/model projections, formal VO2 assessment and data portability; these are not prerequisites for iFit retirement. |

All slices retain existing Trainer and bridge CI and the pure reference
fixtures. The original NW.5C.0 manual latch/restore effort is superseded
by M2F, not an unfinished gate to revive. The unresolved physical advisory
gate and new local actuation gate are independent. Avoid retesting the
entire M2 sequence unless a regression requires it. Do not claim NW.5C
complete or iFit removable on this audit alone.

## Decision

FitBaus Trainer (PWA/Capacitor) remains a supported independent multi-activity
product. The ProForm native bridge becomes the self-contained cycling product.
Port selected fitness behavior into pure Kotlin, use native views and SQLite,
and preserve the existing TypeScript algorithms and contracts as the reference.
Share the catalog source, semantic contracts, and versioned executable fixtures,
not browser storage or UI code. Do not embed the Trainer WebView, introduce
a JavaScript engine, Rust/JNI/WASM rewrite, mandatory server, or a phone dependency.

The operator confirms the chest strap already works with the bike hardware.
NW.2 implements and qualifies the app-side API 22 BLE client; no separate
hardware feasibility investigation is required.

The operator explicitly chooses one device/controller at a time. No
cross-device lease, lock, arbitration protocol, phone API change or remote
ownership enforcement is in scope. Concurrent phone/native resistance commands
remain a known unsupported usage. Local workout lifecycle, stale-input guards,
command serialization and existing USB authorization remain mandatory. The
existing HTTP resistance endpoint remains functional; do not repurpose it to
enforce cross-device exclusivity. Manual override behavior within an active
native workout must be specified and tested before automated actuation ships.

NR.6 native reliability physical qualification is independent. Preserve its
candidate/evidence; do not claim NW work completes that gate.

## Audited dependency map and disposition

| Capability | Reference implementation and dependencies | Native disposition |
| --- | --- | --- |
| Definitions | root data.json; src/workoutTemplate.ts (validated template document and duration parser); src/workoutData.ts (fetch, global catalog maps, rotation, standalone selectors); src/workoutActivity.ts | NW.4: build-time reuse of canonical data, pure resolver and explicit bike-only additions; no browser fetch/globals |
| Frozen HR plan | src/contracts/workoutPrescription.ts; src/workoutPrescription.ts (legacy target parse, resolve, strict persisted parse); src/workoutLogic.ts getPhase/capturePhasePlanSnapshot | NW.4: port ordinary phase semantics and resolver, not VO2 protocol dispatch or browser orchestration |
| Clock and lifecycle | src/sessionStore.ts (localStorage, phase snapshot, profile/fitness, VO2 and mode dependencies); src/workoutLogic.ts (wall-clock active elapsed, pause/resume, cooldown, DOM helpers); src/workoutSessionCoordinator.ts; src/workoutLifecycle.ts; src/freestyleRide.ts (active session and finalization records) | NW.1: independent pure reducer and monotonic runtime; preserve pause-safe semantics and idempotent finalization; do not port web storage/effects or VO2 state prematurely |
| HR acquisition | src/hrMonitor.ts; src/platform/nativeBle.ts (Capacitor plugin); bleCharacteristicReady.ts; heartRateMeasurement.ts; heartRateDispatch.ts; heartRateKeepAlive.ts | NW.2: native Android GATT adapter; port packet parser behavior; replace plugin and browser callbacks, not science |
| Sample admission | src/contracts/telemetry.ts; src/ordinaryWorkoutTelemetry.ts; src/workoutTelemetryIngestion.ts; workoutLogic.ts workoutRelativeHrSample | NW.1/3: one active clock, durable sample identity, no fabricated gaps or duplicate samples; direct native source adapter instead of HTTP polling |
| Freestyle | src/freestyleRide.ts; src/freestyleRideResponse.ts; src/contracts/freestyleRideResponse.ts; numericDistribution/numericMedian in src/workloadForwardResponse.ts; src/workoutSummary.ts | NW.3: open-ended manual ride, descriptive Level A statistics and honest coverage; no automatic resistance including phone Freestyle hold/reconcile behavior; Level B stable observations deferred |
| History and summaries | src/contracts/workoutSummary.ts; src/workoutSummary.ts; src/zoneCalculator.ts; src/workoutStorage.ts; src/persistence/currentSchema.ts and repositories; src/workoutResponse.ts | NW.3 basic history, NW.4 structured phase evidence, NW.7 richer response projections; pure derivation ports, no IndexedDB/SISU effects |
| ProForm guidance | src/machines/proformSmartPower10.ts (pure adapter, profile v1); src/machines/hrQuality.ts; guidance.ts; types.ts; src/machines/runtime.ts (orchestration and learned model inputs); src/platform/bikeBridgeRuntime.ts (HTTP polling, authority, reconciliation) | NW.5 pure guidance parity first; native execution adapter using existing USB path; initial release without unported learning/experimental paths, no HTTP loopback |
| Athlete profile | src/profile.ts; src/contracts/athlete.ts; src/fitnessState.ts; src/contracts/fitnessState.ts; src/profileFitnessView.ts | NW.1 minimal opaque local athlete ID only; NW.7 explicit editable profile and durable fitness projections; no placeholder physiology or implicit profile migration |
| Machine model | src/machines/learning/, dynamics/, prediction/, audit/, diagnostics/; src/performedLoad.ts; src/executionProvenance.ts | NW.5 provenance and safe command feedback; NW.7 individually qualify selected learning/projection algorithms; do not infer activation from data presence |
| Passive fitness | src/fitnessRefinement.ts; src/workoutResponse.ts; src/personalizationCapability.ts; src/contracts/fitnessMetric.ts | NW.7 replayable passive descriptive projection, never prescription authority |
| Personalization | src/personalizedPrescription.ts, personalizedPrescriptionCharacterization.ts, hrPersonalizationReadiness.ts, hrIntensityCandidate.ts, personalization/scientific/; docs/personalization-architecture.md | E1/E2 shadow and Phase D descriptive status preserved; select later only when dependencies exist; E4A research, H2 readiness/candidate, threshold settled-workload experiments excluded from initial product |
| Formal assessment | src/vo2Protocol.ts, vo2ProtocolV3.ts, vo2AdaptivePlanner.ts, vo2Estimator.ts, vo2Workload.ts, vo2Evidence.ts, calibrationMachineProvenance.ts | NW.8 separate protocol/estimator pair, preflight, live guard, termination, provenance and promotion qualification; not just another timed workout |
| Presentation | src/workoutDisplayState.ts, uiControls.ts, voice.ts, platform/nativeSpeech.ts, nativeWakeLock.ts | Native view projection; phase cues and lifecycle effects owned by service, not a DOM port. TTS availability is a qualification item, not a requirement for silent workouts |
| Sync | src/sisuSync.ts, src/contracts/sisuSync.ts, workoutStorage.ts, dataMigration.ts | NW.9 versioned offline export/import first; optional later sync; leave SISU and Trainer storage untouched |

Important boundary: src/workoutLogic.ts, sessionStore.ts and workoutSummary.ts
are orchestration-heavy and import browser storage, global selection, VO2,
machine and personalization logic. They are not suitable wholesale ports.
Extract behavior by scenario and data contract, not by mechanically translating
files. TypeScript type-only contracts do not automatically validate JSON at
runtime; use existing parsers and dedicated fixtures at the interchange boundary.
No claim that every transitive runtime dependency has been exhaustively enumerated;
each slice freezes the exact source functions and tests before implementation.

## Workout catalog audit

The current root data.json is a weekly plan, not a generic cycling catalog.
The actual eligible workouts are:

| Selector | Definition | Bike eligibility | Existing planned duration |
| --- | --- | --- | --- |
| Monday | VO2 Intervals (10×1) | bike | 37 min (12 + 20 + 5) |
| Tuesday | Zone 2 | elliptical only | not eligible |
| Wednesday | Strength | strength only | not eligible |
| Thursday | Threshold | bike | 35 min (10 + 20 + 5) |
| Friday A | 4×4 Intervals (Long) | bike | 42 min (12 + 25 + 5) |
| Friday B | 8×2 Intervals (Short) | bike | 39 min (10 + 24 + 5) |
| Saturday | Long Zone 2 | elliptical only | not eligible |
| Sunday | Recovery Session | bike, elliptical | 36 min (3 + 30 + 3) |

The existing parseWorkoutDuration selects the leading integer of duration
ranges (20–25 becomes 20; 30–40 becomes 30). Friday's rotation uses a
2024-01-01 UTC epoch and elapsed seven-day intervals; repeated patterns and
explicit sequences differ (Friday A has three recovery intervals, not four).
Warmup subsections, main phase kind and intensity ID are independent of
display labels. Standalone Freestyle and formal VO2 are installed in code,
not in data.json. Formal VO2 assessment is not synonymous with an ordinary
workout whose intent is vo2_primer or vo2_priority.

NW.4 should expose eligible routines by name, with optional day/variant
metadata rather than forcing a weekday. Preserve both Friday variants and
their exact phase sequence. The first structured slice is Recovery and
Threshold in manual resistance mode; intervals follow after boundary parity.
Aerobic Base and Long Aerobic Volume are valuable cycling routines, but
today's Zone 2 templates do not authorize bike activity. Add explicit
bike-specific definitions with reviewed target semantics and versioned IDs
in NW.4; do not silently relabel elliptical routines or change Trainer's
schedule. Operator direction in NW.4C approves bike-only adaptations of the two
existing aerobic routines, using original leading-minute durations and
target bands. The explicit native projection source preserves Trainer eligibility. Existing fixed BPM bands are historical
prescription policy, not personalized HR zones or a clinical recommendation.

Build-time catalog packaging: reuse the root data.json as an input, filter
only explicitly eligible entries and validate them; any bike-only catalog
extension is a distinct source, not a duplicate editable copy. A generated
asset records source digest and catalog version. Packaging should work
offline at runtime and fail on malformed/unsupported templates. Freeze
the chosen template identity, exact resolved phases and algorithm version
at Start; changes to date, catalog, profile or app version do not rewrite
an active or completed plan. No changes to Trainer catalog in NW.0.

## Native architecture

Existing Gradle modules: equipment-protocol, equipment-usb-probe, bridge-app,
arcade (shared). The native target is API 22 x86, compile/target 34,
with core-library desugaring. Introduce a small pure Kotlin/JVM module
`:workout-core` under the existing native build in NW.1, following
equipment-protocol's pure module pattern. No Android, USB, GATT, network,
SQLite, UI, wall clock singleton, or third-party runtime dependencies in
the core. Pass clocks, observations and explicit configuration as values.
No Gradle/dependency changes in NW.0.

```text
              NativeBridgeService (lifecycle)
                           |
                 NativeWorkoutRuntime
       serialized events / state / effect dispatch
              /             |               \
  workout-core          WorkoutStore       existing telemetry
  pure reducer          SQLite private     + native BLE adapter
  phase/summary         background IO      + source provenance
              \             |               /
                immutable workout view state
                           |
             native Workouts / History / HUD

  NW.5 only: pure guidance -> guarded native effect adapter
                              -> NativeUsbSession.setResistance
                              -> existing serialized USB transport
```

Prefer one service-owned runtime rather than Activity-owned session timers.
Activities subscribe/render and submit user intents; navigation, video,
books, or games must not create a second runtime or restart a workout.
Keep existing dashboard and media/game lifecycle unchanged until NW.6
adds explicit HUD integration. Runtime state remains bounded and sampled
on a dedicated serial worker; SQLite writes and summary calculations do
not block the UI or USB exchange callback. No new polling of the HTTP API
from the native app; direct use of native snapshots avoids network
latency and unnecessary serialization.

Existing NativeBridgeService passes RPM and watts to CyclingAnalyticsStore
via onCyclingReading. NativeUsbSession.snapshot exposes timestamped metric
current flags, actual and requested resistance, connection and authorization.
Capture fresh observations at their origin (or map the snapshot with
monotonic receipt and stable sample ID). Do not give stale cached values a
new sample identity each timer tick. Add a nonblocking local observation
adapter; never perform SQLite work on the USB thread. Maintain the
existing native command path, including authorization, serialization and
the 1–15 resistance range. HTTP success/Done means accepted, not observed
physical resistance.

## NW.1 session and persistence contract

Design one active native session per process; this is local lifecycle
integrity, not cross-device control ownership. Use opaque stable UUID
session and athlete identifiers. Initial single local athlete needs no
age, weight, sex, account or phone. Reserve profile/schema identity for
NW.7. Do not import Trainer identity by assumption.

Reducer states: Idle, Running, Paused, Interrupted, Finalizing,
SaveFailed, Completed. Start validates capacity and configuration, freezes
session metadata and persists a durable session before recording. Repeated
Start/Finish or late callback must not produce a duplicate session or a
second summary. Pause freezes active time; resume starts a new monotonic
segment. Finish freezes end time and evidence high-water mark, seals
ingestion, flushes pending samples, then commits summary + terminal state
in one transaction. Failed finalization preserves recoverable state and
data. Explicit discard is distinct from early finish; never silently
clear a failed session. Keep cancellation/early finish semantics
distinguishable from natural completion.

Use elapsedRealtime for active timing within a process/boot and UTC
wall-clock instants only for start/end/date grouping. Store accumulated
active/paused time and last durable checkpoint; wall clock changes must
not move phase progression. After unexpected process death/reboot, recover
as Interrupted at last durable checkpoint with an explicitly unknown
gap; require user resume or save/discard, never count unobserved downtime
or automatically resume resistance control. Timer callbacks derive time
from the monotonic clock, not from tick counts. Missing HR/USB is evidence
absence, not zero. No active-time samples while paused.

Use a new private SQLiteOpenHelper database, proposed
`fitbaus-workouts.db`, with explicit migration versions; do not modify
fitbaus-cycling-analytics.db or the phone's IndexedDB. Minimum tables:

| Logical table | Identity and contents |
| --- | --- |
| athlete_identity | stable local athlete ID and creation timestamp; physiology absent initially |
| workout_session | session UUID PK, athlete ID, state, activity, selector/intent, started/ended UTC, frozen plan + version when applicable, accumulated active/paused time, checkpoint/evidence status |
| workout_hr_sample | PK(session ID, active second); validated BPM, receipt/source identity/freshness |
| workout_bike_sample | PK(session ID, active second); versioned telemetry fields, source ID and observed UTC; desired/commanded separate, only if applicable |
| workout_summary | session UUID PK, schema version, finalized summary payload, evidence/termination status; indexed start date and athlete |
| session_event | bounded lifecycle/finalization/actuation provenance as needed; session ID and monotonic sequence |

NW.1 creates only what the first lifecycle slice needs; add sample/summary
fields incrementally via migrations rather than speculative tables.
Foreign keys and unique keys enforce session scope; use explicit
transactions and Android API 22-compatible SQLite syntax (avoid modern
UPSERT/RETURNING/JSON1 assumptions). No destructive migration, no
automatic deletion of completed summaries or historical cycling totals.
Batch samples, bound pending queues, retry failed writes with explicit
status; backpressure pauses or marks incomplete evidence instead of
unbounded memory growth or silent loss. Proposed checkpoint interval <=5s
while running, immediate on lifecycle transition; NW.1 tests quantify
loss bounds and storage failures. Keep local evidence size budgets:
measure actual database/index growth on the device, use bounded history
queries and preflight free-space checks. Reuse NR.5 warning/threshold
semantics as an input; if capacity is insufficient, refuse to start a
new recorded workout with a clear reason and preserve existing history.
Do not deliberately fill the physical console or silently delete workouts.
A raw retention/export policy is a later explicit decision; no automatic
retention of personal workout data in NW.1.

Existing CyclingAnalyticsStore uses separate SQLite v2 daily aggregates
(spinning_ms, rpm_ms, power_ms, watt_ms) and a 30-second flush. It measures
all cycling regardless of deliberate workout. Preserve it as the sole
producer of all-activity daily totals. Workout history is a different
projection of the same observed ride, not an additive second source.
Never sum daily activity plus workout minutes or backfill historical
aggregate rows into fictitious sessions. Do not require a running
workout to use games or entertainment.

## HR and evidence boundary

NW.2 uses the native Android BLE GATT Heart Rate Service 0x180D and
Measurement 0x2A37, notification descriptor 0x2902. API 22-compatible
permission and scanning paths, service discovery, descriptor completion,
one connection generation, bounded reconnect, explicit disconnect and
stale callback rejection. Follow existing heartRateMeasurement.ts:
8-/16-bit BPM, little-endian, optional energy/RR handling; malformed
optional fields cannot invalidate otherwise valid mandatory BPM.
HRV/RR interpretation is deferred. Do not depend on a phone plugin.
User selects remembered strap; do not auto-connect to arbitrary sensors.

BridgeStores.HeartRateStore currently receives authenticated HTTP BPM
and uses a 3-second display freshness window with wall-clock receipt.
Add a distinct native measurement source with monotonic receipt;
preserve existing HTTP behavior. Native HR drives native workout
evidence when selected. If no direct reading is fresh, show unavailable
rather than silently substituting an old phone reading. Source selection
is sensor provenance, not a resistance-ownership protocol. Display
freshness, recording admission and machine-control/VO2 freshness each
retain their own explicit policy. No blanket shared timeout or inferred
contact validity.

The Trainer ordinary telemetry contract v1 records athlete/session,
activeSec, observedAt, availability (fresh/stale/unavailable), source
identity, metric freshness and watts provenance. Its default freshness
limit is 2500 ms; use corresponding reference behavior and record
monotonic source freshness on native ingestion. Persist at most one
admitted row per active second, never reuse old sample IDs as fresh,
never interpolate missing HR/workload or treat requested resistance as
observed. Record measured vs calibrated watts truthfully. If a bike
metric's provenance cannot be established, omit rather than guess.
Preserve paused and unobserved duration, raw evidence and derivation
version for replay.

History should display active duration, elapsed/paused where relevant,
average and range HR (when valid), cadence, watts, work kJ and coverage.
The existing Trainer summary has a subtle compatibility difference:
ordinary duration_minutes uses wall time while Freestyle uses active
time; fixed-zone minutes round each zone, ordinary dominant zone can
default to 1, while Freestyle uses honest primary zone 0 and unknown
stress when unsupported. Native UI uses precise active time and unknown
coverage, not a fabricated zone. Any future Trainer-compatible export
must explicitly preserve or version these semantics rather than changing
meaning silently. A native history row is not automatically a complete
Trainer WorkoutSummary. Do not attach structured WorkoutResponse to
Freestyle or promote descriptive data to formal calibration.

## Dashboard UX decision (operator direction, NW.3)

Use the existing Dashboard bottom diagnostics area for native workout selection,
active session controls and compact workout/history entry points. Preserve the
large RPM/WATTS/RESISTANCE/HR tiles. Move all existing bottom diagnostic rows
(including HTTP endpoint/status, USB/initialization, bike/control state,
requested/observed resistance and machine/bridge identity) into a dedicated
Diagnostics tab inside the existing Settings activity. Preserve diagnostic
content and live refresh there; do not discard it or duplicate it on the normal
Dashboard. Keep critical storage warnings and genuine safety/error feedback
visible where needed. NW.2 adds only chest-strap configuration in Settings;
NW.3 introduces the layout migration and user-facing workout flow. Do not add
a separate top-level workout destination that consumes the reclaimed area
without using it.

## Roadmap and acceptance gates

| Phase | Deliverable | Exit gate |
| --- | --- | --- |
| NW.0 | Architecture, catalog audit, dependency/authority boundaries, parity plan | review and merge this documentation; no runtime changes |
| NW.1 | Pure session reducer, monotonic clock, local athlete ID, versioned SQLite session store and service adapter, initially not exposed as production workout UI | deterministic lifecycle/recovery and migration tests, no USB/media change or auto resistance, native CI |
| NW.2 | Native BLE strap + source/freshness integration | packet fixture parity, disconnect/reconnect and API 22 physical strap test; no auto resistance |
| NW.3A | Dashboard diagnostics relocation and reusable workout region | all diagnostic rows live in Settings, normal telemetry unchanged, compact equipment errors visible, no recording controls yet |
| NW.3B | Freestyle Start/Pause/Finish/Discard + saved History, local sample capture and initial descriptive summary (mean/min/max, observed work, coverage) | phone absent; completed session survives restart, correct pause/missing-data semantics, no duplicate saves, existing daily analytics unchanged |
| NW.4A | Build-time generated bike catalog, exact Trainer resolver reference check and pure native phase lookup | both reference and JVM tests, no live session changes |
| NW.4B | Frozen versioned plans, structured manual-resistance session lifecycle, HR target display, completion and early cooldown | durable plan recovery, phase/UI parity and physical checks; no automatic actuation |
| NW.4C.1 | Dashboard visual phase cues, next phase and progress; aerobic candidates for review | no media/audio or actuation changes; no activity coercion |
| NW.4C.2 | Publish Aerobic Base and Long Aerobic Volume in the bike-only catalog | original 73/105 minute totals, historical HR targets, versioned IDs, preserve Trainer schedule |
| NW.5A | Pure ProForm baseline guidance and reference decision replay | shared TS/Kotlin replay; no live commands or UI recommendations |
| NW.5B | Service-owned shadow/advisory integration with fresh phase-scoped evidence and observed-load provenance | reference and observed load shown separately; trace comparison and on-console advisory qualification, no automatic commands |
| NW.5C.0 | Opt-in rider-selected manual resistance retention; zero-reset recovery | field-2 observations, bounded correction budget, existing serialized USB path, release control, no HR commands; physical qualification required |
| NW.5C | Guarded native HR-responsive execution and explicit activation | operator approval after physical advisory and manual-retention qualification; bounded one-in-flight commands and local failure tests |
| NW.6 | Persistent workout HUD across Books/YouTube/compatible games | one session/clock, no lost history, media and game lifecycle regressions, resource limits on API 22 |
| NW.7 | [Athlete profile, workout response and passive fitness](NATIVE-PERSONALIZATION-ROADMAP.md) | NW.7.0 source assessment complete; NW.7.1 profile/inventory, NW.7.2 response, NW.7.3 descriptive trend; selective machine learning deferred; no new live scientific authority |
| NW.8 | Formal VO2 protocol and estimator/calibration | protocol pair/version parity, safety and evidence admission/promotion separately physically qualified; no fabricated calibration |
| NW.9 | [Offline history portability and full-screen History](NATIVE-WORKOUTS-HISTORY.md) | versioned validation, stable athlete/session identity, deduplication, no implicit control or sync dependency |

Keep each phase to small independently reviewed PRs. NW.1 is intentionally
foundation-only; first user-facing complete workout is NW.3. Defer
strength, elliptical on the bike, downregulation, HRV, SISU, cloud
accounts, cross-device locks, research dashboards, experimental control,
automatic profile/history sync and multi-user UX until explicitly requested.
Advanced scientific parity is a later feature-by-feature obligation, not
a promise that all Trainer functionality must eventually be ported.

See [parity qualification plan](NATIVE-WORKOUTS-PARITY.md).
