# SPDX-License-Identifier: AGPL-3.0-only

import hashlib
import json
import re
import sqlite3
import unittest
from pathlib import Path

HOST = (Path(__file__).resolve().parents[1] /
        "equipment-bridges/proform-smart-power-10/native/bridge-app/src/main/kotlin/com/fitbaus/bikebridge/host")
NATIVE = (HOST / "NativeWorkoutDatabase.kt").read_text(encoding="utf-8")
IMPORTED = (HOST / "ImportedHistorySchema.kt").read_text(encoding="utf-8")
ARCHIVE = "a" * 64


def native_statements(method, next_method):
    section = NATIVE.split(method, 1)[1].split(next_method, 1)[0]
    expressions = re.findall(r'db\.execSQL\(\s*((?:"(?:[^"\\]|\\.)*"\s*(?:\+\s*)?)+)\)', section)
    return ["".join(json.loads(token) for token in re.findall(r'"(?:[^"\\]|\\.)*"', expr))
            for expr in expressions]


BASE = native_statements("override fun onCreate(", "private fun createImportedHistory(")
EVIDENCE = native_statements("private fun createEvidence(", "override fun onUpgrade(")
STRUCTURED = native_statements("private fun addStructuredColumns(", "private fun createEvidence(")
HISTORY = re.findall(r'"""(.*?)"""\.trimIndent\(\)', IMPORTED, re.S)
PREVIEWS = native_statements("private fun createHistoryPreviews(", "private fun backfillHistoryPreviews(")
PROFILE = native_statements("private fun createAthleteProfile(", "private fun addEvidenceProvenance(")
PROVENANCE = native_statements("private fun addEvidenceProvenance(", "private fun createSameBikeEpoch(")
SAME_BIKE = native_statements("private fun createSameBikeEpoch(", "private fun createHistoryClaims(")
CLAIMS = native_statements("private fun createHistoryClaims(", "private fun expandAthleteIdentity(")
ATHLETES = native_statements("private fun expandAthleteIdentity(", "private fun activeId(")
HRV = native_statements("private fun createPreWorkoutHrv(", "fun attachPreWorkoutHrv(")


def execute(db, statements):
    for statement in statements:
        db.execute(statement)


def initialize(db, version):
    execute(db, BASE)
    if version >= 2:
        execute(db, EVIDENCE)
    if version >= 3:
        execute(db, STRUCTURED)
    if version >= 4:
        execute(db, HISTORY)
    if version >= 5:
        execute(db, PREVIEWS)
    if version >= 6:
        execute(db, PROFILE)
    if version >= 7:
        execute(db, PROVENANCE)
    if version >= 8:
        execute(db, SAME_BIKE)
    if version >= 9:
        execute(db, CLAIMS)
    if version >= 10:
        expand_athletes(db)
    if version >= 11:
        execute(db, HRV)


def upgrade(db, version):
    if version < 2:
        execute(db, EVIDENCE)
    if version < 3:
        execute(db, STRUCTURED)
    if version < 4:
        execute(db, HISTORY)
    if version < 5:
        execute(db, PREVIEWS)
    if version < 6:
        execute(db, PROFILE)
    if version < 7:
        execute(db, PROVENANCE)
    if version < 8:
        execute(db, SAME_BIKE)
    if version < 9:
        execute(db, CLAIMS)


def expand_athletes(db):
    db.commit()
    db.execute("PRAGMA foreign_keys=OFF")
    try:
        with db:
            execute(db, ATHLETES)
            assert not db.execute("PRAGMA foreign_key_check").fetchall()
    finally:
        db.execute("PRAGMA foreign_keys=ON")


def receipt(db, archive=ARCHIVE):
    db.execute(
        "INSERT INTO history_import_receipt VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (archive, 1, "com.markrai.fitbaus.trainer", "fitbaus_trainer_db", 3, 1000,
         1, 2, 1, 1, 0, 0, b'{}', b'[]'))


def insert_workout(db, sid="phone-ride", athlete=None, archive=ARCHIVE):
    raw = b'{"summary":{"future":{"version":99},"duration_minutes":2.5}}'
    db.execute(
        "INSERT INTO imported_workout "
        "(session_id,archive_sha256,source_athlete_id,started_ms,duration_minutes,"
        "quality_flags,row_sha256,original_row_json) VALUES (?,?,?,?,?,?,?,?)",
        (sid, archive, athlete, 1234, 2.5, 0, hashlib.sha256(raw).hexdigest(), raw))
    return raw


class HistorySchemaTest(unittest.TestCase):
    def database(self):
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.execute("PRAGMA foreign_keys=ON")
        return db

    def seed_native(self, db, version):
        db.execute("INSERT INTO athlete_identity VALUES (1,'native-athlete')")
        for sid, slot, status, ended, reason in (
                ("old-native", None, "COMPLETED", 2000, "USER_FINISHED"),
                ("active-native", 1, "PAUSED", None, None)):
            db.execute(
                "INSERT INTO workout_session "
                "(id,athlete_id,slot,revision,status,started_ms,checkpoint_ms,active_ms,"
                "paused_ms,segment_ms,unknown_gap,ended_ms,finish_reason) "
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                (sid, "native-athlete", slot, 3, status, 1000, 2000, 900, 100,
                 None, 0, ended, reason))
        db.execute("INSERT INTO workout_summary VALUES (?,?,?,?,?,?,?,?,?)",
                   ("old-native", 1, "native-athlete", 1000, 2000, 900, 100, 0, "USER_FINISHED"))
        if version >= 2:
            db.execute("INSERT INTO workout_sample (session_id,active_sec,metric,value,source_id,received_elapsed_ms) VALUES (?,?,?,?,?,?)",
                       ("active-native", 0, "HR", 135, "native-sample", 1250))
        if version >= 3:
            db.execute("UPDATE workout_session SET frozen_plan=?, early_cooldown_ms=? WHERE slot=1",
                       ("synthetic-frozen-plan", 800))
        db.commit()

    def test_schema_is_wired_to_fresh_create_and_all_existing_upgrades(self):
        self.assertEqual(4, len(BASE))
        self.assertEqual(2, len(EVIDENCE))
        self.assertEqual(2, len(STRUCTURED))
        self.assertEqual(9, len(HISTORY))
        self.assertEqual(1, len(PREVIEWS))
        self.assertEqual(1, len(PROFILE))
        self.assertEqual(1, len(PROVENANCE))
        self.assertEqual(2, len(SAME_BIKE))
        self.assertEqual(2, len(CLAIMS))
        self.assertEqual(5, len(ATHLETES))
        self.assertIn('databaseName: String = "fitbaus-workouts.db"', NATIVE)
        self.assertIn('databaseName, null, 11', NATIVE)
        self.assertEqual(1, len(HRV))
        create = NATIVE.split("override fun onCreate(", 1)[1].split("private fun createImportedHistory(", 1)[0]
        self.assertIn("createImportedHistory(db)", create)
        self.assertIn("ImportedHistorySchema.statements.forEach { db.execSQL(it) }", NATIVE)
        migration = NATIVE.split("override fun onUpgrade(", 1)[1].split("fun clearPending(", 1)[0]
        self.assertIn("oldVersion in 1..10 && newVersion == 11", migration)
        self.assertIn("if (oldVersion < 10) expandAthleteIdentity(db)", migration)
        self.assertIn("createPreWorkoutHrv(db)", create)
        self.assertIn("createPreWorkoutHrv(db)", migration)
        self.assertIn("if (oldVersion < 2) createEvidence(db)", migration)
        self.assertIn("if (oldVersion < 3) addStructuredColumns(db)", migration)
        self.assertIn("if (oldVersion < 4) createImportedHistory(db)", migration)
        self.assertIn("createHistoryPreviews(db)", create)
        self.assertIn("createHistoryPreviews(db)", migration)
        self.assertIn("backfillHistoryPreviews(db)", migration)
        self.assertIn("if (oldVersion < 5)", migration)
        self.assertIn("createAthleteProfile(db)", create)
        self.assertIn("if (oldVersion < 6) createAthleteProfile(db)", migration)
        self.assertIn("if (oldVersion < 7) addEvidenceProvenance(db)", migration)
        self.assertIn("createSameBikeEpoch(db)", create)
        self.assertIn("if (oldVersion < 8) createSameBikeEpoch(db)", migration)
        self.assertIn("createHistoryClaims(db)", create)
        self.assertIn("createHistoryClaims(db)", migration)
        self.assertEqual(["DROP TABLE athlete_identity"], re.findall(r"DROP TABLE \w+", NATIVE + IMPORTED))
        self.assertIn("expandAthleteIdentity(db)", create)
        self.assertIn("expandAthleteIdentity(db)", migration)
        self.assertIn("PRAGMA foreign_key_check", NATIVE)

    def test_upgrade_preserves_all_native_rows_and_matches_fresh_schema(self):
        fresh = self.database()
        initialize(fresh, 11)
        expected_schema = fresh.execute(
            "SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name").fetchall()
        for version in (1, 2, 3, 4, 5, 6, 7, 8, 9, 10):
            with self.subTest(version=version):
                db = self.database()
                initialize(db, version)
                self.seed_native(db, version)
                tables = ["athlete_identity", "workout_session", "workout_summary"]
                if version >= 2:
                    tables.append("workout_sample")
                before = {}
                for table in tables:
                    columns = [row[1] for row in db.execute(f"PRAGMA table_info({table})")]
                    query = f"SELECT {','.join(columns)} FROM {table} ORDER BY rowid"
                    before[query] = db.execute(query).fetchall()
                with db:
                    upgrade(db, version)
                if version < 10:
                    expand_athletes(db)
                execute(db, HRV)
                for query, rows in before.items():
                    self.assertEqual(rows, db.execute(query).fetchall())
                self.assertEqual("active-native", db.execute(
                    "SELECT id FROM workout_session WHERE slot=1").fetchone()[0])
                self.assertEqual(expected_schema, db.execute(
                    "SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name").fetchall())
                self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())
                self.assertEqual((0,), db.execute("SELECT COUNT(*) FROM imported_workout").fetchone())

    def test_v11_hrv_rows_are_workout_owned_and_removed_with_session(self):
        db = self.database()
        initialize(db, 11)
        self.seed_native(db, 11)
        db.execute("INSERT INTO pre_workout_hrv VALUES (?,?,?,?,?,?,?,?,?)",
                   ("old-native", "stationary-preworkout-rmssd-v1", 900, 42.0, 65.0, 60000, 65, 64, 0))
        with self.assertRaises(sqlite3.IntegrityError):
            db.execute("INSERT INTO pre_workout_hrv VALUES (?,?,?,?,?,?,?,?,?)",
                       ("missing", "stationary-preworkout-rmssd-v1", 900, 42.0, 65.0, 60000, 65, 64, 0))
        db.execute("DELETE FROM workout_summary WHERE session_id='old-native'")
        db.execute("DELETE FROM workout_session WHERE id='old-native'")
        self.assertEqual((0,), db.execute("SELECT COUNT(*) FROM pre_workout_hrv").fetchone())
        self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())
        self.assertIn('db.delete("pre_workout_hrv", "session_id=?", arrayOf(next.id))', NATIVE)
        self.assertIn("WHERE w.athlete_id=? AND w.status='COMPLETED'", NATIVE)

    def test_v10_multiple_athletes_preserve_claims_profiles_and_isolate_history(self):
        db = self.database()
        initialize(db, 9)
        self.seed_native(db, 9)
        receipt(db)
        insert_workout(db, sid="mine", athlete="phone-athlete")
        insert_workout(db, sid="claimed")
        insert_workout(db, sid="unassigned")
        db.execute("INSERT INTO history_athlete_link VALUES (?,?,?,?)",
                   ("com.markrai.fitbaus.trainer", "phone-athlete", "native-athlete", 1000))
        db.execute("INSERT INTO imported_workout_claim VALUES ('claimed','native-athlete',2000)")
        db.execute("INSERT INTO athlete_profile VALUES (?,?,?,?,?,?,?,?,?,?)",
                   ("native-athlete",1,40,180,70,None,35,1000,2000,2000))
        before = {table: db.execute(f"SELECT * FROM {table}").fetchall() for table in
                  ("athlete_profile","workout_session","workout_summary","workout_sample",
                   "imported_workout","history_athlete_link","imported_workout_claim")}
        expand_athletes(db)
        for table, rows in before.items():
            self.assertEqual(rows, db.execute(f"SELECT * FROM {table}").fetchall())
        self.assertEqual((1,), db.execute("PRAGMA foreign_keys").fetchone())
        db.execute("INSERT INTO athlete_identity VALUES (2,'second')")
        db.execute("INSERT INTO athlete_display_name VALUES ('second','Second athlete')")
        db.execute("UPDATE athlete_identity SET slot=3 WHERE athlete_id='native-athlete' AND slot=1")
        db.execute("UPDATE athlete_identity SET slot=1 WHERE athlete_id='second'")
        repository = (HOST / "UnifiedHistoryRepository.kt").read_text(encoding="utf-8")
        query = re.search(r'val sql = """(.*?)"""\.trimIndent\(\)', repository, re.S).group(1)
        self.assertEqual([("IMPORTED","unassigned")], [(row[0],row[1]) for row in db.execute(query,(20,0))])
        self.assertEqual((0,),db.execute("SELECT COUNT(*) FROM athlete_profile WHERE athlete_id='second'").fetchone())
        db.execute("UPDATE athlete_identity SET slot=4 WHERE athlete_id='second' AND slot=1")
        db.execute("UPDATE athlete_identity SET slot=1 WHERE athlete_id='native-athlete'")
        self.assertEqual({"mine","claimed","unassigned","old-native"}, {row[1] for row in db.execute(query,(20,0))})
        self.assertEqual([],db.execute("PRAGMA foreign_key_check").fetchall())
        for table, rows in before.items():
            self.assertEqual(rows, db.execute(f"SELECT * FROM {table}").fetchall())

    def test_v9_claims_assign_only_unassigned_workouts_and_preserve_source_evidence(self):
        db = self.database()
        initialize(db, 8)
        self.seed_native(db, 8)
        receipt(db)
        insert_workout(db, sid="unknown")
        insert_workout(db, sid="unlinked", athlete="unlinked-phone")
        insert_workout(db, sid="linked", athlete="phone-athlete")
        db.execute("UPDATE imported_workout SET quality_flags=32 WHERE session_id='unknown'")
        db.execute("INSERT INTO history_athlete_link VALUES (?,?,?,?)",
                   ("com.markrai.fitbaus.trainer", "phone-athlete", "native-athlete", 1000))
        db.execute("INSERT INTO imported_hr_sample VALUES (?,?,?,?,?,?,?)",
                   ("unknown", 0, ARCHIVE, 120, 0, "b" * 64, b'{}'))
        db.execute("INSERT INTO same_bike_epoch VALUES (1,'existing-epoch',1000)")
        db.commit()
        tables = ("imported_workout", "imported_hr_sample", "history_import_receipt",
                  "history_athlete_link", "athlete_identity", "workout_session", "same_bike_epoch")
        before = {table: db.execute(f"SELECT * FROM {table} ORDER BY rowid").fetchall() for table in tables}
        with db:
            upgrade(db, 8)
        self.assertEqual(0, db.execute("SELECT COUNT(*) FROM imported_workout_claim").fetchone()[0])
        self.assertEqual([("linked", "native-athlete", 0), ("unknown", None, 0), ("unlinked", None, 0)],
                         db.execute("SELECT * FROM imported_workout_ownership ORDER BY session_id").fetchall())
        method = NATIVE.split("fun claimUnassignedHistory(", 1)[1].split("fun importedOwnershipLabel(", 1)[0]
        self.assertIn("readCurrent(db)?.terminal != false", method)
        self.assertIn("count == expectedCount", method)
        self.assertIn("db.beginTransaction()", method)
        self.assertIn("db.setTransactionSuccessful()", method)
        self.assertIn("db.endTransaction()", method)
        expression = re.search(r'db\.execSQL\(\s*((?:"(?:[^"\\]|\\.)*"\s*(?:\+\s*)?)+),', method).group(1)
        sql = "".join(json.loads(token) for token in re.findall(r'"(?:[^"\\]|\\.)*"', expression))
        with db:
            db.execute(sql, ("native-athlete", 4000))
            self.assertEqual(2, db.execute("SELECT changes()").fetchone()[0])
            db.execute(sql, ("native-athlete", 5000))
            self.assertEqual(0, db.execute("SELECT changes()").fetchone()[0])
        self.assertEqual([("linked", "native-athlete", 0), ("unknown", "native-athlete", 1),
                          ("unlinked", "native-athlete", 1)],
                         db.execute("SELECT * FROM imported_workout_ownership ORDER BY session_id").fetchall())
        self.assertEqual([("unknown", "native-athlete", 4000), ("unlinked", "native-athlete", 4000)],
                         db.execute("SELECT * FROM imported_workout_claim ORDER BY session_id").fetchall())
        for table, rows in before.items():
            self.assertEqual(rows, db.execute(f"SELECT * FROM {table} ORDER BY rowid").fetchall())
        with self.assertRaises(sqlite3.IntegrityError):
            db.execute("INSERT INTO imported_workout_claim VALUES ('missing','native-athlete',5000)")
        with self.assertRaises(sqlite3.IntegrityError):
            db.execute("INSERT INTO imported_workout_claim VALUES ('linked','unknown-athlete',5000)")
        with db:
            insert_workout(db, sid="later-import")
        self.assertEqual((None, 0), db.execute(
            "SELECT native_athlete_id,claimed FROM imported_workout_ownership WHERE session_id='later-import'").fetchone())
        with db:
            db.execute("DELETE FROM imported_hr_sample WHERE session_id='unknown'")
            db.execute("DELETE FROM imported_workout WHERE session_id='unknown'")
        self.assertEqual([("unlinked", "native-athlete", 4000)],
                         db.execute("SELECT * FROM imported_workout_claim").fetchall())
        self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())

    def test_v8_configuration_epochs_do_not_retroactively_bind_history(self):
        db = self.database()
        initialize(db, 7)
        self.seed_native(db, 7)
        before = db.execute("SELECT * FROM workout_sample").fetchall()
        with db:
            upgrade(db, 7)
        self.assertEqual(before, db.execute("SELECT * FROM workout_sample").fetchall())
        self.assertEqual([("active-native", None), ("old-native", None)], db.execute(
            "SELECT id,same_bike_epoch FROM workout_session ORDER BY id").fetchall())
        db.execute("INSERT INTO same_bike_epoch VALUES (1,'first',3000)")
        db.execute("UPDATE workout_session SET same_bike_epoch='first' WHERE id='old-native'")
        db.execute("INSERT OR REPLACE INTO same_bike_epoch VALUES (1,'second',4000)")
        self.assertEqual(("first",), db.execute(
            "SELECT same_bike_epoch FROM workout_session WHERE id='old-native'").fetchone())
        self.assertEqual((0,), db.execute(
            "SELECT COUNT(*) FROM workout_session w JOIN same_bike_epoch e ON e.epoch_id=w.same_bike_epoch").fetchone())
        self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())

    def test_v7_provenance_upgrade_keeps_old_samples_unknown_and_profile_unchanged(self):
        db = self.database()
        initialize(db, 6)
        self.seed_native(db, 6)
        db.execute("INSERT INTO athlete_profile VALUES (?,?,?,?,?,?,?,?,?,?)",
                   ("native-athlete", 1, 40, 180, 70, None, 35, 1000, 2000, 2000))
        db.commit()
        before = db.execute("SELECT * FROM athlete_profile").fetchall()
        with db:
            upgrade(db, 6)
        self.assertEqual(before, db.execute("SELECT * FROM athlete_profile").fetchall())
        self.assertEqual([(135, None)], db.execute("SELECT value,evidence_source FROM workout_sample").fetchall())
        db.execute("INSERT INTO workout_sample VALUES (?,?,?,?,?,?,?)",
                   ("active-native", 1, "WATTS", 100, "next", 2250, "CONTROLLER_REPORTED_WATTS"))
        self.assertEqual(("CONTROLLER_REPORTED_WATTS",), db.execute(
            "SELECT evidence_source FROM workout_sample WHERE metric='WATTS'").fetchone())
        self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())

    def test_profile_upgrade_preserves_populated_v5_history_and_identity(self):
        db = self.database()
        initialize(db, 5)
        self.seed_native(db, 5)
        receipt(db)
        insert_workout(db, athlete="phone-athlete")
        db.execute("INSERT INTO imported_workout_preview VALUES (?,?)", ("phone-ride", "preview"))
        db.execute("INSERT INTO history_athlete_link VALUES (?,?,?,?)",
                   ("phone-package", "phone-athlete", "native-athlete", 1000))
        db.commit()
        tables = ("athlete_identity", "workout_session", "workout_summary", "workout_sample",
                  "imported_workout", "imported_workout_preview", "history_import_receipt", "history_athlete_link")
        before = {f"SELECT {','.join(row[1] for row in db.execute(f'PRAGMA table_info({table})'))} FROM {table}":
                  db.execute(f"SELECT * FROM {table}").fetchall() for table in tables}
        with db:
            upgrade(db, 5)
        self.assertEqual((0,), db.execute("SELECT COUNT(*) FROM athlete_profile").fetchone())
        db.execute("INSERT INTO athlete_profile VALUES (?,?,?,?,?,?,?,?,?,?)",
                   ("native-athlete", 1, 40, 180, 70, None, 35, 1000, 2000, 2000))
        db.execute("UPDATE athlete_profile SET age_years=NULL,user_vo2=NULL,vo2_observed_ms=NULL WHERE athlete_id=?",
                   ("native-athlete",))
        self.assertEqual((None, None, None), db.execute(
            "SELECT age_years,user_vo2,vo2_observed_ms FROM athlete_profile").fetchone())
        for query, rows in before.items():
            self.assertEqual(rows, db.execute(query).fetchall())
        with self.assertRaises(sqlite3.IntegrityError):
            db.execute("INSERT INTO athlete_profile VALUES (?,?,?,?,?,?,?,?,?,?)",
                       ("other", 1, None, None, None, None, None, 1000, 1000, None))
        self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())

    def test_preview_table_can_be_added_without_rewriting_v4_records(self):
        db = self.database()
        initialize(db, 4)
        self.seed_native(db, 4)
        receipt(db)
        raw = insert_workout(db)
        db.execute("INSERT INTO history_athlete_link VALUES (?,?,?,?)",
                   ("phone-package", "phone-athlete", "native-athlete", 1000))
        db.execute("INSERT INTO imported_hr_sample VALUES (?,?,?,?,?,?,?)",
                   ("orphan", 1, ARCHIVE, 0, 3, "b" * 64, b'{}'))
        db.commit()
        tables = ("imported_workout", "imported_hr_sample", "history_import_receipt",
                  "history_athlete_link", "workout_session", "workout_summary", "workout_sample")
        before = {f"SELECT {','.join(row[1] for row in db.execute(f'PRAGMA table_info({table})'))} FROM {table} ORDER BY rowid":
                  db.execute(f"SELECT * FROM {table} ORDER BY rowid").fetchall() for table in tables}
        with db:
            upgrade(db, 4)
            db.execute("INSERT INTO imported_workout_preview VALUES (?,?)",
                       ("phone-ride", "Reported zone Unknown"))
        for query, rows in before.items():
            self.assertEqual(rows, db.execute(query).fetchall())
        self.assertEqual((raw,), db.execute("SELECT original_row_json FROM imported_workout").fetchone())
        self.assertEqual(("Reported zone Unknown",), db.execute(
            "SELECT subtitle FROM imported_workout_preview").fetchone())
        with self.assertRaises(sqlite3.IntegrityError):
            db.execute("INSERT INTO imported_workout_preview VALUES ('missing','test')")
        self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())

    def test_unified_page_query_reads_previews_without_raw_json(self):
        db = self.database()
        initialize(db, 10)
        self.seed_native(db, 5)
        receipt(db)
        insert_workout(db)
        insert_workout(db, sid="old-phone")
        db.execute("UPDATE imported_workout SET started_ms=500 WHERE session_id='old-phone'")
        db.execute("INSERT INTO imported_workout_preview VALUES (?,?)", ("phone-ride", "preview"))
        db.execute("INSERT INTO imported_workout_preview VALUES (?,?)", ("old-phone", "older preview"))
        repository = (HOST / "UnifiedHistoryRepository.kt").read_text(encoding="utf-8")
        query = re.search(r'val sql = """(.*?)"""\.trimIndent\(\)', repository, re.S).group(1)
        self.assertNotIn("original_row_json", query)
        rows = db.execute(query, (2, 0)).fetchall()
        self.assertEqual([("IMPORTED", "phone-ride"), ("NATIVE", "old-native")],
                         [(row[0], row[1]) for row in rows])
        self.assertEqual("preview", rows[0][13])
        self.assertIsNone(rows[1][13])
        next_page = db.execute(query, (2, 2)).fetchall()
        self.assertEqual(1, len(next_page))
        self.assertEqual("old-phone", next_page[0][1])
        self.assertEqual("older preview", next_page[0][13])

    def test_history_delete_statements_preserve_other_workouts_and_receipts(self):
        db = self.database()
        initialize(db, 5)
        self.seed_native(db, 5)
        receipt(db)
        insert_workout(db, sid="old-native")
        insert_workout(db, sid="other-phone")
        for sid in ("old-native", "other-phone"):
            db.execute("INSERT INTO imported_workout_preview VALUES (?,?)", (sid, "preview"))
            db.execute("INSERT INTO imported_hr_sample VALUES (?,?,?,?,?,?,?)",
                       (sid, 0, ARCHIVE, 120, 0, "b" * 64, b'{}'))
            db.execute("INSERT INTO imported_bike_telemetry VALUES (?,?,?,?,?,?,?)",
                       (sid, 0, ARCHIVE, "phone-athlete", 0, "b" * 64, b'{}'))
        db.execute("INSERT INTO imported_hr_sample VALUES (?,?,?,?,?,?,?)",
                   ("orphan", 0, ARCHIVE, 120, 1, "b" * 64, b'{}'))
        db.execute("INSERT INTO workout_sample (session_id,active_sec,metric,value,source_id,received_elapsed_ms) VALUES (?,?,?,?,?,?)",
                   ("old-native", 0, "HR", 120, "native-old", 1250))
        db.commit()
        deletion = NATIVE.split("fun deleteHistory(", 1)[1].split("fun unifiedHistory(", 1)[0]
        native = deletion.split("db.delete(\"workout_sample\"", 1)[0]
        self.assertIn("readCurrent(db)?.terminal != false", native)
        statements = re.findall(r'db\.delete\("([^"]+)", "([^"]+)", args\)', deletion)
        self.assertEqual(["workout_sample", "workout_summary", "workout_session",
                          "imported_hr_sample", "imported_bike_telemetry",
                          "imported_workout_preview", "imported_workout"],
                         [table for table, _ in statements])
        def remove(operations):
            for table, where in operations:
                db.execute(f"DELETE FROM {table} WHERE {where}", ("old-native",))
        with db:
            remove(statements[3:])
        self.assertEqual(("other-phone",), db.execute("SELECT session_id FROM imported_workout").fetchone())
        self.assertEqual([("orphan",), ("other-phone",)], db.execute(
            "SELECT session_id FROM imported_hr_sample ORDER BY session_id").fetchall())
        self.assertEqual(("other-phone",), db.execute("SELECT session_id FROM imported_bike_telemetry").fetchone())
        self.assertEqual(("other-phone",), db.execute("SELECT session_id FROM imported_workout_preview").fetchone())
        self.assertEqual(("old-native",), db.execute("SELECT session_id FROM workout_summary").fetchone())
        self.assertEqual((ARCHIVE,), db.execute("SELECT archive_sha256 FROM history_import_receipt").fetchone())
        with db:
            remove(statements[:3])
        self.assertEqual((0,), db.execute("SELECT COUNT(*) FROM workout_summary").fetchone())
        self.assertEqual(("active-native",), db.execute("SELECT id FROM workout_session").fetchone())
        self.assertEqual(("active-native",), db.execute("SELECT session_id FROM workout_sample").fetchone())
        self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())

    def test_import_storage_preserves_unknowns_original_bytes_and_orphans(self):
        db = self.database()
        initialize(db, 4)
        self.seed_native(db, 3)
        receipt(db)
        raw = insert_workout(db)
        hr = b'{"session_id":"orphan","timestamp_sec":1,"hr":0}'
        db.execute("INSERT INTO imported_hr_sample VALUES (?,?,?,?,?,?,?)",
                   ("orphan", 1, ARCHIVE, 0, 3, hashlib.sha256(hr).hexdigest(), hr))
        bike = b'{"sample":{"desiredResistance":9,"commandedResistance":8}}'
        db.execute("INSERT INTO imported_bike_telemetry VALUES (?,?,?,?,?,?,?)",
                   ("phone-ride", 600, ARCHIVE, "phone-athlete", 4,
                    hashlib.sha256(bike).hexdigest(), bike))
        self.assertEqual((None, None, None, 2.5, raw), db.execute(
            "SELECT source_athlete_id,active_ms,paused_ms,duration_minutes,original_row_json "
            "FROM imported_workout").fetchone())
        self.assertEqual(("orphan", 0.0, hr), db.execute(
            "SELECT session_id,hr,original_row_json FROM imported_hr_sample").fetchone())
        self.assertEqual((600, bike), db.execute(
            "SELECT active_sec,original_row_json FROM imported_bike_telemetry").fetchone())
        self.assertEqual((2,), db.execute("SELECT COUNT(*) FROM workout_session").fetchone())
        self.assertEqual((0,), db.execute("SELECT COUNT(*) FROM history_athlete_link").fetchone())
        self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())

    def test_receipts_and_primary_keys_reject_conflicting_inserts(self):
        db = self.database()
        initialize(db, 4)
        with self.assertRaises(sqlite3.IntegrityError):
            insert_workout(db)
        receipt(db)
        insert_workout(db)
        with self.assertRaises(sqlite3.IntegrityError):
            receipt(db)
        with self.assertRaises(sqlite3.IntegrityError):
            insert_workout(db)
        row = ("phone-ride", 0, ARCHIVE, 0, 0, "b" * 64, b"{}")
        db.execute("INSERT INTO imported_hr_sample VALUES (?,?,?,?,?,?,?)", row)
        with self.assertRaises(sqlite3.IntegrityError):
            db.execute("INSERT INTO imported_hr_sample VALUES (?,?,?,?,?,?,?)", row)
        with self.assertRaises(sqlite3.IntegrityError):
            db.execute("UPDATE imported_workout SET active_ms=-1")

    def test_athlete_link_requires_existing_native_identity(self):
        db = self.database()
        initialize(db, 4)
        with self.assertRaises(sqlite3.IntegrityError):
            db.execute("INSERT INTO history_athlete_link VALUES (?,?,?,?)",
                       ("phone-package", "phone-athlete", "missing-native", 1000))
        db.execute("INSERT INTO athlete_identity VALUES (1,'native-athlete')")
        db.execute("INSERT INTO history_athlete_link VALUES (?,?,?,?)",
                   ("phone-package", "phone-athlete", "native-athlete", 1000))
        self.assertEqual(("phone-athlete", "native-athlete"), db.execute(
            "SELECT source_athlete_id,native_athlete_id FROM history_athlete_link").fetchone())

    def test_transaction_failure_does_not_leave_partial_history(self):
        db = self.database()
        initialize(db, 4)
        db.commit()
        with self.assertRaises(sqlite3.IntegrityError):
            with db:
                receipt(db)
                insert_workout(db)
                insert_workout(db)
        self.assertEqual((0,), db.execute("SELECT COUNT(*) FROM history_import_receipt").fetchone())
        self.assertEqual((0,), db.execute("SELECT COUNT(*) FROM imported_workout").fetchone())


if __name__ == "__main__":
    unittest.main()
