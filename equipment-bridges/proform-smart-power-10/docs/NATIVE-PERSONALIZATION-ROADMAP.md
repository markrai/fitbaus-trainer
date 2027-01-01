# NW.7.0 — Native athlete profile and personalization consolidation

Disposition: source assessment complete; NW.7.1 implementation-ready.
Audited main: `48f46caec7e41429bdf7065433c4d1e8310685e5` (PR #277).
This is a source-level assessment and implementation contract, not a physical
qualification or a claim that any historical workout is prescription-eligible.

## Product objective

Make the console the independent owner of the rider's profile, observed
capacity, longitudinal progress, and eventually adaptive workouts. Reuse the
qualified Capacitor mathematics and fixtures rather than porting browser
orchestration or every research experiment. Keep existing native workout
execution and the HR-driven resistance controller unchanged until a separate,
explicit activation decision.

## Reuse map

Phone paths are repository-relative. Native core paths are relative to
`native/workout-core/src/main/kotlin/com/fitbaus/workout/`; native storage
and UI are in the bridge-app host package.

| Source | Native starting point | Decision |
| --- | --- | --- |
| `src/contracts/athlete.ts`, `src/profile.ts`, `src/contracts/fitnessMetric.ts` | Stable local athlete_identity and explicit history_athlete_link | Port validated optional demographics and metric provenance, not legacy form defaults or browser storage. |
| `src/workoutResponse.ts`, `src/contracts/workoutResponse.ts` | FrozenWorkoutPlan, NativeWorkoutCatalog, WorkoutSession, WorkoutEvidenceBuffer, SQLite workout_sample | Port pure phase-response derivation and strict historical response reading first. Preserve actual phase execution, completion and observation coverage. |
| `src/fitnessRefinement.ts` | No native passive projection | Port current v2 fixed-HR-window qualification and deterministic history rebuild. V1 remains historical; its wider cluster is not normalized power. |
| `src/fitnessState.ts`, `src/contracts/fitnessState.ts`, `src/calibrationMachineProvenance.ts` | No native physiological state store | Keep formal, user-entered, demographic, resting-session and descriptive evidence distinct. Preserve formal protocol/estimator/machine identity; no promotion merely because an imported number exists. |
| `src/personalizedPrescription.ts`, `src/personalizedPrescriptionCharacterization.ts` | NativeWorkoutAdvisory and frozen HR plan, not E1/E2 | Defer until native formal calibration and phase-response prerequisites exist. Port bounded E1/E2 shadow behavior selectively. |
| `src/vo2Protocol.ts`, `src/vo2ProtocolV3.ts`, `src/vo2AdaptivePlanner.ts`, `src/vo2Estimator.ts`, `src/vo2Workload.ts`, `src/vo2Evidence.ts` | Ordinary VO2-intent workouts, not formal assessment | NW.8: separately qualify the protocol, estimator, evidence and promotion pair. |
| `src/hrPersonalizationReadiness.ts`, `src/hrIntensityCandidate.ts` | Fixed legacy HR targets | Defer diagnostic H2; seated resting-session HR and demographic predicted maximum HR are not measured threshold or live target authority. |
| `src/machines/` learning/dynamics/prediction, E4A, settled-workload/threshold research | Existing conservative native advisory and local actuation | Do not port wholesale. Revisit a specific algorithm only when a demonstrated product gap requires it. |

## Data reality and evidence eligibility

NW.9 migrated 89 workouts, 51,347 HR and 18,584 bike rows; the migration
report confirmed 75 workouts with a linked source athlete and 14 with unknown
athlete identity. Those are the original migration totals, not a current
count after deletion. The actual archive and live console database are
private on TITAN and were not available for this source audit.

The importer preserves raw summary JSON, versioned workout responses, samples,
quality flags, archive receipt and source athlete association. History is not
a fitness-state migration. In particular:

- The confirmed association may resolve a known historical owner for an
  analysis projection, but must not rewrite source IDs or assign the unknown
  14. Match response session and athlete to the original summary before
  translating to the local athlete. Never infer identity from dates or values.
- Imported workout_response v1 is the existing mature evidence contract.
  Reuse its strict reader and verify raw/sample consistency, phase bounds,
  timing, ownership, coverage and source. Missing evidence remains missing;
  do not synthesize phase boundaries from today's plan or a minute HR trace.
- Native sessions have frozen phase semantics, actual active duration and
  earlyCooldownMs. Native samples retain metric, active second, value and
  observation identity/receipt time; evidence admission already rejects
  stale/duplicate/out-of-range samples. However, native scalar storage does not
  itself encode ordinary telemetry's measured/calibrated power class,
  machine calibration instance or per-row bike availability. Audit the
  actual USB producer and persist sufficient provenance for future evidence;
  do not retroactively declare older watts calibrated or measured for science
  solely from the WATTS metric name. Missing resistance polls are not zero.
- For passive trend admission, require valid known owner, comparable machine
  and workload provenance, sufficient completed work phase and coverage.
  Reject unresolved timing/overlap, incomplete evidence, incompatible source
  or unknown ownership as applicable. Evaluate row flags at the row level;
  an isolated invalid sample is not a reason to silently discard a whole
  otherwise eligible workout. Record exact rejection reasons. Imported
  quality flags were designed for retention/display, not a scientific gate.
- The phone's v2 algorithm requires >=4 measured or >=5 calibrated sessions,
  >=4 distinct UTC workout dates, >=480 seconds planned and completed work,
  >=80% session completion, >=75% session HR and fresh-bike coverage, >=90%
  phase completion, >=80% phase HR coverage, >=80% measured or >=90%
  calibrated watts coverage and >=75% cadence coverage, plus plausibility and
  stability gates. Compare only the same intensity within a fixed 2 BPM
  window, retain source classes and the formal-anchor time restriction.
  Copy the source algorithm/fixtures rather than treating this abbreviated
  list as a replacement specification. Do not relax gates to obtain a result.
- Formal VO2 and workload calibration retained in imported summaries are
  historical reported observations until their identity, protocol/estimator
  version, profile inputs, evidence and machine provenance are validated.
  Reported values, E1 candidates, E2 diagnostics and age-estimated HRmax
  are not equivalent to newly verified native calibration.
- Recovery graphs are descriptive active-time observations; inferred
  cooldowns, sparse traces, pauses and missing samples limit comparability.
  Do not feed them to prescription or fitness-rating logic in this effort.
- History now supports deletion. Any derived projection must exclude deleted
  evidence and be invalidated/rebuilt after deletion, import, profile change
  or algorithm-version change. Import receipts describe the original
  archive, not currently available evidence. Do not resurrect deleted rows
  through a replay or silently retain unsupported derived metrics.

## Next implementation slices

Keep these as coherent product increments, one PR per slice. No additional
architecture-only phases or repeated migration qualification.

### NW.7.1 — Profile and historical evidence inventory

Add an editable native Profile activity reached from Dashboard, not a new
standalone app. Use the existing athlete identity, explicit optional age,
body mass and height with explicit units, optional sex as needed by the
existing profile contract, and an optional user-entered VO2 value only if
clearly distinguished from formal assessment. No invented defaults. Persist
versioned profile data in SQLite additively; preserve imported/native rows.
Show an honest empty-state fitness view and source/quality/date labels for
any available historical reported VO2 observation. Do not auto-populate
demographics from historical snapshots or promote formal calibration.

Include a read-only inventory that reports available linked and unlinked
history, valid response versions/ownership, phase types, raw HR/bike coverage,
workload provenance and candidate rejection reasons. Use the existing TS
qualifier on the retained private archive as a reference on TITAN; no real
IDs or physiological values in GitHub. The actual count is an implementation
acceptance result, not a prediction. It is acceptable to find no admissible
trend. Qualify profile persistence, migration from populated v5, unknown
fields, and unchanged workout behavior.

### NW.7.2 — Durable workout response evidence

Port only the pure response kernel and parser semantics needed by passive
fitness. Reuse frozen phase identity and actual active-time boundaries,
including early cooldown and interrupted sessions. Capture independently
sampled HR, cadence, observed watts and resistance without inventing common
sample timestamps; qualify power source and machine identity at the producer.
Do not count requested/commanded resistance as observed, or synthetic
missing samples as zero. Use bounded background derivation after durable
completion; keep the controller worker free of heavy analytics.

Retain original imported response and provenance; validate or reconstruct
only where evidence supports it. Version derived responses and make them
replayable from source. Shared synthetic fixtures must compare Kotlin and
TypeScript coverage, scalar statistics, phase boundaries and rejection codes.
Test completion, pause, early cooldown, missing/mixed provenance, conflicting
owner, deletion and restart. Historical samples that lack required provenance
remain display-only.

### NW.7.3 — Passive fitness trend and profile display

Port `fitness-refinement-v2` selection, replay, baseline and guarded trend
math with cross-language fixtures. Keep its 2 BPM binning, source policy,
formal anchor and guarded update limits (1.5% improvement, 0.75% decline
per session, decline corroboration) unchanged. Persist a versioned,
rebuildable descriptive projection with bounded evidence IDs/digest,
dates, quality and reason counts. Rebuild deterministically after eligible
history changes and publish only if the input revision is still current.
On missing/deleted evidence clear or invalidate the affected projection
rather than retaining an unsupported trend. Expose available/insufficient
evidence on Profile, with observed workload at comparable HR and the
number/date range of qualifying rides. No change to live HR or resistance.

### NW.8 — Formal VO2 assessment

Resume the existing formal-assessment roadmap only after profile and evidence
foundations are available. Port a supported protocol/estimator pair using
its versioned admission/termination/guard fixtures. Require valid current
profile, verified machine/workload provenance, eligible stages and explicit
user initiation; qualify physical safety separately. Preserve reported
historical results without silently selecting them as current calibration.
Only a qualified native assessment or separately validated historical
promotion can become formal evidence for E1. Keep assessment output
independent of ordinary workout control.

### After NW.8 — Shadow prescription, then a bounded activation proposal

Port only the E1 aerobic-base/aerobic-volume/threshold candidate path and the
E2 characterization needed to evaluate it against observed work. No
unsupported extrapolation, no automatic target-HR or duration change.
Freeze candidates before sessions, keep legacy HR controller authoritative,
and collect prospective predicted-versus-observed evidence. Publish a
specific reviewed activation proposal with explicit user opt-in, bounded
change, stale/insufficient evidence fallback, rollback and unchanged physical
actuation constraints. E4B/C are not implemented product steps in the phone;
do not treat their names as an existing validated algorithm. Longitudinal
training adaptation is the goal, not an achieved capability.

## Exit and next step

NW.7.0 closes with this source-level reuse and dependency assessment.
NW.7.1 is next. Do not require a separate archive replay phase before starting
it; use the private real-data inventory in its acceptance check. No physiology,
control or profile data was modified during this assessment.


## NW.7.1 implementation

Dashboard → Profile opens a private native activity when no workout is active.
All fields are optional and use the existing phone profile validation ranges:
age 10–100 years, weight entered in pounds (20–250 kg equivalent), height
24–108 inches, optional sex, and user-entered VO₂ 10–100 mL/kg/min.
Schema v6 adds only athlete_profile, keyed to the existing local athlete.
No demographic or fitness values are inferred from old summaries. A
user-entered VO₂ observation retains its original timestamp when unrelated
fields change. Historical reported estimates are displayed separately with
their reported fit and workout date; neither source becomes formal calibration.

The on-demand evidence inventory scans current imported workout summaries
and counts unflagged raw samples, source links, response version claims,
phase kinds, reported power provenance, and preliminary screening reasons.
It is read-only and deliberately does not claim strict response validation,
raw/summary parity, machine comparability or scientific eligibility.
Native response derivation and strict qualification belong to NW.7.2.

For acceptance on TITAN, verify the retained archive using the existing
history_bundle.py verifier, extract only workouts.ndjson to a private
temporary directory, then run:

```text
npm run build
node scripts/audit-native-fitness-evidence.mjs <private-workouts.ndjson>
```

The script calls the actual Capacitor Phase D qualifier and reports aggregate
counts only. It evaluates the archive as captured, not current bike history
after possible deletions, and does not establish native qualification or
promote state. Compare the on-bike inventory against the current database,
test save/reopen/clear of profile fields, and confirm normal workout
operation. Keep the original archive and any report with actual athlete
data outside Git. No extra migration phase is required.


## NW.7.2 implementation — native workout response foundation

The native response v1 derives independent metric distributions and coverage
from durable completed-workout samples and the original frozen plan. It
retains distinct warm-up subsections, work/recovery intervals, early
cooldown, completion fraction, pauses and interruption evidence. A
fractional-second early cooldown leaves the ambiguous second out of
phase statistics. Freestyle does not invent structured phases.

The producer audit found that NativeUsbSession passes the controller's
WATTS field and the RESISTANCE (field 2) requested-level readback into
NativeWorkoutRuntime. Field 2 is not the independent actual-resistance
field 18 or a measured physical load. Schema v7 adds a nullable
evidence_source column to workout_sample, recording the actual producer
class for future observations. Existing records remain unknown. The
controller-reported power is not relabelled as calibrated or measured
power; no verified per-machine calibration identity is claimed. No polling,
actuation or freshness rule changes.

The versioned native response is replayed on demand from committed rows,
not stored as a second mutable copy. This deliberately avoids analytics on
the recording worker, migration-time bulk calculations and stale cached
responses following deletion. History detail shows phase-level averages
and coverage. The pure derivation is also available for subsequent
passive fitness projection.

HistoricalResponseReader checks the phone v1 response's identity, version,
completion, contiguous phase bounds, scalar validity, coverage ratios and
reported workload provenance without changing the original row. A valid
contract alone does not prove raw sample equality, machine comparability,
or Phase D admission. Profile screening now distinguishes invalid response
contracts from structurally valid ones still awaiting those checks.

Remaining qualification before NW.7.3 can admit real observations:
compare historical response statistics against retained raw samples,
verify machine/power provenance, and run cross-language golden fixtures
and the private archive audit on TITAN. Until then, all native responses
are explicitly non-prescriptive and imported responses remain historical
evidence, not promoted fitness state. Existing workout targets are
unchanged.


## NW.7.3 implementation — passive fitness replay and historical comparison

The Kotlin core ports the phone v2 Phase D gates, within-session weighted
phase medians, first-eligible fixed 2 BPM window selection, minimum
independent dates and measured/calibrated session counts, guarded
improvement/decline, quality classification, formal-anchor filtering,
rounding and FNV-1a evidence digest. Shared synthetic fixtures exercise the
same TypeScript and Kotlin replay. The core accepts qualified observations;
it does not turn an unverified controller value into measured power.

Profile now performs a read-only historical comparison on its existing
background worker. It screens linked phone response v1 records using the
original policy, then requires known consistent active time, a matching
frozen ProForm machine selection/profile version and measured-labelled
source evidence. Raw HR and bike records must reconcile with the response
coverage, provenance and phase statistics. Missing/malformed evidence,
mixed/calibrated source without independent validation, and incompatible
machine context are rejected with counts. Different reported machine
profile versions are not combined. Raw reconciliation establishes
consistency with retained observations, not independent physical accuracy
or proof that two rides used the same physical bike.

The resulting historical reported-workload comparison, if available, shows
baseline, guarded trend, percentage change, HR interval, intensity,
date range, evidence count and algorithm/digest. It is explicitly
descriptive and never promoted to qualified fitness, formal calibration,
or prescription authority. Native controller-reported watts and older
unknown-provenance samples are not admitted to the v2 measured/calibrated
source classes. The screen explicitly reports that exclusion.

Instead of persisting a second projection cache, replay the versioned
algorithm from the durable, current rows whenever Profile is opened or
refreshed (including after profile save). Check imported source identity,
links and row hashes before publishing; if the source set changed, fail
closed and require refresh. Deletion removes the input, so replay cannot
retain a now-unsupported trend. There is no schema change or work on
the recording worker. No promoted formal anchor exists yet on native;
the core supports an anchor for later NW.8 integration.

Acceptance still requires CI, physical Profile performance, the private
archive comparison on TITAN, and qualification of machine/workload
provenance. Do not infer that historical policy candidates are actual
eligible native training evidence. A lack of enough comparable observations
is a valid result. The replay foundation is implemented; native longitudinal
fitness admission remains blocked by that evidence gap and must be
addressed as part of the formal assessment/workload qualification work.


## NW.8 — Formal assessment estimator foundation

The pure Kotlin assessment kernel now supports the original estimator-v2
mathematics for protocol v2 and v3, including sliding two-minute steady HR
windows, stage eligibility, submaximal ceiling, increasing HR/workload
checks, linear fit, extrapolation and estimate limits. It retains all
attempted-stage reasons. Native admission additionally checks measured
sample counts and median consistency, or verified cadence evidence;
a claimed workload label alone is not accepted. Synthetic fixtures run
against both the existing TypeScript and the Kotlin implementations.

Historical History detail replays supported versioned assessment records
using their original frozen age/weight and reported stage evidence.
It reports agreement or disagreement, not a new physiological estimate
or formal calibration. No legacy-v1 relabeling, profile substitution,
or promotion of historical or user-entered values occurs.

Profile exposes assessment prerequisites. Live assessment is deliberately
not enabled in this PR: the current native WATTS source is controller
reported and the level readback is not independent physical resistance.
The phone's 70 RPM estimated-watt table is not independent validation
of either. The code does not change recording or issue USB commands.

### Required physical evidence and next implementation

On TITAN, review retained hardware qualification and calibration records,
the protocol field definitions and the actual installed console/controller
identity first. Identify what the WATTS field represents, whether the
existing 70 RPM table is applicable to this physical machine, and whether
there is a documented independent reference supporting its accuracy.
Reusing the same controller reading as its own reference is not
qualification. If adequate evidence is absent, report that explicitly;
do not manufacture a measured/calibrated source classification. Where
a suitable reference is available, compare synchronized controller watts
and reference watts at comfortable stable cadence and rider-selected
loads, retaining freshness, requested and independently observed
resistance, sample coverage, repeatability and error. Do not automatically
change resistance for this investigation, force high HR, or run a new
formal assessment. Keep raw device and athlete evidence private.

After workload evidence is resolved, implement the dedicated native
assessment runtime and durable evidence lifecycle using the existing
controller ownership and pause/finish semantics. Preserve the current
phone v3 adaptive selection policy (or obtain explicit agreement on a
different protocol), frozen profile, stage timing, ceiling and stale-HR
guards, bounded actuation, termination and cooldown. Validate against
shared protocol fixtures, then qualify the live runtime on the physical
console before allowing any assessment to become formal fitness state.
Do not use ordinary VO2-intent interval workouts as a substitute.
No schema change in the estimator-foundation PR; live collection and
promotion remain outstanding. CI and real historical replay remain to
be verified.


## NW.8.1 disposition and NW.8.2 — Same-bike cardiovascular progression

The 2026-12-28 private workload investigation found controller output
repeatable within 1 W in 1,208 matched retained native/phone samples.
The controller's watts are a calculated, controller-reported workload
indicator, not independently validated physical power. Relative same-bike
comparison may proceed; absolute VO2 and watt prescription remain gated.
This is a distinct descriptive algorithm, not an extension of the measured
or calibrated power classes in fitness-refinement-v2.

Schema v8 records a prospective equipment configuration epoch. In Profile,
the rider explicitly confirms the ProForm bike and starts a new period
after changing the bike, brake, controller, firmware or configuration.
Only newly started native sessions receive that epoch ID. Changing the
epoch leaves all old workout records intact but removes them from the
current comparison. The owner attestation is not a unique hardware serial
verification; the independent actual-level source is recorded only on the
existing qualified FitnessBike firmware-83, maximum-R22 controller path.
Existing imported/native rides are not retrospectively bound to an epoch.

The existing poll cadence and controller writes are unchanged. Field 18
is stored as ACTUAL_RESISTANCE with CONTROLLER_ACTUAL_LEVEL_READBACK only
when independently polled and current; field 2 remains separate. Both
retain receipt time and poll identity. New bike poll identities include
runtime and telemetry continuity generation. Controller-reported watts
remain CONTROLLER_REPORTED_WATTS.

Same-bike-hr-v1 is a conservative initial policy, not a clinically
validated fitness threshold. It uses only completed current-epoch native
rides owned by the current athlete, with consistent wall/active timing,
no pause, unknown gap or overlapping ride. It scans up to four hours
per ride, excludes the first five minutes, and requires ten seconds of
settling followed by two 60-second windows. Watts and cadence must
originate from the identical poll; requested and independent actual
levels must agree and each be no more than 2.5 s older. Require constant
level 1–15, cadence 69–71 with median 70, a stable controller workload
within 3 W of its integer median, no matched observation gap over 3 s,
one controller continuity generation, and at least 45 paired direct-HR
observations in each minute within 1 s of the bike reading. Require one
strap generation, HR 80–200, final two means within 5 BPM and HR range
at most 20 BPM. No synthetic values or commanded resistance substitute
for missing measurements.

Group qualifying windows at exact matched resistance and median reported
watts; one UTC date gets one median contribution. Select the first
cohort to reach six dates, with deterministic resistance/watt tie breaks,
not the best apparent improvement. Compare medians of the first and last
three dates. Flag a meaningful descriptive change only when their daily
ranges do not overlap and the magnitude is at least max(5 BPM, twice
the larger within-period median absolute deviation). These are
predeclared engineering gates, not a clinical measure or automatic
fitness rating. A null or unchanged result is valid. Display baseline
and recent HR, matched load, evidence counts and dates on Profile.
Rebuild from current committed history on open/refresh, checking epoch
and source-set consistency; deletion removes the contributing evidence.

Historical workload comparison remains a separately labeled reported
result. No old native or imported ride has verified prospective epoch
and independent field-18 evidence. No historical migration/relabeling,
no formal calibration, and no changes to workout execution or
prescription authority. Physical capture cadence and the availability of
qualifying windows must be verified on the actual bike; the policy is
intentionally conservative and may initially yield insufficient evidence.


## HE — Historical evidence utilization

Prioritize existing history before further adaptive control work:
HE.1 Profile dashboard and historical E1/E2 visibility; HE.2 audit
original phone and native eligibility against identical retained inputs;
HE.3 descriptive historical cardiovascular and training progression;
HE.4 shadow athlete recommendations; HE.5 prospective validation and
bounded personalization subject to evidence and control qualification.
NW.8.3 physical capture validation can continue independently.
Absolute power and formal VO2 promotion remain gated.

HE.1 replaces the long Profile report with a compact demographic summary,
explicit Edit/Save/Cancel, fitness and current-equipment progression cards,
historical evidence counts, and collapsed Diagnostics. The automatic
background overview reads explicitly linked imported summaries, not raw
telemetry. It checks original summary identity and supported E1/E2
envelopes, source shadow linkage, response identity and corresponding
phase candidate fields. It counts E1 records, E2 records and records
reporting at least one characterized candidate. Missing, unsupported
or mismatched evidence is not counted as characterized. Individual
imported workout details show the corresponding reported status.

This is a reported-metadata projection, not a port of the full strict
Capacitor E1/E2 parser or scientific requalification. HE.2 will reconcile
actual counts and parser parity on the retained archive. No original
evidence is rewritten. Historical VO2 is separately labeled and not
promoted. The current-equipment ride denominator remains prospective.
Profile editing and saving do not wait for the overview, and deep
historical replay remains opt-in under Diagnostics. No new schema or
workout-control authority. Verify actual counts and visual layout on the
API 22 console after deployment.


## HE.2 — Historical evidence qualification audit

Distinguish original phone-policy replay from native admission. The former
uses each parseable summary's original known owner, independently of
whether that owner is linked to this console. Diagnostics reports the
phone-policy replay numerator/denominator, missing response versus invalid
response first-rejection counts, policy-qualified but unlinked records,
linked policy candidates, raw-reconciled candidates and separate
nonexclusive rejection histograms. Unknown owners and malformed outer
summaries are not included in the known-owner replay denominator. Native
import identity, timing, machine and raw consistency gates are unchanged.

The source audit found the previous candidate counter was downstream of
native linkage and envelope checks, not a direct phone-policy comparison.
The native parser also accepted out-of-range coverage ratios within its
floating-point tolerance, and treated equivalent JSON numeric schema
versions differently from JavaScript. The reader now checks the ratio
range and recognizes numeric schema identity; response phase durations
use the validated numeric integer semantics. Response ownership is
classified separately from structural parsing, in the same order as the
phone qualifier. Shared synthetic cases exercise qualification and
rejection reasons in both languages. This does not establish complete
parity for every possible input, nor resolve the cause of zero candidates
on the actual archive.

After merging, run from a built TITAN checkout:

```powershell
npm run build
py -3 scripts/audit-native-fitness-evidence.py "<private-history-bundle.zip>"
```

The wrapper verifies the bundle and extracts only the workout member to
a private temporary directory, verifies its member hash again, runs the
original phone policy and strict E1/E2 readers, then removes the temporary
file. The audit emits aggregate counts only (no athlete/session IDs or
physiological values). Compare it against Profile → Diagnostics →
Analyze historical evidence. Compare equivalent source sets: deleted
workouts and unknown/unlinked owners may affect totals. E1/E2 reported
counts on the console are not yet full strict-parser parity; the phone
reference counts expose differences rather than treating reported
metadata as validated calibration.

HE.2 is not data-qualified until the actual private archive audit and
current-console comparison are reviewed. No eligibility thresholds are
relaxed, old provenance is not relabelled, and no workout control or
database schema changes are made. HE.3 should use per-metric historical
admission only after these results establish the available evidence.


## HE.2.1 — Claim unassigned historical workouts

Before HE.3, permit the current athlete to explicitly claim the
currently unassigned imported workouts in one confirmed operation.
Schema v9 adds a per-session ownership sidecar and an effective ownership
view. Existing source-athlete links still resolve ownership; an explicit
per-workout claim takes precedence over any subsequently added source
link. The original archive rows, source athlete IDs, quality flags,
hashes, receipts, telemetry, and existing native sessions are unchanged.

Profile displays current local assignment and unassigned counts.
The claim action is hidden when there are no unassigned records. A
transaction checks that the confirmed count still matches, requires no
active workout, and claims only currently unassigned rows. Repeat
claims cannot overwrite existing assignments. Newly imported unassigned
workouts require a separate explicit claim. Deleting a claimed workout
also deletes its sidecar through a foreign-key cascade.

Historical overview and diagnostic readers use effective local ownership,
while the original athlete and response identities remain distinct.
Claimed records without an original athlete ID count as the rider's
history but do not acquire a fabricated response identity, calibration,
or same-bike equipment epoch. The original phone-policy replay denominator
does not change. Individual workout details show local ownership and
original provenance separately. Claims clear previously displayed deep
analysis and refresh the lightweight overview.

Proceed with HE.3 per-metric descriptive historical progression next.
Introduce MP.1 multiple local athlete profiles and MP.2 athlete-specific
history, fitness and preferences before HE.4 shadow recommendations.
The existing single active athlete schema is not yet multi-profile;
MP must preserve these claims and source links when expanding it.
No automatic target or resistance changes.


## HE.3 — Descriptive historical training and cardiovascular progression

The HE.2 audit of the original archive found 0/75 known-owner workouts
qualified by the original phone policy: 31 missing responses, 23
cancelled, 16 low completion, 4 low HR coverage, and 1 low fresh
workload coverage. There were 67 accepted E1 evaluations, 34 accepted
E2 evaluations and no characterized candidates. These are original
archive counts, not the current database counts. Do not weaken the
original Phase D thresholds or substitute these diagnostic evaluations
for actual calibration.

HE.3 adds an opt-in Historical training & cardiovascular trends card
in Profile. The separate background analysis reads currently assigned
imported workouts (including explicitly claimed records), not every
athlete's data. No raw scan on entry or after demographic save. Replay
is read-only, checks the ownership/source set before publishing, and
clears on claim. Closing Profile cancels the task. Existing current
equipment progression and strict phone policy are unchanged. The chart
shows available dated observations rather than interpolating gaps.
The chart retains the latest 52 observed weeks or 120 observed dates;
summary counts and comparisons use all admitted records.

Metric-specific admission:
* Weekly training: group by UTC start week (Monday). Require known,
  ordered wall times under three hours and no invalid-timing,
  long-session or overlap flag. Use positive known active time bounded
  by wall time; otherwise keep positive plausible reported duration
  in a separate series (never infer active time). Early finishes and
  claimed records can contribute without an ordinary response.
* Reported zones: retain finite nonnegative Z1–Z5 totals bounded by
  admitted duration with a 0.05 min rounding tolerance, valid HR
  evidence and no incomplete/unverified-zone flag. No reclassification
  from the current profile and no imputation of missing HR time.
* HR at matched reported load and reported load at matched HR: require
  original owner and session identity, same selected ProForm profile
  and version (legacy selection and frozen selection separate),
  consistent active/wall timing and no recorded pause. Missing pause
  metadata is a distinct cohort. Parse only fresh, unflagged raw bike
  observations with matching per-metric freshness, unique source
  sample IDs, reported watts, observed level and cadence. Pair valid
  raw HR by active second. Exclude first 5 min, require 10 seconds of
  settling then 60 seconds of comparable load: 69–71 RPM with median
  70, constant R1–R15, median watts 30–600 with values within 3 W,
  75% observations and bounded gaps. HR requires 75% coverage in
  each half-minute, bounded gaps, means within 5 BPM, range at most
  20 BPM. No trace substitution or commanded resistance substitution.
* HR drift: separate 10-minute matched-load holds after settling;
  compare second five-minute mean HR to first, with 75% paired HR
  coverage in each minute and bounded gaps. Not a validated threshold
  or aerobic decoupling test.
* Cooldown recovery: reuse the existing recorded/inferred cooldown
  reader; retain daily medians by one/two-minute target, raw versus
  summary trace, recorded versus inferred boundary, and timing
  caution. Do not combine these groups or interpret them as clinical
  recovery scores. Only known active-time rides with eligible timing
  and source evidence can contribute.

For load/HR comparisons use one median per UTC date, select the cohort
with the most distinct dates (deterministic lexical tie-break, never
by apparent improvement). Match exact reported resistance and median
watts for HR comparison or fixed 2 BPM HR bins for reported watt
comparison. At least two dates for a chart; first/last up to three
nonoverlapping daily medians only at four or more dates. All results
are descriptive and historical machine selection is not verified
physical continuity. Do not mix them with the prospective same-bike
epoch or promote to fitness state. No database migration or live
control changes. Actual eligibility counts and responsiveness require
console validation. MP.1 is next, followed by MP.2 before shadow
recommendations.


## MP.1 — Local athlete creation and selection

The console now supports named local athletes with a stable UUID per
athlete and one selected athlete persisted in slot 1. The existing
single athlete retains its exact ID, profile, summaries, source links,
claims and samples, initially displayed as Athlete 1 until renamed.
New athletes have no copied demographics, fitness evidence or history.
The Dashboard shows the selected name and offers a Switch athlete
action; the Profile picker offers selection, creation and rename.
Names are trimmed, 1–40 characters, nonempty, without control characters
and unique case-insensitively; at most 32 athletes. No deletion, remote
accounts, password authentication, or automatic rider identification.

Schema v10 replaces only the athlete_identity table to widen its slot
constraint, copying the existing rows verbatim. A separate display-name
table references the same stable IDs. The SQLiteOpenHelper disables
foreign-key enforcement only during creation or upgrade, verifies
foreign_key_check before commit, and enables enforcement on open.
All dependent tables and original source data remain intact. The
migration must be qualified on the API 22 console before deployment
is regarded as verified.

Selection changes run on the existing service worker, serialized with
workout starts and history imports. Both runtime and durable database
guards reject changes during nonterminal workouts; the controller must
be Idle (when present). Selection transactions require the expected
current identity; new starts carry the athlete displayed on Dashboard
and check the durable owner before creating a session. A terminal
checkpoint remains global for coordinator continuity but its last-ride
display is suppressed when another athlete is selected. Switching
cancels the old Profile analysis and returns to Dashboard. Profile
edits and bulk claims carry the expected selected athlete identity.
History listing/detail/deletion and Profile diagnostic readers scope
assigned records to the selected athlete; unassigned imports remain
visible for explicit local claiming. Imported original-owner and
physiological admission rules are unchanged. Local profiles are a
convenience feature, not an authentication or privacy boundary.

Equipment configuration remains shared; same-bike comparisons and
historical fitness readers already filter by selected athlete.
MP.2 will complete the athlete-scoped workout preference and fitness
lifecycle review, including device-global learning and settings where
applicable, and qualify two-rider switching, new workout capture,
imports, deletion and evidence replay on the console. No workout
prescription or resistance-control changes in MP.1.


## MP.2 — Athlete-scoped preferences and evidence lifecycle

The explicit workout choice is remembered by stable athlete UUID in a
private preference file. Freestyle is the default for new riders; a
removed catalog plan is visibly unavailable and the displayed fallback
is Freestyle. Choosing a workout persists only the selection, never
starts a session or alters a frozen active plan. The service serializes
preference writes with session operations and rejects stale owners.

Native chest-strap selection is stored by athlete UUID. On a real rider
change, reset pending workout evidence, bike readbacks, transient
guidance and recording-policy state. The service switches BLE ownership
on the main thread, cancels old scans/retries, disconnects the previous
GATT connection, invalidates its measurement generation and reconnects
only the selected rider's remembered strap. Runtime HR reads are
withheld unless the strap binding matches the selected athlete.
Pairing remains an explicit operator association, not proof of who is
wearing the sensor. The legacy console-wide strap selection is adopted
only on the first binding if exactly one athlete exists; otherwise the
operator pairs each rider explicitly. Old global preference keys remain
untouched and are not used after the scoping initialization.

The runtime publishes a fresh selection token when the active athlete
changes. Profile and History capture the token and discard delayed
results or close stale screens, including after switching away and back.
Database reads verify the expected owner before and after the operation.
History import and deletion confirmations carry the captured token to
the service worker. Profile saves, claims and equipment resets verify
the expected owner. No long read transaction blocks routine writes.
Existing fitness projections remain descriptive and rebuilt for the
selected athlete; no global physiological state is introduced. The
legacy Cycling Analytics panel remains device-wide because its historic
aggregate samples have no athlete identities; label it as all-rider
equipment usage and do not use it as an individual fitness metric.
Hardware configuration and machine calibration remain shared.

Qualification on the physical console: preserve the original profile,
choose distinct workouts for two named athletes, select their straps
(or explicitly leave one without a strap), switch repeatedly while
Idle, restart and verify the remembered plan and strap; confirm that
history and progression counts stay separate. Record and finish a
short ride as each athlete, inspect its owner and HR source, then check
that an unfinished ride rejects switching. Check that switching to an
athlete with no remembered strap does not record the other athlete's
HR. Verify same-bike equipment reset remains shared. No schema change
or change to live prescription authority. The API 22 Bluetooth and
two-rider capture tests require the actual console; CI source and
pure-policy tests are not a substitute. HE.4 shadow recommendations
are next after these checks.


## HE.4.1 — Active workout recommendations

The operator elected to proceed with practical, active personalization
for the experimental local console rather than requiring a shadow-only
recommendation phase. Dashboard now displays an athlete-specific workout
recommendation, its rationale and seven-day evidence counts. Use recommended
workout selects and remembers the existing catalog plan for that athlete;
Start remains a separate explicit action. The user can ignore it and choose
any other workout. No target or resistance changes are introduced in HE.4.1.

Training-balance-v1 reads up to 28 days of assigned imported cycling history
and completed native summary metadata for the selected athlete, including
claimed imports with usable timing. It excludes invalid/long/overlapping
timing, unknown native gaps, future records and implausible duration.
It removes overlapping admitted intervals across the two sources to avoid
double counting. Recorded active time and plausible legacy reported
duration remain distinguishable. Missing intent is not assumed to be
aerobic or demanding. Cancelled historical rides can contribute recorded
training time. Intent describes the plan, not verified physiological effort.

The initial deterministic engineering policy favors recovery after a
demanding session in the last 48 hours, a long session in the last 24
hours, or insufficient recent history. It favors familiar aerobic work
when recent demanding sessions need balancing. Threshold can be recommended
when at least three recent riding dates, two recorded aerobic sessions
of at least 30 minutes, no demanding session in the last seven days,
and prior recorded demanding-workout experience support it. Long aerobic
volume requires consistent recent aerobic training and prior recorded
long-volume experience. Otherwise choose familiar aerobic base or recovery.
Use the shortest matching available catalog plan, with a recovery fallback
if the preferred intent is absent. These rules are provisional training
heuristics, not medical recovery scores or measured individual thresholds.

The recommendation worker reads bounded metadata only, on a separate
executor and SQLite helper, not the recording worker or UI thread.
Results expire after five minutes and are invalidated on rider changes,
session transitions, successful deletions, completed import attempts,
and Dashboard resume (including ownership changes made in Profile).
The publication is tied to the athlete selection generation and evidence
revision; stale results cannot be applied across a profile switch.
No schema change. CI and actual console display/latency are pending.

Next HE.4.2: use observed individual responses to personalize HR/workload
ranges, with explicit opt-out, existing actuation limits, bounded changes
and a record of what changed. HE.4.3 adapts subsequent prescriptions
from the rider's performance; HE.5 refines the algorithms from actual
riding. Formal absolute VO2 calibration remains distinct from these
provisional recommendations. HE.4.1 does not use a historical VO2 estimate
as a measured capacity or infer new physiological targets from it.


## HE.4.2 — Active response-derived targets

Enable Adaptive personalization by default, with a per-athlete persisted
On/Off control in Profile. The first implementation adjusts the existing
sustained aerobic-base (including aerobic-volume) and threshold work
phases. Freestyle, warm-up, recovery, cooldown and interval/VO2 sessions
retain their existing targets. This is an experimental training heuristic,
not an estimate of a physiological threshold or an absolute watt prescription.

The recommendation worker publishes the training recommendation first,
then computes adaptive previews on the same separate analysis executor.
Look back up to 90 days, inspect at most eight recent native structured
rides and sixteen assigned imported aerobic/threshold rides. Prefer the
latest usable current-equipment native response for the matching intensity,
falling back to a reported imported phase response with original identity,
machine selection and timing checks. No minimum multi-date fitness trend,
formal VO2 estimate or promotion of old measured_watts labels is required.

Native phase observations require direct HR, controller cadence and
reported watts, independent actual and requested level readbacks that
agree, at least three minutes of recorded work, 60% HR/cadence/watt
coverage, 10% level coverage and stable scalar ranges. If the overall
phase varies, use the last qualifying paired two-minute same-bike window
inside that phase. Imported responses use the corresponding stored scalar
statistics and reported observed level with the original response contract
validation; historical source summaries are not revalidated against all
raw samples. Both paths keep power as reported, not calibrated. Native
equipment epochs remain shared and source selection is athlete-specific.

Shift the original HR band toward the observed median/steady HR by at most
5 BPM downward; never raise its ceiling. Choose an initial sustained-work
level of R7, R8 or R9 relative to the existing R8 baseline. R9 requires
current-equipment native evidence and fresh current HR at or below the
frozen target ceiling; historical evidence cannot select R9. Subsequent
adjustments use the existing live guidance engine, cadence, freshness,
rate limits, manual control and R1–R15 automatic resistance bounds.
The initial-level decision is not an absolute watt range.

The exact preview shown before Start is frozen when the athlete starts;
if a previously displayed adapted preview becomes stale, reject Start
rather than silently substitute a different prescription. Standard
workouts remain usable while analysis runs or when no adjustment is
supported. Store the algorithm, evidence session/date/source, observed
HR/level/reported watts, original target, target shift and initial level
in an optional versioned A trailer in the frozen plan payload. Existing
payloads remain readable, but older app builds do not understand the
new personalized payload format. No SQLite schema change. History shows
the original and adapted target and evidence date, and restore retains
the frozen plan. Disabling the setting affects subsequent workouts,
not an already frozen active session.

HE.4.3 will adapt subsequent prescriptions more systematically from
performance; HE.5 will tune these choices from actual rides. The exact
availability of useful responses in private history, console latency,
physical control behavior and multi-rider qualification remain pending
operator testing. No claim of independently qualified watts or clinical
fitness calibration is made.


## HE.4.3 — Performance-driven progression

The next prescription now uses the latest actual native frozen plan,
rather than treating every workout as a fresh catalog bootstrap.
For each supported sustained-work plan, replay its planned and completed
sustain time (excluding warmup and cooldown), frozen HR target, starting
level and the observed response. Use up to sixteen recent current-epoch
native structured sessions and the existing historical response fallback.
The reader retains attempts without an admissible response so a newer
inconclusive ride cannot be skipped to manufacture an increase from
older evidence. If the latest exact-plan attempt has no usable response,
return the standard catalog plan explicitly; do not treat missing HR
as evidence of poor fitness. Historical reports can still bootstrap
HE.4.2 targets when no exact-plan native attempt exists.

The performance policy is deliberately tunable:
* Extend only after two consecutive usable same-plan rides, within 28
  days of one another, each completing at least 95% of its own frozen
  sustain duration with observed HR inside its actual band and a stable
  observed level at least the prescribed starting level. The two
  prescriptions must have the same duration, HR band and starting level,
  and observed levels must match.
* Shorten after a ride ends below 80% of its frozen sustained duration
  with observed HR at least 3 BPM above the actual upper target.
  An early finish alone does not establish fatigue.
* Otherwise hold the previous sustained duration. Change by one step
  (5% of original sustained duration rounded down to whole minutes,
  minimum one minute, maximum five minutes), bounded to 80–110% of
  catalog sustain and at least three minutes. A newly extended duration
  needs its own comparable pair before another extension. Warmup,
  cooldown, cadence guidance and intervals are unchanged.
* Preserve the previous target band and do not raise the starting level
  during duration changes. Ease the starting level by at most one if
  a response exceeds its prior ceiling or the observed level is below
  the prescribed initial level, still within R7–R9. On an unchanged
  standard prescription retain HE.4.2 response-based HR/load bootstrap;
  a partial ride cannot bootstrap an elevated starting level.

Show actual personalized total duration in the picker, recommendation
and preview, and store a v2 frozen receipt with the previous target,
previous and completed sustain times, next duration, decision and
corroborating session ID where relevant. Older v1 receipts and standard
plans remain readable. Old application versions cannot decode v2
personalized payloads. No SQLite migration, new resistance commands,
or absolute power/VO2 promotion. The production bridge continues to
show resistance guidance; automatic resistance actuation remains
restricted to the existing staging-control path. The adaptive toggle
still restores standard prescriptions for subsequent workouts.

HE.5 is actual riding and tuning, including verifying which retained
responses qualify, duration transitions, manual guidance, responsiveness
and rider-specific behavior. The initial thresholds and bounds are
engineering heuristics, not measured physiological limits. No physical
console testing has been performed in this PR.


## HE.5.2 — Practical response admission

A real early-cooldown aerobic ride had nearly complete HR/cadence/power
coverage but no qualifying settled window. Keep the strict same-bike
fitness comparison unchanged. For adaptive prescriptions only, add a
reduction-only fallback from the actual recorded sustained phase of a
recent, owned native current-epoch ride with reconciled, uninterrupted
timing. Require at least 180 seconds, 80% direct HR/controller cadence/
reported power coverage, mean HR 80–200 BPM, mean cadence 45–100 RPM,
mean reported watts 30–600, and mean HR at least 3 BPM above the frozen
upper target. Use actual level readbacks with at least 50% coverage,
or explicitly labeled requested-level readbacks if actual observations
are insufficient; neither is an independent power measurement. Require
supported level range R1–R15. Round the observed mean level down and
cap the next starting level at the lower of that level and one below
the previous starting level (floor R1, ceiling R8). Prefer the fallback
over a steady observation when the reported level is below R7, so a
short steady window does not mask a low-load high-HR overall response.

This observation is specific to the same catalog plan, cannot extend
duration, cannot raise intensity, and keeps the previous HR band.
The existing early-finish duration reduction and 80–110% duration
bounds remain. The existing stable-response policy remains available;
new lower native seeds can be replayed by subsequent attempts. Standard
fallback remains when the latest exact-plan response is inconclusive.
The v3 frozen receipt distinguishes phase averages from steady response
and requested from actual level; v1/v2 remain readable. Older builds
cannot parse v3. No schema change or new hardware-control authority.

Dashboard now shows the latest exact-plan response rejection reason,
rather than the generic unsupported-adjustment message. A synthetic
regression fixture exercises the observed pattern of nearly complete
coverage, variable load, elevated HR and early cooldown; raw private
ride data is not included. Deploy and reselect Aerobic Base to replay
the saved ride without another workout. The exact actual-level samples,
source and resulting prescription remain unverified until that replay.

## HE.6.1 — Resistance scales in native learning

This phase supersedes the equality assumption in same-bike-hr-v1 and
the actual-level preference in HE.5.2. Field 2 is the requested command
scale; field 18 is an independent actual-level observation. They are not
interchangeable. No fixed numerical offset or mechanical calibration is
assumed.

Native steady-phase evidence requires each readback to remain constant
independently, with the existing source, range and coverage requirements.
The requested level is used for the adaptive prescription. Same-bike-hr-v2
also preserves both levels in the settled window and comparison cohort,
along with reported watts, so windows with differing actual levels are
not combined. Freshness, cadence, HR, continuity and timing requirements
are unchanged.

For reduction-only variable-load evidence, the requested readback must
meet the existing 50% coverage requirement. Actual-only evidence cannot
supply a future requested resistance. Previously frozen receipts remain
readable and unchanged, including ACTUAL_LEVEL_PHASE receipts; newly
generated prescriptions reject that legacy evidence kind. Existing v3
requested-level receipts remain compatible.

Controller writes, protocol decoding, equipment-period scope, duration
bounds and evidence age are unchanged. Retained-ride replay is required
to qualify the expected corrected prescription. Physical calibration
and preservation of earlier learning after an inconclusive attempt are
separate work.

## HE.6.2 — Retain the last supported native adjustment

An inconclusive exact-plan attempt no longer resets a previously
supported prescription to the catalog. Select the newest admissible
attempt and reproduce its original decision using only that attempt and
its immediately preceding exact-plan attempt. Newer inconclusive
attempts do not count as evidence, do not bridge the two-success
extension requirement and do not apply the same reduction a second
time. An already-supported extension can be retained; a new extension
still requires two adjacent comparable successful attempts. A later
admissible response supersedes the older decision.

No valid exact-plan response still means the catalog prescription, as
before. Legacy actual-only evidence is not admissible. The native
query no longer limits the 90-day athlete/current-equipment history to
16 structured rides, so a series of short attempts or other plans
cannot evict a usable lesson merely by count. The imported evidence
limit, age window, equipment period and all physiological gates remain
unchanged. No additional persisted state or receipt format is needed:
the original retained evidence is replayed. Retained-snapshot replay
and performance on longer histories remain qualification tasks.

## HE.6.3 — Unified athlete training progression

The Athlete Profile progression analysis now includes completed native
workout summaries owned by the selected athlete alongside assigned
imported workouts. Weekly UTC volume adds recorded active minutes from
both origins and keeps legacy reported-only duration separate. Native
timing permits up to five seconds of clock reconciliation; unknown gaps
do not add wall-clock minutes. The two origins remain distinct records;
no speculative cross-origin deduplication is performed.

Native cooldown observations reuse the existing active-clock recovery
collector and are labeled separately from imported raw/trace recovery.
Native matched-workload series use current-equipment same-bike settled
windows, with requested and actual levels kept separate. Imported
machine cohorts are never merged with native cohorts. Imported reported
zone totals and ten-minute drift remain unchanged; native zones and
drift are not inferred from these summaries. All comparisons remain
descriptive and outside adaptive prescription authority.

The bike Analytics tab, its separate database, telemetry collection and
machine-level presentation are outside this scope. Profile analysis
remains on the existing background worker and manual refresh path;
automatic updates are a later phase. No schema migration is required.

## HE.6.4 — Practical recommendation and adaptive timing admission

Training-balance-v2 includes assigned elliptical cardio in recent volume,
recency, aerobic background and recovery workload. Bike-specific
experience requirements for Threshold and Long Aerobic Volume remain
bike-specific. A demanding session now requires at least ten recorded
active minutes including five minutes spent in threshold or VO2 work
phases. Native phase completion is derived from the frozen plan, active
clock and early cooldown; imported demanding work requires a structurally
valid, owner-matched response reconciled with recorded active time. A
plan title or legacy reported duration alone does not establish demanding
work. This is a training heuristic, not a measured physiological load.

Native recommendation timing uses the existing native training policy,
including clock rounding tolerance. Native and imported adaptive evidence
allow up to five seconds of recorded pause, reconciling wall duration
against active plus paused time within the existing five-second clock
tolerance. Longer pauses and unknown gaps remain excluded. Short work
is reported as insufficient sustained work rather than timing failure.
Strict controlled progression windows, physiological evidence thresholds,
equipment-period scope and imported resistance evidence remain unchanged.
No machine Analytics tab, database schema or hardware control changes.

## HE.6.5 — Everyday athlete progression observations

Add training days and longest recorded active session per UTC week.
Reported-only durations contribute to training days but cannot establish
a longest recorded session. Add selectable observed HR per 10 W band and
reported power per 10 BPM band. Each per-ride band requires at least 60
distinct paired seconds; date means are weighted by paired seconds and
the UI exposes the sample time behind each displayed point. Even one
date is displayed. No fixed cadence or resistance, or minimum number of
dates, is required for these descriptive observations.

Use recorded work phases where available, excluding warmup, recovery
and early cooldown. Otherwise trim the first five and final two minutes
and respect a known or inferred cooldown boundary. Native observations
require direct HR and reported-watts source tags, paired timestamps
within one second, current equipment period and reconciled timing
with at most five seconds of pauses. Imported observations reuse
identity-checked fresh retained loads and raw HR, valid machine metadata
and timing. Do not mix equipment/origin cohorts or infer missing data.
Older native rides without verified source tags contribute to volume
and recovery but not these power bands.

The observations are not controlled fitness tests, calibrated power,
VO2 estimates, or prescription inputs. Existing strict comparisons
and recovery remain available; native drift is not fabricated.
No change to the bike Analytics tab, its storage, collection, or
presentation. No schema change. Automatic analysis and simpler profile
presentation are deferred to HE.6.6.

## HE.6.6 — Athlete-first progression presentation

Opening Athlete Profile automatically refreshes the selected athlete's
training and cardiovascular observations using the existing cancellable
evidence worker. History claims and successful equipment-period changes
also refresh this view; demographic writes do not trigger replay. The
manual refresh remains available. The first useful charts are training
time, consistency, longest session, observed HR/power bands and recovery.
Controlled comparisons, historical VO2, reported zones and detailed
evidence remain available in collapsed Diagnostics. The deep historical
comparison and inventory remain explicitly requested, not part of the
automatic profile load. Charts are rebuilt from retained data on entry
after completed rides; no persistent chart cache or background service
is introduced.

The learning summary uses only the current athlete's published runtime
recommendation and adaptive previews. It requests the existing loader
while the profile is visible, polls its cached publication on the UI
thread, and stops polling on pause/destruction. It does not calculate a
second prescription or infer improvement from insufficient data. New
claims and equipment-period changes invalidate existing recommendation
publications. The user still chooses and starts workouts explicitly.
No changes to the machine Analytics tab or its storage, physiological
policies, or workout controller.

## HE.6.7A — Idle training admission and failed recommendation state

The retained-data qualification reported imported stationary sessions
inflating athlete training totals. Both progression and recommendation
history now share an imported-idle check: cycling records with no valid
HR, complete integral active-clock coverage by distinct fresh
owner-bound measured zero-cadence observations, and no contradictory
positive cadence or power are excluded from derived training totals.
Missing cadence, missing HR alone, sparse or stale telemetry, unknown
original ownership and incomplete evidence do not prove inactivity.
The imported records remain intact and inspectable in History. This
deliberately conservative admission rule requires retained-data replay
to determine whether all fifteen reported sessions satisfy it; absent
telemetry cannot establish the proposed 173-minute correction.

The learning card distinguishes an absent recommendation publication
(loading), failed publication (temporarily unavailable) and successful
publication without a recommendation. No retry loop or cache change.
No machine Analytics, database schema, hardware or prescription change.

## WEB.0 — Shared athlete progression snapshot

The native workout runtime owns one in-memory, athlete-selection-scoped
progression service. Its versioned snapshot contains the existing
HistoricalProgression model, algorithm identifier, calculation time and
process-local revision. The current selection token is internal scope,
not a future HTTP credential or export field. Recommendation and adaptive
prescription publications remain the existing runtime source of truth;
no second learning engine is introduced.

The service loads the detailed Kotlin progression reader once per valid
revision on a dedicated single worker. Concurrent consumers share the
same calculation; reopening a profile reuses the completed snapshot.
A cancelled consumer stops waiting without cancelling work needed by
another consumer. Invalidation cancels obsolete work, clears the cache
and fences publication by revision and selected athlete. Failures are
not cached. Service shutdown cancels pending work. No persistent cache,
periodic analysis, or duplicate raw history storage is introduced.

Invalidate on newly completed workouts, deleted history, imports,
athlete changes, successful history claims and equipment confirmation.
Explicit native Refresh invalidates before requesting a new snapshot.
Demographic changes and dashboard resumes do not invalidate progression.
Native rendering consumes the same typed model, with unchanged charts,
metric policy and existing optional deep diagnostics. HTTP transport,
authorization, serialization, browser rendering, exports and physical
performance qualification are subsequent WEB phases. Machine Analytics
remains outside the progression service.

## WEB.1 — Read-only LAN progression transport

Serve a minimal access/JSON inspection page at /progression and the
versioned calculated snapshot at GET /api/v1/progression on the existing
8765 listener. No second listener, HTTPS certificates, external assets,
or persistent credentials. The console's Athlete Profile provides the
current LAN URL and an explicit opt-in temporary twelve-character code.
Codes are process-memory only, expire after one hour, rotate on request,
can be revoked, and are bound to the active selection scope. They are
sent in a dedicated request header, never URLs or equipment pairing.
Public HTML contains no athlete data; protected responses have no
wildcard CORS, no-store and restrictive browser headers. Reject all
non-GET methods and recheck scope/access after producing responses.
HTTP remains unencrypted and must be limited to the trusted LAN.

The API returns 202 while the shared analysis runs, without waiting
on a request thread. Failures have a short retry cooldown, native
explicit refresh remains available. JSON serializes existing chart
points, sample counts, evidence reasons, algorithm/revision and
published recommendation/adjustment summaries without exposing raw
session identifiers or selection tokens. The browser preview is an
inspection surface, not yet the full WEB.2 chart renderer. No
equipment control, Analytics, schema, version or physiological changes.

## WEB.2 — Direct home-LAN browser dashboard

Supersedes WEB.1's temporary access-code design. The dashboard and
read-only JSON endpoint are available directly on the home network,
without credentials, pairing, enabling access, or TLS. The listener
accepts progression requests from private/link-local/loopback peers
addressed to the socket's local IP and port (localhost for loopback),
rejecting arbitrary Host aliases to reduce DNS-rebinding exposure.
This is not authentication: anyone on the reachable trusted network
can view the currently selected athlete. Keep the port off the public
internet. Existing telemetry/control authorization is unchanged.
No wildcard CORS, caching or cross-origin embedding for progression.

Packaged HTML, CSS and JavaScript render the existing snapshot on a
responsive desktop/mobile layout with weekly time, training days,
longest session, observed HR/power band selection, paired sample
tables, cooldown recovery, current learning and collapsed controlled
comparison/zone/evidence diagnostics. All physiological values come
from the shared Kotlin model; JS only formats and plots data. Refresh
requests the existing snapshot, and the visible page polls every ten
seconds, more frequently while loading. Clear displayed data during
unavailability or recomputation and stop polling while hidden.
No remote athlete switch, workout changes or export yet. Native
progression stays unchanged except for the browser address dialog.
Dedicated native screen and physical parity remain later phases.

## WEB.3 — Progression export and browser loading feedback

Serve GET /api/v1/progression/export.json and /api/v1/progression/export.csv
from the same runtime snapshot and learning publication as the JSON API.
Both preserve current athlete/revision checks and existing local-address,
read-only, no-store and CORS restrictions. Return the existing loading or
failure status if analysis is not ready. JSON is the complete calculated
snapshot (not the raw workout database). CSV is a UTF-8 long-form table
with athlete, schema/revision, calculation time, algorithm, metric,
UTC observation date, context, band, value, unit and paired seconds.
Include weekly totals, observed bands, controlled series, recovery,
reported zones, coverage, exclusions and learning fields. Omit missing
values rather than fabricate zeroes. Quote CSV cells and neutralize
formula-like text; numeric negative observations retain their values.

The browser has CSV/JSON download buttons disabled until data is ready.
Fetch the requested export, check its revision and generation timestamp
against the displayed chart snapshot, and reject changed/unready results
instead of downloading an error body. Learning state is the latest
publication at download time. Root URL serves the same dashboard;
the loading spinner indicates pending computation and stops on errors
or successful rendering. No profile interaction needed. No changes to
Analytics, workout controls or calculation policies.

## Imported training admission correction

The first retained-data export after HE.6.7A still showed about 260
minutes in the week of November 9. The previous stationary-only
filter required a fresh zero-cadence observation for every active
second, so sparse or absent observations could not be excluded.
The export is aggregate evidence, not the original per-session rows.

For imported cycling sessions lacking valid HR, training-description-v4
and training-balance-v3 now require at least one fresh owner-bound
measured positive cadence or measured/calibrated positive power
observation within the session's active bound (wall-clock bound for
legacy reported-duration sessions). A fully observed stationary
session retains its distinct exclusion reason; otherwise absence of
valid movement evidence is classified as unverified, not proven idle.
Unknown owner, missing or unusable telemetry without HR is therefore
not credited as verified training. This deliberately sacrifices
unverifiable older cycling sessions in derived totals. Valid HR,
positive movement without HR, non-bike imports and native rides
retain their existing admission paths. No deletion or mutation of
imported history, adaptive prescription algorithm, Analytics or
schema change. Retained-data replay must verify the actual fifteen
sessions and report any additional excluded sessions.

## AP.1 - Experimental web aerobic performance

AP.0 reported AP0_MORE_DATA_NEEDED, with candidate B preferred over
power/HR ratio and exponentially weighted regression. The pilot is
descriptive only, not a fitness score, clinical measurement or adaptive
input. Only current-equipment completed native rides are displayed;
phone/imported cohorts remain separate in existing diagnostics.

Reference HR 130 BPM, lag 45 s, HR observations in active seconds
300 through 899; power and cadence 45 s earlier. Both observations must
belong to the same admitted work segment. Use fresh direct HR and
same-poll cadence/reported watts, unique source IDs, consistent
continuity generations and receipt-time alignment. Reject pauses,
gaps, overlaps and equipment mismatch. Use nonoverlapping minute bins
with at least 45 paired seconds, at least five usable minutes, HR
span at least 8 BPM, interpolation only, positive ordinary least
squares slope (watts on HR), and report fit R-squared and residual
RMSE. Flag abrupt HR jumps by rejecting the affected minute. These
implementation gates are pilot choices and require replay against
AP.0; the private research scripts are not in the repository.

Reuse existing native progression cursor; collect only the bounded
pilot interval. No additional database scan, schema or native UI
change. Export all observations and rejection counts with algorithm
identity. Show latest ride and daily median dots without trend arrows,
percent gains or a fitness claim. Eight qualifying rides is a
feasibility checkpoint, not a validated baseline or proof of
improvement. Cadence is recorded, not corrected. Move the two
observed-band panels into browser diagnostics. AP.2 dashboard
consolidation remains separate. AP.3/AP.4 require more ordinary rides,
Freestyle evidence and retained-data verification. Analytics and
prescription logic unchanged.

## AP.2 - My Fitness web dashboard

Organize the browser around aerobic performance, endurance, consistency,
recovery and the next workout. Keep the experimental AP.1 algorithm
unchanged. The latest recorded week is dated explicitly; legacy minutes
remain distinct from recorded time. Combine volume and training days in
one consistency panel, and label longest recorded session as a duration
observation, not a fitness test. Show the latest native recovery date
(prefer native evidence, otherwise imported), with separate source and
cooldown contexts and missing one/two-minute values left missing.
Daily medians need not originate from a single ride. Preserve all
recovery series and the two workload-band selectors in diagnostics.
Summarize the suggested workout using only a matching plan's existing
personalized settings; retain all adjustments and explanations in
collapsed details. No new physiological calculation, API shape,
database scan, native UI, prescription, Analytics or schema change.
AP.3 remains an ordinary-ride evidence collection checkpoint.

## WEB.P0 - Progression performance measurement

AP.0 reported a 95-second analysis on the physical Android console.
No stage timings were retained in that report. Before restructuring
history storage or caching, measure the current implementation on
the same bike and retained history. A completed or interrupted
analysis logs one aggregate FITBAUS_PROGRESSION entry: total elapsed
monotonic time, accumulated stage elapsed times and call counts,
and processed imported HR/bike row counts. Imported sample stages
include query, strict JSON decoding, validation and their consumers;
native sample time includes recovery and pairing. The measurements
are stage totals, not pure SQL timings; uninstrumented overhead may
remain. No session identifiers, athlete names, HR, power, or raw
records are logged. Cache hits do not run another analysis.

A mathematically impossible sparse imported settled-workload scan
now exits before iterating windows: both the 70-second and 610-second
criteria need at least 53 workload rows and 46 HR rows in the ride.
This does not change admission thresholds or results. A boundary
fixture verifies the minimum admissible 70-second window.

On the physical console, obtain cold analysis timings on unchanged
retained data after a process restart (normal deployment/restart),
open the web progression page, then read
adb -s 192.168.1.226:5555 logcat -d -s FITBAUS_PROGRESSION:I
(or use the actual console serial). Compare three cold runs and a
cached request; export JSON and compare all derived metrics apart
from snapshot revision/time and independently published learning.
Do not restart during a ride. Determine the largest measured stage
before proposing further optimization. No performance target is
claimed until physical evidence exists. AP.3 continues independently;
no UI, schema, Analytics or prescription change.

## WEB.P1 - Strict JSON hot-path optimization

Physical WEB.P0 timing on 2026-12-31: total 95,745 ms; imported
bike processing 66,634 ms (17,470 rows), imported HR processing
15,583 ms (30,341 rows), imported summary decode 9,836 ms
(89 summaries). Native aerobic regression 66 ms. The three
imported stages account for 96.1% of elapsed time. The measured
telemetry stages combine cursor access, strict decode and validation,
so their individual costs have not yet been established.

Reduce allocation and per-character work in the shared strict JSON
parser: return ordinary unescaped strings from the original text,
allocate a builder only on encountering an escape, and scan JSON
whitespace directly. Keep strict UTF-8, control characters, escapes,
duplicate keys, numeric and nesting limits unchanged. Add fixtures for
plain and escaped text, Unicode, malformed UTF-8 and rejected input.
No trusted-column shortcut or bypass of original-row validation.

Record nested imported_hr_decode/consume and imported_bike_decode/
consume elapsed times and calls. These are subsets of their parent
stage, not additive to total. Parent minus child times approximates
cursor access and remaining overhead; consumers include provenance
and timestamp validation. Retest on the same retained data and
compare exported metrics. No claimed speedup until physical
measurement; no schema, cache, Analytics or physiological changes.

## WEB.P2 - Reuse unchanged imported progression evidence

WEB.P1 reduced one measured cold load from 95,745 to 67,861 ms
(29.1%). Nested decoding was 33,875 ms for bike samples, 10,177 ms
for HR samples, plus 6,044 ms for summaries. Native regression
remained 69 ms. Rather than repeatedly parse immutable archives,
cache only their pre-aggregation contributions (training rides,
observed band points, settled windows, recovery readings and
exclusion counts), then combine with newly analyzed native history.
Do not cache a mixed athlete snapshot, raw telemetry, prescriptions
or equipment-period-dependent native evidence.

Use a single bounded 2 MiB disposable file in the default production
database's app-private cache directory, with AtomicFile replacement
and payload SHA-256. The key includes cache format/policy version,
selected athlete, detail mode and the ordered complete owned imported
inventory (session, original owner, archive digest, row digest, timing,
activity and quality flags). Supported imports retain immutable source
rows; deletion removes the whole session and ownership changes alter
the selected inventory. The existing end-of-read inventory and equipment
checks remain, with an explicit athlete check. Never publish cache
contributions from a failed inventory check. Copy cached lists and maps
before adding native evidence. Cache absence, invalidation, unreadable
or corrupt content, unsupported size, or write failure falls back to
normal analysis. No raw-history changes. Bump cache version whenever
imported contribution semantics change independently of the progression
algorithm version. Nondefault databases do not use this file.

The first load after installation or imported-history change remains
expensive. Subsequent fresh native calculations and process restarts
can reuse the imported contribution while recalculating native data.
Measure cold cache-miss and cache-hit runs separately; compare JSON
exports excluding volatile revision/time and learning. New timing fields
imported_cache_lookup, imported_cache_hit/miss and imported_cache_store
identify reuse; miss time includes its nested imported stages. Verify
new ride, deletion, ownership change, and cold restart. No new database
schema, native UI, Analytics, prescription or physiological metric.

## WEB.4 - Dedicated native progression screen

Physical WEB.P2 cache-hit analysis completed in 3,125 ms, versus
95,745 ms before performance work. Imported lookup took 30 ms and
native aerobic analysis 66 ms. Performance target met; full metric
parity and invalidation checks remain WEB.5 qualification items.
Skip additional speculative optimization.

The native Athlete Profile retains demographic/VO2/avatar editing,
athlete selection, adaptive workout guidance and controls, equipment
confirmation and history claiming. Profile entry now reads only
ownership count and equipment metadata; full historical summaries
and comparison replay are opt-in under the existing diagnostics.
The View progression and Web portal actions are independent of
background ownership/evidence reads. Native progression moves to
a nonexported landscape activity, with loading indicator, explicit
refresh and browser address. Existing training-duration, consistency,
endurance and recovery charts remain available. Observed HR/power
bands and controlled comparisons are collapsed under detailed
statistics. No AP.1 metric promotion on native before AP.4/AP.5.

The dedicated activity polls the existing runtime snapshot service
only when resumed; no independent analysis, database access or
worker. A scope change closes the screen, stale snapshots are cleared,
and identical snapshots are not rerendered. Leaving the activity
stops its polling without cancelling shared analysis used by the web
portal. Browser access continues independently of profile/progression
navigation. No Analytics, database schema, physiological or prescription
changes. WEB.5 must qualify screen navigation, real console layout,
loading/refresh, athlete isolation, web parity and imported cache
invalidation on retained data.

## AP.3R - Recover usable historical work and allow moving starts

The 2027-01-01 retained-data report found a 37.9-minute Freestyle
ride with 11.6 seconds paused, 554 paired seconds in the original
5–15 minute window, but HR 97–114 there and 130 BPM reached near
minutes 30–32. The previous whole-ride five-second observed and
zero-second pilot gates excluded useful evidence.

For native current-equipment descriptive comparisons and the
experimental pilot, accept up to 60,000 ms cumulative pause time.
Keep ownership, completed status, equipment epoch, wall/active
reconciliation, unknown-gap, overlap and date guards. For paused
rides require continuous controller cadence/power receipt evidence;
split on source-generation changes, >5-second sample gaps or >2-second
elapsed-minus-active clock spread; omit the first 60 active seconds
of each run. Lagged pairs must remain in one safe work range.
Sub-two-second interruptions may be indistinguishable from jitter;
this is a conservative evidence heuristic, not exact pause event
reconstruction. Native matched windows must fit entirely in a safe
range including the ten-second settle interval. Do not change adaptive
prescription inputs or imported evidence policy.

Version the experimental reference-HR algorithm to v2, fixed
minutes 5–35, still 130 BPM and 45-second lag. Use all eligible
minutes, no favorable window selection or reference extrapolation.
Longer-window drift and cadence confounding require AP.4 validation;
do not claim fitness changes. Recalculate all completed retained
native rides automatically on a fresh snapshot, with explicit rejection
reasons and unchanged original records. Earlier equipment periods
cannot be retrospectively attested from absent metadata. No recovery
of discarded samples, no Analytics changes. Export the pause and
resume parameters in JSON and CSV. Imported cache semantics unchanged.

Controller Start (including resumed-from-Idle recording) no longer
requires zero RPM/watts; fresh nonnegative motion, Idle, requested
level zero, lockout off, baseline timeout, ownership, single Running
write and independent Running readback remain required. End still
requires stationary readback before Results/Idle. Physically qualify
moving Start in Freestyle and structured workouts at unloaded
comfortable cadence; if rejected or unresolved, do not retry writes
automatically. No new resistance authority.

### AP.3R.1 - Segment-local aerobic continuity

Physical replay after #322 confirmed recovery of 1,795 paired
seconds in six HR and six power bands for the 37.9-minute January 1
Freestyle ride. Aerobic v2 still rejected it because the bike
generation changes on recording pause. The earlier synthetic split
test had not reproduced that change. December 29 qualified at
67.4 W; AP.3 stood at one of eight.

Aerobic v3 checks both source generations within each admitted work
segment, not across independent safe segments. A minute may not
combine samples from different segments; lagged pairs must remain
within one segment. Unexplained changes within an admitted segment
still reject the ride. Retain the reference, scoring interval, pause
threshold, settling time, pairing and regression rules. Regression
tests include elapsed receipt offsets and changed source generations
for both HR and bike readings, an unsplit negative control, and a
generation-only continuity boundary.

The independent replay's hypothetical 91.6 W estimate (R² 0.65,
11.8 W error) is sensitive to the hard effort near minutes 31–32;
without that effort the estimate is about 80 W with R² 0.27.
Neither the larger qualifying count nor the difference from
December 29 proves improved fitness. AP.4 must investigate
sensitivity to brief high efforts and drift before any trend claim.
The measured 6.6-second cached run is a single observation;
do not add further optimization without repeated timings.
