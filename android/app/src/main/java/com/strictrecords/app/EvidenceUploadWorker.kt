@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Durable retry trigger for the canonical queue; never creates a second approval/ledger writer. */
class EvidenceUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString(KEY_SUBMISSION_ID) ?: return@withContext Result.failure()
        val app = applicationContext
        PersistentUploadQueueManager.checkAndMarkStalledTransfers(app)
        PersistentUploadQueueManager.processPendingQueueBlocking(app)
        val recordAfterUpload = PersistentUploadQueueManager.getSubmissionRecord(app, id)
            ?: return@withContext Result.failure()
        // Start AI processing ONLY after upload receipt/acknowledgement is confirmed.
        if (!PersistentUploadQueueManager.isUploadConfirmed(recordAfterUpload)) {
            return@withContext if (PersistentUploadQueueManager.shouldAutoRetryInBackground(recordAfterUpload)) {
                Result.retry()
            } else {
                Result.success()
            }
        }
        ProofEvaluationManager.resumePendingEvaluationsBlocking(app, StrictRecordsLocalDb.getInstance(app))
        val record = PersistentUploadQueueManager.getSubmissionRecord(app, id)
            ?: return@withContext Result.failure()
        if (record.state in PersistentUploadQueueManager.States.TERMINAL_STATES) {
            val localDb = StrictRecordsLocalDb.getInstance(app)
            ProofNotificationHelper.notifyAnalysisAndPointsComplete(
                context = app,
                db = localDb,
                submissionId = record.submissionId,
                finalState = record.state,
                date = record.date.ifBlank { localDb.nowDate() },
                activityId = record.activityId,
                evidenceId = record.evidenceId,
                candidatePoints = record.pointsAwarded,
                pointsTransactionStatus = record.pointsTransactionStatus,
                reason = ""
            )
            Result.success()
        } else {
            Result.retry()
        }
    }
    companion object { const val KEY_SUBMISSION_ID = "submission_id" }
}
