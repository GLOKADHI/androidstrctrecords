@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.util.UUID

/**
 * Local-first SQLite synchronization outbox, deletion tombstones, and cursor tracker.
 * Guarantees idempotent operations, coalesced pending updates, and exponential backoff.
 */
object SupabaseOutboxStore {
    const val TABLE_OUTBOX = "cloud_sync_outbox"
    const val TABLE_CURSORS = "cloud_sync_cursors"
    const val TABLE_TOMBSTONES = "cloud_tombstones"

    const val STATUS_PENDING = "PENDING"
    const val STATUS_APPLIED = "APPLIED"
    const val STATUS_CONFLICT = "CONFLICT"
    const val STATUS_REJECTED = "REJECTED"
    const val STATUS_PERMANENT_FAILED = "PERMANENT_FAILED"

    private const val GLOBAL_CURSOR_KEY = "supabase_global_cursor"
    private val COALESCE_TABLES = setOf(
        "user_settings",
        "schedules",
        "strict_sessions",
        "evidence",
        "meta",
        "health_domain_records",
        "verified_places"
    )

    data class OutboxItem(
        val operationId: String,
        val entityTable: String,
        val entityKey: String,
        val action: String,
        val payloadJson: String,
        val expectedServerVersion: Long?,
        val retryCount: Int
    )

    @Synchronized
    fun ensureTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_OUTBOX (
                operation_id TEXT PRIMARY KEY,
                entity_table TEXT NOT NULL,
                entity_key TEXT NOT NULL,
                action TEXT NOT NULL DEFAULT 'UPSERT',
                payload_json TEXT NOT NULL,
                expected_server_version INTEGER,
                status TEXT NOT NULL DEFAULT 'PENDING',
                retry_count INTEGER NOT NULL DEFAULT 0,
                next_retry_at_ms INTEGER NOT NULL DEFAULT 0,
                last_error TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_cloud_outbox_pending ON $TABLE_OUTBOX (status, next_retry_at_ms, created_at_ms)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_cloud_outbox_entity ON $TABLE_OUTBOX (entity_table, entity_key, status)"
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_CURSORS (
                cursor_key TEXT PRIMARY KEY,
                last_server_version INTEGER NOT NULL DEFAULT 0,
                last_synced_at TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_TOMBSTONES (
                entity_table TEXT NOT NULL,
                entity_key TEXT NOT NULL,
                deleted_at TEXT NOT NULL,
                operation_id TEXT NOT NULL,
                PRIMARY KEY (entity_table, entity_key)
            )
            """.trimIndent()
        )
    }

    @Synchronized
    fun enqueueChange(
        db: StrictRecordsLocalDb,
        entityTable: String,
        entityKey: String,
        action: String,
        payload: JSONObject,
        expectedServerVersion: Long? = null
    ): String {
        val wdb = db.writableDatabase
        ensureTables(wdb)
        val nowMs = System.currentTimeMillis()
        val opId = UUID.randomUUID().toString()
        val cleanAction = action.uppercase()

        wdb.beginTransaction()
        try {
            if (cleanAction == "DELETE") {
                val tombCv = ContentValues().apply {
                    put("entity_table", entityTable)
                    put("entity_key", entityKey)
                    put("deleted_at", db.nowIso())
                    put("operation_id", opId)
                }
                wdb.insertWithOnConflict(TABLE_TOMBSTONES, null, tombCv, SQLiteDatabase.CONFLICT_REPLACE)
            }

            // Coalesce unsent pending updates for mutable tables (settings, schedules, sessions, meta, etc.)
            if (entityTable in COALESCE_TABLES) {
                wdb.delete(
                    TABLE_OUTBOX,
                    "entity_table = ? AND entity_key = ? AND status = ?",
                    arrayOf(entityTable, entityKey, STATUS_PENDING)
                )
            }

            val cv = ContentValues().apply {
                put("operation_id", opId)
                put("entity_table", entityTable)
                put("entity_key", entityKey)
                put("action", cleanAction)
                put("payload_json", payload.toString())
                if (expectedServerVersion != null) put("expected_server_version", expectedServerVersion)
                else putNull("expected_server_version")
                put("status", STATUS_PENDING)
                put("retry_count", 0)
                put("next_retry_at_ms", 0L)
                put("last_error", "")
                put("created_at_ms", nowMs)
                put("updated_at_ms", nowMs)
            }
            wdb.insertWithOnConflict(TABLE_OUTBOX, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            wdb.setTransactionSuccessful()
        } finally {
            wdb.endTransaction()
        }
        return opId
    }

    fun getPendingBatch(db: StrictRecordsLocalDb, limit: Int = 50): List<OutboxItem> {
        val rdb = db.readableDatabase
        ensureTables(db.writableDatabase)
        val nowMs = System.currentTimeMillis()
        val items = mutableListOf<OutboxItem>()
        rdb.rawQuery(
            """
            SELECT operation_id, entity_table, entity_key, action, payload_json, expected_server_version, retry_count
            FROM $TABLE_OUTBOX
            WHERE status = ? AND next_retry_at_ms <= ?
            ORDER BY created_at_ms ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(STATUS_PENDING, nowMs.toString(), limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val expectedIdx = c.getColumnIndexOrThrow("expected_server_version")
                val expected = if (c.isNull(expectedIdx)) null else c.getLong(expectedIdx)
                items.add(
                    OutboxItem(
                        operationId = c.getString(c.getColumnIndexOrThrow("operation_id")),
                        entityTable = c.getString(c.getColumnIndexOrThrow("entity_table")),
                        entityKey = c.getString(c.getColumnIndexOrThrow("entity_key")),
                        action = c.getString(c.getColumnIndexOrThrow("action")),
                        payloadJson = c.getString(c.getColumnIndexOrThrow("payload_json")),
                        expectedServerVersion = expected,
                        retryCount = c.getInt(c.getColumnIndexOrThrow("retry_count"))
                    )
                )
            }
        }
        return items
    }

    @Synchronized
    fun markApplied(db: StrictRecordsLocalDb, operationId: String) {
        val wdb = db.writableDatabase
        val cv = ContentValues().apply {
            put("status", STATUS_APPLIED)
            put("last_error", "")
            put("updated_at_ms", System.currentTimeMillis())
        }
        wdb.update(TABLE_OUTBOX, cv, "operation_id = ?", arrayOf(operationId))
    }

    @Synchronized
    fun markConflictOrRejected(db: StrictRecordsLocalDb, operationId: String, status: String, reason: String) {
        val wdb = db.writableDatabase
        val cv = ContentValues().apply {
            put("status", status)
            put("last_error", reason.take(500))
            put("updated_at_ms", System.currentTimeMillis())
        }
        wdb.update(TABLE_OUTBOX, cv, "operation_id = ?", arrayOf(operationId))
    }

    fun isPermanentOutboxError(error: String): Boolean {
        val lower = error.trim().lowercase()
        if (lower.isEmpty()) return false
        return lower.contains("permission_denied") ||
            lower.contains("permission denied") ||
            lower.contains("missing or insufficient permissions") ||
            lower.contains("invalid_argument") ||
            lower.contains("exceeds firestore") ||
            lower.contains("maximum document size") ||
            lower.contains("permanent_failed") ||
            lower.contains("invalid_evidence")
    }

    @Synchronized
    fun deduplicatePendingCoalescedRows(db: StrictRecordsLocalDb): Int {
        val wdb = db.writableDatabase
        ensureTables(wdb)
        val placeholders = COALESCE_TABLES.joinToString(",") { "?" }
        val args = arrayOf(STATUS_PENDING) + COALESCE_TABLES.toTypedArray() + arrayOf(STATUS_PENDING)
        return runCatching {
            wdb.beginTransaction()
            try {
                val deleted = wdb.delete(
                    TABLE_OUTBOX,
                    """
                    status = ? AND entity_table IN ($placeholders) AND rowid NOT IN (
                        SELECT MAX(rowid) FROM $TABLE_OUTBOX
                        WHERE status = ?
                        GROUP BY entity_table, entity_key
                    )
                    """.trimIndent(),
                    args
                )
                wdb.setTransactionSuccessful()
                deleted
            } finally {
                wdb.endTransaction()
            }
        }.getOrDefault(0)
    }

    @Synchronized
    fun quarantinePermanentFailure(db: StrictRecordsLocalDb, operationId: String, reason: String) {
        val wdb = db.writableDatabase
        val nowMs = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("status", STATUS_PERMANENT_FAILED)
            put("next_retry_at_ms", Long.MAX_VALUE)
            put("last_error", reason.take(500))
            put("updated_at_ms", nowMs)
        }
        wdb.update(TABLE_OUTBOX, cv, "operation_id = ?", arrayOf(operationId))
    }

    @JvmOverloads
    @Synchronized
    fun scheduleRetryWithBackoff(
        db: StrictRecordsLocalDb,
        operationIds: List<String>,
        error: String,
        quarantineIfPermanent: Boolean = true
    ) {
        if (operationIds.isEmpty()) return
        val wdb = db.writableDatabase
        val nowMs = System.currentTimeMillis()
        val isPermanent = quarantineIfPermanent && isPermanentOutboxError(error)
        wdb.beginTransaction()
        try {
            for (opId in operationIds) {
                var retries = 0
                wdb.rawQuery("SELECT retry_count FROM $TABLE_OUTBOX WHERE operation_id = ?", arrayOf(opId)).use { c ->
                    if (c.moveToFirst()) retries = c.getInt(0)
                }
                val nextRetries = retries + 1
                val delayMs = (5_000L shl nextRetries.coerceAtMost(8)).coerceAtMost(15L * 60_000L)
                val cv = ContentValues().apply {
                    put("retry_count", nextRetries)
                    if (isPermanent) {
                        put("status", STATUS_PERMANENT_FAILED)
                        put("next_retry_at_ms", Long.MAX_VALUE)
                    } else {
                        put("next_retry_at_ms", nowMs + delayMs)
                    }
                    put("last_error", error.take(500))
                    put("updated_at_ms", nowMs)
                }
                wdb.update(TABLE_OUTBOX, cv, "operation_id = ?", arrayOf(opId))
            }
            wdb.setTransactionSuccessful()
        } finally {
            wdb.endTransaction()
        }
    }

    fun getQuarantinedCount(db: StrictRecordsLocalDb): Int {
        return try {
            db.readableDatabase.rawQuery(
                "SELECT COUNT(*) FROM $TABLE_OUTBOX WHERE status IN (?, ?)",
                arrayOf(STATUS_REJECTED, STATUS_PERMANENT_FAILED)
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        } catch (_: Exception) {
            0
        }
    }

    fun hasPendingChanges(db: StrictRecordsLocalDb): Boolean {
        return getPendingCount(db) > 0
    }

    fun getPendingCount(db: StrictRecordsLocalDb): Int {
        return try {
            db.readableDatabase.rawQuery(
                "SELECT COUNT(*) FROM $TABLE_OUTBOX WHERE status = ?",
                arrayOf(STATUS_PENDING)
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        } catch (_: Exception) {
            0
        }
    }

    fun getCursorVersion(db: StrictRecordsLocalDb, cursorKey: String): Long {
        return try {
            db.readableDatabase.rawQuery(
                "SELECT last_server_version FROM $TABLE_CURSORS WHERE cursor_key = ?",
                arrayOf(cursorKey)
            ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        } catch (_: Exception) {
            0L
        }
    }

    fun getLastPulledVersion(db: StrictRecordsLocalDb): Long = getCursorVersion(db, GLOBAL_CURSOR_KEY)

    @Synchronized
    fun updateCursorVersion(db: StrictRecordsLocalDb, cursorKey: String, serverVersion: Long) {
        val wdb = db.writableDatabase
        ensureTables(wdb)
        val current = getCursorVersion(db, cursorKey)
        if (serverVersion <= current) return
        val cv = ContentValues().apply {
            put("cursor_key", cursorKey)
            put("last_server_version", serverVersion)
            put("last_synced_at", db.nowIso())
        }
        wdb.insertWithOnConflict(TABLE_CURSORS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun updateLastPulledVersion(db: StrictRecordsLocalDb, serverVersion: Long) {
        updateCursorVersion(db, GLOBAL_CURSOR_KEY, serverVersion)
    }

    @Synchronized
    fun pruneAppliedOlderThan(db: StrictRecordsLocalDb, olderThanMs: Long = 7L * 24L * 3600_000L) {
        val cutoff = System.currentTimeMillis() - olderThanMs
        runCatching {
            db.writableDatabase.delete(
                TABLE_OUTBOX,
                "status IN (?, ?, ?, ?) AND updated_at_ms < ?",
                arrayOf(STATUS_APPLIED, STATUS_CONFLICT, STATUS_REJECTED, STATUS_PERMANENT_FAILED, cutoff.toString())
            )
        }
    }
}
