# Fitbaus Read Along TV: Roku receiver proof of concept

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
