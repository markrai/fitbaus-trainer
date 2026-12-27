# NW.5C.2A — Offline local resistance execution contract

Baseline: main `14d84045b490e0127d307b38a64fb725e4fd0c75`, merged PR #256.
Scope: isolated offline fixture implementation; no physical or production
qualification. See [NW.5C.1](../docs/NATIVE-WORKOUTS-ARCHITECTURE.md).

## Boundary

`LocalWorkoutActuation` in bridge-app is a dependency-free host-side
authority model apart from existing protocol and authorization values.
Its default, production and real staging environments are disabled.
Only an explicit OFFLINE_FIXTURE environment can arm. It has no service,
runtime, HTTP, Android USB gateway, UI, build flag or persistent settings
caller. The fixture transport accepts an encoded candidate and a single-use
authorization callback. It must call that callback at its final dispatch
boundary and must not send after rejection. No implementation of that
transport is installed in the app. Existing M2F code and transmit gates are
unchanged; this offline callback is not itself the physical USB gate.

The existing protocol encoder supplies an exact candidate frame for
fitness-bike field 2, using the qualified controller configuration
(firmware 83, board max 22). This tests the candidate's identity and
single-use authority; it does not prove the controller accepts the
operation inside Running or that it changes physical resistance.

## Deliberately conservative first slice

- Explicit arm binds the structured durable session, phase identity,
  USB and ownership generations, strap generation and fresh current
  evidence. Only an owned, authenticated Running controller with no
  competing permit or transition can qualify. Freestyle, Idle, Pause,
  stale/unavailable evidence, out-of-range observations and unexpected
  load changes are rejected. Generations and observation IDs are
  supplied by the fixture, not a new production source of authority.
- One queued/in-flight request per explicit arm. A decision is at most
  1 second old at dispatch and its underlying observations at most
  2.5 seconds old. The fixture rechecks scope, identity, current load,
  data freshness and exact candidate bytes at the final permit boundary.
  Arm evidence also expires after 2.5 seconds. No persisted target,
  automatic re-arm, retries, zero restoration or periodic reassertion.
- Automatic targets are 1–15. For an explicitly armed fresh zero
  baseline, allow only a BASELINE request of 1–3 in this fixture;
  reject HR_ADJUSTMENT even if the caller claims qualified HR.
  For a nonzero HR adjustment, require the separately supplied response
  qualification flag as well as fresh direct HR. That flag is a
  contract input, not a new physiological algorithm or proof of actual
  NW.5B response. Existing advisory/phase algorithms remain unchanged.
- Transport acceptance is distinct from a newer independent requested
  level readback (field 2). An unchanged baseline waits only within
  the 3-second fixture confirmation window; a different unexpected load
  or missing authority cancels. Actual resistance (field 18) is retained
  separately when fresh and post-dispatch, never used to confirm field 2
  or assert physical load. No inference of physical key intent.
- Release before dispatch revokes the ticket. Release after the permit
  has been consumed cannot retract the exchange; further requests are
  blocked while the exchange is outstanding. Re-arm in the same USB
  generation requires a fresh independently observed requested level
  after the previous dispatch. Security rejection latches the affected
  generation; no automatic reauthentication or recovery. New-generation
  evidence is a fixture input, not authorization to reconnect hardware.

The one-shot arm and low zero-bootstrap bound are initial fixture policy,
not the final repeated automatic-workout policy. A later review must
establish how to retain explicit session-level authority across valid
phase transitions while revoking queued decisions and honoring manual
override. Poll and confirmation limits are conservative fixture values
pending real timing measurements; do not alter M2F polling to fit them.

## Offline coverage

`LocalWorkoutActuationTest` runs under the existing bridge-app JVM
JUnit suite. It covers default disablement, no live callers, exact-frame
and duplicate permit rejection, foreign/stale ticket, final pre-dispatch
revalidation, lifecycle/identity/permit conflicts, zero bootstrap,
HR qualification, manual override, release before and after dispatch,
readback identity and field-18 distinction, timeout, security block,
uncertain outcome, no replay, and expired/regressing evidence.
Existing controller lifecycle, reference guidance and Trainer tests
remain unchanged. Test results must come from CI or a real local run;
this document does not claim they have passed.

## NW.5C.2B entry conditions

Review and pass NW.5C.2A offline CI. Before any physical execution, design
and review the actual staging-only adapter on the existing serialized
USB worker and exact single-use transmit gate, including atomic permit
consumption, generation provenance, dispatch/readback ordering and
cancellation. Do not expose the HTTP writer, reuse its remote capability
publication, change authentication or enable a fallback. Prove build and
runtime isolation and fake-gateway integration against the real transport
boundary before producing a staging APK.

Confirm direct native chest strap and advisory evidence (outstanding
NW.5Q/NW.5B) and M2F.4 presentation smoke. Obtain explicit operator approval
for the bounded supervised physical gate; no unattended active load changes.
Qualify only the candidate mechanism, independent requested/actual
observations, override and existing stationary termination. If acceptance,
readback, load, release or authority cannot be established, stop and record
PARTIAL/FAIL. No automatic guidance activation, iFit removal, release,
version change or deployment is authorized by this slice.
