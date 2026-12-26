# FitBaus equipment bridge for ProForm Smart Power 10.0

Trusted-LAN Android bridge for **one** machine: the **ProForm Smart Power 10.0**
console. Native Kotlin claims the bike USB interface while stock iFIT is
stopped, authenticates when the board requires unlock, exposes Resistance /
RPM / Watts telemetry, and serves a small HTTP API on the local network.

This is an **equipment bridge**, not a stand-alone flagship product. FitBaus
Trainer is the product. This tree is intended to live under:

```text
equipment-bridges/proform-smart-power-10/
```

## Target hardware (exact)

| Item | Value |
| --- | --- |
| Console | ProForm Smart Power 10.0 only |
| Android | 5.1.1 / API 22 |
| ABI | x86 (`byt_t_crv2`) |
| Stock packages | `com.ifit.standalone` (Wolf), `com.ifit.eru`, `com.ifit.launcher` |
| Brainboard USB | VID `8508`, normal PID `2`, bootloader PID `153`, interface `0` |
| Production package | `com.fitbaus.bikebridge` (product version from repo-root `version.js`) |

**Not claimed:** generic ProForm, generic exercise bikes, other iFIT equipment,
or modern 64-bit Android consoles.

## USB ownership

Do not run this bridge and Wolf at the same time. They cannot share the USB
interface.

- **Stock mode:** `com.ifit.standalone` owns USB.
- **FitBaus mode:** stop Wolf (and ERU), then launch this app. Do not uninstall Wolf.

This app does **not** kill, disable, or uninstall stock packages. Isolation is
an operator/adb step.

## Current capabilities

Kotlin sources and Native unit tests define behavior. See
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [docs/PROTOCOL.md](docs/PROTOCOL.md).

### Trusted-LAN HTTP (`0.0.0.0:8765`)

| Method | Path | Role |
| --- | --- | --- |
| `GET` | `/health` | Listener health + connection flags |
| `GET` | `/api/v1/status` | Bridge / machine status |
| `GET` | `/api/v1/telemetry` | Observed resistance / RPM / watts |
| `POST` | `/api/v1/resistance` | Absolute integer resistance request (pairing token) |
| `POST` | `/api/v1/heartrate` | Display-only HR ingest (pairing token) |
| `POST` | `/api/v1/brightness` | Console **window** brightness (pairing token) |

Control POSTs require header `X-Fitbaus-Token` matching the 8-character token
shown on the pairing screen (`XXXX XXXX`). GET routes do not. Bind is on all
interfaces for LAN reachability. **Trusted local network only. Do not expose
to the public Internet.** Resistance control moves physical machine load.

The surface does **not** expose arbitrary USB, incline, calibration, firmware,
bootloader, relative ± resistance, ramping, or workout-control APIs.

### Resistance control

- Accepted body: absolute integer **1–15** (`ResistanceLimits`).
- Board `maxResistanceLevel` is observed **22** on this bike and is the codec
  denominator, not the HTTP window.
- Production identity uses AuthOnly: one VerifySecurity when DeviceInfo
  requires unlock. Writes are allowed only after the controller is Unlocked.
  Staging AuthOnly was qualified on two cold boots (including R3). The
  production APK has been verified on a warm controller (authentication and
  advertised control), not as production R3 or a production cold start.
- Staging WarmState (`unlockQualification=off`) skips VerifySecurity. It is a
  diagnostic / limited fallback and does not reliably write resistance from a
  cold controller.
- A transmitted write that returns `SECURITY_BLOCK` fails closed.
- HTTP 200 means the bike accepted that write (Done). It is **not** proof the
  physical bike has reached that resistance. Observed resistance comes only
  from telemetry field 2.

### Heart rate and brightness

- HR: display ingest only (30–250 BPM); never initializes USB or changes resistance.
- Brightness: Activity window percent 0–100; never bike control. Last accepted
  value is persisted and reapplied when the Bridge Activity becomes visible.

## Security boundary

| Fact | |
| --- | --- |
| Control POST auth | Pairing token (`X-Fitbaus-Token`) |
| GET telemetry/status | Unauthenticated on the trusted LAN |
| Intended network | Trusted LAN only |
| Public Internet | **Must not** be exposed |
| Resistance POST | Physical-machine action |

## Repository layout

- `native/` — production Kotlin Bike Bridge (protocol, host, USB probe)
- `docs/` — architecture, protocol, Freestyle diagnostic, retired-host note
- `scripts/` — operator helpers (APK identity, bounded resistance actuation)

For Android 5.1.1 Wi-Fi framework crash triage and a read-only evidence capture,
see [NR.2 native Wi-Fi reliability](docs/NATIVE-WIFI-RELIABILITY.md).
For storage warning thresholds and safe core-dump retention, see
[NR.5 native storage safeguards](docs/NATIVE-STORAGE-RELIABILITY.md).
For the combined release gate, use [NR.6 physical qualification](docs/NATIVE-RELIABILITY-QUALIFICATION.md).

The selective native cardio migration is specified in [NW.0 Native Workouts architecture](docs/NATIVE-WORKOUTS-ARCHITECTURE.md) and its [parity plan](docs/NATIVE-WORKOUTS-PARITY.md). The [NW.3A dashboard layout](docs/NATIVE-WORKOUTS-DASHBOARD.md) moves diagnostics into Settings and prepares the native workout region. The [NW.3B Freestyle guide](docs/NATIVE-WORKOUTS-FREESTYLE.md) describes local recording, workout history and qualification. The [NW.4A catalog guide](docs/NATIVE-WORKOUTS-CATALOG.md) describes the generated structured workout catalog and reference checks. The [NW.4B structured execution guide](docs/NATIVE-WORKOUTS-STRUCTURED.md) covers frozen plans, lifecycle and manual-resistance execution. The [NW.4C.1 cue and aerobic review guide](docs/NATIVE-WORKOUTS-CUES.md) describes visual phase cues and the approved bike aerobic definitions. The [NW.5A guidance guide](docs/NATIVE-WORKOUTS-GUIDANCE.md) describes baseline decision parity and the separate advisory/activation gates. The [NW.5B advisory guide](docs/NATIVE-WORKOUTS-ADVISORY.md) describes live evidence admission and console qualification. The [NW.5C.0 manual hold guide](docs/NATIVE-WORKOUTS-MANUAL-HOLD.md) describes opt-in rider resistance retention and zero-reset qualification.

Arcade lives in `equipment-bridges/shared/arcade/` and is linked from Native.
It does not own USB or resistance.

## Arcade games

The console title bar has a DASHBOARD tab and five game tabs: BRICKS, MATH,
FLAK RUN, TRAIL RIDE and BIKETRIS. The game tabs sit in a horizontal scroller
that only uses the space between the FITBAUS title and the settings gear, so
the gear always stays visible. The exercise HUD (RPM, watts, resistance, HR)
stays above every game. Games only **read** cadence telemetry. They never send
resistance, change workouts or bike modes, or touch the USB session, and
switching games never restarts the bridge service. Only one camera pipeline
runs at a time.

### TRAIL RIDE

A first-person mountain-bike ride through an endless forest. The trail
winds procedurally and gets gradually harder (sharper bends, then tree
gates and slaloms).

- **Steer with your head.** Look at the screen and hold still for about a
  second while it centers, then lean your head slightly left or right. The
  bike moves toward that side at a limited speed. Holding your head still
  does **not** follow the bends: you steer through every curve.
- **Pedal to ride.** The world only moves while fresh RPM shows you
  pedaling (20 RPM or more). Speed varies modestly with cadence (about
  40-100 RPM); a faster baseline is never required. If you stop, the game
  shows `PEDAL TO RIDE` and waits.
- **Stay on the trail and miss the trees.** Riding past the trail edge for
  about 0.3 s, hitting a trunk or rock, or falling into a ditch is a crash:
  a short pause, a slow restart and two seconds of protection, then the ride
  carries on. There is no game over; the HUD counts your crashes.
  Orange edges and `STEER LEFT` / `STEER RIGHT` warn you near the edge.
- **Jump ditches with a pedal surge.** Ditches span the whole trail, marked
  by orange flags; steering cannot avoid them. When `SURGE NOW!` appears
  (about 1.7 s before the ditch), pedal clearly faster: by default 12 RPM
  above your current steady pace. The game keeps re-learning that pace
  whenever you hold a cadence steady (within about ±3 RPM for 2 s), faster
  or slower than before. The surge must climb there within about 2 s (a slow
  drift in cadence is not a surge) and be confirmed by fresh samples (about
  0.5-0.75 s), and the jump only counts if it is confirmed between 1.25 s and
  0.12 s before the ditch. A surge that is too early or too late fails.
  Each jump needs a new surge: after one, hold any steady pace for about 2 s
  to rearm (`STABILIZE PACE` on the meter). You never have to slow down, and
  holding a fast cadence never jumps again by itself.
- **Holds.** Starting the camera, a lost face, missing or stale bike data,
  stopping pedaling, and the first ~3 s while it learns your pace all
  freeze the game; nothing advances and no life is lost while held. After
  the face returns it waits about 0.6 s for a stable view.
- **Score.** Points for distance, each obstacle passed, each ditch cleared
  (+150) and each new level. The ride is endless; scores are session-only.
  `Restart ride now` in the developer options starts a fresh ride.

**Developer options** (long-press the TRAIL RIDE tab):

| Option | Effect |
| --- | --- |
| Face 10 Hz / 15 Hz | Face tracker preset. TRAIL RIDE keeps its own preference, separate from FLAK RUN. Default 10 Hz, 1 thread. |
| Head sensitivity | Low / Medium / High / Very high steering gain. |
| Jump surge threshold | +8 to +18 RPM above the current steady-pace baseline (default +12). |
| Recenter head now | Re-learns the neutral head position. |
| Ditch timing guide | Draws the takeoff window on the trail. |
| World seed | Random each ride, or a fixed seed for reproducible layouts (restarts). |
| Simulated cadence | Developer-only fake RPM with an on-screen `SIMULATED SURGE` button. The HUD is labeled `SIMULATED`, and simulated input never reaches the bike. |
| Restart ride now | Starts a new ride. |
| Diagnostics overlay | Shared with the other games. Shows face age and x, steering target vs rider x, trail center and lateral error, RPM age, detector state, armed, baseline/threshold, current pace and spread, steady progress, pending confirmations, time since the last near-baseline sample and boost, jump state and time to the next ditch, last crash reason, frame/update/draw timings, sprite count, memory and world sizes. |

TRAIL RIDE has not yet been qualified on the physical console. Use the
diagnostics overlay (frame, update and draw p50/p90) with face tracking
active to confirm it holds about 30 FPS on the Atom Z3735G.

### BIKETRIS

A falling-block puzzle on a 10x20 board (two hidden rows above it). Bike
telemetry is only shown in the HUD; pieces fall whether or not you pedal.

- **Move with your head.** The same mirrored face x as BRICKS (camera
  columns 30-70 % span the whole board) maps to the piece's leftmost
  occupied column across `0 .. 10 - width`, so the piece always stays on the
  board. A column change needs the head to pass the midpoint between columns
  by 0.2 columns (hysteresis), and the piece slides one column at a time at
  most every 60 ms, stopping at walls and settled blocks.
- **Wave to rotate.** One deliberate sideways wave, in either direction,
  rotates the piece 90° clockwise once (`ROTATE` with a check mark confirms
  it). Wave beside the face, at shoulder height or across the chest, with
  either hand, while pedaling. Waving continuously rotates only once; pause
  the arm briefly (about 0.2 s) after the cooldown (default 650 ms) to wave
  again. Pedaling and the rest of the scene do not need to be still.
- **Pieces and rules.** All seven pieces, a seeded seven-piece bag, a next
  piece preview and a ghost outline of the landing position. Rotation follows the standard
  rotation-system states and wall-kick tables (five tests per turn; O does
  not kick). Gravity starts at 800 ms per row and gets 12 % faster per level
  (minimum 150 ms); a level is 10 lines. A landed piece locks after 0.5 s;
  moving or rotating resets that delay at most 12 times. Full rows clear
  together. Score: 100 / 300 / 500 / 800 for 1-4 lines, times the level.
  The game ends when a new piece cannot spawn.
- **Holds.** A lost face keeps the piece falling (without sideways moves) for
  0.6 s, then everything pauses until the face has been stable again for
  0.6 s.
- **Touch fallback.** Drag across the board to move; tap the large `ROTATE`
  button to rotate (no drag needed). When the face is not being tracked
  (camera unavailable or starting, or no face found), any drag, board tap or
  `ROTATE` tap starts touch play: the game keeps running with no finger down
  until it ends, you leave BIKETRIS, the game restarts, or a face has been
  tracked steadily for 0.6 s, which hands control back to the head without a
  pause. While the face is tracked, a finger only overrides the head while
  it is down. `PLAY AGAIN` appears only after game over and keeps touch play
  going in the new game.

The wave detector uses no model. It reuses the Face session's NV21 frames on
the camera thread, about 15 observations per second:

1. The Y plane is sampled into a 64x48 grid (four pixels per cell) in player
   space and compared with the previous observation after correcting for a
   global gain change.
2. A compact box around the tracked head (face box plus margins, widened by
   the head's recent sideways travel) is ignored. Everything beside, above
   and below it is analysed, including the shoulders and chest.
3. Changed cells are joined into regions. Each region is block-matched
   against the previous grid over its changed cells only, so static
   background never votes; large regions are matched in 8x8-cell blocks and
   regrouped by similar motion, so a waving hand is separated from a torso
   moving with the head.
4. Each region's sideways shift is taken relative to the head: motion along
   with the head is discounted, motion against it is not.
5. A wave is one region moving one way, mostly sideways, until it has
   travelled 14 % of the frame width (Medium) within 650 ms over at least two
   observations. One weaker opposite reading inside a wave is ignored.
6. After a wave the detector rearms only when sideways motion has stayed
   below a release level for 180 ms and the cooldown has passed. That level
   follows a slow baseline of background sideways motion, so pedaling,
   clothing and flicker do not hold it unarmed; a continuously waving arm
   does. Whole-frame changes and camera gaps also wait for that release.

It recognises motion, not hands. Thresholds come from synthetic tests and have
not been tuned on the console. Very fast flicks (a quarter-turn of the forearm
in under about 200 ms) are not reliably detected in those tests.

**Developer options** (long-press the BIKETRIS tab):

| Option | Effect |
| --- | --- |
| Face 10 Hz / 15 Hz | Face tracker preset. BIKETRIS keeps its own preference. Default 10 Hz, 1 thread. |
| Head sensitivity | Low / Medium / High / Very high gain around the centre. |
| Wave rotation | On / off, to compare with touch-only rotation. |
| Wave sensitivity | Low / Medium / High: minimum sideways travel 16 / 14 / 11 % of the frame width and onset speed; Low also ignores smaller brightness changes. |
| Wave cooldown | 500 / 650 / 800 / 1000 ms. |
| Simulate one wave rotation event | Publishes a labeled simulated event through the same one-shot channel. |
| Restart game now | Starts a new game. |
| Diagnostics overlay | Shared with the other games. Text: camera state, face rate, age and x, mapped target column; wave state, what the last observation saw (`None` no eligible motion, `Unexplained`, `Lateral`, `WithHead`, `Vertical`, `Broad`, `Global`, `Stale`), sideways speed against the onset / release levels and baseline, direction and travel against the threshold, head speed; the event pipeline (detected, rejected with the last reason, ignored while rearming, published / refused, consumed, discarded, rotated, blocked by a collision); motion p50/p90 ms and frame/update/draw timings. A 64x48 heatmap in the lower left shows changed cells, the ignored head box (blue), moving regions (orange), the tracked region (green box) and an arrow for its direction and travel. |

BIKETRIS has not yet been qualified on the physical console.

**Wave acceptance on the console** (diagnostics overlay on, pedaling at a
normal cadence, head free to move):

| # | Trial | Pass |
| --- | --- | --- |
| 1 | Five deliberate waves beside the face | at least 4 rotations |
| 2 | Five waves at shoulder height | at least 4 |
| 3 | Five waves across the upper chest | at least 4 |
| 4 | Five waves with the opposite hand | at least 4 |
| 5 | One minute of pedaling without waving | no rotation |
| 6 | Head-only steering left and right, no waving | no rotation |
| 7 | Two separate waves with a normal pause between them | two rotations |
| 8 | One continuous back-and-forth wave for 3 s | exactly one rotation |

For each trial, record from the overlay: `detected` (the detector accepted a
wave), `published`, `consumed`, `rotated` and `blocked`. A wave that never
reaches `detected` is a detection miss: note the `signal` and `last reject`
shown during the attempt and whether the green region box followed the hand.
`ignored while rearming` rising means the detector had not released. A
`discarded` count means the game was not live (face lost too long) or the
wave predated the current piece. `blocked` means the piece could not rotate
there and is not a detection failure. Targets: at least 80 % detection (goal
90 % after tuning), no unintended rotations, no repeated rotation from one
continuous wave, no visible change to head steering or frame rate (frame p90
in the overlay).

## YouTube tab

A **YouTube** tab follows the game tabs. It browses trending and search
results and plays public videos natively in the console app (ExoPlayer
2.19.1 with SkyTube's NewPipeExtractor fork; no WebView, no external app).
It is a media mode, not a game: it never starts the arcade camera or clock,
never touches the Bridge service, USB or resistance, and releases its player
whenever the tab is left or the activity pauses. Quality defaults to 360p
(240p / 480p selectable). The YouTube code is partly adapted from SkyTube
(GPL-3.0); see `native/bridge-app/third-party/YOUTUBE-NOTICE`,
[docs/YOUTUBE-INTEGRATION.md](docs/YOUTUBE-INTEGRATION.md) and
[docs/YOUTUBE-QUALIFICATION.md](docs/YOUTUBE-QUALIFICATION.md).

## Build and test

JDK **21**, Android SDK Platform **34**, NDK **26.1.10909125**, CMake **3.22.1**.
A local Android SDK is required (`native/local.properties` `sdk.dir=...`).

```powershell
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-21.0.11.10-hotspot"
cd native
.\gradlew.bat :equipment-protocol:test :workout-core:test :bridge-app:testReleaseUnitTest :equipment-usb-probe:testDebugUnitTest :arcade:testDebugUnitTest
.\gradlew.bat :bridge-app:assembleRelease -PbridgeIdentity=production
```

Production assemble refuses `-PunlockQualification=auth` or `lockout`. Staging:

```powershell
.\gradlew.bat :bridge-app:assembleDebug
```

produces `com.fitbaus.bikebridge.native` (WarmState when unlockQualification=off:
skips VerifySecurity; not a reliable cold-controller control path).

`versionName` / `versionCode` and HTTP `bridgeVersion` come from repository-root
`version.js`. Independent Gradle builds read that file via
`rootProject.file("../../../version.js")`; they do not need npm first. The USB
probe keeps a separate tooling version. See [VERSIONING.md](../../VERSIONING.md).

Staging **release** APKs are unsigned and not normally installable. Staging
**debug** APKs are debug-signed. Production assemble still requires
`bikebridge.signing.*` and refuses staging qualification flags. A CI-packaged
production APK is not physical-device qualification. `adb install -r` needs the
same certificate as the installed app.

CI runs the same Native unit tests. It does not sign, deploy, or talk to a bike.

### Operator isolation (not in-app)

```text
adb -s <console>:5555 shell "am force-stop com.ifit.standalone; am force-stop com.ifit.eru"
adb -s <console>:5555 shell monkey -p com.fitbaus.bikebridge -c android.intent.category.LAUNCHER 1
```

Install with `adb install -r` so pairing data is preserved. Signing must match
the already-installed production certificate. Keystores are not in Git.

## License

FitBaus-owned source in this component is intended to be distributed under the
parent FitBaus Trainer repository’s **AGPL-3.0-only** license. STRIDE
Apache-2.0 attribution is in `native/equipment-protocol/NOTICE`. Do not commit
proprietary vendor runtimes or signing keys.
