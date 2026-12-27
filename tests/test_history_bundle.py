# SPDX-License-Identifier: AGPL-3.0-only

import importlib.util
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

SPEC = importlib.util.spec_from_file_location(
    "history_bundle", Path(__file__).resolve().parents[1] / "scripts" / "history_bundle.py")
bundle = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(bundle)


class HistoryBundleTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / "source"
        self.source.mkdir()
        self.output = self.root / "history.zip"
        self.workout = {
            "session_id": "synthetic-ride",
            "startedAt": "2025-01-01T00:00:00Z",
            "endedAt": "2025-01-01T00:01:00Z",
            "day": "Thursday",
            "summary": {
                "external_session_id": "synthetic-ride",
                "startedAt": "2025-01-01T00:00:00Z",
                "endedAt": "2025-01-01T00:01:00Z",
                "duration_minutes": 1,
                "future_metadata": {"schemaVersion": 19, "values": [1.25, None, "é"]},
            },
        }
        self.hr = [
            {"session_id": "synthetic-ride", "timestamp_sec": 2, "hr": 0},
            {"session_id": "synthetic-ride", "timestamp_sec": 75, "hr": 140},
            {"session_id": "synthetic-orphan", "timestamp_sec": 10, "hr": 123},
        ]
        self.bike = [{
            "session_id": "synthetic-ride", "athlete_id": "synthetic-athlete", "active_sec": 80,
            "sample": {"sessionId": "synthetic-ride", "athleteId": "synthetic-athlete",
                       "activeSec": 80, "watts": {"value": 100, "source": "measured_watts"},
                       "desiredResistance": 8, "commandedResistance": 7},
        }]
        self.ledger = [{"store": "workouts", "key": "synthetic-ride",
                        "path": ["summary", "optional_future_field"]}]
        self.write_rows("workouts", [self.workout])
        self.write_rows("hr_samples", self.hr)
        self.write_rows("ordinary_bike_telemetry", self.bike)
        self.write_ledger()

    def write_rows(self, store, rows):
        (self.source / f"{store}.ndjson").write_bytes(
            b"".join((json.dumps(row, ensure_ascii=False) + "\n").encode("utf-8") for row in rows))

    def write_ledger(self):
        (self.source / bundle.LEDGER).write_bytes(bundle.json_bytes(self.ledger))

    def test_lossless_bytes_and_counts(self):
        before = {name: (self.source / name).read_bytes() for name in bundle.FILES}
        manifest = bundle.pack(self.source, self.output)
        self.assertEqual(manifest, bundle.verify(self.output))
        self.assertEqual({"workouts": 1, "hr_samples": 3, "ordinary_bike_telemetry": 1}, manifest["counts"])
        self.assertEqual(1, manifest["orphan_hr_rows"])
        self.assertEqual(1, manifest["undefined_properties_omitted"])
        with zipfile.ZipFile(self.output) as archive:
            for name, raw in before.items():
                self.assertEqual(raw, archive.read(name))
                self.assertEqual(raw, (self.source / name).read_bytes())
                self.assertEqual(bundle.digest(raw), manifest["members"][name]["sha256"])
        repeat = self.root / "repeat.zip"
        bundle.pack(self.source, repeat)
        self.assertEqual(self.output.read_bytes(), repeat.read_bytes())

    def test_no_overwrite(self):
        self.output.write_bytes(b"keep")
        with self.assertRaises(bundle.BundleError):
            bundle.pack(self.source, self.output)
        self.assertEqual(b"keep", self.output.read_bytes())

    def test_rejects_duplicate_store_keys(self):
        self.write_rows("hr_samples", self.hr + [self.hr[0]])
        with self.assertRaisesRegex(bundle.BundleError, "Duplicate primary key"):
            bundle.pack(self.source, self.output)
        self.assertFalse(self.output.exists())

    def test_rejects_workout_and_sample_identity_mismatch(self):
        self.workout["summary"]["external_session_id"] = "wrong"
        self.write_rows("workouts", [self.workout])
        with self.assertRaisesRegex(bundle.BundleError, "Workout identity mismatch"):
            bundle.pack(self.source, self.output)
        self.workout["summary"]["external_session_id"] = "synthetic-ride"
        self.write_rows("workouts", [self.workout])
        self.bike[0]["sample"]["activeSec"] = 81
        self.write_rows("ordinary_bike_telemetry", self.bike)
        with self.assertRaisesRegex(bundle.BundleError, "Bike sample identity mismatch"):
            bundle.pack(self.source, self.output)

    def test_rejects_invalid_json_and_duplicate_object_keys(self):
        path = self.source / "hr_samples.ndjson"
        for raw in (b'{"hr":NaN}\n', b'{"hr":1e999}\n', b'{"hr":1,"hr":2}\n', b'\xff\n', b'\n'):
            with self.subTest(raw=raw):
                path.write_bytes(raw)
                with self.assertRaises(bundle.BundleError):
                    bundle.pack(self.source, self.output)

    def test_ledger_does_not_allow_present_or_unknown_fields(self):
        for path in (["summary", "duration_minutes"], ["missing", "field"]):
            self.ledger[0]["path"] = path
            self.write_ledger()
            with self.assertRaises(bundle.BundleError):
                bundle.pack(self.source, self.output)
        self.ledger[0]["path"] = ["summary", "optional_future_field"]
        self.ledger.append(self.ledger[0].copy())
        self.write_ledger()
        with self.assertRaisesRegex(bundle.BundleError, "Duplicate ledger path"):
            bundle.pack(self.source, self.output)

    def test_changed_payload_and_unexpected_member_fail_verification(self):
        bundle.pack(self.source, self.output)
        with zipfile.ZipFile(self.output) as archive:
            members = {name: archive.read(name) for name in archive.namelist()}
        self.hr[0]["hr"] = 90
        self.write_rows("hr_samples", self.hr)
        changed = self.root / "changed.zip"
        with zipfile.ZipFile(changed, "w") as archive:
            for name, raw in members.items():
                archive.writestr(name, (self.source / name).read_bytes() if name == "hr_samples.ndjson" else raw)
        with self.assertRaisesRegex(bundle.BundleError, "SHA-256 mismatch"):
            bundle.verify(changed)
        extra = self.root / "extra.zip"
        with zipfile.ZipFile(extra, "w") as archive:
            for name, raw in members.items():
                archive.writestr(name, raw)
            archive.writestr("../private.txt", b"not a bundle member")
        with self.assertRaises(bundle.BundleError):
            bundle.verify(extra)

    def test_private_data_cannot_be_written_in_repository(self):
        with self.assertRaisesRegex(bundle.BundleError, "outside the repository"):
            bundle.pack(self.source, bundle.REPO / "private-history.zip")

    def test_empty_sample_stores_are_supported(self):
        self.write_rows("hr_samples", [])
        self.write_rows("ordinary_bike_telemetry", [])
        manifest = bundle.pack(self.source, self.output)
        self.assertEqual(0, manifest["counts"]["hr_samples"])
        self.assertEqual(0, manifest["counts"]["ordinary_bike_telemetry"])
        self.assertEqual(manifest, bundle.verify(self.output))


if __name__ == "__main__":
    unittest.main()
