@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Durable single-submission WorkManager worker serialized via
 * [EvidencePipelineRepository.withSubmissionLock] and dispatching Stage 5–7
 * across all task domains only after confirmed Stage 3/4 server acknowledgement.
 */
class EvidenceUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString(KEY_SUBMISSION_ID) ?: return@withContext Result.failure()
        val app = applicationContext

        EvidencePipelineRepository.withSubmissionLock(id) {
            val initial = PersistentUploadQueueManager.getSubmissionRecord(app, id)
                ?: return@withSubmissionLock Result.failure()

            if (initial.state in PersistentUploadQueueManager.States.ALL_TERMINAL_STATES) {
                if (initial.taskType.uppercase(Locale.US) in setOf("WAKE_UP_HEAD_POSE_CHALLENGE", "WAKE_UP") &&
                    initial.pointsTransactionStatus.equals("PENDING", ignoreCase = true)
                ) {
                    reconcileWakeUpPointsAndUpdateQueue(app, initial)
                }
                EvidencePipelineRepository.transitionStage(
                    app, id, PipelineStage.SAVING_RESULTS_AND_SYNCING, StageStatus.COMPLETED
                )
                return@withSubmissionLock Result.success()
            }

            // Respect bounded exponential backoff + jitter on transient retries without burning runAttemptCount
            if (!PersistentUploadQueueManager.isUploadConfirmed(initial)) {
                if (initial.retryRequired || !PersistentUploadQueueManager.shouldAutoRetryInBackground(initial)) {
                    return@withSubmissionLock Result.success()
                }
                val now = System.currentTimeMillis()
                val remainingMs = initial.nextRetryAtMs - now
                if (remainingMs in 1L..15_000L) {
                    kotlinx.coroutines.delay(remainingMs)
                } else if (remainingMs > 15_000L) {
                    ResourceAwareTaskCoordinator.scheduleOnce(
                        taskKey = "requeue_ev_$id",
                        delayMs = remainingMs,
                        priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED,
                        isNetworkWork = false
                    ) {
                        EvidenceProcessingManager.enqueueWorkManagerJob(
                            context = app,
                            submissionId = id,
                            replaceExisting = false
                        )
                    }
                    return@withSubmissionLock Result.success()
                }
                PersistentUploadQueueManager.processSubmissionAlreadyLocked(app, id)
            }

            val recordAfterUpload = PersistentUploadQueueManager.getSubmissionRecord(app, id)
                ?: return@withSubmissionLock Result.failure()

            if (recordAfterUpload.state in PersistentUploadQueueManager.States.ALL_TERMINAL_STATES) {
                return@withSubmissionLock Result.success()
            }

            // Stage 5-7 AI processing is strictly gated on confirmed Stage 3/4 server ack
            if (!PersistentUploadQueueManager.isUploadConfirmed(recordAfterUpload)) {
                return@withSubmissionLock if (PersistentUploadQueueManager.shouldAutoRetryInBackground(recordAfterUpload)) {
                    Result.retry()
                } else {
                    Result.success()
                }
            }

            val existingAiJob = EvidencePipelineRepository.getAiJob(app, id)
            if (existingAiJob?.processingState == AiAnalysisJobRecord.STATE_RUNNING) {
                return@withSubmissionLock Result.retry()
            }

            val localDb = StrictRecordsLocalDb.getInstance(app)
            when (recordAfterUpload.taskType.uppercase(Locale.US)) {
                "WAKE_UP_HEAD_POSE_CHALLENGE", "WAKE_UP" -> {
                    val job = EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(
                        app, id, "ON_DEVICE_GEMMA_4_E2B"
                    )
                    if (job != null) {
                        WakeUpGeminiVisionClient.processAcknowledgedSubmission(app, recordAfterUpload, job)
                    }
                    val latestWake = PersistentUploadQueueManager.getSubmissionRecord(app, id) ?: recordAfterUpload
                    reconcileWakeUpPointsAndUpdateQueue(app, latestWake)
                }
                "HOURLY", "BATH", "TRAVEL", "GYM", "SLEEP" -> {
                    val job = EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(
                        app, id, "TAUFA_AI"
                    )
                    if (job != null) {
                        ProofEvaluationManager.resumeSingleEvaluationBlocking(app, localDb, id, job)
                    }
                }
                "HYDRATION" -> {
                    val job = EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(
                        app, id, "GEMMA_HYDRATION"
                    )
                    if (job != null) {
                        HydrationManager.reconcileQueuedSubmission(app, recordAfterUpload, job)
                    }
                }
                "HEALTH" -> {
                    EvidencePipelineRepository.completePipelineAfterAi(
                        context = app,
                        submissionId = id,
                        finalQueueState = PersistentUploadQueueManager.States.COMPLETED,
                        pointsAwarded = 0,
                        pointsTxStatus = "ZERO_POINTS_COMMITTED",
                        aiProvider = "HEALTH_CAPTURE",
                        aiScore = null,
                        aiReason = "Health evidence synchronized",
                        resultRef = recordAfterUpload.serverAcknowledgement
                    )
                }
                else -> {
                    val job = EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(
                        app, id, "TAUFA_AI"
                    )
                    if (job != null) {
                        ProofEvaluationManager.resumeSingleEvaluationBlocking(app, localDb, id, job)
                    }
                }
            }

            val finalRecord = PersistentUploadQueueManager.getSubmissionRecord(app, id)
                ?: return@withSubmissionLock Result.failure()
            if (finalRecord.state in PersistentUploadQueueManager.States.ALL_TERMINAL_STATES) {
                val aiReasonText = EvidenceProcessingManager.getEvidenceRecord(app, id)?.aiReason.orEmpty()
                ProofNotificationHelper.notifyAnalysisAndPointsComplete(
                    context = app,
                    db = localDb,
                    submissionId = finalRecord.submissionId,
                    finalState = finalRecord.state,
                    date = finalRecord.date.ifBlank { localDb.nowDate() },
                    activityId = finalRecord.activityId,
                    evidenceId = finalRecord.evidenceId,
                    candidatePoints = finalRecord.pointsAwarded,
                    pointsTransactionStatus = finalRecord.pointsTransactionStatus,
                    reason = aiReasonText
                )
                Result.success()
            } else if (finalRecord.retryRequired) {
                Result.success()
            } else if (runAttemptCount >= ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED) {
                val exhaustedMsg = finalRecord.lastUploadError.ifBlank {
                    "AI validation retries exhausted — tap Retry to continue"
                }
                runCatching {
                    val cv = android.content.ContentValues().apply {
                        put("retry_required", 1)
                        put("last_upload_error", exhaustedMsg)
                        put("updated_at", localDb.nowIso())
                    }
                    localDb.writableDatabase.update(
                        PersistentUploadQueueManager.TABLE_NAME,
                        cv,
                        "submission_id = ?",
                        arrayOf(id)
                    )
                }
                EvidencePipelineRepository.transitionStage(
                    context = app,
                    submissionId = id,
                    stage = PipelineStage.RUNNING_AI_ANALYSIS,
                    status = StageStatus.RETRY_REQUIRED,
                    error = exhaustedMsg
                )
                EvidencePipelineRepository.getAiJob(app, id)?.let { job ->
                    EvidencePipelineRepository.updateAiAnalysisJob(
                        context = app,
                        jobId = job.jobId,
                        processingState = AiAnalysisJobRecord.STATE_RETRY_AVAILABLE,
                        errorMessage = exhaustedMsg
                    )
                }
                Result.success()
            } else {
                Result.retry()
            }
        }
    }

    private fun reconcileWakeUpPointsAndUpdateQueue(
        app: Context,
        record: PersistentUploadQueueManager.QueuedUploadRecord
    ) {
        val localDb = StrictRecordsLocalDb.getInstance(app)
        val sessionId = record.sessionId.ifBlank { record.batchId }
        val resolvedDate = record.date.ifBlank { localDb.nowDate() }
        val settled = runCatching {
            WakeUpSubmissionCoordinator.reconcileCompletedSessionPointsIfReady(
                context = app,
                sessionId = sessionId,
                date = resolvedDate
            )
        }.getOrNull() ?: return
        if (settled.state == WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED) {
            runCatching {
                val cv = android.content.ContentValues().apply {
                    put("points_awarded", settled.pointsAwarded)
                    put("points_transaction_status", "CREDITED")
                    put("updated_at", localDb.nowIso())
                }
                localDb.writableDatabase.update(
                    PersistentUploadQueueManager.TABLE_NAME,
                    cv,
                    "submission_id = ? AND state IN ('APPROVED', 'COMPLETED')",
                    arrayOf(record.submissionId)
                )
                EvidencePipelineRepository.refreshFromDbAsync(app)
            }
        }
    }

    companion object {
        const val KEY_SUBMISSION_ID = "submission_id"
    }
}
