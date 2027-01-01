// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.fitbaus.workout.FinishReason
import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.WorkoutEvidenceBuffer
import com.fitbaus.workout.WorkoutEvidenceSource
import com.fitbaus.workout.NativeWorkoutResponse
import com.fitbaus.workout.NativeWorkoutResponseDeriver
import com.fitbaus.workout.ResponseObservation
import com.fitbaus.workout.WorkoutHistoryEntry
import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.WorkoutMetricStats
import com.fitbaus.workout.WorkoutMetricReading
import com.fitbaus.workout.WorkoutRepository
import com.fitbaus.workout.WorkoutSession
import com.fitbaus.workout.WorkoutStatus
import com.fitbaus.workout.WorkoutSummary
import java.util.UUID

internal class NativeWorkoutDatabase(context: Context, databaseName: String = "fitbaus-workouts.db") :
    SQLiteOpenHelper(context.applicationContext, databaseName, null, 11), WorkoutRepository {
    private val filesDir = context.applicationContext.filesDir
    private val importedProgressionCache = if (databaseName == "fitbaus-workouts.db")
        ImportedProgressionCache(java.io.File(context.applicationContext.cacheDir, "imported-progression.cache"))
        else null
    private val evidence = WorkoutEvidenceBuffer()

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(db.version >= 10)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE athlete_identity (slot INTEGER PRIMARY KEY CHECK(slot=1), athlete_id TEXT NOT NULL UNIQUE)")
        db.execSQL("CREATE TABLE workout_session (id TEXT PRIMARY KEY NOT NULL, athlete_id TEXT NOT NULL REFERENCES athlete_identity(athlete_id), " +
            "slot INTEGER UNIQUE CHECK(slot=1 OR slot IS NULL), revision INTEGER NOT NULL, status TEXT NOT NULL, " +
            "started_ms INTEGER NOT NULL, checkpoint_ms INTEGER NOT NULL, active_ms INTEGER NOT NULL, paused_ms INTEGER NOT NULL, " +
            "segment_ms INTEGER, unknown_gap INTEGER NOT NULL, ended_ms INTEGER, finish_reason TEXT)")
        db.execSQL("CREATE TABLE workout_summary (session_id TEXT PRIMARY KEY NOT NULL REFERENCES workout_session(id), " +
            "schema_version INTEGER NOT NULL, athlete_id TEXT NOT NULL REFERENCES athlete_identity(athlete_id), " +
            "started_ms INTEGER NOT NULL, ended_ms INTEGER NOT NULL, active_ms INTEGER NOT NULL, paused_ms INTEGER NOT NULL, " +
            "unknown_gap INTEGER NOT NULL, finish_reason TEXT NOT NULL)")
        db.execSQL("CREATE INDEX workout_summary_started ON workout_summary(athlete_id, started_ms)")
        createEvidence(db)
        addStructuredColumns(db)
        createImportedHistory(db)
        createHistoryPreviews(db)
        createAthleteProfile(db)
        addEvidenceProvenance(db)
        createSameBikeEpoch(db)
        createHistoryClaims(db)
        expandAthleteIdentity(db)
        createPreWorkoutHrv(db)
    }

    private fun createImportedHistory(db: SQLiteDatabase) {
        ImportedHistorySchema.statements.forEach { db.execSQL(it) }
    }

    private fun createHistoryPreviews(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE imported_workout_preview (session_id TEXT PRIMARY KEY NOT NULL " +
            "REFERENCES imported_workout(session_id), subtitle TEXT NOT NULL)")
    }

    private fun backfillHistoryPreviews(db: SQLiteDatabase) {
        db.rawQuery("SELECT session_id, original_row_json FROM imported_workout ORDER BY session_id", null).use { cursor ->
            while (cursor.moveToNext()) {
                val summary = HistoryJson.parse(cursor.getBlob(1)).historyObject()["summary"].historyObject()
                db.insertOrThrow("imported_workout_preview", null, ContentValues().apply {
                    put("session_id", cursor.getString(0))
                    put("subtitle", HistoryPresentation.importedSummarySubtitle(summary))
                })
            }
        }
    }

    private fun addStructuredColumns(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE workout_session ADD COLUMN frozen_plan TEXT")
        db.execSQL("ALTER TABLE workout_session ADD COLUMN early_cooldown_ms INTEGER")
    }

    private fun createEvidence(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE workout_sample (session_id TEXT NOT NULL REFERENCES workout_session(id), " +
            "active_sec INTEGER NOT NULL CHECK(active_sec>=0), metric TEXT NOT NULL, value INTEGER NOT NULL, " +
            "source_id TEXT NOT NULL, received_elapsed_ms INTEGER NOT NULL, " +
            "PRIMARY KEY(session_id, active_sec, metric), UNIQUE(session_id, metric, source_id))")
        db.execSQL("CREATE INDEX workout_summary_history ON workout_summary(started_ms DESC, session_id DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..10 && newVersion == 11) { "Unsupported native workout schema migration $oldVersion to $newVersion" }
        if (oldVersion < 2) createEvidence(db)
        if (oldVersion < 3) addStructuredColumns(db)
        if (oldVersion < 4) createImportedHistory(db)
        if (oldVersion < 5) {
            createHistoryPreviews(db)
            backfillHistoryPreviews(db)
        }
        if (oldVersion < 6) createAthleteProfile(db)
        if (oldVersion < 7) addEvidenceProvenance(db)
        if (oldVersion < 8) createSameBikeEpoch(db)
        if (oldVersion < 9) createHistoryClaims(db)
        if (oldVersion < 10) expandAthleteIdentity(db)
        createPreWorkoutHrv(db)
    }

    private fun createAthleteProfile(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE athlete_profile (athlete_id TEXT PRIMARY KEY NOT NULL REFERENCES athlete_identity(athlete_id), " +
            "schema_version INTEGER NOT NULL CHECK(schema_version=1), age_years REAL, body_mass_lbs REAL, height_inches REAL, " +
            "sex TEXT CHECK(sex IN ('male','female')), user_vo2 REAL, created_ms INTEGER NOT NULL CHECK(created_ms>0), " +
            "updated_ms INTEGER NOT NULL CHECK(updated_ms>=created_ms), vo2_observed_ms INTEGER, " +
            "CHECK((user_vo2 IS NULL AND vo2_observed_ms IS NULL) OR (user_vo2 IS NOT NULL AND " +
            "vo2_observed_ms IS NOT NULL AND vo2_observed_ms BETWEEN created_ms AND updated_ms)))")
    }

    private fun addEvidenceProvenance(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE workout_sample ADD COLUMN evidence_source TEXT")
    }

    private fun createSameBikeEpoch(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE same_bike_epoch (slot INTEGER PRIMARY KEY CHECK(slot=1), epoch_id TEXT NOT NULL UNIQUE, " +
            "confirmed_ms INTEGER NOT NULL CHECK(confirmed_ms>0))")
        db.execSQL("ALTER TABLE workout_session ADD COLUMN same_bike_epoch TEXT")
    }

    private fun createHistoryClaims(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE imported_workout_claim (session_id TEXT PRIMARY KEY NOT NULL " +
            "REFERENCES imported_workout(session_id) ON DELETE CASCADE, " +
            "native_athlete_id TEXT NOT NULL REFERENCES athlete_identity(athlete_id), " +
            "claimed_ms INTEGER NOT NULL CHECK(claimed_ms>0))")
        db.execSQL("CREATE VIEW imported_workout_ownership AS SELECT w.session_id, " +
            "COALESCE(c.native_athlete_id,l.native_athlete_id) AS native_athlete_id, " +
            "CASE WHEN c.session_id IS NULL THEN 0 ELSE 1 END AS claimed " +
            "FROM imported_workout w JOIN history_import_receipt r ON r.archive_sha256=w.archive_sha256 " +
            "LEFT JOIN history_athlete_link l ON l.source_package=r.source_package AND l.source_athlete_id=w.source_athlete_id " +
            "LEFT JOIN imported_workout_claim c ON c.session_id=w.session_id")
    }

    private fun expandAthleteIdentity(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE athlete_identity_new (slot INTEGER PRIMARY KEY CHECK(slot>=1), athlete_id TEXT NOT NULL UNIQUE)")
        db.execSQL("INSERT INTO athlete_identity_new(slot,athlete_id) SELECT slot,athlete_id FROM athlete_identity")
        db.execSQL("DROP TABLE athlete_identity")
        db.execSQL("ALTER TABLE athlete_identity_new RENAME TO athlete_identity")
        db.execSQL("CREATE TABLE athlete_display_name (athlete_id TEXT PRIMARY KEY NOT NULL " +
            "REFERENCES athlete_identity(athlete_id), display_name TEXT NOT NULL CHECK(length(display_name) BETWEEN 1 AND 40))")
        check(db.rawQuery("PRAGMA foreign_key_check", null).use { !it.moveToFirst() }) { "Athlete migration broke a reference" }
    }

    private fun activeId(db: SQLiteDatabase): String? =
        db.rawQuery("SELECT athlete_id FROM athlete_identity WHERE slot=1", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun <T> readForAthlete(expectedId: String, read: () -> T): T {
        check(activeId(readableDatabase) == expectedId) { "Selected athlete changed; reopen screen" }
        val result = read()
        check(activeId(readableDatabase) == expectedId) { "Selected athlete changed; reopen screen" }
        return result
    }

    fun localAthletes(): List<LocalAthlete> {
        athleteId()
        return readAthletes(readableDatabase)
    }

    private fun readAthletes(db: SQLiteDatabase): List<LocalAthlete> =
        db.rawQuery("SELECT a.athlete_id,COALESCE(n.display_name,'Athlete 1'),a.slot FROM athlete_identity a " +
            "LEFT JOIN athlete_display_name n ON n.athlete_id=a.athlete_id ORDER BY a.slot", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(LocalAthlete(cursor.getString(0), cursor.getString(1), cursor.getInt(2) == 1))
            }
        }

    fun changeAthlete(expectedId: String, change: LocalAthleteChange): LocalAthlete {
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(readCurrent(db)?.terminal != false) { "Finish the current workout before changing athlete" }
            check(activeId(db) == expectedId) { "Selected athlete changed; reopen Profile" }
            val athletes = readAthletes(db)
            val active = athletes.single { it.active }
            fun name(value: String, except: String? = null): String {
                val normalized = LocalAthleteName.validate(value)
                require(athletes.none { it.id != except && it.name.equals(normalized, ignoreCase = true) }) {
                    "That athlete name is already in use"
                }
                return normalized
            }
            fun writeName(id: String, value: String) {
                check(db.insertWithOnConflict("athlete_display_name", null, ContentValues().apply {
                    put("athlete_id", id)
                    put("display_name", value)
                }, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
            }
            fun freeSlot(): Long = db.rawQuery("SELECT COALESCE(MAX(slot),0)+1 FROM athlete_identity", null).use {
                check(it.moveToFirst())
                it.getLong(0)
            }
            val target = when (change) {
                is LocalAthleteChange.Rename -> {
                    writeName(active.id, name(change.name, active.id))
                    active.id
                }
                is LocalAthleteChange.Create -> {
                    require(athletes.size < 32) { "Maximum 32 local athletes" }
                    val display = name(change.name)
                    val id = UUID.randomUUID().toString()
                    db.insertOrThrow("athlete_identity", null, ContentValues().apply {
                        put("slot", freeSlot())
                        put("athlete_id", id)
                    })
                    writeName(id, display)
                    id
                }
                is LocalAthleteChange.Select -> {
                    require(athletes.any { it.id == change.id }) { "Unknown athlete" }
                    change.id
                }
            }
            if (target != active.id) {
                check(db.update("athlete_identity", ContentValues().apply { put("slot", freeSlot()) },
                    "athlete_id=? AND slot=1", arrayOf(active.id)) == 1)
                check(db.update("athlete_identity", ContentValues().apply { put("slot", 1) },
                    "athlete_id=?", arrayOf(target)) == 1)
            }
            val selected = readAthletes(db).single { it.active }
            check(selected.id == target)
            db.setTransactionSuccessful()
            return selected
        } finally {
            db.endTransaction()
        }
    }

    fun claimUnassignedHistory(expectedCount: Int, expectedAthleteId: String? = null): Int {
        require(expectedCount > 0)
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(readCurrent(db)?.terminal != false) { "Finish the current workout before claiming history" }
            val owner = db.rawQuery("SELECT athlete_id FROM athlete_identity WHERE slot=1", null).use {
                check(it.moveToFirst()) { "No current athlete" }
                it.getString(0)
            }
            check(expectedAthleteId == null || expectedAthleteId == owner) { "Selected athlete changed; confirm again" }
            val count = db.rawQuery("SELECT COUNT(*) FROM imported_workout_ownership WHERE native_athlete_id IS NULL", null).use {
                check(it.moveToFirst())
                it.getInt(0)
            }
            check(count == expectedCount) { "Unassigned history changed; refresh and confirm again" }
            db.execSQL("INSERT INTO imported_workout_claim(session_id,native_athlete_id,claimed_ms) " +
                "SELECT session_id,?,? FROM imported_workout_ownership WHERE native_athlete_id IS NULL",
                arrayOf(owner, System.currentTimeMillis().coerceAtLeast(1)))
            check(db.rawQuery("SELECT changes()", null).use { it.moveToFirst() && it.getInt(0) == count })
            db.setTransactionSuccessful()
            return count
        } finally {
            db.endTransaction()
        }
    }

    fun importedOwnershipLabel(key: HistoryKey): String {
        require(key.origin == HistoryOrigin.IMPORTED)
        return readableDatabase.rawQuery(
            "SELECT o.native_athlete_id,o.claimed,a.athlete_id FROM imported_workout_ownership o " +
                "LEFT JOIN athlete_identity a ON a.slot=1 WHERE o.session_id=?", arrayOf(key.sessionId)).use {
            if (!it.moveToFirst() || it.isNull(0)) "Unassigned"
            else if (it.isNull(2) || it.getString(0) != it.getString(2)) "Assigned to another athlete"
            else if (it.getInt(1) != 0) "Claimed by current athlete"
            else "Linked to current athlete"
        }
    }

    fun confirmSameBikeConfiguration(expectedAthleteId: String? = null): SameBikeEpoch {
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(readCurrent(db)?.terminal != false) { "Finish the current workout before changing equipment configuration" }
            check(expectedAthleteId == null || activeId(db) == expectedAthleteId) { "Selected athlete changed; confirm again" }
            val previous = SameBikeReader(db).epoch()
            val now = System.currentTimeMillis().coerceAtLeast(1)
            check(previous == null || now >= previous.confirmedMs) { "Clock moved backwards" }
            val epoch = SameBikeEpoch(UUID.randomUUID().toString(), now)
            db.insertWithOnConflict("same_bike_epoch", null, ContentValues().apply {
                put("slot", 1)
                put("epoch_id", epoch.id)
                put("confirmed_ms", epoch.confirmedMs)
            }, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
            db.setTransactionSuccessful()
            return epoch
        } finally {
            db.endTransaction()
        }
    }

    fun sameBikeComparison(): SameBikeComparison = SameBikeReader(readableDatabase).read()

    private fun readProfile(db: SQLiteDatabase, id: String): NativeAthleteProfile? =
        db.rawQuery("SELECT schema_version,age_years,body_mass_lbs,height_inches,sex,user_vo2,created_ms,updated_ms," +
            "vo2_observed_ms FROM athlete_profile WHERE athlete_id=?", arrayOf(id)).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            check(cursor.getInt(0) == 1)
            fun number(index: Int): Double? = if (cursor.isNull(index)) null else cursor.getDouble(index)
            NativeAthleteProfile(id, AthleteDemographics(number(1), number(2), number(3),
                if (cursor.isNull(4)) null else cursor.getString(4), number(5)),
                cursor.getLong(6), cursor.getLong(7), if (cursor.isNull(8)) null else cursor.getLong(8))
        }

    fun loadAthleteProfile(): NativeAthleteProfile? {
        val db = readableDatabase
        val id = db.rawQuery("SELECT athlete_id FROM athlete_identity WHERE slot=1", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: return null
        return readProfile(db, id)
    }

    fun saveAthleteProfile(values: AthleteDemographics, expectedAthleteId: String? = null): NativeAthleteProfile {
        val id = athleteId()
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(activeId(db) == id && (expectedAthleteId == null || id == expectedAthleteId)) { "Selected athlete changed; reopen Profile" }
            val existing = readProfile(db, id)
            val now = System.currentTimeMillis().coerceAtLeast(1)
            val profile = existing?.edited(values, now)
                ?: NativeAthleteProfile(id, values, now, now, now.takeIf { values.userVo2 != null })
            if (profile != existing) {
                val data = ContentValues().apply {
                    put("athlete_id", id)
                    put("schema_version", 1)
                    put("age_years", values.ageYears)
                    put("body_mass_lbs", values.bodyMassLbs)
                    put("height_inches", values.heightInches)
                    put("sex", values.sex)
                    put("user_vo2", values.userVo2)
                    put("created_ms", profile.createdMs)
                    put("updated_ms", profile.updatedMs)
                    put("vo2_observed_ms", profile.vo2ObservedMs)
                }
                if (existing == null) db.insertOrThrow("athlete_profile", null, data)
                else check(db.update("athlete_profile", data, "athlete_id=?", arrayOf(id)) == 1)
            }
            db.setTransactionSuccessful()
            return profile
        } finally {
            db.endTransaction()
        }
    }

    fun adaptiveResponses(athleteId: String, now: Long): AdaptiveResponseSet =
        readForAthlete(athleteId) { AdaptiveResponseReader(this, readableDatabase).read(athleteId, now) }

    fun recommendationHistory(athleteId: String, now: Long): List<RecommendationRide> =
        readForAthlete(athleteId) { RecommendationHistoryReader(readableDatabase).read(athleteId, now) }

    fun historicalProgression(detailed: Boolean): HistoricalProgression =
        HistoricalProgressionReader(readableDatabase, importedProgressionCache).read(detailed)

    fun historicalProfileOverview(): HistoricalProfileOverview = HistoricalProfileOverviewReader(readableDatabase).read()

    fun profileEvidenceInventory(): ProfileEvidenceInventory = ProfileEvidenceReader(readableDatabase).read()

    fun historicalWorkloadComparison(): HistoricalWorkloadComparison = HistoricalWorkloadReader(readableDatabase).read()

    private fun createPreWorkoutHrv(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE pre_workout_hrv (session_id TEXT PRIMARY KEY NOT NULL " +
            "REFERENCES workout_session(id) ON DELETE CASCADE, algorithm TEXT NOT NULL, " +
            "ended_ms INTEGER NOT NULL CHECK(ended_ms>0), rmssd_ms REAL NOT NULL CHECK(rmssd_ms>=0), " +
            "mean_hr REAL NOT NULL CHECK(mean_hr BETWEEN 30 AND 250), duration_ms REAL NOT NULL CHECK(duration_ms BETWEEN 59000 AND 62000), " +
            "intervals INTEGER NOT NULL CHECK(intervals>=16), pairs INTEGER NOT NULL CHECK(pairs=intervals-1), " +
            "retransmits INTEGER NOT NULL CHECK(retransmits>=0))")
    }

    fun attachPreWorkoutHrv(session: WorkoutSession, candidate: PreWorkoutHrv) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(activeId(db) == candidate.scope.athleteId && session.athleteId == candidate.scope.athleteId)
            check(readCurrent(db) == session && session.status == WorkoutStatus.RUNNING)
            check(session.startedWallMs - candidate.endedWallMs in 0L..30_000L)
            db.insertOrThrow("pre_workout_hrv", null, ContentValues().apply {
                put("session_id", session.id)
                put("algorithm", PreWorkoutHrvCapture.ALGORITHM)
                put("ended_ms", candidate.endedWallMs)
                put("rmssd_ms", candidate.rmssdMs)
                put("mean_hr", candidate.meanHrBpm)
                put("duration_ms", candidate.durationMs)
                put("intervals", candidate.intervals)
                put("pairs", candidate.pairs)
                put("retransmits", candidate.retransmits)
            })
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun preWorkoutHrvHistory(athleteId: String): List<StoredPreWorkoutHrv> =
        readForAthlete(athleteId) {
            readableDatabase.rawQuery("SELECT h.ended_ms,h.rmssd_ms,h.mean_hr,h.duration_ms,h.intervals,h.pairs,h.retransmits,h.algorithm " +
                "FROM pre_workout_hrv h JOIN workout_session w ON w.id=h.session_id " +
                "JOIN workout_summary s ON s.session_id=w.id AND s.athlete_id=w.athlete_id " +
                "WHERE w.athlete_id=? AND w.status='COMPLETED' ORDER BY h.ended_ms,h.session_id",
                arrayOf(athleteId)).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(StoredPreWorkoutHrv(cursor.getLong(0), cursor.getDouble(1),
                        cursor.getDouble(2), cursor.getDouble(3), cursor.getInt(4), cursor.getInt(5),
                        cursor.getInt(6), cursor.getString(7)))
                }
            }
        }

    fun clearPending() = evidence.clear()

    fun observe(session: WorkoutSession, metric: WorkoutMetric, reading: WorkoutMetricReading, nowMs: Long) {
        evidence.observe(session, metric, reading, nowMs)
    }

    fun history(offset: Int): List<WorkoutHistoryEntry> {
        require(offset >= 0)
        return nativeHistoryQuery("WHERE s.athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1) ORDER BY s.started_ms DESC, s.session_id DESC LIMIT 20 OFFSET ?", arrayOf(offset.toString()))
    }

    fun nativeWorkout(key: HistoryKey): WorkoutHistoryEntry? {
        require(key.origin == HistoryOrigin.NATIVE)
        return nativeHistoryQuery("WHERE s.session_id=? AND s.athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1)", arrayOf(key.sessionId)).singleOrNull()
    }

    private fun nativeHistoryQuery(clause: String, args: Array<String>): List<WorkoutHistoryEntry> {
        val db = readableDatabase
        val summaries = db.rawQuery("SELECT s.session_id, s.athlete_id, s.started_ms, s.ended_ms, s.active_ms, s.paused_ms, " +
            "s.unknown_gap, s.finish_reason, s.schema_version, w.frozen_plan, w.early_cooldown_ms FROM workout_summary s " +
            "JOIN workout_session w ON w.id=s.session_id $clause", args).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val version = c.getInt(8)
                    check(version == 1 || version == WorkoutSummary.SCHEMA_VERSION)
                    val plan = if (c.isNull(9)) null else FrozenWorkoutPlan(c.getString(9))
                    val early = if (c.isNull(10)) null else c.getLong(10)
                    check(version != 1 || (plan == null && early == null))
                    add(WorkoutSummary(c.getString(0), c.getString(1), c.getLong(2), c.getLong(3), c.getLong(4),
                        c.getLong(5), c.getInt(6) != 0, FinishReason.valueOf(c.getString(7)), plan, early))
                }
            }
        }
        return summaries.map { summary ->
            val stats = db.rawQuery("SELECT metric, COUNT(*), SUM(value), MIN(value), MAX(value) FROM workout_sample " +
                "WHERE session_id=? AND active_sec<? GROUP BY metric",
                arrayOf(summary.sessionId, (summary.activeMs / 1000L).toString())).use { c ->
                buildMap {
                    while (c.moveToNext()) put(WorkoutMetric.valueOf(c.getString(0)),
                        WorkoutMetricStats(c.getLong(1), c.getLong(2), c.getInt(3), c.getInt(4)))
                }
            }
            WorkoutHistoryEntry(summary, stats)
        }
    }

    fun nativeWorkoutResponse(summary: WorkoutSummary): NativeWorkoutResponse? {
        if (summary.frozenPlan == null || summary.athleteId != activeId(readableDatabase)) return null
        val db = readableDatabase
        return db.rawQuery("SELECT active_sec,metric,value,evidence_source FROM workout_sample " +
            "WHERE session_id=? AND active_sec<? ORDER BY active_sec,metric",
            arrayOf(summary.sessionId, (summary.activeMs / 1000).toString())).use { cursor ->
            val observations = sequence {
                while (cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val source = if (cursor.isNull(3)) WorkoutEvidenceSource.UNKNOWN else
                        WorkoutEvidenceSource.valueOf(cursor.getString(3))
                    yield(ResponseObservation(cursor.getLong(0), WorkoutMetric.valueOf(cursor.getString(1)),
                        cursor.getDouble(2), source))
                }
            }
            NativeWorkoutResponseDeriver.derive(summary, observations)
        }
    }

    fun nativeHistoryPlots(key: HistoryKey, activeMs: Long, recovery: RecoveryCollector? = null): List<HistoryPlot> {
        require(key.origin == HistoryOrigin.NATIVE)
        val seconds = activeMs / 1000
        val builders = WorkoutMetric.values().associateWith { HistoryPlotBuilder(it, seconds) }
        readableDatabase.rawQuery("SELECT active_sec,metric,value FROM workout_sample " +
            "WHERE session_id=? AND active_sec<? AND EXISTS(SELECT 1 FROM workout_summary s WHERE s.session_id=workout_sample.session_id " +
            "AND s.athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1)) ORDER BY active_sec",
            arrayOf(key.sessionId, seconds.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val metric = WorkoutMetric.valueOf(cursor.getString(1))
                val second = cursor.getLong(0)
                val value = cursor.getDouble(2)
                builders.getValue(metric).add(second, value)
                recovery?.observe(metric, second, value)
            }
        }
        return WorkoutMetric.values().map { builders.getValue(it).result() }
    }

    fun importHistory(file: java.io.File, expectedSha: String, linkConfirmed: Boolean = false,
        onProgress: (Long, Long) -> Unit = { _, _ -> }): HistoryImportResult =
        NativeHistoryImporter(writableDatabase,
            { android.os.StatFs(filesDir.absolutePath).availableBytes },
            { System.currentTimeMillis() }).import(file, expectedSha, linkConfirmed, onProgress)

    fun deleteHistory(key: HistoryKey): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(readCurrent(db)?.terminal != false) { "Finish the current workout before deleting history" }
            val args = arrayOf(key.sessionId)
            val exists = when (key.origin) {
                HistoryOrigin.NATIVE -> db.rawQuery(
                    "SELECT 1 FROM workout_summary s JOIN workout_session w ON w.id=s.session_id " +
                        "WHERE s.session_id=? AND w.status='COMPLETED' AND s.athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1)", args).use { it.moveToFirst() }
                HistoryOrigin.IMPORTED -> db.rawQuery(
                    "SELECT 1 FROM imported_workout_ownership WHERE session_id=? AND " +
                        "(native_athlete_id IS NULL OR native_athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1))", args).use { it.moveToFirst() }
            }
            if (!exists) return false
            when (key.origin) {
                HistoryOrigin.NATIVE -> {
                    db.delete("workout_sample", "session_id=?", args)
                    check(db.delete("workout_summary", "session_id=?", args) == 1)
                    check(db.delete("workout_session", "id=? AND status='COMPLETED'", args) == 1)
                }
                HistoryOrigin.IMPORTED -> {
                    db.delete("imported_hr_sample", "session_id=?", args)
                    db.delete("imported_bike_telemetry", "session_id=?", args)
                    db.delete("imported_workout_preview", "session_id=?", args)
                    check(db.delete("imported_workout", "session_id=?", args) == 1)
                }
            }
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    fun unifiedHistory(offset: Int, limit: Int = 20): List<UnifiedHistoryListing> =
        UnifiedHistoryRepository(readableDatabase).list(offset, limit)

    fun importedWorkout(key: HistoryKey): ImportedHistoryRecord? =
        UnifiedHistoryRepository(readableDatabase).importedWorkout(key)

    fun importedSamples(key: HistoryKey, store: HistoryStore, afterSecond: Long = -1,
        limit: Int = 100): List<ImportedHistoryRecord> =
        UnifiedHistoryRepository(readableDatabase).importedSamples(key, store, afterSecond, limit)

    override fun athleteId(): String {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val existing = db.rawQuery("SELECT athlete_id FROM athlete_identity WHERE slot=1", null).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            val id = existing ?: UUID.randomUUID().toString().also {
                db.insertOrThrow("athlete_identity", null, ContentValues().apply {
                    put("slot", 1)
                    put("athlete_id", it)
                })
            }
            db.setTransactionSuccessful()
            return id
        } finally {
            db.endTransaction()
        }
    }

    override fun current(): WorkoutSession? = readCurrent(readableDatabase)

    private fun readCurrent(db: SQLiteDatabase): WorkoutSession? =
        db.rawQuery("SELECT id, athlete_id, revision, status, started_ms, checkpoint_ms, active_ms, paused_ms, " +
            "segment_ms, unknown_gap, ended_ms, finish_reason, frozen_plan, early_cooldown_ms FROM workout_session WHERE slot=1", null).use {
            if (!it.moveToFirst()) null else readSession(it)
        }

    private fun readSession(c: Cursor): WorkoutSession = WorkoutSession(
        id = c.getString(0), athleteId = c.getString(1), revision = c.getLong(2),
        status = WorkoutStatus.valueOf(c.getString(3)), startedWallMs = c.getLong(4),
        checkpointWallMs = c.getLong(5), activeMs = c.getLong(6), pausedMs = c.getLong(7),
        segmentElapsedMs = if (c.isNull(8)) null else c.getLong(8), unknownGap = c.getInt(9) != 0,
        endedWallMs = if (c.isNull(10)) null else c.getLong(10),
        finishReason = if (c.isNull(11)) null else FinishReason.valueOf(c.getString(11)),
        frozenPlan = if (c.isNull(12)) null else FrozenWorkoutPlan(c.getString(12)),
        earlyCooldownMs = if (c.isNull(13)) null else c.getLong(13),
    )

    override fun commit(expected: WorkoutSession?, next: WorkoutSession, summary: WorkoutSummary?) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(readCurrent(db) == expected) { "Workout checkpoint conflict" }
            val replacing = expected?.id != next.id
            if (replacing) {
                check(expected == null || expected.terminal)
                check(next.revision == 0L && next.status == WorkoutStatus.RUNNING)
                check(activeId(db) == next.athleteId) { "Selected athlete changed before workout start" }
                if (expected != null) {
                    check(db.update("workout_session", ContentValues().apply { putNull("slot") },
                        "id=? AND slot=1", arrayOf(expected.id)) == 1)
                }
                db.insertOrThrow("workout_session", null, values(next).apply {
                    val epoch = SameBikeReader(db).epoch()
                    if (epoch != null && next.startedWallMs >= epoch.confirmedMs) put("same_bike_epoch", epoch.id)
                })
            } else {
                check(!expected.terminal && next.athleteId == expected.athleteId &&
                    next.startedWallMs == expected.startedWallMs && next.revision == expected.revision + 1 &&
                    next.frozenPlan == expected.frozenPlan &&
                    (expected.earlyCooldownMs == null || next.earlyCooldownMs == expected.earlyCooldownMs))
                check(db.update("workout_session", values(next), "id=? AND slot=1 AND revision=?",
                    arrayOf(next.id, expected.revision.toString())) == 1)
            }
            if (next.status == WorkoutStatus.DISCARDED) {
                db.delete("pre_workout_hrv", "session_id=?", arrayOf(next.id))
                db.delete("workout_sample", "session_id=?", arrayOf(next.id))
            } else {
                for (sample in evidence.completed(next)) {
                    db.insertOrThrow("workout_sample", null, ContentValues().apply {
                        put("session_id", sample.sessionId)
                        put("active_sec", sample.activeSecond)
                        put("metric", sample.metric.name)
                        put("value", sample.reading.value)
                        put("source_id", sample.reading.sourceId)
                        put("received_elapsed_ms", sample.reading.receivedElapsedMs)
                        put("evidence_source", sample.reading.evidenceSource.name)
                    })
                }
            }
            check((next.status == WorkoutStatus.COMPLETED) == (summary != null))
            if (summary != null) {
                check(summary == WorkoutSummary.from(next))
                db.insertOrThrow("workout_summary", null, ContentValues().apply {
                    put("session_id", summary.sessionId)
                    put("schema_version", WorkoutSummary.SCHEMA_VERSION)
                    put("athlete_id", summary.athleteId)
                    put("started_ms", summary.startedWallMs)
                    put("ended_ms", summary.endedWallMs)
                    put("active_ms", summary.activeMs)
                    put("paused_ms", summary.pausedMs)
                    put("unknown_gap", if (summary.unknownGap) 1 else 0)
                    put("finish_reason", summary.finishReason.name)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        evidence.committed(next)
    }

    private fun values(session: WorkoutSession): ContentValues = ContentValues().apply {
        put("id", session.id)
        put("athlete_id", session.athleteId)
        put("slot", 1)
        put("revision", session.revision)
        put("status", session.status.name)
        put("started_ms", session.startedWallMs)
        put("checkpoint_ms", session.checkpointWallMs)
        put("active_ms", session.activeMs)
        put("paused_ms", session.pausedMs)
        if (session.segmentElapsedMs == null) putNull("segment_ms") else put("segment_ms", session.segmentElapsedMs)
        put("unknown_gap", if (session.unknownGap) 1 else 0)
        if (session.endedWallMs == null) putNull("ended_ms") else put("ended_ms", session.endedWallMs)
        if (session.finishReason == null) putNull("finish_reason") else put("finish_reason", session.finishReason?.name)
        put("frozen_plan", session.frozenPlan?.payload)
        if (session.earlyCooldownMs == null) putNull("early_cooldown_ms") else put("early_cooldown_ms", session.earlyCooldownMs)
    }
}
