# NR.2: native Wi-Fi reliability (ProForm Smart Power 10.0)

Status: source audit complete; operational mitigation and physical qualification pending.
This is not a fix to the console's vendor Android image.

## Evidence and ownership

Two retained December 14 tombstones on the Android 5.1.1 / x86
BCX10A51-V0.0.169 console have the same signature:

- Process: system_server; thread: WifiP2pService; signal: SIGABRT.
- FORTIFY_SOURCE: FD_ISSET: file descriptor < 0. Calling abort().
- Stack: __FD_ISSET_chk, wpa_ctrl_request (libwpa_client.so),
  wifi_send_command and wifi_command (libhardware_legacy.so).

These prove an invalid descriptor reached native Wi-Fi code in the Android
system process. A socket lifetime race during command execution and teardown
is a hypothesis, not a proven trigger. The December 14 RenderThread EGL_BAD_ALLOC
tombstones follow the Wi-Fi reports in the retained slot order; their causal
relationship is not established. The later December 24 sample shows successful
scans while associated and does not reproduce the failure. Neither that sample
nor the post-cleanup disk/RAM readings prove long-term network reliability.

For background, [legacy AOSP wifi.c](https://android.googlesource.com/platform/hardware/libhardware_legacy/+/e912bfd/wifi/wifi.c)
shows separate primary/secondary socket paths, command dispatch and P2P
monitor-side socket cleanup. [wpa_ctrl API](https://android.googlesource.com/platform/external/wpa_supplicant_8/+/ef0b8fa1163a4b136de5d7b88edc37b3abb73398/src/common/wpa_ctrl.h)
documents command waits and separate monitor connections. These are reference
revisions, not verified source for the installed proprietary binaries.

## FitBaus source audit

Audit base: `d0af0d6b2a230eace418339b6ef01fe4113b037c`.

- No direct WifiP2pManager, Wi-Fi Direct discovery, setWifiEnabled or active
  Wi-Fi scanning calls were found in repository code search.
- The native bridge's source manifest declares ACCESS_WIFI_STATE and
  CHANGE_WIFI_MULTICAST_STATE, not CHANGE_WIFI_STATE. Verify the actual
  installed package and merged manifest before making stronger claims.
- LoboLanDiscovery uses NsdManager DNS-SD and a bounded WifiManager multicast
  lock. This is ordinary LAN discovery, not Wi-Fi Direct discovery. Keep it
  functional. Do not disable the multicast lock as a speculative remedy.
- An application exception handler cannot recover a fatal abort in system_server.
  Normal playback recovery and EGL lifecycle hardening remain NR.4 and NR.3.

## Conservative operational mitigation

Keep the console associated with its existing infrastructure Wi-Fi network.
Do not deliberately toggle the radio as part of routine playback recovery.
Avoid unnecessary Wi-Fi Direct/Miracast use while investigating, if the
operator does not need it. These are exposure-reduction measures, not verified
fixes. No global P2P disable, package disable, hidden service commands,
supplicant edits, root, library replacement, firmware flashing or automatic
network resets are authorized here. Do not assume that removing a Wi-Fi Direct
feature declaration would disable Android's system service.

If a vendor-supported independent P2P setting is found, establish its original
value, a reversible restore procedure and a local access path before a separate
operator-approved experiment. No such setting is currently verified. Do not
change access point security, channels or bands without a controlled comparison.

## Read-only capture (Windows PowerShell)

Use the exact console serial from `adb devices -l`; never select a device by
guessing. Run from the repository root:

```powershell
.\equipment-bridges\proform-smart-power-10\scripts\native-wifi-snapshot.ps1 -Serial '<console-serial>' -Label before
```

The script verifies the console build fingerprint before collecting logs,
kernel state, processes, Wi-Fi/P2P service dumps, storage and retained
tombstones. It writes a new host-side directory under
`%LOCALAPPDATA%\FitBaus\diagnostics\native-wifi` by default and records each
command's exit code. A partial capture is not a successful qualification.
Some vendor commands may return a diagnostic error even with an exit code of
zero; inspect their content. The script does not change device state or clear logs.
No raw logs, network names, addresses or tombstones belong in Git.

When available, use an independently verified ADB transport that survives
Wi-Fi loss. Do not assume this console exposes USB ADB; if using network ADB,
a disconnected log stream is an evidence gap. In a separate terminal capture
live logcat to a host file outside the repository:

```powershell
$serial = '<console-serial>'
$log = Join-Path $env:LOCALAPPDATA ('FitBaus-wifi-live-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '.txt')
adb -s $serial logcat -v threadtime -b main -b system -b events | Tee-Object -FilePath $log
```

After an observed interruption or recovery, capture a new snapshot with
`-Label after`. Keep the live stream and both snapshots private. Compare
system_server and FitBaus PIDs, device uptime, tombstone hashes and mtimes,
Wi-Fi association, and actual audiobook behavior. A reused PID alone does
not prove continuity. A changed hash in a reused tombstone slot is new
evidence; an incomplete pull or overwritten ring is not evidence of absence.

## Physical qualification

Perform stationary, with no active resistance-changing workout and with
local access to the console and a known-good way to restore the network.
Do not interrupt a shared network without authorization. Test one variable
at a time, recording host/device timestamps, test case, observed outcome
and whether ADB remained connected.

| Case | Procedure | Expected observation |
| --- | --- | --- |
| Baseline | Observe idle and normal playback with Wi-Fi unchanged | No new matching tombstones; stable framework and app |
| App-independent | Compare idle/ordinary Android operation with FitBaus not running, if safe to stop it | Determine whether the signature can occur without FitBaus |
| Server outage | Make only the test audiobook endpoint unreachable, then restore it | Wi-Fi remains associated; no system crash; record playback behavior for NR.4 |
| Infrastructure outage | With local access, temporarily interrupt only the test AP or its radio, then restore it; leave the console radio enabled | Association and IP connectivity recover; no system_server abort |
| LOBO regression | Browse ordinary LAN LOBO services before and after network recovery | Discovery remains functional; no P2P changes needed |

Use at least three repetitions of each controlled interruption where safe.
Separate planned outages from naturally occurring failures. Stop a test
immediately if the framework restarts, the console becomes unstable or the
network cannot be restored. Preserve evidence before rebooting or cleaning.
Do not intentionally cycle the Android Wi-Fi toggle or invoke hidden P2P
commands in this phase.

NR.2 physical PASS requires complete before/after evidence, stable framework
identity/uptime, no new matching Wi-Fi or related EGL native crashes during the
test window, restored infrastructure connectivity and preserved LAN discovery.
If a test cannot be run safely or evidence is incomplete, record PARTIAL.
Any recurrence is FAIL and requires separate vendor-level investigation.
Even a PASS qualifies only the tested conditions; it does not establish a
permanent firmware fix. The independent long-duration NR.6 qualification is
still required. Do not block NR.3/NR.4 app-level work on a speculative firmware
patch.
