@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Unified scheduled collection & lock-screen notification manager for Accessibility,
 * Fitness (Health Connect / Mi Fitness), Sleep, and Sweatcoin collection tasks.
 *
 * Uses standard Android notifications with VISIBILITY_PRIVATE on sensitive health channels
 * (never misusing full-screen intents for routine collection tasks).
 */
object StrictCollectionManager {
    private const val TAG = "StrictCollectionMgr"
    private const val PREFS_NAME = "strict_collection_manager_v1"
    private const val KEY_TASKS_JSON = "tasks_json"
    private const val KEY_PAUSED_CATEGORIES = "paused_categories"
    private const val KEY_LAST_CHECKLIST_DATE = "last_checklist_date"
    private const val KEY_CHECKLIST_JSON = "checklist_json"

    const val CHANNEL_ACCESSIBILITY = "sr_collection_accessibility"
    const val CHANNEL_FITNESS = "sr_collection_fitness"
    const val CHANNEL_SWEATCOIN = "sr_collection_sweatcoin"
    const val CHANNEL_HEALTH_SYNC = "sr_collection_health"

    const val EXTRA_TASK_ID = "sr_collection_task_id"
    const val EXTRA_COLLECTION_TYPE = "sr_collection_type"
    const val EXTRA_ACTION_MODE = "sr_collection_action_mode"

    enum class CollectionType(
        val displayTitle: String,
        val channelId: String,
        val notificationId: Int,
        val isSensitiveHealth: Boolean
    ) {
        ACCESSIBILITY_CHECK(
            "Accessibility",
            CHANNEL_ACCESSIBILITY,
            96101,
            false
        ),
        FITNESS_DATA_COLLECTION(
            "Fitness",
            CHANNEL_FITNESS,
            96102,
            true
        ),
        SWEATCOIN_COLLECTION(
            "Sweatcoin",
            CHANNEL_SWEATCOIN,
            96103,
            true
        ),
        SLEEP_DATA_COLLECTION(
            "Sleep Collection",
            CHANNEL_HEALTH_SYNC,
            96104,
            true
        ),
        DAILY_HEALTH_SYNC(
            "Health Collection",
            CHANNEL_HEALTH_SYNC,
            96105,
            true
        )
    }

    enum class CollectionState {
        SCHEDULED,
        DUE,
        NOTIFICATION_SENT,
        USER_ACTION_REQUIRED,
        COLLECTING,
        VALIDATING,
        SYNC_PENDING,
        SYNCED,
        COMPLETED,
        FAILED,
        SKIPPED,
        EXPIRED
    }

    enum class AccessibilityHealthState(val label: String) {
        CONNECTED("Service connected"),
        ENABLED_BUT_DISCONNECTED("Enabled but disconnected"),
        DISABLED("Service disabled"),
        HEARTBEAT_STALE("Monitoring heartbeat stale"),
        UNKNOWN("Status unknown")
    }

    data class CollectionTaskRecord(
        val taskId: String,
        val category: CollectionType,
        val scheduledTimeMs: Long,
        val deadlineMs: Long = 0L,
        val triggerReason: String = "Scheduled check",
        val state: CollectionState = CollectionState.SCHEDULED,
        val lastSuccessfulCollectionMs: Long = 0L,
        val retryCount: Int = 0,
        val evidenceReferences: List<String> = emptyList(),
        val syncStatus: String = "PENDING",
        val detailMessage: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("task_id", taskId)
            put("category", category.name)
            put("scheduled_time_ms", scheduledTimeMs)
            put("deadline_ms", deadlineMs)
            put("trigger_reason", triggerReason)
            put("state", state.name)
            put("last_successful_collection_ms", lastSuccessfulCollectionMs)
            put("retry_count", retryCount)
            put("evidence_references", JSONArray(evidenceReferences))
            put("sync_status", syncStatus)
            put("detail_message", detailMessage)
        }

        companion object {
            fun fromJson(obj: JSONObject): CollectionTaskRecord? {
                val id = obj.optString("task_id").trim()
                if (id.isBlank()) return null
                val cat = runCatching { CollectionType.valueOf(obj.optString("category")) }.getOrNull() ?: return null
                val st = runCatching { CollectionState.valueOf(obj.optString("state")) }.getOrDefault(CollectionState.SCHEDULED)
                val refs = mutableListOf<String>()
                val arr = obj.optJSONArray("evidence_references")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i)
                        if (s.isNotBlank()) refs.add(s)
                    }
                }
                return CollectionTaskRecord(
                    taskId = id,
                    category = cat,
                    scheduledTimeMs = obj.optLong("scheduled_time_ms", 0L),
                    deadlineMs = obj.optLong("deadline_ms", 0L),
                    triggerReason = obj.optString("trigger_reason", "Scheduled check"),
                    state = st,
                    lastSuccessfulCollectionMs = obj.optLong("last_successful_collection_ms", 0L),
                    retryCount = obj.optInt("retry_count", 0),
                    evidenceReferences = refs,
                    syncStatus = obj.optString("sync_status", "PENDING"),
                    detailMessage = obj.optString("detail_message", "")
                )
            }
        }
    }

    data class DailyCollectionChecklist(
        val dateIso: String,
        val accessibilityStatus: String = "PENDING",
        val sleepStatus: String = "PENDING",
        val stepsStatus: String = "PENDING",
        val heartRateStatus: String = "PENDING",
        val exerciseStatus: String = "PENDING",
        val caloriesStatus: String = "PENDING",
        val sweatcoinStatus: String = "PENDING",
        val updatedAtMs: Long = 0L
    ) {
        val isAllComplete: Boolean
            get() = accessibilityStatus == "VERIFIED" &&
                sleepStatus == "COLLECTED" &&
                stepsStatus == "COLLECTED" &&
                heartRateStatus == "COLLECTED" &&
                sweatcoinStatus == "COLLECTED"

        fun toJson(): JSONObject = JSONObject().apply {
            put("date_iso", dateIso)
            put("accessibility", accessibilityStatus)
            put("sleep", sleepStatus)
            put("steps", stepsStatus)
            put("heart_rate", heartRateStatus)
            put("exercise", exerciseStatus)
            put("calories", caloriesStatus)
            put("sweatcoin", sweatcoinStatus)
            put("updated_at_ms", updatedAtMs)
        }

        companion object {
            fun fromJson(obj: JSONObject, fallbackDate: String): DailyCollectionChecklist = DailyCollectionChecklist(
                dateIso = obj.optString("date_iso", fallbackDate).ifBlank { fallbackDate },
                accessibilityStatus = obj.optString("accessibility", "PENDING"),
                sleepStatus = obj.optString("sleep", "PENDING"),
                stepsStatus = obj.optString("steps", "PENDING"),
                heartRateStatus = obj.optString("heart_rate", "PENDING"),
                exerciseStatus = obj.optString("exercise", "PENDING"),
                caloriesStatus = obj.optString("calories", "PENDING"),
                sweatcoinStatus = obj.optString("sweatcoin", "PENDING"),
                updatedAtMs = obj.optLong("updated_at_ms", 0L)
            )
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun todayIsoIst(nowMs: Long = System.currentTimeMillis()): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        return sdf.format(Date(nowMs))
    }

    fun taskIdFor(type: CollectionType, dateIso: String = todayIsoIst()): String =
        "${type.name.lowercase(Locale.US)}_$dateIso"

    fun ensureNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val specs = listOf(
            Triple(CHANNEL_ACCESSIBILITY, "StrictRecords — Accessibility", NotificationManager.IMPORTANCE_HIGH),
            Triple(CHANNEL_FITNESS, "StrictRecords — Fitness", NotificationManager.IMPORTANCE_DEFAULT),
            Triple(CHANNEL_SWEATCOIN, "StrictRecords — Sweatcoin", NotificationManager.IMPORTANCE_DEFAULT),
            Triple(CHANNEL_HEALTH_SYNC, "StrictRecords — Health Collection", NotificationManager.IMPORTANCE_DEFAULT)
        )
        specs.forEach { (id, name, importance) ->
            val channel = NotificationChannel(id, name, importance).apply {
                description = "Scheduled lock-screen collection and verification reminders for $name."
                lockscreenVisibility = if (id == CHANNEL_ACCESSIBILITY) {
                    NotificationCompat.VISIBILITY_PUBLIC
                } else {
                    NotificationCompat.VISIBILITY_PRIVATE
                }
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun setCategoryPaused(context: Context, type: CollectionType, paused: Boolean) {
        val set = prefs(context).getStringSet(KEY_PAUSED_CATEGORIES, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (paused) set.add(type.name) else set.remove(type.name)
        prefs(context).edit().putStringSet(KEY_PAUSED_CATEGORIES, set).apply()
    }

    fun isCategoryPaused(context: Context, type: CollectionType): Boolean =
        prefs(context).getStringSet(KEY_PAUSED_CATEGORIES, emptySet())?.contains(type.name) == true

    fun getAllTasks(context: Context): List<CollectionTaskRecord> {
        val raw = prefs(context).getString(KEY_TASKS_JSON, "[]").orEmpty()
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val out = mutableListOf<CollectionTaskRecord>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { CollectionTaskRecord.fromJson(it) }?.let(out::add)
        }
        return out
    }

    fun getTask(context: Context, taskId: String): CollectionTaskRecord? =
        getAllTasks(context).firstOrNull { it.taskId == taskId }

    fun saveTask(context: Context, record: CollectionTaskRecord) {
        val list = getAllTasks(context).filterNot { it.taskId == record.taskId }.toMutableList()
        list.add(record)
        val arr = JSONArray()
        list.takeLast(60).forEach { arr.put(it.toJson()) }
        prefs(context).edit().putString(KEY_TASKS_JSON, arr.toString()).apply()
    }

    fun getDailyChecklist(context: Context, dateIso: String = todayIsoIst()): DailyCollectionChecklist {
        val savedDate = prefs(context).getString(KEY_LAST_CHECKLIST_DATE, "").orEmpty()
        if (savedDate != dateIso) {
            return DailyCollectionChecklist(dateIso = dateIso)
        }
        val raw = prefs(context).getString(KEY_CHECKLIST_JSON, "{}").orEmpty()
        val obj = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
        return DailyCollectionChecklist.fromJson(obj, dateIso)
    }

    fun updateChecklist(
        context: Context,
        dateIso: String = todayIsoIst(),
        transform: (DailyCollectionChecklist) -> DailyCollectionChecklist
    ): DailyCollectionChecklist {
        val updated = transform(getDailyChecklist(context, dateIso)).copy(
            dateIso = dateIso,
            updatedAtMs = System.currentTimeMillis()
        )
        prefs(context).edit()
            .putString(KEY_LAST_CHECKLIST_DATE, dateIso)
            .putString(KEY_CHECKLIST_JSON, updated.toJson().toString())
            .apply()
        return updated
    }

    fun evaluateAccessibilityHealth(context: Context): AccessibilityHealthState {
        return runCatching {
            when (AccessibilityPermissionReminderManager.getCurrentDecision(context).state) {
                AccessibilityServiceOperationalState.ENABLED -> AccessibilityHealthState.CONNECTED
                AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL ->
                    AccessibilityHealthState.ENABLED_BUT_DISCONNECTED
                AccessibilityServiceOperationalState.DISABLED -> AccessibilityHealthState.DISABLED
                AccessibilityServiceOperationalState.UNKNOWN -> AccessibilityHealthState.UNKNOWN
            }
        }.getOrDefault(AccessibilityHealthState.UNKNOWN)
    }

    /**
     * Runs an idempotent scheduled collection check.
     * - Automatically completes if permitted & already verified (never interrupts user unnecessarily).
     * - Posts a single lock-screen notification if user action is required (no duplicates).
     */
    fun triggerCollectionCheck(
        context: Context,
        type: CollectionType,
        triggerReason: String = "Scheduled window",
        nowMs: Long = System.currentTimeMillis()
    ): CollectionTaskRecord {
        val app = context.applicationContext
        ensureNotificationChannels(app)
        val dateIso = todayIsoIst(nowMs)
        val taskId = taskIdFor(type, dateIso)
        val existing = getTask(app, taskId)

        if (isCategoryPaused(app, type)) {
            val skipped = (existing ?: CollectionTaskRecord(taskId, type, nowMs, triggerReason = triggerReason))
                .copy(state = CollectionState.SKIPPED, detailMessage = "Category paused by user")
            saveTask(app, skipped)
            return skipped
        }

        if (existing != null && existing.state in setOf(CollectionState.COMPLETED, CollectionState.SKIPPED)) {
            return existing
        }

        // 1. Accessibility automatic verification
        if (type == CollectionType.ACCESSIBILITY_CHECK) {
            val health = evaluateAccessibilityHealth(app)
            if (health == AccessibilityHealthState.CONNECTED) {
                val done = CollectionTaskRecord(
                    taskId = taskId,
                    category = type,
                    scheduledTimeMs = existing?.scheduledTimeMs ?: nowMs,
                    triggerReason = triggerReason,
                    state = CollectionState.COMPLETED,
                    lastSuccessfulCollectionMs = nowMs,
                    syncStatus = "SYNCED",
                    detailMessage = "Accessibility service verified connected"
                )
                saveTask(app, done)
                updateChecklist(app, dateIso) { it.copy(accessibilityStatus = "VERIFIED") }
                cancelNotification(app, type)
                return done
            }
            // Needs user action — avoid duplicate notification if already posted
            val actionTask = CollectionTaskRecord(
                taskId = taskId,
                category = type,
                scheduledTimeMs = existing?.scheduledTimeMs ?: nowMs,
                triggerReason = triggerReason,
                state = CollectionState.NOTIFICATION_SENT,
                retryCount = existing?.retryCount ?: 0,
                syncStatus = "PENDING",
                detailMessage = health.label
            )
            if (existing?.state != CollectionState.NOTIFICATION_SENT) {
                postLockScreenNotification(
                    context = app,
                    task = actionTask,
                    contentText = "StrictRecords Accessibility Service is ${health.label.lowercase(Locale.US)}. Tap to re-enable in Android Settings.",
                    primaryActionLabel = "Re-enable Service"
                )
            }
            saveTask(app, actionTask)
            updateChecklist(app, dateIso) { it.copy(accessibilityStatus = "ACTION REQUIRED") }
            return actionTask
        }

        // 2. Fitness / Sleep / Sweatcoin — check if already collected today
        val checklist = getDailyChecklist(app, dateIso)
        val alreadyCollected = when (type) {
            CollectionType.SLEEP_DATA_COLLECTION -> checklist.sleepStatus == "COLLECTED"
            CollectionType.SWEATCOIN_COLLECTION -> checklist.sweatcoinStatus == "COLLECTED"
            CollectionType.FITNESS_DATA_COLLECTION ->
                checklist.stepsStatus == "COLLECTED" && checklist.heartRateStatus == "COLLECTED"
            CollectionType.DAILY_HEALTH_SYNC -> checklist.isAllComplete
            else -> false
        }
        if (alreadyCollected) {
            val done = (existing ?: CollectionTaskRecord(taskId, type, nowMs, triggerReason = triggerReason))
                .copy(state = CollectionState.COMPLETED, lastSuccessfulCollectionMs = nowMs, syncStatus = "SYNCED")
            saveTask(app, done)
            cancelNotification(app, type)
            return done
        }

        val actionTask = CollectionTaskRecord(
            taskId = taskId,
            category = type,
            scheduledTimeMs = existing?.scheduledTimeMs ?: nowMs,
            triggerReason = triggerReason,
            state = CollectionState.NOTIFICATION_SENT,
            retryCount = existing?.retryCount ?: 0,
            syncStatus = "PENDING",
            detailMessage = "Waiting for user-authorized collection"
        )
        if (existing?.state != CollectionState.NOTIFICATION_SENT) {
            val (content, primaryLabel) = when (type) {
                CollectionType.FITNESS_DATA_COLLECTION ->
                    "Your scheduled fitness sync is due. Collect steps, heart rate, and workouts from Health Connect or Mi Fitness." to "Collect Now"
                CollectionType.SLEEP_DATA_COLLECTION ->
                    "Morning sleep data collection is due. Sync your validated sleep record." to "Collect Now"
                CollectionType.SWEATCOIN_COLLECTION ->
                    "Daily Sweatcoin activity collection is due. Open Sweatcoin or capture your daily activity evidence." to "Open Sweatcoin"
                else ->
                    "Scheduled StrictRecords health collection is due." to "Collect Now"
            }
            postLockScreenNotification(app, actionTask, content, primaryLabel)
        }
        saveTask(app, actionTask)
        return actionTask
    }

    fun postLockScreenNotification(
        context: Context,
        task: CollectionTaskRecord,
        contentText: String,
        primaryActionLabel: String
    ) {
        ensureNotificationChannels(context)
        val openIntent = Intent(context, CollectionPromptActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_TASK_ID, task.taskId)
            putExtra(EXTRA_COLLECTION_TYPE, task.category.name)
            putExtra(EXTRA_ACTION_MODE, "PRIMARY")
        }
        val contentPi = PendingIntent.getActivity(
            context,
            task.category.notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = Intent(context, CollectionReminderReceiver::class.java).apply {
            action = CollectionReminderReceiver.ACTION_REMIND_LATER
            putExtra(EXTRA_TASK_ID, task.taskId)
            putExtra(EXTRA_COLLECTION_TYPE, task.category.name)
        }
        val snoozePi = PendingIntent.getBroadcast(
            context,
            task.category.notificationId + 50,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val visibility = if (task.category.isSensitiveHealth) {
            NotificationCompat.VISIBILITY_PRIVATE
        } else {
            NotificationCompat.VISIBILITY_PUBLIC
        }

        val publicFallback = if (task.category.isSensitiveHealth) {
            NotificationCompat.Builder(context, task.category.channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("StrictRecords · ${task.category.displayTitle}")
                .setContentText("Unlock device to view and complete your scheduled collection.")
                .build()
        } else {
            null
        }

        val builder = NotificationCompat.Builder(context, task.category.channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("StrictRecords · ${task.category.displayTitle}")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setPriority(
                if (task.category == CollectionType.ACCESSIBILITY_CHECK) {
                    NotificationCompat.PRIORITY_HIGH
                } else {
                    NotificationCompat.PRIORITY_DEFAULT
                }
            )
            .setVisibility(visibility)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPi)
            .addAction(0, primaryActionLabel, contentPi)
            .addAction(0, "Remind Me Later", snoozePi)

        if (publicFallback != null) {
            builder.setPublicVersion(publicFallback)
        }

        runCatching {
            NotificationManagerCompat.from(context).notify(task.category.notificationId, builder.build())
        }.onFailure { err ->
            Log.w(TAG, "Unable to post collection notification: ${err.message}")
        }
    }

    fun cancelNotification(context: Context, type: CollectionType) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(type.notificationId)
        }
    }

    fun scheduleRemindMeLater(
        context: Context,
        type: CollectionType,
        delayMinutes: Long = 15L
    ) {
        val app = context.applicationContext
        cancelNotification(app, type)
        val taskId = taskIdFor(type)
        val existing = getTask(app, taskId)
        if (existing != null) {
            saveTask(
                app,
                existing.copy(
                    state = CollectionState.SCHEDULED,
                    retryCount = existing.retryCount + 1,
                    detailMessage = "Snoozed for $delayMinutes minutes"
                )
            )
        }
        val input = Data.Builder()
            .putString(EXTRA_COLLECTION_TYPE, type.name)
            .putString("trigger_reason", "Remind Me Later snooze")
            .build()
        val req = OneTimeWorkRequestBuilder<CollectionSyncWorker>()
            .setInitialDelay(delayMinutes.coerceAtLeast(1L), TimeUnit.MINUTES)
            .setInputData(input)
            .build()
        runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork(
                "sr_collection_snooze_${type.name}",
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }

    class CollectionSyncWorker(
        appContext: Context,
        params: WorkerParameters
    ) : Worker(appContext, params) {
        override fun doWork(): Result {
            val typeName = inputData.getString(EXTRA_COLLECTION_TYPE) ?: return Result.success()
            val type = runCatching { CollectionType.valueOf(typeName) }.getOrNull() ?: return Result.success()
            val reason = inputData.getString("trigger_reason") ?: "Scheduled background work"
            triggerCollectionCheck(applicationContext, type, triggerReason = reason)
            return Result.success()
        }
    }
}
