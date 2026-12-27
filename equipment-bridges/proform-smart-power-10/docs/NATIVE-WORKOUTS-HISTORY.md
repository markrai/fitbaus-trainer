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
