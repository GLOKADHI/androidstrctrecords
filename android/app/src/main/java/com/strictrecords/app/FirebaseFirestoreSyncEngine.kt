@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local-first bidirectional synchronization engine backed by Firebase Cloud Firestore.
 *
 * Design guarantees:
 * - Reuses `cloud_sync_outbox` (`SupabaseOutboxStore`) so zero pending local mutations are lost.
 * - Debounced batch writes via Firestore `WriteBatch` with idempotent `operation_id` and monotonic `server_version_ms`.
 * - Single-field indexed incremental delta pulls (`server_version_ms > sinceVersion`) across synced collections.
 * - Preserves authoritative points/evidence/schedule lock guarantees.
 */
object FirebaseFirestoreSyncEngine {
    private const val TAG = "FirebaseSync"
    const val ACTION_CLOUD_SYNC_APPLIED = "com.strictrecords.app.ACTION_FIREBASE_SYNC_APPLIED"
    private const val CURSOR_KEY_GLOBAL = "firebase_global_cursor"

    val SYNCED_COLLECTIONS = listOf(
        "user_settings",
        "schedules",
        "points_transactions",
        "evidence",
        "strict_sessions",
        "family_mode",
        "device_heartbeats",
        "rewards",
        "verified_places",
        "health_domain_records",
        "strict_session_notes",
        "activity_logs"
    )

    private val syncExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "Firebase-Sync-Worker").apply { isDaemon = true }
    }
    private val debounceHandler = Handler(Looper.getMainLooper())
    private val syncInFlight = AtomicBoolean(false)
    private var pendingDebounceRunnable: Runnable? = null

    fun workspaceRoot(firestore: FirebaseFirestore, workspaceId: String): DocumentReference {
        return firestore.collection("workspaces").document(FirebaseConfig.sanitizeWorkspaceId(workspaceId))
    }

    fun sanitizeDocumentId(rawKey: String): String {
        val clean = rawKey.trim().replace('/', '_').replace(Regex("\\s+"), "_")
        return when {
            clean.isEmpty() -> "doc_${System.currentTimeMillis()}"
            clean == "." || clean == ".." -> "doc_${clean.length}"
            clean.length > 240 -> clean.take(240)
            else -> clean
        }
    }

    fun jsonToMap(obj: JSONObject): MutableMap<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = jsonValueToFirestore(obj.opt(k))
        }
        return out
    }

    private fun jsonValueToFirestore(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> jsonToMap(value)
        is JSONArray -> {
            val list = ArrayList<Any?>(value.length())
            for (i in 0 until value.length()) {
                list.add(jsonValueToFirestore(value.opt(i)))
            }
            list
        }
        is Boolean, is Int, is Long, is Double, is String -> value
        is Float -> value.toDouble()
        is Number -> value.toDouble()
        else -> value.toString()
    }

    fun mapToJson(map: Map<String, Any?>?): JSONObject {
        val out = JSONObject()
        if (map == null) return out
        for ((k, v) in map) {
            runCatching { out.put(k, firestoreValueToJson(v)) }
        }
        return out
    }

    private fun firestoreValueToJson(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is com.google.firebase.Timestamp -> value.seconds * 1000L + value.nanoseconds / 1_000_000L
        is Map<*, *> -> {
            val nested = JSONObject()
            for ((nk, nv) in value) {
                if (nk != null) nested.put(nk.toString(), firestoreValueToJson(nv))
            }
            nested
        }
        is List<*> -> {
            val arr = JSONArray()
            for (item in value) arr.put(firestoreValueToJson(item))
            arr
        }
        is Boolean, is Int, is Long, is Double, is String -> value
        is Float -> value.toDouble()
        is Number -> value.toLong()
        else -> value.toString()
    }

    fun triggerDebouncedSync(context: Context, reason: String = "change", delayMs: Long = 2_000L) {
        val app = context.applicationContext
        if (!FirebaseConfig.isCloudSyncEnabled(app) || !FirebaseAuthManager.isSignedIn(app)) return
        synchronized(this) {
            pendingDebounceRunnable?.let { debounceHandler.removeCallbacks(it) }
            val runnable = Runnable {
                syncExecutor.execute {
                    runCatching { syncNowBlocking(app, reason) }
                        .onFailure { Log.w(TAG, "Debounced Firebase sync failed ($reason): ${it.message}") }
                }
            }
            pendingDebounceRunnable = runnable
            debounceHandler.postDelayed(runnable, delayMs.coerceAtLeast(250L))
        }
    }

    fun enqueueSettingChange(context: Context, key: String, value: String) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val payload = JSONObject()
            .put("setting_key", key)
            .put("setting_value", JSONObject().put("value", value))
            .put("authority", "SHARED")
            .put("client_updated_at", db.nowIso())
        SupabaseOutboxStore.enqueueChange(
            db = db,
            entityTable = "user_settings",
            entityKey = key,
            action = "UPSERT",
            payload = payload
        )
        if (FirebaseConfig.isCloudSyncEnabled(app) && FirebaseAuthManager.isSignedIn(app)) {
            triggerDebouncedSync(app, "setting:$key", delayMs = 1_500L)
        }
    }

    fun enqueueScheduleChange(
        context: Context,
        scheduleId: String,
        schedulePayload: JSONObject,
        expectedServerVersion: Long? = null
    ) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        SupabaseOutboxStore.enqueueChange(
            db = db,
            entityTable = "schedules",
            entityKey = scheduleId,
            action = "UPSERT",
            payload = schedulePayload,
            expectedServerVersion = expectedServerVersion
        )
        triggerDebouncedSync(app, "schedule:$scheduleId", delayMs = 1_500L)
    }

    fun enqueuePointsTransaction(context: Context, idempotencyKey: String, txPayload: JSONObject) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        SupabaseOutboxStore.enqueueChange(
            db = db,
            entityTable = "points_transactions",
            entityKey = idempotencyKey,
            action = "UPSERT",
            payload = txPayload
        )
        triggerDebouncedSync(app, "points:$idempotencyKey", delayMs = 1_500L)
    }

    fun enqueueEvidenceMetadata(context: Context, submissionId: String, evidencePayload: JSONObject) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        SupabaseOutboxStore.enqueueChange(
            db = db,
            entityTable = "evidence",
            entityKey = submissionId,
            action = "UPSERT",
            payload = evidencePayload
        )
        triggerDebouncedSync(app, "evidence:$submissionId", delayMs = 1_000L)
    }

    fun enqueueProfileSummary(context: Context, resetReason: String = "") {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val today = db.nowDate()
        val score = db.getScore(today, false)
        val streak = db.calculateStreakDays(false)
        val gen = db.getLocalLedgerGeneration(false)
        val deviceId = resolveDeviceId(db)
        val studentEmail = FirebaseAuthManager.currentUserEmail(app).trim().lowercase()
        val displayName = db.getUserDisplayName()
        val coinBal = db.getConfigValue("coin_wallet_balance", "").toIntOrNull()
        val payload = JSONObject().apply {
            put("confirmed_score", score)
            put("score_date", today)
            put("streak_days", streak)
            put("ledger_generation", gen)
            put("points_ledger_generation", gen)
            if (studentEmail.isNotBlank()) put("student_email", studentEmail)
            if (displayName.isNotBlank()) put("display_name", displayName)
            if (coinBal != null) put("coin_balance", coinBal)
            put("updated_at", db.nowIso())
            put("updated_by_device", deviceId)
            if (resetReason.isNotBlank()) {
                put("last_reset_at", db.nowIso())
                put("last_reset_reason", resetReason)
            }
        }
        SupabaseOutboxStore.enqueueChange(
            db = db,
            entityTable = "meta",
            entityKey = "profile",
            action = "UPSERT",
            payload = payload
        )
        triggerDebouncedSync(app, "meta:profile", delayMs = 1_000L)
    }

    fun enqueuePointsReset(
        context: Context,
        generation: Int,
        reason: String,
        resetTxId: String
    ) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val payload = JSONObject().apply {
            put("event_id", resetTxId)
            put("tx_date", db.nowDate())
            put("date", db.nowDate())
            put("event_type", "POINTS_RESET")
            put("description", reason.ifBlank { "Administrator atomic points reset" })
            put("points", 0)
            put("ledger_generation", generation)
            put("reset_generation", generation)
            put("created_at", db.nowIso())
            put("device_id", resolveDeviceId(db))
        }
        enqueuePointsTransaction(app, resetTxId, payload)
        enqueueProfileSummary(app, resetReason = reason)
    }

    fun uploadProofAndSync(
        context: Context,
        submissionId: String,
        evidenceId: String,
        date: String,
        taskCode: String,
        validationStatus: String,
        pointsAwarded: Int = 0,
        category: String = "",
        description: String = "",
        reviewedBy: String = "",
        reasonNote: String = "",
        localFiles: List<File> = emptyList(),
        extraFields: JSONObject? = null
    ) {
        val app = context.applicationContext
        val cleanSubId = submissionId.ifBlank { evidenceId }.ifBlank { return }
        val cleanEvId = evidenceId.ifBlank { cleanSubId }

        val work = Runnable {
            val db = StrictRecordsLocalDb.getInstance(app)
            val uploadedPaths = mutableListOf<String>()
            if (FirebaseConfig.isConfigured(app) && FirebaseAuthManager.isSignedIn(app)) {
                localFiles.forEachIndexed { idx, file ->
                    if (file.exists() && file.length() > 0L) {
                        val suffixId = if (localFiles.size > 1) "${cleanSubId}_${idx + 1}" else cleanSubId
                        val extLower = file.extension.lowercase()
                        val mime = when (extLower) {
                            "png" -> "image/png"
                            "webp" -> "image/webp"
                            else -> "image/jpeg"
                        }
                        val res = FirebaseStorageClient.uploadEvidenceFile(
                            context = app,
                            localFile = file,
                            date = date.ifBlank { db.nowDate() },
                            submissionId = suffixId,
                            mimeType = mime
                        )
                        if (res.success && res.storagePath.isNotBlank()) {
                            uploadedPaths.add(res.storagePath)
                        }
                    }
                }
            }
            val payload = JSONObject().apply {
                put("submission_id", cleanSubId)
                put("evidence_id", cleanEvId)
                put("date", date.ifBlank { db.nowDate() })
                put("evidence_date", date.ifBlank { db.nowDate() })
                put("task_type", taskCode.ifBlank { "HOURLY" })
                put("task_category", category.ifBlank { taskCode.ifBlank { "HOURLY" } })
                put("validation_status", validationStatus.ifBlank { "PENDING" })
                put("points_awarded", pointsAwarded)
                val noteSummary = listOf(description, reasonNote, reviewedBy)
                    .filter { it.isNotBlank() }
                    .joinToString(" | ")
                    .take(2000)
                if (noteSummary.isNotBlank()) {
                    put("notes", noteSummary)
                }
                put("updated_at", db.nowIso())
                if (uploadedPaths.isNotEmpty()) {
                    put("storage_path", uploadedPaths.first())
                }
                val allowedExtraKeys = setOf(
                    "activity_id", "session_id", "download_url", "file_name", "mime_type",
                    "file_size_bytes", "sha256_checksum", "ai_validation_status",
                    "evaluator_output", "hourly_occurrence_id"
                )
                extraFields?.let { extra ->
                    val keys = extra.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k in allowedExtraKeys && !has(k)) put(k, extra.opt(k))
                    }
                }
            }
            enqueueEvidenceMetadata(app, cleanSubId, payload)
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            Thread(work, "Firebase-ProofSync").start()
        } else {
            work.run()
        }
    }

    fun seedInitialLocalSyncBackfill(context: Context): Int {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val wsId = FirebaseConfig.getWorkspaceId(app)
        val backfillFlag = "firebase_initial_backfill_done_ws_$wsId"
        if (db.getConfigValue(backfillFlag, "") == "1") return 0

        var seeded = 0
        val gen = db.getLocalLedgerGeneration(false)
        val deviceId = resolveDeviceId(db)

        // 1. Existing active score events (current ledger generation)
        runCatching {
            db.readableDatabase.rawQuery(
                "SELECT event_id, date, timestamp, event_type, device_id, description, points, rule_version, audit_json, account_id " +
                    "FROM score_events WHERE is_dev_mode = 0 AND COALESCE(hidden_by_reset_gen, 0) = 0 ORDER BY timestamp DESC LIMIT 200",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val eventId = c.getString(0).orEmpty()
                    if (eventId.isBlank()) continue
                    val auditObj = runCatching { JSONObject(c.getString(8) ?: "{}") }.getOrDefault(JSONObject())
                    val payload = JSONObject().apply {
                        put("event_id", eventId)
                        put("tx_date", c.getString(1).orEmpty())
                        put("date", c.getString(1).orEmpty())
                        put("created_at", c.getString(2).orEmpty())
                        put("event_type", c.getString(3).orEmpty())
                        put("device_id", c.getString(4).orEmpty().ifBlank { deviceId })
                        put("description", c.getString(5).orEmpty())
                        put("points", c.getInt(6))
                        put("rule_version", c.getInt(7))
                        put("ledger_generation", gen)
                        put("audit", auditObj)
                        put("audit_json", auditObj.toString())
                        put("user_id", c.getString(9).orEmpty().ifBlank { "user_lok" })
                    }
                    SupabaseOutboxStore.enqueueChange(db, "points_transactions", eventId, "UPSERT", payload)
                    seeded++
                }
            }
        }

        // 2. Existing proof reviews
        runCatching {
            db.readableDatabase.rawQuery(
                "SELECT evidence_id, date, task_code, task_title, status, submitted_at, reviewed_at, reviewed_by, decision, points_awarded, reason_note, sha256_hash, submission_id, activity_id, category " +
                    "FROM proof_reviews ORDER BY submitted_at DESC LIMIT 100",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val evId = c.getString(0).orEmpty()
                    if (evId.isBlank()) continue
                    val subId = c.getString(12).orEmpty().ifBlank { evId }
                    val payload = JSONObject().apply {
                        put("evidence_id", evId)
                        put("submission_id", subId)
                        put("date", c.getString(1).orEmpty())
                        put("task_code", c.getString(2).orEmpty())
                        put("task_title", c.getString(3).orEmpty())
                        put("validation_status", c.getString(4).orEmpty())
                        put("submitted_at", c.getString(5).orEmpty())
                        put("reviewed_at", c.getString(6).orEmpty())
                        put("reviewed_by", c.getString(7).orEmpty())
                        put("decision", c.getString(8).orEmpty())
                        put("points_awarded", c.getInt(9))
                        put("reason_note", c.getString(10).orEmpty())
                        put("sha256_hash", c.getString(11).orEmpty())
                        put("activity_id", c.getString(13).orEmpty())
                        put("category", c.getString(14).orEmpty())
                        put("device_id", deviceId)
                    }
                    SupabaseOutboxStore.enqueueChange(db, "evidence", subId, "UPSERT", payload)
                    seeded++
                }
            }
        }

        // 3. Verified places -> dedicated verified_places collection (allowlisted schema)
        runCatching {
            VerifiedPlacesManager.getSavedPlaces(app).filter { it.hasValidCoordinates() }.forEach { place ->
                val pJson = buildVerifiedPlaceSyncPayload(place, db.nowIso())
                SupabaseOutboxStore.enqueueChange(db, "verified_places", place.placeId, "UPSERT", pJson)
                seeded++
            }
        }

        // 4. Recent schedules
        runCatching {
            db.readableDatabase.rawQuery(
                "SELECT schedule_id, account_id, schedule_version, schedule_date, schedule_json, updated_at FROM routine_schedules ORDER BY schedule_date DESC LIMIT 7",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val sid = c.getString(0).orEmpty()
                    if (sid.isBlank()) continue
                    val payload = JSONObject().apply {
                        put("schedule_id", sid)
                        put("user_id", c.getString(1).orEmpty().ifBlank { "user_lok" })
                        put("schedule_version", c.getInt(2))
                        put("schedule_date", c.getString(3).orEmpty())
                        put("schedule_json", c.getString(4).orEmpty())
                        put("updated_at", c.getString(5).orEmpty())
                    }
                    SupabaseOutboxStore.enqueueChange(db, "schedules", sid, "UPSERT", payload)
                    seeded++
                }
            }
        }

        enqueueProfileSummary(app)
        seeded++
        db.setConfigValue(backfillFlag, "1", syncToCloud = false)
        return seeded
    }

    fun enqueueNoteChange(context: Context, noteId: String, notePayload: JSONObject) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        SupabaseOutboxStore.enqueueChange(
            db = db,
            entityTable = "strict_session_notes",
            entityKey = noteId,
            action = "UPSERT",
            payload = notePayload
        )
        triggerDebouncedSync(app, "note:$noteId", delayMs = 1_500L)
    }

    internal fun buildVerifiedPlaceSyncPayload(
        place: VerifiedPlacesManager.VerifiedPlace,
        updatedAtIso: String
    ): JSONObject = JSONObject().apply {
        put("place_id", place.placeId)
        put("account_id", place.accountId)
        put("place_name", place.placeName)
        put("category", place.category.name)
        put("latitude", place.latitude)
        put("longitude", place.longitude)
        put("geofence_radius_meters", place.geofenceRadiusMeters)
        if (place.gpsAccuracyMeters != null) put("gps_accuracy_meters", place.gpsAccuracyMeters)
        put("confirmed_at", place.confirmedAt)
        if (place.lastVerifiedAt.isNotBlank()) put("last_verified_at", place.lastVerifiedAt)
        put("user_id", place.userId)
        put("device_id", place.deviceId)
        if (place.address.isNotBlank()) put("address", place.address)
        if (place.notes.isNotBlank()) put("notes", place.notes)
        put("confirmation_status", place.confirmationStatus)
        if (place.confirmedAtUtc.isNotBlank()) put("confirmed_at_utc", place.confirmedAtUtc)
        if (place.lastVerifiedAtUtc.isNotBlank()) put("last_verified_at_utc", place.lastVerifiedAtUtc)
        put("is_active", true)
        if (place.validationState.isNotBlank()) put("validation_state", place.validationState)
        if (place.gpsProvider.isNotBlank()) put("gps_provider", place.gpsProvider)
        if (place.capturedAtMs > 0L) put("captured_at_ms", place.capturedAtMs)
        put("sync_version", place.version.coerceAtLeast(1))
        put("source", "android")
        put("updated_at", updatedAtIso)
    }

    fun enqueueVerifiedPlace(context: Context, place: VerifiedPlacesManager.VerifiedPlace) {
        if (!place.hasValidCoordinates()) return
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val payload = buildVerifiedPlaceSyncPayload(place, place.confirmedAtUtc.ifBlank { db.nowIso() })
        SupabaseOutboxStore.enqueueChange(
            db = db,
            entityTable = "verified_places",
            entityKey = place.placeId,
            action = "UPSERT",
            payload = payload
        )
        triggerDebouncedSync(app, "place:${place.placeId}", delayMs = 1_500L)
    }

    fun enqueueVerifiedPlaceDelete(context: Context, placeId: String) {
        if (placeId.isBlank()) return
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        SupabaseOutboxStore.enqueueChange(
            db = db,
            entityTable = "verified_places",
            entityKey = placeId,
            action = "DELETE",
            payload = JSONObject().put("place_id", placeId).put("is_active", false)
        )
        triggerDebouncedSync(app, "place_del:$placeId", delayMs = 1_500L)
    }

    fun enqueueHealthDomainRecord(context: Context, recordKey: String, domainPayload: JSONObject) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        SupabaseOutboxStore.enqueueChange(
            db = db,
            entityTable = "health_domain_records",
            entityKey = recordKey,
            action = "UPSERT",
            payload = domainPayload
        )
        triggerDebouncedSync(app, "health:$recordKey", delayMs = 2_000L)
    }

    fun enqueueActivityLog(context: Context, logId: String, logPayload: JSONObject) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        SupabaseOutboxStore.enqueueChange(
            db = db,
            entityTable = "activity_logs",
            entityKey = logId,
            action = "UPSERT",
            payload = logPayload
        )
        triggerDebouncedSync(app, "activity_log", delayMs = 3_000L)
    }

    private val verifiedWorkspaceOwners = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun resolveAuthorizedWorkspaceId(
        app: Context,
        db: StrictRecordsLocalDb,
        firestore: FirebaseFirestore,
        requestedWsId: String
    ): String {
        val uid = FirebaseAuthManager.currentUserId(app).trim()
        if (uid.isBlank() || requestedWsId == uid) return requestedWsId
        val cacheKey = "${requestedWsId}_$uid"
        verifiedWorkspaceOwners[cacheKey]?.let { return it }

        val root = workspaceRoot(firestore, requestedWsId)
        val wsDoc = hashMapOf<String, Any>(
            "owner_uid" to uid,
            "workspace_id" to requestedWsId,
            "workspace_name" to "StrictRecords",
            "active" to true,
            "updated_at" to db.nowIso(),
            "server_version_ms" to System.currentTimeMillis(),
            "server_updated_at" to FieldValue.serverTimestamp()
        )
        return try {
            Tasks.await(root.set(wsDoc, SetOptions.merge()), 10, TimeUnit.SECONDS)
            verifiedWorkspaceOwners[cacheKey] = requestedWsId
            requestedWsId
        } catch (e: Exception) {
            val msg = e.cause?.message ?: e.message ?: ""
            if (msg.contains("PERMISSION_DENIED", ignoreCase = true) && !FirebaseConfig.isWorkspacePinnedByPairCode(app)) {
                Log.w(TAG, "Workspace '$requestedWsId' not owned by uid=$uid; switching personal workspace to $uid")
                FirebaseConfig.setWorkspaceId(app, uid, pinnedByPairCode = false)
                verifiedWorkspaceOwners[cacheKey] = uid
                uid
            } else {
                requestedWsId
            }
        }
    }

    fun syncNowBlocking(context: Context, reason: String = "manual"): Boolean {
        val app = context.applicationContext
        if (!FirebaseConfig.isCloudSyncEnabled(app)) return false
        if (!FirebaseAuthManager.isSignedIn(app)) return false
        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) {
            if (SupabaseOutboxStore.hasPendingChanges(StrictRecordsLocalDb.getInstance(app))) {
                FirebaseRecoverySyncWorker.enqueueImmediateWhenConnected(app)
            }
            return false
        }
        if (!syncInFlight.compareAndSet(false, true)) return false

        val db = StrictRecordsLocalDb.getInstance(app)
        return try {
            val firestore = FirebaseConfig.getFirestore(app) ?: return false
            val workspaceId = resolveAuthorizedWorkspaceId(app, db, firestore, FirebaseConfig.getWorkspaceId(app))
            val deviceId = resolveDeviceId(db)
            FirebaseNotificationPushManager.registerCurrentDevice(app, workspaceId, deviceId)

            val pushOk = pushOutboxBatches(app, db, firestore, workspaceId, deviceId)
            val extOk = runCatching {
                AndroidExtendedChildSync.syncExtendedCategories(app, db, firestore, workspaceId, deviceId)
                val token = runCatching {
                    FirebaseConfig.getOrInitFirebaseApp(app)
                        ?.let { com.google.firebase.auth.FirebaseAuth.getInstance(it).currentUser }
                        ?.let { user -> com.google.android.gms.tasks.Tasks.await(user.getIdToken(false)).token }
                }.getOrNull().orEmpty()
                if (token.isNotBlank()) {
                    ActivityEventEmitter.flushPendingEvents(app, workspaceId, token)
                }
                true
            }.getOrDefault(false)
            val pullOk = pullDeltaChanges(app, db, firestore, workspaceId)
            runCatching { syncUiPreferences(app, db, firestore, workspaceId) }
            val nowIso = db.nowIso()
            if (pushOk && pullOk) {
                db.setConfigValue("firebase_last_sync_at", nowIso, syncToCloud = false)
                db.setConfigValue("last_sync_time", nowIso, syncToCloud = false)
                db.setConfigValue("firebase_sync_status", "SYNCED", syncToCloud = false)
                db.setConfigValue("last_sync_error", "", syncToCloud = false)
                SupabaseOutboxStore.pruneAppliedOlderThan(db)
                Log.d(TAG, "Firebase Firestore sync completed ($reason, extended=$extOk)")
            }
            pushOk && pullOk
        } catch (e: Exception) {
            val msg = e.cause?.message ?: e.message ?: "Firestore error"
            Log.w(TAG, "Firebase sync failed ($reason): $msg")
            db.setConfigValue("firebase_sync_status", "OFFLINE_RETRY_SCHEDULED", syncToCloud = false)
            db.setConfigValue("last_sync_error", msg.take(220), syncToCloud = false)
            FirebaseRecoverySyncWorker.enqueueImmediateWhenConnected(app)
            false
        } finally {
            syncInFlight.set(false)
        }
    }

    fun pushThemePreferenceAsync(context: Context, mode: EverydayTropicalTheme.ThemeMode) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val nowMs = System.currentTimeMillis()
        db.setConfigValue("ui_theme_updated_ms", nowMs.toString(), syncToCloud = false)
        if (!FirebaseConfig.isCloudSyncEnabled(app) || !FirebaseAuthManager.isSignedIn(app)) return
        syncExecutor.execute {
            runCatching {
                val firestore = FirebaseConfig.getFirestore(app) ?: return@execute
                val workspaceId = FirebaseConfig.getWorkspaceId(app)
                val themeStr = if (mode == EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY) "light" else "dark"
                val doc = hashMapOf<String, Any?>(
                    "pref_id" to "ui",
                    "theme_mode" to themeStr,
                    "client_updated_ms" to nowMs,
                    "updated_at" to db.nowIso(),
                    "source_device_id" to resolveDeviceId(db),
                    "server_version_ms" to nowMs
                )
                Tasks.await(
                    workspaceRoot(firestore, workspaceId)
                        .collection("preferences")
                        .document("ui")
                        .set(doc, SetOptions.merge()),
                    10,
                    TimeUnit.SECONDS
                )
            }
        }
    }

    private fun syncUiPreferences(
        app: Context,
        db: StrictRecordsLocalDb,
        firestore: FirebaseFirestore,
        workspaceId: String
    ) {
        val localMode = if (EverydayTropicalTheme.isLight(app)) "light" else "dark"
        val localUpdatedMs = db.getConfigValue("ui_theme_updated_ms", "0").toLongOrNull() ?: 0L
        val prefRef = workspaceRoot(firestore, workspaceId).collection("preferences").document("ui")
        val snap = runCatching { Tasks.await(prefRef.get(), 10, TimeUnit.SECONDS) }.getOrNull()
        if (snap != null && snap.exists()) {
            val remoteMode = snap.getString("theme_mode")?.trim()?.lowercase(java.util.Locale.US).orEmpty()
            val remoteMs = snap.getLong("client_updated_ms") ?: snap.getLong("server_version_ms") ?: 0L
            if ((remoteMode == "light" || remoteMode == "dark") && remoteMs > localUpdatedMs) {
                db.setConfigValue("ui_theme_updated_ms", remoteMs.toString(), syncToCloud = false)
                val targetMode = if (remoteMode == "light") {
                    EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY
                } else {
                    EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON
                }
                Handler(Looper.getMainLooper()).post {
                    EverydayTropicalTheme.setMode(app, targetMode, db)
                }
                return
            }
        }
        if (localUpdatedMs > 0L) {
            val doc = hashMapOf<String, Any?>(
                "pref_id" to "ui",
                "theme_mode" to localMode,
                "client_updated_ms" to localUpdatedMs,
                "updated_at" to db.nowIso(),
                "source_device_id" to resolveDeviceId(db),
                "server_version_ms" to System.currentTimeMillis()
            )
            runCatching { Tasks.await(prefRef.set(doc, SetOptions.merge()), 10, TimeUnit.SECONDS) }
        }
    }

    fun pushDeviceHeartbeat(context: Context, heartbeatPayload: JSONObject): Boolean {
        val app = context.applicationContext
        if (!FirebaseConfig.isCloudSyncEnabled(app) || !FirebaseAuthManager.isSignedIn(app)) return false
        val firestore = FirebaseConfig.getFirestore(app) ?: return false
        val workspaceId = FirebaseConfig.getWorkspaceId(app)
        val db = StrictRecordsLocalDb.getInstance(app)
        val deviceId = resolveDeviceId(db)
        val docMap = jsonToMap(heartbeatPayload).apply {
            put("device_id", deviceId)
            put("workspace_id", workspaceId)
            put("server_version_ms", System.currentTimeMillis())
            put("server_updated_at", FieldValue.serverTimestamp())
        }
        return runCatching {
            Tasks.await(
                workspaceRoot(firestore, workspaceId)
                    .collection("device_heartbeats")
                    .document(sanitizeDocumentId(deviceId))
                    .set(docMap, SetOptions.merge()),
                15,
                TimeUnit.SECONDS
            )
            true
        }.getOrDefault(false)
    }

    private fun pushOutboxBatches(
        app: Context,
        db: StrictRecordsLocalDb,
        firestore: FirebaseFirestore,
        workspaceId: String,
        deviceId: String
    ): Boolean {
        val root = workspaceRoot(firestore, workspaceId)
        while (true) {
            val batchItems = SupabaseOutboxStore.getPendingBatch(db, limit = 50)
            if (batchItems.isEmpty()) return true

            val writeBatch = firestore.batch()
            val baseVer = System.currentTimeMillis()
            batchItems.forEachIndexed { idx, item ->
                val docId = sanitizeDocumentId(item.entityKey)
                val ref = root.collection(item.entityTable).document(docId)
                val payloadJson = runCatching { JSONObject(item.payloadJson) }.getOrDefault(JSONObject())
                val rawMap = jsonToMap(payloadJson)
                val docData = if (item.entityTable == "evidence") {
                    val allowedEvidence = setOf(
                        "entity_table", "entity_key", "operation_id", "source_device_id",
                        "user_id", "workspace_id", "is_deleted", "server_version_ms",
                        "server_updated_at", "updated_at", "created_at",
                        "evidence_id", "submission_id", "activity_id", "session_id",
                        "task_category", "task_type", "evidence_date", "date",
                        "storage_path", "download_url", "file_name", "mime_type",
                        "file_size_bytes", "sha256_checksum", "validation_status",
                        "ai_validation_status", "evaluator_output", "points_awarded",
                        "hourly_occurrence_id", "notes"
                    )
                    if (!rawMap.containsKey("task_type") && rawMap["task_code"] is String) {
                        rawMap["task_type"] = rawMap["task_code"]!!
                    }
                    if (!rawMap.containsKey("task_category") && rawMap["category"] is String) {
                        rawMap["task_category"] = rawMap["category"]!!
                    }
                    if (!rawMap.containsKey("notes")) {
                        val desc = listOf("description", "reason_note", "reviewed_by")
                            .mapNotNull { (rawMap[it] as? String)?.takeIf { s -> s.isNotBlank() } }
                            .joinToString(" | ")
                            .take(2000)
                        if (desc.isNotBlank()) rawMap["notes"] = desc
                    }
                    rawMap.keys.retainAll(allowedEvidence)
                    rawMap
                } else {
                    rawMap
                }
                docData.apply {
                    put("entity_table", item.entityTable)
                    put("entity_key", item.entityKey)
                    put("operation_id", item.operationId)
                    put("source_device_id", deviceId)
                    put("user_id", workspaceId)
                    put("is_deleted", item.action.equals("DELETE", ignoreCase = true))
                    put("server_version_ms", baseVer + idx)
                    put("server_updated_at", FieldValue.serverTimestamp())
                }
                writeBatch.set(ref, docData, SetOptions.merge())
            }

            try {
                Tasks.await(writeBatch.commit(), 25, TimeUnit.SECONDS)
                for (item in batchItems) {
                    SupabaseOutboxStore.markApplied(db, item.operationId)
                    if (item.entityTable == "verified_places") {
                        VerifiedPlacesManager.onCloudPlaceSyncAcknowledged(
                            context = app,
                            placeId = item.entityKey,
                            isDelete = item.action.equals("DELETE", ignoreCase = true),
                            operationId = item.operationId
                        )
                    }
                }
            } catch (e: Exception) {
                val batchMsg = e.cause?.message ?: e.message ?: "Firestore writeBatch failed"
                Log.w(TAG, "Batch commit failed ($batchMsg); falling back to per-item writes so valid evidence/points are not blocked")
                var anySucceeded = false
                batchItems.forEachIndexed { idx, item ->
                    val docId = sanitizeDocumentId(item.entityKey)
                    val ref = root.collection(item.entityTable).document(docId)
                    val payloadJson = runCatching { JSONObject(item.payloadJson) }.getOrDefault(JSONObject())
                    val rawMap = jsonToMap(payloadJson)
                    val docData = if (item.entityTable == "evidence") {
                        val allowedEvidence = setOf(
                            "entity_table", "entity_key", "operation_id", "source_device_id",
                            "user_id", "workspace_id", "is_deleted", "server_version_ms",
                            "server_updated_at", "updated_at", "created_at",
                            "evidence_id", "submission_id", "activity_id", "session_id",
                            "task_category", "task_type", "evidence_date", "date",
                            "storage_path", "download_url", "file_name", "mime_type",
                            "file_size_bytes", "sha256_checksum", "validation_status",
                            "ai_validation_status", "evaluator_output", "points_awarded",
                            "hourly_occurrence_id", "notes"
                        )
                        if (!rawMap.containsKey("task_type") && rawMap["task_code"] is String) {
                            rawMap["task_type"] = rawMap["task_code"]!!
                        }
                        if (!rawMap.containsKey("task_category") && rawMap["category"] is String) {
                            rawMap["task_category"] = rawMap["category"]!!
                        }
                        if (!rawMap.containsKey("notes")) {
                            val desc = listOf("description", "reason_note", "reviewed_by")
                                .mapNotNull { (rawMap[it] as? String)?.takeIf { s -> s.isNotBlank() } }
                                .joinToString(" | ")
                                .take(2000)
                            if (desc.isNotBlank()) rawMap["notes"] = desc
                        }
                        rawMap.keys.retainAll(allowedEvidence)
                        rawMap
                    } else {
                        rawMap
                    }
                    docData.apply {
                        put("entity_table", item.entityTable)
                        put("entity_key", item.entityKey)
                        put("operation_id", item.operationId)
                        put("source_device_id", deviceId)
                        put("user_id", workspaceId)
                        put("is_deleted", item.action.equals("DELETE", ignoreCase = true))
                        put("server_version_ms", baseVer + idx)
                        put("server_updated_at", FieldValue.serverTimestamp())
                    }
                    try {
                        Tasks.await(ref.set(docData, SetOptions.merge()), 15, TimeUnit.SECONDS)
                        SupabaseOutboxStore.markApplied(db, item.operationId)
                        if (item.entityTable == "verified_places") {
                            VerifiedPlacesManager.onCloudPlaceSyncAcknowledged(
                                context = app,
                                placeId = item.entityKey,
                                isDelete = item.action.equals("DELETE", ignoreCase = true),
                                operationId = item.operationId
                            )
                        }
                        anySucceeded = true
                    } catch (itemErr: Exception) {
                        val itemMsg = itemErr.cause?.message ?: itemErr.message ?: batchMsg
                        Log.w(TAG, "Outbox item failed (${item.entityTable}/${item.entityKey}): $itemMsg")
                        SupabaseOutboxStore.scheduleRetryWithBackoff(
                            db,
                            listOf(item.operationId),
                            itemMsg
                        )
                    }
                }
                if (!anySucceeded) return false
            }

            if (batchItems.size < 50) return true
        }
    }

    private fun pullDeltaChanges(
        context: Context,
        db: StrictRecordsLocalDb,
        firestore: FirebaseFirestore,
        workspaceId: String
    ): Boolean {
        val root = workspaceRoot(firestore, workspaceId)
        val sinceVersion = SupabaseOutboxStore.getCursorVersion(db, CURSOR_KEY_GLOBAL)
        var maxVersionSeen = sinceVersion
        var anyApplied = false

        // Optional profile metadata
        runCatching {
            val profileSnap = Tasks.await(root.collection("meta").document("profile").get(), 10, TimeUnit.SECONDS)
            if (profileSnap.exists()) {
                val prof = mapToJson(profileSnap.data)
                val remoteGen = prof.optInt("ledger_generation", prof.optInt("points_ledger_generation", 1))
                if (remoteGen > db.getLocalLedgerGeneration(false)) {
                    db.applyServerLedgerGeneration(remoteGen, false)
                    anyApplied = true
                }
                val dn = prof.optString("display_name")
                if (dn.isNotBlank()) db.setConfigValue("user_display_name", dn, syncToCloud = false)
                if (prof.has("confirmed_score")) {
                    val s = prof.optInt("confirmed_score", 0).toString()
                    db.setConfigValue("server_verified_points", s, syncToCloud = false)
                    db.setConfigValue("server_shared_score", s, syncToCloud = false)
                }
                if (prof.has("streak_days")) {
                    db.setConfigValue("server_streak_days", prof.optInt("streak_days", 0).toString(), syncToCloud = false)
                }
            }
        }

        val collectionsToPull = listOf(
            "user_settings",
            "schedules",
            "evidence",
            "points_transactions",
            "strict_sessions",
            "family_mode",
            "rewards",
            "verified_places",
            "health_domain_records"
        )

        for (colName in collectionsToPull) {
            val snap = Tasks.await(
                root.collection(colName)
                    .whereGreaterThan("server_version_ms", sinceVersion)
                    .orderBy("server_version_ms", Query.Direction.ASCENDING)
                    .limit(200)
                    .get(),
                15,
                TimeUnit.SECONDS
            )

            for (doc in snap.documents) {
                val row = mapToJson(doc.data)
                val docVer = row.optLong("server_version_ms", 0L)
                if (docVer > maxVersionSeen) maxVersionSeen = docVer
                if (!row.has("entity_key")) row.put("entity_key", doc.id)

                when (colName) {
                    "user_settings" -> {
                        val key = row.optString("setting_key").ifBlank { row.optString("entity_key") }
                        if (key.isNotBlank()) {
                            if (row.optBoolean("is_deleted", false)) {
                                db.writableDatabase.delete("system_config", "config_key = ?", arrayOf(key))
                            } else {
                                val valObj = row.optJSONObject("setting_value")
                                val rawVal = if (valObj != null && valObj.has("value")) {
                                    valObj.optString("value")
                                } else {
                                    valObj?.toString().orEmpty()
                                }
                                if (key == "android_app_locks") {
                                    runCatching { db.setRemoteAppLocks(JSONObject(rawVal)) }
                                } else {
                                    db.setConfigValue(key, rawVal, syncToCloud = false)
                                }
                            }
                            anyApplied = true
                        }
                    }
                    "schedules" -> {
                        applyRemoteSchedule(db, row)
                        anyApplied = true
                    }
                    "points_transactions" -> {
                        if (applyRemotePointTransaction(db, row)) {
                            anyApplied = true
                            val todayScore = db.getScore(db.nowDate(), false).toString()
                            db.setConfigValue("server_verified_points", todayScore, syncToCloud = false)
                            db.setConfigValue("server_shared_score", todayScore, syncToCloud = false)
                            StrictWidgetUpdates.request(context, "points")
                        }
                    }
                    "evidence" -> {
                        applyRemoteEvidence(db, row)
                        anyApplied = true
                    }
                    "strict_sessions" -> {
                        applyRemoteStrictSession(context, row)
                        anyApplied = true
                    }
                    "family_mode" -> {
                        applyRemoteFamilyMode(context, row)
                        anyApplied = true
                    }
                    "rewards" -> {
                        val rewardId = row.optString("reward_id").ifBlank { row.optString("entity_key") }
                        if (rewardId.isNotBlank()) {
                            db.setConfigValue("firebase_reward_$rewardId", row.toString(), syncToCloud = false)
                            anyApplied = true
                        }
                    }
                    "verified_places" -> {
                        applyRemoteVerifiedPlace(context, row)
                        anyApplied = true
                    }
                    "health_domain_records" -> {
                        applyRemoteHealthDomainRecord(context, db, row)
                        anyApplied = true
                    }
                }
            }
        }

        if (maxVersionSeen > sinceVersion) {
            SupabaseOutboxStore.updateCursorVersion(db, CURSOR_KEY_GLOBAL, maxVersionSeen)
        }
        if (anyApplied) {
            runCatching {
                context.sendBroadcast(Intent(ACTION_CLOUD_SYNC_APPLIED).setPackage(context.packageName))
            }
        }
        return true
    }

    private fun applyRemoteSchedule(db: StrictRecordsLocalDb, row: JSONObject) {
        val scheduleId = row.optString("schedule_id").ifBlank { row.optString("entity_key") }
        if (scheduleId.isBlank()) return
        if (row.optBoolean("is_deleted", false)) {
            db.writableDatabase.delete("routine_schedules", "schedule_id = ?", arrayOf(scheduleId))
            return
        }
        val cv = ContentValues().apply {
            put("schedule_id", scheduleId)
            put("account_id", row.optString("user_id", "user_lok"))
            put("schedule_version", row.optInt("schedule_version", 1))
            put("schedule_date", row.optString("schedule_date", db.nowDate()))
            put("timezone", row.optString("timezone", "Asia/Kolkata"))
            put("status", row.optString("status", "DRAFT"))
            put("wake_up_time", row.optString("wake_up_time", "07:00"))
            put("bath_time", row.optString("bath_time", "07:30"))
            put("gym_time", row.optString("gym_time", "18:30"))
            put("gym_duration_minutes", row.optInt("gym_duration_minutes", 90))
            put("gym_enabled", if (row.optBoolean("gym_enabled", true)) 1 else 0)
            put("gym_required_by_admin", if (row.optBoolean("gym_required_by_admin", false)) 1 else 0)
            put("custom_activities_json", row.optJSONArray("custom_activities")?.toString() ?: "[]")
            put("is_locked", if (row.optBoolean("is_locked", false)) 1 else 0)
            put("confirmed_at", row.optString("confirmed_at", ""))
            put("confirmed_by_device", row.optString("confirmed_by_device", ""))
            put("updated_at", row.optString("updated_at", db.nowIso()))
        }
        db.writableDatabase.insertWithOnConflict("routine_schedules", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    internal fun applyRemotePointTransaction(db: StrictRecordsLocalDb, row: JSONObject): Boolean {
        val localGen = db.getLocalLedgerGeneration(false)
        val eventType = row.optString("event_type", "SYNC_EVENT")
        val txGen = row.optInt("ledger_generation", row.optInt("reset_generation", 0))
        if (eventType.equals("POINTS_RESET", ignoreCase = true)) {
            val targetGen = if (txGen > 0) txGen else localGen + 1
            if (targetGen > localGen) {
                db.applyServerLedgerGeneration(targetGen, false)
                return true
            }
            return false
        }
        if (row.optBoolean("is_deleted", false)) return false
        if (txGen in 1 until localGen) return false

        val eventId = row.optString("event_id").ifBlank { row.optString("entity_key") }
        if (eventId.isBlank()) return false

        val rawAuditObj = row.optJSONObject("audit") ?: runCatching {
            val s = row.optString("audit_json", "")
            if (s.startsWith("{")) JSONObject(s) else JSONObject()
        }.getOrDefault(JSONObject())
        val evidenceId = row.optString("evidence_id").ifBlank { rawAuditObj.optString("evidence_id") }
        val relatedTaskId = row.optString("related_task_id").ifBlank { rawAuditObj.optString("activity_id") }
        if (evidenceId.isNotBlank() && !rawAuditObj.has("evidence_id")) {
            rawAuditObj.put("evidence_id", evidenceId)
        }
        if (relatedTaskId.isNotBlank() && !rawAuditObj.has("activity_id")) {
            rawAuditObj.put("activity_id", relatedTaskId)
        }

        val cv = ContentValues().apply {
            put("event_id", eventId)
            put("date", row.optString("tx_date", row.optString("date", db.nowDate())))
            put("is_dev_mode", 0)
            put("timestamp", row.optString("created_at", row.optString("timestamp", db.nowIso())))
            put("event_type", eventType)
            put("description", row.optString("description", ""))
            put("points", row.optInt("points", 0))
            put("device_id", row.optString("device_id", row.optString("source_device_id", "")))
            put("account_id", row.optString("user_id", "user_lok"))
            put("rule_version", row.optInt("rule_version", 1))
            put("hidden_by_reset_gen", 0)
            put("audit_json", rawAuditObj.toString())
        }
        val rowId = db.writableDatabase.insertWithOnConflict("score_events", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        return rowId != -1L
    }

    internal fun applyRemoteEvidence(db: StrictRecordsLocalDb, row: JSONObject) {
        val submissionId = row.optString("submission_id").ifBlank { row.optString("evidence_id").ifBlank { row.optString("entity_key") } }
        if (submissionId.isBlank()) return
        val evidenceId = row.optString("evidence_id").ifBlank { submissionId }
        val status = row.optString("validation_status", row.optString("status", "SUBMITTED_PENDING_EVALUATION"))
        val pts = row.optInt("points_awarded", 0)
        val updatedAt = row.optString("updated_at", db.nowIso())

        val cv = ContentValues().apply {
            put("state", if (status == "APPROVED") PersistentUploadQueueManager.States.APPROVED else status)
            put("ai_validation_status", status)
            put("points_awarded", pts)
            put("updated_at", updatedAt)
        }
        runCatching {
            db.writableDatabase.update(
                PersistentUploadQueueManager.TABLE_NAME,
                cv,
                "submission_id = ?",
                arrayOf(submissionId)
            )
        }

        val date = row.optString("date", db.nowDate())
        val taskCode = row.optString("task_code", "HOURLY").ifBlank { "HOURLY" }
        val taskTitle = row.optString("task_title", taskCode)
        val mappedReviewStatus = when (status.uppercase()) {
            "APPROVED", "VERIFIED", "AUTO_APPROVED", "ACCEPTED" -> "APPROVED"
            "REJECTED", "FAILED" -> "REJECTED"
            "NEEDS_REVIEW", "FLAGGED_FOR_REVIEW", "PENDING_MANUAL_REVIEW" -> "NEEDS_REVIEW"
            else -> "PENDING"
        }
        val existingPath = runCatching {
            db.readableDatabase.rawQuery("SELECT file_path FROM proof_reviews WHERE evidence_id = ?", arrayOf(evidenceId)).use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty() else ""
            }
        }.getOrDefault("")
        val localPathValid = existingPath.isNotBlank() && File(existingPath).exists()

        val reviewCv = ContentValues().apply {
            put("evidence_id", evidenceId)
            put("date", date)
            put("user_id", row.optString("user_id", "user_lok"))
            put("task_code", taskCode)
            put("task_title", taskTitle)
            put("status", mappedReviewStatus)
            put("file_path", if (localPathValid) existingPath else "")
            put("submitted_at", row.optString("submitted_at", updatedAt))
            put("reviewed_at", row.optString("reviewed_at", updatedAt))
            put("reviewed_by", row.optString("reviewed_by", "CloudSync"))
            put("decision", row.optString("decision", mappedReviewStatus))
            put("points_awarded", pts)
            put("reason_note", row.optString("reason_note", ""))
            put("sha256_hash", row.optString("sha256_hash", ""))
            put("submission_id", submissionId)
            put("activity_id", row.optString("activity_id", ""))
            put("category", row.optString("category", ""))
            put("audit_json", JSONObject().apply {
                put("storage_path", row.optString("storage_path", ""))
                put("device_id", row.optString("device_id", row.optString("source_device_id", "")))
                put("cloud_synced", true)
            }.toString())
        }
        db.writableDatabase.insertWithOnConflict("proof_reviews", null, reviewCv, SQLiteDatabase.CONFLICT_REPLACE)
        db.invalidateApprovedProofCache(evidenceId)

        val slotId = row.optString("slot_id", "")
        if (slotId.isNotBlank()) {
            val slotStatus = when (mappedReviewStatus) {
                "APPROVED" -> "ACCEPTED"
                "REJECTED" -> "REJECTED"
                else -> "PENDING_REVIEW"
            }
            runCatching {
                db.writableDatabase.execSQL(
                    "UPDATE hydration_hourly_slots SET status = ?, points_awarded = ?, submission_id = ?, updated_at = ? WHERE slot_id = ?",
                    arrayOf(slotStatus, pts, submissionId, System.currentTimeMillis().toString(), slotId)
                )
            }
        }
    }

    internal fun applyRemoteVerifiedPlace(context: Context, row: JSONObject) {
        val entityKey = row.optString("entity_key", "")
        val placeId = row.optString("place_id").ifBlank { entityKey.removePrefix("verified_place_") }
        if (placeId.isBlank()) return
        val existing = VerifiedPlacesManager.getSavedPlaces(context).toMutableList()
        if (row.optBoolean("is_deleted", false) || (row.has("is_active") && !row.optBoolean("is_active", true))) {
            VerifiedPlacesManager.savePlacesLocal(context, existing.filterNot { it.placeId == placeId })
            return
        }
        val parsed = VerifiedPlacesManager.VerifiedPlace.fromJson(row) ?: return
        val updated = existing.filterNot { it.placeId == parsed.placeId }.toMutableList()
        updated.add(0, parsed)
        VerifiedPlacesManager.savePlacesLocal(context, updated)
    }

    internal fun applyRemoteHealthDomainRecord(context: Context, db: StrictRecordsLocalDb, row: JSONObject) {
        val recordType = row.optString("record_type", "")
        val entityKey = row.optString("entity_key", "")
        if (recordType == "verified_place" || entityKey.startsWith("verified_place_")) {
            applyRemoteVerifiedPlace(context, row)
        } else if (entityKey.isNotBlank()) {
            db.setConfigValue("firebase_health_$entityKey", row.toString(), syncToCloud = false)
        }
    }

    private fun applyRemoteStrictSession(context: Context, row: JSONObject) {
        val sessionId = row.optString("session_id").ifBlank { row.optString("entity_key") }
        val status = row.optString("status", "INACTIVE")
        val phase = row.optString("session_phase", "INACTIVE")
        val isActive = status.uppercase() == "ACTIVE" && !row.optBoolean("is_deleted", false)
        FirebaseRealtimeSyncClient.setStrictSessionActive(context, isActive)
        val prefs = context.getSharedPreferences("strict_session_participant", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("session_id", if (isActive) sessionId else "")
            .putString("session_phase", phase)
            .putString("status", status)
            .apply()
    }

    private fun applyRemoteFamilyMode(context: Context, row: JSONObject) {
        if (row.optBoolean("is_deleted", false)) return
        val sessionId = row.optString("session_id").ifBlank { row.optString("entity_key") }
        if (sessionId.isBlank()) return
        val policy = row.optJSONObject("policy")
        val normalized = JSONObject().apply {
            put("session_id", sessionId)
            put("account_id", row.optString("account_id", row.optString("user_id", "user_lok")))
            put("date", row.optString("schedule_date", row.optString("date", "")))
            put("start_time", row.optString("start_time", ""))
            put("end_time", row.optString("end_time", ""))
            put("start_ms", row.optLong("start_ms", 0L))
            put("end_ms", row.optLong("end_ms", 0L))
            put("duration_minutes", row.optInt("duration_minutes", policy?.optInt("duration_minutes", 0) ?: 0))
            put("description", row.optString("reason", row.optString("description", "")))
            put("pc_device_id", row.optString("device_id", row.optString("pc_device_id", "")))
            put("pc_device_name", policy?.optString("pc_device_name", row.optString("pc_device_name", "Windows PC")) ?: "Windows PC")
            put("status", row.optString("status", if (row.optBoolean("active", false)) "ACTIVE" else "COMPLETED"))
        }
        runCatching { FamilyModeManager.applySessionSnapshot(context.applicationContext, normalized) }
    }

    data class JoinPairCodeResult(
        val success: Boolean,
        val workspaceId: String = "",
        val error: String = ""
    )

    fun joinWorkspaceByCloudCode(context: Context, rawCode: String): JoinPairCodeResult {
        val code = rawCode.trim().uppercase()
        if (code.length < 6) {
            return JoinPairCodeResult(false, error = "Enter the 6-character Cloud Pair Code from PC")
        }
        val appCtx = context.applicationContext
        if (!FirebaseConfig.isConfigured(appCtx)) {
            return JoinPairCodeResult(false, error = "Firebase configuration missing on APK")
        }
        if (!FirebaseAuthManager.isSignedIn(appCtx)) {
            val anon = FirebaseAuthManager.signInAnonymously(appCtx)
            if (!anon.success) {
                return JoinPairCodeResult(false, error = anon.error.ifBlank { "Cloud sign-in failed" })
            }
        }
        val uid = FirebaseAuthManager.currentUserId(appCtx)
        val firestore = FirebaseConfig.getFirestore(appCtx)
            ?: return JoinPairCodeResult(false, error = "Firestore unavailable")
        return try {
            val pairSnap = Tasks.await(
                firestore.collection("pair_codes").document(code).get(),
                12,
                TimeUnit.SECONDS
            )
            if (!pairSnap.exists()) {
                return JoinPairCodeResult(false, error = "Invalid or expired Cloud Pair Code")
            }
            val wsId = pairSnap.getString("workspace_id").orEmpty().trim()
            val expiresAtMs = pairSnap.getLong("expires_at_ms") ?: 0L
            if (wsId.isBlank() || (expiresAtMs in 1..System.currentTimeMillis())) {
                return JoinPairCodeResult(false, error = "Cloud Pair Code expired. Generate a new code on PC.")
            }
            val nowMs = System.currentTimeMillis()
            val nowIso = StrictRecordsLocalDb.getInstance(appCtx).nowIso()
            val devName = (android.os.Build.MODEL ?: "Android").take(120)
            val memberDoc = hashMapOf<String, Any>(
                "uid" to uid,
                "member_uid" to uid,
                "workspace_id" to wsId,
                "role" to "device",
                "device_name" to devName,
                "pair_code" to code,
                "active" to true,
                "joined_at" to nowIso,
                "joined_at_ms" to nowMs,
                "updated_at" to nowIso,
                "server_version_ms" to nowMs
            )
            Tasks.await(
                workspaceRoot(firestore, wsId).collection("members").document(uid).set(memberDoc),
                12,
                TimeUnit.SECONDS
            )
            FirebaseConfig.setWorkspaceId(appCtx, wsId, pinnedByPairCode = true)
            FirebaseRealtimeSyncClient.disconnect("workspace_changed")
            FirebaseRealtimeSyncClient.reconcileConnectionState(appCtx)
            FirebaseRecoverySyncWorker.schedulePeriodicRecovery(appCtx)
            seedInitialLocalSyncBackfill(appCtx)
            syncNowBlocking(appCtx, "join_cloud_pair_code")
            JoinPairCodeResult(true, workspaceId = wsId)
        } catch (e: Exception) {
            val msg = e.cause?.message ?: e.message ?: "Failed to join PC cloud workspace"
            Log.w(TAG, "joinWorkspaceByCloudCode failed: $msg")
            JoinPairCodeResult(false, error = msg)
        }
    }

    private fun resolveDeviceId(db: StrictRecordsLocalDb): String {
        val reg = db.getDeviceRegistration()
        val id = reg?.optString("device_id").orEmpty()
        return id.ifBlank { "android_local" }
    }
}
