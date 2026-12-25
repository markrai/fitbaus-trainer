# NW.1: Native workout foundation

Foundation only. No production workout UI, sample acquisition, automatic
resistance, BLE, catalog, profile editing, media changes, or Trainer changes.

The new workout-core JVM module has no Android dependencies. It defines the
session state, explicit injected clocks, transition policy and a repository
contract with compare-and-commit semantics. The coordinator acknowledges Start,
Pause, Resume and Finish only after persistence. Finishing first persists a
frozen FINALIZING row, then commits COMPLETED and one minimal timing summary
atomically; failed summary saves can be retried explicitly with the same frozen
end. Discard writes a terminal marker, not a summary. This is a native timing
summary, not the full Trainer WorkoutSummary or scientific evidence.

NativeBridgeService owns one NativeWorkoutRuntime. Its shared serial worker
opens the private fitbaus-workouts.db schema v1 off the UI and USB threads.
An idle runtime schedules no checkpoint. The first future user Start requires
at least 512 MiB free internal storage. Checkpoint every five seconds while
running or paused, with immediate writes on lifecycle transitions; scheduling
and storage delays may exceed that target. No claim of a hard loss bound.
A restored running/paused row becomes INTERRUPTED with unknownGap at the last
durable checkpoint; never automatically resume, count downtime or infer
physiological data. FINALIZING/SAVE_FAILED require explicit retry or discard.
Wall-clock timestamps are observations; they can move backwards and are never
used to advance elapsed time. A later export must represent clock anomalies
rather than silently force an inconsistent wall duration.

Repository schema is additive and separate from cycling analytics. The single
current slot is unique; completed/discarded sessions remain durable when a
new one replaces the slot. Compare exact prior row inside the transaction;
summary PK and foreign keys enforce identity. Unknown migration fails closed.
No existing databases are migrated, no completed history is deleted. There
are no sample tables yet; those belong to NW.3. No phone ownership protocol.

Runtime callbacks run on the serial worker; a future view adapter must marshal
them to the UI and validate session identity. The current API is not exposed
over HTTP, and no existing feature invokes Start. The service closes the
database on the same process-wide worker, with a best-effort checkpoint on
orderly shutdown. Process death is handled from persisted data, not by
assuming onDestroy always runs.

Tests: pure JVM lifecycle and fake-repository failure/recovery tests. These
exercise policy and transactional expectations, not Android SQLite itself.
Existing CI runner now includes :workout-core:test. Actual SQLite schema,
transaction rollback, process recreation and storage behavior on Android
must be qualified before enabling user-facing workouts. No cross-language
scientific fixtures yet: native monotonic recovery is a new explicit contract,
and parity fixtures begin with the selected reference functions in NW.2/3/4.
NR.6 remains a separate qualification gate. Version unchanged.
