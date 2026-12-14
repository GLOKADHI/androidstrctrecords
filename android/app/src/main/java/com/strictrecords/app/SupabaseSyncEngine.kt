@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local-first bidirectional synchronization engine backed by Supabase PostgreSQL + Storage.
 *
 * Design guarantees:
 * - Debounced, batch uploads from `cloud_sync_outbox` (`sync_push_batch` RPC).
 * - Cursor-based incremental downloads (`sync_pull_changes` RPC) including tombstones.
 * - Idempotent writes via `operation_id` and `idempotency_key`.
 * - Explicit conflict resolution: server-validated points/evidence/rewards and locked
 *   schedules/active strict sessions cannot be overwritten by stale local mutations.
 */
object SupabaseSyncEngine {
    private const val TAG = "SupabaseSync"
    const val ACTION_CLOUD_SYNC_APPLIED = "com.strictrecords.app.ACTION_SUPABASE_SYNC_APPLIED"

    private val syncExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "Supabase-Sync-Worker").apply { isDaemon = true }
    }
    private val debounceHandler = Handler(Looper.getMainLooper())
    private val syncInFlight = AtomicBoolean(false)
    private var pendingDebounceRunnable: Runnable? = null

    fun triggerDebouncedSync(context: Context, reason: String = "change", delayMs: Long = 2_000L) {
        val app = context.applicationContext
        if (!SupabaseConfig.isCloudSyncEnabled(app) || !SupabaseAuthManager.isSignedIn(app)) return
        synchronized(this) {
            pendingDebounceRunnable?.let { debounceHandler.removeCallbacks(it) }
            val runnable = Runnable {
                syncExecutor.execute {
                    runCatching { syncNowBlocking(app, reason) }
                        .onFailure { Log.w(TAG, "Debounced sync failed ($reason): ${it.message}") }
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
        if (SupabaseConfig.isCloudSyncEnabled(app) && SupabaseAuthManager.isSignedIn(app)) {
            triggerDebouncedSync(app, "setting:$key", delayMs = 1_500L)
        }
    }

    fun enqueueScheduleChange(context: Context, scheduleId: String, schedulePayload: JSONObject, expectedServerVersion: Long? = null) {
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

    fun syncNowBlocking(context: Context, reason: String = "manual"): Boolean {
        val app = context.applicationContext
        if (!SupabaseConfig.isCloudSyncEnabled(app)) return false
        if (!SupabaseAuthManager.isSignedIn(app)) return false
        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) {
            if (SupabaseOutboxStore.hasPendingChanges(StrictRecordsLocalDb.getInstance(app))) {
                SupabaseRecoverySyncWorker.enqueueImmediateWhenConnected(app)
            }
            return false
        }
        if (!syncInFlight.compareAndSet(false, true)) return false

        val db = StrictRecordsLocalDb.getInstance(app)
        return try {
            val accessToken = SupabaseAuthManager.ensureValidAccessToken(app) ?: return false
            val deviceId = resolveDeviceId(db)

            val pushOk = pushOutboxBatches(app, db, accessToken, deviceId)
            val pullOk = pullDeltaChanges(app, db, accessToken, deviceId)
            if (pushOk && pullOk) {
                db.setConfigValue("supabase_last_sync_at", db.nowIso(), syncToCloud = false)
                db.setConfigValue("supabase_sync_status", "SYNCED", syncToCloud = false)
                SupabaseOutboxStore.pruneAppliedOlderThan(db)
                Log.d(TAG, "Supabase sync completed ($reason)")
            }
            pushOk && pullOk
        } catch (e: Exception) {
            Log.w(TAG, "Supabase sync failed ($reason): ${e.message}")
            db.setConfigValue("supabase_sync_status", "OFFLINE_RETRY_SCHEDULED", syncToCloud = false)
            SupabaseRecoverySyncWorker.enqueueImmediateWhenConnected(app)
            false
        } finally {
            syncInFlight.set(false)
        }
    }

    fun requestServerProofApproval(
        context: Context,
        submissionId: String,
        points: Int,
        evaluatorOutput: JSONObject = JSONObject()
    ): JSONObject? {
        val app = context.applicationContext
        val token = SupabaseAuthManager.ensureValidAccessToken(app) ?: return null
        val payload = JSONObject()
            .put("action", "APPROVE_EVIDENCE")
            .put("submission_id", submissionId)
            .put("points", points)
            .put("evaluator_output", evaluatorOutput)
        val edgeResp = postJson(
            context = app,
            path = "/functions/v1/validate-evidence-and-award",
            accessToken = token,
            body = payload
        )
        if (edgeResp != null) return edgeResp
        return postJson(
            context = app,
            path = "/rest/v1/rpc/server_approve_proof_and_award_points",
            accessToken = token,
            body = JSONObject()
                .put("p_submission_id", submissionId)
                .put("p_points", points)
                .put("p_approved_by", "ANDROID_SERVER_RPC")
                .put("p_evaluator_output", evaluatorOutput)
        )
    }

    fun requestServerRewardUnlock(
        context: Context,
        rewardId: String,
        rewardType: String,
        pointsCost: Int,
        entitlementMinutes: Int,
        rewardDate: String
    ): JSONObject? {
        val app = context.applicationContext
        val token = SupabaseAuthManager.ensureValidAccessToken(app) ?: return null
        return postJson(
            context = app,
            path = "/rest/v1/rpc/server_unlock_reward",
            accessToken = token,
            body = JSONObject()
                .put("p_reward_id", rewardId)
                .put("p_reward_type", rewardType)
                .put("p_points_cost", pointsCost)
                .put("p_entitlement_minutes", entitlementMinutes)
                .put("p_reward_date", rewardDate)
        )
    }

    private fun pushOutboxBatches(
        context: Context,
        db: StrictRecordsLocalDb,
        accessToken: String,
        deviceId: String
    ): Boolean {
        while (true) {
            val batch = SupabaseOutboxStore.getPendingBatch(db, limit = 50)
            if (batch.isEmpty()) return true

            val opsArray = JSONArray()
            for (item in batch) {
                val opObj = JSONObject()
                    .put("operation_id", item.operationId)
                    .put("entity_table", item.entityTable)
                    .put("entity_key", item.entityKey)
                    .put("action", item.action)
                    .put("payload", runCatching { JSONObject(item.payloadJson) }.getOrDefault(JSONObject()))
                if (item.expectedServerVersion != null) {
                    opObj.put("expected_server_version", item.expectedServerVersion)
                }
                opsArray.put(opObj)
            }

            val rpcBody = JSONObject()
                .put("p_device_id", deviceId)
                .put("p_operations", opsArray)

            val resp = postJson(context, "/rest/v1/rpc/sync_push_batch", accessToken, rpcBody)
            if (resp == null) {
                SupabaseOutboxStore.scheduleRetryWithBackoff(
                    db,
                    batch.map { it.operationId },
                    "Network or RPC unavailable"
                )
                return false
            }

            val results = resp.optJSONArray("results") ?: JSONArray()
            for (i in 0 until results.length()) {
                val r = results.optJSONObject(i) ?: continue
                val opId = r.optString("operation_id")
                val outcome = r.optString("outcome")
                when (outcome) {
                    "APPLIED", "DUPLICATE_IGNORED" -> SupabaseOutboxStore.markApplied(db, opId)
                    "CONFLICT_SERVER_NEWER", "REJECTED_LOCKED_SCHEDULE" ->
                        SupabaseOutboxStore.markConflictOrRejected(db, opId, SupabaseOutboxStore.STATUS_CONFLICT, outcome)
                    else ->
                        SupabaseOutboxStore.markConflictOrRejected(db, opId, SupabaseOutboxStore.STATUS_REJECTED, outcome)
                }
            }
            if (batch.size < 50) return true
        }
    }

    private fun pullDeltaChanges(
        context: Context,
        db: StrictRecordsLocalDb,
        accessToken: String,
        deviceId: String
    ): Boolean {
        val sinceVersion = SupabaseOutboxStore.getLastPulledVersion(db)
        val rpcBody = JSONObject()
            .put("p_device_id", deviceId)
            .put("p_since_version", sinceVersion)
            .put("p_limit", 200)

        val resp = postJson(context, "/rest/v1/rpc/sync_pull_changes", accessToken, rpcBody) ?: return false
        val latestVersion = resp.optLong("latest_version", sinceVersion)
        val changes = resp.optJSONObject("changes") ?: JSONObject()

        var anyApplied = false
        resp.optJSONObject("profile")?.let { prof ->
            val dn = prof.optString("display_name")
            if (dn.isNotBlank()) db.setConfigValue("user_display_name", dn, syncToCloud = false)
            if (prof.has("confirmed_score")) {
                db.setConfigValue("server_verified_points", prof.optInt("confirmed_score", 0).toString(), syncToCloud = false)
            }
            if (prof.has("streak_days")) {
                db.setConfigValue("server_streak_days", prof.optInt("streak_days", 0).toString(), syncToCloud = false)
            }
            anyApplied = true
        }

        changes.optJSONArray("user_settings")?.let { arr ->
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                val key = row.optString("setting_key")
                if (key.isBlank()) continue
                if (row.optBoolean("is_deleted", false)) {
                    db.writableDatabase.delete("system_config", "config_key = ?", arrayOf(key))
                } else {
                    val valObj = row.optJSONObject("setting_value")
                    val rawVal = if (valObj != null && valObj.has("value")) valObj.optString("value") else valObj?.toString().orEmpty()
                    db.setConfigValue(key, rawVal, syncToCloud = false)
                }
                anyApplied = true
            }
        }

        changes.optJSONArray("schedules")?.let { arr ->
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                applyRemoteSchedule(db, row)
                anyApplied = true
            }
        }

        changes.optJSONArray("points_transactions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                applyRemotePointTransaction(db, row)
                anyApplied = true
            }
        }

        changes.optJSONArray("evidence")?.let { arr ->
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                applyRemoteEvidence(db, row)
                anyApplied = true
            }
        }

        changes.optJSONArray("strict_sessions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                applyRemoteStrictSession(context, row)
                anyApplied = true
            }
        }

        changes.optJSONArray("rewards")?.let { arr ->
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                val rewardId = row.optString("reward_id")
                if (rewardId.isNotBlank()) {
                    db.setConfigValue("supabase_reward_$rewardId", row.toString())
                    anyApplied = true
                }
            }
        }

        SupabaseOutboxStore.updateLastPulledVersion(db, latestVersion)
        if (anyApplied) {
            runCatching {
                context.sendBroadcast(Intent(ACTION_CLOUD_SYNC_APPLIED).setPackage(context.packageName))
            }
        }
        return true
    }

    private fun applyRemoteSchedule(db: StrictRecordsLocalDb, row: JSONObject) {
        val scheduleId = row.optString("schedule_id")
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

    private fun applyRemotePointTransaction(db: StrictRecordsLocalDb, row: JSONObject) {
        if (row.optBoolean("is_deleted", false)) return
        val eventId = row.optString("event_id")
        if (eventId.isBlank()) return
        val cv = ContentValues().apply {
            put("event_id", eventId)
            put("date", row.optString("tx_date", db.nowDate()))
            put("is_dev_mode", 0)
            put("timestamp", row.optString("created_at", db.nowIso()))
            put("event_type", row.optString("event_type", "SYNC_EVENT"))
            put("description", row.optString("description", ""))
            put("points", row.optInt("points", 0))
            put("device_id", row.optString("device_id", ""))
            put("account_id", row.optString("user_id", "user_lok"))
            put("rule_version", row.optInt("rule_version", 1))
            put("audit_json", row.optJSONObject("audit")?.toString() ?: "{}")
        }
        db.writableDatabase.insertWithOnConflict("score_events", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    private fun applyRemoteEvidence(db: StrictRecordsLocalDb, row: JSONObject) {
        val submissionId = row.optString("submission_id")
        if (submissionId.isBlank()) return
        val status = row.optString("validation_status", "SUBMITTED_PENDING_EVALUATION")
        val pts = row.optInt("points_awarded", 0)
        val cv = ContentValues().apply {
            put("state", if (status == "APPROVED") PersistentUploadQueueManager.States.APPROVED else status)
            put("ai_validation_status", status)
            put("points_awarded", pts)
            put("updated_at", row.optString("updated_at", db.nowIso()))
        }
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            cv,
            "submission_id = ?",
            arrayOf(submissionId)
        )
    }

    private fun applyRemoteStrictSession(context: Context, row: JSONObject) {
        val sessionId = row.optString("session_id")
        val status = row.optString("status", "INACTIVE")
        val phase = row.optString("session_phase", "INACTIVE")
        val isActive = status.uppercase() == "ACTIVE" && !row.optBoolean("is_deleted", false)
        SupabaseRealtimeClient.setStrictSessionActive(context, isActive)
        val prefs = context.getSharedPreferences("strict_session_participant", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("session_id", if (isActive) sessionId else "")
            .putString("session_phase", phase)
            .putString("status", status)
            .apply()
    }

    private fun resolveDeviceId(db: StrictRecordsLocalDb): String {
        val reg = db.getDeviceRegistration()
        val id = reg?.optString("device_id").orEmpty()
        return id.ifBlank { "android_local" }
    }

    internal fun postJson(context: Context, path: String, accessToken: String, body: JSONObject): JSONObject? {
        val baseUrl = SupabaseConfig.getSupabaseUrl(context)
        val apiKey = SupabaseConfig.getPublishableKey(context)
        if (!SupabaseConfig.isValidSupabaseUrl(baseUrl) || apiKey.isBlank()) return null
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 20_000
                instanceFollowRedirects = false
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("apikey", apiKey)
                setRequestProperty("Authorization", "Bearer $accessToken")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code in 200..299) {
                if (text.isBlank()) JSONObject() else JSONObject(text)
            } else {
                Log.w(TAG, "Supabase POST $path returned HTTP $code: ${text.take(300)}")
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Supabase POST $path failed: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }
}
