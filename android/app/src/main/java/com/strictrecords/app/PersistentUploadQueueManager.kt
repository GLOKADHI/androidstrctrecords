@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Part B (Sections 7–12): Durable Local Upload Queue, Resumable Chunked Upload Engine,
 * and Server-Side AI Validation Reconciliation Manager.
 *
 * Continues reliably when the APK is minimized, moved to the background, or the phone
 * screen is locked.
 */
object PersistentUploadQueueManager {
    private const val TAG = "PersistentUploadQueue"
    const val TABLE_NAME = "persistent_upload_queue"
    const val CHANNEL_ID = "strictrecords_proof_upload_channel"
    const val NOTIFICATION_ID_BASE = 95200
    const val JOB_ID_EXPEDITED_UPLOAD = 94102
    const val CHUNK_SIZE_BYTES = 256 * 1024 // 256 KB resumable chunks

    // Section 7: 13 Authoritative Upload & Validation States
    object States {
        const val CREATED = "CREATED"
        const val QUEUED = "QUEUED"
        const val UPLOADING = "UPLOADING"
        const val UPLOAD_PAUSED = "UPLOAD_PAUSED"
        const val UPLOAD_RETRY_PENDING = "UPLOAD_RETRY_PENDING"
        const val UPLOADED = "UPLOADED"
        const val SERVER_PROCESSING = "SERVER_PROCESSING"
        const val AI_VALIDATION_PENDING = "AI_VALIDATION_PENDING"
        const val AI_VALIDATING = "AI_VALIDATING"
        const val APPROVED = "APPROVED"
        const val REJECTED = "REJECTED"
        const val MANUAL_REVIEW = "MANUAL_REVIEW"
        const val COMPLETED = "COMPLETED"

        val TERMINAL_STATES = setOf(APPROVED, REJECTED, MANUAL_REVIEW, COMPLETED)
        val NEEDS_UPLOAD_STATES = setOf(CREATED, QUEUED, UPLOADING, UPLOAD_PAUSED, UPLOAD_RETRY_PENDING)
        val NEEDS_RECONCILE_STATES = setOf(UPLOADED, SERVER_PROCESSING, AI_VALIDATION_PENDING, AI_VALIDATING)
    }

    data class QueuedUploadRecord(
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
        val batchId: String = "",
        val evidenceId: String = "",
        val imageIndex: Int = 1,
        val totalImages: Int = 1,
        val lastProgressAtMs: Long = 0L,
        val analysisStage: String = AnalysisStage.UPLOADING_IMAGES.name
    ) {
        val uploadBytesPercent: Int
            get() = ImageUploadTelemetry.computeUploadPercent(uploadOffset, fileSize)

        val progressPercent: Int
            get() = when (state) {
                States.CREATED, States.QUEUED -> 10
                States.UPLOADING, States.UPLOAD_PAUSED, States.UPLOAD_RETRY_PENDING -> {
                    if (fileSize > 0L) (15 + ((uploadOffset.toDouble() / fileSize.toDouble()) * 50.0).toInt()).coerceIn(15, 65)
                    else 25
                }
                States.UPLOADED, States.SERVER_PROCESSING -> 70
                States.AI_VALIDATION_PENDING, States.AI_VALIDATING -> 85
                States.APPROVED, States.REJECTED, States.MANUAL_REVIEW, States.COMPLETED -> 100
                else -> 10
            }

        fun toJson(): JSONObject = JSONObject().apply {
            put("submission_id", submissionId)
            put("batch_id", batchId.ifBlank { submissionId })
            put("evidence_id", evidenceId.ifBlank { submissionId })
            put("image_index", imageIndex)
            put("total_images", totalImages)
            put("session_id", sessionId)
            put("activity_id", activityId)
            put("task_type", taskType)
            put("date", date)
            put("category", category)
            put("description", description)
            put("evidence_file_reference", evidenceFileReference)
            put("file_name", fileName)
            put("file_size", fileSize)
            put("mime_type", mimeType)
            put("sha256_checksum", sha256Checksum)
            put("created_at", createdAt)
            put("upload_offset", uploadOffset)
            put("upload_bytes_percent", uploadBytesPercent)
            put("retry_count", retryCount)
            put("last_upload_error", lastUploadError)
            put("last_progress_at_ms", lastProgressAtMs)
            put("state", state)
            put("analysis_stage", analysisStage)
            put("server_acknowledgement", serverAcknowledgement)
            put("ai_validation_status", aiValidationStatus)
            put("points_transaction_status", pointsTransactionStatus)
            put("points_awarded", pointsAwarded)
            put("progress_percent", progressPercent)
        }
    }

    data class BatchImageInput(
        val submissionId: String,
        val evidenceId: String,
        val fileBytes: ByteArray,
        val fileName: String,
        val existingFilePath: String? = null
    )

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "StrictRecords-DurableUploadWorker").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val processingActive = AtomicBoolean(false)
    private val listeners = CopyOnWriteArrayList<(QueuedUploadRecord) -> Unit>()

    fun addListener(listener: (QueuedUploadRecord) -> Unit) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: (QueuedUploadRecord) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners(record: QueuedUploadRecord) {
        mainHandler.post {
            for (l in listeners) {
                runCatching { l(record) }
            }
        }
    }

    @Synchronized
    fun ensureTable(db: StrictRecordsLocalDb) {
        EvidenceProcessingManager.ensureTable(db)
    }

    /**
     * Copies evidence bytes into app-private durable storage (`filesDir/durable_proofs/`)
     * and inserts a durable queue entry in SQLite before starting background upload.
     */
    @Synchronized
    fun enqueueSubmission(
        context: Context,
        db: StrictRecordsLocalDb? = null,
        submissionId: String,
        activityId: String,
        taskType: String,
        date: String,
        category: String,
        description: String,
        fileBytes: ByteArray,
        fileName: String,
        existingFilePath: String? = null,
        batchId: String = submissionId,
        evidenceId: String = "ev_$submissionId",
        imageIndex: Int = 1,
        totalImages: Int = 1
    ): QueuedUploadRecord {
        val app = context.applicationContext
        val localDb = db ?: StrictRecordsLocalDb.getInstance(app)
        EvidenceProcessingManager.ensureTable(localDb)
        getSubmissionRecord(app, submissionId)?.let { existing ->
            EvidenceProcessingManager.enqueueWorkManagerJob(app, submissionId)
            return existing
        }

        val durableDir = File(app.filesDir, "durable_proofs").apply { mkdirs() }
        val ext = fileName.substringAfterLast('.', "jpg").lowercase(Locale.US)
        val durableFile = File(durableDir, "$submissionId.$ext")

        if (!durableFile.exists() || durableFile.length() <= 0L) {
            if (fileBytes.isNotEmpty()) {
                val tmpFile = File(durableDir, "$submissionId.$ext.tmp")
                tmpFile.writeBytes(fileBytes)
                if (!tmpFile.renameTo(durableFile)) {
                    durableFile.writeBytes(fileBytes)
                    tmpFile.delete()
                }
            } else if (!existingFilePath.isNullOrBlank()) {
                val src = File(existingFilePath)
                if (src.exists() && src.length() > 0L && src.absolutePath != durableFile.absolutePath) {
                    src.copyTo(durableFile, overwrite = true)
                }
            }
        }

        val actualBytes = if (durableFile.exists()) durableFile.readBytes() else fileBytes
        val sha256 = if (actualBytes.isNotEmpty()) DisciplineScoringRules.computeSha256Hex(actualBytes) else ""
        val mimeType = when (ext) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }
        val sessionId = AndroidStrictMonitoringService.currentSessionId.ifBlank { "daily_${date}" }
        val nowIso = localDb.nowIso()
        val nowMs = System.currentTimeMillis()
        val resolvedBatchId = batchId.ifBlank { submissionId }
        val resolvedEvidenceId = evidenceId.ifBlank { "ev_$submissionId" }
        val resolvedIndex = imageIndex.coerceAtLeast(1)
        val resolvedTotal = totalImages.coerceAtLeast(resolvedIndex)

        val cv = ContentValues().apply {
            put("submission_id", submissionId)
            put("batch_id", resolvedBatchId)
            put("evidence_id", resolvedEvidenceId)
            put("image_index", resolvedIndex)
            put("total_images", resolvedTotal)
            put("session_id", sessionId)
            put("activity_id", activityId)
            put("task_type", taskType.uppercase(Locale.US))
            put("date", date)
            put("category", category.uppercase(Locale.US))
            put("description", description)
            put("evidence_file_reference", durableFile.absolutePath)
            put("file_name", fileName.ifBlank { "evidence.jpg" })
            put("file_size", actualBytes.size.toLong())
            put("mime_type", mimeType)
            put("sha256_checksum", sha256)
            put("created_at", nowIso)
            put("upload_offset", 0L)
            put("retry_count", 0)
            put("last_upload_error", "")
            put("last_progress_at_ms", nowMs)
            put("state", States.QUEUED)
            put("analysis_stage", AnalysisStage.UPLOADING_IMAGES.name)
            put("server_acknowledgement", "")
            put("ai_validation_status", "PENDING")
            put("points_transaction_status", "PENDING")
            put("points_awarded", 0)
            put("updated_at", nowIso)
        }
        localDb.writableDatabase.insertWithOnConflict(
            TABLE_NAME,
            null,
            cv,
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )

        val record = getSubmissionRecord(app, submissionId) ?: QueuedUploadRecord(
            submissionId = submissionId,
            sessionId = sessionId,
            activityId = activityId,
            taskType = taskType.uppercase(Locale.US),
            date = date,
            category = category.uppercase(Locale.US),
            description = description,
            evidenceFileReference = durableFile.absolutePath,
            fileName = fileName,
            fileSize = actualBytes.size.toLong(),
            mimeType = mimeType,
            sha256Checksum = sha256,
            createdAt = nowIso,
            uploadOffset = 0L,
            retryCount = 0,
            lastUploadError = "",
            state = States.QUEUED,
            serverAcknowledgement = "",
            aiValidationStatus = "PENDING",
            pointsTransactionStatus = "PENDING",
            pointsAwarded = 0,
            batchId = resolvedBatchId,
            evidenceId = resolvedEvidenceId,
            imageIndex = resolvedIndex,
            totalImages = resolvedTotal,
            lastProgressAtMs = nowMs,
            analysisStage = AnalysisStage.UPLOADING_IMAGES.name
        )

        notifyListeners(record)
        postUploadStatusNotification(
            app,
            submissionId,
            "Proof Queued for Upload",
            "Evidence saved locally (${ImageUploadTelemetry.formatBytes(actualBytes.size.toLong())}). Preparing background upload..."
        )
        EvidenceProcessingManager.enqueueWorkManagerJob(app, submissionId)
        scheduleExpeditedUploadJob(app)
        triggerQueueProcessingAsync(app)
        return record
    }

    /**
     * Enqueues a multi-image batch cleanly so each image gets its own durable file,
     * unique `submissionId`/`evidenceId`, and shared `batchId` for per-image byte tracking.
     */
    @Synchronized
    fun enqueueBatchSubmissions(
        context: Context,
        batchId: String,
        activityId: String,
        taskType: String,
        date: String,
        category: String,
        description: String,
        images: List<BatchImageInput>,
        db: StrictRecordsLocalDb? = null
    ): List<QueuedUploadRecord> {
        if (images.isEmpty()) return emptyList()
        val total = images.size
        return images.mapIndexed { idx, img ->
            enqueueSubmission(
                context = context,
                db = db,
                submissionId = img.submissionId,
                activityId = activityId,
                taskType = taskType,
                date = date,
                category = category,
                description = description,
                fileBytes = img.fileBytes,
                fileName = img.fileName,
                existingFilePath = img.existingFilePath,
                batchId = batchId,
                evidenceId = img.evidenceId.ifBlank { "ev_${img.submissionId}" },
                imageIndex = idx + 1,
                totalImages = total
            )
        }
    }

    fun getSubmissionRecord(context: Context, submissionId: String): QueuedUploadRecord? {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        ensureTable(db)
        return db.readableDatabase.rawQuery(
            "SELECT * FROM $TABLE_NAME WHERE submission_id = ?",
            arrayOf(submissionId)
        ).use { cursor ->
            if (cursor.moveToFirst()) readCursorRow(cursor) else null
        }
    }

    fun getBatchRecords(context: Context, batchOrSubmissionId: String): List<QueuedUploadRecord> {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        ensureTable(db)
        val seed = getSubmissionRecord(context, batchOrSubmissionId)
        val resolvedBatchId = seed?.batchId?.takeIf { it.isNotBlank() } ?: batchOrSubmissionId
        val list = mutableListOf<QueuedUploadRecord>()
        db.readableDatabase.rawQuery(
            "SELECT * FROM $TABLE_NAME WHERE batch_id = ? OR submission_id = ? ORDER BY image_index ASC, created_at ASC",
            arrayOf(resolvedBatchId, resolvedBatchId)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(readCursorRow(cursor))
            }
        }
        return list
    }

    fun getActiveBatchSnapshots(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): List<BatchUploadProgressSnapshot> {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        ensureTable(db)
        val allPending = mutableListOf<QueuedUploadRecord>()
        val cutoffMs = nowMs - 15 * 60 * 1000L
        db.readableDatabase.rawQuery(
            "SELECT * FROM $TABLE_NAME WHERE state NOT IN ('APPROVED', 'REJECTED', 'MANUAL_REVIEW', 'COMPLETED') AND NOT (state = 'AI_VALIDATION_PENDING' AND last_progress_at_ms < ?) ORDER BY created_at DESC LIMIT 60",
            arrayOf(cutoffMs.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                allPending.add(readCursorRow(cursor))
            }
        }
        if (allPending.isEmpty()) return emptyList()
        val isNet = HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)
        val evById = EvidenceProcessingManager.getAllEvidenceRecords(app).associateBy { it.submissionId }
        return allPending
            .groupBy { it.batchId.ifBlank { it.submissionId } }
            .values
            .mapNotNull { group ->
                ImageUploadTelemetry.buildBatchSnapshot(
                    records = group,
                    evidenceRecordsById = evById,
                    isNetworkAvailable = isNet,
                    nowMs = nowMs
                )
            }
    }

    fun getBatchSnapshot(
        context: Context,
        batchOrSubmissionId: String,
        nowMs: Long = System.currentTimeMillis()
    ): BatchUploadProgressSnapshot? {
        val app = context.applicationContext
        val records = getBatchRecords(app, batchOrSubmissionId)
        if (records.isEmpty()) return null
        val evById = records.mapNotNull { rec ->
            EvidenceProcessingManager.getEvidenceRecord(app, rec.submissionId)?.let { rec.submissionId to it }
        }.toMap()
        val isNet = HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)
        return ImageUploadTelemetry.buildBatchSnapshot(
            records = records,
            evidenceRecordsById = evById,
            isNetworkAvailable = isNet,
            nowMs = nowMs
        )
    }

    /**
     * Returns true ONLY when the upload has received confirmed storage/server receipt acknowledgement
     * and is eligible for AI processing or final reconciliation.
     */
    fun isUploadConfirmed(record: QueuedUploadRecord): Boolean {
        return (record.state in States.NEEDS_RECONCILE_STATES || record.state in States.TERMINAL_STATES) &&
            record.serverAcknowledgement.isNotBlank()
    }

    /**
     * Returns true when a pending record should be retried automatically in the background.
     * Missing local files and authentication errors require explicit user action / reconciliation
     * and must never spin background workers indefinitely.
     */
    fun shouldAutoRetryInBackground(record: QueuedUploadRecord): Boolean {
        if (record.state !in States.NEEDS_UPLOAD_STATES) return false
        val kind = ImageUploadTelemetry.classifyUploadError(record.lastUploadError)
        if (kind == UploadFailureKind.MISSING_LOCAL_FILE || kind == UploadFailureKind.AUTH_ERROR) {
            return false
        }
        if (record.state == States.UPLOAD_RETRY_PENDING &&
            record.retryCount >= ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED
        ) {
            return false
        }
        return true
    }

    /**
     * Retries ONLY a single failed/stalled/paused image without touching or re-uploading
     * any sibling images in the same batch that have already uploaded.
     * Never deletes or recreates the original local image; reuses the exact same evidenceId.
     */
    fun retrySingleImage(context: Context, submissionId: String): QueuedUploadRecord? {
        val app = context.applicationContext
        val existing = getSubmissionRecord(app, submissionId) ?: return null
        if (existing.state in States.NEEDS_RECONCILE_STATES || existing.state in States.TERMINAL_STATES) {
            return existing
        }
        val localFile = File(existing.evidenceFileReference)
        if (existing.evidenceFileReference.isNotBlank() && (!localFile.exists() || localFile.length() <= 0L)) {
            return updateRecordFields(
                context = app,
                submissionId = submissionId,
                state = States.UPLOAD_RETRY_PENDING,
                lastError = "FAILED: ${ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE}",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = AnalysisStage.UPLOADING_IMAGES.name
            )
        }
        val updated = updateRecordFields(
            context = app,
            submissionId = submissionId,
            state = States.QUEUED,
            lastError = "",
            lastProgressAtMs = System.currentTimeMillis(),
            analysisStage = AnalysisStage.UPLOADING_IMAGES.name
        )
        EvidenceProcessingManager.enqueueWorkManagerJob(app, submissionId)
        scheduleExpeditedUploadJob(app)
        triggerQueueProcessingAsync(app)
        return updated
    }

    /**
     * Retries only failed/stalled/offline images in a batch, preserving already-uploaded siblings.
     * Never deletes or recreates original local images; reuses the same evidenceId across retries.
     */
    fun retryFailedImagesInBatch(context: Context, batchOrSubmissionId: String): Int {
        val app = context.applicationContext
        val records = getBatchRecords(app, batchOrSubmissionId)
        var retried = 0
        for (rec in records) {
            if (rec.state in States.NEEDS_UPLOAD_STATES) {
                val localFile = File(rec.evidenceFileReference)
                if (rec.evidenceFileReference.isNotBlank() && (!localFile.exists() || localFile.length() <= 0L)) {
                    updateRecordFields(
                        context = app,
                        submissionId = rec.submissionId,
                        state = States.UPLOAD_RETRY_PENDING,
                        lastError = "FAILED: ${ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE}",
                        lastProgressAtMs = System.currentTimeMillis(),
                        analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                    )
                    continue
                }
                val updated = updateRecordFields(
                    context = app,
                    submissionId = rec.submissionId,
                    state = States.QUEUED,
                    lastError = "",
                    lastProgressAtMs = System.currentTimeMillis(),
                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                )
                if (updated != null) {
                    retried++
                    EvidenceProcessingManager.enqueueWorkManagerJob(app, rec.submissionId)
                }
            }
        }
        if (retried > 0) {
            scheduleExpeditedUploadJob(app)
            triggerQueueProcessingAsync(app)
        }
        return retried
    }

    /**
     * Checks active UPLOADING records for stalled byte progress (> stallThresholdMs)
     * and transitions them cleanly to UPLOAD_RETRY_PENDING with `STALLED_RETRYING` marker.
     */
    fun checkAndMarkStalledTransfers(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        stallThresholdMs: Long = ImageUploadTelemetry.STALL_THRESHOLD_MS
    ): List<QueuedUploadRecord> {
        val app = context.applicationContext
        val stalled = mutableListOf<QueuedUploadRecord>()
        for (rec in getPendingRecords(app)) {
            if (rec.state == States.UPLOADING &&
                ImageUploadTelemetry.isTransferStalled(rec.state, rec.lastProgressAtMs, nowMs, stallThresholdMs)
            ) {
                val stalledSeconds = ((nowMs - rec.lastProgressAtMs) / 1000L).coerceAtLeast(1L)
                val updated = updateRecordFields(
                    context = app,
                    submissionId = rec.submissionId,
                    state = States.UPLOAD_RETRY_PENDING,
                    lastError = "STALLED_RETRYING: No byte progress for ${stalledSeconds}s",
                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                )
                if (updated != null) stalled.add(updated)
            }
        }
        return stalled
    }

    fun getPendingRecords(context: Context): List<QueuedUploadRecord> {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        ensureTable(db)
        val list = mutableListOf<QueuedUploadRecord>()
        db.readableDatabase.rawQuery(
            "SELECT * FROM $TABLE_NAME WHERE state NOT IN ('APPROVED', 'REJECTED', 'MANUAL_REVIEW', 'COMPLETED') ORDER BY created_at ASC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(readCursorRow(cursor))
            }
        }
        return list
    }

    private fun readCursorRow(cursor: android.database.Cursor): QueuedUploadRecord {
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
        val subId = str("submission_id")
        return QueuedUploadRecord(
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
            state = str("state", States.QUEUED),
            serverAcknowledgement = str("server_acknowledgement"),
            aiValidationStatus = str("ai_validation_status", "PENDING"),
            pointsTransactionStatus = str("points_transaction_status", "PENDING"),
            pointsAwarded = intVal("points_awarded", 0),
            batchId = str("batch_id", subId).ifBlank { subId },
            evidenceId = str("evidence_id", "ev_$subId").ifBlank { "ev_$subId" },
            imageIndex = intVal("image_index", 1).coerceAtLeast(1),
            totalImages = intVal("total_images", 1).coerceAtLeast(1),
            lastProgressAtMs = lng("last_progress_at_ms", 0L),
            analysisStage = str("analysis_stage", AnalysisStage.UPLOADING_IMAGES.name)
        )
    }

    private fun updateRecordFields(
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
        lastProgressAtMs: Long? = null,
        analysisStage: String? = null,
        evidenceId: String? = null
    ): QueuedUploadRecord? {
        val updated = synchronized(this) {
            val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
            EvidenceProcessingManager.ensureTable(db)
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
                lastProgressAtMs?.let { put("last_progress_at_ms", it) }
                analysisStage?.let { put("analysis_stage", it) }
                evidenceId?.let { put("evidence_id", it) }
                put("updated_at", db.nowIso())
            }
            db.writableDatabase.update(TABLE_NAME, cv, "submission_id = ?", arrayOf(submissionId))
            getSubmissionRecord(context, submissionId)
        }
        if (updated != null) {
            notifyListeners(updated)
            EvidenceProcessingManager.onQueueUpdated(context, submissionId)
        }
        return updated
    }

    /**
     * Marks any matching generic queue record for a health screenshot as COMPLETED once
     * the dedicated Mi Fitness / Sweatcoin upload path has persisted it cleanly.
     */
    fun markHealthRecordUploadedByHashOrId(
        context: Context,
        submissionId: String,
        sha256: String,
        serverAck: String
    ) {
        val updated = synchronized(this) {
            val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
            EvidenceProcessingManager.ensureTable(db)
            val cv = ContentValues().apply {
                put("state", States.COMPLETED)
                put("ai_validation_status", "UPLOADED")
                put("server_acknowledgement", serverAck)
                put("last_upload_error", "")
                put("updated_at", db.nowIso())
            }
            val rowsUpdated = if (sha256.isNotBlank()) {
                db.writableDatabase.update(
                    TABLE_NAME,
                    cv,
                    "task_type = 'HEALTH' AND (submission_id = ? OR sha256_checksum = ?)",
                    arrayOf(submissionId, sha256)
                )
            } else {
                db.writableDatabase.update(
                    TABLE_NAME,
                    cv,
                    "submission_id = ?",
                    arrayOf(submissionId)
                )
            }
            if (rowsUpdated > 0) getSubmissionRecord(context, submissionId) else null
        }
        if (updated != null) {
            notifyListeners(updated)
            EvidenceProcessingManager.onQueueUpdated(context, submissionId)
        }
    }

    /**
     * Schedules an expedited Android JobScheduler job so the OS keeps the upload alive
     * even when the user minimizes the APK or locks the phone screen.
     */
    fun scheduleExpeditedUploadJob(context: Context) {
        val app = context.applicationContext
        try {
            val scheduler = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            val component = ComponentName(app, ProofUploadJobService::class.java)
            val builder = JobInfo.Builder(JOB_ID_EXPEDITED_UPLOAD, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    builder.setExpedited(true)
                } catch (_: Exception) {
                    builder.setOverrideDeadline(5_000L)
                }
            } else {
                builder.setOverrideDeadline(5_000L)
            }
            scheduler.schedule(builder.build())
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule expedited upload job: ${e.message}")
        }
    }

    fun triggerQueueProcessingAsync(context: Context, onComplete: (() -> Unit)? = null) {
        val app = context.applicationContext
        worker.execute {
            try {
                processPendingQueueBlocking(app)
            } finally {
                onComplete?.let { cb -> mainHandler.post { cb() } }
            }
        }
    }

    /**
     * Processes all pending uploads and reconciles any server-side AI validations.
     */
    fun processPendingQueueBlocking(context: Context) {
        if (!processingActive.compareAndSet(false, true)) return
        val app = context.applicationContext
        try {
            checkAndMarkStalledTransfers(app)
            val pending = getPendingRecords(app)
            if (pending.isEmpty()) return

            for (record in pending) {
                if (record.state in States.NEEDS_UPLOAD_STATES) {
                    executeResumableUploadForRecord(app, record)
                }
            }
            reconcileWithServerBlocking(app)
        } catch (e: Exception) {
            Log.w(TAG, "Queue processing warning: ${e.message}")
        } finally {
            processingActive.set(false)
        }
    }

    /**
     * Executes chunked/resumable upload (`/api/proof_upload/init` -> `/api/proof_upload/chunk`
     * -> `/api/proof_upload/complete`) with SHA-256 verification and byte-offset tracking.
     */
    private fun executeResumableUploadForRecord(context: Context, record: QueuedUploadRecord): Boolean {
        val file = File(record.evidenceFileReference)
        if (!file.exists() || file.length() <= 0L) {
            updateRecordFields(
                context,
                record.submissionId,
                state = States.UPLOAD_RETRY_PENDING,
                lastError = "FAILED: ${ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE}",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = AnalysisStage.UPLOADING_IMAGES.name
            )
            return false
        }

        // Route HEALTH screenshots exclusively through dedicated Mi Fitness / Sweatcoin endpoints
        // rather than generic /api/proof_upload/* which never imports health tables and forces MANUAL_REVIEW.
        if (record.taskType.equals("HEALTH", ignoreCase = true)) {
            if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)) {
                updateRecordFields(
                    context,
                    record.submissionId,
                    state = States.UPLOAD_PAUSED,
                    lastError = "QUEUED_OFFLINE: Waiting for background network access",
                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                )
                return false
            }
            val outcome = HealthCaptureUploadManager.uploadQueuedRecord(context, record)
            if (outcome.success) {
                updateRecordFields(
                    context,
                    record.submissionId,
                    state = States.COMPLETED,
                    uploadOffset = file.length(),
                    serverAck = if (outcome.syncedViaCloud) "firebase_health_synced" else "health_endpoint_uploaded",
                    aiValidationStatus = "UPLOADED",
                    lastError = "",
                    lastProgressAtMs = System.currentTimeMillis(),
                    analysisStage = AnalysisStage.COMPLETED.name
                )
                return true
            }
            val nextRetry = record.retryCount + 1
            val errPrefix = if (nextRetry >= ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED) "FAILED: " else "STALLED_RETRYING: "
            updateRecordFields(
                context,
                record.submissionId,
                state = States.UPLOAD_RETRY_PENDING,
                retryCount = nextRetry,
                lastError = "$errPrefix${outcome.error ?: "Health upload retry pending"}",
                analysisStage = AnalysisStage.UPLOADING_IMAGES.name
            )
            return false
        }

        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)) {
            updateRecordFields(
                context,
                record.submissionId,
                state = States.UPLOAD_PAUSED,
                lastError = "QUEUED_OFFLINE: ${ImageUploadTelemetry.MSG_SERVER_UNREACHABLE}",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = AnalysisStage.UPLOADING_IMAGES.name
            )
            postUploadStatusNotification(
                context,
                record.submissionId,
                "UPLOAD PAUSED – WAITING FOR SERVER CONNECTION",
                "Proof is safely stored on your phone and will upload automatically when connection returns."
            )
            return false
        }

        if (FirebaseConfig.isCloudSyncEnabled(context)) {
            if (!FirebaseAuthManager.isSignedIn(context)) {
                if (!SupabaseConfig.isLegacyFallbackEnabled(context)) {
                    updateRecordFields(
                        context,
                        record.submissionId,
                        state = States.UPLOAD_RETRY_PENDING,
                        lastError = "FAILED: AUTH_ERROR: Firebase sign-in required — please sign in to upload evidence.",
                        lastProgressAtMs = System.currentTimeMillis(),
                        analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                    )
                    return false
                }
            } else {
                // Persist an explicit active-transfer state before Firebase starts connecting,
                // preserving any previously confirmed byte offset and never deleting/recreating the file.
                updateRecordFields(
                    context,
                    record.submissionId,
                    state = States.UPLOADING,
                    uploadOffset = record.uploadOffset.coerceIn(0L, file.length()),
                    lastError = "CONNECTING: Connecting to secure evidence storage",
                    lastProgressAtMs = System.currentTimeMillis(),
                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                )
                var lastPersistedOffset = -1L
                var lastPersistedAtMs = 0L
                val storageRes = FirebaseStorageClient.uploadEvidenceFile(
                    context = context,
                    localFile = file,
                    date = record.date,
                    submissionId = record.submissionId,
                    mimeType = record.mimeType,
                    onProgress = { bytesTransferred, totalBytes ->
                        val safeTotal = totalBytes.takeIf { it > 0L } ?: file.length()
                        val safeOffset = bytesTransferred.coerceIn(0L, safeTotal.coerceAtLeast(0L))
                        val now = System.currentTimeMillis()
                        val percentChanged = safeTotal > 0L &&
                            (safeOffset * 100L / safeTotal) != (lastPersistedOffset.coerceAtLeast(0L) * 100L / safeTotal)
                        if (safeOffset == safeTotal || percentChanged || now - lastPersistedAtMs >= 750L) {
                            updateRecordFields(
                                context,
                                record.submissionId,
                                state = States.UPLOADING,
                                uploadOffset = safeOffset,
                                lastError = if (safeOffset > 0L) "" else "CONNECTING: Connecting to secure evidence storage",
                                lastProgressAtMs = now,
                                analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                            )
                            EvidenceProcessingManager.notifyProgress(
                                record.submissionId,
                                EvidenceProcessingManager.Stages.STAGE_1_PERSIST_EVIDENCE,
                                States.UPLOADING,
                                safeOffset,
                                safeTotal,
                                "Uploading evidence securely"
                            )
                            lastPersistedOffset = safeOffset
                            lastPersistedAtMs = now
                        }
                    }
                )
                if (storageRes.success && storageRes.storagePath.isNotBlank()) {
                    val stableEvidenceId = record.evidenceId.ifBlank { "ev_${record.submissionId}" }
                    val evidenceMeta = JSONObject().apply {
                        put("evidence_id", stableEvidenceId)
                        put("batch_id", record.batchId.ifBlank { record.submissionId })
                        put("activity_id", record.activityId)
                        put("session_id", record.sessionId)
                        put("task_category", record.category.ifBlank { record.taskType })
                        put("evidence_date", record.date)
                        put("storage_path", storageRes.storagePath)
                        if (storageRes.downloadUrl.isNotBlank()) put("download_url", storageRes.downloadUrl)
                        put("file_name", record.fileName)
                        put("mime_type", record.mimeType)
                        put("file_size_bytes", file.length())
                        put("sha256_checksum", record.sha256Checksum)
                        put("validation_status", "SUBMITTED_PENDING_EVALUATION")
                    }
                    FirebaseFirestoreSyncEngine.enqueueEvidenceMetadata(context, record.submissionId, evidenceMeta)
                    FirebaseFirestoreSyncEngine.syncNowBlocking(context, "evidence_upload")
                    // Update queue ONLY after confirmed storage receipt/acknowledgement.
                    updateRecordFields(
                        context,
                        record.submissionId,
                        state = States.AI_VALIDATION_PENDING,
                        uploadOffset = file.length(),
                        serverAck = "firebase:${storageRes.storagePath}",
                        aiValidationStatus = "AI_VALIDATION_PENDING",
                        lastError = "",
                        lastProgressAtMs = System.currentTimeMillis(),
                        analysisStage = AnalysisStage.GEMMA_GEMINI_ANALYSIS.name
                    )
                    EvidenceProcessingManager.notifyProgress(
                        record.submissionId,
                        EvidenceProcessingManager.Stages.STAGE_4_START_AI_VALIDATION,
                        States.AI_VALIDATION_PENDING,
                        file.length(),
                        file.length(),
                        "Uploaded · starting Gemma/Gemini analysis"
                    )
                    ProofNotificationHelper.notifyUploaded(context, record.submissionId, "Gemini")
                    return true
                } else {
                    val rawErr = if (storageRes.success) "Storage receipt missing storage path" else storageRes.error
                    val failureKind = ImageUploadTelemetry.classifyUploadError(rawErr)
                    val userFacingErr = ImageUploadTelemetry.formatUserFacingError(rawErr)
                    when (failureKind) {
                        UploadFailureKind.MISSING_LOCAL_FILE -> {
                            updateRecordFields(
                                context,
                                record.submissionId,
                                state = States.UPLOAD_RETRY_PENDING,
                                lastError = "FAILED: ${ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE}",
                                lastProgressAtMs = System.currentTimeMillis(),
                                analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                            )
                            return false
                        }
                        UploadFailureKind.AUTH_ERROR -> {
                            updateRecordFields(
                                context,
                                record.submissionId,
                                state = States.UPLOAD_RETRY_PENDING,
                                lastError = "FAILED: AUTH_ERROR: $userFacingErr",
                                lastProgressAtMs = System.currentTimeMillis(),
                                analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                            )
                            return false
                        }
                        UploadFailureKind.SERVER_UNREACHABLE -> {
                            if (!SupabaseConfig.isLegacyFallbackEnabled(context)) {
                                updateRecordFields(
                                    context,
                                    record.submissionId,
                                    state = States.UPLOAD_PAUSED,
                                    lastError = "SERVER_UNREACHABLE: ${ImageUploadTelemetry.MSG_SERVER_UNREACHABLE}",
                                    lastProgressAtMs = System.currentTimeMillis(),
                                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                                )
                                return false
                            }
                        }
                        else -> {
                            // Spark-plan fallback: when Firebase Cloud Storage bucket is unavailable,
                            // sync evidence metadata + compact inline preview directly to Firestore
                            // and mark uploaded ONLY after confirmed Firestore commit acknowledgement.
                            val inlineB64 = runCatching {
                                if (file.length() <= 240_000L) {
                                    android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
                                } else {
                                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                                    val bmp = android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts)
                                    if (bmp != null) {
                                        val baos = java.io.ByteArrayOutputStream()
                                        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, baos)
                                        bmp.recycle()
                                        android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
                                    } else ""
                                }
                            }.getOrDefault("")
                            if (inlineB64.isNotBlank() && inlineB64.length <= 350_000) {
                                val stableEvidenceId = record.evidenceId.ifBlank { "ev_${record.submissionId}" }
                                val evidenceMeta = JSONObject().apply {
                                    put("evidence_id", stableEvidenceId)
                                    put("batch_id", record.batchId.ifBlank { record.submissionId })
                                    put("activity_id", record.activityId)
                                    put("session_id", record.sessionId)
                                    put("task_category", record.category.ifBlank { record.taskType })
                                    put("evidence_date", record.date)
                                    put("storage_path", "firestore_inline/${record.date}/$stableEvidenceId")
                                    put("storage_mode", "firestore_inline_spark")
                                    put("inline_preview_b64", inlineB64)
                                    put("file_name", record.fileName)
                                    put("mime_type", record.mimeType.ifBlank { "image/jpeg" })
                                    put("file_size_bytes", file.length())
                                    put("sha256_checksum", record.sha256Checksum)
                                    put("validation_status", "SUBMITTED_PENDING_EVALUATION")
                                }
                                FirebaseFirestoreSyncEngine.enqueueEvidenceMetadata(context, record.submissionId, evidenceMeta)
                                val fsSync = FirebaseFirestoreSyncEngine.syncNowBlocking(context, "evidence_upload_firestore_fallback")
                                if (fsSync) {
                                    updateRecordFields(
                                        context,
                                        record.submissionId,
                                        state = States.AI_VALIDATION_PENDING,
                                        uploadOffset = file.length(),
                                        serverAck = "firestore_inline:${record.submissionId}",
                                        aiValidationStatus = "AI_VALIDATION_PENDING",
                                        lastError = "",
                                        lastProgressAtMs = System.currentTimeMillis(),
                                        analysisStage = AnalysisStage.GEMMA_GEMINI_ANALYSIS.name
                                    )
                                    EvidenceProcessingManager.notifyProgress(
                                        record.submissionId,
                                        EvidenceProcessingManager.Stages.STAGE_4_START_AI_VALIDATION,
                                        States.AI_VALIDATION_PENDING,
                                        file.length(),
                                        file.length(),
                                        "Uploaded via Firestore · starting Gemma/Gemini analysis"
                                    )
                                    ProofNotificationHelper.notifyUploaded(context, record.submissionId, "Firestore")
                                    return true
                                }
                            }
                            if (!SupabaseConfig.isLegacyFallbackEnabled(context)) {
                                val nextRetry = record.retryCount + 1
                                val prefix = if (nextRetry >= ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED) "FAILED: " else "STALLED_RETRYING: "
                                updateRecordFields(
                                    context,
                                    record.submissionId,
                                    state = States.UPLOAD_RETRY_PENDING,
                                    retryCount = nextRetry,
                                    lastError = "$prefix$userFacingErr",
                                    lastProgressAtMs = System.currentTimeMillis(),
                                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                                )
                                ProofNotificationHelper.notifyRetryableFailure(context, record.submissionId)
                                return false
                            }
                        }
                    }
                }
            }
        }

        val endpoints = TaufaPcBridge.getCandidateEndpoints(context)
        var workingEndpoint: String? = null
        var serverOffset = record.uploadOffset
        var lastErr = ImageUploadTelemetry.MSG_SERVER_UNREACHABLE
        var authErr: String? = null
        var anyConnectionError = endpoints.isEmpty()

        // Step 1: Initialize or resume upload session (`/api/proof_upload/init`)
        for (ep in endpoints) {
            val initPayload = JSONObject().apply {
                put("submission_id", record.submissionId)
                put("batch_id", record.batchId.ifBlank { record.submissionId })
                put("evidence_id", record.evidenceId.ifBlank { "ev_${record.submissionId}" })
                put("image_index", record.imageIndex)
                put("total_images", record.totalImages)
                put("session_id", record.sessionId)
                put("activity_id", record.activityId)
                put("task_type", record.taskType)
                put("date", record.date)
                put("category", record.category)
                put("description", record.description)
                put("filename", record.fileName)
                put("mime_type", record.mimeType)
                put("file_size", file.length())
                put("sha256_checksum", record.sha256Checksum)
            }
            val res = postJsonDetailed("$ep/api/proof_upload/init", initPayload, timeoutMs = 8_000)
            if (res.httpCode == 401 || res.httpCode == 403 ||
                ImageUploadTelemetry.classifyUploadError(res.errorMessage, res.httpCode) == UploadFailureKind.AUTH_ERROR
            ) {
                authErr = ImageUploadTelemetry.formatUserFacingError(res.errorMessage, res.httpCode)
                break
            }
            if (res.isConnectionError) {
                anyConnectionError = true
                lastErr = res.errorMessage.ifBlank { ImageUploadTelemetry.MSG_SERVER_UNREACHABLE }
                continue
            }
            val resp = res.body
            if (resp != null && resp.optBoolean("success", false)) {
                workingEndpoint = ep
                TaufaPcBridge.lastWorkingEndpoint = ep
                serverOffset = resp.optLong("upload_offset", 0L).coerceIn(0L, file.length())
                val serverState = resp.optString("state", States.UPLOADING)
                val ack = resp.optString("server_acknowledgement", "")
                val stage = resp.optString("analysis_stage", AnalysisStage.UPLOADING_IMAGES.name)
                val confirmedByServer = (serverState in States.NEEDS_RECONCILE_STATES || serverState in States.TERMINAL_STATES) && ack.isNotBlank()
                updateRecordFields(
                    context,
                    record.submissionId,
                    state = if (confirmedByServer) serverState else States.UPLOADING,
                    uploadOffset = serverOffset,
                    serverAck = ack.ifBlank { null },
                    lastError = "",
                    lastProgressAtMs = System.currentTimeMillis(),
                    analysisStage = if (confirmedByServer) stage else AnalysisStage.UPLOADING_IMAGES.name
                )
                if (confirmedByServer) {
                    return true
                }
                break
            } else {
                lastErr = resp?.optString("error")?.ifBlank { null } ?: res.errorMessage.ifBlank { "Init rejected by server" }
            }
        }

        if (authErr != null) {
            updateRecordFields(
                context,
                record.submissionId,
                state = States.UPLOAD_RETRY_PENDING,
                lastError = "FAILED: AUTH_ERROR: $authErr",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = AnalysisStage.UPLOADING_IMAGES.name
            )
            return false
        }

        if (workingEndpoint == null) {
            if (anyConnectionError || ImageUploadTelemetry.classifyUploadError(lastErr) == UploadFailureKind.SERVER_UNREACHABLE) {
                updateRecordFields(
                    context,
                    record.submissionId,
                    state = States.UPLOAD_PAUSED,
                    lastError = "SERVER_UNREACHABLE: ${ImageUploadTelemetry.MSG_SERVER_UNREACHABLE}",
                    lastProgressAtMs = System.currentTimeMillis(),
                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                )
                return false
            }
            val nextRetry = record.retryCount + 1
            val prefix = if (nextRetry >= ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED) "FAILED: " else "STALLED_RETRYING: "
            updateRecordFields(
                context,
                record.submissionId,
                state = States.UPLOAD_RETRY_PENDING,
                retryCount = nextRetry,
                lastError = "${prefix}${ImageUploadTelemetry.formatUserFacingError(lastErr)}",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = AnalysisStage.UPLOADING_IMAGES.name
            )
            ProofNotificationHelper.notifyRetryableFailure(context, record.submissionId)
            return false
        }

        // Step 2: Stream chunks from `serverOffset` to `file.length()` (`/api/proof_upload/chunk`)
        val totalSize = file.length()
        try {
            RandomAccessFile(file, "r").use { raf ->
                var offset = serverOffset
                val buf = ByteArray(CHUNK_SIZE_BYTES)
                while (offset < totalSize) {
                    raf.seek(offset)
                    val toRead = min(CHUNK_SIZE_BYTES.toLong(), totalSize - offset).toInt()
                    val read = raf.read(buf, 0, toRead)
                    if (read <= 0) break
                    val chunkSlice = if (read == buf.size) buf else buf.copyOfRange(0, read)
                    val chunkB64 = Base64.encodeToString(chunkSlice, Base64.NO_WRAP)

                    val chunkPayload = JSONObject().apply {
                        put("submission_id", record.submissionId)
                        put("evidence_id", record.evidenceId.ifBlank { "ev_${record.submissionId}" })
                        put("offset", offset)
                        put("chunk_base64", chunkB64)
                    }
                    val chunkRes = postJsonDetailed("$workingEndpoint/api/proof_upload/chunk", chunkPayload, timeoutMs = 15_000)
                    val chunkResp = chunkRes.body
                    if (chunkRes.httpCode == 401 || chunkRes.httpCode == 403 ||
                        ImageUploadTelemetry.classifyUploadError(chunkRes.errorMessage, chunkRes.httpCode) == UploadFailureKind.AUTH_ERROR
                    ) {
                        val authMsg = ImageUploadTelemetry.formatUserFacingError(chunkRes.errorMessage, chunkRes.httpCode)
                        updateRecordFields(
                            context,
                            record.submissionId,
                            state = States.UPLOAD_RETRY_PENDING,
                            uploadOffset = offset,
                            lastError = "FAILED: AUTH_ERROR: $authMsg",
                            lastProgressAtMs = System.currentTimeMillis(),
                            analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                        )
                        return false
                    }
                    if (chunkRes.isConnectionError) {
                        updateRecordFields(
                            context,
                            record.submissionId,
                            state = States.UPLOAD_PAUSED,
                            uploadOffset = offset,
                            lastError = "SERVER_UNREACHABLE: ${ImageUploadTelemetry.MSG_SERVER_UNREACHABLE}",
                            lastProgressAtMs = System.currentTimeMillis(),
                            analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                        )
                        return false
                    }
                    if (chunkResp == null || !chunkResp.optBoolean("success", false)) {
                        val confirmedOffset = chunkResp?.optLong("upload_offset", offset) ?: offset
                        val errMsg = chunkResp?.optString("error", "Chunk upload interrupted")?.ifBlank { null }
                            ?: chunkRes.errorMessage.ifBlank { "Chunk upload interrupted" }
                        val nextRetry = record.retryCount + 1
                        val prefix = if (nextRetry >= ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED) "FAILED: " else "STALLED_RETRYING: "
                        updateRecordFields(
                            context,
                            record.submissionId,
                            state = States.UPLOAD_RETRY_PENDING,
                            uploadOffset = confirmedOffset,
                            retryCount = nextRetry,
                            lastError = "$prefix$errMsg",
                            lastProgressAtMs = System.currentTimeMillis(),
                            analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                        )
                        return false
                    }
                    offset = chunkResp.optLong("upload_offset", offset + read)
                    val nowMs = System.currentTimeMillis()
                    updateRecordFields(
                        context,
                        record.submissionId,
                        state = States.UPLOADING,
                        uploadOffset = offset,
                        lastError = "",
                        lastProgressAtMs = nowMs,
                        analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                    )
                    val pct = ImageUploadTelemetry.computeUploadPercent(offset, totalSize)
                    EvidenceProcessingManager.notifyProgress(
                        record.submissionId,
                        EvidenceProcessingManager.Stages.STAGE_2_UPLOAD_EVIDENCE,
                        States.UPLOADING,
                        offset,
                        totalSize,
                        "Transferred ${ImageUploadTelemetry.formatBytes(offset)} / ${ImageUploadTelemetry.formatBytes(totalSize)} ($pct%)"
                    )
                    postUploadStatusNotification(
                        context,
                        record.submissionId,
                        "Uploading Proof ($pct%)",
                        "Transferred ${ImageUploadTelemetry.formatBytes(offset)} / ${ImageUploadTelemetry.formatBytes(totalSize)}..."
                    )
                }
            }
        } catch (e: Exception) {
            val failureKind = ImageUploadTelemetry.classifyUploadError(e.message.orEmpty())
            if (failureKind == UploadFailureKind.MISSING_LOCAL_FILE) {
                updateRecordFields(
                    context,
                    record.submissionId,
                    state = States.UPLOAD_RETRY_PENDING,
                    lastError = "FAILED: ${ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE}",
                    lastProgressAtMs = System.currentTimeMillis(),
                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                )
                return false
            }
            if (failureKind == UploadFailureKind.SERVER_UNREACHABLE) {
                updateRecordFields(
                    context,
                    record.submissionId,
                    state = States.UPLOAD_PAUSED,
                    lastError = "SERVER_UNREACHABLE: ${ImageUploadTelemetry.MSG_SERVER_UNREACHABLE}",
                    lastProgressAtMs = System.currentTimeMillis(),
                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                )
                return false
            }
            val nextRetry = record.retryCount + 1
            val prefix = if (nextRetry >= ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED) "FAILED: " else "STALLED_RETRYING: "
            updateRecordFields(
                context,
                record.submissionId,
                state = States.UPLOAD_RETRY_PENDING,
                retryCount = nextRetry,
                lastError = "${prefix}Chunk transfer error: ${e.message}",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = AnalysisStage.UPLOADING_IMAGES.name
            )
            return false
        }

        // Keep queue state in UPLOADING (do NOT mark UPLOADED until server confirms receipt).
        updateRecordFields(
            context,
            record.submissionId,
            state = States.UPLOADING,
            uploadOffset = totalSize,
            lastError = "",
            lastProgressAtMs = System.currentTimeMillis(),
            analysisStage = AnalysisStage.WAITING_FOR_SERVER_ACK.name
        )

        // Step 3: Complete upload & verify SHA-256 on server (`/api/proof_upload/complete`)
        val completePayload = JSONObject().apply {
            put("submission_id", record.submissionId)
            put("evidence_id", record.evidenceId.ifBlank { "ev_${record.submissionId}" })
            put("sha256_checksum", record.sha256Checksum)
            put("async_validation", true)
        }
        val completeRes = postJsonDetailed("$workingEndpoint/api/proof_upload/complete", completePayload, timeoutMs = 15_000)
        val completeResp = completeRes.body
        if (completeResp != null && completeResp.optBoolean("success", false) &&
            completeResp.optBoolean("sha256_verified", false) &&
            completeResp.optString("server_acknowledgement").isNotBlank()) {
            val ack = completeResp.optString("server_acknowledgement", "ack_uploaded")
            val nextState = completeResp.optString("state", States.AI_VALIDATION_PENDING)
            val isTerminal = nextState == States.APPROVED || nextState == States.REJECTED || nextState == States.COMPLETED
            val nextStage = completeResp.optString(
                "analysis_stage",
                if (isTerminal) AnalysisStage.COMPLETED.name else AnalysisStage.GEMMA_GEMINI_ANALYSIS.name
            )
            // Reuse the same evidenceId across retries; only adopt server evidence_id if local is blank.
            val stableEvId = record.evidenceId.ifBlank { completeResp.optString("evidence_id", "ev_${record.submissionId}") }
            updateRecordFields(
                context,
                record.submissionId,
                state = nextState,
                uploadOffset = totalSize,
                serverAck = ack,
                aiValidationStatus = if (isTerminal) nextState else "AI_VALIDATION_PENDING",
                lastError = "",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = nextStage,
                evidenceId = stableEvId
            )
            EvidenceProcessingManager.notifyProgress(
                record.submissionId,
                EvidenceProcessingManager.Stages.STAGE_3_VERIFY_BACKEND_RECEIPT,
                nextState,
                totalSize,
                totalSize,
                "Server receipt confirmed ($ack)"
            )
            ProofNotificationHelper.notifyUploaded(context, record.submissionId, "Gemini")
            return true
        } else if (completeRes.httpCode == 401 || completeRes.httpCode == 403 ||
            ImageUploadTelemetry.classifyUploadError(completeRes.errorMessage, completeRes.httpCode) == UploadFailureKind.AUTH_ERROR
        ) {
            val authMsg = ImageUploadTelemetry.formatUserFacingError(completeRes.errorMessage, completeRes.httpCode)
            updateRecordFields(
                context,
                record.submissionId,
                state = States.UPLOAD_RETRY_PENDING,
                lastError = "FAILED: AUTH_ERROR: $authMsg",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = AnalysisStage.WAITING_FOR_SERVER_ACK.name
            )
            return false
        } else if (completeRes.isConnectionError) {
            updateRecordFields(
                context,
                record.submissionId,
                state = States.UPLOAD_PAUSED,
                lastError = "SERVER_UNREACHABLE: ${ImageUploadTelemetry.MSG_SERVER_UNREACHABLE}",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = AnalysisStage.WAITING_FOR_SERVER_ACK.name
            )
            return false
        } else {
            val err = completeResp?.optString("error", "Upload completion check failed")?.ifBlank { null }
                ?: completeRes.errorMessage.ifBlank { "Upload completion check failed" }
            val nextRetry = record.retryCount + 1
            val prefix = if (nextRetry >= ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED) "FAILED: " else "STALLED_RETRYING: "
            updateRecordFields(
                context,
                record.submissionId,
                state = States.UPLOAD_RETRY_PENDING,
                retryCount = nextRetry,
                lastError = "$prefix$err",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = AnalysisStage.WAITING_FOR_SERVER_ACK.name
            )
            ProofNotificationHelper.notifyRetryableFailure(context, record.submissionId)
            return false
        }
    }

    /**
     * Section 12: Automatic Reconciliation.
     * Queries `/api/proof_upload/reconcile` for all pending/uploaded submissions and syncs
     * server-side AI validation results and points transactions back into the APK database.
     */
    fun reconcileWithServerBlocking(context: Context): Int {
        val app = context.applicationContext
        val pending = getPendingRecords(app)
        if (pending.isEmpty()) return 0

        val endpoints = TaufaPcBridge.getCandidateEndpoints(app)
        val subIdsArray = JSONArray().apply {
            pending.forEach { put(it.submissionId) }
        }
        val reqPayload = JSONObject().apply {
            put("submission_ids", subIdsArray)
        }

        for (ep in endpoints) {
            val resp = postJson("$ep/api/proof_upload/reconcile", reqPayload, timeoutMs = 10_000) ?: continue
            if (!resp.optBoolean("success", false)) continue
            TaufaPcBridge.lastWorkingEndpoint = ep

            // Also update AI Health record if returned in reconcile response
            resp.optJSONObject("ai_health")?.let { healthJson ->
                val healthRec = AiServiceHealthManager.HealthRecord.fromJson(healthJson)
                if (healthRec.lastHealthCheckMs > 0L) {
                    AiServiceHealthManager.saveHealthRecord(app, healthRec)
                }
            }

            val submissionsArr = resp.optJSONArray("submissions") ?: return 0
            var reconciledCount = 0
            for (i in 0 until submissionsArr.length()) {
                val item = submissionsArr.optJSONObject(i) ?: continue
                val subId = item.optString("submission_id", "")
                if (subId.isBlank()) continue
                val serverState = item.optString("state", "")
                val serverOffset = item.optLong("upload_offset", 0L)
                val serverAck = item.optString("server_acknowledgement", "")
                val aiValStatus = item.optString("ai_validation_status", "PENDING")
                val pointsTx = item.optString("points_transaction_status", "PENDING")
                val pts = item.optInt("points_awarded", 0)
                val aiReason = item.optString("ai_reason", "")
                val serverStage = item.optString("analysis_stage", "")
                val evIdVal = item.optString("evidence_id")

                updateRecordFields(
                    context = app,
                    submissionId = subId,
                    state = serverState.ifBlank { null },
                    uploadOffset = serverOffset,
                    serverAck = serverAck.ifBlank { null },
                    aiValidationStatus = aiValStatus,
                    pointsTxStatus = pointsTx,
                    pointsAwarded = pts,
                    aiProvider = item.optString("ai_provider", ""),
                    aiScore = if (item.has("ai_score") && !item.isNull("ai_score")) item.optInt("ai_score") else null,
                    aiReason = aiReason,
                    analysisStage = serverStage.ifBlank { null },
                    evidenceId = evIdVal.ifBlank { null }
                )

                if (serverState in States.TERMINAL_STATES) {
                    reconciledCount++
                    val localDb = StrictRecordsLocalDb.getInstance(app)
                    val dateVal = item.optString("date").ifBlank { localDb.nowDate() }
                    val actIdVal = item.optString("activity_id")
                    ProofNotificationHelper.notifyAnalysisAndPointsComplete(
                        context = app,
                        db = localDb,
                        submissionId = subId,
                        finalState = serverState,
                        date = dateVal,
                        activityId = actIdVal,
                        evidenceId = evIdVal,
                        candidatePoints = pts,
                        pointsTransactionStatus = pointsTx,
                        reason = aiReason
                    )
                }
            }
            return reconciledCount
        }
        return 0
    }

    private data class HttpJsonResult(
        val body: JSONObject? = null,
        val httpCode: Int = 0,
        val errorMessage: String = "",
        val isConnectionError: Boolean = false
    )

    private fun postJsonDetailed(urlStr: String, payload: JSONObject, timeoutMs: Int): HttpJsonResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                doInput = true
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val parsed = if (text.isNotBlank()) runCatching { JSONObject(text) }.getOrNull() else null
            if (code in 200..299) {
                HttpJsonResult(body = parsed, httpCode = code)
            } else {
                val errDetail = parsed?.optString("error")?.ifBlank { null }
                    ?: parsed?.optString("message")?.ifBlank { null }
                    ?: text.take(160).ifBlank { null }
                    ?: if (code == 401 || code == 403) "Authentication error (HTTP $code)" else "HTTP $code"
                HttpJsonResult(body = parsed, httpCode = code, errorMessage = errDetail, isConnectionError = false)
            }
        } catch (e: UnknownHostException) {
            HttpJsonResult(errorMessage = e.message ?: "Host unreachable", isConnectionError = true)
        } catch (e: ConnectException) {
            HttpJsonResult(errorMessage = e.message ?: "Connection refused", isConnectionError = true)
        } catch (e: SocketTimeoutException) {
            HttpJsonResult(errorMessage = e.message ?: "Connection timed out", isConnectionError = true)
        } catch (e: NoRouteToHostException) {
            HttpJsonResult(errorMessage = e.message ?: "No route to host", isConnectionError = true)
        } catch (e: IOException) {
            HttpJsonResult(errorMessage = e.message ?: "Network I/O error", isConnectionError = true)
        } catch (e: Exception) {
            HttpJsonResult(errorMessage = e.message ?: "Request failed", isConnectionError = false)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun postJson(urlStr: String, payload: JSONObject, timeoutMs: Int): JSONObject? {
        return postJsonDetailed(urlStr, payload, timeoutMs).body
    }

    private fun postUploadStatusNotification(
        context: Context,
        submissionId: String,
        title: String,
        message: String
    ) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "StrictRoutines Proof Uploads",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Background proof upload and AI validation progress"
                        setShowBadge(false)
                    }
                )
            }
            val notifId = NOTIFICATION_ID_BASE + (submissionId.hashCode() and 0x0fff)
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context,
                notifId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setContentIntent(pi)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build()
            nm.notify(notifId, notif)
        } catch (_: Exception) {}
    }
}

/**
 * Expedited Android JobService that continues resumable proof uploads even when the
 * APK is minimized or the phone screen is locked (Part B, Section 8).
 */
class ProofUploadJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        PersistentUploadQueueManager.triggerQueueProcessingAsync(applicationContext) {
            val stillPending = PersistentUploadQueueManager.getPendingRecords(applicationContext)
                .any { PersistentUploadQueueManager.shouldAutoRetryInBackground(it) }
            jobFinished(params, stillPending)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}
