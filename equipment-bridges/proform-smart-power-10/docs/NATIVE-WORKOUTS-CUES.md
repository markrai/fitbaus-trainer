# NW.4C: Phase cues and bike-only aerobic routines

The Dashboard now shows the next phase or warm-up subsection, its inherited
HR target, the countdown to that transition and overall workout progress.
The existing current-phase countdown is preserved (the whole warm-up for
its subsections, the interval itself for intervals). Interval identity is
shown alongside the detail. A service-owned pure cue tracker detects a
change in phase identity from live active time. A four-second visual Now
highlight appears only for the matching current phase. The initial or
restored phase is a baseline, not a new transition; pause, interruption,
storage failure, replacement and completion clear the baseline. A late tick
shows only the current phase, never replays missed cues. The Dashboard
does not emit sound, request audio focus, vibrate or modify media playback.
Audio/TTS and entertainment HUD cues require their own qualification;
they are not introduced here. No automatic resistance.

## Approved native aerobic routines

Operator direction: the native console is bike-only. Do not expose an
elliptical machine or equipment selector. Retain the source workout
durations and historical target strings, with no changes to the
Capacitor application's weekly schedule or equipment eligibility.

| Native ID | Name | Warm-up | Main | Cool-down | Total |
| --- | --- | --- | --- | --- | --- |
| Tuesday:bike-aerobic-base-v1 | Aerobic Base | 8 min, 110–120 BPM | 60 min, 115–130 BPM | 5 min, <115 BPM | 73 min |
| Saturday:bike-aerobic-volume-v1 | Long Aerobic Volume | 10 min, 110–120 BPM | 90 min, 115–130 BPM | 5 min, <115 BPM | 105 min |

These are fixed legacy bands, not personalized cycling zones. A small
native-only projection file names the two approved adaptations; phase
definitions are still read from root data.json and resolved through the
actual Trainer code. The combined source digest includes that file.
Existing five routine IDs and frozen-plan decoding stay compatible.
Early cooldown permits shorter rides. No other elliptical or strength
routine is implicitly admitted.

## Verification

Six pure tests cover subsection boundaries, repeated interval identities,
early cooldown, cue expiry, pause and restart baseline, storage error,
session replacement, Freestyle and late ticks. Existing source-wiring
tests cover the new presentation. Catalog tests also cover the two native-only projections, full durations,
phase boundaries and source eligibility. No new dependency, version or
database changes. Both CI and actual console layout/timing qualification
remain required; no physical or scientific qualification claimed.
