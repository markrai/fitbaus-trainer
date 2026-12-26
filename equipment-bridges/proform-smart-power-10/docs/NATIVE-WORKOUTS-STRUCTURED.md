# NW.4B: Structured native workout execution

The Dashboard's existing workout region now allows selection of Freestyle
or any of the five explicitly bike-eligible routines from NW.4A. Selection
does not start the workout. Start freezes the selected complete catalog
entry (including source SHA-256, version, original phase identities,
durations, target strings and bounds) in the session row before success.
No need for the phone or a network connection. If the bundled catalog
cannot load, Freestyle and existing frozen sessions remain usable; the
structured selector is unavailable.

The workout core owns the monotonic phase clock and effective end.
The Dashboard displays selected name, active time, phase/detail,
remaining phase time and fixed legacy HR target; warm-up countdown
continues to refer to the whole warm-up, with its target updated at
subsection boundaries. These targets are not individualized physiological
recommendations. Resistance remains manual; there is no native actuation
or HR-responsive guidance in this change.

Early cooldown is available from warm-up or the main set, including a
paused session. As in Trainer, an explicit early cooldown resumes a paused
session. The native engine preserves the exact monotonic millisecond
transition rather than truncating to whole seconds. An existing cooldown
is not restarted. The original plan remains immutable; the effective
cooldown start is a separate persisted value. Natural or early-cooldown
completion caps active duration at its effective endpoint, even if a
worker runs late. The wall end timestamp is the observed finalization
time, not an invented reconstructed instant. The service-owned sampling
tick checks completion every 500 ms, while normal five-second checkpoint
and lifecycle writes remain in effect. Paused/interrupted sessions do
not auto-resume or auto-complete. A manual Finish remains distinct
from a completed prescribed plan. No audio or haptic cues yet.

SQLite v3 adds two nullable columns to workout_session, frozen_plan and
early_cooldown_ms. Upgrades from v1 also create the existing evidence
tables; v2 upgrades retain all evidence. Summary schema v2 can read
historical v1 Freestyle rows and joins the immutable terminal session
for plan identity. No destructive migration. Frozen plan decode fails
closed on unsupported schemas. Existing checkpoint/evidence transactions
and summary uniqueness are preserved. History labels the actual routine
and distinguishes planned completion, completed early cooldown and early
finish. Current statistics remain descriptive whole-session statistics;
per-phase aggregation, full reference scientific response and fitness
promotion are not implemented. Raw active-second observations and frozen
phase boundaries permit a later phase-specific projection. Fractional
seconds at an early cooldown boundary need an explicit allocation rule
before such a projection is qualified.

Tests cover all five frozen plan round trips, late completion, paused
and scheduled cooldown, interrupted recovery, save retry, storage failure,
stale session identity and Freestyle non-regression. Existing UI/source
and catalog reference tests continue to run. These are not a substitute
for real Android SQLite and UI qualification. Physically qualify migration,
plan selection, manual resistance, phase timing, HR target display,
pause/resume, early cooldown, recovery, completion and history on the
actual API 22 console before release. NR.6 remains independent.

NW.4C addresses reviewed bike-specific aerobic definitions and phase
cues. NW.5 remains the separate advisory/automatic-resistance phase.
No version or dependency change.
