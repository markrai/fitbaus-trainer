# NW.5C.2B — Staging USB transport integration

Status: transport implementation for offline review; physical gate not run.
Baseline: main `63f95f579bb4a0bd92a266819837dfff46c9aed3`, merged PR #257.
The [NW.5C.1 contract](../docs/NATIVE-WORKOUTS-ARCHITECTURE.md) and
[NW.5C.2A authority model](NW5C2A-OFFLINE.md) remain controlling.

## Scope

This slice adds the local resistance permit to the existing bridge-app
transport allowlist and final Android USB OUT boundary. It does not
attach an actuator to the workout runtime, start a new worker, install a
staging APK or issue a real command.

The optional Gradle property `localResistanceQualification` defaults to
`off`. It is forbidden for production and requires the staging identity,
`unlockQualification=auth` and `workoutLifecycleQualification=on` together.
The actual gateway independently checks these conditions when constructing
the session allowlist. The qualification identity marker records the
optional flag. Even an explicitly enabled staging build has no runtime
caller in this slice; do not interpret the flag as permission to test
physical resistance.

## Transport contract

- The new permit binds a single exact encoded target in the existing
  1–15 automatic window, for the fitness-bike address and board max 22.
  A local permit cannot coexist with a mode, unlock, lockout or legacy
  resistance permit. Existing read-only and mode gate behavior otherwise
  remains unchanged.
- Both the existing validated wrapper and the actual Android transport
  validate the complete candidate frame. At the final OUT boundary,
  the allowlist consumes the exact current authorization object once,
  clears the permit, then invokes the authority callback while serialized.
  Rejected, cancelled or throwing callbacks deny the transmission.
  The callback must not block or acquire another lock in an order that
  could conflict with the USB worker. Live lock ordering remains to be
  reviewed when connecting the runtime.
- `StagingLocalResistanceExchange` composes the existing protocol encoder
  and decoder with the existing probe transport. It requires a
  worker-ownership predicate and a final authority callback, rejects
  wrong target/packet and off-worker entry, revokes unused permits, and
  distinguishes not-sent, accepted, security-blocked, rejected and
  uncertain outcomes. A response without consumed authority is not
  accepted. It does not publish HTTP resistance capability, modify
  requested telemetry, retry, reauthenticate or restore a level.
- The NW.5C.2A authority rejects evidence containing an outstanding
  local permit. The final callback sees the cleared authorization state.
  Acceptance still requires a subsequent independent requested-level
  readback through the separate authority model; it is not physical-load
  evidence.

## Qualification

The new transport tests use the real validated wrapper with a fake final
boundary that invokes the same exact permit consumption operation as
Android. They cover disabled defaults, conflicting permissions, exact
bytes, single use, cancellation, worker loss, malformed/uncertain replies,
security rejection and forged acceptance. Two composition tests connect
the previously merged offline authority to this wrapper and confirm
independent readback and phase-change cancellation. Existing build
identity assertions cover the default-off flag and production exclusion.
These tests do not exercise Android bulkTransfer or real device behavior.

## Remaining NW.5C.2B gate

Before any staging deployment, implement and review the single existing
USB-worker call site, real session/phase/ownership/strap evidence
provenance and an explicit bounded staging-only operator arm/release
control. Use the existing request-spacing path, invalidate queued work
before lifecycle changes, and integrate security/uncertain outcomes with
the M2F latches and no-replay behavior. Verify the full worker integration
against fake transport and confirm no live caller in production. Do not
connect the guidance engine or enable repeated automatic execution.

Only after offline CI, direct strap/advisory qualification and explicit
operator approval may the bounded physical mechanism qualification be
performed. Preserve stationary termination, independent requested and
actual observations, and manual release. Stop on any unresolved outcome.
No firmware, authentication, timeout, lockout, HTTP, workout recording,
iFit or version changes are authorized here.
