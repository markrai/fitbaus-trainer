# Native VO₂ assessment migration

## VO2.0 — source audit and contract

Baseline: 1bdbe53c9b0e0ea4f75c708266c41cd56bd0f77e (HRV.3 merged).
Verdict: VO2_0_CONTRACT_READY. Source audit only. The estimator already
exists in native workout-core; the outstanding work is acquisition,
provenance, durable assessment results and presentation. No production
change in this phase. HRV.4 remains an independent evidence-collection
task, not a dependency of VO₂ migration.

### What already exists

| Component | Current status |
| --- | --- |
| src/vo2Protocol.ts | Fixed v2 protocol: five-minute warmup and cooldown, nominal three-minute stages extended to four or five minutes, target three eligible stages, maximum four attempted stages, nominal 25 W increment, protocol resistance ceiling 10. |
| src/vo2ProtocolV3.ts and vo2AdaptivePlanner.ts | New phone sessions use v3 routing; older sessions retain v2. Adaptive v3 chooses the next workload based on observations and hard/planning HR ceilings, bounded at four stages and 30 minutes. Default policy uses 12 BPM planning margin, 5 W minimum separation/increment, 20 W normal and 25 W maximum increment, 15 W fallback, at most one lower retry. Experimental one-off policy is not the default. |
| src/vo2Workload.ts | Final 120-second workload summary, at least 45 samples; measured watts or calibrated table at verified cadence; prescribed-only not eligible. |
| workout-core Vo2Assessment.kt | Native pure estimator v2 accepts evidence schema 2 and protocol bike-submax-70rpm v2/v3. Native steady-state calculation and linear regression already available. |
| workout-core Vo2AssessmentTest.kt | Shared phone TSV estimator cases, extension timing and workload evidence checks. |
| HistoricalVo2Reader.kt | Replays retained supported stage evidence and frozen profile, compares stored status, reason codes, counts, used IDs, fit and estimate. Returns diagnostic text; does not establish measured workload or physical calibration. |
| HistoricalProfileOverview.kt | Selected athlete's linked imported summaries, validates original owner/session before showing latest reported estimate. Only one latest value, not a longitudinal assessment series. |
| AthleteProfileActivity.kt | Existing user-entered VO₂ and reported historical VO₂ shown separately; native live assessment explicitly disabled. |
| NativeWorkoutRuntime / NativeWorkoutCatalog | Existing native workout lifecycle, controller ownership, direct HR samples, native telemetry, fixed frozen plans and guidance. No native VO₂-specific stage runner. |
| Shared web progression | Existing scope-fenced snapshot, caching, JSON/CSV export and UI. No VO₂ history field. |

### Estimator limitations

The legacy method extrapolates steady-state HR against workload:
predicted HRmax = 208 - 0.7 × age; submaximal ceiling = 85% of
predicted HRmax; OLS of HR against W; predicted maximal workload =
(predicted HRmax - intercept) / slope; estimated VO₂ = 10.8 × predicted
maximal watts / body mass in kg + 7 mL/kg/min.

Existing eligibility: age 10–100, mass 20–250 kg, at least three accepted
and eligible stages, HR >=110 and below submaximal ceiling, increasing
eligible HR and watts, positive slope, R² >=0.70, predicted HRmax
120–220, extrapolated workload greater than last eligible stage and
<=800 W, estimate 10–100 mL/kg/min. Each of the last two 60-second HR
windows needs >=45 distinct valid seconds and mean difference <=5 BPM.
Fit labels low/moderate/high describe linearity, not accuracy of VO₂
or confidence intervals. These are existing algorithm bounds, not
clinical eligibility or individualized exercise safety guarantees.

Do not rename controller-reported watts to measured watts. Existing
same-bike repeatability demonstrates internal consistency, not
independent power accuracy. The old table's calibrated label also
does not supply independent physical calibration. Keep historical
replay semantics unchanged. For new native assessments introduce an
explicit controller-reported workload provenance and versioned native
protocol/estimator adapter or extension; reuse math, not unsupported
measured/calibrated evidence labels. Any estimate from uncalibrated
controller watts must be clearly identified as device-based and
unverified against gas exchange. Do not claim a validated VO₂max test,
derive VO₂ from ordinary rides or blend it with the AP metric.
Retain profile snapshot at assessment start rather than recomputing
old results with today's weight/age. RR/HRV support is not required;
valid direct BPM is required.

### VO2.1 — read-only historical and profile projection

Use existing scope-owned progression worker and existing native
profile fields. Expose user-entered VO₂ separately from device-derived
or historical results, with observation date and source. No new input
UI or profile mutation. Build historical series from owned imported
workouts; reuse/refactor the existing validated summary envelope and
replay code, not its human-readable message as a machine contract.
Distinguish supported replay agreement, mismatched/insufficient
evidence, legacy/unsupported report and no assessment. Historical
reports remain reported/unverified; never promote them to native
calibration, prescriptions or current demographics. Preserve original
source identity and session checks even for claimed history; no
cross-athlete result leakage. Do not synthesize an estimate from
BPM-only traces. Count absent versus rejected evidence. Keep import
cost bounded: use existing imported inventory/cache path if needed,
avoid a new expensive full scan per portal request. No schema migration
needed for read-only projection. Publish via existing snapshot and
CSV/JSON export. Check actual retained archive counts on console; code
audit alone cannot establish that any VO₂ assessment was imported.

### VO2.2 — native assessment acquisition

Restore an explicit VO₂ Max Estimation selection, not a regular
adaptive workout, with existing controller ownership and lifecycle.
Reuse bounded v3 acquisition approach and frozen policy; first port
pure stage/workload decision code with shared phone scenarios.
Retain v2/v3 legacy replay unchanged. Avoid implementing a second
workout recorder or resistance transport. Require valid age/mass,
fresh direct HR, coherent controller telemetry, available workload
ladder and normal start conditions. Keep five-minute warmup/cooldown,
70 RPM target, 180/240/300-second stage checks and bounded four stages.
Do not let ordinary personalization change the frozen test stages.
Use actual controller-reported power and verified cadence/resistance,
unique source sample IDs, freshness and contiguous active windows.
Require observed rather than requested workload; never substitute
prescribed levels or table power for missing observed telemetry.
Consider excluding settling transitions and require paired HR/workload
coverage for each qualifying stage. Adapt next stage only within
bounded resistance and watt increments; no escalation after lost HR,
invalid fit, ceiling breach, controller disconnect or manual stop.
Offer cooldown and allow Finish/Discard at any time. Treat pause,
unknown gap, process restart or athlete/source change as invalidating
the affected assessment, not ordinary workout recording; preserve
history and report the reason. Use the existing serialized lifecycle
and completion transaction for immutable evidence/result persistence;
a failed or discarded assessment must not overwrite prior results.
Record failed attempts and protocol termination separately. No HRV
or ordinary recommendation authority.

Test: deterministic TS/native fixture comparison, stage extension
boundaries, duplicate/stale/missing HR, stable cadence and workload,
controller source identity, non-monotonic loads/HR, safe bounded
planner choices, max duration, early cooldown, pause and resume,
profile edits, completion retry, discard/delete, scope change and
restart. Exercise physical bike with actual strap and verified
controller readback before claiming live qualification. Use
conservative progression and allow voluntary termination; do not
assume age-predicted HRmax is a known personal safe threshold.

### VO2.3 — web history and interpretation

Show latest estimate with mL/kg/min, source, method/version, relative
date, eligible stages, fit quality and important evidence limitations.
Separate user-entered, historical reported and new native
controller-based methods; do not draw a single trend across methods,
equipment epochs or incompatible protocols. Show comparable
assessment history, failed attempt reasons and frozen input/fit
details in diagnostics and exports. No automatic prescription or
VO₂ replacement. Do not give a population percentile without a
verified applicable cycling reference population and honest uncertainty.
A new native protocol may be compared against a published validated
submaximal method later; do not silently substitute such a method or
assume that it validates the existing regression.

## Scope and outstanding evidence

No changes to HRV, AP, workout recommendations, machine Analytics,
controller code, database, or portal in VO2.0. Repository confirms
native estimator and historical replay code exist and their tests
are present. No fresh execution of the test suites, physical
assessment, independent power calibration, or retained database
inspection was performed. The practical yield of three eligible
stages on this athlete/bike remains unknown. VO2.1 is the next
implementation phase; VO2.2 requires device qualification.

### VO2.1 implementation

The web snapshot now contains a separate user-entered profile value
and historical reports from the existing imported summary pass. Replay
returns a typed agreement/mismatch/unsupported/inconsistent outcome
without changing the existing estimator or history messages. Ownership
requires original source athlete and session identity as well as
current imported ownership. A report may be displayed despite
unsupported or differing replay, explicitly labeled as unverified;
no recalculated estimate replaces the original. Missing estimates
remain null. Imported contribution cache version 2 adds these compact
records; the first analysis after upgrade rebuilds the old cache once.
Profile saves invalidate the shared snapshot. No new scan, database
migration, native assessment, or prescription authority. Physical
inventory and actual portal rendering still require verification.

### VO2.2A — pure native stage engine

The first implementation slice deliberately does not expose a live
workout or issue resistance commands. NativeVo2Protocol owns only
assessment phase decisions and stage evidence, not workout recording.
It uses the phone's nominal ProForm resistance table solely for
planning, never for estimator watts. A separate native protocol and
estimator identity preserve legacy v2 replay semantics while sharing
the numerical regression. A sample requires direct HR, co-timestamped
controller RPM/watts, fresh requested-level readback and unique source
IDs. Final two minutes require paired coverage, steady HR, cadence
and controller workload consistency. The requested-level readback
does not establish independently measured brake torque.

The bounded planner retains 5–25 W nominal increments, 12 BPM
planning margin, 70 RPM, 5-minute warmup/cooldown, up to four work
stages and 180/240/300-second checks. It intentionally differs from
the phone v3 retry paths: no lower retry after ceiling breach, no
escalation after invalid workload or unstable stage, and no skipping
past a failed evidence window. No automatic assessment on pause or
continuity loss. Fresh live HR is checked during warmup and work.
The engine emits an explicit termination and optional fit; it does
not itself guarantee a safe workload or establish VO₂max accuracy.
Controller-reported estimate is separately identified. Regression
tests cover timing, provenance, successful fit, missing/duplicate
samples, ceiling, stop, controller loss and continuity. Existing
shared legacy estimator fixtures remain intact. This is native
policy implementation, not a full behavioral port of the TS planner.

Next VO2.2B: integrate with the existing serialized session and
controller-owned actuation path, preflight, native selection and
phase display; verify readback and pause/finish/discard behavior.
VO2.2C: transactional assessment evidence/result persistence and
physical qualification. Do not expose live assessment until the
lifecycle and storage are connected. No changes to ordinary
personalization, HRV, AP, machine Analytics or the web UI in 2A.

### VO2.2B — native lifecycle and controller integration

The assessment has a separately identified frozen recording envelope
(300/1200/300 seconds) outside the ordinary recommendation catalog.
The actual stage clock is the native protocol engine, not the static
envelope. The existing coordinator records metrics and owns the
start, early cooldown, finish and discard transactions. The engine
runs on the existing 500 ms serialized worker; its immutable,
session/athlete/USB/strap/controller-scoped publication supplies
targets through the existing StagingWorkoutControl and local
actuation readback fences. No new direct resistance transport.
Suppress ordinary advisory and HR target arrows for assessment.
Preflight requires explicit age and weight, fresh direct HR, ready
bike and existing controller start checks. The UI selector, dynamic
stage status and cooldown control are wired but disabled until
VO2.2C connects durable results. No assessment can be started
through either the selector or the direct startStructured route.
A loss of controller/strap continuity, automatic authority, or
pause invalidates the attempt; interrupted assessment is Finish
or Discard rather than an automatic assessment resume. Low
cooldown target is permitted without HR only when it cannot
increase observed resistance; existing controller safety/readback
checks still apply. Failure to command cooldown leaves manual
control, not a guarantee of resistance reduction. The runtime
publication currently clears when the workout terminates, so
VO2.2C must persist the result before enabling the feature.
Physical and full CI qualification remain pending.
