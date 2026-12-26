# NW.3B: Freestyle recording and history

Dashboard now offers Freestyle Start, Pause, Resume, Finish, Discard,
recovery/retry save, and History. There is no automatic resistance or
structured prescription. The native service owns the session; screen
navigation does not create a new one. The existing cycling analytics
remain the independent all-activity totals.

Schema v2 adds workout_sample with one first eligible observation per
metric per completed active second, plus unique source identity within
session/metric. Existing v1 timing rows and athlete identity survive
migration. Every successful checkpoint/lifecycle transaction flushes
completed active-second observations with the session row; partial
seconds are not attributed a full second. Discard deletes only that
session's sample rows and keeps the discarded marker, not a summary.
History is paginated in groups of 20, read on the runtime worker. It
derives mean/min/max, count/coverage and observed work from immutable
completed-session evidence. Missing samples are never interpolated.
No calibration, zone inference, HRV or estimated watts. Native
descriptive history is not a Trainer FreestyleRideResponseV1 export.

USB reads are passed at origin from the existing poll: RPM and board
watts on each successful cycle, observed field-2 resistance only
when that field is requested and current. The latest resistance can
be captured once in its own active-second bucket, not repeatedly
forward-filled. Failed continuity clears the source. Native BLE uses
its existing unique observation identity and monotonic receipt.
Phone-forwarded HR is not silently admitted as native strap evidence.
A 500 ms runtime collection tick admits distinct fresh observations
within 2500 ms, bounded to 64 metric observations between commits.
Five-second checkpoint target; lifecycle transitions flush the buffer.
Missed observations and incomplete seconds remain gaps. During
storage failure collection stops and explicit recovery reloads the
durable checkpoint. No hard loss bound under delayed scheduling or
storage failure.

Initial descriptive subset only: means/ranges, observed work and
coverage. Full distribution/median, resistance histogram, reference
fixture parity and structured response are not claimed. Review and
qualify those separately before using history for scientific fitness
promotion. Existing NW.1/2 physical qualification and NR.6 remain
independent. Before treating NW.3B as release-ready, verify actual API22
SQLite migration and rollback, offline ride, pause/resume, interrupted
recovery, duplicate finish, storage failure, HR disconnect, history
paging, navigation, resource overhead and no resistance regression.
No version or dependency changes.
