# NR.4: audiobook network interruption recovery

The previous local audio error path marked the player failed. Retry opened a
new Audiobookshelf playback session at the server's last synchronized position.
If connectivity was lost before progress sync, this could rewind playback.

After ExoPlayer's existing load retries are exhausted, recognized transient
transport failures now retain the existing player, authorized track URLs,
Audiobookshelf session, book-relative position, playback speed and narration
binding. No new /play request is made by the recovery loop. The six outer
retry delays are 2, 5, 10, 20, 30 and 30 seconds. These are delays between
attempts, not a maximum wall-clock duration: each attempt also has ExoPlayer
and HTTP timeout behavior. A ready/ended player resets the recovery budget.
A user pause cancels the pending attempt; a manual Play retries the retained
position and renews the budget after exhaustion. Seeking while waiting updates
the retained position without launching another player. Stop, book replacement
and destruction invalidate scheduled work. A retry cannot start while Roku
owns audio; a new Roku handoff is declined while recovery is active.

Retry classification is conservative: known connection/timeout/DNS/socket/EOF
errors and HTTP 408, 429, 500, 502, 503 and 504 qualify. Authorization failures,
invalid range responses, TLS errors and unclassified failures retain the
existing explicit failure path. No authorization or URL validation is relaxed.
Initial /play request failures are not automatically retried because an
ambiguous POST response could have created a session on the server.

Progress synchronization remains best-effort using the existing session and
dirty-position retry. Ambiguous POST failures are not replayed with the same
listened-time delta, which could double count server-side listening time.
No durable offline progress journal is introduced. If a user stops/exits
while offline, final server progress is not guaranteed; this phase preserves
position during an active local playback session, not across process death.
Vendor system_server or EGL termination is outside this recovery mechanism.
Roku's own remote transport recovery is unchanged.

## Qualification

Use the NR.2 snapshot and live log procedure with local console access.
Record audiobook identity, track, position, speed, play intent and server
session before and after each case. Do not interrupt a shared network
without authorization.

- Short outage while buffered, then longer outage that exhausts the buffer
  and triggers an audio error; restore connectivity and verify automatic
  recovery without reopening the book or losing the retained position.
- Repeat with a multi-track audiobook near a track boundary and with a
  non-default playback speed. ReadAlong should stay bound to the same session.
- Pause during retry delay, restore connectivity and verify audio remains
  paused; press Play to resume at the retained position.
- Seek while waiting, then resume at the new position.
- Keep the endpoint unavailable until retries exhaust; restore it and press
  Play. Verify no endless outer retry loop and no duplicate /play calls.
- Stop, change books, leave the host or destroy the Activity during a pending
  retry; verify no stale callback restarts audio.
- Verify authorization and invalid-range failures do not enter the recovery
  loop; verify Roku handoff, return-to-bike behavior and floating controls.
- Compare server progress after recovery with the observed playback position.
  Record any ambiguous sync/listening-time loss separately.
- Confirm no matching new native tombstones during the tested window.

CI tests the pure recovery policy and existing playback contracts. Physical
PASS requires the above cases on the legacy console with complete evidence,
no unexpected playback or duplicate session creation, and correct position
and playback intent. NR.6 remains the combined endurance qualification.
