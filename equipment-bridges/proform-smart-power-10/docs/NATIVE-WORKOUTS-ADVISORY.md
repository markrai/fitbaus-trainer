# NW.5B: Live advisory-only resistance guidance

NW.5A is merged with both CI jobs passing. This slice connects its pure
baseline engine to the existing serialized workout service and Dashboard.
No equipment write method is called. Resistance stays manual. The display
labels the reference resistance and cadence separately from observed
field-2 resistance; the reference is not an applied command. No phone HR
fallback, learning, automatic actuation, new database or version change.

Only a ready running structured session, fresh native strap HR, current
streaming bike readiness, supported resistance range (1–15), and fresh
observed resistance and pedaling cadence (5–250 RPM) are admitted.
The existing USB poll provides monotonic receipt timestamps; the
snapshot supplies current/readiness flags. Samples must be no more than
2.5 seconds old. HR evidence is distinct by source ID and active second,
scoped to the current phase/subsection, bounded to 32 observations and
15 active seconds. Five distinct observations spanning four seconds
are required. Loss of readiness, pause, interruption, storage failure,
source generation change, bike continuity change or >2.5-second worker
or observation receipt gap resets shadow continuity. The UI rechecks
the current bike/strap generation, observed resistance and freshness
before showing a published advisory snapshot. A fresh matching load must be observed for
the full initial evaluation wait (short work duration minus one second,
medium 60, long 90 or VO2 priority 60, recovery 30). This is intentionally
more conservative than the hypothetical reference adapter. A matching
load and window do not establish causal physiological response or prove
continuous physical load; field-2 observation cadence is finite.

If the rider does not follow a reference target, the hypothetical
recommendation is displayed separately and HR adaptation is withheld.
After an adapted recommendation diverges from observed load, the matching
window is reset. The next qualifying adaptation waits for the new
observed load. Short-work boundary fallback is not live-wired in this
slice: do not synthesize a final interval response from late or missing
samples. The pure NW.5A fallback remains reference-tested.
Cadence is a readiness gate, not a calibrated watts estimate. No
inference from requested or acknowledged resistance. No saved guidance
trace or history promotion yet.

The Dashboard hides advisory output while paused, interrupted or completed,
and rejects expired or wrong-phase snapshots. FitBausWorkouts logcat
reports state/load transitions and qualified classifications, without
strap identifiers or raw HR samples. It is a local diagnostic, not a
durable audit record. No extra worker or polling thread.

Qualification before NW.5C: on actual API22 console, select a native strap,
start a manual structured routine, verify baseline target vs field-2
observations, keep a matching resistance through the initial wait, check
low/target/high response against reference replay; intentionally diverge,
stop pedaling, disconnect strap and USB, pause/resume, enter cooldown,
and verify no stale or out-of-phase recommendations. Confirm no new USB
resistance writes attributable to the advisory engine; confirm existing
manual/phone paths unchanged. Capture timestamped logcat and observations
for trace review. CI alone cannot qualify physical timing or command
safety. NW.5C remains a separate explicit activation gate.

Seven pure tests and a UI/source wiring check cover matching/divergent
load, stale/duplicate HR, readiness, interruption, source continuity and
early cooldown. Existing reference tests remain unchanged.
