@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure biometric vector & calibration math (shared across Android runtime & JVM tests).
 * Generates a 128-D L2-normalized descriptor combining:
 * - 32-D scale/rotation-invariant craniofacial geometry proportions & triangle angles
 * - 96-D affine eye-aligned illumination-normalized gradient orientation & region texture
 * Note: This is an on-device ML Kit landmark + aligned descriptor pipeline (not a cloud
 * service or LLM text prompt).
 */
object FaceDescriptorRules {
    const val EMBEDDING_DIM = 128
    const val GEOMETRY_DIM = 32
    const val APPEARANCE_DIM = 96
    const val MODEL_NAME = "MLKit-16.1.7-AlignedCraniofacial128"
    const val PATCH_SIZE = 48

    // Calibrated thresholds for normalized cosine distance & Euclidean distance
    const val VERIFY_COSINE_THRESHOLD = 0.84f
    const val ENROLL_SELF_CONSISTENCY_THRESHOLD = 0.86f
    const val VERIFY_MAX_EUCLIDEAN_DISTANCE = 0.565f

    fun l2Normalize(vec: FloatArray): FloatArray {
        val out = vec.copyOf()
        var sumSq = 0.0
        for (v in out) sumSq += v.toDouble() * v.toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm > 1e-6f) {
            for (i in out.indices) out[i] = out[i] / norm
        }
        return out
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 1e-8) (dot / denom).toFloat().coerceIn(-1f, 1f) else 0f
    }

    fun euclideanDistance(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return Float.MAX_VALUE
        var sum = 0.0
        for (i in a.indices) {
            val d = a[i].toDouble() - b[i].toDouble()
            sum += d * d
        }
        return sqrt(sum).toFloat()
    }

    fun centroid(vectors: List<FloatArray>): FloatArray {
        if (vectors.isEmpty()) return FloatArray(EMBEDDING_DIM)
        val dim = vectors.first().size
        val sum = FloatArray(dim)
        var valid = 0
        for (v in vectors) {
            if (v.size != dim) continue
            for (i in 0 until dim) sum[i] += v[i]
            valid++
        }
        if (valid == 0) return FloatArray(dim)
        for (i in 0 until dim) sum[i] /= valid.toFloat()
        return l2Normalize(sum)
    }

    fun isEnrollmentConsistent(frames: List<FloatArray>): Pair<Boolean, Float> {
        if (frames.size < 2) return false to 0f
        var minPair = 1.0f
        for (i in frames.indices) {
            for (j in i + 1 until frames.size) {
                val sim = cosineSimilarity(frames[i], frames[j])
                if (sim < minPair) minPair = sim
            }
        }
        return (minPair >= ENROLL_SELF_CONSISTENCY_THRESHOLD) to minPair
    }

    fun matchesTemplate(
        enrolled: FloatArray,
        probeFrames: List<FloatArray>,
        threshold: Float = VERIFY_COSINE_THRESHOLD,
        maxDistance: Float = VERIFY_MAX_EUCLIDEAN_DISTANCE
    ): Triple<Boolean, Float, Float> {
        if (enrolled.size != EMBEDDING_DIM || probeFrames.isEmpty()) return Triple(false, 0f, Float.MAX_VALUE)
        val probeMean = centroid(probeFrames)
        val sims = probeFrames.map { cosineSimilarity(enrolled, it) }.sorted()
        val minSim = sims.first()
        val medianSim = sims[sims.size / 2]
        val centroidSim = cosineSimilarity(enrolled, probeMean)
        val effectiveSim = 0.6f * centroidSim + 0.4f * medianSim
        val dist = euclideanDistance(enrolled, probeMean)
        val perFrameMatchCount = sims.count { it >= (threshold - 0.02f) }
        val majorityConsistent = probeFrames.size == 1 || (minSim >= (threshold - 0.06f) && perFrameMatchCount * 4 >= probeFrames.size * 3)
        val matched = effectiveSim >= threshold &&
            dist <= maxDistance &&
            medianSim >= (threshold - 0.03f) &&
            majorityConsistent
        return Triple(matched, effectiveSim, dist)
    }

    fun isVerificationMatch(
        a: FloatArray,
        b: FloatArray,
        threshold: Float = VERIFY_COSINE_THRESHOLD
    ): Boolean {
        return a.size == b.size && a.isNotEmpty() && cosineSimilarity(a, b) >= threshold
    }

    /**
     * Combines 32-D craniofacial landmark geometry with an eye-aligned 48x48 luminance patch
     * (4x4 spatial cell 4-bin Sobel orientation + 4x8 illumination-normalized appearance means).
     */
    fun computeDescriptor(
        alignedPatch48: DoubleArray,
        geometry32: FloatArray
    ): FloatArray {
        require(alignedPatch48.size == PATCH_SIZE * PATCH_SIZE) { "Expected 48x48 aligned patch" }
        require(geometry32.size == GEOMETRY_DIM) { "Expected 32 geometry features" }

        // Zero-mean, unit-variance normalize patch to suppress global brightness shift
        var mean = 0.0
        for (v in alignedPatch48) mean += v
        mean /= alignedPatch48.size
        var varSum = 0.0
        for (v in alignedPatch48) {
            val d = v - mean
            varSum += d * d
        }
        val std = max(1e-3, sqrt(varSum / alignedPatch48.size))
        val normPatch = DoubleArray(alignedPatch48.size) { i -> (alignedPatch48[i] - mean) / std }

        // 1. 4x4 grid x 4 orientation bins (0, 45, 90, 135 deg) = 64 dims
        val appearance = FloatArray(APPEARANCE_DIM)
        val cellW = PATCH_SIZE / 4 // 12
        for (cy in 0 until 4) {
            for (cx in 0 until 4) {
                val cellIdx = (cy * 4 + cx) * 4
                for (y in cy * cellW until (cy + 1) * cellW) {
                    val yy = y.coerceIn(1, PATCH_SIZE - 2)
                    for (x in cx * cellW until (cx + 1) * cellW) {
                        val xx = x.coerceIn(1, PATCH_SIZE - 2)
                        val gx = normPatch[yy * PATCH_SIZE + (xx + 1)] - normPatch[yy * PATCH_SIZE + (xx - 1)]
                        val gy = normPatch[(yy + 1) * PATCH_SIZE + xx] - normPatch[(yy - 1) * PATCH_SIZE + xx]
                        val mag = sqrt(gx * gx + gy * gy).toFloat()
                        var angle = atan2(gy, gx) * 180.0 / PI
                        if (angle < 0) angle += 180.0
                        val bin = ((angle / 45.0).toInt()).coerceIn(0, 3)
                        appearance[cellIdx + bin] += mag
                    }
                }
            }
        }

        // 2. 4x8 downsampled appearance intensity means (symmetric/asymmetric lighting shape) = 32 dims
        val blockH = PATCH_SIZE / 4 // 12
        val blockW = PATCH_SIZE / 8 // 6
        for (by in 0 until 4) {
            for (bx in 0 until 8) {
                var sum = 0.0
                for (y in by * blockH until (by + 1) * blockH) {
                    for (x in bx * blockW until (bx + 1) * blockW) {
                        sum += normPatch[y * PATCH_SIZE + x]
                    }
                }
                appearance[64 + by * 8 + bx] = (sum / (blockH * blockW)).toFloat()
            }
        }

        val geomNorm = l2Normalize(geometry32)
        val appNorm = l2Normalize(appearance)
        val combined = FloatArray(EMBEDDING_DIM)
        for (i in 0 until GEOMETRY_DIM) combined[i] = geomNorm[i] * 0.45f
        for (i in 0 until APPEARANCE_DIM) combined[GEOMETRY_DIM + i] = appNorm[i] * 0.55f
        return l2Normalize(combined)
    }
}

/**
 * Pure multi-frame presentation-attack detection (PAD) and quality gate rules.
 * Checks: zero/multiple faces, occlusion, low lighting/sharpness, repeated frames,
 * rectangular phone-screen/print borders + specular glare, abrupt replay jumps,
 * and active randomized liveness challenge responsiveness.
 */
object PresentationAttackRules {

    enum class ActiveChallenge(val instruction: String) {
        BLINK_ONCE("Blink naturally once while looking forward"),
        TURN_SLIGHTLY_LEFT("Turn head slightly left, then return"),
        TURN_SLIGHTLY_RIGHT("Turn head slightly right, then return"),
        LOOK_UP_NOD("Tilt head slightly up, then look straight")
    }

    enum class SpoofVerdict {
        APPROVED,
        REJECTED,
        NEEDS_RETRY,
        NEEDS_REVIEW
    }

    data class FrameObservation(
        val frameId: Long,
        val timestampMs: Long,
        val sha256: String,
        val meanLuma: Double,
        val contrastScore: Double,
        val sharpnessScore: Double,
        val faceCount: Int,
        val faceCentered: Boolean,
        val faceSizeOk: Boolean,
        val occludedOrMissingLandmarks: Boolean,
        val yawDeg: Float,
        val pitchDeg: Float,
        val rollDeg: Float,
        val leftEyeOpenProb: Float,
        val rightEyeOpenProb: Float,
        val noseTipNormX: Float,
        val noseTipNormY: Float,
        val eyesMidNormX: Float,
        val eyesMidNormY: Float,
        val madFromPrev: Double = -1.0,
        val bezelEdgeScore: Double = 0.0,
        val glareRatio: Double = 0.0,
        val upperTextureVar: Double = 20.0,
        val lowerTextureVar: Double = 20.0,
        val promptIssuedAtMs: Long = 0L
    )

    data class PadDecision(
        val verdict: SpoofVerdict,
        val reasonCode: String,
        val userMessage: String,
        val uniqueFrameCount: Int,
        val flags: List<String>
    )

    fun selectRandomizedChallenges(seedMs: Long = System.currentTimeMillis()): List<ActiveChallenge> {
        val secondary = listOf(
            ActiveChallenge.TURN_SLIGHTLY_LEFT,
            ActiveChallenge.TURN_SLIGHTLY_RIGHT,
            ActiveChallenge.LOOK_UP_NOD
        )
        val idx = ((seedMs / 13L).toInt().let { if (it < 0) -it else it }) % secondary.size
        return listOf(ActiveChallenge.BLINK_ONCE, secondary[idx])
    }

    fun evaluateSequence(
        observations: List<FrameObservation>,
        requiredChallenges: List<ActiveChallenge> = emptyList(),
        requireMotionVariation: Boolean = true
    ): PadDecision {
        if (observations.isEmpty()) {
            return PadDecision(
                verdict = SpoofVerdict.NEEDS_RETRY,
                reasonCode = "NO_FRAMES_CAPTURED",
                userMessage = "No camera frames captured. Please try again.",
                uniqueFrameCount = 0,
                flags = listOf("NO_FRAMES")
            )
        }

        val flags = mutableListOf<String>()

        if (observations.any { it.faceCount > 1 }) {
            return PadDecision(
                verdict = SpoofVerdict.REJECTED,
                reasonCode = "MULTIPLE_FACES",
                userMessage = "Multiple faces detected. Only the registered user must be in view.",
                uniqueFrameCount = observations.map { it.sha256 }.filter { it.isNotBlank() }.toSet().size,
                flags = listOf("MULTIPLE_FACES")
            )
        }
        if (observations.all { it.faceCount == 0 }) {
            return PadDecision(
                verdict = SpoofVerdict.NEEDS_RETRY,
                reasonCode = "NO_FACE",
                userMessage = "No face detected. Position your face clearly in the guide.",
                uniqueFrameCount = observations.map { it.sha256 }.filter { it.isNotBlank() }.toSet().size,
                flags = listOf("NO_FACE")
            )
        }

        val occludedCount = observations.count { it.occludedOrMissingLandmarks || it.upperTextureVar < 4.0 || it.lowerTextureVar < 4.0 }
        if (occludedCount > observations.size / 3) {
            return PadDecision(
                verdict = SpoofVerdict.NEEDS_RETRY,
                reasonCode = "FACE_OBSCURED",
                userMessage = "Face partially obscured. Keep eyes, nose, and mouth uncovered.",
                uniqueFrameCount = observations.map { it.sha256 }.filter { it.isNotBlank() }.toSet().size,
                flags = listOf("FACE_OBSCURED")
            )
        }

        val badLighting = observations.count { it.meanLuma < 40.0 || it.meanLuma > 234.0 || it.contrastScore < 10.0 }
        if (badLighting > observations.size / 2) {
            return PadDecision(
                verdict = SpoofVerdict.NEEDS_RETRY,
                reasonCode = "POOR_LIGHTING",
                userMessage = "Lighting quality is insufficient. Move to a well-lit area and retry.",
                uniqueFrameCount = observations.map { it.sha256 }.filter { it.isNotBlank() }.toSet().size,
                flags = listOf("POOR_LIGHTING")
            )
        }

        val hashes = observations.mapNotNull { it.sha256.takeIf(String::isNotBlank) }
        val uniqueCount = hashes.toSet().size
        if (observations.size >= 3 && hashes.size == observations.size && uniqueCount < observations.size) {
            flags.add("REPEATED_IDENTICAL_FRAMES")
            return PadDecision(
                verdict = SpoofVerdict.REJECTED,
                reasonCode = "SPOOF_REPEATED_FRAMES",
                userMessage = "Liveness check failed: repeated identical frames detected.",
                uniqueFrameCount = uniqueCount,
                flags = flags
            )
        }

        val measuredMads = observations.map { it.madFromPrev }.filter { it >= 0.0 }
        if (observations.size >= 4 && measuredMads.isNotEmpty() && measuredMads.average() < 1.1) {
            flags.add("STATIC_STILL_IMAGE")
            return PadDecision(
                verdict = SpoofVerdict.REJECTED,
                reasonCode = "SPOOF_STATIC_IMAGE",
                userMessage = "Liveness check failed: static image or frozen stream detected.",
                uniqueFrameCount = uniqueCount,
                flags = flags
            )
        }

        // Screen bezel + high glare check (phone displaying photo / replay)
        val avgBezel = observations.map { it.bezelEdgeScore }.average()
        val avgGlare = observations.map { it.glareRatio }.average()
        if (avgBezel >= 0.42 && avgGlare >= 0.14) {
            flags.add("SCREEN_BEZEL_AND_GLARE")
            return PadDecision(
                verdict = SpoofVerdict.REJECTED,
                reasonCode = "SPOOF_SCREEN_REPLAY",
                userMessage = "Liveness check failed: suspected phone screen or glossy photo reflection.",
                uniqueFrameCount = uniqueCount,
                flags = flags
            )
        } else if (avgBezel >= 0.48 || avgGlare >= 0.24) {
            flags.add("BORDERLINE_SCREEN_OR_PRINT_SIGNAL")
        }

        // Check unnatural jumps (replay loop cut or swapped target)
        var abruptJump = false
        for (i in 1 until observations.size) {
            val prev = observations[i - 1]
            val cur = observations[i]
            val lumaJump = abs(cur.meanLuma - prev.meanLuma)
            val centerJump = hypot(cur.noseTipNormX - prev.noseTipNormX, cur.noseTipNormY - prev.noseTipNormY)
            if (lumaJump > 60.0 || centerJump > 0.28f) {
                abruptJump = true
                break
            }
        }
        if (abruptJump) {
            flags.add("UNNATURAL_TRANSITION")
            return PadDecision(
                verdict = SpoofVerdict.NEEDS_REVIEW,
                reasonCode = "SPOOF_UNNATURAL_TRANSITION",
                userMessage = "Unnatural visual transition detected. Please capture a fresh live session.",
                uniqueFrameCount = uniqueCount,
                flags = flags
            )
        }

        // Verify 3D nose-vs-eye micro-parallax when yaw varies naturally/during head turn
        val yawRange = (observations.maxOf { it.yawDeg } - observations.minOf { it.yawDeg })
        val pitchRange = (observations.maxOf { it.pitchDeg } - observations.minOf { it.pitchDeg })
        val relOffsetRangeX = observations.maxOf { abs(it.noseTipNormX - it.eyesMidNormX) } -
            observations.minOf { abs(it.noseTipNormX - it.eyesMidNormX) }

        if (requireMotionVariation && observations.size >= 4) {
            val anyMotion = yawRange >= 5.0f || pitchRange >= 4.0f || (measuredMads.isNotEmpty() && measuredMads.average() >= 1.6)
            if (!anyMotion) {
                flags.add("INSUFFICIENT_LIVE_MOTION")
                return PadDecision(
                    verdict = SpoofVerdict.NEEDS_RETRY,
                    reasonCode = "LIVENESS_INSUFFICIENT_MOTION",
                    userMessage = "Liveness check failed. Please perform natural live movement and try again.",
                    uniqueFrameCount = uniqueCount,
                    flags = flags
                )
            }
        }

        // Verify explicit randomized challenges if provided
        for (ch in requiredChallenges) {
            val afterPrompt = observations.filter { it.promptIssuedAtMs <= 0L || it.timestampMs >= it.promptIssuedAtMs }
            if (afterPrompt.isEmpty()) {
                flags.add("CHALLENGE_${ch.name}_TIMING_INVALID")
                return PadDecision(
                    verdict = SpoofVerdict.NEEDS_RETRY,
                    reasonCode = "CHALLENGE_PREMATURE_OR_MISSING",
                    userMessage = "Follow each liveness instruction after it appears.",
                    uniqueFrameCount = uniqueCount,
                    flags = flags
                )
            }
            val ok = when (ch) {
                ActiveChallenge.BLINK_ONCE -> {
                    val closed = afterPrompt.any { it.leftEyeOpenProb < 0.35f || it.rightEyeOpenProb < 0.35f }
                    val open = afterPrompt.any { it.leftEyeOpenProb > 0.60f && it.rightEyeOpenProb > 0.60f }
                    closed && open
                }
                ActiveChallenge.TURN_SLIGHTLY_LEFT -> {
                    afterPrompt.any { it.yawDeg <= -7.5f }
                }
                ActiveChallenge.TURN_SLIGHTLY_RIGHT -> {
                    afterPrompt.any { it.yawDeg >= 7.5f }
                }
                ActiveChallenge.LOOK_UP_NOD -> {
                    afterPrompt.any { it.pitchDeg >= 5.5f }
                }
            }
            if (!ok) {
                flags.add("CHALLENGE_${ch.name}_FAILED")
                return PadDecision(
                    verdict = SpoofVerdict.NEEDS_RETRY,
                    reasonCode = "LIVENESS_CHALLENGE_FAILED",
                    userMessage = "Liveness check failed (${ch.instruction}). Please try again.",
                    uniqueFrameCount = uniqueCount,
                    flags = flags
                )
            }
        }

        // Printed photograph planar check: significant yaw without 3D nose-eye parallax
        if (yawRange >= 12.0f && relOffsetRangeX < 0.008f) {
            flags.add("PLANAR_2D_NO_PARALLAX")
            return PadDecision(
                verdict = SpoofVerdict.NEEDS_REVIEW,
                reasonCode = "SPOOF_PLANAR_NO_PARALLAX",
                userMessage = "Depth/parallax consistency could not be verified. Please retry in clear lighting.",
                uniqueFrameCount = uniqueCount,
                flags = flags
            )
        }

        if (flags.contains("BORDERLINE_SCREEN_OR_PRINT_SIGNAL")) {
            return PadDecision(
                verdict = SpoofVerdict.NEEDS_REVIEW,
                reasonCode = "NEEDS_REVIEW_SCREEN_GLARE",
                userMessage = "Glare or screen-edge artifacts detected. Reduce glare or retry cleanly.",
                uniqueFrameCount = uniqueCount,
                flags = flags
            )
        }

        return PadDecision(
            verdict = SpoofVerdict.APPROVED,
            reasonCode = "LIVE_VERIFIED",
            userMessage = "Liveness and anti-spoofing checks passed.",
            uniqueFrameCount = uniqueCount,
            flags = emptyList()
        )
    }
}

/**
 * Android runtime Biometric Face Pipeline powered by Google ML Kit Face Detection 16.1.7.
 */
object FaceBiometricEngine {

    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(0.18f)
                .enableTracking()
                .build()
        )
    }

    object FaceQualityCalibration {
        const val MIN_FRAME_LUMA = 34.0
        const val MAX_FRAME_LUMA = 238.0
        const val MIN_FACE_LUMA = 44.0
        const val MAX_FACE_LUMA = 236.0
        const val MIN_CONTRAST = 9.5
        const val MIN_FACE_LAPLACIAN_VAR = 22.0
        const val MIN_FACE_TENENGRAD = 8.5
        const val MIN_FACE_WIDTH_RATIO = 0.22f
        const val MAX_FACE_WIDTH_RATIO = 0.78f
        const val MAX_POSE_YAW_DEG = 14f
        const val MAX_POSE_PITCH_DEG = 14f
        const val MAX_POSE_ROLL_DEG = 14f
        const val MIN_STEP_STABILITY_FRAMES = 2

        data class QualityVerdict(
            val ready: Boolean,
            val rejectionCode: String,
            val qualityLabel: String,
            val instruction: String
        )

        fun evaluate(
            faceCount: Int,
            meanLuma: Double,
            faceLuma: Double,
            contrast: Double,
            faceLaplacianVar: Double,
            faceTenengrad: Double,
            faceWidthRatio: Float,
            insideFrame: Boolean,
            centered: Boolean,
            occluded: Boolean,
            yawDeg: Float,
            pitchDeg: Float,
            rollDeg: Float
        ): QualityVerdict {
            if (faceCount == 0) {
                return if (meanLuma < MIN_FRAME_LUMA) {
                    QualityVerdict(false, "POOR_LIGHTING", "Too Dark", "Improve lighting")
                } else {
                    QualityVerdict(false, "NO_FACE", "No Face", "Centre your face")
                }
            }
            if (faceCount > 1) {
                return QualityVerdict(false, "MULTIPLE_FACES", "Multiple Faces", "Keep only one face in view")
            }
            if (occluded) {
                return QualityVerdict(false, "OCCLUDED", "Obscured", "Keep eyes, nose and mouth uncovered")
            }
            val lightingOk = faceLuma in MIN_FACE_LUMA..MAX_FACE_LUMA &&
                meanLuma in MIN_FRAME_LUMA..MAX_FRAME_LUMA &&
                contrast >= MIN_CONTRAST
            if (!lightingOk) {
                val lbl = if (faceLuma < MIN_FACE_LUMA || meanLuma < MIN_FRAME_LUMA) "Too Dark" else "Bright Glare"
                return QualityVerdict(false, "POOR_LIGHTING", lbl, "Improve lighting")
            }
            if (faceWidthRatio < MIN_FACE_WIDTH_RATIO) {
                return QualityVerdict(false, "MOVE_CLOSER", "Too Far", "Move closer")
            }
            if (faceWidthRatio > MAX_FACE_WIDTH_RATIO || !insideFrame) {
                return QualityVerdict(false, "MOVE_FARTHER", "Too Close", "Move farther away")
            }
            if (!centered) {
                return QualityVerdict(false, "NOT_CENTERED", "Off-Center", "Centre your face")
            }
            val poseStraight = abs(yawDeg) <= MAX_POSE_YAW_DEG &&
                abs(pitchDeg) <= MAX_POSE_PITCH_DEG &&
                abs(rollDeg) <= MAX_POSE_ROLL_DEG
            if (!poseStraight) {
                return QualityVerdict(false, "NOT_STRAIGHT", "Tilted", "Look straight at the camera")
            }
            val sharpOk = faceLaplacianVar >= MIN_FACE_LAPLACIAN_VAR && faceTenengrad >= MIN_FACE_TENENGRAD
            if (!sharpOk) {
                return QualityVerdict(false, "MOTION_BLUR", "Blurry", "Hold your phone steady")
            }
            return QualityVerdict(true, "READY", "Good", "One face detected — hold steady")
        }
    }

    enum class VerificationDiagnosticStage {
        CAMERA_READY,
        FACE_DETECTED,
        SINGLE_FACE_CONFIRMED,
        IMAGE_QUALITY_PASSED,
        REGISTERED_TEMPLATE_LOADED,
        IDENTITY_MATCHING,
        IDENTITY_MATCHED,
        IDENTITY_MISMATCH,
        GEMMA_ANALYSIS_PENDING,
        VERIFICATION_COMPLETE
    }

    data class FrameBiometricSample(
        val observation: PresentationAttackRules.FrameObservation,
        val embedding: FloatArray?,
        val guidance: String,
        val isRegistrationQualityReady: Boolean,
        val rejectionCode: String = "READY",
        val qualityLabel: String = "Good",
        val faceLaplacianVar: Double = 0.0,
        val faceTenengrad: Double = 0.0
    )

    data class VerificationResult(
        val verdict: PresentationAttackRules.SpoofVerdict,
        val matched: Boolean,
        val reasonCode: String,
        val userMessage: String,
        val flags: List<String>,
        val diagnosticStage: VerificationDiagnosticStage = VerificationDiagnosticStage.IDENTITY_MATCHING,
        val retryInstruction: String = ""
    )

    @Synchronized
    fun inspectBitmap(
        source: Bitmap,
        frameId: Long,
        timestampMs: Long,
        sha256: String = "",
        previousGrayPatch: IntArray? = null,
        promptIssuedAtMs: Long = 0L,
        extractEmbedding: Boolean = true
    ): Pair<FrameBiometricSample, IntArray?> {
        val width = min(source.width, 480).coerceAtLeast(160)
        val height = max(2, (source.height * width.toFloat() / source.width).roundToInt())
        val scaled = if (source.width == width && source.height == height) {
            source
        } else {
            Bitmap.createScaledBitmap(source, width, height, true)
        }

        val pixels = IntArray(width * height)
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)

        val lumaGrid = IntArray(pixels.size) { i ->
            val p = pixels[i]
            (0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)).roundToInt().coerceIn(0, 255)
        }

        var sum = 0.0
        var sumSq = 0.0
        var glareCount = 0
        var sampleCnt = 0
        for (y in height / 10 until height * 9 / 10 step 2) {
            val row = y * width
            for (x in width / 10 until width * 9 / 10 step 2) {
                val lum = lumaGrid[row + x]
                sum += lum
                sumSq += lum * lum
                if (lum >= 246) glareCount++
                sampleCnt++
            }
        }
        val meanLuma = sum / max(1, sampleCnt)
        val contrast = sqrt(max(0.0, sumSq / max(1, sampleCnt) - meanLuma * meanLuma))
        val glareRatio = glareCount.toDouble() / max(1, sampleCnt)
        val fullFrameVar = computeLaplacianVariance(lumaGrid, width, height)
        val bezelEdgeScore = computeOuterBezelScore(lumaGrid, width, height)
        val madFromPrev = if (previousGrayPatch != null && previousGrayPatch.size == lumaGrid.size) {
            var diff = 0L
            for (i in lumaGrid.indices step 4) diff += abs(lumaGrid[i] - previousGrayPatch[i])
            diff.toDouble() / max(1, lumaGrid.size / 4)
        } else -1.0

        fun absentResult(verdict: FaceQualityCalibration.QualityVerdict, count: Int): Pair<FrameBiometricSample, IntArray?> {
            if (scaled !== source) scaled.recycle()
            runCatching {
                android.util.Log.d(
                    "StrictFaceCalib",
                    "ts=$timestampMs frame=$frameId code=${verdict.rejectionCode} faces=$count luma=${meanLuma.roundToInt()} fullVar=${fullFrameVar.roundToInt()}"
                )
            }
            val obs = PresentationAttackRules.FrameObservation(
                frameId = frameId,
                timestampMs = timestampMs,
                sha256 = sha256,
                meanLuma = meanLuma,
                contrastScore = contrast,
                sharpnessScore = fullFrameVar,
                faceCount = count,
                faceCentered = false,
                faceSizeOk = false,
                occludedOrMissingLandmarks = true,
                yawDeg = 0f,
                pitchDeg = 0f,
                rollDeg = 0f,
                leftEyeOpenProb = 0f,
                rightEyeOpenProb = 0f,
                noseTipNormX = 0f,
                noseTipNormY = 0f,
                eyesMidNormX = 0f,
                eyesMidNormY = 0f,
                madFromPrev = madFromPrev,
                bezelEdgeScore = bezelEdgeScore,
                glareRatio = glareRatio,
                upperTextureVar = 0.0,
                lowerTextureVar = 0.0,
                promptIssuedAtMs = promptIssuedAtMs
            )
            return FrameBiometricSample(
                observation = obs,
                embedding = null,
                guidance = verdict.instruction,
                isRegistrationQualityReady = false,
                rejectionCode = verdict.rejectionCode,
                qualityLabel = verdict.qualityLabel,
                faceLaplacianVar = fullFrameVar,
                faceTenengrad = 0.0
            ) to lumaGrid
        }

        val faces: List<Face> = try {
            val task = detector.process(InputImage.fromBitmap(scaled, 0))
            Tasks.await(task, 2000L, TimeUnit.MILLISECONDS)
        } catch (err: Throwable) {
            val detail = err.cause?.message ?: err.message ?: err.javaClass.simpleName
            runCatching {
                android.util.Log.e("StrictFaceCalib", "DETECTOR_INIT_FAILED frame=$frameId err=${err.javaClass.simpleName}: $detail")
            }
            return absentResult(
                FaceQualityCalibration.QualityVerdict(false, "DETECTOR_INIT_FAILED", "Detector Error", "Face detector failed ($detail). Hold steady and retry."),
                0
            )
        }

        if (faces.isEmpty()) {
            val v = FaceQualityCalibration.evaluate(
                faceCount = 0,
                meanLuma = meanLuma,
                faceLuma = meanLuma,
                contrast = contrast,
                faceLaplacianVar = fullFrameVar,
                faceTenengrad = 0.0,
                faceWidthRatio = 0f,
                insideFrame = false,
                centered = false,
                occluded = true,
                yawDeg = 0f,
                pitchDeg = 0f,
                rollDeg = 0f
            )
            return absentResult(v, 0)
        }

        if (faces.size > 1) {
            val v = FaceQualityCalibration.evaluate(
                faceCount = faces.size,
                meanLuma = meanLuma,
                faceLuma = meanLuma,
                contrast = contrast,
                faceLaplacianVar = fullFrameVar,
                faceTenengrad = 0.0,
                faceWidthRatio = 0f,
                insideFrame = false,
                centered = false,
                occluded = false,
                yawDeg = 0f,
                pitchDeg = 0f,
                rollDeg = 0f
            )
            return absentResult(v, faces.size)
        }

        val face = faces[0]
        val b = face.boundingBox
        val boxNorm = RectF(
            b.left.toFloat() / width,
            b.top.toFloat() / height,
            b.right.toFloat() / width,
            b.bottom.toFloat() / height
        )
        val insideFrame = boxNorm.left > 0.015f && boxNorm.top > 0.015f && boxNorm.right < 0.985f && boxNorm.bottom < 0.985f
        val faceSizeOk = boxNorm.width() in FaceQualityCalibration.MIN_FACE_WIDTH_RATIO..FaceQualityCalibration.MAX_FACE_WIDTH_RATIO
        val faceCentered = insideFrame && faceSizeOk &&
            boxNorm.centerX() in 0.27f..0.73f && boxNorm.centerY() in 0.21f..0.79f

        val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
        val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
        val noseBase = face.getLandmark(FaceLandmark.NOSE_BASE)?.position
        val mouthLeft = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
        val mouthRight = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
        val mouthBottom = face.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position

        val (upperVar, lowerVar) = computeHalfBoxTextureVar(lumaGrid, width, height, b)
        val landmarksPresent = leftEye != null && rightEye != null && noseBase != null &&
            (mouthLeft != null || mouthRight != null || mouthBottom != null)
        val occluded = !landmarksPresent || upperVar < 4.5 || lowerVar < 4.5

        val leftOpen = face.leftEyeOpenProbability ?: 0.85f
        val rightOpen = face.rightEyeOpenProbability ?: 0.85f
        val eyesMidX = if (leftEye != null && rightEye != null) ((leftEye.x + rightEye.x) / (2f * width)) else boxNorm.centerX()
        val eyesMidY = if (leftEye != null && rightEye != null) ((leftEye.y + rightEye.y) / (2f * height)) else boxNorm.centerY()
        val noseNormX = (noseBase?.x ?: boxNorm.centerX() * width) / width
        val noseNormY = (noseBase?.y ?: boxNorm.centerY() * height) / height

        val (faceLuma, faceLapVar, faceTenengrad) = computeFaceRoiSharpness(lumaGrid, width, height, b)
        val verdict = FaceQualityCalibration.evaluate(
            faceCount = 1,
            meanLuma = meanLuma,
            faceLuma = faceLuma,
            contrast = contrast,
            faceLaplacianVar = faceLapVar,
            faceTenengrad = faceTenengrad,
            faceWidthRatio = boxNorm.width(),
            insideFrame = insideFrame,
            centered = faceCentered,
            occluded = occluded,
            yawDeg = face.headEulerAngleY,
            pitchDeg = face.headEulerAngleX,
            rollDeg = face.headEulerAngleZ
        )

        if (!verdict.ready) {
            runCatching {
                android.util.Log.d(
                    "StrictFaceCalib",
                    "ts=$timestampMs frame=$frameId code=${verdict.rejectionCode} w=${width}x$height boxW=${(boxNorm.width() * 100).roundToInt()}% faceLuma=${faceLuma.roundToInt()} lapVar=${faceLapVar.roundToInt()} tenengrad=${faceTenengrad.roundToInt()} yaw=${face.headEulerAngleY.roundToInt()} pitch=${face.headEulerAngleX.roundToInt()}"
                )
            }
        }

        val embedding = if (extractEmbedding && !occluded && leftEye != null && rightEye != null) {
            computeEmbeddingFromFace(scaled, face, leftEye, rightEye, width, height)
        } else null

        if (scaled !== source) scaled.recycle()

        val obs = PresentationAttackRules.FrameObservation(
            frameId = frameId,
            timestampMs = timestampMs,
            sha256 = sha256,
            meanLuma = meanLuma,
            contrastScore = contrast,
            sharpnessScore = faceLapVar,
            faceCount = 1,
            faceCentered = faceCentered,
            faceSizeOk = faceSizeOk,
            occludedOrMissingLandmarks = occluded,
            yawDeg = face.headEulerAngleY,
            pitchDeg = face.headEulerAngleX,
            rollDeg = face.headEulerAngleZ,
            leftEyeOpenProb = leftOpen,
            rightEyeOpenProb = rightOpen,
            noseTipNormX = noseNormX,
            noseTipNormY = noseNormY,
            eyesMidNormX = eyesMidX,
            eyesMidNormY = eyesMidY,
            madFromPrev = madFromPrev,
            bezelEdgeScore = bezelEdgeScore,
            glareRatio = glareRatio,
            upperTextureVar = upperVar,
            lowerTextureVar = lowerVar,
            promptIssuedAtMs = promptIssuedAtMs
        )
        return FrameBiometricSample(
            observation = obs,
            embedding = embedding,
            guidance = verdict.instruction,
            isRegistrationQualityReady = verdict.ready,
            rejectionCode = verdict.rejectionCode,
            qualityLabel = verdict.qualityLabel,
            faceLaplacianVar = faceLapVar,
            faceTenengrad = faceTenengrad
        ) to lumaGrid
    }

    fun verifyWakeUpSession(
        context: Context,
        frameBitmaps: List<Bitmap>,
        previousSha256s: List<String> = emptyList(),
        requiredChallenges: List<PresentationAttackRules.ActiveChallenge> = emptyList(),
        requireMotionVariation: Boolean = true
    ): VerificationResult {
        if (!FaceTemplateStore.isEnrolled(context)) {
            return VerificationResult(
                verdict = PresentationAttackRules.SpoofVerdict.NEEDS_RETRY,
                matched = false,
                reasonCode = "FACE_NOT_REGISTERED",
                userMessage = "Face registration is required before live verification.",
                flags = listOf("NOT_ENROLLED")
            )
        }
        val observations = mutableListOf<PresentationAttackRules.FrameObservation>()
        val probeEmbeddings = mutableListOf<FloatArray>()
        var prevGray: IntArray? = null

        frameBitmaps.forEachIndexed { idx, bmp ->
            val sha = previousSha256s.getOrNull(idx).orEmpty()
            val (sample, gray) = inspectBitmap(
                source = bmp,
                frameId = idx + 1L,
                timestampMs = idx * 500L,
                sha256 = sha,
                previousGrayPatch = prevGray,
                extractEmbedding = true
            )
            prevGray = gray
            observations.add(sample.observation)
            sample.embedding?.let { probeEmbeddings.add(it) }
        }

        val pad = PresentationAttackRules.evaluateSequence(
            observations = observations,
            requiredChallenges = requiredChallenges,
            requireMotionVariation = requireMotionVariation
        )
        if (pad.verdict != PresentationAttackRules.SpoofVerdict.APPROVED) {
            FaceTemplateStore.recordVerificationAudit(context, passed = false, reasonCode = pad.reasonCode)
            return VerificationResult(
                verdict = pad.verdict,
                matched = false,
                reasonCode = pad.reasonCode,
                userMessage = pad.userMessage,
                flags = pad.flags
            )
        }

        if (probeEmbeddings.isEmpty()) {
            FaceTemplateStore.recordVerificationAudit(context, passed = false, reasonCode = "INSUFFICIENT_FACE_DATA")
            return VerificationResult(
                verdict = PresentationAttackRules.SpoofVerdict.NEEDS_RETRY,
                matched = false,
                reasonCode = "INSUFFICIENT_FACE_DATA",
                userMessage = "Insufficient facial data captured. Please retry in clear lighting.",
                flags = listOf("NO_EMBEDDING")
            )
        }

        return FaceTemplateStore.verifyProbe(context, probeEmbeddings)
    }

    enum class LiveIdentityStatus {
        MATCHED_REGISTERED_USER,
        NO_FACE,
        MULTIPLE_FACES,
        OBSCURED_OR_MISSING_LANDMARKS,
        MISMATCH_OTHER_PERSON,
        NOT_ENROLLED,
        USER_MISMATCH
    }

    data class LiveFrameIdentityResult(
        val status: LiveIdentityStatus,
        val matched: Boolean,
        val faceCount: Int,
        val reasonCode: String,
        val userMessage: String,
        val diagnosticStage: VerificationDiagnosticStage = VerificationDiagnosticStage.CAMERA_READY,
        val retryInstruction: String = ""
    )

    /**
     * Checks one live camera frame for single-person presence AND registered-user embedding match.
     * Never exposes raw embeddings or float similarity scores in logs/messages.
     */
    fun verifyLiveIdentityFrame(
        context: Context,
        source: Bitmap,
        frameId: Long,
        timestampMs: Long,
        sha256: String = "",
        previousGrayPatch: IntArray? = null,
        expectedUserId: String = FaceTemplateStore.currentUserId(context)
    ): Pair<LiveFrameIdentityResult, IntArray?> {
        if (!FaceTemplateStore.isEnrolled(context)) {
            return LiveFrameIdentityResult(
                status = LiveIdentityStatus.NOT_ENROLLED,
                matched = false,
                faceCount = 0,
                reasonCode = "FACE_NOT_REGISTERED",
                userMessage = "Face registration is required before wake-up verification.",
                diagnosticStage = VerificationDiagnosticStage.CAMERA_READY,
                retryInstruction = "Register your face profile first from Settings or Wake-Up Setup."
            ) to previousGrayPatch
        }
        if (!FaceTemplateStore.isEnrolledForUser(context, expectedUserId)) {
            return LiveFrameIdentityResult(
                status = LiveIdentityStatus.USER_MISMATCH,
                matched = false,
                faceCount = 0,
                reasonCode = "TEMPLATE_USER_MISMATCH",
                userMessage = "Enrolled face profile belongs to another StrictRecords user.",
                diagnosticStage = VerificationDiagnosticStage.CAMERA_READY,
                retryInstruction = "Sign in with the registered account or reset biometrics via Admin Security."
            ) to previousGrayPatch
        }
        val (sample, gray) = inspectBitmap(
            source = source,
            frameId = frameId,
            timestampMs = timestampMs,
            sha256 = sha256,
            previousGrayPatch = previousGrayPatch,
            extractEmbedding = true
        )
        if (sample.rejectionCode == "DETECTOR_INIT_FAILED") {
            return LiveFrameIdentityResult(
                status = LiveIdentityStatus.NO_FACE,
                matched = false,
                faceCount = 0,
                reasonCode = "DETECTOR_INIT_FAILED",
                userMessage = sample.guidance,
                diagnosticStage = VerificationDiagnosticStage.CAMERA_READY,
                retryInstruction = "Wait 2 seconds for on-device ML Kit face model initialization or restart camera."
            ) to gray
        }
        val fc = sample.observation.faceCount
        if (fc == 0) {
            return LiveFrameIdentityResult(
                status = LiveIdentityStatus.NO_FACE,
                matched = false,
                faceCount = 0,
                reasonCode = "NO_FACE",
                userMessage = "No face detected",
                diagnosticStage = VerificationDiagnosticStage.CAMERA_READY,
                retryInstruction = sample.guidance.ifBlank { "Center your face cleanly inside the oval guide." }
            ) to gray
        }
        if (fc > 1) {
            return LiveFrameIdentityResult(
                status = LiveIdentityStatus.MULTIPLE_FACES,
                matched = false,
                faceCount = fc,
                reasonCode = "MULTIPLE_FACES",
                userMessage = "Multiple faces detected. Only the registered user must be in view.",
                diagnosticStage = VerificationDiagnosticStage.FACE_DETECTED,
                retryInstruction = "Ensure only the single registered user is visible in frame and retry."
            ) to gray
        }
        val emb = sample.embedding
        if (emb == null || sample.observation.occludedOrMissingLandmarks) {
            return LiveFrameIdentityResult(
                status = LiveIdentityStatus.OBSCURED_OR_MISSING_LANDMARKS,
                matched = false,
                faceCount = 1,
                reasonCode = "FACE_OBSCURED",
                userMessage = "Keep eyes, nose, and mouth clearly visible.",
                diagnosticStage = VerificationDiagnosticStage.SINGLE_FACE_CONFIRMED,
                retryInstruction = sample.guidance.ifBlank { "Improve lighting and uncover eyes, nose, and mouth." }
            ) to gray
        }
        val matchRes = FaceTemplateStore.verifySingleFrameForUser(context, emb, expectedUserId)
        emb.fill(0f)
        if (!matchRes.enrolled) {
            return LiveFrameIdentityResult(
                status = if (matchRes.reasonCode == "TEMPLATE_USER_MISMATCH") LiveIdentityStatus.USER_MISMATCH else LiveIdentityStatus.NOT_ENROLLED,
                matched = false,
                faceCount = 1,
                reasonCode = matchRes.reasonCode,
                userMessage = matchRes.userMessage,
                diagnosticStage = VerificationDiagnosticStage.IMAGE_QUALITY_PASSED,
                retryInstruction = "Verify active user account or re-register face profile via Admin Security."
            ) to gray
        }
        return if (matchRes.matched) {
            LiveFrameIdentityResult(
                status = LiveIdentityStatus.MATCHED_REGISTERED_USER,
                matched = true,
                faceCount = 1,
                reasonCode = "FACE_IDENTITY_MATCHED",
                userMessage = "Registered user verified",
                diagnosticStage = VerificationDiagnosticStage.IDENTITY_MATCHED,
                retryInstruction = ""
            ) to gray
        } else {
            LiveFrameIdentityResult(
                status = LiveIdentityStatus.MISMATCH_OTHER_PERSON,
                matched = false,
                faceCount = 1,
                reasonCode = "FACE_MISMATCH",
                userMessage = "Face does not match the registered user profile.",
                diagnosticStage = VerificationDiagnosticStage.IDENTITY_MISMATCH,
                retryInstruction = "Only the enrolled user may verify. Face the camera straight ahead in even lighting."
            ) to gray
        }
    }

    private fun computeEmbeddingFromFace(
        bmp: Bitmap,
        face: Face,
        leftEye: PointF,
        rightEye: PointF,
        imgW: Int,
        imgH: Int
    ): FloatArray {
        val iod = max(12f, hypot(rightEye.x - leftEye.x, rightEye.y - leftEye.y))
        val midX = (leftEye.x + rightEye.x) / 2f
        val midY = (leftEye.y + rightEye.y) / 2f
        // Canonicalize unmirrored vs mirrored frames so subject left/right eyes never rotate 180 deg upside-down
        val needsHorizontalFlip = rightEye.x < leftEye.x
        val effLeft = if (needsHorizontalFlip) PointF(2f * midX - leftEye.x, leftEye.y) else leftEye
        val effRight = if (needsHorizontalFlip) PointF(2f * midX - rightEye.x, rightEye.y) else rightEye
        val angleDeg = (atan2((effRight.y - effLeft.y).toDouble(), (effRight.x - effLeft.x).toDouble()) * 180.0 / PI).toFloat()

        // Align face into canonical 48x48 patch (eye midpoint at x=24, y=16; IOD mapped to 18px)
        val matrix = Matrix().apply {
            postTranslate(-midX, -midY)
            if (needsHorizontalFlip) postScale(-1f, 1f)
            postRotate(-angleDeg)
            val s = 18f / iod
            postScale(s, s)
            postTranslate(24f, 16f)
        }
        val patchBmp = Bitmap.createBitmap(FaceDescriptorRules.PATCH_SIZE, FaceDescriptorRules.PATCH_SIZE, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(patchBmp).apply {
            drawBitmap(bmp, matrix, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        }
        val patchPixels = IntArray(FaceDescriptorRules.PATCH_SIZE * FaceDescriptorRules.PATCH_SIZE)
        patchBmp.getPixels(patchPixels, 0, FaceDescriptorRules.PATCH_SIZE, 0, 0, FaceDescriptorRules.PATCH_SIZE, FaceDescriptorRules.PATCH_SIZE)
        patchBmp.recycle()

        val alignedLuma = DoubleArray(patchPixels.size) { i ->
            val p = patchPixels[i]
            0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)
        }

        // Compute 32-D rotation/scale-invariant geometry normalized by IOD
        val geom = FloatArray(FaceDescriptorRules.GEOMETRY_DIM)
        val nose = face.getLandmark(FaceLandmark.NOSE_BASE)?.position ?: PointF(midX, midY + iod * 0.65f)
        val mouthL = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position ?: PointF(midX - iod * 0.4f, midY + iod * 1.15f)
        val mouthR = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position ?: PointF(midX + iod * 0.4f, midY + iod * 1.15f)
        val mouthB = face.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position ?: PointF(midX, midY + iod * 1.3f)
        val cheekL = face.getLandmark(FaceLandmark.LEFT_CHEEK)?.position ?: PointF(midX - iod * 0.6f, nose.y)
        val cheekR = face.getLandmark(FaceLandmark.RIGHT_CHEEK)?.position ?: PointF(midX + iod * 0.6f, nose.y)
        val earL = face.getLandmark(FaceLandmark.LEFT_EAR)?.position
        val earR = face.getLandmark(FaceLandmark.RIGHT_EAR)?.position

        fun distNorm(a: PointF, b: PointF): Float = hypot(a.x - b.x, a.y - b.y) / iod

        val boxW = max(20f, face.boundingBox.width().toFloat())
        val boxH = max(20f, face.boundingBox.height().toFloat())
        geom[0] = boxW / iod
        geom[1] = boxH / iod
        geom[2] = boxW / boxH
        geom[3] = distNorm(PointF(midX, midY), nose)
        geom[4] = distNorm(leftEye, nose)
        geom[5] = distNorm(rightEye, nose)
        geom[6] = distNorm(mouthL, mouthR)
        geom[7] = distNorm(nose, mouthB)
        geom[8] = distNorm(PointF(midX, midY), mouthB)
        geom[9] = distNorm(cheekL, cheekR)
        geom[10] = distNorm(cheekL, nose)
        geom[11] = distNorm(cheekR, nose)
        geom[12] = distNorm(leftEye, mouthL)
        geom[13] = distNorm(rightEye, mouthR)
        geom[14] = distNorm(nose, mouthL)
        geom[15] = distNorm(nose, mouthR)
        geom[16] = if (earL != null) distNorm(earL, nose) else geom[10] * 1.55f
        geom[17] = if (earR != null) distNorm(earR, nose) else geom[11] * 1.55f

        val faceOval = face.getContour(FaceContour.FACE)?.points ?: emptyList()
        val browL = face.getContour(FaceContour.LEFT_EYEBROW_TOP)?.points ?: emptyList()
        val browR = face.getContour(FaceContour.RIGHT_EYEBROW_TOP)?.points ?: emptyList()
        val noseBridge = face.getContour(FaceContour.NOSE_BRIDGE)?.points ?: emptyList()
        val noseBottom = face.getContour(FaceContour.NOSE_BOTTOM)?.points ?: emptyList()

        geom[18] = if (browL.isNotEmpty()) distNorm(browL[browL.size / 2], leftEye) else 0.35f
        geom[19] = if (browR.isNotEmpty()) distNorm(browR[browR.size / 2], rightEye) else 0.35f
        geom[20] = if (browL.isNotEmpty() && browR.isNotEmpty()) distNorm(browL.last(), browR.first()) else 0.38f
        geom[21] = if (noseBridge.size >= 2) distNorm(noseBridge.first(), noseBridge.last()) else geom[3]
        geom[22] = if (noseBottom.size >= 2) distNorm(noseBottom.first(), noseBottom.last()) else 0.50f
        if (faceOval.size >= 20) {
            val chin = faceOval[faceOval.size / 2]
            val templeL = faceOval[faceOval.size / 4]
            val templeR = faceOval[faceOval.size * 3 / 4]
            val jawL = faceOval[faceOval.size * 3 / 8]
            val jawR = faceOval[faceOval.size * 5 / 8]
            geom[23] = distNorm(PointF(midX, midY), chin)
            geom[24] = distNorm(nose, chin)
            geom[25] = distNorm(mouthB, chin)
            geom[26] = distNorm(templeL, templeR)
            geom[27] = distNorm(jawL, jawR)
            geom[28] = geom[27] / max(0.1f, geom[26])
            geom[29] = distNorm(jawL, chin)
            geom[30] = distNorm(jawR, chin)
            geom[31] = (geom[4] + geom[5]) / max(0.1f, geom[6])
        } else {
            geom[23] = 1.9f; geom[24] = 1.25f; geom[25] = 0.65f
            geom[26] = 2.0f; geom[27] = 1.5f; geom[28] = 0.75f
            geom[29] = 0.9f; geom[30] = 0.9f; geom[31] = 2.0f
        }

        return FaceDescriptorRules.computeDescriptor(alignedLuma, geom)
    }

    /** Returns true Laplacian variance (not standard deviation). */
    private fun computeLaplacianVariance(luma: IntArray, w: Int, h: Int): Double {
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (y in 2 until h - 2 step 2) {
            val row = y * w
            for (x in 2 until w - 2 step 2) {
                val c = luma[row + x]
                val lap = 4 * c - luma[row + x - 1] - luma[row + x + 1] - luma[(y - 1) * w + x] - luma[(y + 1) * w + x]
                sum += lap
                sumSq += lap.toDouble() * lap.toDouble()
                count++
            }
        }
        if (count == 0) return 0.0
        val mean = sum / count
        return max(0.0, sumSq / count - mean * mean)
    }

    /**
     * Evaluates illumination, true Laplacian variance, and Tenengrad Sobel gradient energy strictly
     * inside the detected face ROI (excluding bokeh background walls/ceilings).
     */
    private fun computeFaceRoiSharpness(
        luma: IntArray,
        w: Int,
        h: Int,
        box: android.graphics.Rect
    ): Triple<Double, Double, Double> {
        val x0 = max(2, box.left.coerceIn(2, w - 3))
        val x1 = max(x0 + 2, box.right.coerceIn(x0 + 2, w - 2))
        val y0 = max(2, box.top.coerceIn(2, h - 3))
        val y1 = max(y0 + 2, box.bottom.coerceIn(y0 + 2, h - 2))

        var lumaSum = 0.0
        var lapSum = 0.0
        var lapSqSum = 0.0
        var tenengradSum = 0.0
        var count = 0

        for (y in y0 until y1) {
            val row = y * w
            val prevRow = (y - 1) * w
            val nextRow = (y + 1) * w
            for (x in x0 until x1) {
                val c = luma[row + x]
                lumaSum += c
                val left = luma[row + x - 1]
                val right = luma[row + x + 1]
                val up = luma[prevRow + x]
                val down = luma[nextRow + x]

                val lap = (4 * c - left - right - up - down).toDouble()
                lapSum += lap
                lapSqSum += lap * lap

                val gx = (right - left) + (luma[prevRow + x + 1] - luma[prevRow + x - 1])
                val gy = (down - up) + (luma[nextRow + x + 1] - luma[prevRow + x + 1])
                tenengradSum += hypot(gx.toDouble(), gy.toDouble())
                count++
            }
        }
        if (count == 0) return Triple(0.0, 0.0, 0.0)
        val faceLuma = lumaSum / count
        val lapMean = lapSum / count
        val lapVar = max(0.0, lapSqSum / count - lapMean * lapMean)
        val tenengrad = tenengradSum / count
        return Triple(faceLuma, lapVar, tenengrad)
    }

    private fun computeHalfBoxTextureVar(luma: IntArray, w: Int, h: Int, box: android.graphics.Rect): Pair<Double, Double> {
        val x0 = box.left.coerceIn(0, w - 1)
        val x1 = box.right.coerceIn(x0 + 1, w)
        val y0 = box.top.coerceIn(0, h - 1)
        val y1 = box.bottom.coerceIn(y0 + 1, h)
        val yMid = (y0 + y1) / 2
        fun regionStd(rs: Int, re: Int): Double {
            var sum = 0.0; var sumSq = 0.0; var n = 0
            for (y in rs until re step 2) {
                for (x in x0 until x1 step 2) {
                    val v = luma[y * w + x].toDouble()
                    sum += v; sumSq += v * v; n++
                }
            }
            if (n == 0) return 0.0
            val m = sum / n
            return sqrt(max(0.0, sumSq / n - m * m))
        }
        return regionStd(y0, yMid) to regionStd(yMid, y1)
    }

    /** Measures strong horizontal/vertical border edges in outer margins typical of a screen bezel/card frame. */
    private fun computeOuterBezelScore(luma: IntArray, w: Int, h: Int): Double {
        var strongEdge = 0
        var total = 0
        val marginX = max(8, w / 7)
        val marginY = max(8, h / 7)
        for (y in 2 until h - 2 step 3) {
            for (x in 2 until w - 2 step 3) {
                val inMargin = x < marginX || x > w - marginX || y < marginY || y > h - marginY
                if (!inMargin) continue
                val gx = abs(luma[y * w + x + 1] - luma[y * w + x - 1])
                val gy = abs(luma[(y + 1) * w + x] - luma[(y - 1) * w + x])
                if (gx > 42 || gy > 42) strongEdge++
                total++
            }
        }
        return strongEdge.toDouble() / max(1, total)
    }
}

/**
 * Tracks continuous registered-identity verification & single-person enforcement across live
 * wake-up frames so no other person can enter mid-session and pass from one lucky frame.
 */
class LiveIdentitySequenceTracker(
    val minConsecutiveMatches: Int = 3,
    val maxConsecutiveMismatchesBeforeReject: Int = 2
) {
    enum class Action {
        CONTINUE_CONFIRMED,
        CONTINUE_WARMING_UP,
        PAUSE_NO_FACE,
        REJECT_MULTIPLE_FACES,
        REJECT_IDENTITY_MISMATCH,
        REJECT_UNREGISTERED
    }

    data class Update(
        val action: Action,
        val consecutiveMatches: Int,
        val consecutiveMismatches: Int,
        val totalMatchedFrames: Int,
        val totalMismatchedFrames: Int,
        val message: String
    ) {
        val isIdentityConfirmed: Boolean get() = action == Action.CONTINUE_CONFIRMED
    }

    var consecutiveMatches: Int = 0
        private set
    var consecutiveMismatches: Int = 0
        private set
    var totalMatchedFrames: Int = 0
        private set
    var totalMismatchedFrames: Int = 0
        private set
    val isIdentityConfirmed: Boolean
        get() = consecutiveMatches >= minConsecutiveMatches && consecutiveMismatches == 0

    fun reset() {
        consecutiveMatches = 0
        consecutiveMismatches = 0
        totalMatchedFrames = 0
        totalMismatchedFrames = 0
    }

    fun observe(result: FaceBiometricEngine.LiveFrameIdentityResult): Update {
        if (result.faceCount > 1 || result.status == FaceBiometricEngine.LiveIdentityStatus.MULTIPLE_FACES) {
            consecutiveMatches = 0
            return Update(
                action = Action.REJECT_MULTIPLE_FACES,
                consecutiveMatches = 0,
                consecutiveMismatches = consecutiveMismatches,
                totalMatchedFrames = totalMatchedFrames,
                totalMismatchedFrames = totalMismatchedFrames,
                message = "Multiple faces detected. Only the registered user must be in view."
            )
        }
        if (result.status == FaceBiometricEngine.LiveIdentityStatus.NOT_ENROLLED ||
            result.status == FaceBiometricEngine.LiveIdentityStatus.USER_MISMATCH
        ) {
            consecutiveMatches = 0
            return Update(
                action = Action.REJECT_UNREGISTERED,
                consecutiveMatches = 0,
                consecutiveMismatches = consecutiveMismatches,
                totalMatchedFrames = totalMatchedFrames,
                totalMismatchedFrames = totalMismatchedFrames,
                message = result.userMessage
            )
        }
        if (result.faceCount == 0 || result.status == FaceBiometricEngine.LiveIdentityStatus.NO_FACE) {
            consecutiveMatches = 0
            return Update(
                action = Action.PAUSE_NO_FACE,
                consecutiveMatches = 0,
                consecutiveMismatches = consecutiveMismatches,
                totalMatchedFrames = totalMatchedFrames,
                totalMismatchedFrames = totalMismatchedFrames,
                message = "No face detected"
            )
        }
        if (result.status == FaceBiometricEngine.LiveIdentityStatus.OBSCURED_OR_MISSING_LANDMARKS) {
            return Update(
                action = Action.CONTINUE_WARMING_UP,
                consecutiveMatches = consecutiveMatches,
                consecutiveMismatches = consecutiveMismatches,
                totalMatchedFrames = totalMatchedFrames,
                totalMismatchedFrames = totalMismatchedFrames,
                message = result.userMessage
            )
        }
        if (result.matched && result.status == FaceBiometricEngine.LiveIdentityStatus.MATCHED_REGISTERED_USER) {
            consecutiveMatches++
            consecutiveMismatches = 0
            totalMatchedFrames++
            val act = if (consecutiveMatches >= minConsecutiveMatches) Action.CONTINUE_CONFIRMED else Action.CONTINUE_WARMING_UP
            return Update(
                action = act,
                consecutiveMatches = consecutiveMatches,
                consecutiveMismatches = 0,
                totalMatchedFrames = totalMatchedFrames,
                totalMismatchedFrames = totalMismatchedFrames,
                message = if (act == Action.CONTINUE_CONFIRMED) {
                    "Registered user verified ($consecutiveMatches consecutive frames)"
                } else {
                    "Verifying registered identity ($consecutiveMatches/$minConsecutiveMatches)…"
                }
            )
        }
        // MISMATCH_OTHER_PERSON
        consecutiveMatches = 0
        consecutiveMismatches++
        totalMismatchedFrames++
        if (consecutiveMismatches >= maxConsecutiveMismatchesBeforeReject) {
            return Update(
                action = Action.REJECT_IDENTITY_MISMATCH,
                consecutiveMatches = 0,
                consecutiveMismatches = consecutiveMismatches,
                totalMatchedFrames = totalMatchedFrames,
                totalMismatchedFrames = totalMismatchedFrames,
                message = "Identity mismatch: face does not match the registered StrictRecords user."
            )
        }
        return Update(
            action = Action.CONTINUE_WARMING_UP,
            consecutiveMatches = 0,
            consecutiveMismatches = consecutiveMismatches,
            totalMatchedFrames = totalMatchedFrames,
            totalMismatchedFrames = totalMismatchedFrames,
            message = "Checking identity match — look directly at camera"
        )
    }
}

/**
 * Security policy enforcing rate limiting / cooldown after repeated failed wake-up biometric attempts
 * and recording sanitized audit events (timestamps, device_id, user_id, reason code — never embeddings).
 */
object WakeUpSecurityPolicy {
    private const val PREFS = "strictrecords_wakeup_security_v1"
    private const val KEY_FAIL_STREAK = "fail_streak"
    private const val KEY_COOLDOWN_UNTIL_MS = "cooldown_until_ms"
    const val MAX_FAILURES_BEFORE_COOLDOWN = 4
    const val COOLDOWN_MS = 60_000L

    fun getCooldownRemainingMs(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
        val until = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_COOLDOWN_UNTIL_MS, 0L)
        return (until - nowMs).coerceAtLeast(0L)
    }

    fun getFailureStreak(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_FAIL_STREAK, 0)

    fun recordSuccess(context: Context, reasonCode: String = "WAKEUP_IDENTITY_VERIFIED") {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_FAIL_STREAK, 0)
            .putLong(KEY_COOLDOWN_UNTIL_MS, 0L)
            .apply()
        FaceTemplateStore.recordVerificationAudit(app, passed = true, reasonCode = reasonCode)
    }

    /** Returns remaining cooldown ms (>0 if rate limit just triggered). */
    fun recordFailure(
        context: Context,
        reasonCode: String,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val app = context.applicationContext
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val nextStreak = p.getInt(KEY_FAIL_STREAK, 0) + 1
        val cooldownUntil = if (nextStreak >= MAX_FAILURES_BEFORE_COOLDOWN) nowMs + COOLDOWN_MS else p.getLong(KEY_COOLDOWN_UNTIL_MS, 0L)
        p.edit()
            .putInt(KEY_FAIL_STREAK, nextStreak)
            .putLong(KEY_COOLDOWN_UNTIL_MS, cooldownUntil)
            .apply()
        val effectiveCode = if (nextStreak >= MAX_FAILURES_BEFORE_COOLDOWN) "${reasonCode}_COOLDOWN" else reasonCode
        FaceTemplateStore.recordVerificationAudit(app, passed = false, reasonCode = effectiveCode)
        return (cooldownUntil - nowMs).coerceAtLeast(0L)
    }
}
