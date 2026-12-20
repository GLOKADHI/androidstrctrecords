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
import android.database.Cursor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.firebase.firestore.FieldValue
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
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Durable Local Upload Queue, Explicit Single-Pass Upload Router (Cloud Storage ->
 * Firestore Inline Evidence Fallback), Server Acknowledgement Verifier, and
 * Bounded Backoff+Jitter Coordinator.
 */
object PersistentUploadQueueManager {
    private const val TAG = "PersistentUploadQueue"
    const val TABLE_NAME = "persistent_upload_queue"
    const val CHANNEL_ID = "strictrecords_proof_upload_channel"
    const val NOTIFICATION_ID_BASE = 95200
    const val JOB_ID_EXPEDITED_UPLOAD = 94102
    const val CHUNK_SIZE_BYTES = 256 * 1024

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
        val ALL_TERMINAL_STATES = TERMINAL_STATES + EvidenceProcessingManager.States.POINTS_CREDITED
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
        val analysisStage: String = AnalysisStage.UPLOADING_IMAGES.name,
        val uploadProvider: String = "",
        val storageMode: String = "",
        val syncFidelity: String = "",
        val payloadFormat: String = "",
        val originalByteSize: Long = fileSize,
        val storedByteSize: Long = 0L,
        val originalSha256: String = sha256Checksum,
        val derivativeSha256: String = "",
        val transformationType: String = FirestoreInlineEvidenceCodec.TRANSFORMATION_NONE,
        val fullOriginalUploaded: Boolean = false,
        val firestoreDocRef: String = "",
        val firestoreOpState: String = FirestoreWriteOpState.IDLE.name,
        val acknowledgedAt: String = "",
        val acknowledgedAtMs: Long = 0L,
        val nextRetryAtMs: Long = 0L,
        val retryRequired: Boolean = false,
        val lastRequestAtMs: Long = 0L,
        val failureKind: String = UploadFailureKind.NONE.name,
        val direction: String = "",
        val allowDerivativePreview: Boolean = false,
        val analysisJobId: String = "",
        val pipelineStage: String = PipelineStage.PREPARING_EVIDENCE.name,
        val updatedAt: String = ""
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
            put("pipeline_stage", pipelineStage)
            put("upload_provider", uploadProvider)
            put("storage_mode", storageMode)
            put("sync_fidelity", syncFidelity)
            put("payload_format", payloadFormat)
            put("original_byte_size", originalByteSize)
            put("stored_byte_size", storedByteSize)
            put("original_sha256", originalSha256)
            put("derivative_sha256", derivativeSha256)
            put("transformation_type", transformationType)
            put("full_original_uploaded", fullOriginalUploaded)
            put("firestore_doc_ref", firestoreDocRef)
            put("firestore_op_state", firestoreOpState)
            put("acknowledged_at", acknowledgedAt)
            put("acknowledged_at_ms", acknowledgedAtMs)
            put("next_retry_at_ms", nextRetryAtMs)
            put("retry_required", retryRequired)
            put("failure_kind", failureKind)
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

    private val uploadConcurrencyLimiter = Semaphore(2, true)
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
     * and inserts a durable queue entry + 7 pipeline stages in SQLite before delegating
     * execution to unique WorkManager `"evidence_upload_$submissionId"`.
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
        totalImages: Int = 1,
        direction: String = "",
        allowDerivativePreview: Boolean = false,
        scheduleNow: Boolean = true
    ): QueuedUploadRecord {
        val app = context.applicationContext
        val localDb = db ?: StrictRecordsLocalDb.getInstance(app)
        EvidenceProcessingManager.ensureTable(localDb)
        getSubmissionRecord(app, submissionId)?.let { existing ->
            var latestExisting = existing
            if (allowDerivativePreview && !existing.allowDerivativePreview && !isUploadConfirmed(existing)) {
                val upgradeCv = ContentValues().apply {
                    put("allow_derivative_preview", 1)
                    if (existing.failureKind == UploadFailureKind.OVERSIZED_DOCUMENT.name) {
                        put("failure_kind", UploadFailureKind.NONE.name)
                        put("retry_required", 0)
                        put("last_upload_error", "")
                        put("state", States.QUEUED)
                        put("next_retry_at_ms", 0L)
                    }
                    put("updated_at", localDb.nowIso())
                }
                localDb.writableDatabase.update(TABLE_NAME, upgradeCv, "submission_id = ?", arrayOf(submissionId))
                latestExisting = getSubmissionRecord(app, submissionId) ?: existing
            }
            EvidencePipelineRepository.initSevenStages(localDb, submissionId)
            if (scheduleNow) {
                EvidenceProcessingManager.enqueueWorkManagerJob(app, submissionId, replaceExisting = false)
            }
            EvidencePipelineRepository.refreshFromDb(app)
            return latestExisting
        }

        val durableDir = File(app.filesDir, "durable_proofs").apply { mkdirs() }
        val ext = fileName.substringAfterLast('.', "jpg").lowercase(Locale.US).ifBlank { "jpg" }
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

        val actualBytes = if (durableFile.exists() && durableFile.length() > 0L) {
            durableFile.readBytes()
        } else {
            fileBytes
        }
        val sha256 = if (actualBytes.isNotEmpty()) FirestoreInlineEvidenceCodec.sha256Hex(actualBytes) else ""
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
        val fileLen = if (durableFile.exists()) durableFile.length() else actualBytes.size.toLong()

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
            put("file_size", fileLen)
            put("mime_type", mimeType)
            put("sha256_checksum", sha256)
            put("original_byte_size", fileLen)
            put("original_sha256", sha256)
            put("transformation_type", FirestoreInlineEvidenceCodec.TRANSFORMATION_NONE)
            put("direction", direction)
            put("allow_derivative_preview", if (allowDerivativePreview) 1 else 0)
            put("created_at", nowIso)
            put("upload_offset", 0L)
            put("retry_count", 0)
            put("last_upload_error", "")
            put("last_progress_at_ms", nowMs)
            put("state", States.QUEUED)
            put("analysis_stage", AnalysisStage.UPLOADING_IMAGES.name)
            put("pipeline_stage", PipelineStage.PREPARING_EVIDENCE.name)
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
        EvidencePipelineRepository.initSevenStages(localDb, submissionId)

        val record = getSubmissionRecord(app, submissionId) ?: QueuedUploadRecord(
            submissionId = submissionId,
            sessionId = sessionId,
            activityId = activityId,
            taskType = taskType.uppercase(Locale.US),
            date = date,
            category = category.uppercase(Locale.US),
            description = description,
            evidenceFileReference = durableFile.absolutePath,
            fileName = fileName.ifBlank { "evidence.jpg" },
            fileSize = fileLen,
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
            analysisStage = AnalysisStage.UPLOADING_IMAGES.name,
            originalByteSize = fileLen,
            originalSha256 = sha256,
            direction = direction,
            allowDerivativePreview = allowDerivativePreview,
            pipelineStage = PipelineStage.PREPARING_EVIDENCE.name
        )

        notifyListeners(record)
        EvidencePipelineRepository.refreshFromDb(app)
        postUploadStatusNotification(
            app,
            submissionId,
            "Proof Queued for Upload",
            "Evidence saved locally (${ImageUploadTelemetry.formatBytes(fileLen)}). Preparing background upload..."
        )
        if (scheduleNow) {
            EvidenceProcessingManager.enqueueWorkManagerJob(app, submissionId, replaceExisting = false)
        }
        return record
    }

    @JvmOverloads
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
        db: StrictRecordsLocalDb? = null,
        allowDerivativePreview: Boolean = false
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
                totalImages = total,
                allowDerivativePreview = allowDerivativePreview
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

    fun isUploadConfirmed(record: QueuedUploadRecord): Boolean {
        return (record.state in States.NEEDS_RECONCILE_STATES || record.state in States.ALL_TERMINAL_STATES) &&
            record.serverAcknowledgement.isNotBlank()
    }

    fun shouldAutoRetryInBackground(record: QueuedUploadRecord): Boolean {
        if (record.state !in States.NEEDS_UPLOAD_STATES) return false
        if (record.retryRequired) return false
        val persistedKind = runCatching { UploadFailureKind.valueOf(record.failureKind) }.getOrNull()
        val kind = if (persistedKind != null && persistedKind != UploadFailureKind.NONE) {
            persistedKind
        } else {
            ImageUploadTelemetry.classifyUploadError(record.lastUploadError)
        }
        if (ImageUploadTelemetry.isPermanentFailure(kind)) {
            return false
        }
        if (record.retryCount >= ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED) {
            return false
        }
        return true
    }

    fun retrySingleImage(context: Context, submissionId: String): QueuedUploadRecord? {
        val app = context.applicationContext
        EvidencePipelineRepository.manualRetry(app, submissionId)
        return getSubmissionRecord(app, submissionId)
    }

    fun retryFailedImagesInBatch(context: Context, batchOrSubmissionId: String): Int {
        val app = context.applicationContext
        val records = getBatchRecords(app, batchOrSubmissionId)
        var retried = 0
        for (rec in records) {
            if (rec.state in States.NEEDS_UPLOAD_STATES || rec.retryRequired) {
                val res = EvidencePipelineRepository.manualRetry(app, rec.submissionId)
                if (res != null && res.failureKind == UploadFailureKind.NONE) {
                    retried++
                }
            }
        }
        return retried
    }

    fun checkAndMarkStalledTransfers(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        stallThresholdMs: Long = ImageUploadTelemetry.STALL_THRESHOLD_MS
    ): List<QueuedUploadRecord> {
        val app = context.applicationContext
        val stalled = mutableListOf<QueuedUploadRecord>()
        for (rec in getPendingRecords(app)) {
            EvidencePipelineRepository.withSubmissionLockBlocking(rec.submissionId) {
                val latest = getSubmissionRecord(app, rec.submissionId) ?: return@withSubmissionLockBlocking
                val inAckOrVerify = latest.pipelineStage == PipelineStage.WAITING_FOR_BACKEND_ACK.name ||
                    latest.pipelineStage == PipelineStage.VERIFYING_EVIDENCE_INTEGRITY.name
                if (latest.state == States.UPLOADING &&
                    !inAckOrVerify &&
                    latest.uploadProvider != UploadProvider.FIRESTORE_INLINE.name &&
                    ImageUploadTelemetry.isTransferStalled(latest.state, latest.lastProgressAtMs, nowMs, stallThresholdMs)
                ) {
                    val stalledSeconds = ((nowMs - latest.lastProgressAtMs) / 1000L).coerceAtLeast(1L)
                    val updated = recordTransientFailure(
                        context = app,
                        record = latest,
                        kind = UploadFailureKind.BACKEND_TIMEOUT,
                        rawMessage = "STALLED_RETRYING: No byte progress for ${stalledSeconds}s",
                        stage = PipelineStage.UPLOADING_WRITING_EVIDENCE
                    )
                    if (updated != null) stalled.add(updated)
                }
            }
        }
        return stalled
    }

    fun getPendingRecords(context: Context): List<QueuedUploadRecord> {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        ensureTable(db)
        val list = mutableListOf<QueuedUploadRecord>()
        db.readableDatabase.rawQuery(
            "SELECT * FROM $TABLE_NAME WHERE state NOT IN ('APPROVED', 'REJECTED', 'MANUAL_REVIEW', 'COMPLETED', 'POINTS_CREDITED') ORDER BY created_at ASC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(readCursorRow(cursor))
            }
        }
        return list
    }

    internal fun readCursorRowPublic(cursor: Cursor): QueuedUploadRecord = readCursorRow(cursor)

    private fun readCursorRow(cursor: Cursor): QueuedUploadRecord {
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
        val fSize = lng("file_size", 0L)
        val sha = str("sha256_checksum")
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
            fileSize = fSize,
            mimeType = str("mime_type", "image/jpeg"),
            sha256Checksum = sha,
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
            analysisStage = str("analysis_stage", AnalysisStage.UPLOADING_IMAGES.name),
            uploadProvider = str("upload_provider"),
            storageMode = str("storage_mode"),
            syncFidelity = str("sync_fidelity"),
            payloadFormat = str("payload_format"),
            originalByteSize = lng("original_byte_size", fSize).let { if (it > 0L) it else fSize },
            storedByteSize = lng("stored_byte_size", 0L),
            originalSha256 = str("original_sha256", sha).ifBlank { sha },
            derivativeSha256 = str("derivative_sha256"),
            transformationType = str("transformation_type", FirestoreInlineEvidenceCodec.TRANSFORMATION_NONE),
            fullOriginalUploaded = intVal("full_original_uploaded", 0) == 1,
            firestoreDocRef = str("firestore_doc_ref"),
            firestoreOpState = str("firestore_op_state", FirestoreWriteOpState.IDLE.name),
            acknowledgedAt = str("acknowledged_at"),
            acknowledgedAtMs = lng("acknowledged_at_ms", 0L),
            nextRetryAtMs = lng("next_retry_at_ms", 0L),
            retryRequired = intVal("retry_required", 0) == 1,
            lastRequestAtMs = lng("last_request_at_ms", 0L),
            failureKind = str("failure_kind", UploadFailureKind.NONE.name),
            direction = str("direction"),
            allowDerivativePreview = intVal("allow_derivative_preview", 0) == 1,
            analysisJobId = str("analysis_job_id"),
            pipelineStage = str("pipeline_stage", PipelineStage.PREPARING_EVIDENCE.name),
            updatedAt = str("updated_at")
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
        evidenceId: String? = null,
        failureKind: UploadFailureKind? = null,
        retryRequired: Boolean? = null,
        nextRetryAtMs: Long? = null,
        pipelineStage: PipelineStage? = null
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
                failureKind?.let { put("failure_kind", it.name) }
                retryRequired?.let { put("retry_required", if (it) 1 else 0) }
                nextRetryAtMs?.let { put("next_retry_at_ms", it) }
                pipelineStage?.let { put("pipeline_stage", it.name) }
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
                put("acknowledged_at", db.nowIso())
                put("acknowledged_at_ms", System.currentTimeMillis())
                put("last_upload_error", "")
                put("failure_kind", UploadFailureKind.NONE.name)
                put("retry_required", 0)
                put("pipeline_stage", PipelineStage.SAVING_RESULTS_AND_SYNCING.name)
                put("analysis_stage", AnalysisStage.COMPLETED.name)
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
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            taskKey = "durable_upload_queue_process",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
        ) {
            try {
                processPendingQueueBlocking(app)
            } finally {
                onComplete?.let { cb -> mainHandler.post { cb() } }
            }
        }
    }

    /**
     * Repairs contradictory queue rows (e.g., `state=QUEUED` with `failure_kind=FIRESTORE_PERMISSION_DENIED`)
     * and recovers stuck `hydration_submissions` rows whose local files are missing out of infinite `UPLOADING`.
     */
    @Synchronized
    fun reconcileContradictoryAndStuckRows(context: Context): Int {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        ensureTable(db)
        val wdb = db.writableDatabase
        val nowIso = db.nowIso()
        val nowMs = System.currentTimeMillis()
        var repaired = 0

        runCatching {
            val clearPermDeniedCv = ContentValues().apply {
                put("state", States.QUEUED)
                put("failure_kind", UploadFailureKind.NONE.name)
                put("last_upload_error", "")
                put("retry_required", 0)
                put("next_retry_at_ms", 0L)
                put("updated_at", nowIso)
            }
            repaired += wdb.update(
                TABLE_NAME,
                clearPermDeniedCv,
                "state IN ('CREATED', 'QUEUED', 'UPLOADING') AND failure_kind = ? AND TRIM(server_acknowledgement) = ''",
                arrayOf(UploadFailureKind.FIRESTORE_PERMISSION_DENIED.name)
            )
        }

        runCatching {
            val permFailureKinds = listOf(
                UploadFailureKind.INVALID_EVIDENCE.name,
                UploadFailureKind.MISSING_LOCAL_FILE.name,
                UploadFailureKind.CHECKSUM_MISMATCH.name,
                UploadFailureKind.AUTH_ERROR.name,
                UploadFailureKind.OVERSIZED_DOCUMENT.name
            )
            val placeholders = permFailureKinds.joinToString(",") { "?" }
            val fixPermCv = ContentValues().apply {
                put("state", States.UPLOAD_RETRY_PENDING)
                put("retry_required", 1)
                put("next_retry_at_ms", 0L)
                put("updated_at", nowIso)
            }
            repaired += wdb.update(
                TABLE_NAME,
                fixPermCv,
                "state IN ('CREATED', 'QUEUED', 'UPLOADING') AND failure_kind IN ($placeholders) AND TRIM(server_acknowledgement) = ''",
                permFailureKinds.toTypedArray()
            )
        }

        runCatching {
            val hasHydrationTable = db.readableDatabase.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='hydration_submissions' LIMIT 1",
                null
            ).use { it.moveToFirst() }
            if (hasHydrationTable) {
                val stuckIds = mutableListOf<String>()
                db.readableDatabase.rawQuery(
                    "SELECT submission_id, before_photo_path, after_photo_path FROM hydration_submissions WHERE upload_status = 'UPLOADING'",
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        val subId = c.getString(0).orEmpty()
                        val beforePath = c.getString(1).orEmpty()
                        val afterPath = c.getString(2).orEmpty()
                        val beforeOk = beforePath.isNotBlank() && File(beforePath).let { it.isFile && it.length() > 0L }
                        val afterOk = afterPath.isBlank() || File(afterPath).let { it.isFile && it.length() > 0L }
                        if (subId.isNotBlank() && (!beforeOk || !afterOk)) {
                            stuckIds.add(subId)
                        }
                    }
                }
                for (subId in stuckIds) {
                    val hydCv = ContentValues().apply {
                        put("upload_status", UploadFailureKind.MISSING_LOCAL_FILE.name)
                        put("status", "NEEDS_REVIEW")
                        put("updated_at", nowMs.toString())
                    }
                    repaired += wdb.update("hydration_submissions", hydCv, "submission_id = ?", arrayOf(subId))
                    val qCv = ContentValues().apply {
                        put("state", States.UPLOAD_RETRY_PENDING)
                        put("failure_kind", UploadFailureKind.MISSING_LOCAL_FILE.name)
                        put("last_upload_error", "FAILED: ${ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE}")
                        put("retry_required", 1)
                        put("next_retry_at_ms", 0L)
                        put("updated_at", nowIso)
                    }
                    wdb.update(TABLE_NAME, qCv, "submission_id = ? AND TRIM(server_acknowledgement) = ''", arrayOf(subId))
                }
            }
        }
        return repaired
    }

    fun processPendingQueueBlocking(context: Context) {
        if (!processingActive.compareAndSet(false, true)) return
        val app = context.applicationContext
        try {
            reconcileContradictoryAndStuckRows(app)
            checkAndMarkStalledTransfers(app)
            val pending = getPendingRecords(app)
            if (pending.isEmpty()) return

            val now = System.currentTimeMillis()
            for (record in pending) {
                if (record.state in States.NEEDS_UPLOAD_STATES &&
                    shouldAutoRetryInBackground(record) &&
                    record.nextRetryAtMs <= now
                ) {
                    processSubmissionLocked(app, record.submissionId)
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
     * Authoritative per-`submissionId` serialized upload + server-ack execution.
     * Shared by both foreground fast-path callers (Wake-Up) and [EvidenceUploadWorker].
     */
    fun processSubmissionLocked(context: Context, submissionId: String): Boolean {
        val app = context.applicationContext
        return EvidencePipelineRepository.withSubmissionLockBlocking(submissionId) {
            processSubmissionAlreadyLocked(app, submissionId)
        }
    }

    internal fun processSubmissionAlreadyLocked(context: Context, submissionId: String): Boolean {
        val app = context.applicationContext
        val latest = getSubmissionRecord(app, submissionId) ?: return false
        if (isUploadConfirmed(latest)) return true
        if (latest.state !in States.NEEDS_UPLOAD_STATES) return false
        if (latest.retryRequired || !shouldAutoRetryInBackground(latest)) return false
        uploadConcurrencyLimiter.acquire()
        return try {
            executeResumableUploadForRecord(app, latest)
        } finally {
            uploadConcurrencyLimiter.release()
        }
    }

    private fun resolveActiveProvider(context: Context, record: QueuedUploadRecord, overrideProvider: UploadProvider?): UploadProvider {
        if (overrideProvider != null && overrideProvider != UploadProvider.NONE) return overrideProvider
        val latest = getSubmissionRecord(context, record.submissionId) ?: record
        return runCatching {
            if (latest.uploadProvider.isNotBlank()) UploadProvider.valueOf(latest.uploadProvider) else UploadProvider.NONE
        }.getOrDefault(UploadProvider.NONE)
    }

    private fun recordPermanentFailure(
        context: Context,
        record: QueuedUploadRecord,
        kind: UploadFailureKind,
        rawMessage: String,
        stage: PipelineStage,
        activeProvider: UploadProvider? = null
    ): QueuedUploadRecord? {
        val userMsg = ImageUploadTelemetry.formatUserFacingError(rawMessage).ifBlank { rawMessage }
        val storedError = "FAILED: ${kind.name}: $userMsg"
        val resolvedProvider = resolveActiveProvider(context, record, activeProvider)
        EvidencePipelineRepository.transitionStage(context, record.submissionId, stage, StageStatus.FAILED, error = userMsg)
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = record.submissionId,
            provider = resolvedProvider,
            firestoreOpState = if (resolvedProvider == UploadProvider.FIRESTORE_INLINE) FirestoreWriteOpState.FAILED else FirestoreWriteOpState.IDLE
        )
        return updateRecordFields(
            context = context,
            submissionId = record.submissionId,
            state = States.UPLOAD_RETRY_PENDING,
            lastError = storedError,
            lastProgressAtMs = System.currentTimeMillis(),
            analysisStage = stage.toLegacyAnalysisStage().name,
            failureKind = kind,
            retryRequired = true,
            nextRetryAtMs = 0L,
            pipelineStage = stage
        )
    }

    private fun recordTransientFailure(
        context: Context,
        record: QueuedUploadRecord,
        kind: UploadFailureKind,
        rawMessage: String,
        stage: PipelineStage,
        activeProvider: UploadProvider? = null
    ): QueuedUploadRecord? {
        val resolvedProvider = resolveActiveProvider(context, record, activeProvider)
        if (kind == UploadFailureKind.NETWORK_UNAVAILABLE) {
            EvidencePipelineRepository.transitionStage(context, record.submissionId, stage, StageStatus.PENDING, error = ImageUploadTelemetry.MSG_NETWORK_UNAVAILABLE)
            EvidencePipelineRepository.updateTransportProgress(
                context = context,
                submissionId = record.submissionId,
                provider = resolvedProvider,
                firestoreOpState = FirestoreWriteOpState.IDLE
            )
            return updateRecordFields(
                context = context,
                submissionId = record.submissionId,
                state = States.UPLOAD_PAUSED,
                lastError = "QUEUED_OFFLINE: ${ImageUploadTelemetry.MSG_NETWORK_UNAVAILABLE}",
                lastProgressAtMs = System.currentTimeMillis(),
                analysisStage = stage.toLegacyAnalysisStage().name,
                failureKind = UploadFailureKind.NETWORK_UNAVAILABLE,
                retryRequired = false,
                nextRetryAtMs = 0L,
                pipelineStage = stage
            )
        }

        val latest = getSubmissionRecord(context, record.submissionId) ?: record
        val nextRetry = latest.retryCount + 1
        val exhausted = nextRetry >= ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED
        val nextRetryAt = if (exhausted) 0L else System.currentTimeMillis() + ImageUploadTelemetry.computeBackoffWithJitterMs(nextRetry, latest.submissionId)
        val userMsg = ImageUploadTelemetry.formatUserFacingError(rawMessage).ifBlank { rawMessage }
        val prefix = if (exhausted) "FAILED: " else "${kind.name}: "

        EvidencePipelineRepository.transitionStage(
            context = context,
            submissionId = latest.submissionId,
            stage = stage,
            status = if (exhausted) StageStatus.RETRY_REQUIRED else StageStatus.FAILED,
            error = userMsg,
            incrementRetry = true
        )
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = latest.submissionId,
            provider = resolvedProvider,
            firestoreOpState = if (resolvedProvider == UploadProvider.FIRESTORE_INLINE) FirestoreWriteOpState.FAILED else FirestoreWriteOpState.IDLE
        )
        val updated = updateRecordFields(
            context = context,
            submissionId = latest.submissionId,
            state = if (exhausted || kind != UploadFailureKind.SERVER_UNREACHABLE) States.UPLOAD_RETRY_PENDING else States.UPLOAD_PAUSED,
            retryCount = nextRetry,
            lastError = "$prefix$userMsg",
            lastProgressAtMs = System.currentTimeMillis(),
            analysisStage = stage.toLegacyAnalysisStage().name,
            failureKind = kind,
            retryRequired = exhausted,
            nextRetryAtMs = nextRetryAt,
            pipelineStage = stage
        )
        if (exhausted) {
            ProofNotificationHelper.notifyRetryableFailure(context, latest.submissionId)
        }
        return updated
    }

    private fun executeResumableUploadForRecord(context: Context, record: QueuedUploadRecord): Boolean {
        val db = StrictRecordsLocalDb.getInstance(context)
        EvidencePipelineRepository.initSevenStages(db, record.submissionId)
        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.PREPARING_EVIDENCE, StageStatus.IN_PROGRESS)

        // Stage 1: Validate local file + image header + SHA-256
        val file = File(record.evidenceFileReference)
        if (!file.exists()) {
            recordPermanentFailure(context, record, UploadFailureKind.MISSING_LOCAL_FILE, ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE, PipelineStage.PREPARING_EVIDENCE)
            return false
        }
        if (file.length() <= 0L) {
            recordPermanentFailure(context, record, UploadFailureKind.INVALID_EVIDENCE, ImageUploadTelemetry.MSG_INVALID_EVIDENCE, PipelineStage.PREPARING_EVIDENCE)
            return false
        }
        val fileBytes = runCatching { file.readBytes() }.getOrElse {
            recordPermanentFailure(context, record, UploadFailureKind.INVALID_EVIDENCE, ImageUploadTelemetry.MSG_INVALID_EVIDENCE, PipelineStage.PREPARING_EVIDENCE)
            return false
        }
        if (!FirestoreInlineEvidenceCodec.isValidImageHeader(fileBytes) || !FirestoreInlineEvidenceCodec.isSupportedMimeType(record.mimeType)) {
            recordPermanentFailure(context, record, UploadFailureKind.INVALID_EVIDENCE, ImageUploadTelemetry.MSG_INVALID_EVIDENCE, PipelineStage.PREPARING_EVIDENCE)
            return false
        }
        val computedSha = FirestoreInlineEvidenceCodec.sha256Hex(fileBytes)
        val recordedSha = record.originalSha256.ifBlank { record.sha256Checksum }
        if (recordedSha.isNotBlank() && !computedSha.equals(recordedSha, ignoreCase = true)) {
            recordPermanentFailure(context, record, UploadFailureKind.CHECKSUM_MISMATCH, ImageUploadTelemetry.MSG_CHECKSUM_MISMATCH, PipelineStage.PREPARING_EVIDENCE)
            return false
        }

        // Route HEALTH screenshots through dedicated Mi Fitness / Sweatcoin uploader
        if (record.taskType.equals("HEALTH", ignoreCase = true)) {
            if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)) {
                recordTransientFailure(context, record, UploadFailureKind.NETWORK_UNAVAILABLE, ImageUploadTelemetry.MSG_NETWORK_UNAVAILABLE, PipelineStage.PREPARING_EVIDENCE)
                return false
            }
            EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.PREPARING_EVIDENCE, StageStatus.COMPLETED)
            EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.IN_PROGRESS)
            val outcome = HealthCaptureUploadManager.uploadQueuedRecord(context, record)
            if (outcome.success) {
                val ackIso = db.nowIso()
                val ackMs = System.currentTimeMillis()
                val ackStr = if (outcome.syncedViaCloud) "firebase_health_synced" else outcome.receiptId.ifBlank { "health_endpoint_uploaded" }
                EvidencePipelineRepository.recordServerAcknowledgement(
                    context = context,
                    submissionId = record.submissionId,
                    ackString = ackStr,
                    ackIso = ackIso,
                    ackMs = ackMs
                )
                updateRecordFields(
                    context = context,
                    submissionId = record.submissionId,
                    state = States.COMPLETED,
                    uploadOffset = file.length(),
                    serverAck = ackStr,
                    aiValidationStatus = "UPLOADED",
                    lastError = "",
                    lastProgressAtMs = ackMs,
                    analysisStage = AnalysisStage.COMPLETED.name,
                    failureKind = UploadFailureKind.NONE,
                    retryRequired = false,
                    pipelineStage = PipelineStage.SAVING_RESULTS_AND_SYNCING
                )
                EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.QUEUEING_AI_ANALYSIS, StageStatus.SKIPPED)
                EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.RUNNING_AI_ANALYSIS, StageStatus.SKIPPED)
                EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.SAVING_RESULTS_AND_SYNCING, StageStatus.COMPLETED)
                return true
            }
            val cloudFallbackEligible = FirebaseConfig.isCloudSyncEnabled(context) &&
                FirebaseAuthManager.isSignedIn(context)
            if (!cloudFallbackEligible) {
                val failKind = ImageUploadTelemetry.classifyUploadError(outcome.error.orEmpty())
                recordTransientFailure(context, record, failKind, outcome.error ?: "Health upload retry pending", PipelineStage.UPLOADING_WRITING_EVIDENCE)
                return false
            }
            // Fall through to Cloud Storage -> Firestore Inline upload so HEALTH captures reconcile even when LAN PC is offline
        }

        // Network check
        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)) {
            recordTransientFailure(context, record, UploadFailureKind.NETWORK_UNAVAILABLE, ImageUploadTelemetry.MSG_NETWORK_UNAVAILABLE, PipelineStage.PREPARING_EVIDENCE)
            postUploadStatusNotification(
                context,
                record.submissionId,
                "UPLOAD PAUSED – WAITING FOR NETWORK",
                "Proof is safely stored on your phone and will upload automatically when connection returns."
            )
            return false
        }

        if (FirebaseConfig.isCloudSyncEnabled(context)) {
            // Auth check & force refresh if needed
            if (!FirebaseAuthManager.isSignedIn(context)) {
                if (!SupabaseConfig.isLegacyFallbackEnabled(context)) {
                    recordPermanentFailure(context, record, UploadFailureKind.AUTH_ERROR, ImageUploadTelemetry.MSG_AUTH_FALLBACK, PipelineStage.PREPARING_EVIDENCE)
                    return false
                }
            } else {
                val idToken = FirebaseAuthManager.ensureValidIdToken(context, forceRefresh = false)
                    ?: FirebaseAuthManager.ensureValidIdToken(context, forceRefresh = true)
                if (idToken.isNullOrBlank()) {
                    recordPermanentFailure(context, record, UploadFailureKind.AUTH_ERROR, ImageUploadTelemetry.MSG_AUTH_FALLBACK, PipelineStage.PREPARING_EVIDENCE)
                    return false
                }

                EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.PREPARING_EVIDENCE, StageStatus.COMPLETED)

                // Step 2 (Idempotency): Check remote Firestore server state BEFORE writing
                val uid = FirebaseAuthManager.currentUserId(context).trim()
                val stableEvId = record.evidenceId.ifBlank { "ev_${record.submissionId}" }
                val existingRemote = FirebaseFirestoreSyncEngine.checkRemoteEvidenceExistsOnServer(
                    context = context,
                    submissionId = record.submissionId,
                    expectedEvidenceId = stableEvId,
                    expectedUid = uid,
                    expectedOriginalSha256 = computedSha
                )
                if (existingRemote.verified) {
                    val ackPrefix = if (existingRemote.storagePath.startsWith("firestore_inline/")) "firestore_ack" else "storage_ack"
                    val ackStr = "$ackPrefix:${existingRemote.workspaceId}:${existingRemote.docId}:${existingRemote.acknowledgedAtMs}"
                    val usedProvider = if (existingRemote.storagePath.startsWith("firestore_inline/")) UploadProvider.FIRESTORE_INLINE else UploadProvider.CLOUD_STORAGE
                    EvidencePipelineRepository.updateTransportProgress(
                        context = context,
                        submissionId = record.submissionId,
                        provider = usedProvider,
                        bytesTransferred = file.length(),
                        totalBytes = file.length(),
                        firestoreOpState = FirestoreWriteOpState.COMMIT_ACKNOWLEDGED,
                        syncFidelity = existingRemote.syncFidelity.ifBlank { FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL },
                        fullOriginalUploaded = existingRemote.syncFidelity != FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW,
                        firestoreDocRef = existingRemote.docPath
                    )
                    EvidencePipelineRepository.recordServerAcknowledgement(
                        context = context,
                        submissionId = record.submissionId,
                        ackString = ackStr,
                        ackIso = existingRemote.acknowledgedAtIso,
                        ackMs = existingRemote.acknowledgedAtMs,
                        syncFidelity = existingRemote.syncFidelity,
                        firestoreDocRef = existingRemote.docPath,
                        storagePath = existingRemote.storagePath
                    )
                    updateRecordFields(
                        context = context,
                        submissionId = record.submissionId,
                        state = States.AI_VALIDATION_PENDING,
                        uploadOffset = file.length(),
                        serverAck = ackStr,
                        aiValidationStatus = "AI_VALIDATION_PENDING",
                        lastError = "",
                        lastProgressAtMs = System.currentTimeMillis(),
                        analysisStage = AnalysisStage.GEMMA_GEMINI_ANALYSIS.name,
                        failureKind = UploadFailureKind.NONE,
                        retryRequired = false,
                        pipelineStage = PipelineStage.QUEUEING_AI_ANALYSIS
                    )
                    return true
                }

                // Step 3: Single-pass Cloud Storage attempt -> single-pass Firestore Inline Fallback
                // If a previous pass already routed to FIRESTORE_INLINE, skip redundant Cloud Storage retries.
                var fallbackAttemptedInPass = false
                val priorInlineOnly = record.uploadProvider == UploadProvider.FIRESTORE_INLINE.name
                val bucketCircuitOpen = FirebaseStorageClient.isStorageBucketCircuitOpen(context)
                val bucketConfigured = FirebaseConfig.getStorageBucket(context).isNotBlank() && !priorInlineOnly && !bucketCircuitOpen
                if (bucketConfigured) {
                    EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.IN_PROGRESS)
                    EvidencePipelineRepository.updateTransportProgress(
                        context = context,
                        submissionId = record.submissionId,
                        provider = UploadProvider.CLOUD_STORAGE,
                        bytesTransferred = record.uploadOffset.coerceIn(0L, file.length()),
                        totalBytes = file.length(),
                        firestoreOpState = FirestoreWriteOpState.IDLE,
                        lastRequestAtMs = System.currentTimeMillis()
                    )
                    updateRecordFields(
                        context = context,
                        submissionId = record.submissionId,
                        state = States.UPLOADING,
                        uploadOffset = record.uploadOffset.coerceIn(0L, file.length()),
                        lastError = "CONNECTING: Connecting to secure evidence storage",
                        lastProgressAtMs = System.currentTimeMillis(),
                        analysisStage = AnalysisStage.UPLOADING_IMAGES.name,
                        failureKind = UploadFailureKind.NONE,
                        retryRequired = false,
                        pipelineStage = PipelineStage.UPLOADING_WRITING_EVIDENCE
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
                            val safeOffset = bytesTransferred.coerceIn(0L, safeTotal)
                            val now = System.currentTimeMillis()
                            val percentChanged = safeTotal > 0L &&
                                (safeOffset * 100L / safeTotal) != (lastPersistedOffset.coerceAtLeast(0L) * 100L / safeTotal)
                            if (safeOffset == safeTotal || percentChanged || now - lastPersistedAtMs >= 750L) {
                                EvidencePipelineRepository.updateTransportProgress(
                                    context = context,
                                    submissionId = record.submissionId,
                                    provider = UploadProvider.CLOUD_STORAGE,
                                    bytesTransferred = safeOffset,
                                    totalBytes = safeTotal
                                )
                                updateRecordFields(
                                    context = context,
                                    submissionId = record.submissionId,
                                    state = States.UPLOADING,
                                    uploadOffset = safeOffset,
                                    lastError = if (safeOffset > 0L) "" else "CONNECTING: Connecting to secure evidence storage",
                                    lastProgressAtMs = now,
                                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name,
                                    pipelineStage = PipelineStage.UPLOADING_WRITING_EVIDENCE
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
                        return finalizeCloudStorageUploadAndVerifyAck(context, db, record, file, computedSha, storageRes)
                    }

                    val failureKind = if (storageRes.failureKind != UploadFailureKind.NONE) {
                        storageRes.failureKind
                    } else {
                        ImageUploadTelemetry.classifyUploadError(storageRes.error)
                    }

                    // Permanent non-fallback errors: fail immediately
                    if (failureKind == UploadFailureKind.AUTH_ERROR ||
                        failureKind == UploadFailureKind.INVALID_EVIDENCE ||
                        failureKind == UploadFailureKind.MISSING_LOCAL_FILE ||
                        failureKind == UploadFailureKind.CHECKSUM_MISMATCH
                    ) {
                        recordPermanentFailure(context, record, failureKind, storageRes.error, PipelineStage.UPLOADING_WRITING_EVIDENCE, UploadProvider.CLOUD_STORAGE)
                        return false
                    }

                    val eligibleForInlineFallback = !fallbackAttemptedInPass && (
                        failureKind == UploadFailureKind.STORAGE_BUCKET_UNAVAILABLE ||
                            ((failureKind == UploadFailureKind.SERVER_UNREACHABLE || failureKind == UploadFailureKind.TRANSFER_ERROR) &&
                                (storageRes.error.contains("404") ||
                                    storageRes.error.contains("bucket", ignoreCase = true) ||
                                    storageRes.error.contains("spark", ignoreCase = true) ||
                                    storageRes.error.contains("object does not exist", ignoreCase = true)))
                        )

                    if (eligibleForInlineFallback) {
                        fallbackAttemptedInPass = true
                        FirebaseStorageClient.markStorageBucketUnavailable(context, storageRes.error)
                        return tryFirestoreInlineFallback(context, record, file, computedSha)
                    }

                    // Never fall through to legacy LAN proxy when Cloud Sync is enabled & signed in
                    recordTransientFailure(context, record, failureKind, storageRes.error, PipelineStage.UPLOADING_WRITING_EVIDENCE, UploadProvider.CLOUD_STORAGE)
                    return false
                } else {
                    fallbackAttemptedInPass = true
                    return tryFirestoreInlineFallback(context, record, file, computedSha)
                }
            }
        }

        if (!SupabaseConfig.isLegacyFallbackEnabled(context)) {
            recordTransientFailure(context, record, UploadFailureKind.SERVER_UNREACHABLE, ImageUploadTelemetry.MSG_SERVER_UNREACHABLE, PipelineStage.UPLOADING_WRITING_EVIDENCE)
            return false
        }

        // Legacy LAN proxy fallback (only when Cloud Sync disabled/unsigned & legacy fallback enabled)
        return executeLegacyLanChunkedUpload(context, record, file)
    }

    private fun finalizeCloudStorageUploadAndVerifyAck(
        context: Context,
        db: StrictRecordsLocalDb,
        record: QueuedUploadRecord,
        file: File,
        computedSha: String,
        storageRes: FirebaseStorageClient.UploadResult
    ): Boolean {
        val stableEvId = record.evidenceId.ifBlank { "ev_${record.submissionId}" }
        val uid = FirebaseAuthManager.currentUserId(context).trim()
        val wsId = FirebaseConfig.getWorkspaceId(context)
        val nowIso = db.nowIso()
        val nowMs = System.currentTimeMillis()
        val deviceId = db.getDeviceRegistration()?.optString("device_id").orEmpty().ifBlank { "android_local" }

        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.COMPLETED)
        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.WAITING_FOR_BACKEND_ACK, StageStatus.IN_PROGRESS)
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = record.submissionId,
            provider = UploadProvider.CLOUD_STORAGE,
            bytesTransferred = file.length(),
            totalBytes = file.length(),
            firestoreOpState = FirestoreWriteOpState.WRITING_EVIDENCE,
            syncFidelity = "",
            fullOriginalUploaded = false,
            storageMode = "cloud_storage",
            payloadFormat = "BINARY_OBJECT",
            originalByteSize = file.length(),
            storedByteSize = file.length(),
            originalSha256 = computedSha,
            transformationType = FirestoreInlineEvidenceCodec.TRANSFORMATION_NONE,
            lastRequestAtMs = nowMs
        )

        val docFields = linkedMapOf<String, Any?>(
            "entity_table" to "evidence",
            "entity_key" to FirebaseFirestoreSyncEngine.sanitizeDocumentId(record.submissionId),
            "source_device_id" to deviceId,
            "owner_uid" to uid,
            "user_id" to wsId,
            "workspace_id" to wsId,
            "is_deleted" to false,
            "server_version_ms" to nowMs,
            "updated_at" to nowIso,
            "created_at" to record.createdAt.ifBlank { nowIso },
            "evidence_id" to stableEvId,
            "submission_id" to record.submissionId,
            "batch_id" to record.batchId.ifBlank { record.submissionId },
            "activity_id" to record.activityId,
            "session_id" to record.sessionId,
            "task_category" to record.category.ifBlank { record.taskType },
            "task_type" to record.taskType,
            "evidence_type" to record.taskType,
            "evidence_date" to record.date,
            "date" to record.date,
            "capture_timestamp" to record.createdAt.ifBlank { nowIso },
            "timezone" to TimeZone.getDefault().id,
            "upload_provider" to UploadProvider.CLOUD_STORAGE.name,
            "storage_mode" to "cloud_storage",
            "sync_fidelity" to FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            "payload_format" to "BINARY_OBJECT",
            "storage_path" to storageRes.storagePath,
            "download_url" to storageRes.downloadUrl,
            "file_name" to record.fileName,
            "mime_type" to record.mimeType,
            "original_byte_size" to file.length(),
            "stored_byte_size" to file.length(),
            "file_size_bytes" to file.length(),
            "original_sha256" to computedSha,
            "sha256_checksum" to computedSha,
            "sha256_hash" to computedSha,
            "transformation_type" to FirestoreInlineEvidenceCodec.TRANSFORMATION_NONE,
            "validation_status" to "SUBMITTED_PENDING_EVALUATION",
            "ai_validation_status" to "AI_VALIDATION_PENDING"
        )
        if (record.direction.isNotBlank()) {
            docFields["direction"] = record.direction
            docFields["challenge_direction"] = record.direction
        }

        val writeRes = FirebaseFirestoreSyncEngine.writeEvidenceDocumentDirect(context, record.submissionId, docFields, timeoutSeconds = 25L)
        if (!writeRes.success) {
            if (ImageUploadTelemetry.isPermanentFailure(writeRes.failureKind)) {
                recordPermanentFailure(context, record, writeRes.failureKind, writeRes.error, PipelineStage.WAITING_FOR_BACKEND_ACK)
            } else {
                recordTransientFailure(context, record, writeRes.failureKind, writeRes.error, PipelineStage.WAITING_FOR_BACKEND_ACK)
            }
            return false
        }

        // Stage 4: Verify Cloud Storage object metadata + Source.SERVER Firestore doc
        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.WAITING_FOR_BACKEND_ACK, StageStatus.COMPLETED)
        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.VERIFYING_EVIDENCE_INTEGRITY, StageStatus.IN_PROGRESS)

        val storageMeta = FirebaseStorageClient.fetchObjectMetadata(context, storageRes.storagePath, timeoutSeconds = 12L)
        if (!storageMeta.exists || storageMeta.sizeBytes != file.length()) {
            recordTransientFailure(
                context,
                record,
                if (storageMeta.failureKind != UploadFailureKind.NONE) storageMeta.failureKind else UploadFailureKind.CHECKSUM_MISMATCH,
                storageMeta.error.ifBlank { "Cloud Storage metadata size verification failed" },
                PipelineStage.VERIFYING_EVIDENCE_INTEGRITY
            )
            return false
        }
        if (storageMeta.md5Hash.isNotBlank()) {
            val localMd5 = FirestoreInlineEvidenceCodec.md5Base64(file.readBytes())
            if (!storageMeta.md5Hash.equals(localMd5, ignoreCase = false)) {
                recordPermanentFailure(context, record, UploadFailureKind.CHECKSUM_MISMATCH, ImageUploadTelemetry.MSG_CHECKSUM_MISMATCH, PipelineStage.VERIFYING_EVIDENCE_INTEGRITY)
                return false
            }
        }

        val ackRes = FirebaseFirestoreSyncEngine.verifyEvidenceDocumentOnServer(
            context = context,
            submissionId = record.submissionId,
            expectedEvidenceId = stableEvId,
            expectedUid = uid,
            expectedOriginalSha256 = computedSha,
            expectedOriginalSize = file.length(),
            expectInlinePayload = false,
            expectedStoragePath = storageRes.storagePath,
            timeoutSeconds = 12L
        )
        if (!ackRes.verified) {
            if (ImageUploadTelemetry.isPermanentFailure(ackRes.failureKind)) {
                recordPermanentFailure(context, record, ackRes.failureKind, ackRes.error, PipelineStage.VERIFYING_EVIDENCE_INTEGRITY)
            } else {
                recordTransientFailure(context, record, ackRes.failureKind, ackRes.error, PipelineStage.VERIFYING_EVIDENCE_INTEGRITY)
            }
            return false
        }

        val ackStr = "storage_ack:${ackRes.workspaceId}:${ackRes.docId}:${ackRes.acknowledgedAtMs}"
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = record.submissionId,
            provider = UploadProvider.CLOUD_STORAGE,
            bytesTransferred = file.length(),
            totalBytes = file.length(),
            firestoreOpState = FirestoreWriteOpState.COMMIT_ACKNOWLEDGED,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            fullOriginalUploaded = true,
            firestoreDocRef = ackRes.docPath
        )
        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = record.submissionId,
            ackString = ackStr,
            ackIso = ackRes.acknowledgedAtIso,
            ackMs = ackRes.acknowledgedAtMs,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            firestoreDocRef = ackRes.docPath,
            storagePath = storageRes.storagePath
        )
        val isHealthTask = record.taskType.equals("HEALTH", ignoreCase = true)
        updateRecordFields(
            context = context,
            submissionId = record.submissionId,
            state = if (isHealthTask) States.COMPLETED else States.AI_VALIDATION_PENDING,
            uploadOffset = file.length(),
            serverAck = ackStr,
            aiValidationStatus = if (isHealthTask) "UPLOADED" else "AI_VALIDATION_PENDING",
            pointsTxStatus = if (isHealthTask) "ZERO_POINTS_COMMITTED" else record.pointsTransactionStatus,
            lastError = "",
            lastProgressAtMs = System.currentTimeMillis(),
            analysisStage = if (isHealthTask) AnalysisStage.COMPLETED.name else AnalysisStage.GEMMA_GEMINI_ANALYSIS.name,
            failureKind = UploadFailureKind.NONE,
            retryRequired = false,
            pipelineStage = if (isHealthTask) PipelineStage.SAVING_RESULTS_AND_SYNCING else PipelineStage.QUEUEING_AI_ANALYSIS
        )
        if (isHealthTask) {
            EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.QUEUEING_AI_ANALYSIS, StageStatus.SKIPPED)
            EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.RUNNING_AI_ANALYSIS, StageStatus.SKIPPED)
            EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.SAVING_RESULTS_AND_SYNCING, StageStatus.COMPLETED)
            runCatching { HealthCaptureUploadManager.markHealthSidecarSyncedFromQueue(context, record, ackStr) }
        }
        EvidenceProcessingManager.notifyProgress(
            record.submissionId,
            EvidenceProcessingManager.Stages.STAGE_4_START_AI_VALIDATION,
            States.AI_VALIDATION_PENDING,
            file.length(),
            file.length(),
            "Uploaded · server receipt verified"
        )
        ProofNotificationHelper.notifyUploaded(context, record.submissionId, "Gemini")
        return true
    }

    /**
     * Single-pass Firestore small-evidence inline fallback (R1, R2, R3, R5).
     * Never loops back to Cloud Storage or LAN proxy on failure.
     */
    private fun tryFirestoreInlineFallback(
        context: Context,
        record: QueuedUploadRecord,
        file: File,
        precomputedSha256: String = ""
    ): Boolean {
        val db = StrictRecordsLocalDb.getInstance(context)
        val fileBytes = runCatching { file.readBytes() }.getOrElse {
            recordPermanentFailure(context, record, UploadFailureKind.MISSING_LOCAL_FILE, ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE, PipelineStage.PREPARING_EVIDENCE)
            return false
        }
        val encodeRes = FirestoreInlineEvidenceCodec.encodeForInlineFallback(
            originalBytes = fileBytes,
            mimeType = record.mimeType,
            allowDerivativePreview = record.allowDerivativePreview
        )
        val encoded = encodeRes.payload
        if (!encodeRes.success || encoded == null) {
            recordPermanentFailure(context, record, encodeRes.failureKind, encodeRes.error, PipelineStage.UPLOADING_WRITING_EVIDENCE, UploadProvider.FIRESTORE_INLINE)
            return false
        }

        val uid = FirebaseAuthManager.currentUserId(context).trim()
        if (uid.isBlank()) {
            recordPermanentFailure(context, record, UploadFailureKind.AUTH_ERROR, ImageUploadTelemetry.MSG_AUTH_FALLBACK, PipelineStage.UPLOADING_WRITING_EVIDENCE, UploadProvider.FIRESTORE_INLINE)
            return false
        }
        val wsId = FirebaseConfig.getWorkspaceId(context)
        val deviceId = db.getDeviceRegistration()?.optString("device_id").orEmpty().ifBlank { "android_local" }
        val stableEvidenceId = record.evidenceId.ifBlank { "ev_${record.submissionId}" }
        val nowIso = db.nowIso()
        val nowMs = System.currentTimeMillis()
        val tzId = TimeZone.getDefault().id.ifBlank { "Asia/Kolkata" }

        val canonicalDoc = FirestoreInlineEvidenceCodec.buildCanonicalFirestoreDocument(
            workspaceId = wsId,
            ownerUid = uid,
            deviceId = deviceId,
            submissionId = record.submissionId,
            evidenceId = stableEvidenceId,
            batchId = record.batchId.ifBlank { record.submissionId },
            activityId = record.activityId,
            sessionId = record.sessionId,
            taskCategory = record.category.ifBlank { record.taskType },
            taskType = record.taskType,
            direction = record.direction,
            date = record.date.ifBlank { db.nowDate() },
            captureTimestampIso = record.createdAt.ifBlank { nowIso },
            timezone = tzId,
            fileName = record.fileName,
            mimeType = record.mimeType.ifBlank { "image/jpeg" },
            encoded = encoded,
            nowIso = nowIso,
            nowMs = nowMs
        )

        // Metadata-only mode: keep original photo locally, do not upload image bytes/base64 to Firestore.
        // Only JSON/text content, scores, status, and SHA-256 metadata are synced to Firestore.
        canonicalDoc.remove("inline_payload_b64")
        canonicalDoc.remove("inline_preview_b64")
        canonicalDoc.remove("derivative_sha256")
        canonicalDoc.remove("sync_fidelity")
        canonicalDoc["storage_path"] = ""
        canonicalDoc["storage_mode"] = "metadata_only"
        canonicalDoc["payload_format"] = "json_metadata_only"
        canonicalDoc["upload_provider"] = "LOCAL_ONLY_METADATA"

        val budgetProbe = LinkedHashMap(canonicalDoc).apply {
            put("server_updated_at", "2026-12-16T00:00:00Z")
        }
        val (budgetOk, budgetErr) = FirestoreInlineEvidenceCodec.validateFirestoreDocumentBudget(budgetProbe)
        if (!budgetOk) {
            recordPermanentFailure(context, record, UploadFailureKind.OVERSIZED_DOCUMENT, budgetErr, PipelineStage.UPLOADING_WRITING_EVIDENCE, UploadProvider.FIRESTORE_INLINE)
            return false
        }

        // Stage 2: Persist provider = FIRESTORE_INLINE, keep syncFidelity/fullOriginalUploaded empty/false until server ack succeeds
        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.IN_PROGRESS)
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = record.submissionId,
            provider = UploadProvider.FIRESTORE_INLINE,
            bytesTransferred = 0L,
            totalBytes = fileBytes.size.toLong(),
            firestoreOpState = FirestoreWriteOpState.WRITING_EVIDENCE,
            syncFidelity = "",
            fullOriginalUploaded = false,
            storageMode = encoded.storageMode,
            payloadFormat = encoded.payloadFormat,
            originalByteSize = encoded.originalByteSize,
            storedByteSize = encoded.storedByteSize,
            originalSha256 = encoded.originalSha256,
            derivativeSha256 = encoded.derivativeSha256.orEmpty(),
            transformationType = encoded.transformationType,
            lastRequestAtMs = nowMs
        )
        updateRecordFields(
            context = context,
            submissionId = record.submissionId,
            state = States.UPLOADING,
            lastError = "",
            lastProgressAtMs = nowMs,
            analysisStage = AnalysisStage.UPLOADING_IMAGES.name,
            pipelineStage = PipelineStage.UPLOADING_WRITING_EVIDENCE
        )

        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = record.submissionId,
            provider = UploadProvider.FIRESTORE_INLINE,
            firestoreOpState = FirestoreWriteOpState.WAITING_FOR_COMMIT
        )

        val writeRes = FirebaseFirestoreSyncEngine.writeEvidenceDocumentDirect(
            context = context,
            submissionId = record.submissionId,
            docFields = canonicalDoc,
            timeoutSeconds = 25L
        )
        if (!writeRes.success) {
            if (ImageUploadTelemetry.isPermanentFailure(writeRes.failureKind)) {
                recordPermanentFailure(context, record, writeRes.failureKind, writeRes.error, PipelineStage.UPLOADING_WRITING_EVIDENCE, UploadProvider.FIRESTORE_INLINE)
            } else {
                recordTransientFailure(context, record, writeRes.failureKind, writeRes.error, PipelineStage.UPLOADING_WRITING_EVIDENCE, UploadProvider.FIRESTORE_INLINE)
            }
            return false
        }

        // Stage 3 & Stage 4: Mandatory Source.SERVER read-back + payload SHA-256 verification
        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.COMPLETED)
        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.WAITING_FOR_BACKEND_ACK, StageStatus.IN_PROGRESS)
        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.VERIFYING_EVIDENCE_INTEGRITY, StageStatus.IN_PROGRESS)

        val ackRes = FirebaseFirestoreSyncEngine.verifyEvidenceDocumentOnServer(
            context = context,
            submissionId = record.submissionId,
            expectedEvidenceId = stableEvidenceId,
            expectedUid = uid,
            expectedOriginalSha256 = encoded.originalSha256,
            expectedOriginalSize = encoded.originalByteSize,
            expectedDerivativeSha256 = encoded.derivativeSha256,
            expectInlinePayload = false,
            timeoutSeconds = 12L
        )
        if (!ackRes.verified) {
            val failStage = if (ackRes.failureKind == UploadFailureKind.CHECKSUM_MISMATCH) {
                PipelineStage.VERIFYING_EVIDENCE_INTEGRITY
            } else {
                PipelineStage.WAITING_FOR_BACKEND_ACK
            }
            if (ImageUploadTelemetry.isPermanentFailure(ackRes.failureKind)) {
                recordPermanentFailure(context, record, ackRes.failureKind, ackRes.error, failStage, UploadProvider.FIRESTORE_INLINE)
            } else {
                recordTransientFailure(context, record, ackRes.failureKind, ackRes.error, failStage, UploadProvider.FIRESTORE_INLINE)
            }
            return false
        }

        val ackStr = "firestore_ack:${ackRes.workspaceId}:${ackRes.docId}:${ackRes.acknowledgedAtMs}"
        val committedOffset = if (encoded.fullOriginalUploaded) encoded.originalByteSize else encoded.storedByteSize
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = record.submissionId,
            provider = UploadProvider.FIRESTORE_INLINE,
            bytesTransferred = committedOffset,
            totalBytes = encoded.originalByteSize,
            firestoreOpState = FirestoreWriteOpState.COMMIT_ACKNOWLEDGED,
            syncFidelity = encoded.syncFidelity,
            fullOriginalUploaded = encoded.fullOriginalUploaded,
            firestoreDocRef = ackRes.docPath
        )
        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = record.submissionId,
            ackString = ackStr,
            ackIso = ackRes.acknowledgedAtIso,
            ackMs = ackRes.acknowledgedAtMs,
            syncFidelity = encoded.syncFidelity,
            firestoreDocRef = ackRes.docPath
        )
        val isHealthTask = record.taskType.equals("HEALTH", ignoreCase = true)
        updateRecordFields(
            context = context,
            submissionId = record.submissionId,
            state = if (isHealthTask) States.COMPLETED else States.AI_VALIDATION_PENDING,
            uploadOffset = committedOffset,
            serverAck = ackStr,
            aiValidationStatus = if (isHealthTask) "UPLOADED" else "AI_VALIDATION_PENDING",
            pointsTxStatus = if (isHealthTask) "ZERO_POINTS_COMMITTED" else record.pointsTransactionStatus,
            lastError = "",
            lastProgressAtMs = System.currentTimeMillis(),
            analysisStage = if (isHealthTask) AnalysisStage.COMPLETED.name else AnalysisStage.GEMMA_GEMINI_ANALYSIS.name,
            failureKind = UploadFailureKind.NONE,
            retryRequired = false,
            pipelineStage = if (isHealthTask) PipelineStage.SAVING_RESULTS_AND_SYNCING else PipelineStage.QUEUEING_AI_ANALYSIS
        )
        if (isHealthTask) {
            EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.QUEUEING_AI_ANALYSIS, StageStatus.SKIPPED)
            EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.RUNNING_AI_ANALYSIS, StageStatus.SKIPPED)
            EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.SAVING_RESULTS_AND_SYNCING, StageStatus.COMPLETED)
            runCatching { HealthCaptureUploadManager.markHealthSidecarSyncedFromQueue(context, record, ackStr) }
        }
        EvidenceProcessingManager.notifyProgress(
            record.submissionId,
            EvidenceProcessingManager.Stages.STAGE_4_START_AI_VALIDATION,
            States.AI_VALIDATION_PENDING,
            committedOffset,
            encoded.originalByteSize,
            "Firestore commit acknowledged · starting AI analysis"
        )
        ProofNotificationHelper.notifyUploaded(context, record.submissionId, "Firestore")
        return true
    }

    private fun executeLegacyLanChunkedUpload(context: Context, record: QueuedUploadRecord, file: File): Boolean {
        val endpoints = TaufaPcBridge.getCandidateEndpoints(context)
        var workingEndpoint: String? = null
        var serverOffset = record.uploadOffset
        var lastErr = ImageUploadTelemetry.MSG_SERVER_UNREACHABLE
        var authErr: String? = null
        var anyConnectionError = endpoints.isEmpty()

        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.PREPARING_EVIDENCE, StageStatus.COMPLETED)
        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.IN_PROGRESS)
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = record.submissionId,
            provider = UploadProvider.LOCAL_PROXY,
            bytesTransferred = serverOffset,
            totalBytes = file.length(),
            lastRequestAtMs = System.currentTimeMillis()
        )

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
                if (confirmedByServer) {
                    val nowMs = System.currentTimeMillis()
                    val nowIso = StrictRecordsLocalDb.getInstance(context).nowIso()
                    EvidencePipelineRepository.recordServerAcknowledgement(context, record.submissionId, ack, nowIso, nowMs)
                    updateRecordFields(
                        context = context,
                        submissionId = record.submissionId,
                        state = serverState,
                        uploadOffset = serverOffset,
                        serverAck = ack,
                        lastError = "",
                        lastProgressAtMs = nowMs,
                        analysisStage = stage
                    )
                    return true
                }
                updateRecordFields(
                    context = context,
                    submissionId = record.submissionId,
                    state = States.UPLOADING,
                    uploadOffset = serverOffset,
                    lastError = "",
                    lastProgressAtMs = System.currentTimeMillis(),
                    analysisStage = AnalysisStage.UPLOADING_IMAGES.name
                )
                break
            } else {
                lastErr = resp?.optString("error")?.ifBlank { null } ?: res.errorMessage.ifBlank { "Init rejected by server" }
            }
        }

        if (authErr != null) {
            recordPermanentFailure(context, record, UploadFailureKind.AUTH_ERROR, authErr, PipelineStage.UPLOADING_WRITING_EVIDENCE)
            return false
        }

        if (workingEndpoint == null) {
            val kind = if (anyConnectionError) UploadFailureKind.SERVER_UNREACHABLE else ImageUploadTelemetry.classifyUploadError(lastErr)
            recordTransientFailure(context, record, kind, lastErr, PipelineStage.UPLOADING_WRITING_EVIDENCE)
            return false
        }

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
                        recordPermanentFailure(context, record, UploadFailureKind.AUTH_ERROR, chunkRes.errorMessage, PipelineStage.UPLOADING_WRITING_EVIDENCE)
                        return false
                    }
                    if (chunkRes.isConnectionError) {
                        recordTransientFailure(context, record, UploadFailureKind.SERVER_UNREACHABLE, ImageUploadTelemetry.MSG_SERVER_UNREACHABLE, PipelineStage.UPLOADING_WRITING_EVIDENCE)
                        return false
                    }
                    if (chunkResp == null || !chunkResp.optBoolean("success", false)) {
                        val errMsg = chunkResp?.optString("error", "Chunk upload interrupted")?.ifBlank { null }
                            ?: chunkRes.errorMessage.ifBlank { "Chunk upload interrupted" }
                        recordTransientFailure(context, record, UploadFailureKind.TRANSFER_ERROR, errMsg, PipelineStage.UPLOADING_WRITING_EVIDENCE)
                        return false
                    }
                    offset = chunkResp.optLong("upload_offset", offset + read)
                    val nowMs = System.currentTimeMillis()
                    updateRecordFields(
                        context = context,
                        submissionId = record.submissionId,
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
                }
            }
        } catch (e: Exception) {
            val failureKind = ImageUploadTelemetry.classifyUploadError(e.message.orEmpty())
            if (ImageUploadTelemetry.isPermanentFailure(failureKind)) {
                recordPermanentFailure(context, record, failureKind, e.message.orEmpty(), PipelineStage.UPLOADING_WRITING_EVIDENCE)
            } else {
                recordTransientFailure(context, record, failureKind, e.message ?: "Chunk transfer error", PipelineStage.UPLOADING_WRITING_EVIDENCE)
            }
            return false
        }

        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.COMPLETED)
        EvidencePipelineRepository.transitionStage(context, record.submissionId, PipelineStage.WAITING_FOR_BACKEND_ACK, StageStatus.IN_PROGRESS)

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
            completeResp.optString("server_acknowledgement").isNotBlank()
        ) {
            val ack = completeResp.optString("server_acknowledgement", "ack_uploaded")
            val nextState = completeResp.optString("state", States.AI_VALIDATION_PENDING)
            val isTerminal = nextState == States.APPROVED || nextState == States.REJECTED || nextState == States.COMPLETED
            val nextStage = completeResp.optString(
                "analysis_stage",
                if (isTerminal) AnalysisStage.COMPLETED.name else AnalysisStage.GEMMA_GEMINI_ANALYSIS.name
            )
            val stableEvId = record.evidenceId.ifBlank { completeResp.optString("evidence_id", "ev_${record.submissionId}") }
            val ackMs = System.currentTimeMillis()
            val ackIso = StrictRecordsLocalDb.getInstance(context).nowIso()
            EvidencePipelineRepository.recordServerAcknowledgement(context, record.submissionId, ack, ackIso, ackMs)
            updateRecordFields(
                context = context,
                submissionId = record.submissionId,
                state = nextState,
                uploadOffset = totalSize,
                serverAck = ack,
                aiValidationStatus = if (isTerminal) nextState else "AI_VALIDATION_PENDING",
                lastError = "",
                lastProgressAtMs = ackMs,
                analysisStage = nextStage,
                evidenceId = stableEvId,
                failureKind = UploadFailureKind.NONE,
                retryRequired = false,
                pipelineStage = if (isTerminal) PipelineStage.SAVING_RESULTS_AND_SYNCING else PipelineStage.QUEUEING_AI_ANALYSIS
            )
            ProofNotificationHelper.notifyUploaded(context, record.submissionId, "Gemini")
            return true
        } else if (completeRes.httpCode == 401 || completeRes.httpCode == 403) {
            recordPermanentFailure(context, record, UploadFailureKind.AUTH_ERROR, completeRes.errorMessage, PipelineStage.WAITING_FOR_BACKEND_ACK)
            return false
        } else if (completeRes.isConnectionError) {
            recordTransientFailure(context, record, UploadFailureKind.SERVER_UNREACHABLE, ImageUploadTelemetry.MSG_SERVER_UNREACHABLE, PipelineStage.WAITING_FOR_BACKEND_ACK)
            return false
        } else {
            val err = completeResp?.optString("error", "Upload completion check failed")?.ifBlank { null }
                ?: completeRes.errorMessage.ifBlank { "Upload completion check failed" }
            recordTransientFailure(context, record, UploadFailureKind.TRANSFER_ERROR, err, PipelineStage.WAITING_FOR_BACKEND_ACK)
            return false
        }
    }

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
                val pts = item.optInt("points_awarded", 0).coerceAtLeast(0)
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
                    EvidencePipelineRepository.completePipelineAfterAi(
                        context = app,
                        submissionId = subId,
                        finalQueueState = serverState,
                        pointsAwarded = pts,
                        pointsTxStatus = pointsTx,
                        aiProvider = item.optString("ai_provider", ""),
                        aiScore = if (item.has("ai_score") && !item.isNull("ai_score")) item.optInt("ai_score") else null,
                        aiReason = aiReason,
                        resultRef = "reconcile:$subId"
                    )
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
            val notifId = NOTIFICATION_ID_BASE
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

class ProofUploadJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        EvidenceProcessingManager.reconcilePending(applicationContext)
        jobFinished(params, false)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}
