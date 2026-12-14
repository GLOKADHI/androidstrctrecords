@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Dedicated persistent evidence processing and AI validation coordinator.
 * Coordinates durable local file persistence, SQLite queue tracking,
 * and Jetpack WorkManager background job orchestration.
 */
object EvidenceProcessingManager {

    private const val TAG = "EvidenceProcManager"
    const val TABLE_NAME = "persistent_upload_queue"

    object States {
        const val SAVED_LOCALLY = "CREATED"
        const val QUEUED_FOR_UPLOAD = "QUEUED"
        const val UPLOADING = "UPLOADING"
        const val UPLOAD_FAILED_RETRYING = "UPLOAD_RETRY_PENDING"
        const val UPLOADED_TO_BACKEND = "UPLOADED"
        const val PENDING_VALIDATION = "AI_VALIDATION_PENDING"
        const val AI_VALIDATION_IN_PROGRESS = "AI_VALIDATING"
        const val VALIDATION_COMPLETED = "APPROVED"
        const val NEEDS_REVIEW = "MANUAL_REVIEW"
        const val VALIDATION_FAILED_RETRYING = "AI_VALIDATION_PENDING"
        const val POINTS_TRANSACTION_PENDING = "POINTS_TRANSACTION_PENDING"
        const val POINTS_CREDITED = "POINTS_CREDITED"
        const val REJECTED = "REJECTED"
    }

    object Stages {
        const val STAGE_1_PERSIST_EVIDENCE = "PERSIST_EVIDENCE"
        const val STAGE_2_UPLOAD_EVIDENCE = "UPLOAD_EVIDENCE"
        const val STAGE_3_VERIFY_BACKEND_RECEIPT = "VERIFY_BACKEND_RECEIPT"
        const val STAGE_4_START_AI_VALIDATION = "START_AI_VALIDATION"
        const val STAGE_5_POLL_OR_RECEIVE_VALIDATION_RESULT = "POLL_OR_RECEIVE_VALIDATION_RESULT"
        const val STAGE_6_UPDATE_LOCAL_DATABASE = "UPDATE_LOCAL_DATABASE"
        const val STAGE_7_SYNC_FINAL_STATUS = "SYNC_FINAL_STATUS"
    }

    data class EvidenceRecord(
        val submissionId: String,
        val sessionId: String,
        val activityId: String,
        val taskType: String,
        val date: String,
        val category: String,
        val description: String,
        val evidenceFileReference: String,
        val fileName: String,
        val fileSize: Long,
        val mimeType: String,
        val sha256Checksum: String,
        val createdAt: String,
        val uploadOffset: Long,
        val retryCount: Int,
        val lastUploadError: String,
        val state: String,
        val serverAcknowledgement: String,
        val aiValidationStatus: String,
        val pointsTransactionStatus: String,
        val pointsAwarded: Int = 0,
        val aiProvider: String = "",
        val aiScore: Int? = null,
        val aiReason: String = "",
        val currentStage: String = Stages.STAGE_1_PERSIST_EVIDENCE,
        val stageMessage: String = "",
        val batchId: String = "",
        val evidenceId: String = "",
        val imageIndex: Int = 1,
        val totalImages: Int = 1,
        val lastProgressAtMs: Long = 0L,
        val analysisStage: String = AnalysisStage.UPLOADING_IMAGES.name
    ) {
        fun isTerminal(): Boolean = state in setOf(
            States.VALIDATION_COMPLETED,
            States.POINTS_CREDITED,
            States.REJECTED,
            "APPROVED",
            "COMPLETED"
        )

        fun isUploaded(): Boolean = state in setOf(
            States.UPLOADED_TO_BACKEND,
            States.PENDING_VALIDATION,
            States.AI_VALIDATION_IN_PROGRESS,
            States.VALIDATION_COMPLETED,
            States.POINTS_TRANSACTION_PENDING,
            States.POINTS_CREDITED,
            States.NEEDS_REVIEW,
            States.REJECTED,
            "UPLOADED",
            "APPROVED",
            "COMPLETED"
        )
    }

    data class SummaryCounts(
        val totalSubmitted: Int,
        val uploaded: Int,
        val aiValidated: Int,
        val pendingValidation: Int
    )

    data class ProgressEvent(
        val submissionId: String,
        val stage: String,
        val state: String,
        val bytesUploaded: Long,
        val totalBytes: Long,
        val message: String
    )

    private val asyncExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "EvidenceProc-Async").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(EvidenceRecord) -> Unit>()
    private val progressListeners = CopyOnWriteArrayList<(ProgressEvent) -> Unit>()

    fun addListener(listener: (EvidenceRecord) -> Unit) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: (EvidenceRecord) -> Unit) {
        listeners.remove(listener)
    }

    fun addProgressListener(listener: (ProgressEvent) -> Unit) {
        if (!progressListeners.contains(listener)) progressListeners.add(listener)
    }

    fun removeProgressListener(listener: (ProgressEvent) -> Unit) {
        progressListeners.remove(listener)
    }

    private fun notifyRecordUpdated(record: EvidenceRecord) {
        mainHandler.post {
            for (l in listeners) {
                runCatching { l(record) }
            }
        }
    }

    fun notifyProgress(submissionId: String, stage: String, state: String, bytesUploaded: Long, totalBytes: Long, message: String) {
        val evt = ProgressEvent(submissionId, stage, state, bytesUploaded, totalBytes, message)
        mainHandler.post {
            for (l in progressListeners) {
                runCatching { l(evt) }
            }
        }
    }

    private val tableInitLock = Any()

    fun ensureTable(db: StrictRecordsLocalDb) = synchronized(tableInitLock) {
        db.writableDatabase.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_NAME (
                submission_id TEXT PRIMARY KEY,
                session_id TEXT NOT NULL DEFAULT '',
                activity_id TEXT NOT NULL DEFAULT '',
                task_type TEXT NOT NULL DEFAULT 'HOURLY',
                date TEXT NOT NULL DEFAULT '',
                category TEXT NOT NULL DEFAULT 'STUDY',
                description TEXT NOT NULL DEFAULT '',
                evidence_file_reference TEXT NOT NULL,
                file_name TEXT NOT NULL DEFAULT 'evidence.jpg',
                file_size INTEGER NOT NULL DEFAULT 0,
                mime_type TEXT NOT NULL DEFAULT 'image/jpeg',
                sha256_checksum TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL,
                upload_offset INTEGER NOT NULL DEFAULT 0,
                retry_count INTEGER NOT NULL DEFAULT 0,
                last_upload_error TEXT NOT NULL DEFAULT '',
                state TEXT NOT NULL DEFAULT 'SAVED_LOCALLY',
                server_acknowledgement TEXT NOT NULL DEFAULT '',
                ai_validation_status TEXT NOT NULL DEFAULT 'PENDING',
                points_transaction_status TEXT NOT NULL DEFAULT 'PENDING',
                points_awarded INTEGER NOT NULL DEFAULT 0,
                ai_provider TEXT NOT NULL DEFAULT '',
                ai_score INTEGER,
                ai_reason TEXT NOT NULL DEFAULT '',
                current_stage TEXT NOT NULL DEFAULT 'PERSIST_EVIDENCE',
                stage_message TEXT NOT NULL DEFAULT '',
                batch_id TEXT NOT NULL DEFAULT '',
                evidence_id TEXT NOT NULL DEFAULT '',
                image_index INTEGER NOT NULL DEFAULT 1,
                total_images INTEGER NOT NULL DEFAULT 1,
                last_progress_at_ms INTEGER NOT NULL DEFAULT 0,
                analysis_stage TEXT NOT NULL DEFAULT 'UPLOADING_IMAGES',
                updated_at TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        // Add only missing columns; progress updates must not repeatedly throw five ALTER errors.
        val existing = mutableSetOf<String>()
        db.readableDatabase.rawQuery("PRAGMA table_info($TABLE_NAME)", null).use { cursor ->
            while (cursor.moveToNext()) existing.add(cursor.getString(1))
        }
        val additions = mapOf(
            "ai_provider" to "TEXT NOT NULL DEFAULT ''",
            "ai_score" to "INTEGER",
            "ai_reason" to "TEXT NOT NULL DEFAULT ''",
            "current_stage" to "TEXT NOT NULL DEFAULT 'PERSIST_EVIDENCE'",
            "stage_message" to "TEXT NOT NULL DEFAULT ''",
            "batch_id" to "TEXT NOT NULL DEFAULT ''",
            "evidence_id" to "TEXT NOT NULL DEFAULT ''",
            "image_index" to "INTEGER NOT NULL DEFAULT 1",
            "total_images" to "INTEGER NOT NULL DEFAULT 1",
            "last_progress_at_ms" to "INTEGER NOT NULL DEFAULT 0",
            "analysis_stage" to "TEXT NOT NULL DEFAULT 'UPLOADING_IMAGES'"
        )
        for ((column, definition) in additions) if (column !in existing) {
            db.writableDatabase.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN $column $definition")
        }

    }

    /**
     * Immediately persists evidence locally in app-private durable storage,
     * writes metadata to SQLite, and enqueues unique background work with WorkManager.
     */
    fun enqueueEvidence(
        context: Context,
        submissionId: String,
        activityId: String,
        taskType: String,
        date: String,
        category: String,
        description: String,
        fileBytes: ByteArray,
        fileName: String,
        existingFilePath: String? = null
    ): EvidenceRecord {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        ensureTable(db)
        PersistentUploadQueueManager.enqueueSubmission(app, submissionId = submissionId, activityId = activityId, taskType = taskType,
            date = date, category = category, description = description, fileBytes = fileBytes, fileName = fileName, existingFilePath = existingFilePath)
        return requireNotNull(getEvidenceRecord(app, submissionId))
    }

    internal fun onQueueUpdated(context: Context, submissionId: String) {
        getEvidenceRecord(context, submissionId)?.let { notifyRecordUpdated(it) }
    }

    internal fun enqueueWorkManagerJob(context: Context, submissionId: String) {
        try {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<EvidenceUploadWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(EvidenceUploadWorker.KEY_SUBMISSION_ID to submissionId))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .addTag("evidence_upload")
                .addTag("submission_$submissionId")
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "evidence_validation_$submissionId",
                ExistingWorkPolicy.KEEP,
                workRequest
            )
            Log.i(TAG, "Enqueued unique WorkManager task: evidence_validation_$submissionId")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enqueue WorkManager task: ${e.message}", e)
        }
    }

    /**
     * Resumes any pending uncompleted uploads and reconciles validation states with backend.
     * Called on Application launch, Activity onCreate, and onResume.
     */
    fun reconcilePending(context: Context) {
        val app = context.applicationContext
        asyncExecutor.execute {
            val db = StrictRecordsLocalDb.getInstance(app)
            ensureTable(db)
            for (record in PersistentUploadQueueManager.getPendingRecords(app)) {
                enqueueWorkManagerJob(app, record.submissionId)
            }
            PersistentUploadQueueManager.triggerQueueProcessingAsync(app)
        }
    }

    /**
     * Dashboard Summary Counts:
     * - totalSubmitted: all submissions
     * - uploaded: uploaded to backend and beyond
     * - aiValidated: final AI result received
     * - pendingValidation: still waiting for upload or AI review
     */
    fun getSummaryCounts(context: Context): SummaryCounts {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        ensureTable(db)

        var totalSubmitted = 0
        var uploaded = 0
        var aiValidated = 0
        var pendingValidation = 0

        try {
            db.readableDatabase.rawQuery("SELECT state FROM $TABLE_NAME", null).use { cursor ->
                while (cursor.moveToNext()) {
                    totalSubmitted++
                    val st = cursor.getString(0) ?: ""
                    when (st) {
                        States.UPLOADED_TO_BACKEND, States.PENDING_VALIDATION,
                        States.AI_VALIDATION_IN_PROGRESS, "UPLOADED", "SERVER_PROCESSING" -> {
                            uploaded++
                            pendingValidation++
                        }
                        States.SAVED_LOCALLY, States.QUEUED_FOR_UPLOAD,
                        States.UPLOADING, States.UPLOAD_FAILED_RETRYING -> {
                            pendingValidation++
                        }
                        States.VALIDATION_COMPLETED, States.POINTS_TRANSACTION_PENDING,
                        States.POINTS_CREDITED, States.REJECTED, States.NEEDS_REVIEW,
                        "APPROVED", "COMPLETED" -> {
                            uploaded++
                            aiValidated++
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error getting summary counts: ${e.message}")
        }

        return SummaryCounts(
            totalSubmitted = totalSubmitted,
            uploaded = uploaded,
            aiValidated = aiValidated,
            pendingValidation = pendingValidation
        )
    }

    fun getEvidenceRecord(context: Context, submissionId: String): EvidenceRecord? {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        ensureTable(db)
        return try {
            db.readableDatabase.rawQuery(
                "SELECT * FROM $TABLE_NAME WHERE submission_id = ?",
                arrayOf(submissionId)
            ).use { cursor ->
                if (cursor.moveToFirst()) readCursor(cursor) else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "getEvidenceRecord error: ${e.message}")
            null
        }
    }

    fun getAllEvidenceRecords(context: Context): List<EvidenceRecord> {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        ensureTable(db)
        val list = mutableListOf<EvidenceRecord>()
        try {
            db.readableDatabase.rawQuery(
                "SELECT * FROM $TABLE_NAME ORDER BY created_at DESC LIMIT 100",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    list.add(readCursor(cursor))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "getAllEvidenceRecords error: ${e.message}")
        }
        return list
    }

    fun getBatchEvidenceRecords(context: Context, batchOrSubmissionId: String): List<EvidenceRecord> {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        ensureTable(db)
        val seed = getEvidenceRecord(context, batchOrSubmissionId)
        val resolvedBatchId = seed?.batchId?.takeIf { it.isNotBlank() } ?: batchOrSubmissionId
        val list = mutableListOf<EvidenceRecord>()
        try {
            db.readableDatabase.rawQuery(
                "SELECT * FROM $TABLE_NAME WHERE batch_id = ? OR submission_id = ? ORDER BY image_index ASC, created_at ASC",
                arrayOf(resolvedBatchId, resolvedBatchId)
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    list.add(readCursor(cursor))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "getBatchEvidenceRecords error: ${e.message}")
        }
        return list
    }

    fun hasActiveSubmissions(context: Context): Boolean {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        ensureTable(db)
        return try {
            db.readableDatabase.rawQuery(
                "SELECT 1 FROM $TABLE_NAME WHERE state NOT IN ('APPROVED', 'REJECTED', 'MANUAL_REVIEW', 'COMPLETED', 'POINTS_CREDITED') OR analysis_stage != 'COMPLETED' LIMIT 1",
                null
            ).use { it.moveToFirst() }
        } catch (e: Exception) {
            Log.w(TAG, "hasActiveSubmissions error: ${e.message}")
            false
        }
    }

    @Synchronized
    fun updateStage(
        context: Context,
        submissionId: String,
        stage: String,
        state: String? = null,
        message: String = "",
        analysisStage: String? = null
    ): EvidenceRecord? {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        val cv = ContentValues().apply {
            put("current_stage", stage)
            if (message.isNotEmpty()) put("stage_message", message)
            state?.let { put("state", it) }
            analysisStage?.let { put("analysis_stage", it) }
            put("updated_at", db.nowIso())
        }
        db.writableDatabase.update(TABLE_NAME, cv, "submission_id = ?", arrayOf(submissionId))
        val updated = getEvidenceRecord(context, submissionId)
        if (updated != null) notifyRecordUpdated(updated)
        return updated
    }

    @Synchronized
    fun updateRecord(
        context: Context,
        submissionId: String,
        state: String? = null,
        uploadOffset: Long? = null,
        retryCount: Int? = null,
        lastError: String? = null,
        serverAck: String? = null,
        aiValidationStatus: String? = null,
        pointsTxStatus: String? = null,
        pointsAwarded: Int? = null,
        aiProvider: String? = null,
        aiScore: Int? = null,
        aiReason: String? = null,
        sha256Checksum: String? = null,
        analysisStage: String? = null
    ): EvidenceRecord? {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        val cv = ContentValues().apply {
            state?.let { put("state", it) }
            uploadOffset?.let { put("upload_offset", it) }
            retryCount?.let { put("retry_count", it) }
            lastError?.let { put("last_upload_error", it) }
            serverAck?.let { put("server_acknowledgement", it) }
            aiValidationStatus?.let { put("ai_validation_status", it) }
            pointsTxStatus?.let { put("points_transaction_status", it) }
            pointsAwarded?.let { put("points_awarded", it) }
            aiProvider?.let { put("ai_provider", it) }
            aiScore?.let { put("ai_score", it) }
            aiReason?.let { put("ai_reason", it) }
            sha256Checksum?.let { put("sha256_checksum", it) }
            analysisStage?.let { put("analysis_stage", it) }
            put("updated_at", db.nowIso())
        }
        db.writableDatabase.update(TABLE_NAME, cv, "submission_id = ?", arrayOf(submissionId))
        val updated = getEvidenceRecord(context, submissionId)
        if (updated != null) notifyRecordUpdated(updated)
        return updated
    }

    private fun readCursor(cursor: Cursor): EvidenceRecord {
        fun str(col: String, def: String = ""): String {
            val idx = cursor.getColumnIndex(col)
            return if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx) ?: def else def
        }
        fun lng(col: String, def: Long = 0L): Long {
            val idx = cursor.getColumnIndex(col)
            return if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else def
        }
        fun intVal(col: String, def: Int = 0): Int {
            val idx = cursor.getColumnIndex(col)
            return if (idx >= 0 && !cursor.isNull(idx)) cursor.getInt(idx) else def
        }
        fun intNull(col: String): Int? {
            val idx = cursor.getColumnIndex(col)
            return if (idx >= 0 && !cursor.isNull(idx)) cursor.getInt(idx) else null
        }

        val subId = str("submission_id")
        return EvidenceRecord(
            submissionId = subId,
            sessionId = str("session_id"),
            activityId = str("activity_id"),
            taskType = str("task_type", "HOURLY"),
            date = str("date"),
            category = str("category", "STUDY"),
            description = str("description"),
            evidenceFileReference = str("evidence_file_reference"),
            fileName = str("file_name", "evidence.jpg"),
            fileSize = lng("file_size", 0L),
            mimeType = str("mime_type", "image/jpeg"),
            sha256Checksum = str("sha256_checksum"),
            createdAt = str("created_at"),
            uploadOffset = lng("upload_offset", 0L),
            retryCount = intVal("retry_count", 0),
            lastUploadError = str("last_upload_error"),
            state = str("state", States.SAVED_LOCALLY),
            serverAcknowledgement = str("server_acknowledgement"),
            aiValidationStatus = str("ai_validation_status", "PENDING"),
            pointsTransactionStatus = str("points_transaction_status", "PENDING"),
            pointsAwarded = intVal("points_awarded", 0),
            aiProvider = str("ai_provider"),
            aiScore = intNull("ai_score"),
            aiReason = str("ai_reason"),
            currentStage = str("current_stage", Stages.STAGE_1_PERSIST_EVIDENCE),
            stageMessage = str("stage_message"),
            batchId = str("batch_id", subId).ifBlank { subId },
            evidenceId = str("evidence_id", "ev_$subId").ifBlank { "ev_$subId" },
            imageIndex = intVal("image_index", 1).coerceAtLeast(1),
            totalImages = intVal("total_images", 1).coerceAtLeast(1),
            lastProgressAtMs = lng("last_progress_at_ms", 0L),
            analysisStage = str("analysis_stage", AnalysisStage.UPLOADING_IMAGES.name)
        )
    }

    private fun postJsonHttp(urlStr: String, body: JSONObject, timeoutMs: Int): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.doOutput = true
            OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(body.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream ?: return null
            val respStr = stream.bufferedReader().use { it.readText() }
            if (respStr.isNotBlank()) JSONObject(respStr) else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
