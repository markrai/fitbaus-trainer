# Native workout lifecycle production integration

The M2E staging evidence is recorded in `M2E-RESULTS.md`. Production uses the same authenticated controller lifecycle, limited to the confirmed fitness-bike primary, firmware 83, maximum level 22 and the existing fresh entry preflight. No new mode values, resistance reassertion, timeout or lockout writes are introduced.

## Behavior

- Production uses native lifecycle by default, without staging flags. The staging qualification build remains isolated and the ordinary staging build remains available for rollback and comparative testing.
- Start a workout before selecting resistance for a persistent native ride, including when using media or arcade screens. Finish and Discard require stationary pedals. The controller owns motion pause, resume and expiry.
- Manual resistance hold is retired from production: its control is hidden and its write callback cannot run when native lifecycle is enabled. The old code remains only for ordinary staging rollback/testing.
- The paired Trainer HTTP resistance API remains available outside native workouts on qualified hardware, subject to existing authentication and a fresh Idle read immediately before dispatch. Native workout entry and end share the same USB worker; external writes are blocked during pending transitions, non-Idle and unresolved state. Concurrent use of the phone and native workout controls is unsupported.
- Unsupported controller identity, firmware, configuration or state does not authorize new lifecycle writes. Unqualified controllers remain telemetry-only in this production path. No automatic recovery from a security rejection or replay after connection loss.

## Final acceptance

Before merging, build the production-signed APK using the existing release procedure and verify the certificate, package and exact source/APK identity. Preserve the currently installed production APK and prior evidence. Use the stationary-first procedure in `M2D-QUALIFICATION.md` with exclusive USB ownership and verified baseline. Reconfirm explicit entry, stationary Finish, pause expiry and unloading, and unloaded connection-loss behavior. A physical USB unplug has not been tested; use only an approved accessible connector with nobody on the bike. Do not open the equipment enclosure.

Verify one short low-load native ride, including automatic pause/resume, manual recording pause, saved active duration, and fresh resistance logs. Confirm the paired API advertises unavailable during the native session and becomes available only after confirmed Idle; do not test external load writes during a ride. Check normal media and dashboard navigation, HR/brightness and saved history. Restore the previous production APK if any safety or correctness gate fails.

USB retry behavior is unchanged and remains a separate issue. No release tag or production deployment is authorized by CI alone.
