@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import kotlin.math.min

/**
 * Single authoritative workflow state machine for Head-Pose Wake-Up Verification.
 *
 * Guarantees:
 * - Initial 10s face calibration scan progress derives solely from `scanValidMs`.
 * - Backgrounding or quality loss pauses progress honestly and never completes early.
 * - Head calibration, directional captures (0/4..4/4), evidence uploads (0/4..4/4),
 *   Gemini analysis, and multi-frame consistency remain strictly distinct states.
 * - Gemini analysis does not start until required captured evidence has been uploaded
 *   and acknowledged.
 */
class WakeUpVerificationState(
    val isDemoMode: Boolean,
    val scanRequiredMs: Long = 10_000L,
    randomizeDirections: Boolean = false
) {
    enum class FlowPhase {
        FACE_SCAN,
        HEAD_CHALLENGES,
        CHALLENGE_RETRY,
        FINALIZING,
        COMPLETED,
        FAILED
    }

    enum class SubmissionPipelineState {
        SAVED_LOCALLY,
        UPLOADING,
        AWAITING_ACK,
        ANALYZING_AI,
        APPROVED_POINTS_CREDITED,
        APPROVED_POINTS_CREDIT_ERROR,
        POINTS_CREDIT_RECONCILIATION_ERROR,
        REJECTED,
        RETRY_PENDING
    }

    enum class StepPillState { COMPLETED, CURRENT, PENDING, FAILED }

    enum class CalibrationState { IN_PROGRESS, COMPLETED, FAILED }

    enum class DirectionStatus { PENDING, ACTIVE, HOLDING, CAPTURED, RETRY }

    data class DetectionSnapshot(
        val faceDetected: Boolean = false,
        val faceCount: Int = 0,
        val facePositioned: Boolean = false,
        val headPoseTrackingActive: Boolean = false,
        val bothEyesDetected: Boolean = false,
        val eyeTrackingActive: Boolean = false,
        val blinkingOrClosed: Boolean = false,
        val yawDeg: Float = 0f,
        val pitchDeg: Float = 0f,
        val rollDeg: Float = 0f,
        val baseYawDeg: Float = 0f,
        val basePitchDeg: Float = 0f,
        val relYawDeg: Float = 0f,
        val relPitchDeg: Float = 0f,
        val gazeX: Float = 0.5f,
        val gazeY: Float = 0.5f,
        val baseGazeX: Float = 0.5f,
        val baseGazeY: Float = 0.5f,
        val relGazeX: Float = 0f,
        val relGazeY: Float = 0f,
        val adaptiveGuidance: String = "Look straight at the camera and keep your face centred.",
        val statusTag: String = "WAITING"
    )

    var phase: FlowPhase = FlowPhase.FACE_SCAN
        private set

    // Stage 1 authoritative timer & calibration
    var scanValidMs: Long = 0L
        private set
    var scanPaused: Boolean = false
        private set
    var pauseReason: String = ""
        private set
    var calibrationState: CalibrationState = CalibrationState.IN_PROGRESS
        private set
    var calibrationFailureReason: String = ""
        private set
    var firstFrameElapsedMs: Long = 0L
        private set
    var lastFrameElapsedMs: Long = 0L
        private set
    private var lastValidTickElapsedMs: Long = 0L
    var totalSamples: Int = 0
        private set
    var validSamples: Int = 0
        private set
    var hasReferenceFrame: Boolean = false
        private set

    // Stage 2 directional eye-gaze challenges (LEFT, RIGHT, UP)
    val challengeDirections = if (randomizeDirections) {
        listOf(
            WakeUpEyeScanAnalyzer.Direction.LEFT,
            WakeUpEyeScanAnalyzer.Direction.RIGHT,
            WakeUpEyeScanAnalyzer.Direction.UP
        ).shuffled()
    } else {
        listOf(
            WakeUpEyeScanAnalyzer.Direction.LEFT,
            WakeUpEyeScanAnalyzer.Direction.RIGHT,
            WakeUpEyeScanAnalyzer.Direction.UP
        )
    }
    val totalChallengeCount: Int
        get() = challengeDirections.size
    var currentChallengeIndex: Int = 0
        private set
    val directionStates = mutableMapOf(
        WakeUpEyeScanAnalyzer.Direction.LEFT to DirectionStatus.PENDING,
        WakeUpEyeScanAnalyzer.Direction.RIGHT to DirectionStatus.PENDING,
        WakeUpEyeScanAnalyzer.Direction.UP to DirectionStatus.PENDING
    )
    var holdProgressMs: Long = 0L
        private set
    var holdRequiredMs: Long = 600L
        private set
    var lastCaptureMessage: String = ""
        private set

    // Distinct pipeline counters
    var capturedCount: Int = 0
        private set
    var uploadedCount: Int = 0
        private set
    var uploadFailedCount: Int = 0
        private set
    var geminiRunning: Boolean = false
        private set
    var geminiStartedCount: Int = 0
        private set
    var geminiRespondedCount: Int = 0
        private set
    var geminiApprovedCount: Int = 0
        private set
    var geminiOfflineCount: Int = 0
        private set
    var geminiRetryNeededCount: Int = 0
        private set
    var consistencyRunning: Boolean = false
        private set
    var consistencyEvaluated: Boolean = false
        private set
    var consistencyPassed: Boolean = false
        private set
    var failureSummary: String = ""
        private set
    var identityVerifiedStreak: Int = 0
        private set
    var identityMismatchCount: Int = 0
        private set
    var identityStatusLabel: String = "Checking…"
        private set
    var identityMatchActive: Boolean = false
        private set
    var diagnosticStage: FaceBiometricEngine.VerificationDiagnosticStage =
        FaceBiometricEngine.VerificationDiagnosticStage.CAMERA_READY
        private set
    var retryInstruction: String = ""
        private set
    var registeredTemplateLoaded: Boolean = false
        private set

    // Authoritative submission & points reconciliation pipeline state
    var pipelineState: SubmissionPipelineState = SubmissionPipelineState.SAVED_LOCALLY
        private set
    var evidenceId: String = ""
        private set
    var submissionId: String = ""
        private set
    var acknowledgedByServer: Boolean = false
        private set
    var verifiedPointsTransactionId: String = ""
        private set
    var creditedPoints: Int = 0
        private set
    var pointsReconciliationError: String = ""
        private set
    var hasSavedEvidenceLocally: Boolean = false
        private set
    var queuedForBackgroundUpload: Boolean = false
        private set
    var pipelineRecord: EvidencePipelineRecord? = null
        private set

    fun onPipelineRecordUpdated(record: EvidencePipelineRecord) {
        this.pipelineRecord = record
        if (record.evidenceId.isNotBlank()) this.evidenceId = record.evidenceId
        if (record.submissionId.isNotBlank()) this.submissionId = record.submissionId
        this.acknowledgedByServer = record.isReceiptConfirmed
    }

    fun onEvidenceSavedLocally(evidenceId: String, submissionId: String) {
        this.evidenceId = evidenceId
        this.submissionId = submissionId
        this.hasSavedEvidenceLocally = evidenceId.isNotBlank()
        this.pipelineState = SubmissionPipelineState.SAVED_LOCALLY
    }

    fun onUploadStarted() {
        this.pipelineState = SubmissionPipelineState.UPLOADING
    }

    fun onAwaitingServerAck() {
        this.pipelineState = SubmissionPipelineState.AWAITING_ACK
    }

    fun onServerAcknowledged(evidenceId: String, submissionId: String) {
        if (evidenceId.isNotBlank()) this.evidenceId = evidenceId
        if (submissionId.isNotBlank()) this.submissionId = submissionId
        this.acknowledgedByServer = true
        this.pipelineState = SubmissionPipelineState.ANALYZING_AI
    }

    fun onUploadRetryPending(reason: String) {
        this.acknowledgedByServer = false
        this.pipelineState = SubmissionPipelineState.RETRY_PENDING
        if (reason.isNotBlank()) {
            this.retryInstruction = reason
        }
    }

    fun onLocalCaptureCompletedQueuedForUpload(reason: String = "") {
        this.queuedForBackgroundUpload = true
        this.acknowledgedByServer = false
        this.pipelineState = SubmissionPipelineState.AWAITING_ACK
        this.diagnosticStage = FaceBiometricEngine.VerificationDiagnosticStage.GEMMA_ANALYSIS_PENDING
        if (reason.isNotBlank()) {
            this.retryInstruction = reason
        }
        this.phase = FlowPhase.COMPLETED
    }

    fun syncUploadCountsFromPipeline(
        records: List<EvidencePipelineRecord>,
        trackedSubmissionIds: Set<String>
    ) {
        if (trackedSubmissionIds.isEmpty()) return
        val matching = records.filter { it.submissionId in trackedSubmissionIds }
        if (matching.isEmpty()) return
        val ackedCount = matching.count { rec ->
            rec.isReceiptConfirmed || (
                rec.serverAcknowledgement.isNotBlank() &&
                    rec.queueState in setOf(
                        PersistentUploadQueueManager.States.UPLOADED,
                        PersistentUploadQueueManager.States.SERVER_PROCESSING,
                        PersistentUploadQueueManager.States.AI_VALIDATION_PENDING,
                        PersistentUploadQueueManager.States.AI_VALIDATING,
                        PersistentUploadQueueManager.States.APPROVED,
                        PersistentUploadQueueManager.States.COMPLETED,
                        PersistentUploadQueueManager.States.MANUAL_REVIEW,
                        PersistentUploadQueueManager.States.REJECTED
                    )
                )
        }.coerceAtMost(totalChallengeCount)
        val failedCount = matching.count { rec ->
            rec.retryRequired || rec.failureKind != UploadFailureKind.NONE
        }.coerceAtMost(totalChallengeCount)
        uploadedCount = maxOf(uploadedCount, ackedCount)
        uploadFailedCount = failedCount
        if (uploadedCount >= totalChallengeCount) {
            acknowledgedByServer = true
            queuedForBackgroundUpload = false
            if (pipelineState in setOf(
                    SubmissionPipelineState.SAVED_LOCALLY,
                    SubmissionPipelineState.UPLOADING,
                    SubmissionPipelineState.AWAITING_ACK,
                    SubmissionPipelineState.RETRY_PENDING
                )
            ) {
                pipelineState = SubmissionPipelineState.ANALYZING_AI
            }
        }
    }

    fun onAnalyzingAiStarted() {
        this.pipelineState = SubmissionPipelineState.ANALYZING_AI
    }

    fun onPointsCreditedAndVerified(transactionId: String, points: Int) {
        this.verifiedPointsTransactionId = transactionId
        this.creditedPoints = points
        this.pointsReconciliationError = ""
        this.pipelineState = SubmissionPipelineState.APPROVED_POINTS_CREDITED
        onVerificationCommitted(true)
    }

    fun onPointsCreditReconciliationError(reason: String) {
        this.verifiedPointsTransactionId = ""
        this.creditedPoints = 0
        this.pointsReconciliationError = reason
        this.pipelineState = SubmissionPipelineState.POINTS_CREDIT_RECONCILIATION_ERROR
        markFailed("POINTS_CREDIT_RECONCILIATION_ERROR: $reason")
    }

    fun onSubmissionRejected(reason: String) {
        this.pipelineState = SubmissionPipelineState.REJECTED
        markFailed(reason.ifBlank { "Wake-up verification rejected" })
    }

    fun pipelineDisplayStatus(): String = when (pipelineState) {
        SubmissionPipelineState.SAVED_LOCALLY -> "SAVED_LOCALLY (${evidenceId.ifBlank { "pending" }})"
        SubmissionPipelineState.UPLOADING -> "UPLOADING ($uploadedCount/$totalChallengeCount)"
        SubmissionPipelineState.AWAITING_ACK ->
            if (queuedForBackgroundUpload) "$capturedCount/$totalChallengeCount captured · $uploadedCount/$totalChallengeCount uploaded (Queued for background upload)"
            else "AWAITING_ACK ($uploadedCount/$totalChallengeCount)"
        SubmissionPipelineState.ANALYZING_AI -> "ANALYZING_AI ($geminiRespondedCount/$totalChallengeCount)"
        SubmissionPipelineState.APPROVED_POINTS_CREDITED ->
            if (isDemoMode) "APPROVED_POINTS_CREDITED (Demo · 0 pts)"
            else "APPROVED_POINTS_CREDITED (+$creditedPoints pts · tx=$verifiedPointsTransactionId)"
        SubmissionPipelineState.APPROVED_POINTS_CREDIT_ERROR -> "APPROVED_POINTS_CREDIT_ERROR ($pointsReconciliationError)"
        SubmissionPipelineState.POINTS_CREDIT_RECONCILIATION_ERROR -> "POINTS_CREDIT_RECONCILIATION_ERROR ($pointsReconciliationError)"
        SubmissionPipelineState.REJECTED -> "REJECTED ($failureSummary)"
        SubmissionPipelineState.RETRY_PENDING -> "RETRY_PENDING ($retryInstruction)"
    }

    fun onCameraReady() {
        if (diagnosticStage == FaceBiometricEngine.VerificationDiagnosticStage.CAMERA_READY) {
            retryInstruction = ""
        }
    }

    fun onTemplateLoaded(loaded: Boolean) {
        registeredTemplateLoaded = loaded
        if (loaded && diagnosticStage.ordinal < FaceBiometricEngine.VerificationDiagnosticStage.REGISTERED_TEMPLATE_LOADED.ordinal) {
            diagnosticStage = FaceBiometricEngine.VerificationDiagnosticStage.REGISTERED_TEMPLATE_LOADED
        }
    }

    fun onGemmaAnalysisPending() {
        diagnosticStage = FaceBiometricEngine.VerificationDiagnosticStage.GEMMA_ANALYSIS_PENDING
    }

    fun onIdentityUpdate(update: LiveIdentitySequenceTracker.Update) {
        identityVerifiedStreak = update.consecutiveMatches
        identityMismatchCount = update.totalMismatchedFrames
        identityMatchActive = update.isIdentityConfirmed
        diagnosticStage = when (update.action) {
            LiveIdentitySequenceTracker.Action.CONTINUE_CONFIRMED -> FaceBiometricEngine.VerificationDiagnosticStage.IDENTITY_MATCHED
            LiveIdentitySequenceTracker.Action.CONTINUE_WARMING_UP ->
                if (update.consecutiveMatches > 0) FaceBiometricEngine.VerificationDiagnosticStage.IDENTITY_MATCHING
                else FaceBiometricEngine.VerificationDiagnosticStage.SINGLE_FACE_CONFIRMED
            LiveIdentitySequenceTracker.Action.PAUSE_NO_FACE -> FaceBiometricEngine.VerificationDiagnosticStage.CAMERA_READY
            LiveIdentitySequenceTracker.Action.REJECT_MULTIPLE_FACES -> FaceBiometricEngine.VerificationDiagnosticStage.FACE_DETECTED
            LiveIdentitySequenceTracker.Action.REJECT_IDENTITY_MISMATCH,
            LiveIdentitySequenceTracker.Action.REJECT_UNREGISTERED -> FaceBiometricEngine.VerificationDiagnosticStage.IDENTITY_MISMATCH
        }
        retryInstruction = when (update.action) {
            LiveIdentitySequenceTracker.Action.PAUSE_NO_FACE -> "Center your face cleanly inside the oval guide."
            LiveIdentitySequenceTracker.Action.REJECT_MULTIPLE_FACES -> "Keep only one person in camera view and retry."
            LiveIdentitySequenceTracker.Action.REJECT_IDENTITY_MISMATCH -> "Show only the enrolled user's face in even lighting."
            LiveIdentitySequenceTracker.Action.REJECT_UNREGISTERED -> "Enroll your face template before wake-up verification."
            else -> ""
        }
        identityStatusLabel = when (update.action) {
            LiveIdentitySequenceTracker.Action.CONTINUE_CONFIRMED -> "IDENTITY_MATCHED (${update.consecutiveMatches} frames)"
            LiveIdentitySequenceTracker.Action.CONTINUE_WARMING_UP -> if (update.consecutiveMatches > 0) "IDENTITY_MATCHING (${update.consecutiveMatches})…" else "IDENTITY_MATCHING…"
            LiveIdentitySequenceTracker.Action.PAUSE_NO_FACE -> "NO_FACE"
            LiveIdentitySequenceTracker.Action.REJECT_MULTIPLE_FACES -> "MULTIPLE_FACES (Rejected)"
            LiveIdentitySequenceTracker.Action.REJECT_IDENTITY_MISMATCH -> "IDENTITY_MISMATCH"
            LiveIdentitySequenceTracker.Action.REJECT_UNREGISTERED -> "FACE_NOT_REGISTERED"
        }
    }

    var latestDetection: DetectionSnapshot = DetectionSnapshot()
        private set

    val remainingMs: Long
        get() = (scanRequiredMs - scanValidMs).coerceAtLeast(0L)

    val completedSeconds: Double
        get() = scanValidMs / 1000.0

    val remainingSeconds: Double
        get() = remainingMs / 1000.0

    val scanProgressPercent: Int
        get() = ((scanValidMs * 100L) / scanRequiredMs).toInt().coerceIn(0, 100)

    val scanCompleted: Boolean
        get() = scanValidMs >= scanRequiredMs && hasReferenceFrame && calibrationState == CalibrationState.COMPLETED

    fun onReferenceCaptured() {
        hasReferenceFrame = true
    }

    fun onAppBackgrounded() {
        lastValidTickElapsedMs = 0L
        holdProgressMs = 0L
        if (phase == FlowPhase.FACE_SCAN && !scanCompleted) {
            scanPaused = true
            pauseReason = "Scan paused · App backgrounded"
        }
    }

    fun markCalibrationFailed(reason: String) {
        calibrationState = CalibrationState.FAILED
        calibrationFailureReason = reason
        markFailed(reason)
    }

    fun markFailed(reason: String) {
        lastValidTickElapsedMs = 0L
        holdProgressMs = 0L
        geminiRunning = false
        consistencyRunning = false
        failureSummary = reason
        phase = FlowPhase.FAILED
    }

    fun updateDetection(
        analysis: WakeUpEyeScanAnalyzer.FrameAnalysis,
        baseline: WakeUpEyeScanAnalyzer.HeadPoseBaseline? = null
    ) {
        val positioned = analysis.isUsableFaceForPose
        val baseYaw = baseline?.baseYawDeg ?: 0f
        val basePitch = baseline?.basePitchDeg ?: 0f
        val baseGx = baseline?.baseGazeX ?: 0.5f
        val baseGy = baseline?.baseGazeY ?: 0.5f
        latestDetection = DetectionSnapshot(
            faceDetected = analysis.faceVisible,
            faceCount = analysis.faceCount,
            facePositioned = positioned,
            headPoseTrackingActive = analysis.isUsableFaceForPose,
            bothEyesDetected = analysis.bothEyesDetected,
            eyeTrackingActive = analysis.eyeTrackingActive,
            blinkingOrClosed = analysis.blinkingOrClosed,
            yawDeg = analysis.smoothedYawDeg,
            pitchDeg = analysis.smoothedPitchDeg,
            rollDeg = analysis.smoothedRollDeg,
            baseYawDeg = baseYaw,
            basePitchDeg = basePitch,
            relYawDeg = analysis.smoothedYawDeg - baseYaw,
            relPitchDeg = analysis.smoothedPitchDeg - basePitch,
            gazeX = analysis.smoothedGazeX,
            gazeY = analysis.smoothedGazeY,
            baseGazeX = baseGx,
            baseGazeY = baseGy,
            relGazeX = analysis.smoothedGazeX - baseGx,
            relGazeY = analysis.smoothedGazeY - baseGy,
            adaptiveGuidance = analysis.guidance,
            statusTag = when {
                analysis.faceCount > 1 -> "MULTI_FACE"
                !analysis.faceVisible -> "NO_FACE"
                !analysis.bothEyesDetected -> "EYES_HIDDEN"
                analysis.blinkingOrClosed -> "BLINK"
                !analysis.lightingOk -> "LIGHTING"
                !analysis.faceCentered || !analysis.faceSizeAcceptable -> "POSITION"
                analysis.excessiveTilt || (phase == FlowPhase.FACE_SCAN && !analysis.headPoseNeutral) -> "POSE"
                !analysis.sharpEnough -> "BLUR"
                else -> "TRACKING"
            }
        )
        if (!identityMatchActive && diagnosticStage != FaceBiometricEngine.VerificationDiagnosticStage.IDENTITY_MISMATCH) {
            diagnosticStage = when {
                !analysis.faceVisible -> FaceBiometricEngine.VerificationDiagnosticStage.CAMERA_READY
                analysis.faceCount > 1 -> FaceBiometricEngine.VerificationDiagnosticStage.FACE_DETECTED
                !analysis.isScanFrameValid -> FaceBiometricEngine.VerificationDiagnosticStage.SINGLE_FACE_CONFIRMED
                registeredTemplateLoaded -> FaceBiometricEngine.VerificationDiagnosticStage.REGISTERED_TEMPLATE_LOADED
                else -> FaceBiometricEngine.VerificationDiagnosticStage.IMAGE_QUALITY_PASSED
            }
        }
    }

    fun observeScanFrame(
        nowElapsedMs: Long,
        analysis: WakeUpEyeScanAnalyzer.FrameAnalysis,
        baseline: WakeUpEyeScanAnalyzer.HeadPoseBaseline
    ): Boolean {
        if (phase != FlowPhase.FACE_SCAN) return false
        totalSamples++
        if (firstFrameElapsedMs == 0L) firstFrameElapsedMs = nowElapsedMs
        lastFrameElapsedMs = nowElapsedMs
        updateDetection(analysis, baseline)

        if (!analysis.isScanFrameValid) {
            lastValidTickElapsedMs = 0L
            scanPaused = true
            pauseReason = "Scan paused · ${analysis.guidance}"
            return false
        }

        validSamples++
        scanPaused = false
        pauseReason = ""
        if (lastValidTickElapsedMs > 0L && nowElapsedMs > lastValidTickElapsedMs) {
            val delta = min(nowElapsedMs - lastValidTickElapsedMs, 450L)
            scanValidMs = (scanValidMs + delta).coerceAtMost(scanRequiredMs)
        }
        lastValidTickElapsedMs = nowElapsedMs

        if (scanValidMs >= scanRequiredMs && hasReferenceFrame && baseline.ready) {
            calibrationState = CalibrationState.COMPLETED
            phase = FlowPhase.HEAD_CHALLENGES
            currentChallengeIndex = 0
            holdProgressMs = 0L
            challengeDirections.forEachIndexed { idx, dir ->
                directionStates[dir] = if (idx == 0) DirectionStatus.ACTIVE else DirectionStatus.PENDING
            }
            return true
        }
        return false
    }

    fun updateChallengeHold(
        dir: WakeUpEyeScanAnalyzer.Direction,
        holding: Boolean,
        elapsedHoldMs: Long,
        requiredHoldMs: Long
    ) {
        if (phase != FlowPhase.HEAD_CHALLENGES) return
        holdRequiredMs = requiredHoldMs
        holdProgressMs = if (holding) elapsedHoldMs.coerceIn(0L, requiredHoldMs) else 0L
        directionStates[dir] = if (holding) DirectionStatus.HOLDING else DirectionStatus.ACTIVE
    }

    fun onChallengeCaptured(dir: WakeUpEyeScanAnalyzer.Direction) {
        holdProgressMs = 0L
        lastCaptureMessage = "${dir.name} captured successfully"
        directionStates[dir] = DirectionStatus.CAPTURED
        capturedCount = directionStates.values.count { it == DirectionStatus.CAPTURED }
        if (currentChallengeIndex + 1 < challengeDirections.size) {
            currentChallengeIndex++
            directionStates[challengeDirections[currentChallengeIndex]] = DirectionStatus.ACTIVE
            phase = FlowPhase.HEAD_CHALLENGES
        } else {
            phase = FlowPhase.FINALIZING
        }
    }

    fun onChallengeTimedOut(dir: WakeUpEyeScanAnalyzer.Direction) {
        holdProgressMs = 0L
        directionStates[dir] = DirectionStatus.RETRY
        phase = FlowPhase.CHALLENGE_RETRY
    }

    fun onChallengeRetried(dir: WakeUpEyeScanAnalyzer.Direction) {
        holdProgressMs = 0L
        lastCaptureMessage = ""
        directionStates[dir] = DirectionStatus.ACTIVE
        phase = FlowPhase.HEAD_CHALLENGES
    }

    fun onEvidenceUploadResult(uploaded: Boolean) {
        if (uploaded) {
            uploadedCount = (uploadedCount + 1).coerceAtMost(totalChallengeCount)
        } else {
            uploadFailedCount = (uploadFailedCount + 1).coerceAtMost(totalChallengeCount)
        }
    }

    fun canStartGeminiAnalysis(): Boolean =
        capturedCount == totalChallengeCount && uploadedCount == totalChallengeCount

    fun onGeminiBatchStarted() {
        if (!canStartGeminiAnalysis()) return
        geminiRunning = true
    }

    fun onGeminiChallengeResult(res: WakeUpGeminiVisionClient.ChallengeAnalysisResult) {
        geminiStartedCount = (geminiStartedCount + 1).coerceAtMost(totalChallengeCount)
        geminiRespondedCount = (geminiRespondedCount + 1).coerceAtMost(totalChallengeCount)
        if (geminiRespondedCount >= totalChallengeCount) geminiRunning = false
        when (res.verdict) {
            WakeUpGeminiVisionClient.Verdict.APPROVED -> geminiApprovedCount = (geminiApprovedCount + 1).coerceAtMost(totalChallengeCount)
            WakeUpGeminiVisionClient.Verdict.PENDING_OFFLINE -> geminiOfflineCount = (geminiOfflineCount + 1).coerceAtMost(totalChallengeCount)
            WakeUpGeminiVisionClient.Verdict.REJECTED,
            WakeUpGeminiVisionClient.Verdict.NEEDS_RETRY -> geminiRetryNeededCount = (geminiRetryNeededCount + 1).coerceAtMost(totalChallengeCount)
            else -> Unit
        }
    }

    fun onConsistencyStarted() {
        consistencyRunning = true
    }

    fun onConsistencyEvaluated(passed: Boolean, reason: String = "") {
        consistencyRunning = false
        consistencyEvaluated = true
        consistencyPassed = passed
        if (!passed && reason.isNotBlank()) failureSummary = reason
    }

    fun onVerificationCommitted(passed: Boolean, reason: String = "") {
        if (passed) {
            phase = FlowPhase.COMPLETED
            if (isDemoMode) {
                pipelineState = SubmissionPipelineState.APPROVED_POINTS_CREDITED
            }
            if (geminiOfflineCount > 0 || geminiApprovedCount < totalChallengeCount) {
                diagnosticStage = FaceBiometricEngine.VerificationDiagnosticStage.GEMMA_ANALYSIS_PENDING
            } else {
                diagnosticStage = FaceBiometricEngine.VerificationDiagnosticStage.VERIFICATION_COMPLETE
            }
            retryInstruction = ""
        } else {
            if (pipelineState != SubmissionPipelineState.POINTS_CREDIT_RECONCILIATION_ERROR &&
                pipelineState != SubmissionPipelineState.APPROVED_POINTS_CREDIT_ERROR &&
                pipelineState != SubmissionPipelineState.RETRY_PENDING
            ) {
                pipelineState = SubmissionPipelineState.REJECTED
            }
            markFailed(reason.ifBlank { "Verification incomplete" })
        }
    }

    fun stepStates(): List<StepPillState> {
        val scanState = when {
            phase == FlowPhase.FAILED && !scanCompleted -> StepPillState.FAILED
            scanCompleted -> StepPillState.COMPLETED
            phase == FlowPhase.FACE_SCAN -> StepPillState.CURRENT
            else -> StepPillState.COMPLETED
        }
        val challengeState = when {
            phase == FlowPhase.CHALLENGE_RETRY -> StepPillState.FAILED
            phase == FlowPhase.FAILED && capturedCount < totalChallengeCount && scanCompleted -> StepPillState.FAILED
            capturedCount == totalChallengeCount -> StepPillState.COMPLETED
            phase == FlowPhase.HEAD_CHALLENGES -> StepPillState.CURRENT
            else -> StepPillState.PENDING
        }
        val geminiDone = geminiRespondedCount == totalChallengeCount && geminiApprovedCount == totalChallengeCount
        val geminiState = when {
            geminiRetryNeededCount > 0 || (phase == FlowPhase.FAILED && capturedCount == totalChallengeCount && !geminiDone) -> StepPillState.FAILED
            geminiDone -> StepPillState.COMPLETED
            phase == FlowPhase.FINALIZING -> StepPillState.CURRENT
            else -> StepPillState.PENDING
        }
        val consistencyState = when {
            consistencyEvaluated && !consistencyPassed -> StepPillState.FAILED
            phase == FlowPhase.COMPLETED && consistencyPassed -> StepPillState.COMPLETED
            consistencyRunning || (phase == FlowPhase.FINALIZING && geminiDone) -> StepPillState.CURRENT
            else -> StepPillState.PENDING
        }
        return listOf(scanState, challengeState, geminiState, consistencyState)
    }

    fun headerSubtitle(): String = when (phase) {
        FlowPhase.FACE_SCAN -> if (scanPaused) "Step 1 of 4 — Eye Calibration & 10s Scan (Paused)" else "Step 1 of 4 — 10-second eye scan & calibration"
        FlowPhase.HEAD_CHALLENGES -> "Step 2 of 4 — Calibrated Eye Gaze (${currentChallengeIndex + 1}/$totalChallengeCount)"
        FlowPhase.CHALLENGE_RETRY -> "Step 2 of 4 — Calibrated Eye Gaze (Retry)"
        FlowPhase.FINALIZING -> if (uploadedCount < totalChallengeCount) "Step 3 of 4 — Uploading Evidence ($uploadedCount/$totalChallengeCount)"
        else if (geminiRespondedCount < totalChallengeCount) "Step 3 of 4 — Gemini Vision Analysis"
        else "Step 4 of 4 — Multi-Frame Consistency"
        FlowPhase.COMPLETED -> if (isDemoMode) "Demo proof validated ✓ (non-scoring)"
        else if (queuedForBackgroundUpload && uploadedCount < totalChallengeCount) "$capturedCount/$totalChallengeCount captured · $uploadedCount/$totalChallengeCount uploaded (Queued for background upload)"
        else "Step 4 of 4 — Proof Validated ✓"
        FlowPhase.FAILED -> if (isDemoMode) "Demo proof NOT validated ✗ — retry required" else "Proof NOT validated ✗ — retry required"
    }

    fun initialScanDisplayStatus(): String = when {
        scanCompleted -> "Completed"
        scanPaused -> "In progress (Paused)"
        else -> "In progress"
    }

    fun calibrationDisplayStatus(): String = when (calibrationState) {
        CalibrationState.COMPLETED -> "Completed"
        CalibrationState.FAILED -> "Failed"
        CalibrationState.IN_PROGRESS -> "In progress"
    }

    fun geminiDisplayStatus(): String = when {
        capturedCount < totalChallengeCount -> "GEMMA_ANALYSIS_PENDING"
        queuedForBackgroundUpload && uploadedCount < totalChallengeCount ->
            "PENDING_MODEL ($uploadedCount/$totalChallengeCount uploaded · Queued for background upload)"
        uploadedCount < totalChallengeCount && uploadFailedCount > 0 -> "PENDING_MODEL (preserved locally $uploadedCount/$totalChallengeCount)"
        uploadedCount < totalChallengeCount -> "GEMMA_ANALYSIS_PENDING (uploading $uploadedCount/$totalChallengeCount)"
        geminiOfflineCount > 0 && geminiApprovedCount < totalChallengeCount -> "PENDING_MODEL (Service Unavailable — preserved for retry)"
        geminiRetryNeededCount > 0 -> "Retry Needed ($geminiApprovedCount/$totalChallengeCount approved)"
        geminiRunning || geminiRespondedCount < totalChallengeCount -> "Running ($geminiRespondedCount/$totalChallengeCount)"
        geminiApprovedCount == totalChallengeCount -> "Completed ($totalChallengeCount/$totalChallengeCount approved)"
        else -> "PENDING_MODEL ($geminiApprovedCount/$totalChallengeCount)"
    }

    fun consistencyDisplayStatus(): String = when {
        consistencyRunning -> "Running"
        !consistencyEvaluated -> "Pending"
        consistencyPassed -> "Completed (${totalChallengeCount + 1}/${totalChallengeCount + 1} distinct frames)"
        else -> "Failed"
    }
}
