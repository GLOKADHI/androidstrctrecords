@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Full child-owned Android local SQLite + DietLocalStore -> Firestore sync.
 *
 * Uses hash deduplication (`ext_sync_digest_<collection>_<docId>`) so unchanged records are skipped,
 * preserves original record IDs, timestamps, and evidence SHA-256 checksums, and binds ownership to
 * the student's authenticated Firebase UID.
 */
object AndroidExtendedChildSync {

    private const val TAG = "AndroidExtendedSync"
    private val SENSITIVE_COLUMNS = setOf(
        "password", "passcode", "refresh_token", "id_token", "access_token",
        "api_key", "private_key", "secret", "fcm_token", "device_token", "admin_pin"
    )

    private data class TableSyncSpec(
        val sqliteTable: String,
        val firestoreCollection: String,
        val idColumns: List<String>,
        val recordKind: String,
        val limit: Int = 60,
        val orderByDesc: String = "rowid"
    )

    private val TABLE_SPECS = listOf(
        TableSyncSpec("travel_heart_ledger", "coins_rewards", listOf("ledger_id", "entry_id", "id"), "travel_heart", 60),
        TableSyncSpec("gym_heart_ledger", "coins_rewards", listOf("ledger_id", "entry_id", "id"), "gym_heart", 60),
        TableSyncSpec("early_sleep_video_rewards", "coins_rewards", listOf("reward_id", "wake_date"), "early_sleep_reward", 30),
        TableSyncSpec("hydration_hourly_slots", "hydration_records", listOf("slot_id"), "hydration_slot", 48, "updated_at"),
        TableSyncSpec("hydration_submissions", "hydration_records", listOf("submission_id"), "hydration_submission", 48, "updated_at"),
        TableSyncSpec("gym_mode_sessions", "workouts", listOf("session_id"), "gym_session", 40, "created_at"),
        TableSyncSpec("gym_mode_deductions", "workouts", listOf("deduction_id"), "gym_deduction", 40, "timestamp_ms"),
        TableSyncSpec("gym_mode_activation_ledger", "workouts", listOf("entry_id", "id"), "gym_ledger", 40),
        TableSyncSpec("sleep_data_submissions", "sleep_records", listOf("submission_id"), "sleep_submission", 30, "created_at"),
        TableSyncSpec("scheduled_activities", "attendance_records", listOf("activity_id"), "scheduled_activity", 80, "date"),
        TableSyncSpec("college_attendance_sessions", "attendance_records", listOf("session_id"), "college_session", 30, "started_at_ms"),
        TableSyncSpec("college_attendance_checkpoints", "attendance_records", listOf("checkpoint_id"), "college_checkpoint", 60, "window_start_ms"),
        TableSyncSpec("daily_college_exam_plans", "attendance_records", listOf("date"), "college_exam_plan", 30, "date"),
        TableSyncSpec("daily_bath_plans", "attendance_records", listOf("date"), "bath_plan", 30, "date"),
        TableSyncSpec("exam_prebookings", "bookings", listOf("booking_id"), "exam_prebooking", 40, "updated_at"),
        TableSyncSpec("movie_bookings", "bookings", listOf("movie_booking_id"), "movie_booking", 40, "updated_at"),
        TableSyncSpec("official_event_bookings", "bookings", listOf("event_id"), "official_event", 40, "updated_at"),
        TableSyncSpec("emergency_travel_requests", "bookings", listOf("request_id", "id"), "emergency_travel", 40),
        TableSyncSpec("focus_sessions", "focus_sessions", listOf("focus_id"), "focus_session", 60, "started_at"),
        TableSyncSpec("pc_shutdown_local", "focus_sessions", listOf("event_id"), "pc_shutdown", 30, "updated_at"),
        TableSyncSpec("daily_summary_snapshots", "daily_summary_snapshots", listOf("date"), "daily_summary", 30, "date"),
        TableSyncSpec("restriction_events", "restriction_events", listOf("restriction_event_id"), "restriction_event", 80, "timestamp"),
        TableSyncSpec("notification_history", "notifications_history", listOf("notification_id", "id"), "notification", 80),
        TableSyncSpec("admin_audit_logs", "audit_events", listOf("audit_id"), "audit_log", 60, "timestamp")
    )

    fun syncExtendedCategories(
        context: Context,
        db: StrictRecordsLocalDb,
        firestore: FirebaseFirestore,
        workspaceId: String,
        deviceId: String
    ): Int {
        val app = context.applicationContext
        val pendingWrites = mutableListOf<Triple<String, String, JSONObject>>()

        val readable = db.readableDatabase
        val nowIso = db.nowIso()

        // 1. SQLite domain tables -> respective Firestore child subcollections
        for (spec in TABLE_SPECS) {
            runCatching {
                readable.rawQuery("SELECT rowid AS _sr_rowid, * FROM ${spec.sqliteTable} ORDER BY ${spec.orderByDesc} DESC LIMIT ${spec.limit}", null).use { c ->
                    val colNames = c.columnNames
                    while (c.moveToNext()) {
                        val row = cursorRowToJson(c, colNames)
                        val recordId = spec.idColumns.firstNotNullOfOrNull { k ->
                            row.optString(k, "").trim().takeIf { it.isNotBlank() }
                        } ?: "${spec.sqliteTable}_${row.optLong("_sr_rowid", 0L)}"
                        val docId = "${spec.recordKind}_$recordId"
                        var targetCollection = spec.firestoreCollection
                        if (spec.sqliteTable == "structured_logs" && row.optString("event_type").contains("ACCESSIBILITY", true)) {
                            targetCollection = "accessibility_history"
                        }
                        val payload = JSONObject().apply {
                            put("record_id", recordId)
                            put("record_kind", spec.recordKind)
                            put("source_table", spec.sqliteTable)
                            put("owner_uid", workspaceId)
                            put("source_platform", "ANDROID")
                            put("source_device_id", deviceId)
                            val keys = row.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                if (k == "_sr_rowid" || k.lowercase() in SENSITIVE_COLUMNS) continue
                                val rawVal = row.opt(k)
                                if ((k == "user_id" || k == "account_id") && (rawVal == null || rawVal.toString() in setOf("", "user_lok", "user_default"))) {
                                    put(k, workspaceId)
                                } else if (rawVal is String && rawVal.length > 4000) {
                                    put(k, rawVal.take(4000))
                                } else {
                                    put(k, rawVal)
                                }
                            }
                            if (!has("updated_at") || optString("updated_at").isBlank()) {
                                put("updated_at", optString("timestamp").ifBlank { optString("created_at").ifBlank { nowIso } })
                            }
                        }
                        pendingWrites.add(Triple(targetCollection, docId, payload))
                    }
                }
            }
        }

        // 2. Accessibility lifecycle structured logs -> accessibility_history
        runCatching {
            readable.rawQuery(
                "SELECT log_id, timestamp, event_type, message, metadata_json FROM structured_logs WHERE UPPER(event_type) LIKE '%ACCESSIBILITY%' ORDER BY timestamp DESC LIMIT 80",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val logId = c.getString(0).orEmpty().ifBlank { continue }
                    val payload = JSONObject().apply {
                        put("record_id", logId)
                        put("record_kind", "accessibility_event")
                        put("timestamp", c.getString(1).orEmpty())
                        put("updated_at", c.getString(1).orEmpty().ifBlank { nowIso })
                        put("event_type", c.getString(2).orEmpty())
                        put("message", c.getString(3).orEmpty())
                        put("metadata", runCatching { JSONObject(c.getString(4) ?: "{}") }.getOrDefault(c.getString(4).orEmpty()))
                        put("source_platform", "ANDROID")
                        put("source_device_id", deviceId)
                        put("owner_uid", workspaceId)
                    }
                    pendingWrites.add(Triple("accessibility_history", "acc_$logId", payload))
                }
            }
        }

        // 3. DietLocalStore dishes (Breakfast / Lunch / Dinner / Calories / AI recognition) -> nutrition_meals
        runCatching {
            val dietPrefs = app.getSharedPreferences(DietLocalStore.PREFS_NAME, Context.MODE_PRIVATE).all
            dietPrefs.forEach { (k, v) ->
                if (k.startsWith("dishes_") && v is String) {
                    val dateIso = k.removePrefix("dishes_")
                    val arr = runCatching { JSONArray(v) }.getOrNull() ?: return@forEach
                    for (i in 0 until arr.length()) {
                        val dish = arr.optJSONObject(i) ?: continue
                        val dishId = dish.optString("dish_id").ifBlank { "${dateIso}_$i" }
                        val payload = JSONObject(dish.toString()).apply {
                            put("record_id", dishId)
                            put("date", dateIso)
                            put("record_kind", "meal_dish")
                            put("source_platform", "ANDROID")
                            put("source_device_id", deviceId)
                            put("owner_uid", workspaceId)
                            if (!has("updated_at") || optString("updated_at").isBlank()) put("updated_at", nowIso)
                        }
                        pendingWrites.add(Triple("nutrition_meals", "dish_$dishId", payload))
                    }
                }
            }
        }

        // 4. Browser / app monitoring policy snapshot -> browser_monitoring
        runCatching {
            val monStatus = TargetAppMonitoringPolicy.monitoringStatus(app)
            val monPayload = JSONObject().apply {
                put("record_id", "android_monitoring_status")
                put("record_kind", "android_app_monitoring")
                put("monitoring_status", monStatus)
                put("accessibility_enabled", StrictAccessibilityService.isBoundAndOperational())
                put("source_platform", "ANDROID")
                put("source_device_id", deviceId)
                put("owner_uid", workspaceId)
                put("updated_at", nowIso)
            }
            pendingWrites.add(Triple("browser_monitoring", "android_monitoring_status", monPayload))
        }

        // 5. GeminiHelpChatStore conversations -> assistant_conversations
        runCatching {
            val chatHelper = GeminiHelpChatStore.getInstance(app)
            chatHelper.readableDatabase.rawQuery(
                "SELECT message_id, conversation_id, role, content, created_at_ms, provider, model FROM gemini_help_messages ORDER BY created_at_ms DESC LIMIT 40",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val msgId = c.getString(0).orEmpty().ifBlank { continue }
                    val payload = JSONObject().apply {
                        put("record_id", msgId)
                        put("conversation_id", c.getString(1).orEmpty())
                        put("role", c.getString(2).orEmpty())
                        put("content", c.getString(3).orEmpty().take(2000))
                        put("created_at_ms", c.getLong(4))
                        put("provider", c.getString(5).orEmpty())
                        put("model", c.getString(6).orEmpty())
                        put("record_kind", "assistant_message")
                        put("source_platform", "ANDROID")
                        put("source_device_id", deviceId)
                        put("owner_uid", workspaceId)
                        put("updated_at", nowIso)
                    }
                    pendingWrites.add(Triple("assistant_conversations", "msg_$msgId", payload))
                }
            }
        }

        // 6. R3 Gym Heart Inventory snapshot (workouts) & Marketplace purchase receipts (coins_rewards)
        runCatching {
            pendingWrites.addAll(buildR3PendingWrites(app, db, workspaceId, deviceId, nowIso))
        }

        // Filter out unchanged records by SHA-256 content digest
        val root = FirebaseFirestoreSyncEngine.workspaceRoot(firestore, workspaceId)
        val toCommit = mutableListOf<Triple<String, String, JSONObject>>()
        for (item in pendingWrites) {
            val (col, docId, json) = item
            val digest = sha256Short(json.toString())
            val prevDigest = db.getConfigValue("ext_sync_digest_${col}_$docId", "")
            if (prevDigest != digest) {
                toCommit.add(Triple(col, docId, json))
            }
        }

        if (toCommit.isEmpty()) return 0

        var committedCount = 0
        val chunks = toCommit.chunked(40)
        val baseVer = System.currentTimeMillis()
        for ((chunkIdx, chunk) in chunks.withIndex()) {
            val batch = firestore.batch()
            chunk.forEachIndexed { idx, (col, docId, payload) ->
                val cleanDocId = FirebaseFirestoreSyncEngine.sanitizeDocumentId(docId)
                val map = FirebaseFirestoreSyncEngine.jsonToMap(payload).apply {
                    put("entity_table", col)
                    put("entity_key", cleanDocId)
                    put("user_id", workspaceId)
                    put("source_device_id", deviceId)
                    put("is_deleted", false)
                    put("server_version_ms", baseVer + (chunkIdx * 40) + idx)
                    put("server_updated_at", FieldValue.serverTimestamp())
                }
                batch.set(root.collection(col).document(cleanDocId), map, SetOptions.merge())
            }
            val ok = runCatching {
                Tasks.await(batch.commit(), 25, TimeUnit.SECONDS)
                true
            }.onFailure { err ->
                Log.w(TAG, "Batch sync error: ${err.message}")
            }.getOrDefault(false)
            if (ok) {
                chunk.forEach { (col, docId, payload) ->
                    db.setConfigValue("ext_sync_digest_${col}_$docId", sha256Short(payload.toString()), syncToCloud = false)
                }
                committedCount += chunk.size
            }
        }
        return committedCount
    }

    private fun cursorRowToJson(c: Cursor, cols: Array<String>): JSONObject {
        val out = JSONObject()
        for (i in cols.indices) {
            val name = cols[i]
            when (c.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> {}
                Cursor.FIELD_TYPE_INTEGER -> out.put(name, c.getLong(i))
                Cursor.FIELD_TYPE_FLOAT -> out.put(name, c.getDouble(i))
                Cursor.FIELD_TYPE_STRING -> out.put(name, c.getString(i))
                Cursor.FIELD_TYPE_BLOB -> out.put(name, "<blob>")
            }
        }
        return out
    }

    internal fun buildR3PendingWrites(
        context: Context,
        db: StrictRecordsLocalDb,
        workspaceId: String,
        deviceId: String,
        nowIso: String = db.nowIso()
    ): List<Triple<String, String, JSONObject>> {
        val writes = mutableListOf<Triple<String, String, JSONObject>>()
        val inv = db.getGymHeartInventory()
        val invPayload = JSONObject().apply {
            put("record_id", "gym_heart_inventory_current")
            put("record_kind", "gym_heart_inventory")
            put("source_table", "gym_heart_inventory")
            put("owner_uid", workspaceId)
            put("user_id", workspaceId)
            put("source_platform", "ANDROID")
            put("source_device_id", deviceId)
            put("weekly_included_hearts", inv.weeklyIncludedHearts)
            put("used_weekly_hearts", inv.usedWeeklyHearts)
            put("remaining_weekly_hearts", inv.remainingWeeklyHearts)
            put("lifetime_purchased_hearts", inv.lifetimePurchasedHearts)
            put("lifetime_purchased_hearts_consumed", inv.lifetimePurchasedHeartsConsumed)
            put("available_purchased_hearts", inv.availablePurchasedHearts)
            put("purchased_hearts", inv.availablePurchasedHearts)
            put("total_available_hearts", inv.totalAvailableHearts)
            put("last_reset_week_key", inv.lastResetWeekKey)
            put("updated_at", nowIso)
        }
        writes.add(Triple("workouts", "gym_heart_inventory_current", invPayload))

        val receiptsByPurchaseId = LinkedHashMap<String, JSONObject>()
        CoinsMarketplaceManager.getReceiptHistory(context).forEach { r ->
            val pid = r.optString("purchase_id", "").trim()
            if (pid.isNotBlank()) receiptsByPurchaseId[pid] = r
        }
        val cachedPurchases = CoinsMarketplaceManager.getCachedOverview(context).optJSONArray("purchases")
        if (cachedPurchases != null) {
            for (i in 0 until cachedPurchases.length()) {
                val p = cachedPurchases.optJSONObject(i) ?: continue
                val pid = p.optString("purchase_id", "").trim()
                if (pid.isBlank()) continue
                val merged = JSONObject(p.toString())
                receiptsByPurchaseId[pid]?.let { rcpt ->
                    if (rcpt.optString("tx_id").isNotBlank()) merged.put("tx_id", rcpt.optString("tx_id"))
                    if (rcpt.has("balance_after")) merged.put("balance_after", rcpt.optJSONObject("balance_after"))
                    if (rcpt.has("gym_hearts_granted")) merged.put("gym_hearts_granted", rcpt.optInt("gym_hearts_granted", 0))
                    if (rcpt.has("price_coins_paid")) merged.put("price_coins_paid", rcpt.optInt("price_coins_paid", 0))
                }
                receiptsByPurchaseId[pid] = merged
            }
        }

        receiptsByPurchaseId.values.take(60).forEach { item ->
            val purchaseId = item.optString("purchase_id", "").trim()
            if (purchaseId.isBlank()) return@forEach
            val productId = item.optString("product_id", "")
            val actMode = item.optString(
                "activation_mode",
                if (productId == CoinsMarketplaceManager.PRODUCT_GYM_HEART_1) {
                    CoinsMarketplaceManager.ACTIVATION_MODE_IMMEDIATE_INVENTORY
                } else {
                    CoinsMarketplaceManager.ACTIVATION_MODE_FIRST_USE
                }
            )
            val isGymHeart = actMode.equals(CoinsMarketplaceManager.ACTIVATION_MODE_IMMEDIATE_INVENTORY, ignoreCase = true) ||
                productId == CoinsMarketplaceManager.PRODUCT_GYM_HEART_1
            val paid = kotlin.math.abs(
                item.optInt(
                    "price_coins_paid",
                    kotlin.math.abs(item.optInt("coins", item.optInt("coin_delta", 0)))
                )
            )
            val coinDelta = if (paid > 0) -paid else item.optInt("coin_delta", 0)
            val heartsGranted = item.optInt("gym_hearts_granted", if (isGymHeart) 1 else 0)
            val txId = item.optString("tx_id", "")
            val purchasedAt = item.optString("purchased_at", nowIso).ifBlank { nowIso }
            val updatedAt = item.optString("updated_at", purchasedAt).ifBlank { nowIso }

            val payload = JSONObject().apply {
                put("record_id", purchaseId)
                put("record_kind", if (isGymHeart) "gym_heart_purchase" else "marketplace_purchase")
                put("source_table", "marketplace_purchases")
                put("owner_uid", workspaceId)
                put("user_id", workspaceId)
                put("source_platform", "ANDROID")
                put("source_device_id", deviceId)
                put("purchase_id", purchaseId)
                put("tx_id", txId)
                put("product_id", productId)
                put("product_name", item.optString("product_name", if (isGymHeart) "Gym Mode Heart (+1)" else "Marketplace Pass"))
                put("price_coins_paid", paid)
                put("coins", coinDelta)
                put("coin_delta", coinDelta)
                put("gym_hearts_granted", heartsGranted)
                put("status", item.optString("status", "PURCHASED"))
                put("activation_mode", actMode)
                put("idempotency_key", item.optString("idempotency_key", ""))
                put("purchased_at", purchasedAt)
                put("updated_at", updatedAt)
                item.optJSONObject("balance_after")?.let { put("balance_after", it) }
            }
            writes.add(Triple("coins_rewards", "mkt_pur_$purchaseId", payload))
        }
        return writes
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }
}
