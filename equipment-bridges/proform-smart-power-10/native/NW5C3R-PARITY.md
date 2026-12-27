# NW.5C.3R — Functional workout parity

Baseline: main `cd8b1d963512d7b32e6fb1c90027b1fb9b16cea0` (PR #260).

## Rider behavior

Structured Start selects automatic resistance after the existing controller
start and durable workout creation succeed. No separate qualification
button is needed. Freestyle remains manual. The dashboard presents phase,
remaining time, HR target, resistance/cadence target and the current
control mode, rather than the previous shadow/qualification diagnostics.
The rider may explicitly switch back to manual resistance.

Threshold follows the existing 35-minute plan: R3, R5, R6 during the
three warmup thirds (0, 200, 400 seconds), initial R8 at 600 seconds,
and R2 at 1800 seconds. The existing qualified HR guidance may adjust
the work target. The source prescription and native catalog are unchanged.

## Control boundary

The normal production identity and explicitly enabled authenticated
lifecycle staging identity can use the existing local exact-target permit.
The HTTP/remote resistance writer remains disabled. No new USB worker,
command format, lifecycle mode, lockout write or controller timeout change.

A successful structured Start records the session's automatic-control
intent; the existing USB worker waits for the owned Running state,
fresh requested resistance and pedaling evidence before sending the first
target. R0 to R3 is bounded by the existing zero-load bootstrap rule.
Stationary writes remain prohibited. A missing HR reading does not prevent
scripted targets; HR-driven changes still require fresh direct strap
evidence and the existing qualified response. An unconfirmed adaptive
target is not dispatched after HR evidence disappears.

The existing single-use exact frame permit, request spacing, independent
readback, security latch and no-replay behavior remain in place. A
manual load change, loss of ownership/connection, pause, or unresolved
exchange relinquishes automatic control. Explicit re-enable is available
during a live structured ride; it is not necessary at normal Start.
The controller lifecycle issues previously reported (intermittent Start
and unexpected end/expiration) are not diagnosed or fixed by this slice.

## Verification

Added a fake USB-worker test for the R0 to R3 startup with no HR, core
tests for the Threshold scripted targets and loss of HR after an adaptive
recommendation, and updated source-level UI and identity guards.

No APK has been built, installed or deployed here. Local Android test
execution is unavailable. Green CI and a supervised bike smoke test
must establish actual first-load readback, manual override and normal
termination before production activation is accepted. The test code
does not establish physical-load behavior.
