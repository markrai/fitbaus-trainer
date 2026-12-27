# NW.5C.2B — Staging runtime integration

Baseline: main `0472dd758a8c88ed7ac0631e991934f5c8a58fe0`, merged PR #258.
Status: implementation and offline test additions; physical qualification
not performed. See [authority](NW5C2A-OFFLINE.md) and
[transport](NW5C2B-TRANSPORT.md).

## Staging only

The service constructs the control only for the explicitly enabled
staging identity with auth and workout lifecycle qualification. The
production and default staging authority remain disabled; the actual
USB gateway independently enforces the build identity from NW.5C.2B
transport. There is no HTTP, Intent, phone, saved setting, automatic
guidance or remote-control activation path. The injected offline
authority and fake gateway are used only by JVM fixtures.

One dashboard button appears when the current structured session is
durable and Running, the controller is freshly owned and Running, a
direct strap observation is fresh, the USB poll has current valid
cadence/watts and requested-level evidence, and the observed level is
0–3. The button names the observed and proposed level. The operator
must explicitly request the one test; there is no default arm on Start.

The qualification target is deliberately limited to a single low
step: 0 to 1, 1 to 2, 2 to 1, or 3 to 2. This is fixture/qualification
policy, not a revised workout prescription or production control
algorithm. At most one queued attempt per durable workout is allowed,
even if cancelled or expired. A fresh displayed offer is revalidated
when clicked. No write from Freestyle, an out-of-range manual load,
the HR recommendation, reconnect or a timer.

Cancel clears outstanding authority; it does not send zero or unload
the bike. A transfer that has already crossed the final permit boundary
cannot be recalled. Existing physical console selection and stationary
controller termination remain the release/recovery mechanisms.

## Evidence and execution

The qualified USB session publishes a generation and monotonic receipt
of the actual polled field 2, field 18 and motion observations. A new
observation ID is created at poll receipt, never on a UI refresh. Missing
fields invalidate the corresponding polled metric; nonpolled resistance
retains its original sample identity and age. Context derives from the
current durable frozen plan, precise phase start, controller ownership
generation and the direct native strap reading. No synthetic input is
created by the live path. The existing advisory and science algorithms
are unchanged.

A single queued ticket is drained from the existing USB worker after
normal controller lifecycle processing and only on a fresh field-2 poll.
It shares existing request spacing, revalidates evidence at dispatch
and at the exact single-use USB permit, and does not publish remote
resistance capability. No new worker or USB owner. A transient poll
failure invalidates the staging generation; it is not re-enabled during
that same USB session. Qualification can fail closed if existing poll
cadence cannot satisfy the 1-second ticket or 2.5-second observation
limits; measure real timing before revising them.

Lifecycle/recording actions revoke outstanding authority before work
is queued; checkpoint mutations temporarily block new evidence.
Natural plan end, phase boundary, controller Pause, lost strap,
unexpected load, lost connection, and navigation away from the
dashboard invalidate queued work. The worker retains the existing M2F
security and uncertain-exchange recovery latches. Transport acceptance
is not confirmation: the requested field-2 value must be independently
observed after dispatch; field-18 evidence is separate, with its own
receipt/identity. Physical load is not inferred.

## Offline verification

The existing `NativeUsbSessionTest` fake transport now consumes the
exact local permit before recording OUT, changes its synthetic
requested-level response only after a successful local write, and
provides two worker tests: explicit one-shot acceptance and independent
readback, and security rejection/terminal handling with no repeat
authentication. Existing legacy fixtures default to local permission
off. `StagingWorkoutControlTest` covers the build-policy matrix, low
step bounds, stale offer, cancellation, expired queue, scope and
generation changes, and source-level isolation. Existing authority
caller guard now allows only the explicit staging control; production
and ordinary staging remain disabled.

Tests are added to the existing JVM suite. This document makes no
claim that CI or local tests have passed. Full physical USB bulk
transfer, direct strap, advisory timing, controller response and load
release remain unqualified.

## Next gate

Do not deploy or perform the physical test on this implementation
record alone. Require green native/Trainer CI, an independent review
of staging runtime and lifecycle cancellation, exact signed APK/build
identity and rollback path, and explicit operator approval. Verify
direct strap and NW.5B advisory evidence first without automatic load
changes. Only then qualify the single bounded operator-triggered
mechanism under supervision; preserve M2F stationary-first safeguards,
record independent field-2 and field-18 observations and actual load,
manual release and stationary termination. Stop on uncertainty or
failure; no retries, alternative commands, expanded targets, or
unattended load changes. Restore production and record its identity.
No production activation, iFit retirement, version or release changes
are part of this slice.
