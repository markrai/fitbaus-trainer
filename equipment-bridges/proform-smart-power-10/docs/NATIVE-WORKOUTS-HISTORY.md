# NW.9: Offline workout history portability

## Scope and sequencing

- NW.9.0: read-only source inventory and verified private snapshot.
- NW.9.1: offline, versioned history bundle packer and verifier.
- NW.9.2A: additive native SQLite v4 storage contract.
- NW.9.2B: transactional importer, provenance, quality flags and unified history queries.
- NW.9.2C: isolated actual-bundle qualification.
- NW.9.3: full-screen native History activity and workout detail.
- NW.9.4: actual migration and physical verification.

No mobile APK replacement, network upload endpoint, sync service, account
system or control changes are needed. Native recording, cycling analytics and
active-session recovery remain independent. No personal source records,
identifiers, profile information or evidence files are committed.

## Bundle v1

A ZIP containing exactly five root-level files:

| Member | Contract |
| --- | --- |
| workouts.ndjson | One complete original IndexedDB workout row per line |
| hr_samples.ndjson | One complete original HR row per line |
| ordinary_bike_telemetry.ndjson | One complete original bike telemetry row per line |
| undefined-properties.json | Explicit ledger of omitted undefined-valued object properties |
| manifest.json | Format, version, source, counts and exact member-byte SHA-256 digests |

All text is UTF-8 without a BOM. NDJSON accepts LF or CRLF, and each
nonempty line is a JSON object. Empty stores use empty files. The source is
the current Capacitor package com.markrai.fitbaus.trainer, IndexedDB
fitbaus_trainer_db v3. The input is a private, independently verified
snapshot, not the legacy SISU migration bundle.

Workout rows use their original session_id key and nested summary;
HR rows use [session_id, timestamp_sec]; bike rows use
[session_id, active_sec]. The original row object, including its unknown
and historical fields, is retained. All rows are preserved, including
orphans, zero readings, and samples past the recorded end. The packer
validates identity and duplicate keys, not scientific eligibility.
It does not sanitize or reconstruct a summary using application readers.

The undefined ledger is a JSON array of objects with exactly store,
key and path. The key is the original IndexedDB primary key (string or
two-element array, depending on store); the path is an array of property
names and zero-based array indexes relative to the original row object.
Each path identifies an omitted object property, not null, a missing
array element, or a present value. For example, using synthetic identity:

```json
[
  {
    "store": "workouts",
    "key": "example-session",
    "path": ["summary", "optional_field"]
  }
]
```

The packer does not decode Chromium storage or normalize structured-clone
data. If the source extraction uses a key/value envelope or a different
ledger format, adapt a separate private copy to this contract, check
the keys against each original row, and verify losslessness against
the sealed snapshot before packaging. Unknown source encodings or
non-JSON values require review, not silent coercion.

Manifest format is fitbaus-workout-history, schema_version 1. It contains
source identity, counts per store, undefined_properties_omitted,
orphan_hr_rows, orphan_bike_rows, and members indexed by exact filename,
each with bytes and sha256. The manifest is deterministic compact JSON
with sorted object keys and trailing LF. Member digests hash original
uncompressed bytes, not parsed or reserialized objects. This avoids
cross-runtime number and Unicode canonicalization ambiguities. ZIP
compression does not change member identity. The CLI also prints the
whole archive SHA-256 for independent transport verification; checksums
are integrity checks, not proof of source authenticity.

## Offline operator procedure

Python 3.11+; standard library only. From the repository root on Windows:

```powershell
py -3 -m unittest discover -s tests -p test_history_bundle.py
py -3 scripts/history_bundle.py pack --source-dir "C:\private\history-input" --output "C:\private\fitbaus-history.zip"
py -3 scripts/history_bundle.py verify "C:\private\fitbaus-history.zip"
```

Both inputs and outputs must be outside the repository. The packer
never writes the input files and refuses to overwrite an existing
archive. The verifier checks the exact member set, sizes, CRC through
the ZIP reader, SHA-256, keys, ledger references, counts and manifest.
The desktop tool has bounded member, total and line sizes; the Android
importer must stream records within a measured device storage/memory
budget rather than read the desktop archive into memory.

Preserve the original snapshot, its checksum manifest and any private
normalization evidence separately. Recheck the physical source against
the sealed snapshot before packaging; if it changed, take and validate
a fresh snapshot rather than mixing generations. Verify the bundle
against the snapshot counts, all record keys, complete JSON values,
and the undefined ledger. Store the resulting archive and receipt
locally, not in GitHub or shared logs. Do not push to the bike in NW.9.1.

## NW.9.2 boundary

Keep the original rows and their semantics in separate imported-history
tables, with nullable indexed listing columns. Preserve unknown fields,
historical schema versions, source identities, quality flags and the
undefined ledger. Do not invent active/paused time, physiological data,
or orphan session dates. Do not put imported rows in the live session
slot or overwrite native history. Keep athlete association explicit:
original IDs never change, missing IDs remain unknown, and the local
athlete link requires operator confirmation. Preserve athlete context
separately in the private evidence directory; this history-only bundle
does not transport global profile, fitness-state, credentials, pairing,
or settings. Historical evidence is not automatically eligible for
fitness estimation, calibration or automatic resistance.

Import atomically with verified counts/digests and a durable receipt;
identical repeated imports are no-ops, conflicts fail without overwriting.
A future unified history repository provides native and imported entries
without treating orphan samples as workouts. Preserve every actual
workout even when its evidence is questionable, exposing quality
warnings separately from derived statistics.

## NW.9.2A storage contract

The private workout database advances from version 3 to 4. Fresh creation
and upgrades from versions 1, 2 and 3 use the existing native DDL in its
original order, adding only missing historical migrations and the new tables.
SQLiteOpenHelper owns the upgrade transaction. No data is copied from or into
the live workout slot, and no native identity is changed.

| Table | Purpose |
| --- | --- |
| history_import_receipt | Archive SHA-256, source identity, bundle version, import time, verified counts, original manifest and undefined ledger bytes |
| imported_workout | Original row bytes and SHA-256, unique source session ID, nullable indexed listing metadata |
| imported_hr_sample | Original row bytes and SHA-256, unique session/active-second key, original numeric HR |
| imported_bike_telemetry | Original row bytes and SHA-256, unique session/active-second key, original source athlete |
| history_athlete_link | Explicitly confirmed source-to-native identity link, separate from original records |

Raw JSON is stored as BLOB to retain its exact UTF-8 row bytes (without the
NDJSON line delimiter). No schema field is discarded. Original archive bytes
remain the external backup. Listing metadata is a nullable projection, never
a replacement for the original row. Duration_minutes is the original reported
value; active_ms and paused_ms remain NULL unless independently supported.
All records reference a durable import receipt. Sample session IDs deliberately
have no foreign key to imported_workout: orphan observations are preserved
without manufacturing workouts. Imported session keys belong to a separate
namespace from native workout keys. Unified history must retain the source
namespace when identifying an entry. The v1 contract accepts the one current
source package/database; NW.9.2B must enforce these source identities and
reject conflicting imported keys rather than use replace/upsert semantics.
Quality flags are nonnegative integer bitsets whose version-1 meanings and
eligibility checks are defined by NW.9.2B. No imported data is automatically
eligible for fitness or resistance control, even if no flags are set.

NW.9.2A creates no import entry point, inserts no receipts or athlete links,
and leaves the existing native-only History query unchanged. The importer
and unified repository are the next slice. Desktop tests execute the actual
SQL declarations with SQLite and check fresh schema equivalence, upgrades
from v1/v2/v3, preserved native records, nullable fields, orphan retention,
foreign keys, conflicting inserts and transactional rollback. They do not
substitute for on-device API 22 SQLiteOpenHelper qualification.

## NW.9.2B importer and history access

The internal NativeWorkoutDatabase.importHistory entry point accepts a local
ZIP file and an independently verified, lowercase archive SHA-256. There is
no HTTP route, exported Activity, automatic startup import or production
operator UI in this slice. The ZIP is never extracted to shared storage.
The reader validates UTF-8, JSON syntax, duplicate object keys, the fixed
manifest/source/member contract, ledger references, member digests, counts
and the archive SHA-256 before and after reading. It streams NDJSON one row
at a time. The console limits are 64 MiB compressed, 256 MiB data, 128 MiB
per member, 512 KiB per row and ledger, 64 KiB manifest, at most 10,000
workouts and 10,000 ledger entries, and nesting depth 64. Larger inputs
fail rather than truncate. The actual archive still needs qualification
against these limits.

One SQLite transaction inserts the declared receipt, original row bytes
and hashes, and derived listing columns. Each row is immediately read
back and compared to its original bytes and hash. Final counts and
quality flags are verified before commit. Active/nonterminal workouts
block import. Free space must exceed the existing 512 MiB low-storage
threshold plus three times the uncompressed data size. Reimport of the
same archive verifies the existing receipt, all row bytes, hashes, sample
and workout quality flags and counts without creating duplicates.
A differently hashed archive that conflicts with existing imported keys
fails and rolls back. No native sessions, identities or analytics are
modified. A reimport is not an overwrite or merge operation.

Active time is only projected from explicitly recorded open-ended timing,
VO2 evidence v1/v2, or an identity-matched workout response v1 completion.
Paused time uses explicit open-ended or VO2 timing only. Disagreeing
sources produce NULL for the disputed projection and a timing flag;
original evidence is retained. Wall duration is never substituted for
unknown active or paused time.

Quality bitsets (v1, descriptive only):

| Bit value | Meaning |
| ---: | --- |
| 1 | Orphan sample |
| 2 | HR outside 30–250 BPM, including zero |
| 4 | Sample outside a known active-time or wall-time bound, or bike observation outside the recorded interval |
| 8 | Invalid or inconsistent timing |
| 16 | Session at least 180 minutes by reported duration or wall clock |
| 32 | Original athlete identity missing |
| 64 | Reported HR zones without valid in-bound HR evidence |
| 128 | No valid in-bound raw HR or HR trace |
| 256 | Active duration unknown |
| 512 | Bike sample not marked fresh |
| 1024 | Source declares incomplete evidence |
| 2048 | Bike sample athlete does not match the identified workout |
| 4096 | Historical session overlaps another in this bundle |

Workout flags aggregate relevant sample flags. These checks are intentionally
conservative and do not certify scientific eligibility. In particular an
app-labelled measured watts value is not proof of sensor provenance.
No imported record participates in native fitness/control decisions.
Explicit athlete linkage is deferred to a separately confirmed operator
action. Unknown legacy identities are never filled in automatically.

UnifiedHistoryRepository provides namespaced keys, bounded chronological
pages across native/imported records, original imported workout JSON and
keyset-paged imported samples (up to 100 rows and roughly 1 MiB per page).
NativeWorkoutDatabase.nativeWorkout provides native summary/metric detail
by namespaced key. Orphans remain in storage, not the list. The old native
History dialog is unchanged until NW.9.3.

### Isolated Android qualification

The test APK contains HistoryQualificationRunner. It runs only against
the debug staging identity com.fitbaus.bikebridge.native, requires a
private files/history-qualification.zip and expectedSha argument, and
creates a uniquely named history-qualification-*.db. It refuses the
production identity. It seeds a synthetic native workout, rejects import
while active and with a wrong digest, imports the actual bundle, verifies
a repeat and a conflicting archive rollback, lists both history sources,
checks native history invariance and SQLite integrity, and reports counts
without personal rows. The generated isolated database remains for
independent readback. Build the staging debug and androidTest APKs, install
them on an isolated emulator, copy the archive into the staging app's
private files directory using authorized run-as, then execute the test
runner with the independently recorded archive SHA-256. Never run the
qualification against the production bike database. Actual API 22
compilation, runtime performance, row-level readback and disk use remain
NW.9.2C gates.

## NW.9.3 native History

The Dashboard History button launches a private landscape Activity with a
recycled, paginated list of native and imported workouts. Detail views
show original timing and reported historical metadata, descriptive quality
warnings, VO2 and Freestyle summary fields where present, and bounded
observation plots. Flagged raw samples are excluded from the plots; missing
values are not interpolated, and summary HR traces are labeled separately.
The original imported row JSON remains viewable in bounded text pages.
Reads execute on a background worker using a separate database helper;
no live workout or control authority is acquired. No personal data is
included in the APK. Import activation, confirmed identity association,
JSON file export, deletion and additional history interactions remain
separate from this read-only history UI. No automatic import is enabled.

## NW.9.4 production import

From TITAN, stage the independently verified archive as fitbaus-history.zip
and its lowercase SHA-256 (one line, no filename) as fitbaus-history.sha256
in the production app's external files directory. On the console this is
normally /sdcard/Android/data/com.fitbaus.bikebridge/files/. No network
endpoint or new storage permission is required. The staging directory is
not a privacy boundary on Android 5.1; remove both staged files promptly
after verification and keep the original archive private on TITAN.

Open Dashboard > History > Import History. Compare the displayed digest
against the independently recorded SHA-256, then choose Import & link if
both profiles belong to the same person, or Import only otherwise. A
confirmed link requires exactly one identified source athlete and matching
bike sample ownership; ambiguous identities reject linking. Legacy unknown
athlete identities remain unknown. The link is recorded in the same SQLite
transaction as the import, including on a verified identical reimport.

The service worker copies the staged archive into private cache, checks its
digest, runs the qualified importer and publishes row-count progress. New
workout mutations are rejected while the operation runs. An unfinished
workout blocks admission. The History activity refreshes after completion;
leaving that activity does not cancel the service-owned operation. The
private temporary copy is removed on ordinary success/failure. Import
failure rolls back the transaction; process death during import leaves no
partially committed history. An identical archive can safely be retried.

The operator should retain a pre-import backup, verify that the source has
not changed, confirm the expected counts and athlete association after
import, check existing native workouts remain intact, and remove the
external staging files. This does not activate historical physiology for
live control or change the recorded source metadata.

## History page performance and storage diagnostics

Schema v5 adds imported_workout_preview, containing only the display
subtitle derived from each original imported workout summary. Upgrading
from v4 populates the new table once inside the database upgrade
transaction; new imports populate it in their existing transaction.
Original imported and native rows, hashes, samples, receipts and athlete
links are unchanged. The unified history page query joins the compact
preview and no longer fetches or parses original imported JSON per card.
Original metadata and sample decoding remain on-demand in workout detail.
Pagination controls and ordering are unchanged. Diagnostics measures the
workout database and its SQLite sidecars as a separate allocated-storage
segment, subtracting those bytes from other FitBaus data.

## Delete individual workouts

The muted × at the right edge of a History card opens a confirmation
identifying the workout by title, date and origin. Confirmed deletion
runs on the workout service worker in one SQLite transaction, removes
the selected native session/summary/samples or imported workout/preview/
samples, and reloads the existing page. Deletion is blocked during an
unfinished workout or import. Deleting the latest completed native
workout also clears its in-memory current-session reference. Other
workouts, athlete associations, orphan samples and original import
receipts are retained. Receipts describe the original import, not the
remaining records; reimport of that same archive after a deletion is
rejected rather than silently restoring deleted workouts. Deletion is
local to the bike and does not change the phone or independent backups.
