# NW.4A: Native structured workout catalog

This slice establishes the shared catalog and pure native phase projection.
No structured Start action, session schema change, resistance control, phase
cues, or changes to existing Trainer behavior are introduced. NW.4B will
freeze and persist the chosen plan and execution state at Start, integrate
manual phase progression and recovery, and handle early cooldown. NW.4C
addresses reviewed cycling-specific aerobic definitions and cues. No silent
conversion of elliptical routines.

Canonical sources: root data.json and the native-only native-workout-aerobic.json projection introduced in NW.4C.2. Build with npm run build, then generate
with npm run generate:native-workout-catalog. The generator calls the actual
Trainer template parser, transformWorkoutData and resolveWorkoutPrescription
with explicit per-day/variant selection and fixed resolution instant. The
checked-in generated TSV is not an independently editable workout definition.
It records schema 1, legacy-hr-target-resolver version 1 and SHA-256 of the two UTF-8 sources with CRLF normalized to LF and a single LF separator. The reference test requires exact
regeneration, and the native Gradle processResources task rejects a stale
source digest even in an offline native build. Source digest alone does not
prove resolver parity: both CI jobs are required. The generated resource is
bundled in workout-core; no Android JSON dependency or JS runtime needed.

Original five plans: Monday VO2 Intervals (37 min), Thursday Threshold (35 min),
Friday:A 4x4 (42 min), Friday:B 8x2 (39 min), Sunday Recovery (36 min).
Both Friday variants retain distinct IDs and all existing interval phase IDs.
NW.4C.2 adds Aerobic Base (73 min) and Long Aerobic Volume (105 min), with
explicit native-only versioned IDs and no Trainer schedule changes.
The original parent warmup target and timed subsection targets are retained.
During a subsection the native phase lookup exposes its target/detail with
the original overall warmup countdown. Boundaries are half-open; terminal
time returns no active phase. Legacy numeric targets are unverified fixed
prescriptions, not personalized thresholds. Native parser rejects unknown
catalog versions, invalid target bounds, duplicate plan/interval IDs,
noncontiguous coverage, unsupported phase kinds and excessive sizes.
No new runtime dependencies.

The reference tests compare all generated rows to the real TS functions,
including metadata, intensity, target strings and bounds, timed phase IDs,
repetitions and subsections. Kotlin tests cover all seconds and subsecond
end boundaries and representative targets, identity, durations and malformed
input. Both test files are included in existing CI. Also explicitly add the
NW.2 TS packet parity test to npm test (the previous explicit list omitted
it). This does not modify the original TS parser or weaken any test.

This is an architecture/algorithm integration slice only. The existing
Freestyle application remains unchanged. No actual console testing, no
structured history or automatic resistance, and no scientific/physical
qualification claimed. Version unchanged.
