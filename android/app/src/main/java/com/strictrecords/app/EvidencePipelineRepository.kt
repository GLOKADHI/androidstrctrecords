@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Single persistent source of truth for the 7-stage evidence pipeline,
 * transport progress, server acknowledgement, idempotent AI analysis jobs,
 * per-submission mutex serialization, and startup reconciliation (R3, R4, R5).
 */
object EvidencePipelineRepository {
    private const val TAG = "EvidencePipelineRepo"

    private val _recordsFlow = MutableStateFlow<List<EvidencePipelineRecord>>(emptyList())
    val recordsFlow: StateFlow<List<EvidencePipelineRecord>> = _recordsFlow.asStateFlow()

    private val _recordsLiveData = MutableLiveData<List<EvidencePipelineRecord>>(emptyList())
    val recordsLiveData: LiveData<List<EvidencePipelineRecord>> = _recordsLiveData

    private val submissionMutexes = ConcurrentHashMap<String, Mutex>()
    private val dbWriteLock = Any()

    fun mutexFor(submissionId: String): Mutex =
        submissionMutexes.computeIfAbsent(submissionId.ifBlank { "_global_" }) { Mutex() }

    suspend fun <T> withSubmissionLock(submissionId: String, block: suspend () -> T): T =
        mutexFor(submissionId).withLock { block() }

    fun <T> withSubmissionLockBlocking(submissionId: String, block: () -> T): T =
        runBlocking { mutexFor(submissionId).withLock { block() } }

    fun initSevenStages(db: StrictRecordsLocalDb, submissionId: String) {
        if (submissionId.isBlank()) return
        EvidenceProcessingManager.ensureTable(db)
        synchronized(dbWriteLock) {
            val wdb = db.writableDatabase
            val nowMs = System.currentTimeMillis()
            wdb.beginTransaction()
            try {
                for (stage in PipelineStage.ORDERED_STAGES) {
                    val cv = ContentValues().apply {
                        put("submission_id", submissionId)
                        put("stage_id", stage.name)
                        put("step_number", stage.stepNumber)
                        put("display_name", stage.displayName)
                        put("status", if (stage == PipelineStage.PREPARING_EVIDENCE) StageStatus.IN_PROGRESS.name else StageStatus.PENDING.name)
                        put("started_at_ms", if (stage == PipelineStage.PREPARING_EVIDENCE) nowMs else 0L)
                        put("completed_at_ms", 0L)
                        put("error", "")
                        put("retry_count", 0)
                    }
                    wdb.insertWithOnConflict(EvidenceProcessingManager.TABLE_STAGES, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
                wdb.setTransactionSuccessful()
            } finally {
                wdb.endTransaction()
            }
        }
    }

    fun transitionStage(
        context: Context,
        submissionId: String,
        stage: PipelineStage,
        status: StageStatus,
        error: String = "",
        incrementRetry: Boolean = false,
        updateActivePipelineStage: Boolean = true
    ) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        initSevenStages(db, submissionId)
        val nowMs = System.currentTimeMillis()
        synchronized(dbWriteLock) {
            val wdb = db.writableDatabase
            var existingStarted = 0L
            var existingRetry = 0
            db.readableDatabase.rawQuery(
                "SELECT started_at_ms, retry_count FROM ${EvidenceProcessingManager.TABLE_STAGES} WHERE submission_id = ? AND stage_id = ?",
                arrayOf(submissionId, stage.name)
            ).use { c ->
                if (c.moveToFirst()) {
                    existingStarted = c.getLong(0)
                    existingRetry = c.getInt(1)
                }
            }
            val startedMs = when {
                status == StageStatus.PENDING -> 0L
                existingStarted > 0L -> existingStarted
                else -> nowMs
            }
            val completedMs = when (status) {
                StageStatus.COMPLETED, StageStatus.SKIPPED -> nowMs
                StageStatus.PENDING, StageStatus.IN_PROGRESS -> 0L
                StageStatus.FAILED, StageStatus.RETRY_REQUIRED -> 0L
            }
            val cv = ContentValues().apply {
                put("status", status.name)
                put("started_at_ms", startedMs)
                put("completed_at_ms", completedMs)
                put("error", error)
                put("retry_count", if (incrementRetry) existingRetry + 1 else existingRetry)
            }
            wdb.update(
                EvidenceProcessingManager.TABLE_STAGES,
                cv,
                "submission_id = ? AND stage_id = ?",
                arrayOf(submissionId, stage.name)
            )
            val queueCv = ContentValues().apply {
                if (updateActivePipelineStage) {
                    put("pipeline_stage", stage.name)
                    put("analysis_stage", stage.toLegacyAnalysisStage().name)
                }
                put("last_progress_at_ms", nowMs)
                put("updated_at", db.nowIso())
            }
            wdb.update(
                PersistentUploadQueueManager.TABLE_NAME,
                queueCv,
                "submission_id = ?",
                arrayOf(submissionId)
            )
        }
        refreshFromDbAsync(app)
    }

    fun updateTransportProgress(
        context: Context,
        submissionId: String,
        provider: UploadProvider,
        bytesTransferred: Long? = null,
        totalBytes: Long? = null,
        firestoreOpState: FirestoreWriteOpState? = null,
        syncFidelity: String? = null,
        fullOriginalUploaded: Boolean? = null,
        storageMode: String? = null,
        payloadFormat: String? = null,
        originalByteSize: Long? = null,
        storedByteSize: Long? = null,
        originalSha256: String? = null,
        derivativeSha256: String? = null,
        transformationType: String? = null,
        firestoreDocRef: String? = null,
        lastRequestAtMs: Long? = null
    ) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        EvidenceProcessingManager.ensureTable(db)
        synchronized(dbWriteLock) {
            val cv = ContentValues().apply {
                put("upload_provider", provider.name)
                bytesTransferred?.let { put("upload_offset", it) }
                totalBytes?.let { put("file_size", it) }
                firestoreOpState?.let { put("firestore_op_state", it.name) }
                syncFidelity?.let { put("sync_fidelity", it) }
                fullOriginalUploaded?.let { put("full_original_uploaded", if (it) 1 else 0) }
                storageMode?.let { put("storage_mode", it) }
                payloadFormat?.let { put("payload_format", it) }
                originalByteSize?.let { put("original_byte_size", it) }
                storedByteSize?.let { put("stored_byte_size", it) }
                originalSha256?.let { put("original_sha256", it) }
                derivativeSha256?.let { put("derivative_sha256", it) }
                transformationType?.let { put("transformation_type", it) }
                firestoreDocRef?.let { put("firestore_doc_ref", it) }
                lastRequestAtMs?.let { put("last_request_at_ms", it) }
                put("last_progress_at_ms", System.currentTimeMillis())
                put("updated_at", db.nowIso())
            }
            db.writableDatabase.update(PersistentUploadQueueManager.TABLE_NAME, cv, "submission_id = ?", arrayOf(submissionId))
        }
        refreshFromDbAsync(app)
    }

    fun recordServerAcknowledgement(
        context: Context,
        submissionId: String,
        ackString: String,
        ackIso: String,
        ackMs: Long,
        syncFidelity: String = "",
        firestoreDocRef: String = "",
        storagePath: String = ""
    ) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        initSevenStages(db, submissionId)
        synchronized(dbWriteLock) {
            val cv = ContentValues().apply {
                put("server_acknowledgement", ackString)
                put("acknowledged_at", ackIso)
                put("acknowledged_at_ms", ackMs)
                if (syncFidelity.isNotBlank()) put("sync_fidelity", syncFidelity)
                if (firestoreDocRef.isNotBlank()) put("firestore_doc_ref", firestoreDocRef)
                put("last_upload_error", "")
                put("failure_kind", UploadFailureKind.NONE.name)
                put("retry_required", 0)
                put("next_retry_at_ms", 0L)
                put("last_progress_at_ms", System.currentTimeMillis())
                put("updated_at", db.nowIso())
            }
            db.writableDatabase.update(PersistentUploadQueueManager.TABLE_NAME, cv, "submission_id = ?", arrayOf(submissionId))
        }
        transitionStage(app, submissionId, PipelineStage.PREPARING_EVIDENCE, StageStatus.COMPLETED, updateActivePipelineStage = false)
        transitionStage(app, submissionId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.COMPLETED, updateActivePipelineStage = false)
        transitionStage(app, submissionId, PipelineStage.WAITING_FOR_BACKEND_ACK, StageStatus.COMPLETED, updateActivePipelineStage = false)
        transitionStage(app, submissionId, PipelineStage.VERIFYING_EVIDENCE_INTEGRITY, StageStatus.COMPLETED)
    }

    /**
     * Strict gate (R5): creates/returns an idempotent `ai_analysis_jobs` row ONLY when
     * Stage 3 (`WAITING_FOR_BACKEND_ACK`) and Stage 4 (`VERIFYING_EVIDENCE_INTEGRITY`)
     * are `COMPLETED`, `serverAcknowledgement` is confirmed non-blank, and no job is already
     * running or completed.
     */
    fun queueAiAnalysisIfAcknowledged(
        context: Context,
        submissionId: String,
        modelProvider: String
    ): AiAnalysisJobRecord? {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        EvidenceProcessingManager.ensureTable(db)
        val rec = getRecord(app, submissionId) ?: return null
        val stage3Done = rec.stages.firstOrNull { it.stageId == PipelineStage.WAITING_FOR_BACKEND_ACK }?.status == StageStatus.COMPLETED
        val stage4Done = rec.stages.firstOrNull { it.stageId == PipelineStage.VERIFYING_EVIDENCE_INTEGRITY }?.status == StageStatus.COMPLETED
        if (!stage3Done || !stage4Done || rec.serverAcknowledgement.isBlank()) {
            Log.w(TAG, "Refusing AI job for $submissionId: backend ack/integrity not confirmed (s3=$stage3Done, s4=$stage4Done)")
            return null
        }

        val jobId = "ai_${submissionId}_${rec.evidenceId.ifBlank { submissionId }}"
        val nowMs = System.currentTimeMillis()
        var blockedByExisting = false
        synchronized(dbWriteLock) {
            val existingState = db.readableDatabase.rawQuery(
                "SELECT processing_state FROM ${EvidenceProcessingManager.TABLE_AI_JOBS} WHERE job_id = ? LIMIT 1",
                arrayOf(jobId)
            ).use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() else "" }
            if (existingState == AiAnalysisJobRecord.STATE_RUNNING ||
                existingState == AiAnalysisJobRecord.STATE_COMPLETED
            ) {
                blockedByExisting = true
            } else {
                val cv = ContentValues().apply {
                    put("job_id", jobId)
                    put("submission_id", submissionId)
                    put("evidence_id", rec.evidenceId.ifBlank { submissionId })
                    put("model_provider", modelProvider)
                    put("request_timestamp_ms", nowMs)
                    put("response_timestamp_ms", 0L)
                    put("processing_state", AiAnalysisJobRecord.STATE_QUEUED)
                    put("result_ref", "")
                    put("error_message", "")
                    put("retry_count", 0)
                    put("updated_at_ms", nowMs)
                }
                db.writableDatabase.insertWithOnConflict(EvidenceProcessingManager.TABLE_AI_JOBS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                db.writableDatabase.update(
                    PersistentUploadQueueManager.TABLE_NAME,
                    ContentValues().apply {
                        put("analysis_job_id", jobId)
                        put("last_progress_at_ms", nowMs)
                        put("updated_at", db.nowIso())
                    },
                    "submission_id = ?",
                    arrayOf(submissionId)
                )
            }
        }
        if (blockedByExisting) {
            Log.i(TAG, "Skipping duplicate AI execution for $submissionId (job $jobId already running/completed)")
            return null
        }
        transitionStage(app, submissionId, PipelineStage.QUEUEING_AI_ANALYSIS, StageStatus.COMPLETED, updateActivePipelineStage = false)
        transitionStage(app, submissionId, PipelineStage.RUNNING_AI_ANALYSIS, StageStatus.IN_PROGRESS)
        return getAiJob(app, submissionId)
    }

    fun updateAiAnalysisJob(
        context: Context,
        jobId: String,
        processingState: String,
        resultRef: String = "",
        errorMessage: String = "",
        responseTimestampMs: Long? = null,
        incrementRetry: Boolean = false
    ) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        EvidenceProcessingManager.ensureTable(db)
        val nowMs = System.currentTimeMillis()
        synchronized(dbWriteLock) {
            var retries = 0
            var subId = ""
            db.readableDatabase.rawQuery(
                "SELECT retry_count, submission_id FROM ${EvidenceProcessingManager.TABLE_AI_JOBS} WHERE job_id = ?",
                arrayOf(jobId)
            ).use { c ->
                if (c.moveToFirst()) {
                    retries = c.getInt(0)
                    subId = c.getString(1).orEmpty()
                }
            }
            val cv = ContentValues().apply {
                put("processing_state", processingState)
                if (resultRef.isNotBlank()) put("result_ref", resultRef)
                put("error_message", errorMessage)
                responseTimestampMs?.let { put("response_timestamp_ms", it) }
                if (incrementRetry) put("retry_count", retries + 1)
                put("updated_at_ms", nowMs)
            }
            db.writableDatabase.update(EvidenceProcessingManager.TABLE_AI_JOBS, cv, "job_id = ?", arrayOf(jobId))
            if (subId.isNotBlank()) {
                db.writableDatabase.update(
                    PersistentUploadQueueManager.TABLE_NAME,
                    ContentValues().apply {
                        put("last_progress_at_ms", nowMs)
                        put("updated_at", db.nowIso())
                    },
                    "submission_id = ?",
                    arrayOf(subId)
                )
            }
        }
        refreshFromDbAsync(app)
    }

    fun completePipelineAfterAi(
        context: Context,
        submissionId: String,
        finalQueueState: String,
        pointsAwarded: Int,
        pointsTxStatus: String,
        aiProvider: String,
        aiScore: Int?,
        aiReason: String,
        resultRef: String = ""
    ) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        EvidenceProcessingManager.ensureTable(db)
        val job = getAiJob(app, submissionId)
        val nowMs = System.currentTimeMillis()
        if (job != null) {
            val jobState = when (finalQueueState) {
                PersistentUploadQueueManager.States.APPROVED,
                PersistentUploadQueueManager.States.COMPLETED,
                PersistentUploadQueueManager.States.REJECTED,
                PersistentUploadQueueManager.States.MANUAL_REVIEW,
                EvidenceProcessingManager.States.POINTS_CREDITED -> AiAnalysisJobRecord.STATE_COMPLETED
                else -> AiAnalysisJobRecord.STATE_RETRY_AVAILABLE
            }
            updateAiAnalysisJob(
                context = app,
                jobId = job.jobId,
                processingState = jobState,
                resultRef = resultRef,
                errorMessage = if (jobState == AiAnalysisJobRecord.STATE_COMPLETED) "" else aiReason,
                responseTimestampMs = nowMs
            )
        }
        val safePoints = pointsAwarded.coerceAtLeast(0)
        val isTerminal = finalQueueState in PersistentUploadQueueManager.States.TERMINAL_STATES ||
            finalQueueState == EvidenceProcessingManager.States.POINTS_CREDITED
        synchronized(dbWriteLock) {
            val cv = ContentValues().apply {
                put("state", finalQueueState)
                put("ai_validation_status", finalQueueState)
                put("points_awarded", safePoints)
                put("points_transaction_status", pointsTxStatus)
                if (aiProvider.isNotBlank()) put("ai_provider", aiProvider)
                if (aiScore != null) put("ai_score", aiScore)
                if (aiReason.isNotBlank()) put("ai_reason", aiReason)
                put("analysis_stage", if (isTerminal) AnalysisStage.COMPLETED.name else AnalysisStage.GEMMA_GEMINI_ANALYSIS.name)
                put("pipeline_stage", if (isTerminal) PipelineStage.SAVING_RESULTS_AND_SYNCING.name else PipelineStage.RUNNING_AI_ANALYSIS.name)
                put("last_progress_at_ms", nowMs)
                put("updated_at", db.nowIso())
            }
            db.writableDatabase.update(PersistentUploadQueueManager.TABLE_NAME, cv, "submission_id = ?", arrayOf(submissionId))
        }
        if (isTerminal) {
            transitionStage(app, submissionId, PipelineStage.RUNNING_AI_ANALYSIS, StageStatus.COMPLETED, updateActivePipelineStage = false)
            transitionStage(app, submissionId, PipelineStage.SAVING_RESULTS_AND_SYNCING, StageStatus.COMPLETED)
        } else {
            transitionStage(app, submissionId, PipelineStage.RUNNING_AI_ANALYSIS, StageStatus.RETRY_REQUIRED, error = aiReason)
        }
    }

    fun manualRetry(context: Context, submissionId: String): EvidencePipelineRecord? = withSubmissionLockBlocking(submissionId) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        EvidenceProcessingManager.ensureTable(db)
        FirebaseStorageClient.resetStorageBucketCircuitBreaker(app)
        val existing = PersistentUploadQueueManager.getSubmissionRecord(app, submissionId) ?: return@withSubmissionLockBlocking null
        if (existing.state in PersistentUploadQueueManager.States.TERMINAL_STATES) {
            return@withSubmissionLockBlocking getRecord(app, submissionId)
        }

        val localFile = File(existing.evidenceFileReference)
        if (existing.evidenceFileReference.isNotBlank() && (!localFile.exists() || localFile.length() <= 0L)) {
            synchronized(dbWriteLock) {
                db.writableDatabase.update(
                    PersistentUploadQueueManager.TABLE_NAME,
                    ContentValues().apply {
                        put("state", PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING)
                        put("last_upload_error", "FAILED: ${ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE}")
                        put("failure_kind", UploadFailureKind.MISSING_LOCAL_FILE.name)
                        put("retry_required", 1)
                        put("last_progress_at_ms", System.currentTimeMillis())
                        put("updated_at", db.nowIso())
                    },
                    "submission_id = ?",
                    arrayOf(submissionId)
                )
            }
            transitionStage(app, submissionId, PipelineStage.PREPARING_EVIDENCE, StageStatus.FAILED, error = ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE)
            return@withSubmissionLockBlocking getRecord(app, submissionId)
        }

        val alreadyConfirmed = PersistentUploadQueueManager.isUploadConfirmed(existing)
        val resumeStage = if (alreadyConfirmed) PipelineStage.QUEUEING_AI_ANALYSIS else PipelineStage.PREPARING_EVIDENCE
        val nextQueueState = if (alreadyConfirmed) PersistentUploadQueueManager.States.AI_VALIDATION_PENDING else PersistentUploadQueueManager.States.QUEUED

        initSevenStages(db, submissionId)
        for (stage in PipelineStage.ORDERED_STAGES) {
            if (stage.stepNumber >= resumeStage.stepNumber) {
                transitionStage(app, submissionId, stage, StageStatus.PENDING, error = "", updateActivePipelineStage = false)
            }
        }
        synchronized(dbWriteLock) {
            db.writableDatabase.update(
                PersistentUploadQueueManager.TABLE_NAME,
                ContentValues().apply {
                    put("state", nextQueueState)
                    put("retry_count", 0)
                    put("next_retry_at_ms", 0L)
                    put("retry_required", 0)
                    put("last_upload_error", "")
                    put("failure_kind", UploadFailureKind.NONE.name)
                    put("firestore_op_state", if (alreadyConfirmed) FirestoreWriteOpState.COMMIT_ACKNOWLEDGED.name else FirestoreWriteOpState.IDLE.name)
                    put("pipeline_stage", resumeStage.name)
                    put("analysis_stage", resumeStage.toLegacyAnalysisStage().name)
                    put("last_progress_at_ms", System.currentTimeMillis())
                    put("updated_at", db.nowIso())
                },
                "submission_id = ?",
                arrayOf(submissionId)
            )
        }
        EvidenceProcessingManager.enqueueWorkManagerJob(app, submissionId, replaceExisting = true)
        refreshFromDb(app)
        getRecord(app, submissionId)
    }

    fun reconcileOnStartup(context: Context): List<EvidencePipelineRecord> {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        EvidenceProcessingManager.ensureTable(db)

        // 1. Migrate/reconcile pending non-demo, non-reference Wake-Up files from filesDir/wakeup_evidence/*.meta.json
        runCatching {
            val wakePending = WakeUpSubmissionCoordinator.listPendingOrRecoverableRecords(app.filesDir)
                .filter { !it.isDemoMode && !it.direction.equals("REFERENCE", ignoreCase = true) }
            for (wake in wakePending) {
                val photoFile = File(wake.filePath)
                if (!photoFile.isFile || photoFile.length() <= 0L) continue
                withSubmissionLockBlocking(wake.submissionId) {
                    val existing = PersistentUploadQueueManager.getSubmissionRecord(app, wake.submissionId)
                    if (existing == null || (!existing.allowDerivativePreview && !PersistentUploadQueueManager.isUploadConfirmed(existing))) {
                        PersistentUploadQueueManager.enqueueSubmission(
                            context = app,
                            db = db,
                            submissionId = wake.submissionId,
                            activityId = "act_wakeup_${wake.date}",
                            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
                            date = wake.date,
                            category = "WAKE_UP",
                            description = "Wake-Up Head-Pose Challenge ${wake.direction}",
                            fileBytes = ByteArray(0),
                            fileName = photoFile.name,
                            existingFilePath = photoFile.absolutePath,
                            batchId = wake.sessionId.ifBlank { wake.submissionId },
                            evidenceId = wake.evidenceId,
                            direction = wake.direction,
                            allowDerivativePreview = true,
                            scheduleNow = false
                        )
                    }
                }
            }
        }

        // 1a. Reconcile pending CAPTURED health_captures/ & contradictory/stuck queue rows
        runCatching { HealthCaptureUploadManager.reconcilePendingCapturesIntoQueue(app) }
        runCatching { PersistentUploadQueueManager.reconcileContradictoryAndStuckRows(app) }

        // 1b. Only prune already-acknowledged terminal COMPLETED/APPROVED history (never unacknowledged pending proofs)
        runCatching { pruneExpiredPendingProofs(app) }

        // 2. Reconcile all non-terminal records in SQLite under per-submission mutex
        val pending = PersistentUploadQueueManager.getPendingRecords(app)
        val uid = FirebaseAuthManager.currentUserId(app).trim()
        val hasNetwork = HardwareDeviceVerifier.isNetworkOrWifiAvailable(app) &&
            FirebaseConfig.isCloudSyncEnabled(app) &&
            FirebaseAuthManager.isSignedIn(app)

        for (rec in pending) {
            withSubmissionLockBlocking(rec.submissionId) {
                initSevenStages(db, rec.submissionId)
                val latest = PersistentUploadQueueManager.getSubmissionRecord(app, rec.submissionId) ?: rec
                if (!PersistentUploadQueueManager.isUploadConfirmed(latest)) {
                    if (!latest.retryRequired) {
                        transitionStage(app, latest.submissionId, PipelineStage.PREPARING_EVIDENCE, StageStatus.COMPLETED, updateActivePipelineStage = false)
                        transitionStage(app, latest.submissionId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.PENDING, updateActivePipelineStage = true)
                    }
                    val remoteCheck = if (hasNetwork) {
                        FirebaseFirestoreSyncEngine.checkRemoteEvidenceExistsOnServer(
                            context = app,
                            submissionId = latest.submissionId,
                            expectedEvidenceId = latest.evidenceId.ifBlank { "ev_${latest.submissionId}" },
                            expectedUid = uid,
                            expectedOriginalSha256 = latest.originalSha256.ifBlank { latest.sha256Checksum }
                        )
                    } else {
                        FirebaseFirestoreSyncEngine.ServerEvidenceAckResult(verified = false)
                    }

                    if (remoteCheck.verified) {
                        val isInlineRemote = remoteCheck.storagePath.startsWith("firestore_inline/")
                        val ackPrefix = if (isInlineRemote) "firestore_ack" else "storage_ack"
                        val usedProvider = if (isInlineRemote) UploadProvider.FIRESTORE_INLINE else UploadProvider.CLOUD_STORAGE
                        val resolvedFidelity = remoteCheck.syncFidelity.ifBlank { FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL }
                        val fullOriginal = resolvedFidelity != FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW
                        val isHealthTask = latest.taskType.equals("HEALTH", ignoreCase = true)
                        val ackStr = "$ackPrefix:${remoteCheck.workspaceId}:${remoteCheck.docId}:${remoteCheck.acknowledgedAtMs}"
                        recordServerAcknowledgement(
                            context = app,
                            submissionId = latest.submissionId,
                            ackString = ackStr,
                            ackIso = remoteCheck.acknowledgedAtIso,
                            ackMs = remoteCheck.acknowledgedAtMs,
                            syncFidelity = resolvedFidelity,
                            firestoreDocRef = remoteCheck.docPath,
                            storagePath = remoteCheck.storagePath
                        )
                        synchronized(dbWriteLock) {
                            db.writableDatabase.update(
                                PersistentUploadQueueManager.TABLE_NAME,
                                ContentValues().apply {
                                    put("state", if (isHealthTask) PersistentUploadQueueManager.States.COMPLETED else PersistentUploadQueueManager.States.AI_VALIDATION_PENDING)
                                    put("upload_provider", usedProvider.name)
                                    put("sync_fidelity", resolvedFidelity)
                                    put("full_original_uploaded", if (fullOriginal) 1 else 0)
                                    if (fullOriginal) put("upload_offset", latest.fileSize)
                                    put("ai_validation_status", if (isHealthTask) "UPLOADED" else "AI_VALIDATION_PENDING")
                                    if (isHealthTask) put("points_transaction_status", "ZERO_POINTS_COMMITTED")
                                    put("firestore_op_state", FirestoreWriteOpState.COMMIT_ACKNOWLEDGED.name)
                                    put("pipeline_stage", if (isHealthTask) PipelineStage.SAVING_RESULTS_AND_SYNCING.name else PipelineStage.QUEUEING_AI_ANALYSIS.name)
                                    put("analysis_stage", if (isHealthTask) AnalysisStage.COMPLETED.name else AnalysisStage.GEMMA_GEMINI_ANALYSIS.name)
                                    put("last_progress_at_ms", System.currentTimeMillis())
                                    put("updated_at", db.nowIso())
                                },
                                "submission_id = ?",
                                arrayOf(latest.submissionId)
                            )
                        }
                        if (isHealthTask) {
                            transitionStage(app, latest.submissionId, PipelineStage.QUEUEING_AI_ANALYSIS, StageStatus.SKIPPED, updateActivePipelineStage = false)
                            transitionStage(app, latest.submissionId, PipelineStage.RUNNING_AI_ANALYSIS, StageStatus.SKIPPED, updateActivePipelineStage = false)
                            transitionStage(app, latest.submissionId, PipelineStage.SAVING_RESULTS_AND_SYNCING, StageStatus.COMPLETED)
                            runCatching { HealthCaptureUploadManager.markHealthSidecarSyncedFromQueue(app, latest, ackStr) }
                        } else {
                            EvidenceProcessingManager.enqueueWorkManagerJob(app, latest.submissionId, replaceExisting = false)
                        }
                        return@withSubmissionLockBlocking
                    }

                    // Reset any interrupted Stages 2..4 IN_PROGRESS back to PENDING so process death never leaves them stuck
                    val currentStages = getStageRecords(app, latest.submissionId)
                    val interruptedUpload = latest.state == PersistentUploadQueueManager.States.UPLOADING ||
                        latest.state == PersistentUploadQueueManager.States.SERVER_PROCESSING ||
                        currentStages.any {
                            it.stageId in setOf(
                                PipelineStage.UPLOADING_WRITING_EVIDENCE,
                                PipelineStage.WAITING_FOR_BACKEND_ACK,
                                PipelineStage.VERIFYING_EVIDENCE_INTEGRITY
                            ) && it.status == StageStatus.IN_PROGRESS
                        }

                    if (interruptedUpload) {
                        for (st in listOf(
                            PipelineStage.UPLOADING_WRITING_EVIDENCE,
                            PipelineStage.WAITING_FOR_BACKEND_ACK,
                            PipelineStage.VERIFYING_EVIDENCE_INTEGRITY
                        )) {
                            if (currentStages.firstOrNull { it.stageId == st }?.status == StageStatus.IN_PROGRESS) {
                                transitionStage(app, latest.submissionId, st, StageStatus.PENDING, updateActivePipelineStage = false)
                            }
                        }
                        synchronized(dbWriteLock) {
                            db.writableDatabase.update(
                                PersistentUploadQueueManager.TABLE_NAME,
                                ContentValues().apply {
                                    put("state", PersistentUploadQueueManager.States.QUEUED)
                                    put("failure_kind", UploadFailureKind.NONE.name)
                                    put("retry_required", 0)
                                    put("firestore_op_state", FirestoreWriteOpState.IDLE.name)
                                    put("pipeline_stage", PipelineStage.UPLOADING_WRITING_EVIDENCE.name)
                                    put("analysis_stage", AnalysisStage.UPLOADING_IMAGES.name)
                                    put("last_progress_at_ms", System.currentTimeMillis())
                                    put("updated_at", db.nowIso())
                                },
                                "submission_id = ?",
                                arrayOf(latest.submissionId)
                            )
                        }
                    }

                    val refreshed = PersistentUploadQueueManager.getSubmissionRecord(app, latest.submissionId) ?: latest
                    if (!refreshed.retryRequired && PersistentUploadQueueManager.shouldAutoRetryInBackground(refreshed)) {
                        EvidenceProcessingManager.enqueueWorkManagerJob(app, latest.submissionId, replaceExisting = false)
                    }
                } else {
                    // Upload already confirmed; ensure Stages 1..4 are COMPLETED without regressing Stage 5/6
                    transitionStage(app, latest.submissionId, PipelineStage.PREPARING_EVIDENCE, StageStatus.COMPLETED, updateActivePipelineStage = false)
                    transitionStage(app, latest.submissionId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.COMPLETED, updateActivePipelineStage = false)
                    transitionStage(app, latest.submissionId, PipelineStage.WAITING_FOR_BACKEND_ACK, StageStatus.COMPLETED, updateActivePipelineStage = false)
                    transitionStage(app, latest.submissionId, PipelineStage.VERIFYING_EVIDENCE_INTEGRITY, StageStatus.COMPLETED, updateActivePipelineStage = false)
                    if (!latest.retryRequired) {
                        EvidenceProcessingManager.enqueueWorkManagerJob(app, latest.submissionId, replaceExisting = false)
                    }
                }
            }
        }

        return refreshFromDb(app)
    }

    fun getStageRecords(context: Context, submissionId: String): List<StageProgressRecord> {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        EvidenceProcessingManager.ensureTable(db)
        val rows = mutableListOf<StageProgressRecord>()
        db.readableDatabase.rawQuery(
            "SELECT stage_id, step_number, display_name, status, started_at_ms, completed_at_ms, error, retry_count " +
                "FROM ${EvidenceProcessingManager.TABLE_STAGES} WHERE submission_id = ? ORDER BY step_number ASC",
            arrayOf(submissionId)
        ).use { c ->
            while (c.moveToNext()) {
                val stage = PipelineStage.fromWireName(c.getString(0)) ?: continue
                val status = runCatching { StageStatus.valueOf(c.getString(3)) }.getOrDefault(StageStatus.PENDING)
                rows.add(
                    StageProgressRecord(
                        submissionId = submissionId,
                        stageId = stage,
                        stepNumber = c.getInt(1),
                        displayName = c.getString(2).ifBlank { stage.displayName },
                        status = status,
                        startedAtMs = c.getLong(4),
                        completedAtMs = c.getLong(5),
                        error = c.getString(6).orEmpty(),
                        retryCount = c.getInt(7)
                    )
                )
            }
        }
        return if (rows.size == 7) {
            rows
        } else {
            val byId = rows.associateBy { it.stageId }
            PipelineStage.ORDERED_STAGES.map { st ->
                byId[st] ?: StageProgressRecord(submissionId = submissionId, stageId = st)
            }
        }
    }

    fun getAiJob(context: Context, submissionId: String): AiAnalysisJobRecord? {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        EvidenceProcessingManager.ensureTable(db)
        return db.readableDatabase.rawQuery(
            "SELECT job_id, submission_id, evidence_id, model_provider, request_timestamp_ms, response_timestamp_ms, " +
                "processing_state, result_ref, error_message, retry_count, updated_at_ms " +
                "FROM ${EvidenceProcessingManager.TABLE_AI_JOBS} WHERE submission_id = ? ORDER BY updated_at_ms DESC LIMIT 1",
            arrayOf(submissionId)
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            AiAnalysisJobRecord(
                jobId = c.getString(0),
                submissionId = c.getString(1),
                evidenceId = c.getString(2),
                modelProvider = c.getString(3).orEmpty(),
                requestTimestampMs = c.getLong(4),
                responseTimestampMs = c.getLong(5),
                processingState = c.getString(6).orEmpty(),
                resultRef = c.getString(7).orEmpty(),
                errorMessage = c.getString(8).orEmpty(),
                retryCount = c.getInt(9),
                updatedAtMs = c.getLong(10)
            )
        }
    }

    fun getRecord(context: Context, submissionId: String): EvidencePipelineRecord? {
        val q = PersistentUploadQueueManager.getSubmissionRecord(context, submissionId) ?: return null
        return buildPipelineRecord(context, q)
    }

    fun getAllRecords(context: Context): List<EvidencePipelineRecord> {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        EvidenceProcessingManager.ensureTable(db)
        val queueRows = mutableListOf<PersistentUploadQueueManager.QueuedUploadRecord>()
        db.readableDatabase.rawQuery(
            "SELECT * FROM ${PersistentUploadQueueManager.TABLE_NAME} ORDER BY created_at DESC LIMIT 100",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                queueRows.add(PersistentUploadQueueManager.readCursorRowPublic(cursor))
            }
        }
        val isNet = HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)
        return queueRows.map { buildPipelineRecord(context, it, isNet) }
    }

    private val refreshPending = java.util.concurrent.atomic.AtomicBoolean(false)
    private val refreshDirty = java.util.concurrent.atomic.AtomicBoolean(false)

    fun refreshFromDbAsync(context: Context) {
        val app = context.applicationContext
        refreshDirty.set(true)
        if (refreshPending.compareAndSet(false, true)) {
            scheduleCoalescedRefresh(app)
        }
    }

    private fun scheduleCoalescedRefresh(app: Context) {
        ResourceAwareTaskCoordinator.executeDbOrUi(
            taskKey = "evidence_pipeline_refresh",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            try {
                while (refreshDirty.compareAndSet(true, false)) {
                    refreshFromDb(app)
                }
            } finally {
                refreshPending.set(false)
                if (refreshDirty.get() && refreshPending.compareAndSet(false, true)) {
                    scheduleCoalescedRefresh(app)
                }
            }
        }
    }

    /**
     * Prunes ONLY verified terminal (`COMPLETED`/`APPROVED`) and server-acknowledged records
     * older than [maxAgeMs] (excluding Diet/Health/Gym). Never deletes or cancels non-terminal
     * or unacknowledged pending evidence.
     */
    fun pruneExpiredPendingProofs(context: Context, maxAgeMs: Long = 12L * 60L * 60L * 1000L): Int {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val cutoffMs = System.currentTimeMillis() - maxAgeMs
        var deleted = 0
        synchronized(dbWriteLock) {
            val wdb = db.writableDatabase
            val toDelete = mutableListOf<String>()
            db.readableDatabase.rawQuery(
                """
                SELECT submission_id, task_type, category, state, last_progress_at_ms
                FROM ${PersistentUploadQueueManager.TABLE_NAME}
                WHERE state IN ('COMPLETED', 'APPROVED')
                  AND TRIM(server_acknowledgement) != ''
                  AND acknowledged_at_ms > 0
                  AND last_progress_at_ms > 0 AND last_progress_at_ms < ?
                """.trimIndent(),
                arrayOf(cutoffMs.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val subId = c.getString(0).orEmpty()
                    val taskType = c.getString(1).orEmpty().uppercase(java.util.Locale.US)
                    val category = c.getString(2).orEmpty().uppercase(java.util.Locale.US)
                    val isProtected = taskType.contains("HEALTH") || taskType.contains("DIET") ||
                        taskType.contains("HYDRATION") || taskType.contains("MEAL") ||
                        taskType.contains("GYM") || category.contains("HEALTH") ||
                        category.contains("DIET") || category.contains("HYDRATION") ||
                        category.contains("MEAL") || category.contains("MI_FITNESS") ||
                        category.contains("SWEATCOIN") || category.contains("GYM")
                    if (!isProtected && subId.isNotBlank()) {
                        toDelete.add(subId)
                    }
                }
            }
            for (subId in toDelete) {
                wdb.delete(PersistentUploadQueueManager.TABLE_NAME, "submission_id = ?", arrayOf(subId))
                wdb.delete(EvidenceProcessingManager.TABLE_STAGES, "submission_id = ?", arrayOf(subId))
                wdb.delete(EvidenceProcessingManager.TABLE_NAME, "submission_id = ?", arrayOf(subId))
                runCatching { androidx.work.WorkManager.getInstance(app).cancelUniqueWork("sr_ev_$subId") }
                deleted++
            }
        }
        if (deleted > 0) refreshFromDbAsync(app)
        return deleted
    }

    fun refreshFromDb(context: Context): List<EvidencePipelineRecord> {
        val list = getAllRecords(context)
        _recordsFlow.value = list
        _recordsLiveData.postValue(list)
        return list
    }

    private fun buildPipelineRecord(
        context: Context,
        q: PersistentUploadQueueManager.QueuedUploadRecord,
        isNet: Boolean = HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)
    ): EvidencePipelineRecord {
        val stages = getStageRecords(context, q.submissionId)
        val aiJob = getAiJob(context, q.submissionId)
        val provider = runCatching {
            if (q.uploadProvider.isNotBlank()) UploadProvider.valueOf(q.uploadProvider) else UploadProvider.NONE
        }.getOrDefault(UploadProvider.NONE)
        val opState = FirestoreWriteOpState.fromWireName(q.firestoreOpState)
        val transferState = ImageUploadTelemetry.resolveTransferState(
            queueState = q.state,
            uploadedBytes = q.uploadOffset,
            totalBytes = q.fileSize,
            lastError = q.lastUploadError,
            retryCount = q.retryCount,
            lastProgressAtMs = q.lastProgressAtMs,
            nowMs = System.currentTimeMillis(),
            isNetworkAvailable = isNet
        )
        val isDeterminate = provider == UploadProvider.CLOUD_STORAGE || provider == UploadProvider.LOCAL_PROXY
        val pct = if (isDeterminate) {
            ImageUploadTelemetry.computeUploadPercent(q.uploadOffset, q.fileSize, transferState)
        } else {
            null
        }
        val activeStage = PipelineStage.fromWireName(q.pipelineStage)
            ?: stages.firstOrNull { it.status == StageStatus.IN_PROGRESS || it.status == StageStatus.FAILED || it.status == StageStatus.RETRY_REQUIRED }?.stageId
            ?: PipelineStage.PREPARING_EVIDENCE
        val failureKind = runCatching {
            if (q.failureKind.isNotBlank() && q.failureKind != UploadFailureKind.NONE.name) {
                UploadFailureKind.valueOf(q.failureKind)
            } else {
                ImageUploadTelemetry.classifyUploadError(q.lastUploadError)
            }
        }.getOrElse { ImageUploadTelemetry.classifyUploadError(q.lastUploadError) }

        return EvidencePipelineRecord(
            submissionId = q.submissionId,
            evidenceId = q.evidenceId.ifBlank { "ev_${q.submissionId}" },
            batchId = q.batchId.ifBlank { q.submissionId },
            activityId = q.activityId,
            taskType = q.taskType,
            category = q.category,
            direction = q.direction,
            date = q.date,
            fileName = q.fileName,
            localFilePath = q.evidenceFileReference,
            mimeType = q.mimeType,
            originalByteSize = if (q.originalByteSize > 0L) q.originalByteSize else q.fileSize,
            storedByteSize = q.storedByteSize,
            originalSha256 = q.originalSha256.ifBlank { q.sha256Checksum },
            derivativeSha256 = q.derivativeSha256,
            transformationType = q.transformationType.ifBlank { FirestoreInlineEvidenceCodec.TRANSFORMATION_NONE },
            fullOriginalUploaded = q.fullOriginalUploaded,
            storageMode = q.storageMode,
            payloadFormat = q.payloadFormat,
            queueState = q.state,
            currentStage = activeStage,
            stages = stages,
            transport = TransportProgressState(
                provider = provider,
                isDeterminateBytes = isDeterminate,
                bytesTransferred = q.uploadOffset,
                totalBytes = q.fileSize,
                transferPercent = pct,
                transferState = transferState,
                firestoreOpState = opState,
                syncFidelity = q.syncFidelity
            ),
            retryCount = q.retryCount,
            maxAutoRetries = ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED,
            nextRetryAtMs = q.nextRetryAtMs,
            retryRequired = q.retryRequired,
            failureKind = failureKind,
            lastError = q.lastUploadError,
            serverAcknowledgement = q.serverAcknowledgement,
            acknowledgedAtIso = q.acknowledgedAt,
            acknowledgedAtMs = q.acknowledgedAtMs,
            lastRequestAtMs = q.lastRequestAtMs,
            updatedAtMs = q.lastProgressAtMs,
            firestoreDocRef = q.firestoreDocRef,
            aiJob = aiJob,
            pointsAwarded = q.pointsAwarded,
            pointsTransactionStatus = q.pointsTransactionStatus
        )
    }
}
