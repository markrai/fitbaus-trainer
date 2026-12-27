# Native workout lifecycle physical qualification

Disposition: M2E_PASS; production restoration passed, as reported by the local qualification operator on 26 December 2026.

Qualified commit: `8d335d975b6fb6728453ea838775a44a403fb14d`. Staging package `com.fitbaus.bikebridge.native` 2.6.0, authentication and lifecycle qualification enabled. Installed APK SHA-256: `62f1ad5cfd14a257e2bc34269e115f45e110ae101223e71467e721b51f5893f2`.

## Observed results

- Explicit Idle to Running, and Results to Idle, independently confirmed.
- Console-selected level 7 held for 58 seconds until pedaling stopped and 181 seconds in total, without any resistance commands. The controller paused and resumed with motion.
- Abandoned loaded session: level 7 returned to zero after the 120-second pause expired.
- Loaded application termination: operator heard the motor release; Idle and level zero observed at relaunch.
- Stationary loaded Finish: Results to Idle and level 7 to zero, confirmed by operator.
- Software USB disconnection: unknown mode, recording paused, no replay or adoption after reopening; the application did not reconnect until reopened.
- All 13 writes were mode-only (6 Running, 3 Results, 4 Idle), acknowledged and accounted for. No security block or unexpected crash.
- Restored production: Idle, lockout false, pause timeout 120, zero requested level, RPM and watts; sole USB owner. Qualification build disabled.

## Limitations

One ride at level 7. The ride preceded completion of the loaded stationary checks, which subsequently passed. USB disconnection was simulated without load, not a physical unplug. Manual Finish was stationary. Release was assessed from motor sound and reported level, not a force measurement. The original evidence remains on the qualification host.

## Follow-up

Correct recording time during controller Pause and add fresh resistance telemetry logging. Preserve the qualified transmit operations and stationary safeguards. Keep production enablement separate, review the USB reconnection limitation, and confirm the final recording behavior before release.
