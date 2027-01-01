# Native HRV migration

## HRV.0 - Source audit and implementation contract

Baseline: 618d10639617db39aabbbe1ad16b6e6539da7fba (PR #325 merged).
Source audit only; no device capture, compiler run, or production change.
The objective is useful optional HRV evidence without changing the BPM
path, workload authority, workout start, or machine Analytics.

### Existing implementation

| Source | Reusable behavior |
| --- | --- |
| src/platform/hrvAccumulator.ts | Rolling RMSSD from genuine RR, backward reconstruction of batched beat times, bounds 272–2000 ms, retransmit heuristic (within 0.5 ms and less than 75% of preceding RR elapsed), suspect jumps over 30%, no differences across physiological rejects or stale-neighbor gaps over 3 s. |
| src/platform/hrvSession.ts | Connection lifecycle, optional-field diagnostics, accepted-RR evidence, reset on reconnect. |
| src/platform/hrvDisplay.ts | Collecting/live/stable/noisy/unavailable/disconnected display; 20 s and 15 clean notifications with no accepted RR before unavailable. |
| src/platform/heartRateDispatch.ts | Mandatory BPM delivered independently of optional energy/RR parse failure; one RR batch per notification. |
| workout-core HeartRateMeasurement.kt | Native parser already decodes 0x2A37 flags, 8/16-bit BPM, energy and optional RR in 1/1024-second units, with malformed optional fields separate from BPM. |
| bridge-app NativeChestStrap.kt | Existing GATT CCCD readiness, copied notification bytes and elapsedRealtime receipt captured before handler dispatch; generation and GATT identity fence, athlete-scoped strap binding, bounded reconnect. Currently drops RR after decoding. |
| NativeBridgeService.kt | One strap per service, scope-checked readingFor and displayedHeartRate; external BPM fallback is display-only for HRV purposes. |
| NativeWorkoutRuntime.kt | Workout telemetry accepted only for running ready sessions; cannot establish pre-workout stationarity from this buffer. |
| NativeWorkoutDatabase.kt | Current schema 10, stable athlete IDs and active slot, scope-fenced readForAthlete, historical data separate from machine Analytics. No HRV storage. |

Capacitor HRV is live-only; no longitudinal baseline can be imported.
Existing BPM histories cannot reconstruct beat-to-beat variability.
The existing parser and BLE subscription are sufficient; no additional
BLE service, strap whitelist, sensor scan, or permission is required.

### HRV.1 - Native live RMSSD

Port a small pure Kotlin accumulator and connection-scoped session in
workout-core; use injected monotonic receipt times and bounded storage.
Reuse the existing NativeChestStrap callback after current-token,
subscription and valid-BPM checks. Reset on connection generation,
athlete rebind, forget, close and disconnect. Publish an immutable
scope-fenced snapshot through the existing service; read on the
existing dashboard update path. No SQLite or web polling changes in
this phase. Live HRV is a measurement, not readiness.

Preserve original live eligibility (15 s accepted RR and 8 successive
differences) and approximately 60 s stable (60 s and 15 differences);
port the legacy thresholds as live compatibility only: at most 25%
physiological rejects and 50% suspect intervals. Neither threshold is
acceptable as a persisted readiness-quality criterion. Expire stale
data on read; do not display an old value indefinitely when BPM is
still present but RR has stopped. Account for beat intervals at the
rolling-window boundary; verify stable status is reachable with
realistic notification jitter. RMSSD is sqrt(mean squared differences
between consecutive accepted RR)), not the variation of BPM.

Do not blindly copy these legacy weaknesses:
- Distinguish absent RR flag from malformed RR and present-but-invalid
  intervals. An RR-bearing sensor with bad data is noisy, not a sensor
  that lacks support. The legacy accepted-RR flag alone conflates them.
- Clean BPM-only notifications after RR was seen, malformed optional
  fields, invalid mandatory packets and lost RR must not bridge an
  unknown beat sequence. Avoid clearing valid BPM due to HRV.
- The old accumulator handles near-identical retransmits but does not
  explicitly reject every backward reconstructed beat timestamp.
  Test duplicate multi-RR batches and overlapping/backward delivery;
  never insert an out-of-order beat into an ordered rolling buffer or
  compute a difference across an uncertain boundary. Receipt time is
  a transport approximation, not an ECG timestamp.
- Inspect contact flags when contact detection is supported; absent
  contact is an HRV quality failure, unsupported contact detection is
  not a failure. No change to existing BPM admission.
- Track contiguous pair count, duration, gaps, suspect/invalid and
  retransmit counts separately. No interpolation or manufacture of RR.
- BPM-only detection after 20 s and 15 valid clean notifications with
  no RR advertised; late RR automatically moves out of unavailable.
  Distinguish disconnected, collecting, no RR supplied, noisy,
  usable live, stable and stale. No model-specific assumptions.

Use existing dashboard HR area for compact value/state, not new
navigation or a second BLE connection. Missing HRV never blocks Start,
workout recording, existing recommendations or automatic control.

### HRV.1 acceptance

Port shared parser vectors without altering their mandatory/optional
semantics. Translate the substantive cases in tests/hrvAccumulator.test.mjs,
tests/hrvSession.test.mjs, tests/hrvOptionalFieldContinuity.test.mjs and
tests/hrvDisplay.test.mjs. Verify exact known RR/RMSSD, batch order and
receipt offsets, valid equal intervals vs retransmits, invalid and
suspect RR, gap exclusion, window expiry, stable reachability,
malformed optional and BPM-only continuity, late RR, stale RR with
fresh BPM, disconnect/reconnect, old callback, athlete scope fencing,
contact flags and memory bounds. Compare clean synthetic sequences
against TS before altering behavior on documented edge cases.
Exercise native console with existing RR-capable strap, and simulate
BPM-only packets if no physical BPM-only strap is available. No new
workout is required to test idle live acquisition. Report observed
actual RR support and quality; do not log raw beat sequences by default.

### HRV.2 - Opportunistic pre-workout acquisition and persistence

Separate live exercise HRV from resting evidence. Proposed resting
protocol: 90 s stabilization plus 60 s uninterrupted measurement,
quietly seated on the bike, natural breathing, before the workout.
Never delay Start; incomplete windows remain incomplete. Require
fresh zero RPM from existing live USB snapshots (not observeBike's
running-only buffer), controller idle and no live workout, stable
athlete and strap, no missing or stale motion evidence. Zero RPM
establishes no pedaling, not guaranteed posture or absence of other
movement; label as stationary pre-workout unless posture is explicitly
confirmed. Reset on movement, start, pause, loss of telemetry, rebind,
strap change or gaps. Post-exercise idle must not be mislabeled as a
pre-workout baseline; attach the candidate to the next explicitly
started workout, with a bounded freshness interval and clear context.
Keep exercise-window observations separate; no baseline use.

Use stricter persisted quality than live. Initial policy to qualify:
a full 60 s continuous elapsed interval with at least 95% accepted
physiological coverage, no unresolved suspect/invalid beats or
unknown continuity gaps; report rejected windows rather than
substitute values. Treat these as engineering acceptance criteria
to validate against actual strap traffic, not medical standards.
Retain RMSSD, mean HR, duration, pair count, quality counts, start/end,
measurement context, algorithm version and athlete/session identity.
Prefer compact summaries rather than indefinite raw RR storage.
Persist on existing serialized workout worker, atomically with
completed workout ownership where applicable. Discarded/deleted
workouts do not contribute to workout-linked readiness. Do not
silently reassign measurements across athletes. A schema 10-to-11
migration is a later implementation decision; preserve all existing
migration paths and test on a database copy. No device address in
exports or logs. Invalidate progression on committed evidence.

### HRV.3 - Web stats

Show last qualifying stationary pre-workout RMSSD in ms, relative date,
sample count, resting HR, provenance and quality. A 28-day prior
baseline with at least 10 comparable independent measurement dates
and a seven-day rolling lnRMSSD trend is a proposed initial policy.
Use one deterministic daily observation (first eligible pre-workout)
rather than selecting the best value; no future leakage or mixing
resting with exercising readings. Record time of day and protocol,
recognize context limitations, do not pool noncomparable observations.
Show below/within/above personal range, not population fitness grades,
and distinguish missing RR, insufficient baseline and poor quality.
No invented zeros or readiness percentages. Keep full history and
quality reasons in diagnostics; use existing progression snapshot
and JSON/CSV export. No native progression or machine Analytics
changes necessary for this portal phase.

### HRV.4 - Personal validation

Prospectively compare stationary HRV and resting HR with subsequent
workout evidence (AP pilot, perceived fatigue where available),
accounting for session type, measurement timing and workload. Higher
resting HRV is not universally better; exercise suppresses HRV and
unusually high values can be misleading. No automatic prescription
changes before validation. A small personal sample cannot establish
causality. Keep VO2 assessment migration separate.

## HRV.0 verdict

HRV0_CONTRACT_READY. No architecture blocker to HRV.1. Real RR
packet quality, stable reachability on the user's strap, idle motion
freshness and useful resting acquisition yield remain unverified.

### HRV.2 implementation

HRV.1 merged and the user confirmed live HRV appeared while idle.
Acquire on the existing USB poll before the running-only recording gate.
Require fresh zero RPM and zero reported watts, controller Idle, ready
runtime, selected athlete and fresh native HR/RR generation. Require
150 seconds of uninterrupted stationary polling (gap at most 3 seconds)
and a fresh stable rolling window with 59–62 seconds accepted RR,
zero physiological rejects, suspect intervals or continuity breaks,
and all adjacent pairs accounted for. Mean HR is derived from accepted
RR intervals, not a separate resting HR test. Retain receipt-time
approximation, not ECG timestamps. Exclude the first 30 minutes after
the most recent terminal workout as a conservative post-exercise
heuristic, not a validated recovery period. Never infer seated posture.
No explicit countdown or mandatory waiting period.

Schema 11 adds one optional workout-linked summary with cascade delete.
Capture at start, attach after the workout start transaction succeeds,
on the same serialized worker; optional insert failure must not stop
the workout. A crash between start and attachment may lose the optional
measurement. Discard explicitly removes the row in the existing
transaction; history deletion cascades. Read only completed sessions
joined to their original owner. Existing imported cache and Analytics
unchanged. No raw RR retained. HRV.3 will consume completed observations;
no readiness or portal changes yet. Verify actual yield on the bike
and adjust acquisition policy if overly restrictive.

### HRV.3 implementation

The shared progression snapshot includes completed owner-scoped HRV
observations, deterministic first measurement per UTC date, and a
seven-calendar-day geometric mean of positive RMSSD (minimum three
measurement days). Latest daily measurement is compared with the
preceding 28 calendar days, excluding the latest date, using exp(mean
log RMSSD ± sample standard deviation) after ten positive daily
measurements. Zero RMSSD is retained but not log-transformed or
classified. Same algorithm only; measurement time and quality retained.
The range is descriptive, not a clinical normal range or readiness
score. It does not control workouts. A no-data state does not infer
whether the athlete has a BPM-only strap. The portal shows date age,
mean HR, measurement duration, personal range and dated trend;
diagnostics and JSON/CSV retain all qualified observations. No new
poller, database migration, imported cache change or Analytics change.
Physical yield and visual verification pending.
