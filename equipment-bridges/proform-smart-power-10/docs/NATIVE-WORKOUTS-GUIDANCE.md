# NW.5A: Pure baseline resistance guidance

NW.4C merged with both CI jobs passing. This slice ports only the
unpersonalized baseline of src/machines/proformSmartPower10.ts and
src/machines/hrQuality.ts, profile version 1, reference commit
8d86267f5deb80f0e78c334913fd071e77fc61ef. It has no Android or USB
dependencies, no live runtime wiring and no actuator. Existing Freestyle
and structured workout behavior remains manual.

The pure function returns a recommendation, not an applied resistance.
State is the reference adapter's hypothetical recommendation state,
not observed bike telemetry. Warmup progresses 3/5/6 at 60/65/70 RPM;
recovery and cooldown start at 2 and 63 RPM; recovery can reduce to 1
after 30 seconds with qualified high HR. Short work <=75 seconds starts
at 11, holds within the repetition and adjusts the next repetition at
duration-1 or via completed-short fallback. Medium work <=150 starts
at 10 and permits one evaluation after 60 seconds. Longer work starts
at 8, evaluates after 90 seconds (60 for VO2 priority <=240 seconds),
then waits 60 seconds after a qualified decision, including hold.
The standard 3 BPM margin, 5 BPM increase deficit from resistance 13,
and 1–15 automatic bounds are preserved. HR median requires five
distinct elapsed timestamps over at least four seconds, last valid
value per timestamp, even median average. Estimated watts at 70 RPM
are the existing reference table, never measured or calibrated power.
No learned starting load, dynamic timing, fixed VO2 protocol hold,
personalization, full audit observation schema or scientific model
promotion. Reference reason text is informational, not a safety claim.

The shared TSV contains 53 hand-authored deterministic replay steps with
expected resistance/cadence/estimated watts/action, next-work state,
timing, evaluation and prior evaluation classification. Both the real
TypeScript reference adapter and Kotlin port consume the same fixture in
existing CI. Includes short fallback, no HR, duplicate times, medium
limit, long cooldown, VO2 priority, high resistance guard/cap and
recovery. Kotlin also checks the classification floor and bounds.
These are baseline decision tests, not an exhaustive proof of every
reference input or evidence of physical control.

NW.5B must establish a separate native admission policy: fresh direct
strap readings with unique source IDs, correct phase-relative window,
actual observed resistance/cadence, no assumed delivery of recommendations,
no stale or replayed evidence across pause/interruption/phase change,
no guidance if control readiness or evidence is uncertain. A shadow
trace may preserve hypothetical TS state for replay; never label it as
actual bike behavior. Qualify advisory decisions physically before
NW.5C explicit control activation. Do not issue resistance commands
from this module. No new dependencies, DB or version changes.
