# NW.3A: Dashboard reclamation

The operator requested that the Dashboard's bottom diagnostics block be
relocated to Settings, freeing the area for native cardio workouts.

This PR extracts the existing ten diagnostic rows into BridgeDiagnosticsView
and mounts it exclusively in Settings > Diagnostics. Status, USB, init, bike,
control, requested/observed resistance, machine, bridge and HTTP retain their
existing values and captions. The Settings panel refreshes immediately on
entry/resume and every 500 ms while selected; tab exit, pause and destroy
cancel polling. Network address refresh remains cached. The dashboard no
longer performs the endpoint lookup.

The four large telemetry tiles preserve their labels, colors and sizing
formula. Compact equipment/startup/HTTP notices remain on the Dashboard as
appropriate; global storage warnings are untouched. The dashboard exposes
a lower workout content slot with a divider, hidden until actual content is
mounted. There are no inactive Start buttons, invented history or placeholder
workout data. The existing settings tabs and controls remain available.

NW.3B adds recording, sampling, replayable statistics and actual Freestyle
controls/history in the reclaimed region. This split keeps layout changes
reviewable independently of new durable recording semantics. NW.1 and NW.2
physical qualification remain required; no application-side workout recording
is exposed in NW.3A. No new database, USB, BLE, media or resistance behavior.
No version bump.

Tests update existing UI structure invariants for the move and exercise
normal/failure dashboard notice cases. Source checks do not prove layout
quality on the actual console. Physically verify the six Settings tabs fit,
all ten diagnostic rows remain legible and current, returning to Dashboard
does not leave polling active, telemetry colors remain intact, and existing
storage/equipment warnings are visible. Verify game and media navigation.
