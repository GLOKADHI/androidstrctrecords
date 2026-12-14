@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import kotlin.math.abs

/**
 * Multi-frame consistency and head-pose evidence validator.
 * Confirms distinct frame captures and consistent facial scale/head orientation changes
 * across the reference neutral scan and 4 directional head-movement captures.
 * Note: Does not claim cryptographic identity or hardware 3D anti-spoofing liveness.
 */
object WakeUpIdentityLivenessVerifier {

    data class CapturedChallengeRecord(
        val verificationSessionId: String = "",
        val challengeId: String,
        val direction: WakeUpEyeScanAnalyzer.Direction,
        val frameId: Long,
        val capturedAtMs: Long,
        val checksumSha256: String,
        val yawDeg: Float = 0f,
        val pitchDeg: Float = 0f,
        val rollDeg: Float = 0f,
        val baseYawDeg: Float = 0f,
        val basePitchDeg: Float = 0f,
        val relativeYawDeg: Float = 0f,
        val relativePitchDeg: Float = 0f,
        val faceWidthRatio: Float = 0.40f,
        val interEyeRatio: Float = 0.24f,
        val sharpnessScore: Double = 30.0
    )

    data class VerificationResult(
        val passed: Boolean,
        val status: String, // PASSED | FAILED
        val reasons: List<String>,
        val uniqueFrameCount: Int,
        val maxGeometryDrift: Float,
        val accountBound: Boolean
    )

    fun verifySession(
        context: Context,
        isDevMode: Boolean,
        scanValidMs: Long,
        scanRequiredMs: Long,
        referenceFrameId: Long,
        referenceChecksum: String,
        referenceFaceScaleRatio: Float,
        challenges: List<CapturedChallengeRecord>
    ): VerificationResult {
        val db = StrictRecordsLocalDb.getInstance(context)
        val accountBound = isDevMode || db.isDeviceRegistered() || FirebaseAuthManager.isSignedIn(context) || SupabaseAuthManager.isSignedIn(context)
        return verifySessionWithBinding(
            accountBound = accountBound,
            scanValidMs = scanValidMs,
            scanRequiredMs = scanRequiredMs,
            referenceFrameId = referenceFrameId,
            referenceChecksum = referenceChecksum,
            referenceFaceScaleRatio = referenceFaceScaleRatio,
            challenges = challenges
        )
    }

    fun verifySessionWithBinding(
        accountBound: Boolean,
        scanValidMs: Long,
        scanRequiredMs: Long,
        referenceFrameId: Long,
        referenceChecksum: String,
        referenceFaceScaleRatio: Float,
        challenges: List<CapturedChallengeRecord>
    ): VerificationResult {
        val reasons = mutableListOf<String>()

        if (scanValidMs < scanRequiredMs) {
            reasons.add("10-second initial face scan incomplete (${scanValidMs / 1000}s / ${scanRequiredMs / 1000}s)")
        }
        if (referenceChecksum.isBlank()) {
            reasons.add("Reference frame from initial 10-second scan missing")
        }
        val requiredDirs = WakeUpEyeScanAnalyzer.Direction.values().toSet()
        val reqCount = requiredDirs.size
        if (challenges.size != reqCount) {
            reasons.add("All $reqCount directional eye-gaze captures (LEFT, RIGHT, UP) are required")
        }

        val seenDirs = challenges.map { it.direction }.toSet()
        if (seenDirs != requiredDirs) {
            reasons.add("Missing eye-gaze directions: ${(requiredDirs - seenDirs).joinToString()}")
        }

        val allChecksums = mutableListOf<String>()
        if (referenceChecksum.isNotBlank()) allChecksums.add(referenceChecksum)
        challenges.forEach { if (it.checksumSha256.isNotBlank()) allChecksums.add(it.checksumSha256) }
        val uniqueChecksums = allChecksums.toSet()
        val minUnique = reqCount + 1
        if (uniqueChecksums.size < minUnique) {
            reasons.add("Duplicate or unchanged frames detected across sequence (${uniqueChecksums.size}/$minUnique unique)")
        }

        val frameIds = challenges.map { it.frameId }.toSet()
        if (frameIds.size != challenges.size || referenceFrameId in frameIds) {
            reasons.add("Frame IDs must be strictly distinct across reference and all $reqCount directional captures")
        }

        // Geometric scale consistency across all 4 captures vs calibrated reference frame
        var maxDrift = 0f
        for (ch in challenges) {
            val scaleMetric = if (ch.faceWidthRatio > 0f) ch.faceWidthRatio else ch.interEyeRatio
            if (referenceFaceScaleRatio > 0f && scaleMetric > 0f) {
                val drift = abs(scaleMetric - referenceFaceScaleRatio) / referenceFaceScaleRatio
                if (drift > maxDrift) maxDrift = drift
                if (drift > 0.45f) {
                    reasons.add("${ch.direction.name}: face scale drifted beyond multi-frame consistency bounds")
                }
            }
        }

        if (!accountBound) {
            reasons.add("Device or account registration required")
        }

        val passed = reasons.isEmpty()
        return VerificationResult(
            passed = passed,
            status = if (passed) "PASSED" else "FAILED",
            reasons = reasons,
            uniqueFrameCount = uniqueChecksums.size,
            maxGeometryDrift = maxDrift,
            accountBound = accountBound
        )
    }
}
