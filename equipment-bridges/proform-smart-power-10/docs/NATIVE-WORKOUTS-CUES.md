# NW.4C.1: Phase cues and aerobic definition review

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

## Candidate cycling-specific definitions (not enabled)

The existing Tuesday/Saturday plans in data.json remain elliptical-only.
The following are proposals for operator review, not a new prescription
or individualized physiological target:

| Candidate ID (proposed) | Name | Warm-up | Main | Cool-down | Total |
| --- | --- | --- | --- | --- | --- |
| bike-aerobic-base-v1 | Aerobic Base (Bike) | 8 min, 110–120 BPM | 45 min, 115–130 BPM | 5 min, <115 BPM | 58 min |
| bike-aerobic-volume-v1 | Long Aerobic Volume (Bike) | 10 min, 110–120 BPM | 75 min, 115–130 BPM | 5 min, <115 BPM | 90 min |

The durations intentionally start below the existing elliptical minimum
main sets (60 and 90 minutes). The BPM strings are proposed reuse of the
historical fixed legacy bands, not measured or personalized cycling zones.
A bike-specific plan should have a stable explicit ID, a separate reviewed
extension source, a versioned source digest and parity fixtures. It should
not be implemented by broadening elliptical activity eligibility or
changing the Trainer schedule. No candidate is present in the runtime
catalog; NW.4C.2 depends on review and approval of exact durations and
target semantics. If these bands are not appropriate, use Freestyle or
the existing Recovery plan until personalized targets are qualified.

## Verification

Six pure tests cover subsection boundaries, repeated interval identities,
early cooldown, cue expiry, pause and restart baseline, storage error,
session replacement, Freestyle and late ticks. Existing source-wiring
tests cover the new presentation. No new dependency, version, database
or catalog changes. Both CI and actual console layout/timing qualification
remain required; no physical or scientific qualification claimed.
