# NR.6: consolidated native reliability qualification

Status: **READY FOR PHYSICAL QUALIFICATION, NOT QUALIFIED**.

The code baseline is main at `de5942df421938df167134f9605fcee6d96acb16`
(merge of PR #233). The NR.5A head `75e14db84021424237600ca71493ee61bc3860a4`
passed both [Native Bike Bridge and Trainer CI](https://github.com/markrai/fitbaus-trainer/actions/runs/51824748801).
The qualification candidate may include this documentation-only change.
Record the exact tested source commit and APK SHA-256; a later code change
requires impact review and relevant requalification. CI does not establish
the behavior of the vendor Android image.

Target: ProForm Smart Power 10.0, Android 5.1.1 / API 22, x86,
production package com.fitbaus.bikebridge, build fingerprint
`intel/byt_t_crv2_64/byt_t_crv2:5.1.1/LMY47Z/BCX10A51-V0.0.169:eng/release-keys`.
Version remains 2.6.0 until the separate release decision.

## NR.6A: preparation and baseline

Perform on TITAN in PowerShell from the repository root. Work stationary
with local access to the console, no active resistance-changing workout,
and a known-good network restore path. Do not deliberately crash Android,
fill its storage, use hidden P2P commands, change kernel settings, or
interrupt a shared network without authorization.

```powershell
git switch main
git pull --ff-only
git status --short
git rev-parse HEAD
adb devices -l
```

Require a clean tracked tree and the NR.5A merge to be an ancestor of HEAD.
Select the exact reachable console serial from the output; do not use a
default address or select another connected device.

```powershell
$serial = '<exact-console-serial>'
$run = Join-Path $env:LOCALAPPDATA ('FitBaus\diagnostics\nr6-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
New-Item -ItemType Directory -Path $run
$bridge = '.\equipment-bridges\proform-smart-power-10'
git rev-parse HEAD | Out-File (Join-Path $run 'source-commit.txt')
adb -s $serial shell getprop ro.build.fingerprint
& "$bridge\scripts\native-wifi-snapshot.ps1" -Serial $serial -Label preinstall -OutputRoot $run
```

Review the snapshot for command errors, retained crash files, storage,
processes and tombstone hashes. **Before installing the candidate, archive
any existing full core dumps that must be preserved**, using the archive
procedure in [NR.5](NATIVE-STORAGE-RELIABILITY.md). The new worker can delete
already-old dumps after its first stability window; do not postpone
preservation until after installation. Preserve a rollback APK if available
with the same signer and compatible versionCode. Do not uninstall the app,
erase data or downgrade to force a rollback.

If the console is already running an NR.5A build, record that fact; a
preinstall snapshot is not evidence of a pre-NR.5A baseline in that case.
If no pre-change rendering/performance measurements exist, report the
comparative requirement as PARTIAL rather than inventing a baseline.

## NR.6B: install and bind exact candidate identity

Run local CI on the candidate (both jobs). Stop on any failure or unexpected
tracked-file drift.

```powershell
.\ci.bat
git status --short
```

The existing deploy script uses production signing, install -r, and stops
stock Wolf/ERU to avoid simultaneous bike USB ownership. It does not uninstall.
Use full preflight to compare signing and prevent version downgrade.
This deploy path expects a network ADB address with port.

```powershell
.\deploy-bike.bat $serial --preflight
```

Only continue if CI, preflight, install and launch succeed. If using a
different ADB transport, build and install the production APK through the
existing native build and identity/preflight procedures; do not pass an
unverified serial to deploy-bike.bat. Record the exact APK:

```powershell
$apk = "$bridge\native\bridge-app\build\outputs\apk\release\bridge-app-release.apk"
Get-FileHash -LiteralPath $apk -Algorithm SHA256 | Format-List | Out-File (Join-Path $run 'built-apk-sha256.txt')
adb -s $serial shell pm path com.fitbaus.bikebridge
```

Pull the installed APK path returned by pm path (strip the package: prefix)
into the private run directory. Require matching SHA-256 hashes for the
built and installed APK, successful pull and production qualification
identity (the deploy script checks the production package and off marker;
production uses AuthOnly). Do not qualify a staging APK or a different
installed binary.

```powershell
$remoteApk = '<exact-installed-apk-path>'
adb -s $serial pull $remoteApk (Join-Path $run 'installed.apk')
if ($LASTEXITCODE -ne 0) { throw 'Installed APK pull failed' }
Get-FileHash -LiteralPath (Join-Path $run 'installed.apk') -Algorithm SHA256 | Format-List | Out-File (Join-Path $run 'installed-apk-sha256.txt')
& "$bridge\scripts\native-wifi-snapshot.ps1" -Serial $serial -Label start -OutputRoot $run
adb -s $serial logcat -d -s FitBausCoreRetention FitBausStorage
```

Inspect the installed package dump for WRITE_EXTERNAL_STORAGE and worker
status. If a permission is denied or the fingerprint differs, stop NR.5A
qualification; do not grant root or broaden scope. Merely seeing the worker
start is not proof that it can delete files.

In a separate PowerShell terminal use the same explicit serial and run
directory for continuous logs:

```powershell
$serial = '<same-console-serial>'
$run = '<same-private-run-directory>'
adb -s $serial logcat -v threadtime -b main -b system -b events | Tee-Object -FilePath (Join-Path $run 'live-01.txt')
```

An ADB-over-Wi-Fi outage interrupts evidence. Use a verified independent
transport if available. If a stream breaks, record the interval and resume
in a new numbered file after reconnecting; do not overwrite earlier evidence.
The snapshot ring may fill between captures. No crash during an evidence gap
is not a supported assertion.

## NR.6C: functional and fault qualification

Use the detailed phase notes as the authoritative procedure. Record actual
observations for every test, including timestamps, repetitions and evidence
paths. Repeated cycles below are minimum proposed release-gate thresholds,
not previously established hardware results.

| ID | Case | Minimum / acceptance |
| --- | --- | --- |
| C01 | Bridge startup | Dashboard loads; USB telemetry fresh; normal storage banner hidden; expected auth and HTTP status; no competing stock USB owner |
| C02 | NR.1 HID lifecycle | 10 enter/exit Bricks cycles, 5 controller disconnect/reconnect cycles including idle and active reports, 5 Activity pause/resume cycles; responsive UI, no stale input, eventual reclaim, no new HID tombstone |
| C03 | NR.1 ownership | Exercise Activity recreation if safe and normal Android fallback input; no overlapping claim sessions or unexpected controller loss |
| C04 | NR.3 rendering | 10 switches through Books, YouTube, dashboard and games; covers, floating media, GL/Canvas and video remain correct |
| C05 | NR.3 Ghoul Run | Small/large maps, rotation and zoom; compare overlay timing and visual parity with available baseline; oversized layer fallback must remain playable; record p50/p90 |
| C06 | NR.4 short outage | Interrupt only a test endpoint/network as authorized; recover without a new book session; buffered playback behaves normally |
| C07 | NR.4 long outage | Exceed buffer and reach outer retry path; restore connectivity; same session, position and speed; no unexplained rewind or duplicate /play |
| C08 | NR.4 user intent | Pause while retry pending, restore network, verify no autonomous playback; Play resumes; seek while waiting; repeat with non-default speed and multi-track boundary |
| C09 | NR.4 retry exhaustion | Observe six outer attempts or explicit stop condition; no endless retry; manual Play after restore; cancel via book replacement or exit during a pending retry |
| C10 | NR.4 Roku and floating | Normal remote handoff/return, floating controls, no double audio; decline new handoff during local recovery |
| C11 | NR.2 Wi-Fi | Three controlled infrastructure interruptions with console radio left enabled, only where safe; restored association/IP; no matching system_server/EGL crash; LOBO LAN discovery works |
| C12 | NR.2 independent | Compare safe idle Android operation without FitBaus if practical; no deliberate radio toggles; record any recurrence and evidence |
| C13 | NR.5 storage | Normal warning hidden, internal filesystem and df agree; run read-only inventory; low/critical behavior via unit tests or controlled injected test build, never by filling the bike |
| C14 | NR.5A cleanup | Verify actual production permission and worker, complete disposable-core fixture test below; preserve tombstones and unrelated files |
| C15 | Regression | Normal controller/game use, ReadAlong, audiobook progress sync and YouTube; confirm expected telemetry and no unexpected resistance change |

Phase procedures:
[NR.2 Wi-Fi](NATIVE-WIFI-RELIABILITY.md),
[NR.3 rendering](NATIVE-RENDERING-RELIABILITY.md),
[NR.4 audio](NATIVE-AUDIO-RECOVERY.md),
[NR.5/5A storage](NATIVE-STORAGE-RELIABILITY.md).

For C06/C07/C11 distinguish an ABS endpoint-only interruption from a
Wi-Fi infrastructure outage. Do not equate a retry schedule of 97 seconds
with a total time limit: existing ExoPlayer retries and HTTP timeouts also
apply. Verify server session identity using available ABS session evidence;
if that evidence is missing, report the duplicate-session assertion PARTIAL.
Don't log bearer tokens or passwords. No script in this phase sends
resistance commands. If any control or bike safety issue appears, stop.

### NR.5A disposable fixture

Use the exact production worker and normal free storage (at least 576 MiB).
Inspect both crash paths first. Do not perform this fixture if there are
unarchived real dumps that need preserving. Choose an unused numeric
crashlog directory, verify it does not already exist, and create only tiny
disposable files: older.core, a non-core sentinel, a subdirectory with a
nested .core sentinel, then a newer.core at least two seconds later. Use
ordinary ADB shell access; do not chmod, root or change vendor directories.
Record listing and hashes where available; allow real time to pass so
mtime and ctime are both at least 30 minutes old and observe consecutive
worker scans. The older direct core should disappear, the newer should
remain at normal storage, and both sentinels must remain unchanged.
A newer real dump elsewhere can affect which core is retained; if that
happens record the inventory and repeat only after resolving the evidence.
Confirm tombstones remain unchanged and log successful deletion under
FitBausCoreRetention. Remove only the explicitly created fixture files
and empty fixture directories after qualification. No recursive removal,
fake tombstones, massive test files or forced low-space event.

The actual device check establishes deletion under the application UID,
not just ADB shell permissions. If it fails, preserve the logs and return
to NR.5A. The pure tests exercise oversize/low-storage policies, failed
removal and unstable file rejection without filling physical storage.

## NR.6D: endurance

Following the functional pass, exercise at least 8 hours of cumulative
console uptime in one observed window, including at least 2 hours of
audiobook playback, 30 minutes of normal games/controller use, media/tab
transitions and idle periods. The operator need not pedal continuously
or for the whole window. Do not leave a resistance-changing workout
unattended. These are proposed practical minimums, not an assurance of
long-term crash freedom.

Capture a midpoint snapshot and a final snapshot, plus immediate evidence
if anything fails. Reuse the same private run directory:

```powershell
& "$bridge\scripts\native-wifi-snapshot.ps1" -Serial $serial -Label midpoint -OutputRoot $run
& "$bridge\scripts\native-wifi-snapshot.ps1" -Serial $serial -Label end -OutputRoot $run
& "$bridge\scripts\native-storage-check.ps1" -Serial $serial | Tee-Object -FilePath (Join-Path $run 'storage-end.txt')
```

Run the midpoint and end commands at their respective checkpoints, not
consecutively as a substitute for endurance. Stop live capture after the
final snapshot. Compare timestamps, uptime, process identity (including
expected operator-initiated restarts), tombstone hashes, retained core
inventory, deletion logs, free space and media behavior. A reused PID,
an empty core directory after automatic deletion or a stable free-space
reading alone does not establish crash freedom. Core retention can mask
growth, so worker logs and tombstone comparison are mandatory. Record
any expected diagnostic shell SIGPIPE separately; do not discard unknown
new crashes.

## NR.6E: release decision

Use [the report template](NATIVE-RELIABILITY-REPORT-TEMPLATE.md) outside Git.
All required cases must have observed evidence for PASS. A failed functional
case, new matching native crash, unauthorized deletion, unexpected restart,
unrecoverable playback, duplicate session, or safety regression is FAIL.
Missing evidence, untested cases, absent performance baseline, incomplete
duration or unverified app permissions is PARTIAL. Mark vendor defects
unresolved even if no recurrence is seen during the qualified window.

The result is scoped to the tested APK and console. No automatic version
bump, publication or deployment is authorized by this document.
Release versioning and changelog follow in a separate reviewed change
only after qualification or an explicit operator decision accepting
documented limitations.
