# NR.5: native storage safeguards

## Evidence and scope

The console's /data partition has only about 2.3 GiB. In the December 24
investigation, five retained .core files under /sdcard/logs/crashlog*/
consumed approximately 1.2 GiB. Their names identified WifiP2pService,
FitbausHid and RenderThread. Removing those individual files restored
approximately 1.4 GiB free (61%). Ten tombstones were preserved on the host.
The configured kernel core pattern is /logs/core/%t_%e_%p.core; that staging
directory was empty after cleanup. Do not assume these paths share a mount
or that an empty staging directory means there are no retained core files.
The vendor retention/copy mechanism has not been verified.

## App warning

The native Activity samples StatFs.availableBytes on its private files
filesystem when resumed, then at most once per minute while foregrounded.
It does not use Java heap/RAM statistics or the potentially stale Android
storage monitor. A compact warning beneath the navigation header is visible
across dashboard, games and media only when the reading is low, critical or
unavailable; no modal dialog or toast interrupts a workout. Level changes
are logged to FitBausStorage. Normal storage hides the warning.

| Level | Free bytes (MiB) |
| --- | --- |
| Low | Below 512 |
| Critical | Below 256 |
| Critical recovery to low | At least 320 |
| Low recovery to normal | At least 576 |

The 512/256 MiB thresholds and 64 MiB hysteresis are conservative FitBaus
policy choices, not the Android system thresholds (observed low threshold
235 MB). Warnings do not block playback, USB, resistance, authentication,
or delete files. An unavailable reading is not presented as healthy.
The monitor is foreground-only and cannot warn after process death or while
the app is not running. A sufficiently large or fast dump can still exhaust
storage before the next reading.

## Operator inventory

Run from the repository root with the exact console serial from adb devices -l:

```powershell
.\equipment-bridges\proform-smart-power-10\scripts\native-storage-check.ps1 -Serial '<console-serial>'
```

This is a read-only inspection of df, Android storage monitor, mounts, kernel
core pattern, both core locations and tombstones. A complete command run is
not a health PASS. Inspect output and any permission failures. The NR.2
snapshot also now inventories retained crash logs and mount information.
Use its full capture before any maintenance.

## Archive-first, explicit cleanup

Perform maintenance stationary, with no active resistance-changing workout
and stable ADB access. The following is an operator procedure, not an
automated delete job.

1. Run the NR.2 snapshot and preserve all tombstones. Record available space,
   directory listing, file sizes and timestamps. Keep diagnostics private
   and outside version control; root diagnostics/ is ignored as a backup.
2. Select a single completed .core file from the inventory. Do not touch
   unknown files, directories, tombstones, or an active staging dump.
   Confirm the selected path is under /sdcard/logs/crashlog<number>/ and
   its name ends in .core; verify the file size and timestamp are stable
   across observations and no known process is still writing it. Stability
   is not proof that the vendor has finished writing, so defer if uncertain.
3. Pull the exact file to a new private directory on the host with enough
   free space. Verify the pull succeeded and the host byte count matches
   the recorded remote size. Verify a source SHA-256 if the device supports
   it; otherwise pull independently a second time and compare host sizes
   and SHA-256 hashes. Recheck the remote listing. Do not remove a file
   if verification, stability, or source identity is uncertain.
4. Only after reviewing the evidence and explicitly deciding the archived
   file may be removed, delete that one exact path using adb shell rm with
   no wildcard or recursive option. Recheck the listing and df. Do not use
   rm -rf, blanket cache cleanup, package data clearing, or tombstone deletion.

Example archive commands (replace both placeholders with verified values):

```powershell
$serial = '<console-serial>'
$remote = '/sdcard/logs/crashlog<number>/<filename>.core'
$archive = Join-Path $env:LOCALAPPDATA ('FitBaus\diagnostics\core-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
New-Item -ItemType Directory -Path $archive
adb -s $serial pull $remote (Join-Path $archive 'copy-1.core')
if ($LASTEXITCODE -ne 0) { throw 'First pull failed' }
adb -s $serial pull $remote (Join-Path $archive 'copy-2.core')
if ($LASTEXITCODE -ne 0) { throw 'Second pull failed' }
Get-Item (Join-Path $archive 'copy-1.core'), (Join-Path $archive 'copy-2.core') | Select-Object Name, Length
Get-FileHash (Join-Path $archive 'copy-1.core'), (Join-Path $archive 'copy-2.core') -Algorithm SHA256
adb -s $serial shell ls -l $remote
```

The example deliberately does not issue a deletion command. Verify the
hashes, lengths and remote listing manually. Do not archive sensitive native
memory dumps into Git or a shared cloud folder. Never set core_pattern,
ulimit, crash daemon properties, permissions or retention settings as a
speculative fix; a separate operator-approved firmware-level experiment
would be needed to establish a safe retention cap.

## Qualification

Unit tests cover byte boundaries, hysteresis, unavailable readings, sampling
interval and warning transitions. On the physical console verify that normal
storage leaves the screen layout unchanged and compare the sampled private
filesystem to df /data and the mount table. Test the low/critical banner
using a controlled test build or injected readings, not by deliberately
filling the physical console. Confirm ordinary gameplay, media, USB and
resistance are not disrupted. Run the inventory and NR.2 snapshot on the
actual console; verify both core locations and host evidence preservation.
Check before/after free space and new dump growth during NR.6 endurance
testing. PASS is limited to warning and operator workflow behavior; this
does not guarantee vendor core dump accumulation is prevented.
