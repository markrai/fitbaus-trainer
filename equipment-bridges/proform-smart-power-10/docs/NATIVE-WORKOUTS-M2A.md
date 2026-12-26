# M.2A: Controlled legacy configuration comparison

M.1's Dec 26 Freestyle trace showed sampled hardware WorkoutMode=IDLE,
IdleModeLockout=false, IdleTimeout raw 3, PauseTimeout raw 120,
StartRequested mostly true and RequireStartRequested=false.
A same-level R5 write was acknowledged at 09:11:40.946 and confirmed
at 09:11:41.382. The reported reset came around 09:12:09.960,
approximately 30 seconds after the first R5 observation, not 30 seconds
after the write. This supports investigating hardware state; it does
not establish timer units, exact onset or causation.

The legacy Shire snapshot was IDLE with IdleModeLockout=true. Hyperborea
commit 8351333db64ea503f1121c7fc8ec55384a2cd891, V1Session.kt,
prepareConsole and transitionToActive, documents that idle lockout is
a bike preparation setting, not a replacement for RUNNING. It clears
the flag before entering RUNNING. It may affect automatic pause; do not
treat it as a universal safety or idle override. No treadmill support.

M.2A uses the preexisting staging AuthPlusIdleLockout experiment only.
Production always uses AuthOnly, even if runtime arguments disagree.
There are no new write fields or new permission paths. Existing gate
allows only field 95 true in the explicitly scoped staging write.
Require confirmed primary FitnessBike (7), software version 83,
successful authentication, initial IDLE, false lockout, exact raw
field-2 zero, zero current watts and cadence before attempting once.
Require matching readback true and still IDLE before streaming. Missing,
invalid, rejected, carried-over, moving, loaded, or uncertain evidence
stops initialization. No automatic retry on the session object after the
attempt. This is not a production behavior change or a workout lifecycle.

## Operator procedure (TITAN, stationary bike)

1. Preserve the current production APK and its signer/version/hash; use
   the existing install preflight on rollback. Do not uninstall or clear
   application data. Finish any workout. No phone client, no active
   exercise, no competing host. Ensure the equipment is at minimum load
   and pedals stationary. Confirm the physical stop and power controls
   are accessible. If firmware differs or any behavior is unexpected,
   stop the comparison.
2. From the clean checkout run
   `powershell -NoProfile -ExecutionPolicy Bypass -File .\equipment-bridges\proform-smart-power-10\scripts\build-m2a-comparison.ps1`.
   It builds two staging APKs from one commit, checks their embedded
   identity and records SHA-256 in a manifest. It never installs or
   modifies a console. APKs use the existing staging app ID and debug
   signing. Use the actual serial from adb devices and the actual
   output directory; never downgrade or uninstall to force installation.
3. With the bike stopped, fully power cycle according to the equipment
   instructions. Stop stock Wolf/ERU and production bridge, ensuring
   no other USB owner. Install m2a-auth.apk in place (adb install -r).
   Launch com.fitbaus.bikebridge.native. Capture filtered logcat from
   startup. Start a Freestyle workout with hold OFF, verify mode IDLE
   and field95 false before testing; if not, abort. Pedal comfortably,
   choose R4/R5 with the keys, record whether it resets within 90 seconds.
   Record zero/positive cadence and watts, field2 and fresh field18.
   End the session, unload using the hardware keys, stop and dismount.
4. Stop staging and power cycle fully again. Install m2a-lockout.apk,
   launch staging while stationary and unloaded. Require the baseline
   log and "IdleModeLockout written and confirmed true; mode=IDLE".
   If refused, do not retry without reviewing evidence. Verify safe
   equipment behavior and ordinary stopping before exercising; if
   anything unexpected occurs stop and use the equipment's normal
   stop/power procedure. Only then repeat the same comfortable manual
   ride with hold OFF, same duration and logs. No automated resistance
   writes. Do not test by pushing through unexpected load.
5. Stop the staging app, end/unload and cold power cycle. Restore
   production via its existing deploy/preflight path or the preserved
   APK (same signer/version rules). Confirm the production AuthOnly
   label and field95=false during a stationary local Freestyle session
   before normal use. Reinstalling an APK does not itself undo a
   controller configuration change. If cold power cycling does not
   restore false, stop testing and do not return the bike to normal use
   until stock/supported reset is verified. No new field95=false write
   is authorized in this PR.

## Acceptance

Report M2A_PASS only for interpretable paired observations, confirmed
baseline false and intervention true, no competing/automatic field2
commands, complete logs and verified rollback false. Separately report
whether resistance persisted for at least 90 seconds. A reset in both
arms falsifies sufficiency of lockout alone; persistence in B is evidence
for that difference but not proof of the firmware mechanism. A mode
change, disconnect, unexpected load, unsafe stop behavior, missing
rollback or missing evidence is FAIL/PARTIAL as appropriate. Do not
promote lockout to production on this result. M.2B is a separately
reviewed hardware lifecycle effort preserving normal idle and stop
behavior, with explicit user start and confirmed mode transitions.
