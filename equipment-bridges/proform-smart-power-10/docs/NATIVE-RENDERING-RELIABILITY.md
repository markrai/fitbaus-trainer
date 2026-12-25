# NR.3: rendering allocation resilience

Two December 14 native crash reports identify FitBaus RenderThread in
libhwui.so with EGL_BAD_ALLOC (12291). They alternate in retained slot order
with Android WifiP2pService crashes. Causation is unknown. A later normal
RAM snapshot cannot establish GPU allocation availability at the crash time.

This phase reduces two identifiable allocation risks without changing
hardware acceleration, video surface selection, gameplay or firmware.
YouTube thumbnail decoding now bounds both dimensions before decoding and
checks the resulting bitmap; normal width-based sampling is preserved.
The existing audiobook cover fetcher already bounds its decoded dimensions.
Both thumbnail caches release cached references on Android low-memory
callbacks; visible images are not recycled, cleared or reloaded by the callback.

Ghoul Run's whole-maze cached ARGB layer is limited to a 2048-pixel edge
and 8 MiB. Oversized layers use the existing direct tile drawing path.
An allocation failure suppresses repeated attempts at that size until
a different size is successfully allocated. Old map layers are released
by dropping references, not recycling a bitmap potentially still held by
the hardware renderer. The fallback may cost more CPU per frame; its
physical performance and visual parity must be checked on the Atom console.

These are preventive allocation bounds, not a repair of Android HWUI or
the vendor EGL driver. A native fatal assertion is not catchable by Kotlin
exception handling. No global software rendering, app restart loop,
automatic Wi-Fi reset or system property change is included.

## Qualification on Android 5.1.1

Use the NR.2 before/after snapshot and independent live log capture where
available. Preserve tombstone hashes, system_server and app identity and
uptime. Test stationary:

- Browse and scroll YouTube and audiobook covers; return to each tab
  repeatedly and verify image quality, thumbnail binding and responsiveness.
- Switch between media, dashboard and games, pause/resume and reopen the
  Activity; verify video, floating playback and game rendering.
- Exercise Ghoul Run at small and large maze sizes, map rotations and zoom
  levels; compare map completeness, visual alignment and frame timing.
  Confirm the direct-draw fallback remains playable when the layer exceeds
  the budget. Compare diagnostics overlay p50/p90 against the pre-change APK.
- Observe natural Wi-Fi reconnection and the safe NR.2 infrastructure outage
  procedure; compare framework/app continuity and new EGL tombstones.

CI verifies pure allocation policy tests, not the vendor renderer. Physical
PASS requires no new matching native crashes in the tested window, correct
rendering and acceptable game responsiveness relative to the baseline.
Incomplete evidence is PARTIAL; a recurrence or rendering regression is FAIL.
Long-duration qualification remains NR.6.
