# M2F.3 production qualification

Disposition: M2F3_PASS, as reported by the local qualification operator on 27 December 2026.

PR #254 head: `d37c6832eef81d0d454a6416cff4a5d4907ab3e2`. Production APK SHA-256: `d845d041d594039c165043788de964dba1494ee312f5f35fb5cd6a08a4e8264d`. Production signer continuity and package identity verified by the operator; APK installed and running.

## Observed results

- Explicit Start and Finish independently confirmed.
- Console-selected level 7 persisted about 3.5 minutes until Finish, then returned to zero. An unattended workout also terminated.
- Automatic controller pause/resume adjusted recording. Expected active duration 74.3 seconds, saved 74.25 seconds. Explicit Pause remained paused during later pedaling.
- No manual hold button; external resistance actuation rejected even with pairing.
- Telemetry, heart-rate display and brightness worked. Six arcade screens and Books library opened; YouTube search and video playback worked.
- Software USB loss with nobody riding paused recording; no command replay or automatic resumption. App reopening was needed for reconnection.
- Eleven state-changing commands, all workout mode changes and acknowledged. No security block or crash.

## Limits and follow-up

Physical USB unplug, Finish while pedaling, chest strap, game play and audiobook playback were not tested. Final unload was observed through level zero, supported by motor-release observations from M2E rather than a new physical load measurement. YouTube channel sign-in was required; prior behavior was not established. USB reconnection remains separate from the release closeout.

The misleading remote-control warning and insufficiently prominent explicit Pause indication are presentation follow-ups. This report qualifies the specified APK, not later binaries. No pairing secrets or raw personal workout history are retained in this document. Original evidence remains on the qualification host.
