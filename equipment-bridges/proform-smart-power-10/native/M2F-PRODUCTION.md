# Native workout lifecycle production integration

M2E staging evidence is recorded in `M2E-RESULTS.md`. Production uses the same authenticated controller lifecycle, limited to the confirmed fitness-bike primary, firmware 83, maximum level 22 and existing fresh entry preflight. No new mode values, resistance reassertion, timeout or lockout writes.

## Behavior

- Production uses native lifecycle by default, without staging flags. Explicit staging qualification remains available; ordinary staging is diagnostic.
- Start a native workout before selecting resistance for a persistent ride, including while using media or arcade screens. Finish and Discard require stationary pedals. The controller owns motion pause, resume and expiry.
- Manual resistance hold controls, runtime and service wiring are retired. Low-level legacy write fixtures remain isolated for protocol regression testing; no rider-facing or HTTP control connects to them.
- Resistance is selected at the physical console. The app does not expose the HTTP resistance writer and advertises resistance actuation unavailable. Paired clients can still read telemetry and use heart-rate and brightness functions. There is no direct resistance fallback.
- Unsupported controller identity, firmware, configuration or state does not authorize new lifecycle writes. No automatic recovery from security rejection or replay after connection loss.

## Final acceptance

Before merging, build the production-signed APK using the existing release procedure and verify certificate, package and exact source/APK identity. Preserve the installed production APK and prior evidence. Use the stationary-first procedure in `M2D-QUALIFICATION.md` with exclusive USB ownership and verified baseline. Reconfirm explicit entry, stationary Finish, pause expiry and unloading, and unloaded connection-loss behavior. Physical unplug has not been tested; use only an approved accessible connector with nobody on the bike. Do not open the enclosure.

Verify one short low-load native ride, automatic pause/resume, manual recording pause, saved active duration, and fresh resistance logs. Verify paired clients observe resistance actuation unavailable in Idle and throughout native sessions while telemetry, heart rate and brightness remain available. Check normal media and dashboard navigation and saved history. Restore the previous production APK if a safety or correctness gate fails.

USB retry behavior is unchanged and remains separate. No release tag or production deployment is authorized by CI alone.
