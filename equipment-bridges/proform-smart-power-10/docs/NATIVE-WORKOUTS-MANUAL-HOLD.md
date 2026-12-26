# NW.5C.0: Native manual resistance retention

**Current policy: single-write latch qualification (NW.5C.0-L).**
The original policy and earlier corrections are retained below as history.
The last section supersedes their debounce and zero-recovery rules.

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

## NW.5C.0-L: Single-write latch qualification

The operator reports that manually selected resistance resets after
roughly 30 seconds, but resistance set by the Capacitor cardio controller
persists. Review of the structured Trainer command path establishes that
accepted targets are normally deduplicated; structured reconciliation
also exists on recovery and recommendation changes. It does not prove
an internal firmware watchdog or require continuous periodic writes.
The hypothesis is that a single field-2 command for the existing
rider-selected level makes that level persistent.

After explicit arm, two distinct current nonzero field-2 observations
spanning at least 500 ms (formerly two seconds) qualify a latch. No
write unless the fresh observed level is exactly the requested level;
the USB worker independently enforces that equality and 1–15 bounds.
The minimum three-second spacing between different latch commands,
one-in-flight transport, final authorization/decision age check, active
cadence, storage/session checks, and confirmed readback remain.
Successful Done alone does not establish physical persistence.
Readback at or after the three-second deadline is not accepted.

A short numeric low-cadence interruption before the first write only
discards candidate evidence and waits, without write authority, for
fresh positive cadence AND current resistance within one second. A
new nonzero candidate must satisfy the entire new debounce; a zero
reading never restores the old candidate. Missing/invalid telemetry,
USB loss, stale gaps, timeout, release or any cadence interruption
after a write disarms. This is a bounded pre-write waiting period,
not automatic resumption of a previously latched load.

For this qualification iteration the old automatic zero-restoration
fallback is intentionally removed from the native path. If a confirmed
level resets to zero, suspend and report the failure, never command
the previous level. No periodic keepalive, no HR-driven command, no
security or idle-lockout write. The existing phone/HTTP path and
Capacitor implementation are unchanged. The earlier fallback remains
in git history and may be reconsidered only after physical evidence.
This deliberate scope makes a successful persistence result attributable
to the initial latch, rather than a hidden restoration.

Physical acceptance: with no concurrent phone client, enable hold
during a running Freestyle or structured manual ride, pedal at a
comfortable cadence, select R4 or R5, and confirm a single LATCH
decision, accepted write, matching field-2 readback and sustained
physical resistance for at least 60 seconds. Repeat after a new
rider-selected level, including a decrease to 1 if comfortable.
Inspect field 18 independently where fresh. Count field-2 writes and
verify no repeat command for an unchanged level. If zero returns,
capture the existing raw trace for five seconds after suspension;
do not force recovery. A short pre-write cadence interruption is
qualified only if new observations actually recover; no inferred RPM.
Record FAIL or PARTIAL if the required physical evidence is missing.
No physical qualification or firmware conclusion is implied by CI.

## NW.5C.0-M.1: Observe the brainboard lifecycle (read only)

The December 25 trace shows a confirmed field-2 R5, 64 RPM and 70 W,
followed by a controller response reporting 0 RPM, 0 W and field-2 zero
(cycle 1021 at 22:45:23). Within 108 ms the next decoded cadence was 17,
then recovered gradually; field 2 remained zero. Fresh field 18 later
fell from 8 to 7 to 4. The operator reports continuous pedaling. A single
latch therefore did not establish persistence in this run; the original
latch timestamp and complete command count are not in the supplied log.

References (behavioral reference, not evidence for this specific board):
- Hyperborea MIT, commit 8351333db64ea503f1121c7fc8ec55384a2cd891,
  hardware/fitpro/src/main/java/com/nettarion/hyperborea/hardware/fitpro/v1/V1Session.kt
  and V1Message.kt: bike initialization and confirmed mode transitions;
  pause timeout 35, start requested 96, require start requested 108.
- STRIDE Apache-2.0, protocol/FITPRO_PROTOCOL.md: field 34 idle timeout,
  field 12 workout mode and field 95 idle lockout; isolated field reads.
- Historical FitBaus F2.3 physical acceptance: IDLE and lockout=true
  following the legacy bridge. Native production AuthOnly omits lockout
  writes. These facts do not prove an idle watchdog or a required mode.

On the confirmed FitnessBike primary with firmware 83, during a running
local workout (including hold OFF), or the existing armed trace/tail,
the same USB worker makes at most one extra isolated read every two
normal cycles, alternating mode 12 with configuration fields 95, 34,
35, 96 and 108. Normal cadence/resistance polling is not replaced.
There are no new state writes, mode commands, security permissions or
HTTP endpoints. Existing resistance and authentication authority remains
unchanged. Field widths are references, not verified device capabilities.
A refused, missing or invalid field is excluded for that USB session;
a security response disables the diagnostic without requesting unlock.
An ambiguous diagnostic exchange disables diagnostics for the session
object and takes the existing USB reconnect path for transport hygiene.
Normal initialization may authenticate on the new USB session. No
retries of an uncertain diagnostic. Reads can add USB latency; actual
cadence and capture quality require hardware qualification. No assumed
values, no cached diagnostic state, and no changes to cadence safeguards.

Capture a baseline test with hold OFF, continuously pedal at a comfortable
load, change resistance with keys, and capture from workout start through
the reset and at least five seconds afterward while still pedaling.
Then repeat with hold ON as a separate comparison, not concurrently
with a phone. Use the existing filtered logcat, retaining the entire
capture rather than its last few lines. Equipment-state entries record
cycle, field, decoded result and raw response; ordinary telemetry entries
record the same cycle and separately sampled field 2/18. The isolated
requests are sequential, not simultaneous. An unobserved mode transition
between samples cannot be ruled out. Record idle/pause timeout values
as reported, not assumed, and inspect state before/during/after the reset.
Do not advance to state writes until M.1 evidence is reviewed.

## NW.5C.0-M.2A

See [M.2A controlled comparison](NATIVE-WORKOUTS-M2A.md). Production remains AuthOnly. This comparison is staging-only and does not change resistance hold, timeout settings or workout mode.
