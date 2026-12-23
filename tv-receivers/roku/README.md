# FitBaus Audiobooks: Roku receiver

Roku-first physical feasibility. This is not an audiobook player and is not yet connected to Fitbaus Trainer or Transcriber. It uses only synthetic display data, with no credentials, real audiobook excerpts, screen mirroring, audio streaming, or cloud service. The native SceneGraph UI uses Fitbaus colors, large centered narration, summary, progress and connection status.

## Run on a Windows computer on the same LAN

From the trainer repository root:

```powershell
Get-NetIPAddress -AddressFamily IPv4 | Format-Table InterfaceAlias,IPAddress
python tv-receivers/roku/demo.py demo --host 192.168.1.10
```

Replace the example address with the computer's actual private LAN IPv4 address, not the Roku address. The script builds `deploy/roku-readalong-demo.zip` and starts a standard-library HTTP fixture server bound to the selected interface on TCP 8765. Keep that terminal open. If Windows Firewall blocks it, allow inbound TCP 8765 only on the private network and remove the temporary rule after testing. Do not forward the port on your router. The endpoint contains synthetic data only.

Open the Roku Development Application Installer at the TV's IP address in your browser, sign in as `rokudev` with your existing developer password, and upload the generated ZIP using Install (or Replace if an app is already sideloaded). Replacing removes the previous sideloaded app; do not replace it if you need to retain it. No password is stored by our code. The Roku development installer should launch the app. Open the app manually if needed; no ECP automation.

## Physical acceptance

- The 16:9 screen is readable, with no clipped narration or overscan.
- Four demonstration cues change about every six seconds.
- At 24 seconds the display pauses for eight seconds, then seeks back to the first cue; the clock and progress follow the fixture.
- Stop the server with Ctrl+C. The receiver clears the old text and shows a disconnected status. Restart using the same address and port with `python tv-receivers/roku/demo.py serve --host YOUR_LAN_IP`; the receiver resumes without relaunching.
- Back exits normally. Record TV model, Roku OS version, any errors and a photo if useful.

Python-only fixture/package tests:

```powershell
python -m unittest discover -s tv-receivers/roku -p test_demo.py
```

The tests do not compile BrightScript or exercise a Roku device. Physical acceptance is required before integration. Next, attach the receiver to the authenticated live narration display session using a scoped read-only capability, with a transport suitable for the paired device and no raw audiobook service credentials. Do not extend the unauthenticated HTTP fixture to private narration. Launch manually initially; Roku's external-control restrictions make third-party ECP launching unsuitable as a product dependency.

Official sideload guide: https://developer.roku.com/dev/docs/developer-setup

## Live receiver (R.2B)

Requires Transcriber with display_discovery_api and an updated paired Trainer bike build. From the Trainer repository root on Windows, run:

```powershell
.\generate-roku.bat
```

The launcher offers to upload the generated ZIP directly to the Roku. Press Enter to accept, enter the TV's private IPv4 address (the last successful address is remembered), and enter the developer password at the hidden prompt. The developer username is `rokudev`. Installation replaces any existing sideloaded development app on that TV. Developer mode and the installer must already be enabled. Only the TV IP is saved in the ignored `deploy/roku-install.json`; the password is not saved or passed on the command line. HTTP Digest is not TLS, so use only a trusted LAN. The upload uses the same `/plugin_install` endpoint as Roku's developer Makefile, without a proxy or redirects, and requires an explicit Install Success response rather than just HTTP 200. If upload fails or the response is ambiguous, the ZIP remains available for manual installation. The script does not retry ambiguous installations or delete an existing app separately.

To generate without any upload prompt, run:

```powershell
.\generate-roku.bat --zip-only
```

On Linux use `python3 tv-receivers/roku/live.py --upload-prompt` for the same workflow. Direct Python invocation without that option remains ZIP-only.

If `deploy/roku-readalong-live.zip` already exists, the generator reuses its server origin and private receiver identity automatically. On a fresh setup it asks for the exact configured Transcriber origin, not the TV IP, and confirmation if using trusted private LAN HTTP. For HTTPS use the trusted certificate hostname. Keep the previous ZIP private and retain it for subsequent rebuilds. An explicit server argument changes the configuration and generates a new receiver identity. Example:

```powershell
.\generate-roku.bat --server http://192.168.1.10:8765 --allow-cleartext
```

Replace the example host with VEGA's actual Transcriber origin. If skipping automatic installation, upload deploy/roku-readalong-live.zip to the development installer. Keep the credential-bearing ZIP private; argument-free rebuilding preserves the receiver identity. On Linux use python3 tv-receivers/roku/live.py with the same options. No Python server remains running. Launch the receiver on the Roku. It displays a nonsecret identifier while waiting. Open an audiobook on the bike; the TV button discovers active receivers automatically and shows the matching Roku label. Tap that label to share; if multiple displays are present select the correct one. Tap TV · Stop to stop. No separate login or pairing code. The TV uses the private receiver capability; the bike uses its existing paired Transcriber connection. Discovery cannot authenticate a physical Roku on an untrusted network. Use only on the trusted LAN; HTTP sends narration and receiver credentials without encryption. Do not expose the service to public networks or configure redirects. Roku HTTPS certificate validation uses the platform trust store; physical TLS and redirect behavior need qualification.

The first live version shows the active plain-text cue and an already-available section summary (no additional summary requests). No STEM images or additional playback controls. Stop or leave a book, switch accounts, or disconnect to end sharing. Receiver status clears stale content; one-second polling/publishing plus network latency means cue transitions are not frame-perfect. Run the fixture and packaging tests using python -m unittest discover -s tv-receivers/roku -p "test_*.py". Physical integration is pending.

## Narration font size

Press Up on the Roku remote to enlarge the narration, or Down to reduce it. Four native system-font levels are available: Large (the original minimum), Extra Large, Ultra Large and Largest. The size is saved in the receiver's local Roku registry and restored on launch; no network request or account is involved. Remote font controls do not change the summary or header sizes. Normal Back navigation remains available. The receiver keeps the selected font size and allows browsing long passages within the narration viewport. Press Left or Right to scroll through an overflowing passage without seeking or changing audio playback. Short cues stay centered. An incoming distinct timed cue or font change starts at the top; repeated frames of the same cue retain the current reading position.

Full 1200-character source transport requires the Transcriber long-passage capability and an updated Trainer sender. Older servers/receivers retain the existing bounded frame protocol. Test a 636-character and a maximum-length source cue, including multibyte text, at every font level. Verify the last line can be reached, reverse navigation works, the summary stays outside the clipped narration viewport, and repeated frames do not move the scroll offset. Test pause, resume, seek, cue changes, reconnection, and legacy deployment compatibility. No synthetic timing is added.

Physical qualification: with the receiver open, verify all four levels in both directions, no change past either limit, correct wrapping with representative long cues, and no reset when a new frame arrives. Exit with Back and reopen, then reboot Roku and reopen to verify persistence. Check that the original minimum is identical to the previous build and that playback/display relay behavior is unchanged. Sideload replacement or registry clearing may reset stored preferences. This change needs only a new receiver ZIP; no Trainer APK or Transcriber deployment change.

## Automatic keep-awake

Read Along TV keeps the Roku screen awake during a fresh, validated playing or buffering session. It uses the native SceneGraph Video node's `disableScreenSaver` field, with no media content or playback assigned to this node. The receiver never simulates remote keypresses, changes the system screensaver setting, or streams dummy audio/video. The setting is released on pause, stop, invalid/unavailable frames, waiting or disconnection. A 12-second scene watchdog releases suppression and clears stale text if active frame notifications cease entirely. Fresh active frames renew that deadline. Leaving the receiver destroys the app-scoped node. The synthetic demo also exercises active/pause transitions.

This is enabled automatically; it requires no user configuration. See https://developer.roku.com/dev/docs/video for the native field. Roku documents the field but does not explicitly guarantee its effect on an unloaded Video node on every OS/device, so physical acceptance is required. Do not mark the feature qualified on packaging tests alone.

Physical acceptance with a nonzero Roku screensaver wait time: play an audiobook for longer than that interval without touching the remote; verify narration stays visible. Pause and leave the receiver untouched for the configured interval; verify the system screensaver is allowed. Repeat after resuming, after stopping sharing, after disconnecting Transcriber, and after leaving the app. Confirm reconnecting restores suppression only for active playback. Test with the original audio path and confirm no extra audio/video starts. Record Roku model/OS and wait time, including any power-saving behavior separately. No changes to the system timeout are required. If the native field is ineffective without media playback, record the platform limitation rather than introducing a fake playback workaround.

## Automatic summary fit

The bottom summary remains centered in its original 980 × 110 HD-coordinate area, with MediumSystemFont as the maximum effective font size. The label has no height or line-count limit during native text measurement. If the complete wrapped text exceeds the available height, a bounded eight-step search chooses a smaller uniform scale and reflows the text using a wider local label; the final measured height is checked again and the scale reduced further if needed. This also handles unusually newline-heavy text without an arbitrary minimum font size. Shorter summaries restore the original scale and width. Unchanged summary text does not trigger repeated layout work on each frame. Narration, header, footer, summary color, remote controls and relay payload are unchanged.

Physical acceptance: compare a short summary to the previous release, then display a long summary whose last words were previously clipped. Verify all received text is visible, centered, and stays inside the original summary area without overlapping narration or status. Include wrapped long words, explicit line breaks, a long-to-short transition, repeated identical frames and a disconnect/reconnect. Test at the target Roku resolution. The Python package test checks the unbounded label configuration; it cannot verify native font metrics, actual layout or rendering. The existing relay summary length limit is unchanged, so the receiver cannot restore text already truncated upstream.

## OK: play and pause

When an updated bike is actively sharing a book through a Transcriber supporting display_playback_control_api, pressing OK (Select) on the Roku remote pauses or resumes actual playback on the bike. The TV remains a synchronized display and does not play the audio itself. The bike remains authoritative; the remote requests the opposite of the last observed playback intent (buffering counts as playing), not an unconditional toggle. A held button is processed once until release. The receiver sends at most one latest pending request, without retrying ambiguous POSTs. The relay rejects stale sessions/epochs and expires commands after three seconds; the bike also rejects stale responses and changed local playback identities/intents. Old components continue to display narration but do not enable control. No separate credentials or setup are needed beyond choosing the receiver on the bike.

Physical acceptance requires upgraded Transcriber, bike APK and Roku receiver. Press OK during actual playback and confirm bike audio stops, cue and clock freeze and the screen saver is allowed; press OK again and confirm audio resumes, clock advances and keep-awake is restored. Verify long press, rapid repeat, simultaneous bike controls, buffering, stop/share replacement, disconnect/reconnect, old server compatibility, and ordinary Up/Down/Back. No claim of hardware qualification from package tests.

## Native Roku audio clock (R.3B)

The receiver now contains a native, initially muted Audio node. It advertises audio support using the existing poll, but will only load audio after a selected, authenticated display session receives an explicit generation-bound audio command from an updated publisher. The URL is derived exclusively from the configured relay origin, session and validated track index. The existing receiver bearer is supplied via media metadata; no Audiobookshelf credential or third-party URL is received. MP3, MP4 audio, FLAC and AAC ADTS are the initial declared formats; device/codec and non-1x playback qualification are separate. Audio remains muted during initial load and seek until the native position is close to the requested position. Pause/resume on the same seek revision uses the native player. Explicit seek/track changes stop and reload; a paused unloaded cursor does not decode audio. Position/state reports reflect the native clock when playing/paused, the requested logical cursor when paused before loading, and the final captured position for a stop. A six-second independent timer stops and mutes audio if fresh valid commands cease, including when the network Task stalls; an expired generation cannot restart automatically. Any invalid/waiting frame or existing display watchdog also stops playback. The normal remote and narration screen remain unchanged.

The companion Transcriber R.3B contract is required for explicit audio commands. Existing bike publishers do not send these commands; this package alone does not enable audio handoff. The next client integration must pause the bike before commanding playing, update narration and Audiobookshelf progress from confirmed reports, and wait for stopped acknowledgement before resuming bike audio. Physical qualification must cover nonzero starting positions, absence of audible pre-seek playback, actual pause/seek/resume/finish/stop, token headers and range behavior, expired/invalid commands, loss of relay and recovery, and unchanged ordinary narration. Packaging tests do not exercise the native media engine.

## Automatic audio handoff (R.3C)

Select the Roku with the existing TV button while listening. The bike verifies the current source, exact track IDs and timeline, supported direct-play formats and a fresh audio-capable receiver before starting a sharing session. It then pauses and mutes the local ExoPlayer before the first remote audio command. There is no text-only projection choice or additional audio toggle. The native Roku position/state report drives the bike's clock, narration and existing Audiobookshelf progress session. Bike and Roku play/pause, bike seek and track transitions use the same remote command stream. TV · Stop sends a stopped command and waits for the matching acknowledgement before returning the last reported cursor and play intent to the bike. On ambiguous failure or disconnect, the bike remains paused and requires an explicit Play after a conservative 20-second holdoff; it never automatically resumes on an unconfirmed stop. Closing/replacing a book while remote similarly blocks local autoplay during the holdoff. This is a conservative application timer, not proof of physical audio cessation under arbitrary failures. The Roku independently mutes and stops when its six-second command watchdog expires. The relay grant is renewed every 30 seconds while the same display session is active. Source credentials stay on the bike/relay, not Roku. Updates to all three components are required.

Initial compatibility is MP3, MP4/M4A/M4B, FLAC and AAC ADTS at 1×, subject to native codec/seek support. The rate control is disabled during projection; a non-1× or unsupported book cannot initiate projection, and the normal local player is untouched. No codec guessing for unknown types, transcoding or fallback to text-only projection. Exact timing and file-ID mismatch blocks handoff. Physical qualification must verify a nonzero start, no simultaneous audio, pause/resume from both remotes, seek and multi-track transitions, stop while playing/paused/loading, progress sync and narration alignment, network loss including buffered audio, reconnect, book/account replacement, end-of-book, 1× eligibility, unsupported formats, and no ordinary local playback regression. CI tests model command and manifest boundaries; they do not run the hardware audio renderer.

## Leaving the Books screen

Android Back first exits Read Along fullscreen, then returns to the Trainer dashboard through the normal Books minimization path. Dashboard and game navigation preserve the same established book, display session, native Roku audio clock and existing floating player. Opening Books again restores that player rather than reconnecting. Use TV · Stop for an intentional audio handback. The existing explicit book-close, account change, conflicting media-provider switch, host pause/destruction and connection-failure safety behavior remains unchanged. Physical regression: project an audiobook, press Android Back to the dashboard, remain there for at least 30 seconds, use Roku OK to pause/resume, enter a game and restore Books; verify uninterrupted sharing and no local audio, then use TV · Stop. Repeat with initially paused playback and fullscreen Back. No receiver or Transcriber update is needed for this navigation change.

## Roku home-screen artwork

The receiver bundles the FitBaus Audiobooks wordmark on solid black in `images/channel-icon-hd.png` (290 × 218) and `images/channel-icon-fhd.png` (540 × 405), referenced by the Roku manifest. Both demo and live packages include the artwork. Rebuild and sideload with `generate-roku.bat` to update the tile; the existing receiver identity is retained by the argument-free generator. The package test verifies both PNG dimensions and manifest paths. Actual home-screen rendering requires verification on the TV. No playback, bike APK or Transcriber changes are required.

## Local narration synchronization (R.4)

With a Transcriber advertising display_timed_cues_api, the bike adds up to 12 timestamped cues from the existing transcript cache to its ordinary display frames, looking approximately one second behind and up to 30 seconds ahead of the last confirmed track-local position (or the requested cursor on a new seek). The next cached transcript window may supply upcoming cues. Remote transcript revision must match the audio grant; local transcript fallback uses the same local document as the bike. The packet is bound to the audio track and seek revision, clips cues at track boundaries, and fits the existing 4096-byte publish and bounded response budgets. Dense or very long cues can shorten the lookahead. Roku selects the cue using its native position sampled by the existing 250 ms audio timer; start inclusive, end exclusive, no extrapolation or fixed offset. Missing, expired, mismatched or unready cues show an ellipsis instead of stale text; pause holds the confirmed cue and seek invalidates previous timing. The bike's narration and authoritative progress path are unchanged. Legacy servers and receivers retain the old snapshot behavior. Summary and clock remain relayed snapshots. Physical acceptance: verify cue boundaries at a nonzero start, normal speech, pause/resume, forward/back seek, transcript-window and track boundaries, missing data, Unicode, and dashboard navigation. Compare actual audible/visible timing against the prior version; native position sampling resolution and output/render latency still require physical measurement.

## Book cover and progress percentage

The Roku app and waiting screen are named FitBaus Audiobooks. The live header shows the granted audiobook's cover in a 68 × 100 HD-coordinate portrait area, with aspect ratio preserved; title and author shift right, and the upper-right clock, narration and summary coordinates remain unchanged. A dedicated BookCoverReader Task downloads the session-scoped image with the existing receiver bearer using roUrlTransfer, then passes a validated local temporary JPEG/PNG path to the Poster. It checks HTTP status, media type and the 256 KiB limit, tries at most three times per session request, and logs only status/attempt or decode failure to the developer console. Session and request serial fences prevent late artwork from a previous book; temporary files are removed on replacement/clear. Missing or failed artwork is nonfatal and restores the full header width; an old relay simply omits cover_available. No added work in the frame or audio loop, bike publisher fields or permissions.

The bottom progress bar replicates the bike's BooksProgressThumb: a thin mustard track with dark gray remainder and a 40-HD-pixel mustard circle centered on the exact fill endpoint. The black bold label displays the whole percentage, truncated rather than rounded, including 0% and 100%. The circle is hidden while waiting and stays within the screen margins at either endpoint. This is presentation of existing reported progress, not a change to playback timing.

Physical acceptance: check the home tile name, actual cover aspect ratio and long title/author, missing cover/old relay, changing books without stale artwork, percentage at 0%, 50% and 100%, and existing audio/narration synchronization. Merge and redeploy the companion Transcriber cover endpoint and reinstall the receiver. No bike APK change. The packaging test checks layout and wiring, not hardware rendering or native image authentication.

## Seeking without dropping the TV session

A new seek within the currently playing track uses the native Audio.seek field, in seconds, including zero. The receiver mutes and reports loading while waiting for an actual nonnegative playing position near the requested target. A same-track seek that cannot be confirmed within six seconds (or reports a terminal state for at least one second) falls back once to reopening the granted audio within the same display session. Reopening at zero leaves PlayStart at its default. Starting/seeking transitions no longer interpret a transient stopped/finished state from the previous playback as a terminal failure; they remain bounded by the existing 20-second startup deadline, with error after a two-second startup grace. The receiver still fails closed on a genuine unrecoverable playback error and the six-second command lease remains unchanged. Session, track and generation fencing, explicit stop, local-audio exclusion and timed narration selection are unchanged. Only the Roku package needs updating. Physical qualification: while playing mid-book, drag to zero, then forward/back, repeat rapidly, pause/seek/resume, cross a track boundary, and stop TV. Check that the TV session stays connected, no old-position audio becomes audible, and narration aligns with the new position. Test code asserts source wiring and ordering, not firmware runtime behavior.

## Rolling summary during TV projection

An active TV audio handoff is a second consumer of the existing bike section-summary pipeline. The bike starts section planning and summary retrieval when verified remote narration and the configured provider are available, even outside fullscreen and while Books is minimized. Discovery alone does not trigger summary work. The same section identity, worker, revision checks and attempt deduplication serve both screens. Leaving fullscreen or minimizing preserves TV-needed section work; ending the handoff outside fullscreen releases it (the existing completed concept retention policy is unchanged). Concept/diagram prefetch, elaboration, recaps and visual controls remain bike-fullscreen features; the TV receives only ready, matching section summary text using its existing bounded frame. A missing provider or unavailable narration leaves the TV summary blank. The dormant explicit recap flow retains priority if invoked; leaving that bike recap restores the normal section summary path. No change to relay schema, audio or receiver rendering. Update the bike APK only. Physical acceptance: start sharing outside fullscreen, wait for summary, cross sections, seek, pause/resume, minimize/restore, enter/exit fullscreen, stop TV, and verify no concept generation unless bike fullscreen is active. Confirm ordinary non-fullscreen bike-only playback does not request summaries.


## Source timeline reconciliation (SS.5B.1)

Trainer accepts a validated replacement or rollback of the original-source publication for the same audio revision. It evicts previously cached windows together, resets dependent reading UI, and sends the newly buffered cue prefix to Roku without issuing an audio command or changing playback position. Normal reads discover replacements; an additional source-only probe checks the current remote window at a 30-second cadence when no window load is in flight, including while paused if the player continues rendering. Probes never submit transcription jobs. A confirmed missing publication or changed audio revision clears cached narration; previously pinned original-source sessions do not fall back to Whisper. Transient probe errors retain current cached content and retry at the next opportunity. Actual receiver update is bounded by the existing polling/publishing cadence, not simultaneous across devices.

Cross-window fragments still have their existing clipped intervals. Stable source passage identity across window boundaries is a separate follow-up. Physical acceptance: replace and roll back a private test publication while playing and paused, seek across cached windows, verify stale text and derived panels are discarded, ensure no transcription submissions or audio restarts occur, and check temporary outages and explicit withdrawal.
