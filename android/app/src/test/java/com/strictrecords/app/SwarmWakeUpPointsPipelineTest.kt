package com.strictrecords.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SwarmWakeUpPointsPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `photo persistence creates unique evidence_id and sha256 in wakeup_evidence across restart`() {
        val filesDir = tempFolder.newFolder("app_files")
        val bytes1 = "jpeg-frame-one-data".toByteArray(Charsets.UTF_8)
        val bytes2 = "jpeg-frame-two-data".toByteArray(Charsets.UTF_8)

        val rec1 = WakeUpSubmissionCoordinator.preserveCapturedPhoto(
            filesDir = filesDir,
            date = "2026-12-11",
            accountId = "user_lok",
            sessionId = "wake_sess_1",
            direction = "LEFT",
            imageBytes = bytes1
        )
        val rec2 = WakeUpSubmissionCoordinator.preserveCapturedPhoto(
            filesDir = filesDir,
            date = "2026-12-11",
            accountId = "user_lok",
            sessionId = "wake_sess_1",
            direction = "RIGHT",
            imageBytes = bytes2
        )

        assertTrue(rec1.evidenceId.startsWith("wk_ev_20261211_"))
        assertTrue(rec2.evidenceId.startsWith("wk_ev_20261211_"))
        assertNotEquals(rec1.evidenceId, rec2.evidenceId)
        assertTrue(rec1.filePath.contains("wakeup_evidence"))
        assertTrue(File(rec1.filePath).isFile)
        assertEquals(WakeUpSubmissionCoordinator.computeSha256Hex(bytes1), rec1.sha256)
        assertEquals(WakeUpVerificationState.SubmissionPipelineState.SAVED_LOCALLY, rec1.state)

        // Simulate app restart / navigation away by reloading from disk manifest
        val reloaded = WakeUpSubmissionCoordinator.loadRecord(filesDir, rec1.evidenceId)!!
        assertEquals(rec1.evidenceId, reloaded.evidenceId)
        assertEquals(rec1.submissionId, reloaded.submissionId)
        assertEquals(rec1.sha256, reloaded.sha256)
        assertEquals(WakeUpVerificationState.SubmissionPipelineState.SAVED_LOCALLY, reloaded.state)
    }

    @Test
    fun `upload failure and 404 never report uploaded true and retry safely after ack`() {
        val filesDir = tempFolder.newFolder("app_files_retry")
        val bytes = "jpeg-retry-evidence".toByteArray(Charsets.UTF_8)
        val saved = WakeUpSubmissionCoordinator.preserveCapturedPhoto(
            filesDir = filesDir,
            date = "2026-12-11",
            accountId = "user_lok",
            sessionId = "wake_sess_retry",
            direction = "UP",
            imageBytes = bytes
        )

        // 404 or missing explicit ack must NEVER be treated as uploaded=true
        val ack404 = WakeUpGeminiVisionClient.parseUploadAckResponse(404, null, "http://127.0.0.1:8765")
        assertFalse(ack404.uploaded)
        assertFalse(ack404.acknowledged)
        assertTrue(ack404.retryPending)

        val ackMissingFields = WakeUpGeminiVisionClient.parseUploadAckResponse(
            200,
            JSONObject().put("uploaded", true).put("acknowledged", false),
            "http://127.0.0.1:8765"
        )
        assertFalse(ackMissingFields.uploaded)
        assertFalse(ackMissingFields.acknowledged)

        val afterFail = WakeUpSubmissionCoordinator.uploadWithAcknowledgement(filesDir, saved) { ack404 }
        assertEquals(WakeUpVerificationState.SubmissionPipelineState.RETRY_PENDING, afterFail.state)
        assertFalse(afterFail.acknowledged)
        assertEquals(1, afterFail.retryCount)
        assertTrue(File(afterFail.filePath).isFile)

        // Retry with explicit server acknowledgement (acknowledged=true, evidence_id, submission_id)
        val validAck = WakeUpGeminiVisionClient.parseUploadAckResponse(
            200,
            JSONObject()
                .put("uploaded", true)
                .put("acknowledged", true)
                .put("evidence_id", saved.evidenceId)
                .put("submission_id", saved.submissionId)
                .put("storage_path", "local_pc/wake_sess_retry/ch.jpg"),
            "http://127.0.0.1:8765"
        )
        assertTrue(validAck.uploaded)
        assertTrue(validAck.acknowledged)

        val afterSuccess = WakeUpSubmissionCoordinator.uploadWithAcknowledgement(filesDir, afterFail) { validAck }
        assertEquals(WakeUpVerificationState.SubmissionPipelineState.ANALYZING_AI, afterSuccess.state)
        assertTrue(afterSuccess.acknowledged)
    }

    @Test
    fun `duplicate submission idempotency key matches across retries`() {
        val key = ProofAwardLedger.wakeUpIdempotencyKey("user_lok", "2026-12-11")
        assertEquals("wakeup_award_user_lok_2026-12-11", key)
        assertEquals(key, WakeUpAttemptRules.wakeUpAwardIdempotencyKey("user_lok", "2026-12-11"))

        val id1 = ProofAwardIdentity(
            activityId = "act_1",
            submissionId = "wk_sub_1",
            evidenceId = "wk_ev_1",
            idempotencyKey = key
        )
        val id2 = ProofAwardIdentity(
            activityId = "act_2",
            submissionId = "wk_sub_2",
            evidenceId = "wk_ev_2",
            idempotencyKey = key
        )
        assertTrue(id1.matches(id2))
    }

    @Test
    fun `approved verification credits verified ledger transaction and recoverable error surfaces Retry Points Credit`() {
        val filesDir = tempFolder.newFolder("app_files_reconcile")
        val bytes = "jpeg-reconcile-evidence".toByteArray(Charsets.UTF_8)
        val saved = WakeUpSubmissionCoordinator.preserveCapturedPhoto(
            filesDir = filesDir,
            date = "2026-12-11",
            accountId = "user_lok",
            sessionId = "wake_sess_rec",
            direction = "LEFT",
            imageBytes = bytes
        )

        // Simulate approved validation where points ledger write fails
        val failedLedger = WakeUpSubmissionCoordinator.applyValidationAndReconcilePoints(
            filesDir = filesDir,
            record = saved,
            validationStatus = "APPROVED"
        ) { rec ->
            ProofAwardLedger.WakeUpCreditReconciliationResult(
                success = false,
                status = "POINTS_CREDIT_RECONCILIATION_ERROR",
                transactionVerified = false,
                transactionId = null,
                idempotencyKey = rec.idempotencyKey,
                pointsAwarded = 0,
                recoverable = true,
                recoveryAction = WakeUpSubmissionCoordinator.RECOVERY_ACTION_RETRY_POINTS,
                errorMessage = "Simulated DB write failure"
            )
        }
        assertEquals(
            WakeUpVerificationState.SubmissionPipelineState.POINTS_CREDIT_RECONCILIATION_ERROR,
            failedLedger.state
        )
        assertEquals(0, failedLedger.pointsAwarded)
        assertEquals("", failedLedger.transactionId)

        val flow = WakeUpVerificationState(isDemoMode = false)
        flow.onEvidenceSavedLocally(failedLedger.evidenceId, failedLedger.submissionId)
        flow.onPointsCreditReconciliationError(failedLedger.lastError)
        assertEquals(WakeUpVerificationState.FlowPhase.FAILED, flow.phase)
        assertEquals(
            WakeUpVerificationState.SubmissionPipelineState.POINTS_CREDIT_RECONCILIATION_ERROR,
            flow.pipelineState
        )

        // Recover via Retry Points Credit -> transaction ID verified in ledger
        val expectedTxId = ProofAwardLedger.wakeUpTransactionId("user_lok", "2026-12-11")
        val recovered = WakeUpSubmissionCoordinator.retryPointsCredit(
            filesDir = filesDir,
            evidenceId = failedLedger.evidenceId
        ) { rec ->
            ProofAwardLedger.WakeUpCreditReconciliationResult(
                success = true,
                status = "APPROVED_POINTS_CREDITED",
                transactionVerified = true,
                transactionId = expectedTxId,
                idempotencyKey = rec.idempotencyKey,
                pointsAwarded = 15
            )
        }!!
        assertEquals(
            WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED,
            recovered.state
        )
        assertEquals(expectedTxId, recovered.transactionId)
        assertEquals(15, recovered.pointsAwarded)

        flow.onPointsCreditedAndVerified(recovered.transactionId, recovered.pointsAwarded)
        assertEquals(WakeUpVerificationState.FlowPhase.COMPLETED, flow.phase)
        assertEquals(
            WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED,
            flow.pipelineState
        )
        assertTrue(WakeUpAttemptRules.hasVerifiedLedgerCredit("APPROVED", recovered.transactionId))
        assertFalse(WakeUpAttemptRules.hasVerifiedLedgerCredit("APPROVED", ""))
    }
}
