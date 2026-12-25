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

## NR.5A: autonomous core retention

The production bridge service starts a single low-priority worker on the
known API 22 console fingerprint only. It checks shared storage every
60 seconds while the service is running, including when the Activity is
not visible. WRITE_EXTERNAL_STORAGE is limited to API 22. No root,
shell invocation, firmware modification, or broader Android version
permission is used.

The only deletion candidates are direct regular single-link files whose
names end in .core under /sdcard/logs/crashlog<number>/. Root and parent
directories must be real directories, not symlinks. The external-storage
alias itself is resolved before checking the logs directory. Names are
restricted to ASCII letters, digits, dot, underscore and hyphen. File
identity, size, mtime and ctime must remain unchanged for at least 60
seconds of monotonic time, and both timestamps must be at least 30
minutes old. Every deletion rechecks the canonical scope and observed
metadata. A missing, unreadable or changing inventory fails closed.
No directories, other logs, tombstones, or /logs/core staging dumps
are deleted. No new file is created by the worker.

Normally the newest candidate is kept only if it is at most 128 MiB;
other eligible files are removed oldest first. Below 512 MiB available
on the internal app filesystem, all eligible cores may be removed.
Fresh, unstable and inaccessible files are exempt, so these are
eventual retention limits rather than hard filesystem quotas. Automatic
cleanup intentionally does not archive full memory dumps; the operator
has authorized this tradeoff. Tombstones remain untouched. The previous
manual archive workflow is available for deliberate retention before
the policy makes a file eligible.

FitBausCoreRetention logs status changes, successful deletions and failures.
The storage warning remains the fallback. A permission failure does not
trigger privilege escalation. The service may not run after process death
or while Android prevents it from starting. Age/stability are conservative
heuristics, not proof that the vendor has closed every writer; the legacy
Java/Android path APIs do not offer an atomic compare-and-remove operation.
The public API 21 Os.remove call can also remove an empty directory, so the
worker repeats the regular-file and identity checks directly before removal;
a concurrent path substitution after the final check remains a residual risk.
Do not interpret the policy as a vendor crash daemon fix or an absolute
guarantee against space exhaustion.

### NR.5A physical qualification

First record the build fingerprint and package permission from adb; do not
change the firmware or enable root. Preserve the NR.2 snapshot. On the real
console verify the FitBausCoreRetention status log and package permission.
Use an explicitly disposable test .core in an isolated unused numeric
crashlog directory, not a real crash dump; leave adequate free storage.
A small newest core should remain at normal storage. Add a second small
test core and let both age naturally for at least 30 minutes, then observe
at least two scans. Confirm the older test core is deleted and the newest
retained. Confirm unrelated sibling files, nested files and existing
tombstone hashes are unchanged. Verify service lifecycle and no unexpected
deletion in the device inventory. Do not create huge files or deliberately
fill the console. Simulate the 128 MiB limit and low-space override in
unit tests rather than by exhausting physical storage. Remove test artifacts
manually after qualification. If the fingerprint or permission gate blocks
cleanup, report PARTIAL rather than broadening the path or permissions.
Review NR.6 endurance evidence before claiming storage reliability.

## Archive-first, explicit cleanup (fallback)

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
testing. PASS is limited to warning and operator workflow behavior, plus the separately
qualified NR.5A autonomous retention policy. This does not guarantee vendor
core dump accumulation is prevented.
