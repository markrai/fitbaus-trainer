# SPDX-License-Identifier: AGPL-3.0-only

import argparse
import hashlib
import json
import math
import shutil
import sys
import tempfile
import zipfile
from pathlib import Path

FORMAT = "fitbaus-workout-history"
VERSION = 1
SOURCE = {
    "package_id": "com.markrai.fitbaus.trainer",
    "database": "fitbaus_trainer_db",
    "database_version": 3,
}
STORES = ("workouts", "hr_samples", "ordinary_bike_telemetry")
LEDGER = "undefined-properties.json"
MANIFEST = "manifest.json"
FILES = tuple(f"{store}.ndjson" for store in STORES) + (LEDGER,)
MAX_MEMBER_BYTES = 128 * 1024 * 1024
MAX_TOTAL_BYTES = 256 * 1024 * 1024
MAX_LINE_BYTES = 4 * 1024 * 1024
REPO = Path(__file__).resolve().parents[1]


class BundleError(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise BundleError(message)


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "Duplicate JSON object key")
        result[key] = value
    return result


def finite_float(value):
    result = float(value)
    require(math.isfinite(result), "Non-finite JSON number")
    return result


def invalid_constant(_):
    raise BundleError("Non-finite JSON constant")


def decode(raw, location):
    try:
        return json.loads(raw.decode("utf-8"), object_pairs_hook=unique_object,
                          parse_float=finite_float, parse_constant=invalid_constant)
    except (ValueError, UnicodeError, RecursionError) as exc:
        raise BundleError(f"Invalid JSON at {location}") from exc


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def json_bytes(value):
    return (json.dumps(value, sort_keys=True, ensure_ascii=True,
                       separators=(",", ":"), allow_nan=False) + "\n").encode("utf-8")


def nonempty_string(value):
    return isinstance(value, str) and bool(value.strip())


def second(value):
    return type(value) is int and 0 <= value <= 9007199254740991


def row_key(store, row):
    require(isinstance(row, dict), "Expected original row object")
    sid = row.get("session_id")
    require(nonempty_string(sid), "Missing session identity")
    if store == "workouts":
        summary = row.get("summary")
        require(isinstance(summary, dict) and summary.get("external_session_id") == sid,
                "Workout identity mismatch")
        require(nonempty_string(row.get("startedAt")) and
                row["startedAt"] == summary.get("startedAt") and
                nonempty_string(row.get("endedAt")) and
                row["endedAt"] == summary.get("endedAt"), "Workout timestamp mismatch")
        return sid
    if store == "hr_samples":
        require(second(row.get("timestamp_sec")), "Invalid HR sample key")
        require(type(row.get("hr")) in (int, float), "Invalid HR sample value")
        return (sid, row["timestamp_sec"])
    sample = row.get("sample")
    require(second(row.get("active_sec")), "Invalid bike sample key")
    require(isinstance(sample, dict) and sample.get("sessionId") == sid and
            type(sample.get("activeSec")) is int and
            sample["activeSec"] == row["active_sec"] and
            nonempty_string(row.get("athlete_id")) and
            sample.get("athleteId") == row["athlete_id"], "Bike sample identity mismatch")
    return (sid, row["active_sec"])


def parse_rows(store, raw):
    rows = {}
    for line_number, line in enumerate(raw.splitlines(), 1):
        location = f"{store}:{line_number}"
        require(0 < len(line) <= MAX_LINE_BYTES, f"Invalid row size at {location}")
        row = decode(line, location)
        try:
            key = row_key(store, row)
        except BundleError as exc:
            raise BundleError(f"{exc} at {location}") from exc
        require(key not in rows, f"Duplicate primary key at {location}")
        rows[key] = row
    return rows


def validate_ledger(raw, stores):
    ledger = decode(raw, LEDGER)
    require(isinstance(ledger, list), "Undefined-property ledger must be an array")
    seen = set()
    for index, item in enumerate(ledger):
        location = f"{LEDGER}:{index + 1}"
        require(isinstance(item, dict) and set(item) == {"store", "key", "path"},
                f"Invalid ledger entry at {location}")
        store, key, path = item["store"], item["key"], item["path"]
        require(isinstance(store, str) and store in stores, f"Invalid store at {location}")
        if store == "workouts":
            require(nonempty_string(key), f"Invalid ledger key at {location}")
        else:
            require(isinstance(key, list) and len(key) == 2 and
                    nonempty_string(key[0]) and second(key[1]), f"Invalid ledger key at {location}")
            key = tuple(key)
        require(key in stores[store], f"Unknown ledger row at {location}")
        require(isinstance(path, list) and bool(path) and isinstance(path[-1], str) and
                all(isinstance(part, str) or second(part) for part in path),
                f"Invalid ledger path at {location}")
        identity = (store, key, tuple(path))
        require(identity not in seen, f"Duplicate ledger path at {location}")
        seen.add(identity)
        parent = stores[store][key]
        for part in path[:-1]:
            if isinstance(parent, dict) and isinstance(part, str) and part in parent:
                parent = parent[part]
            elif isinstance(parent, list) and type(part) is int and part < len(parent):
                parent = parent[part]
            else:
                raise BundleError(f"Missing ledger parent at {location}")
        require(isinstance(parent, dict) and path[-1] not in parent,
                f"Ledger property must be omitted at {location}")
    return len(ledger)


def build_manifest(files):
    require(set(files) == set(FILES), "Unexpected or missing bundle members")
    require(all(len(raw) <= MAX_MEMBER_BYTES for raw in files.values()) and
            sum(map(len, files.values())) <= MAX_TOTAL_BYTES, "Bundle exceeds size budget")
    stores = {store: parse_rows(store, files[f"{store}.ndjson"]) for store in STORES}
    ledger_count = validate_ledger(files[LEDGER], stores)
    counts = {store: len(rows) for store, rows in stores.items()}
    workout_ids = stores["workouts"]
    orphan_hr = sum(key[0] not in workout_ids for key in stores["hr_samples"])
    orphan_bike = sum(key[0] not in workout_ids for key in stores["ordinary_bike_telemetry"])
    return {
        "format": FORMAT,
        "schema_version": VERSION,
        "source": SOURCE,
        "counts": counts,
        "undefined_properties_omitted": ledger_count,
        "orphan_hr_rows": orphan_hr,
        "orphan_bike_rows": orphan_bike,
        "members": {
            name: {"bytes": len(raw), "sha256": digest(raw)}
            for name, raw in files.items()
        },
    }


def outside_repo(path):
    resolved = Path(path).resolve()
    require(not resolved.is_relative_to(REPO), "Private history must stay outside the repository")
    return resolved


def read_source(directory):
    directory = outside_repo(directory)
    files = {}
    total = 0
    for name in FILES:
        path = outside_repo(directory / name)
        require(path.is_file(), f"Missing input member: {name}")
        with path.open("rb") as stream:
            raw = stream.read(MAX_MEMBER_BYTES + 1)
        total += len(raw)
        require(len(raw) <= MAX_MEMBER_BYTES and total <= MAX_TOTAL_BYTES,
                "Bundle exceeds size budget")
        files[name] = raw
    return files


def verify(path):
    path = outside_repo(path)
    with zipfile.ZipFile(path, "r") as archive:
        entries = archive.infolist()
        names = [entry.filename for entry in entries]
        require(len(names) == len(FILES) + 1 and set(names) == set(FILES) | {MANIFEST},
                "Unexpected, duplicate or missing ZIP members")
        require(all(not entry.is_dir() and not entry.flag_bits & 1 and
                    entry.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED) and
                    entry.file_size <= MAX_MEMBER_BYTES for entry in entries),
                "Unsupported ZIP member or size")
        require(sum(entry.file_size for entry in entries) <= MAX_TOTAL_BYTES + 65536,
                "Archive exceeds size budget")
        require(archive.getinfo(MANIFEST).file_size <= 65536, "Manifest too large")
        files = {name: archive.read(name) for name in FILES}
        raw_manifest = archive.read(MANIFEST)
        manifest = decode(raw_manifest, MANIFEST)
        expected = build_manifest(files)
        require(raw_manifest == json_bytes(expected) and manifest == expected,
                "Manifest, counts or SHA-256 mismatch")
        return expected


def pack(directory, output):
    output = outside_repo(output)
    require(not output.exists(), "Output already exists")
    require(output.parent.is_dir(), "Output parent directory does not exist")
    files = read_source(directory)
    manifest = build_manifest(files)
    with tempfile.TemporaryDirectory(prefix=".fitbaus-history-", dir=output.parent) as temp:
        candidate = Path(temp) / "history.zip"
        with zipfile.ZipFile(candidate, "w", compression=zipfile.ZIP_DEFLATED,
                             compresslevel=6, allowZip64=False) as archive:
            for name in (*FILES, MANIFEST):
                info = zipfile.ZipInfo(name)
                info.compress_type = zipfile.ZIP_DEFLATED
                archive.writestr(info, json_bytes(manifest) if name == MANIFEST else files[name])
        verify(candidate)
        with output.open("xb") as dest:
            try:
                with candidate.open("rb") as source:
                    shutil.copyfileobj(source, dest)
            except BaseException:
                dest.close()
                output.unlink()
                raise
    return manifest


def main():
    parser = argparse.ArgumentParser(description="Offline FitBaus history bundle packer and verifier")
    subparsers = parser.add_subparsers(dest="command", required=True)
    packer = subparsers.add_parser("pack")
    packer.add_argument("--source-dir", required=True, type=Path)
    packer.add_argument("--output", required=True, type=Path)
    verifier = subparsers.add_parser("verify")
    verifier.add_argument("bundle", type=Path)
    args = parser.parse_args()
    try:
        manifest = pack(args.source_dir, args.output) if args.command == "pack" else verify(args.bundle)
        path = args.output if args.command == "pack" else args.bundle
        with path.open("rb") as stream:
            archive_sha = hashlib.file_digest(stream, "sha256").hexdigest()
        print(json.dumps({"status": "VERIFIED", "archive_sha256": archive_sha, **manifest},
                         indent=2, sort_keys=True))
    except (BundleError, OSError, zipfile.BadZipFile, RuntimeError, RecursionError) as exc:
        print(f"History bundle failed: {type(exc).__name__}: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
