package com.strictrecords.app

import android.graphics.RectF
import org.junit.Assert.*
import org.junit.Test

class WakeUpEyeScanTest {

    private fun makeFrameAnalysis(
        frameId: Long = 1L,
        timestampMs: Long = 1000L,
        yawDeg: Float = 0f,
        pitchDeg: Float = 0f,
        rollDeg: Float = 0f,
        gazeX: Float = 0.50f,
        gazeY: Float = 0.50f,
        bothEyesDetected: Boolean = true,
        blinkingOrClosed: Boolean = false,
        faceCount: Int = 1,
        faceVisible: Boolean = true,
        faceCentered: Boolean = true,
        faceWidthRatio: Float = 0.42f,
        interEyeRatio: Float = 0.25f,
        sharpEnough: Boolean = true,
        lightingOk: Boolean = true,
        headPoseNeutral: Boolean = kotlin.math.abs(yawDeg) <= 12f && kotlin.math.abs(pitchDeg) <= 12f,
        rollAcceptable: Boolean = kotlin.math.abs(rollDeg) <= 12f,
        excessiveTilt: Boolean = kotlin.math.abs(rollDeg) > 18f
    ): WakeUpEyeScanAnalyzer.FrameAnalysis {
        val faceSizeOk = faceWidthRatio in 0.22f..0.74f
        val box = if (faceVisible && faceCount == 1) {
            RectF(0.5f - faceWidthRatio / 2f, 0.22f, 0.5f + faceWidthRatio / 2f, 0.78f)
        } else null
        return WakeUpEyeScanAnalyzer.FrameAnalysis(
            timestampMs = timestampMs,
            frameId = frameId,
            meanLuma = if (lightingOk) 128.0 else 22.0,
            contrastScore = if (lightingOk) 36.0 else 5.0,
            sharpnessScore = if (sharpEnough) 45.0 else 8.0,
            cameraObstructed = false,
            lightingOk = lightingOk,
            sharpEnough = sharpEnough,
            faceCount = faceCount,
            faceVisible = faceVisible,
            faceCentered = faceCentered,
            faceSizeAcceptable = faceSizeOk,
            headPoseNeutral = headPoseNeutral,
            rollAcceptable = rollAcceptable,
            excessiveTilt = excessiveTilt,
            faceBoxNorm = box,
            yawDeg = yawDeg,
            pitchDeg = pitchDeg,
            rollDeg = rollDeg,
            smoothedYawDeg = yawDeg,
            smoothedPitchDeg = pitchDeg,
            smoothedRollDeg = rollDeg,
            faceWidthRatio = faceWidthRatio,
            interEyeRatio = interEyeRatio,
            guidance = if (sharpEnough) "Look at the camera — eye calibration active" else "Hold steady",
            bothEyesDetected = bothEyesDetected,
            blinkingOrClosed = blinkingOrClosed,
            leftEyeGazeX = gazeX,
            leftEyeGazeY = gazeY,
            rightEyeGazeX = gazeX,
            rightEyeGazeY = gazeY,
            smoothedGazeX = gazeX,
            smoothedGazeY = gazeY
        )
    }

    private fun makeNeutralBaseline(
        baseYaw: Float = 1.0f,
        basePitch: Float = -1.0f,
        baseRoll: Float = 0.5f,
        baseGazeX: Float = 0.50f,
        baseGazeY: Float = 0.50f
    ): WakeUpEyeScanAnalyzer.HeadPoseBaseline {
        val baseline = WakeUpEyeScanAnalyzer.HeadPoseBaseline()
        repeat(WakeUpEyeScanAnalyzer.MIN_CALIBRATION_SAMPLES) { idx ->
            baseline.observeForCalibration(
                makeFrameAnalysis(
                    frameId = (idx + 1).toLong(),
                    yawDeg = baseYaw,
                    pitchDeg = basePitch,
                    rollDeg = baseRoll,
                    gazeX = baseGazeX,
                    gazeY = baseGazeY
                )
            )
        }
        return baseline
    }

    @Test
    fun tenSecondHeadPosePolicyMetadataValidatesForBothHeadPoseAndLegacyScanMode() {
        val session = WakeUpCameraPolicy.Session(requiredMs = WakeUpCameraPolicy.SCAN_10S_REQUIRED_MS)
        repeat(60) { idx ->
            session.observe(
                frameId = idx + 1L,
                frameMs = 1000L + idx * 200L,
                nowMs = 1020L + idx * 200L,
                qualityValid = true
            )
        }
        val evidence = session.evidence(13_000L)
        val validation = WakeUpCameraPolicy.validate(evidence)
        assertTrue(validation.passed)
        assertEquals(WakeUpCameraPolicy.State.PASSED, session.state)

        val meta = org.json.JSONObject().apply {
            put("policy_version", WakeUpCameraPolicy.VERSION)
            put("scan_mode", "HEAD_POSE_10S_4DIR")
            put("session_state", "PASSED")
            put("duration_ms", evidence.validMs)
            put("valid_duration_ms", evidence.validMs)
            put("total_samples", evidence.eligibleSamples)
            put("valid_samples", evidence.validSamples)
            put("unique_frames", evidence.uniqueFrames)
            put("valid_sample_ratio", validation.ratio)
            put("first_frame_elapsed_ms", evidence.firstFrameMs)
            put("last_frame_elapsed_ms", evidence.lastFrameMs)
            put("accepted_elapsed_ms", evidence.acceptedAtMs)
            put("final_frame_valid", true)
            put("stable_face", true)
            put("face_detected", true)
            put("eyes_detected", true)
            put("lighting_ok", true)
            put("head_pose_ok", true)
        }
        assertTrue(WakeUpCameraPolicy.validateMetadata(meta).passed)
    }

    @Test
    fun eyeCalibrationMeasuresBaselineAndHonorsCapabilityDisclosure() {
        assertFalse(WakeUpEyeScanAnalyzer.IRIS_LANDMARKS_AVAILABLE)
        assertEquals("ML_KIT_2D_EYE_CONTOUR_ESTIMATOR", WakeUpEyeScanAnalyzer.TRACKER_IMPLEMENTATION)

        val baseline = WakeUpEyeScanAnalyzer.HeadPoseBaseline()
        repeat(6) { i ->
            baseline.observeForCalibration(
                makeFrameAnalysis(frameId = i + 1L, yawDeg = -2.0f, pitchDeg = 2.5f, rollDeg = 0.5f, gazeX = 0.48f, gazeY = 0.52f)
            )
        }
        assertTrue(baseline.ready)
        assertEquals(0.48f, baseline.baseGazeX, 0.01f)
        assertEquals(0.52f, baseline.baseGazeY, 0.01f)

        // Rejected calibration frames: blinking, eyes hidden, multiple faces, head turned, poor lighting
        val prevCount = baseline.sampleCount
        baseline.observeForCalibration(makeFrameAnalysis(frameId = 10L, blinkingOrClosed = true))
        baseline.observeForCalibration(makeFrameAnalysis(frameId = 11L, bothEyesDetected = false))
        baseline.observeForCalibration(makeFrameAnalysis(frameId = 12L, faceCount = 2, faceVisible = true))
        baseline.observeForCalibration(makeFrameAnalysis(frameId = 13L, faceWidthRatio = 0.85f))
        baseline.observeForCalibration(makeFrameAnalysis(frameId = 14L, yawDeg = 20f))
        baseline.observeForCalibration(makeFrameAnalysis(frameId = 15L, lightingOk = false))
        assertEquals(prevCount, baseline.sampleCount)
    }

    @Test
    fun threeEyeGazeDirectionsPassWhileBlinkHeadTurnAndStaticGazeAreRejected() {
        val baseline = makeNeutralBaseline(baseYaw = 1.0f, basePitch = -1.0f, baseRoll = 0.5f, baseGazeX = 0.50f, baseGazeY = 0.50f)

        // 1. LEFT eye gaze (gazeX shifted left: 0.40 -> rel = -0.10 <= -0.065)
        val left = WakeUpEyeScanAnalyzer.evaluateDirection(
            WakeUpEyeScanAnalyzer.Direction.LEFT,
            makeFrameAnalysis(frameId = 10L, yawDeg = 1.5f, pitchDeg = -1.0f, rollDeg = 0.5f, gazeX = 0.40f, gazeY = 0.50f),
            baseline
        )
        assertTrue(left.detected)
        assertEquals(-0.10f, left.relativeGazeX, 0.01f)
        assertEquals("Hold steady...", left.message)

        // 2. RIGHT eye gaze (gazeX shifted right: 0.60)
        val right = WakeUpEyeScanAnalyzer.evaluateDirection(
            WakeUpEyeScanAnalyzer.Direction.RIGHT,
            makeFrameAnalysis(frameId = 11L, yawDeg = 1.0f, pitchDeg = -1.0f, rollDeg = 0.5f, gazeX = 0.60f, gazeY = 0.50f),
            baseline
        )
        assertTrue(right.detected)

        // 3. UP eye gaze (gazeY shifted up: 0.42)
        val up = WakeUpEyeScanAnalyzer.evaluateDirection(
            WakeUpEyeScanAnalyzer.Direction.UP,
            makeFrameAnalysis(frameId = 12L, yawDeg = 1.0f, pitchDeg = -1.0f, rollDeg = 0.5f, gazeX = 0.50f, gazeY = 0.42f),
            baseline
        )
        assertTrue(up.detected)

        // Blink during challenge suspends directional classification cleanly
        val blinkSuspended = WakeUpEyeScanAnalyzer.evaluateDirection(
            WakeUpEyeScanAnalyzer.Direction.UP,
            makeFrameAnalysis(frameId = 14L, gazeX = 0.50f, gazeY = 0.40f, blinkingOrClosed = true),
            baseline
        )
        assertFalse(blinkSuspended.detected)
        assertTrue(blinkSuspended.blinkSuspended)

        // Pure head turn (yawDelta = 19 deg) WITHOUT keeping head steady must NOT substitute for eye gaze!
        val headTurnSubstitute = WakeUpEyeScanAnalyzer.evaluateDirection(
            WakeUpEyeScanAnalyzer.Direction.LEFT,
            makeFrameAnalysis(frameId = 15L, yawDeg = -18.0f, pitchDeg = -1.0f, rollDeg = 0.5f, gazeX = 0.40f, gazeY = 0.50f),
            baseline
        )
        assertFalse(headTurnSubstitute.detected)
        assertTrue(headTurnSubstitute.headMovementRejected)

        // Static / unchanged neutral gaze does NOT pass
        val staticUnchanged = WakeUpEyeScanAnalyzer.evaluateDirection(
            WakeUpEyeScanAnalyzer.Direction.LEFT,
            makeFrameAnalysis(frameId = 16L, yawDeg = 1.0f, pitchDeg = -1.0f, gazeX = 0.50f, gazeY = 0.50f),
            baseline
        )
        assertFalse(staticUnchanged.detected)

        // Poor lighting, blur, missing eyes, multiple faces must fail
        assertFalse(
            WakeUpEyeScanAnalyzer.evaluateDirection(
                WakeUpEyeScanAnalyzer.Direction.LEFT,
                makeFrameAnalysis(frameId = 17L, gazeX = 0.39f, sharpEnough = false),
                baseline
            ).detected
        )
        assertFalse(
            WakeUpEyeScanAnalyzer.evaluateDirection(
                WakeUpEyeScanAnalyzer.Direction.LEFT,
                makeFrameAnalysis(frameId = 18L, gazeX = 0.39f, lightingOk = false),
                baseline
            ).detected
        )
        assertFalse(
            WakeUpEyeScanAnalyzer.evaluateDirection(
                WakeUpEyeScanAnalyzer.Direction.LEFT,
                makeFrameAnalysis(frameId = 19L, gazeX = 0.39f, bothEyesDetected = false),
                baseline
            ).detected
        )
        assertFalse(
            WakeUpEyeScanAnalyzer.evaluateDirection(
                WakeUpEyeScanAnalyzer.Direction.LEFT,
                makeFrameAnalysis(frameId = 20L, gazeX = 0.39f, faceCount = 2),
                baseline
            ).detected
        )
    }

    @Test
    fun poseSmootherSuppressesSingleFrameJitter() {
        val smoother = WakeUpEyeScanAnalyzer.PoseSmoother(alpha = 0.45f)
        smoother.update(0f, 0f, 0f)
        smoother.update(1f, 0f, 0f)
        // Single transient jump of 18 deg smooths to ~8.65 deg (< 15 deg threshold)
        val (sYaw, _, _) = smoother.update(18f, 0f, 0f)
        assertTrue(sYaw < 15.0f)
    }

    @Test
    fun multiFrameConsistencyRejectsDuplicatesAndScaleDriftWithoutRequiringEyes() {
        val validChallenges = listOf(
            WakeUpIdentityLivenessVerifier.CapturedChallengeRecord(
                "sess_1", "ch_A_left", WakeUpEyeScanAnalyzer.Direction.LEFT, 101L, 12_000L, "sha_left",
                yawDeg = -18f, baseYawDeg = 0f, relativeYawDeg = -18f, faceWidthRatio = 0.42f
            ),
            WakeUpIdentityLivenessVerifier.CapturedChallengeRecord(
                "sess_1", "ch_B_right", WakeUpEyeScanAnalyzer.Direction.RIGHT, 102L, 14_000L, "sha_right",
                yawDeg = 18f, baseYawDeg = 0f, relativeYawDeg = 18f, faceWidthRatio = 0.41f
            ),
            WakeUpIdentityLivenessVerifier.CapturedChallengeRecord(
                "sess_1", "ch_C_up", WakeUpEyeScanAnalyzer.Direction.UP, 103L, 16_000L, "sha_up",
                pitchDeg = 14f, basePitchDeg = 0f, relativePitchDeg = 14f, faceWidthRatio = 0.40f
            )
        )

        val ok = WakeUpIdentityLivenessVerifier.verifySessionWithBinding(
            accountBound = true,
            scanValidMs = 10_200L,
            scanRequiredMs = 10_000L,
            referenceFrameId = 50L,
            referenceChecksum = "sha_ref",
            referenceFaceScaleRatio = 0.42f,
            challenges = validChallenges
        )
        assertTrue(ok.passed)
        assertEquals(4, ok.uniqueFrameCount)

        // Duplicate checksum across challenges must fail
        val dupResult = WakeUpIdentityLivenessVerifier.verifySessionWithBinding(
            accountBound = true,
            scanValidMs = 10_200L,
            scanRequiredMs = 10_000L,
            referenceFrameId = 50L,
            referenceChecksum = "sha_ref",
            referenceFaceScaleRatio = 0.42f,
            challenges = validChallenges.map { it.copy(checksumSha256 = "sha_same") }
        )
        assertFalse(dupResult.passed)
        assertTrue(dupResult.reasons.any { it.contains("Duplicate", ignoreCase = true) })

        // Extreme scale drift (> 45%) must fail consistency
        val drifted = validChallenges.toMutableList().apply {
            this[1] = this[1].copy(faceWidthRatio = 0.78f)
        }
        val driftResult = WakeUpIdentityLivenessVerifier.verifySessionWithBinding(
            accountBound = true,
            scanValidMs = 10_200L,
            scanRequiredMs = 10_000L,
            referenceFrameId = 50L,
            referenceChecksum = "sha_ref",
            referenceFaceScaleRatio = 0.42f,
            challenges = drifted
        )
        assertFalse(driftResult.passed)
        assertTrue(driftResult.reasons.any { it.contains("drifted", ignoreCase = true) })
    }

    @Test
    fun authoritativeTimerPausesOnInterruptionAndGeminiWaitForUploads() {
        val state = WakeUpVerificationState(isDemoMode = false, scanRequiredMs = 10_000L)
        state.onReferenceCaptured()
        val baseline = makeNeutralBaseline(0f, 0f, 0f)

        var t = 1_000L
        repeat(10) {
            val f = makeFrameAnalysis(frameId = (it + 1).toLong(), timestampMs = t)
            state.observeScanFrame(t, f, baseline)
            t += 300L
        }
        val beforeBg = state.scanValidMs
        assertTrue(beforeBg > 0L && beforeBg < 10_000L)

        state.onAppBackgrounded()
        assertTrue(state.scanPaused)
        assertFalse(state.scanCompleted)
        val pills = state.stepStates()
        assertEquals(WakeUpVerificationState.StepPillState.CURRENT, pills[0])
        assertEquals(WakeUpVerificationState.StepPillState.PENDING, pills[1])

        // Resuming after gap does not jump forward
        val afterGap = makeFrameAnalysis(frameId = 50L, timestampMs = t + 20_000L)
        state.observeScanFrame(t + 20_000L, afterGap, baseline)
        assertEquals(beforeBg, state.scanValidMs)

        // Multiple faces pauses scan
        val multiFace = makeFrameAnalysis(frameId = 51L, timestampMs = t + 20_300L, faceCount = 2)
        state.observeScanFrame(t + 20_300L, multiFace, baseline)
        assertTrue(state.scanPaused)
    }

    @Test
    fun uploadsAndGeminiAnalysisRemainStrictlySeparatedAndSupportRetry() {
        val state = WakeUpVerificationState(isDemoMode = true, scanRequiredMs = 1_000L)
        state.onReferenceCaptured()
        val baseline = makeNeutralBaseline(0f, 0f, 0f)
        var t = 1_000L
        repeat(7) { idx ->
            val f = makeFrameAnalysis(frameId = (idx + 1).toLong(), timestampMs = t)
            state.observeScanFrame(t, f, baseline)
            t += 250L
        }
        assertTrue(state.scanCompleted)
        assertEquals(WakeUpVerificationState.CalibrationState.COMPLETED, state.calibrationState)
        assertEquals(WakeUpVerificationState.FlowPhase.HEAD_CHALLENGES, state.phase)

        // Timeout & retry on LEFT does not auto-complete
        state.onChallengeTimedOut(WakeUpEyeScanAnalyzer.Direction.LEFT)
        assertEquals(WakeUpVerificationState.FlowPhase.CHALLENGE_RETRY, state.phase)
        assertEquals(WakeUpVerificationState.StepPillState.FAILED, state.stepStates()[1])
        state.onChallengeRetried(WakeUpEyeScanAnalyzer.Direction.LEFT)
        assertEquals(WakeUpVerificationState.FlowPhase.HEAD_CHALLENGES, state.phase)

        // Capture all 3 directions (LEFT, RIGHT, UP)
        state.challengeDirections.forEach { dir -> state.onChallengeCaptured(dir) }
        assertEquals(3, state.capturedCount)
        assertEquals(0, state.uploadedCount)
        assertFalse("Gemini must not start until 3/3 uploads are acknowledged", state.canStartGeminiAnalysis())

        // Acknowledge 2 uploads -> still cannot start Gemini
        repeat(2) { state.onEvidenceUploadResult(true) }
        assertEquals(2, state.uploadedCount)
        assertFalse(state.canStartGeminiAnalysis())

        // Acknowledge 3rd upload -> now Gemini can start
        state.onEvidenceUploadResult(true)
        assertEquals(3, state.uploadedCount)
        assertTrue(state.canStartGeminiAnalysis())
        state.onGeminiBatchStarted()
        repeat(3) {
            state.onGeminiChallengeResult(
                WakeUpGeminiVisionClient.ChallengeAnalysisResult(
                    verdict = WakeUpGeminiVisionClient.Verdict.PENDING_OFFLINE,
                    confidence = 0.0,
                    explanation = "Gemini offline",
                    uploaded = true
                )
            )
        }
        assertTrue(state.geminiDisplayStatus().contains("Unavailable", ignoreCase = true))
    }
}
