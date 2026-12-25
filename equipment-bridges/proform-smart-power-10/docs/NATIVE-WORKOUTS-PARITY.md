# NW.0 — Cross-language parity and qualification plan

Source baseline: `3e567aae126ed53c7a33d3d3401ba0434ef53a95`.
This document specifies future executable evidence; no fixture generation,
Kotlin implementation, test run, or physical qualification is claimed in NW.0.

## Reference and fixtures

Use the existing TypeScript behavior as the reference for the algorithms
selected for porting. Avoid maintaining two hand-edited implementations of
a policy without shared evidence. Each port slice identifies source paths,
reference commit, public function entry points, input units, supported
contract/algorithm versions, and existing test cases. Add shared,
language-neutral JSON vectors under a proposed root
`test-fixtures/native-workouts/<slice>/<version>/` directory (path to be
finalized in NW.1). No new production dependencies. Keep fixtures synthetic
or anonymized; never commit the user's workout history or credentials.

For each supported algorithm, a small TypeScript runner calls real
reference functions with explicit time/configuration; generates expected
outputs deterministically; records a source commit/hash and generator
version; and validates checked-in vectors in CI. Kotlin JVM tests consume
the same immutable vector files. Do not generate expectations by calling
the Kotlin port. Use stable JSON ordering, explicit null/absent distinctions,
finite numbers, integer milliseconds/seconds, UTC ISO timestamps with
milliseconds where the reference requires them, and exact enum/version
values. No browser globals, current date, implicit locale, network,
random UUID or SQLite on the algorithm path; inject values. For reference
functions that are coupled to browser state, isolate the smallest
behavioral entry point with injected test dependencies; do not refactor
Trainer runtime wholesale for a port. Any necessary narrow TS extraction
must be independently tested for no behavior change.

Example proposed fixture envelope (illustrative schema, not a generated
golden vector):

```json
{
  "schemaVersion": 1,
  "suite": "legacy-hr-target",
  "referenceCommit": "3e567aae126ed53c7a33d3d3401ba0434ef53a95",
  "algorithm": { "id": "legacy-hr-target-resolver", "version": 1 },
  "cases": [
    { "id": "strict-upper-bound", "input": "<120", "expected": { "min": 0, "max": 119 } },
    { "id": "explicit-cap", "input": "≥160 (cap 170)", "expected": { "min": 160, "max": 170 } }
  ]
}
```

These two outputs follow parseLegacyHeartRateTarget at the audited source;
NW.4 generates/verifies the full suite from the reference. Fixtures for
local lifecycle intentionally use a written native contract where there
is no identical TS runtime (e.g. monotonic restart recovery). Label such
cases native invariants, not TS parity. A valid parity result is not
scientific validation or hardware qualification.

Exact comparison: identities, enums, phase boundaries, intervals, integer
times, BPM bounds, resistance levels, action/reason codes, evidence
admission/rejection, freshness, missing fields, source provenance, state
transitions, calibration promotion decisions. Floating point: explicit
per-field tolerance only for mathematically equivalent unrounded numeric
outputs, never for categorical decisions, crossing a threshold, rounding
or admission. Proposed default relative 1e-9 / absolute 1e-9 for unrounded
pure math; rounded contract fields compare exact values at their specified
precision. Match JS Math.round and median/quantile conventions where
needed (Kotlin round may use different tie rules). Test edge values near
thresholds. Unsupported version, malformed data, duplicate ID and missing
provenance must fail closed rather than map to a current writer.

## Slice matrix

| Slice | Source reference and existing test seeds | Minimum vectors / invariants |
| --- | --- | --- |
| NW.1 session | workoutLogic.ts actualElapsedSeconds, workoutRelativeHrSample, planEarlyCooldownTransition; sessionStore.ts; workoutLifecycle.ts; freestyleRide.ts; tests/workoutSessionCoordinator.test.mjs, hrPauseTiming.test.mjs, freestyleRide.test.mjs, sessionControlMode.test.mjs | Start twice, pause/resume, elapsed boundaries, no paused evidence, clock reversal/forward, process death/reboot, stale session callbacks, Finish twice, finalization failure/retry, migration/transaction rollback. Native monotonic recovery intentionally differs from browser timing implementation. |
| NW.2 HR | platform/heartRateMeasurement.ts, nativeBle.ts, bleCharacteristicReady.ts, heartRateDispatch.ts; tests/heartRateMeasurement.test.mjs, nativeBleConnect.test.mjs, bleCharacteristicReady.test.mjs, hrvOptionalFieldContinuity.test.mjs | 8/16-bit BPM, endian, flags, optional malformed energy/RR, invalid mandatory payload, source identity, stale callback, notification readiness, timeout, reconnect; HRV not ported. |
| NW.3 telemetry and Freestyle | ordinaryWorkoutTelemetry.ts, contracts/telemetry.ts, workoutTelemetryIngestion.ts, freestyleRideResponse.ts, workloadForwardResponse.ts, zoneCalculator.ts, workoutSummary.ts; tests/workoutTelemetryIngestion.test.mjs, freestyleRideResponse.test.mjs, freestyleRide.test.mjs, persistenceRepositories.test.mjs, persistenceContract.test.mjs | zero/missing/stale/duplicate/foreign samples; out-of-range active seconds; measured vs calibrated watts; observed vs desired/commanded; active/paused/wall time, incomplete evidence, exact coverage/distribution/rounding, no HR -> unknown strain, work integral without interpolation, idempotent summary. |
| NW.4 catalog and phases | data.json, workoutTemplate.ts, workoutData.ts, workoutPrescription.ts, workoutLogic.ts getPhase, workoutDisplayState.ts, contracts/workoutPrescription.ts; tests/workoutPrescription.test.mjs, workoutCooldown.test.mjs, workoutDisplayState.test.mjs | all eligible routines and both Friday variants, range durations leading integer, repetitions vs sequence, warmup subsection target boundaries, strict/open-ended HR bounds, freeze identity, early cooldown from running/paused, end boundary, invalid/missing plan rejection. Bike-specific aerobic adaptations have explicit new catalog identities. |
| NW.5 guidance | machines/proformSmartPower10.ts, hrQuality.ts, guidance.ts, types.ts, runtime.ts; platform/bikeBridgeRuntime.ts; tests/machineGuidance.test.mjs, machineTiming.test.mjs, machineAudit.test.mjs, bikeBridge.test.mjs, executionProvenance.test.mjs | baseline warmup/work/recovery/cooldown, short/long intervals, previous interval context, rolling HR windows with distinct samples, high resistance thresholds, no HR/stale HR, desired/accepted/observed divergence, repeat/timeout/reject/disconnect/security block. Pure adapter decision parity plus separate native safety invariants. Unported learned starting resistance and dynamic timing explicitly absent. |
| NW.7 response and fitness | workoutResponse.ts, fitnessRefinement.ts, fitnessState.ts, profile.ts, machines/learning/, dynamics/, prediction/; tests/workoutResponse.test.mjs, fitnessRefinement.test.mjs, fitnessState.test.mjs, profileDefaults.test.mjs, machineLearning.test.mjs, machineDynamics.test.mjs, machinePrediction.test.mjs, machinePredictionValidation.test.mjs | deterministic replay of admitted history; rejected/incomplete/mixed-provenance cases, explicit profile inputs, no fallback calibration, athlete and machine identity, independent evidence and authority; enable each model separately only after parity. |
| NW.8 formal VO2 | vo2Protocol.ts, vo2ProtocolV3.ts, vo2AdaptivePlanner.ts, vo2Estimator.ts, vo2Workload.ts, vo2Evidence.ts, calibrationMachineProvenance.ts; tests/vo2Protocol.test.mjs, vo2ProtocolV3Start.test.mjs, vo2Adaptive.test.mjs, vo2AdaptiveV3Invariants.test.mjs, vo2Estimator.test.mjs, vo2EvidenceFoundation.test.mjs, vo2Workload.test.mjs, vo2BikeTelemetryClock.test.mjs | exact supported estimator/protocol pair, preflight, prescribed workload and cadence, stage extension/termination, HR breach/absence, invalid workload/provenance, fit quality, frozen evidence, successful and rejected promotion. Physical gate independent of ordinary interval workouts. |

NW.6 is primarily native lifecycle/performance qualification; NW.9 is
schema/identity/import-export interoperability. Neither needs a second
science engine. No requirement to port every research-only TS test.

## Important specific parity traps

- Root data.json: Thursday 20–25 minutes resolves to 20; Sunday 30–40
  resolves to 30. Monday repeats hard and easy ten times, including
  final easy; Friday A explicit sequence has only three recoveries.
  Friday B repeats hard and easy eight times. Friday variants must
  retain distinct identity. No weekday substitution or activity coercion.
- Legacy resolver `legacy-hr-target-resolver@1`: exact source display
  string, numeric target, optional intensity ID, quality and explanation
  code are separate. A single numeric target gets +/-5; strict less-than
  gets upper bound N-1; uncapped >= uses max 200; preserve explicit cap.
  Do not reinterpret these bounds as physiological safety thresholds.
- Ordinary phase runtime and frozen prescription both define identities:
  do not generate a different interval ID or lose warmup subsection
  mapping; fixture boundaries must compare both views.
- `hrQuality.ts`: median quality requires five distinct elapsed-second
  samples and at least four seconds span. Duplicate timestamps use the
  existing policy. Integer median differs from even-sample mean median.
- ProForm machine profile v1 has estimated watts at 70 RPM and
  automatic resistance range 1–15. Table values are calibrated estimates,
  not direct observations. Existing phone runtime handles command
  reconciliation separately from guidance; do not make pure recommendation
  itself a USB command. The board's max level 22 is not the automatic
  resistance limit.
- `zoneCalculator.ts` uses fixed legacy HR bins and rounds minutes;
  ordinary summary's wall duration differs from Freestyle active
  duration. Preserve reference behavior in compatibility vectors and
  explicitly identify native honest coverage/display differences.
- `freestyleRideResponse.ts` calculates observed work from fresh
  admitted seconds only, with coverage and provenance; no interpolation.
  Freestyle is not a structured phase response, and passive or shadow
  metrics are not formal VO2 calibration.
- Personalization architecture: E1/E2 shadow, Phase D descriptive,
  formal VO2 calibration feeds E1 shadow, not live HR authority.
  Do not activate experimental H2 or research validation by porting it.
  If the upstream policy evolves, require explicit algorithm-version
  impact review and regenerate fixtures; never silently bless a drift.

## Native effect safety and CI gates

NW.1–4 must not call NativeUsbSession.setResistance automatically.
Manual/native controls and existing HTTP behavior remain as before.
NW.5 initially computes advisory-only decisions; only a separately
reviewed activation slice enables automatic resistance. One local
serialized controller, at most one native command in flight, session
generation and phase check before dispatch, fresh required inputs,
existing USB readiness and authorization, no writes when paused/stopped/
interrupted, no catch-up command burst, no retry storm. On stale HR,
USB loss, ambiguous outcome or security failure suppress further
automatic adjustments and present explicit unavailable/manual state;
the exact hold/recovery policy is specified in NW.5, not invented now.
Do not assert physical load from acceptance. No distributed ownership
enforcement: concurrent use of phone and bike as controllers is an
unsupported operator choice. The native runtime's lifecycle and hardware
bounds cannot substitute for cross-device coordination.

Each PR runs existing Trainer and Native Bike Bridge CI plus the new
pure Kotlin tests and relevant fixture verification. Add the new Gradle
module to the existing CI runner in NW.1; no separate duplicated
pipeline. Establish a clean baseline before each change. Native database
tests exercise migration and real transaction failures with appropriate
host/device tests; JVM reducer tests are not SQLite validation.
Use deterministic synthetic clocks and events; record unsupported
branches rather than skipping cases silently. No model or dependency
upgrades to make parity easier.

## Physical qualification (future)

NR.6 remains separate; use same disciplined APK identity/evidence
capture. NW.2 verify app-side direct chest strap on the actual bike,
including repeat reconnect, screen transitions and no phone present.
NW.3 demonstrate a completed and interrupted ride, app restart, saved
history, raw coverage and unchanged daily aggregates. NW.4 verify
phase timing, pause/cooldown and actual selected routine. NW.5 compare
advisory traces first, then operator-supervised resistance qualification
using existing safe native execution path. No unattended active
resistance-changing workout. NW.6 exercise media/game concurrency,
RAM, storage and responsiveness on the legacy hardware. NW.7/8 need
explicit evidence and protocol qualification, not just successful
compilation.

Record exact source/APK, fixture suite versions, tests run, hardware
observations and any intentional differences from reference. Mark
PASS only for demonstrated scope; PARTIAL for missing evidence or
unsupported algorithms; FAIL for regression, unsafe command,
fabricated evidence, lost/duplicate history or parity drift. No version
bump or release approval in NW.0.
