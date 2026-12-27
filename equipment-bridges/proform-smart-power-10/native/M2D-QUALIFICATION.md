# Native workout lifecycle qualification (M2D)

## Scope

Staging-only candidate for the observed manual-resistance reset in Idle. The controller is responsible for motion-dependent workout states. The candidate uses exactly the normal Running, Results and Idle transitions, with independent readbacks and no resistance writes, timeout changes, or periodic write traffic.

This is not a qualified production feature. A controller acknowledgement does not establish a state transition, and a requested level of zero does not establish physical unloading.

## Build

From the native Gradle root, using the existing Android SDK and JDK 21:

```powershell
.\gradlew.bat :bridge-app:assembleDebug -PbridgeIdentity=staging -PunlockQualification=auth -PworkoutLifecycleQualification=on --no-daemon
```

The expected APK is `bridge-app/build/outputs/apk/debug/bridge-app-debug.apk`. Record the APK SHA-256, source commit, application ID, and qualification identity before any deployment. The gate is off by default and cannot be enabled for the production identity or combined with other unlock qualification settings. The qualification app uses the existing staging package, so preserve any previously installed staging build before replacement.

The qualification path requires the confirmed fitness-bike controller, firmware 83, maximum level 22 and successful existing authentication. A security rejection during lifecycle qualification latches the current service instance against further USB starts; do not use repeated restarts as a recovery procedure. On abrupt service shutdown the pending operation is cancelled and the controller is left to its own normal safety behavior; this requires stationary verification. It intentionally rejects HTTP resistance writes and hides manual hold to isolate the candidate. Normal builds retain their existing behavior.

## Physical qualification

Before testing, preserve the production APK and previous evidence. Restore and independently verify the normal production baseline, including Idle, lockout false, pause timeout 120, requested level zero, zero RPM and zero watts. Confirm that the rider is off the bike and that equipment-interface ownership is exclusive. Do not run production and staging at the same time.

1. With nobody on the bike, start the qualification app. Verify that it only observes the equipment until explicit Start and that its controller state is independently confirmed.
2. With the pedals stationary and requested level zero, use Start. Verify that the Running acknowledgement is followed by an independent Running readback. Use normal Finish while stationary and verify Results then Idle. Record requested level and physical behavior separately.
3. Still with nobody on the bike, qualify abandonment, normal stop, application termination and USB loss using the approved device-specific stationary procedure. Verify that no commands are replayed on reconnect and that a leftover session is not adopted automatically. Verify controller-controlled pause expiry and the actual release of load. Do not force a USB disconnection while anyone is riding. Do not proceed if there is an unexpected state, unresolved load, unexpected write, or unsafe termination.
4. Only after stationary qualification passes, conduct a short low-load ride with the physical console controls. Select a comfortable level and observe whether it persists beyond the previously observed reset interval. Observe normal motion pause, rider resumption, and termination. Lower the resistance and stop pedaling before dismounting. Stop immediately if the equipment behaves unexpectedly.
5. Restore the original production baseline with the rider off the bike. Preserve all evidence and report the observed outcomes and any uncertainty.

Collect logs with the existing `FITBAUS_NATIVE_BRIDGE` tag. Mode acknowledgement, independent mode readback and requested-level observations are distinct. Never infer unloading from a display or numeric level alone.

## Acceptance

Automated tests must pass. Stationary transition, abandonment, process termination and connection-loss behavior must be physically verified before any rider qualification. Resistance persistence must be observed without a resistance reassertion. A successful ride does not waive the stationary safety requirements. No production enablement or merge until the physical evidence is reviewed.
