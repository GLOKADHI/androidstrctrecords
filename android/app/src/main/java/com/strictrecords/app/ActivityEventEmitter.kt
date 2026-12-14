package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Offline-first, idempotent child activity event emitter.
 * Stores individual events locally with CREATED -> PENDING_SYNC -> SYNCED / SYNC_FAILED
 * and pushes them to /workspaces/{childUid}/activity_events/{eventId}.
 * Never uses or requests administrator credentials.
 */
object ActivityEventEmitter {

    private const val TAG = "ActivityEventEmitter"
    private const val DB_NAME = "strictrecords_activity_events.db"
    private const val DB_VERSION = 1
    private const val TABLE_EVENTS = "child_activity_events"

    const val STATUS_CREATED = "CREATED"
    const val STATUS_PENDING_SYNC = "PENDING_SYNC"
    const val STATUS_SYNCED = "SYNCED"
    const val STATUS_RECEIVED_BY_ADMIN = "RECEIVED_BY_ADMIN"
    const val STATUS_UNDER_REVIEW = "UNDER_REVIEW"
    const val STATUS_APPROVED = "APPROVED"
    const val STATUS_REJECTED = "REJECTED"
    const val STATUS_SYNC_FAILED = "SYNC_FAILED"

    private class EventDbHelper(context: Context) :
        SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $TABLE_EVENTS (
                    event_id TEXT PRIMARY KEY,
                    child_uid TEXT NOT NULL,
                    event_category TEXT NOT NULL,
                    activity_type TEXT NOT NULL,
                    description TEXT NOT NULL,
                    timestamp_iso TEXT NOT NULL,
                    server_timestamp_ms INTEGER NOT NULL,
                    submission_status TEXT NOT NULL,
                    verification_status TEXT NOT NULL,
                    evidence_ref TEXT NOT NULL DEFAULT '',
                    points_awarded INTEGER NOT NULL DEFAULT 0,
                    metadata_json TEXT NOT NULL DEFAULT '{}',
                    server_ack INTEGER NOT NULL DEFAULT 0,
                    sync_status TEXT NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_child_events_sync ON $TABLE_EVENTS(sync_status, server_timestamp_ms)",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private fun utcIsoNow(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    @JvmStatic
    fun emit(
        context: Context,
        category: String,
        activityType: String,
        description: String,
        evidenceRef: String = "",
        pointsAwarded: Int = 0,
        verificationStatus: String = STATUS_CREATED,
        metadataJson: String = "{}",
        explicitEventId: String? = null,
    ): String {
        val childUid = FirebaseConfig.getOrInitFirebaseApp(context)
            ?.let { com.google.firebase.auth.FirebaseAuth.getInstance(it).currentUser?.uid }
            .orEmpty()
            .ifBlank { "local_student" }
        val eventId = explicitEventId?.takeIf { it.isNotBlank() }
            ?: "evt_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
        val nowMs = System.currentTimeMillis()
        val nowIso = utcIsoNow()

        val values = ContentValues().apply {
            put("event_id", eventId)
            put("child_uid", childUid)
            put("event_category", category.trim().lowercase(Locale.US))
            put("activity_type", activityType.trim().uppercase(Locale.US))
            put("description", description.take(500))
            put("timestamp_iso", nowIso)
            put("server_timestamp_ms", nowMs)
            put("submission_status", STATUS_CREATED)
            put("verification_status", verificationStatus)
            put("evidence_ref", evidenceRef.take(300))
            put("points_awarded", pointsAwarded)
            put("metadata_json", metadataJson.take(2000))
            put("server_ack", 0)
            put("sync_status", STATUS_PENDING_SYNC)
        }

        try {
            EventDbHelper(context).writableDatabase.use { db ->
                db.insertWithOnConflict(TABLE_EVENTS, null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to persist activity event $eventId", t)
        }
        return eventId
    }

    @JvmStatic
    fun flushPendingEvents(
        context: Context,
        childUid: String,
        idToken: String,
        projectId: String = "strict-records-6d0ab",
        limit: Int = 40,
    ): Int {
        if (childUid.isBlank() || idToken.isBlank()) return 0
        var syncedCount = 0
        val helper = EventDbHelper(context)
        val pending = mutableListOf<Map<String, Any>>()

        try {
            helper.readableDatabase.use { db ->
                db.rawQuery(
                    """
                    SELECT event_id, event_category, activity_type, description, timestamp_iso,
                           server_timestamp_ms, submission_status, verification_status,
                           evidence_ref, points_awarded, metadata_json
                    FROM $TABLE_EVENTS
                    WHERE sync_status IN (?, ?)
                    ORDER BY server_timestamp_ms ASC
                    LIMIT ?
                    """.trimIndent(),
                    arrayOf(STATUS_PENDING_SYNC, STATUS_SYNC_FAILED, limit.toString()),
                ).use { c ->
                    while (c.moveToNext()) {
                        pending.add(
                            mapOf(
                                "event_id" to c.getString(0),
                                "event_category" to c.getString(1),
                                "activity_type" to c.getString(2),
                                "description" to c.getString(3),
                                "timestamp" to c.getString(4),
                                "server_timestamp_ms" to c.getLong(5),
                                "submission_status" to c.getString(6),
                                "verification_status" to c.getString(7),
                                "evidence_ref" to c.getString(8),
                                "points_awarded" to c.getInt(9),
                                "metadata_json" to c.getString(10),
                            ),
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to query pending activity events", t)
            return 0
        }

        for (ev in pending) {
            val eventId = ev["event_id"] as String
            val ok = patchFirestoreEvent(projectId, childUid, eventId, idToken, ev)
            try {
                helper.writableDatabase.use { db ->
                    val upd = ContentValues().apply {
                        put("sync_status", if (ok) STATUS_SYNCED else STATUS_SYNC_FAILED)
                        put("server_ack", if (ok) 1 else 0)
                    }
                    db.update(TABLE_EVENTS, upd, "event_id = ?", arrayOf(eventId))
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed updating sync_status for $eventId", t)
            }
            if (ok) syncedCount++
        }
        return syncedCount
    }

    private fun patchFirestoreEvent(
        projectId: String,
        childUid: String,
        eventId: String,
        idToken: String,
        ev: Map<String, Any>,
    ): Boolean {
        val urlStr =
            "https://firestore.googleapis.com/v1/projects/$projectId/databases/(default)/documents/workspaces/$childUid/activity_events/$eventId"
        var conn: HttpURLConnection? = null
        return try {
            val fields = JSONObject().apply {
                put("event_id", JSONObject().put("stringValue", ev["event_id"]))
                put("child_uid", JSONObject().put("stringValue", childUid))
                put("event_category", JSONObject().put("stringValue", ev["event_category"]))
                put("activity_type", JSONObject().put("stringValue", ev["activity_type"]))
                put("description", JSONObject().put("stringValue", ev["description"]))
                put("timestamp", JSONObject().put("stringValue", ev["timestamp"]))
                put("server_timestamp_ms", JSONObject().put("integerValue", (ev["server_timestamp_ms"] as Long).toString()))
                put("submission_status", JSONObject().put("stringValue", ev["submission_status"]))
                put("verification_status", JSONObject().put("stringValue", ev["verification_status"]))
                put("evidence_ref", JSONObject().put("stringValue", ev["evidence_ref"]))
                put("points_awarded", JSONObject().put("integerValue", (ev["points_awarded"] as Int).toString()))
                put("metadata", JSONObject().put("stringValue", ev["metadata_json"]))
                put("server_ack", JSONObject().put("booleanValue", true))
                put("sync_status", JSONObject().put("stringValue", STATUS_SYNCED))
                put("source_device_id", JSONObject().put("stringValue", "android"))
            }
            val body = JSONObject().put("fields", fields).toString()
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "PATCH"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $idToken")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            conn.responseCode in 200..299
        } catch (t: Throwable) {
            Log.d(TAG, "Offline/failed patching activity event $eventId: ${t.message}")
            false
        } finally {
            conn?.disconnect()
        }
    }
}
