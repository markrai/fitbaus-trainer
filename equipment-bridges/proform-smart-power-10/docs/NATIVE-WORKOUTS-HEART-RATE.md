# NW.2: Direct native chest strap

The operator established hardware compatibility. This slice implements direct
app connectivity and reference packet parity; the installed application still
requires physical qualification. No workout or automatic resistance is started.

On Android API 22, Settings > Pairing includes Find straps, Choose strap,
Reconnect and Disconnect / forget. Scan for advertised Heart Rate Service
0x180D for 12 seconds, bounded to 20 results. Choose a device explicitly.
The remembered address/name persist privately; a selected strap reconnects
when the service restarts. Bluetooth is never enabled automatically, no bond
is forced, and no scan runs in the background after leaving Settings.
Devices not advertising the service may not be discovered; report that
rather than guessing a sensor identity. API 22 only, optional BLE hardware;
legacy Bluetooth and Bluetooth Admin permissions limited to API 22.

The bridge service owns GATT, with serialized main-looper connection
state, generation/instance guards, discovery and CCCD subscription,
15-second setup/no-valid-packet timeouts and six delayed retries
(2,5,10,20,30,30 seconds) per consecutive failure streak. A valid packet
or explicit Reconnect resets the budget. Close and forget invalidate
readings and release GATT. Scan callbacks are instance-guarded.

The pure parser preserves the TypeScript mandatory BPM and optional
energy/RR semantics. Optional malformed data does not discard valid BPM.
13 shared TSV vectors are verified independently by the existing TS
parser and the Kotlin parser in existing CI. These are checked-in
reference cases derived from the TS tests; no automated fixture generator
yet. No HRV inference. The native evidence source uses monotonic receipt,
unique source sample ID, accepted BPM 30–250 and a 3s display freshness
window. Stale/disconnected readings are unavailable, not 0. Native
workout sampling is deferred to NW.3. Existing HTTP heart-rate reception
is unchanged; when a native strap is selected, dashboard/media/game HR
uses only that source, never silently falls back to forwarded phone HR.
Forget returns to legacy phone display. This is not resistance ownership.

Physical checks: install exact candidate on console; phone absent; scan
and explicitly choose worn strap; verify live BPM in Settings and dashboard,
unavailable after removal/disconnect, correct reconnection without
duplicated notifications, no fallback to phone while selected, forget,
service restart and restored selection, navigation through Books and
games without losing connection. Test Bluetooth off without enabling it
from the app; restore manually, use Reconnect if budget exhausted.
Record GATT status, timestamps, resource use, and no new tombstones.
Confirm legacy phone integration works when no native strap selected.
No forced firmware changes, radio resets or resistance commands. NR.6
is separate. No version bump.

NW.3 UX: reclaim the Dashboard's bottom diagnostics region for workouts;
relocate existing diagnostic rows into Settings > Diagnostics with live
refresh and retain existing telemetry tiles and critical warnings.
See NATIVE-WORKOUTS-ARCHITECTURE.md.
