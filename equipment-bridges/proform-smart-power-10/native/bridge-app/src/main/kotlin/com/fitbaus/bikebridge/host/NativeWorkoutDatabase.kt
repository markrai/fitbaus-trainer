// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.fitbaus.workout.FinishReason
import com.fitbaus.workout.WorkoutRepository
import com.fitbaus.workout.WorkoutSession
import com.fitbaus.workout.WorkoutStatus
import com.fitbaus.workout.WorkoutSummary
import java.util.UUID

internal class NativeWorkoutDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "fitbaus-workouts.db", null, 1), WorkoutRepository {

    override fun onConfigure(db: SQLiteDatabase) {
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
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Unsupported native workout schema migration $oldVersion to $newVersion")
    }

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
            "segment_ms, unknown_gap, ended_ms, finish_reason FROM workout_session WHERE slot=1", null).use {
            if (!it.moveToFirst()) null else readSession(it)
        }

    private fun readSession(c: Cursor): WorkoutSession = WorkoutSession(
        id = c.getString(0), athleteId = c.getString(1), revision = c.getLong(2),
        status = WorkoutStatus.valueOf(c.getString(3)), startedWallMs = c.getLong(4),
        checkpointWallMs = c.getLong(5), activeMs = c.getLong(6), pausedMs = c.getLong(7),
        segmentElapsedMs = if (c.isNull(8)) null else c.getLong(8), unknownGap = c.getInt(9) != 0,
        endedWallMs = if (c.isNull(10)) null else c.getLong(10),
        finishReason = if (c.isNull(11)) null else FinishReason.valueOf(c.getString(11)),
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
                if (expected != null) {
                    check(db.update("workout_session", ContentValues().apply { putNull("slot") },
                        "id=? AND slot=1", arrayOf(expected.id)) == 1)
                }
                db.insertOrThrow("workout_session", null, values(next))
            } else {
                check(expected != null && !expected.terminal && next.athleteId == expected.athleteId &&
                    next.startedWallMs == expected.startedWallMs && next.revision == expected.revision + 1)
                check(db.update("workout_session", values(next), "id=? AND slot=1 AND revision=?",
                    arrayOf(next.id, expected.revision.toString())) == 1)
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
    }
}
