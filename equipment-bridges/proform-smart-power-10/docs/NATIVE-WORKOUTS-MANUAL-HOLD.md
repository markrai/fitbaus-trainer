# NW.5C.0: Native manual resistance retention

The operator reports that hardware-key changes revert to zero after a few
seconds, whereas application-originated writes persist. Level 1 feels like
zero on this bike, but field-2 zero and one remain distinct. The reset's
firmware origin is suspected, not independently proven. The native
advisory engine has no write authority. The earlier Capacitor hold logic
is the behavioral reference, not proof of physical behavior.

This slice adds an explicit per-ride Dashboard Enable resistance hold
action for Freestyle and structured manual sessions. It starts OFF.
The rider may enable hold before pedaling. The WAITING state is visibly
armed but cannot write. Once a fresh current bike resistance reading and
active cadence are available, the first observed nonzero level becomes
a candidate, under the rider's explicit opt-in to hold the current or
newly selected level. Zero is only a baseline. A level 1–15 observed on
distinct field-2 polls for at least two seconds may be latched by writing
that same level through the existing field-2 path. A successful Done is not
observed confirmation; require a later field-2 poll matching the level.
Only a confirmed target may be restored after two distinct zero polls.
Zero is never a requested level. An intervening nonzero change clears
the old target immediately; if the candidate disappears before latch,
do not restore the old target or guess the missing rider intent.

Safety differences from the TypeScript reference: minimum cadence 5 RPM,
2.5-second poll/field-2 gap cutoff, at least 3 seconds between latch
writes, at least 5 seconds between any write and zero restoration,
maximum three zero restorations per explicit arm (no rolling reset).
Uncertain/rejected/unconfirmed writes disarm immediately; a matching
field-2 poll within three seconds is required. Stop pedaling, USB/read
continuity loss, out-of-range load, pause, finish, discard, early cooldown,
storage failure, service close, external HTTP resistance request or
leaving Dashboard releases/suspends hold. No automatic re-arm, no saved
target, no resume restore, no HR guidance writes. Release before
intentionally unloading to zero. Rider intent cannot be proven from
telemetry alone. Resistance above 15 remains manual and is not retained.

The pure controller is synchronized; actual polling/actuation stays on
the existing USB worker. The local write reserves the existing single
pending resistance slot, rechecks ride/authority and a one-second
decision age after USB spacing immediately before transport exchange.
An already-started transfer cannot be recalled. Phone requests invalidate
local retention and use the existing HTTP path; no additional HTTP
endpoint, no cross-device ownership feature, no parallel USB writer.
Logs distinguish manual latch and zero restore acceptance. No HR or
advisory result is an input to manual hold. No version/dependency/DB change.

Physical gate: verify with operator present, low comfortable resistance,
manual release accessible, no concurrent phone client. First confirm
hold OFF produces no new native resistance writes. Enable while pedaling,
change level, observe latch and confirmation, then investigate whether
the reset recurs and whether the bounded restoration works. Verify
physical decrease to one, release before intentional zero, no restore on
stop, pause, completion, navigation, disconnect, external command,
uncertain response or exhausted budget. Preserve actual field-2 and
command evidence. If the candidate resets before two seconds, report
partial; do not shorten the debounce blindly. If no spontaneous zero
occurs, mark restoration unqualified; do not force a zero reset or
fabricate evidence. No HR-driven automatic actuation until NW.5Q and
manual retention qualification pass and operator explicitly approves.

## NW.5C.0 activation correction

The operator reported that the original Enable confirmation did not
leave the button armed and hardware changes still reverted. Code review
identified that the original controller immediately suspended on its
first below-5-RPM poll, and the existing default field-2 schedule
samples only once per eight cycles. Exact device-side cause is not yet
confirmed. Enable now admits the running session, waits visibly for
fresh bike/control evidence and pedaling, and only enters learning
after a fresh field-2 baseline. While waiting, no write or target exists.
The subsequent first-nonzero fix below also seeds a candidate from a
nonzero first reading.
Loss of continuity still invalidates the arm, and stopping after learning
starts still suspends. No automatic re-arm. The button explicitly shows
waiting/armed or suspended, the confirmation reports success/rejection,
and FitBausWorkouts logs state transitions, reasons and decision origin.

While explicitly armed, field 2 is read on cycles 1, 3 and 5 in each
eight-cycle rotation instead of only 3. ActualResistance remains on
cycle 7, watts/cadence on every cycle; the USB spacing and serialization
are unchanged. Unarmed schedule is unchanged. The 2-second latch
debounce and all write limits remain unchanged pending physical evidence.
Test the new arm first at rest, then start pedaling, wait for the learning
prompt, and select a comfortable resistance. If it suspends or resets
before latching, capture FitBausWorkouts and FITBAUS_NATIVE_BRIDGE logs;
do not infer success from a write acknowledgement or shorten safety
bounds without evidence.

## NW.5C.0 initial selection correction

Operator logs from the deployed activation correction show the first
pedaling field-2 readings as R5 at 46 RPM and R4 at 37 RPM, with
candidate=null and target=null in both attempts. The old initial
baseline policy silently ignored those levels. Neither attempt logged a
latch decision or local resistance write. Both later suspended on a
reported zero cadence. The logs did not include every field-2 sample,
so exact reset timing and whether cadence zero reflected a physical
stop remain unverified.

The first valid nonzero observation after explicit arm is now a candidate,
not a target. Confirm the same value on distinct current field-2 polls
for the original two-second debounce before writing exactly that value.
If it returns to zero before the latch, clear the candidate and show why;
do not restore a value that was never confirmed. All stop/release,
continuity, authorization, one-in-flight, retry and restoration guards
remain unchanged. The consent dialog explicitly describes current-level
latching. Log each field-2 poll only while armed (timestamp, cadence,
observed level, candidate, target, status, decision) so reset timing can
be reconstructed even when controller state does not change. Logcat
retention is finite; capture a short live test rather than relying on
historical logs. No HR commands, polling-rate changes or debounce changes.

## Cadence clarification and read-only trace

The operator subsequently confirmed that they were still pedaling when
resistance returned to zero. Both supplied logs show a numeric RPM=0
observation on a cycle that did not poll field 2. RPM and watts are
decoded from fields 3 and 5, with explicit sentinel handling, and
resistance field 2 is read separately. The zero is not a substitution
for missing RPM or zero resistance. The device-side reason remains unknown.

While hold is armed and for five seconds following its last armed cycle,
log existing telemetry read response bytes with requested field IDs and
cycle number, plus decoded cadence, watts and resistance observations.
This adds no USB requests, does not modify polling cadence or write
authorization, and does not log authentication frames. The suspension
reason reports the observed cadence instead of asserting a physical stop.
A protocol test distinguishes numeric zero cadence, sentinel cadence and
zero watts.

Retest at comfortable continuous cadence using the same filtered logcat.
Capture from before enabling to at least five seconds after any reset or
suspension. Check raw field 5 for zero and recovery, field 2 and field 18
timing, and watts. Field 18 is fresh only when polled and current. Do not
substitute last-known RPM, infer active pedaling from watts alone, or
automatically restore load after reported zero cadence. If the trace
establishes short dropouts, evaluate a separate no-write suspension
policy. The stopped-pedaling guard is unchanged.
