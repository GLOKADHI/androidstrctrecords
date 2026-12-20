@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Stage 1 (10s Neutral Eye Calibration Scan) & Stage 2 (3-Direction Eye-Gaze Challenge) analyzer.
 * Uses bundled offline Google ML Kit Face Detection (`PERFORMANCE_MODE_ACCURATE`) with eye contours
 * and eye-open classification, computing 2D normalized iris-region centroids on mirrored portrait frames:
 * - User looking LEFT shifts iris centroid left -> negative `relGazeX`.
 * - User looking RIGHT shifts iris centroid right -> positive `relGazeX`.
 * - User looking UP shifts iris centroid up -> negative `relGazeY`.
 * - Suspends classification during blinks and rejects head-turn substitution (`HEAD_TURN_REJECTED`).
 */
object WakeUpEyeScanAnalyzer {

    enum class Direction { LEFT, RIGHT, UP }

    const val TRACKER_IMPLEMENTATION = "ML_KIT_2D_EYE_CONTOUR_ESTIMATOR"
    const val IRIS_LANDMARKS_AVAILABLE = false

    data class HeadPoseConfig(
        val yawLeftThresholdDeg: Float = 15.0f,
        val yawRightThresholdDeg: Float = 15.0f,
        val pitchUpThresholdDeg: Float = 11.0f,
        val pitchDownThresholdDeg: Float = 11.0f,
        val neutralMaxYawDeg: Float = 12.0f,
        val neutralMaxPitchDeg: Float = 12.0f,
        val neutralMaxRollDeg: Float = 12.0f,
        val maxExcessiveRollDeg: Float = 18.0f,
        val maxHeadTurnDuringGazeDeg: Float = 11.0f,
        val maxHeadPitchDuringGazeDeg: Float = 10.0f,
        val gazeHorizontalThreshold: Float = 0.065f,
        val gazeVerticalThreshold: Float = 0.055f,
        val blinkOpenThreshold: Float = 0.35f,
        val emaAlpha: Float = 0.45f,
        val holdDurationMs: Long = 550L,
        val minHoldFrames: Int = 3
    )

    data class FrameAnalysis(
        val timestampMs: Long,
        val frameId: Long,
        val meanLuma: Double,
        val contrastScore: Double,
        val sharpnessScore: Double,
        val cameraObstructed: Boolean,
        val lightingOk: Boolean,
        val sharpEnough: Boolean,
        val faceCount: Int,
        val faceVisible: Boolean,
        val faceCentered: Boolean,
        val faceSizeAcceptable: Boolean,
        val headPoseNeutral: Boolean,
        val rollAcceptable: Boolean,
        val excessiveTilt: Boolean,
        val faceBoxNorm: RectF?,
        val yawDeg: Float,
        val pitchDeg: Float,
        val rollDeg: Float,
        val smoothedYawDeg: Float,
        val smoothedPitchDeg: Float,
        val smoothedRollDeg: Float,
        val faceWidthRatio: Float,
        val interEyeRatio: Float,
        val guidance: String,
        val bothEyesDetected: Boolean = true,
        val blinkingOrClosed: Boolean = false,
        val leftEyeOpenProb: Float = 1.0f,
        val rightEyeOpenProb: Float = 1.0f,
        val leftEyeGazeX: Float = 0.5f,
        val leftEyeGazeY: Float = 0.5f,
        val rightEyeGazeX: Float = 0.5f,
        val rightEyeGazeY: Float = 0.5f,
        val smoothedGazeX: Float = 0.5f,
        val smoothedGazeY: Float = 0.5f,
        val leftEyeCenterNormX: Float = 0f,
        val leftEyeCenterNormY: Float = 0f,
        val rightEyeCenterNormX: Float = 0f,
        val rightEyeCenterNormY: Float = 0f,
        val eyeTrackingActive: Boolean = bothEyesDetected && !blinkingOrClosed
    ) {
        val isUsableFaceForPose: Boolean
            get() = !cameraObstructed &&
                lightingOk &&
                sharpEnough &&
                faceCount == 1 &&
                faceVisible &&
                faceCentered &&
                faceSizeAcceptable &&
                bothEyesDetected

        val isScanFrameValid: Boolean
            get() = isUsableFaceForPose &&
                !blinkingOrClosed &&
                headPoseNeutral &&
                rollAcceptable &&
                !excessiveTilt
    }

    /** Exponential moving average smoother to suppress single-frame jitter in gaze & head angles. */
    class PoseSmoother(private val alpha: Float = 0.45f) {
        private var initialized = false
        private var gazeInitialized = false
        var yawDeg: Float = 0f
            private set
        var pitchDeg: Float = 0f
            private set
        var rollDeg: Float = 0f
            private set
        var gazeX: Float = 0.5f
            private set
        var gazeY: Float = 0.5f
            private set

        @Synchronized
        fun reset() {
            initialized = false
            gazeInitialized = false
            yawDeg = 0f
            pitchDeg = 0f
            rollDeg = 0f
            gazeX = 0.5f
            gazeY = 0.5f
        }

        @Synchronized
        fun update(rawYaw: Float, rawPitch: Float, rawRoll: Float): Triple<Float, Float, Float> {
            if (!initialized) {
                yawDeg = rawYaw
                pitchDeg = rawPitch
                rollDeg = rawRoll
                initialized = true
            } else {
                yawDeg += alpha * (rawYaw - yawDeg)
                pitchDeg += alpha * (rawPitch - pitchDeg)
                rollDeg += alpha * (rawRoll - rollDeg)
            }
            return Triple(yawDeg, pitchDeg, rollDeg)
        }

        @Synchronized
        fun updateGaze(rawGazeX: Float, rawGazeY: Float): Pair<Float, Float> {
            if (!gazeInitialized) {
                gazeX = rawGazeX
                gazeY = rawGazeY
                gazeInitialized = true
            } else {
                gazeX += alpha * (rawGazeX - gazeX)
                gazeY += alpha * (rawGazeY - gazeY)
            }
            return gazeX to gazeY
        }
    }

    data class HeadPoseBaseline(
        var sampleCount: Int = 0,
        var sumYaw: Double = 0.0,
        var sumPitch: Double = 0.0,
        var sumRoll: Double = 0.0,
        var sumFaceWidthRatio: Double = 0.0,
        var sumInterEyeRatio: Double = 0.0,
        var sumGazeX: Double = 0.0,
        var sumGazeY: Double = 0.0
    ) {
        val ready: Boolean get() = sampleCount >= MIN_CALIBRATION_SAMPLES
        val baseYawDeg: Float get() = if (sampleCount > 0) (sumYaw / sampleCount).toFloat() else 0f
        val basePitchDeg: Float get() = if (sampleCount > 0) (sumPitch / sampleCount).toFloat() else 0f
        val baseRollDeg: Float get() = if (sampleCount > 0) (sumRoll / sampleCount).toFloat() else 0f
        val baseFaceWidthRatio: Float get() = if (sampleCount > 0) (sumFaceWidthRatio / sampleCount).toFloat() else 0.42f
        val baseInterEyeRatio: Float get() = if (sampleCount > 0) (sumInterEyeRatio / sampleCount).toFloat() else 0.24f
        val baseGazeX: Float get() = if (sampleCount > 0) (sumGazeX / sampleCount).toFloat() else 0.5f
        val baseGazeY: Float get() = if (sampleCount > 0) (sumGazeY / sampleCount).toFloat() else 0.5f

        fun reset() {
            sampleCount = 0
            sumYaw = 0.0
            sumPitch = 0.0
            sumRoll = 0.0
            sumFaceWidthRatio = 0.0
            sumInterEyeRatio = 0.0
            sumGazeX = 0.0
            sumGazeY = 0.0
        }

        fun observeForCalibration(a: FrameAnalysis) {
            if (!a.isScanFrameValid) return
            sampleCount++
            sumYaw += a.smoothedYawDeg
            sumPitch += a.smoothedPitchDeg
            sumRoll += a.smoothedRollDeg
            sumFaceWidthRatio += a.faceWidthRatio
            sumInterEyeRatio += a.interEyeRatio
            sumGazeX += a.smoothedGazeX
            sumGazeY += a.smoothedGazeY
        }
    }

    data class DirectionDetection(
        val detected: Boolean,
        val relativeYawDeg: Float,
        val relativePitchDeg: Float,
        val relativeRollDeg: Float,
        val measuredYawDeg: Float,
        val measuredPitchDeg: Float,
        val measuredRollDeg: Float,
        val tiltRejected: Boolean,
        val progressFraction: Float,
        val confidence: Float,
        val message: String,
        val relativeGazeX: Float = 0f,
        val relativeGazeY: Float = 0f,
        val blinkSuspended: Boolean = false,
        val headMovementRejected: Boolean = false
    )

    private const val MIN_LUMA = 38.0
    private const val MAX_LUMA = 234.0
    private const val MIN_CONTRAST = 10.0
    private const val MIN_SHARPNESS = 16.0
    private const val MIN_FACE_WIDTH_RATIO = 0.22f
    private const val MAX_FACE_WIDTH_RATIO = 0.74f
    const val MIN_CALIBRATION_SAMPLES = 6

    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(0.20f)
                .enableTracking()
                .build()
        )
    }

    /** Idempotently warms the shared ML Kit FaceDetector on feature entry (never during Stage 1 startup). */
    fun ensureInitialized() {
        detector
    }

    @Synchronized
    fun analyze(
        source: Bitmap,
        frameId: Long,
        timestampMs: Long,
        baseline: HeadPoseBaseline? = null,
        smoother: PoseSmoother? = null,
        config: HeadPoseConfig = HeadPoseConfig()
    ): FrameAnalysis {
        val width = min(source.width, 480).coerceAtLeast(160)
        val height = max(2, (source.height * width.toFloat() / source.width).roundToInt())
        val scaled = if (source.width == width && source.height == height) {
            source
        } else {
            Bitmap.createScaledBitmap(source, width, height, true)
        }

        val pixels = IntArray(width * height)
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)

        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (y in height / 8 until height * 7 / 8 step 3) {
            val row = y * width
            for (x in width / 8 until width * 7 / 8 step 3) {
                val p = pixels[row + x]
                val luma = 0.299 * ((p shr 16) and 255) +
                    0.587 * ((p shr 8) and 255) +
                    0.114 * (p and 255)
                sum += luma
                sumSq += luma * luma
                count++
            }
        }
        val meanLuma = sum / max(1, count)
        val contrast = sqrt(max(0.0, sumSq / max(1, count) - meanLuma * meanLuma))
        val obstructed = meanLuma < 24.0 || contrast < 7.0
        val lightingOk = !obstructed && meanLuma in MIN_LUMA..MAX_LUMA && contrast >= MIN_CONTRAST
        val sharpness = computeSharpness(pixels, width, height, width / 5, height / 5, width * 4 / 5, height * 4 / 5)
        val sharpEnough = sharpness >= MIN_SHARPNESS

        fun emptyResult(guidance: String, faceCount: Int = 0): FrameAnalysis {
            smoother?.reset()
            if (scaled !== source) scaled.recycle()
            return FrameAnalysis(
                timestampMs = timestampMs,
                frameId = frameId,
                meanLuma = meanLuma,
                contrastScore = contrast,
                sharpnessScore = sharpness,
                cameraObstructed = obstructed,
                lightingOk = lightingOk,
                sharpEnough = sharpEnough,
                faceCount = faceCount,
                faceVisible = false,
                faceCentered = false,
                faceSizeAcceptable = false,
                headPoseNeutral = false,
                rollAcceptable = false,
                excessiveTilt = false,
                faceBoxNorm = null,
                yawDeg = 0f,
                pitchDeg = 0f,
                rollDeg = 0f,
                smoothedYawDeg = 0f,
                smoothedPitchDeg = 0f,
                smoothedRollDeg = 0f,
                faceWidthRatio = 0f,
                interEyeRatio = 0f,
                guidance = guidance
            )
        }

        if (obstructed) {
            return emptyResult("Camera covered or too dark — uncover lens and brighten room")
        }

        val faces: List<Face> = try {
            val task = detector.process(InputImage.fromBitmap(scaled, 0))
            Tasks.await(task, 1800L, TimeUnit.MILLISECONDS)
        } catch (err: Throwable) {
            val detail = err.cause?.message ?: err.message ?: err.javaClass.simpleName
            Log.e("WakeUpEyeScanAnalyzer", "ML Kit face detector failed: $detail", err)
            return emptyResult("Face tracker error ($detail) — hold steady and retry")
        }

        if (faces.isEmpty()) {
            return emptyResult(
                if (!lightingOk) "No face detected — improve lighting" else "No face detected"
            )
        }
        if (faces.size > 1) {
            return emptyResult("Multiple faces detected. Only the registered user must be in view.", faceCount = faces.size)
        }

        val face = faces[0]
        val b = face.boundingBox
        val boxNorm = RectF(
            b.left.toFloat() / width,
            b.top.toFloat() / height,
            b.right.toFloat() / width,
            b.bottom.toFloat() / height
        )
        val faceWidthRatio = boxNorm.width().coerceAtLeast(0f)

        val leftLandmark = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
        val rightLandmark = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
        val leftContour = face.getContour(FaceContour.LEFT_EYE)?.points ?: emptyList()
        val rightContour = face.getContour(FaceContour.RIGHT_EYE)?.points ?: emptyList()
        val bothEyesDetected = (leftLandmark != null || leftContour.isNotEmpty()) &&
            (rightLandmark != null || rightContour.isNotEmpty())

        val leftOpenProb = face.leftEyeOpenProbability ?: if (leftLandmark != null) 0.85f else 0f
        val rightOpenProb = face.rightEyeOpenProbability ?: if (rightLandmark != null) 0.85f else 0f
        val blinkingOrClosed = bothEyesDetected &&
            (leftOpenProb < config.blinkOpenThreshold || rightOpenProb < config.blinkOpenThreshold)

        val interEyeRatio = if (leftLandmark != null && rightLandmark != null) {
            hypot(leftLandmark.x - rightLandmark.x, leftLandmark.y - rightLandmark.y) / width
        } else 0f

        val (lGazeX, lGazeY) = estimateEyeGazeFromRegion(
            pixels, width, height, leftContour, leftLandmark?.x, leftLandmark?.y, b.width() * 0.14f
        )
        val (rGazeX, rGazeY) = estimateEyeGazeFromRegion(
            pixels, width, height, rightContour, rightLandmark?.x, rightLandmark?.y, b.width() * 0.14f
        )
        val combinedGazeX = (lGazeX + rGazeX) / 2f
        val combinedGazeY = (lGazeY + rGazeY) / 2f
        val (smoothGazeX, smoothGazeY) = if (bothEyesDetected && !blinkingOrClosed) {
            smoother?.updateGaze(combinedGazeX, combinedGazeY) ?: (combinedGazeX to combinedGazeY)
        } else {
            (smoother?.gazeX ?: 0.5f) to (smoother?.gazeY ?: 0.5f)
        }

        val leftEyeNormX = (leftLandmark?.x ?: leftContour.map { it.x }.average().toFloat()) / width
        val leftEyeNormY = (leftLandmark?.y ?: leftContour.map { it.y }.average().toFloat()) / height
        val rightEyeNormX = (rightLandmark?.x ?: rightContour.map { it.x }.average().toFloat()) / width
        val rightEyeNormY = (rightLandmark?.y ?: rightContour.map { it.y }.average().toFloat()) / height

        val insideFrame = boxNorm.left > 0.02f && boxNorm.top > 0.02f &&
            boxNorm.right < 0.98f && boxNorm.bottom < 0.98f
        val faceSizeOk = faceWidthRatio in MIN_FACE_WIDTH_RATIO..MAX_FACE_WIDTH_RATIO
        val faceCentered = insideFrame &&
            boxNorm.centerX() in 0.24f..0.76f &&
            boxNorm.centerY() in 0.18f..0.82f

        val rawYaw = face.headEulerAngleY
        val rawPitch = face.headEulerAngleX
        val rawRoll = face.headEulerAngleZ
        val (smoothYaw, smoothPitch, smoothRoll) = smoother?.update(rawYaw, rawPitch, rawRoll)
            ?: Triple(rawYaw, rawPitch, rawRoll)

        val baseRoll = if (baseline != null && baseline.ready) baseline.baseRollDeg else 0f
        val relRoll = abs(smoothRoll - baseRoll)
        val excessiveTilt = relRoll > config.maxExcessiveRollDeg
        val neutralPoseOk = abs(smoothYaw) <= config.neutralMaxYawDeg &&
            abs(smoothPitch) <= config.neutralMaxPitchDeg
        val rollNeutralOk = abs(smoothRoll) <= config.neutralMaxRollDeg

        val guidance = adaptiveGuidance(
            lightingOk = lightingOk,
            meanLuma = meanLuma,
            sharpEnough = sharpEnough,
            faceVisible = true,
            faceCount = 1,
            faceWidthRatio = faceWidthRatio,
            faceCentered = faceCentered,
            headPoseNeutral = neutralPoseOk,
            excessiveTilt = !rollNeutralOk,
            bothEyesDetected = bothEyesDetected,
            blinkingOrClosed = blinkingOrClosed
        )

        if (scaled !== source) scaled.recycle()
        return FrameAnalysis(
            timestampMs = timestampMs,
            frameId = frameId,
            meanLuma = meanLuma,
            contrastScore = contrast,
            sharpnessScore = sharpness,
            cameraObstructed = obstructed,
            lightingOk = lightingOk,
            sharpEnough = sharpEnough,
            faceCount = 1,
            faceVisible = true,
            faceCentered = faceCentered,
            faceSizeAcceptable = faceSizeOk,
            headPoseNeutral = neutralPoseOk,
            rollAcceptable = rollNeutralOk,
            excessiveTilt = excessiveTilt,
            faceBoxNorm = boxNorm,
            yawDeg = rawYaw,
            pitchDeg = rawPitch,
            rollDeg = rawRoll,
            smoothedYawDeg = smoothYaw,
            smoothedPitchDeg = smoothPitch,
            smoothedRollDeg = smoothRoll,
            faceWidthRatio = faceWidthRatio,
            interEyeRatio = interEyeRatio,
            guidance = guidance,
            bothEyesDetected = bothEyesDetected,
            blinkingOrClosed = blinkingOrClosed,
            leftEyeOpenProb = leftOpenProb,
            rightEyeOpenProb = rightOpenProb,
            leftEyeGazeX = lGazeX,
            leftEyeGazeY = lGazeY,
            rightEyeGazeX = rGazeX,
            rightEyeGazeY = rGazeY,
            smoothedGazeX = smoothGazeX,
            smoothedGazeY = smoothGazeY,
            leftEyeCenterNormX = leftEyeNormX.coerceIn(0f, 1f),
            leftEyeCenterNormY = leftEyeNormY.coerceIn(0f, 1f),
            rightEyeCenterNormX = rightEyeNormX.coerceIn(0f, 1f),
            rightEyeCenterNormY = rightEyeNormY.coerceIn(0f, 1f),
            eyeTrackingActive = bothEyesDetected && !blinkingOrClosed && lightingOk && sharpEnough
        )
    }

    fun adaptiveGuidance(
        lightingOk: Boolean,
        meanLuma: Double,
        sharpEnough: Boolean,
        faceVisible: Boolean,
        faceCount: Int,
        faceWidthRatio: Float,
        faceCentered: Boolean,
        headPoseNeutral: Boolean,
        excessiveTilt: Boolean,
        bothEyesDetected: Boolean = true,
        blinkingOrClosed: Boolean = false
    ): String = when {
        !faceVisible -> if (!lightingOk) "No face detected — improve lighting" else "No face detected"
        faceCount > 1 -> "Multiple faces detected. Only the registered user must be in view."
        !lightingOk -> if (meanLuma < MIN_LUMA) "Improve lighting — face too dark" else "Improve lighting — reduce glare"
        faceWidthRatio > MAX_FACE_WIDTH_RATIO -> "Move farther away"
        faceWidthRatio in 0.001f..(MIN_FACE_WIDTH_RATIO - 0.001f) -> "Move closer"
        !faceCentered -> "Centre your face"
        !bothEyesDetected -> "Keep both eyes clearly visible"
        blinkingOrClosed -> "Keep both eyes open and steady"
        excessiveTilt -> "Keep your head upright"
        !headPoseNeutral -> "Look at the camera to calibrate eyes"
        !sharpEnough -> "Hold steady"
        else -> "Look at the camera — eye calibration active"
    }

    fun evaluateDirection(
        direction: Direction,
        analysis: FrameAnalysis,
        baseline: HeadPoseBaseline,
        config: HeadPoseConfig = HeadPoseConfig()
    ): DirectionDetection {
        val rawYaw = analysis.smoothedYawDeg
        val rawPitch = analysis.smoothedPitchDeg
        val rawRoll = analysis.smoothedRollDeg

        if (!analysis.faceVisible || analysis.faceCount != 1) {
            return DirectionDetection(
                detected = false,
                relativeYawDeg = 0f,
                relativePitchDeg = 0f,
                relativeRollDeg = 0f,
                measuredYawDeg = rawYaw,
                measuredPitchDeg = rawPitch,
                measuredRollDeg = rawRoll,
                tiltRejected = false,
                progressFraction = 0f,
                confidence = 0f,
                message = if (analysis.faceCount > 1) {
                    "Multiple faces detected. Only the registered user must be in view."
                } else {
                    "No face detected"
                }
            )
        }

        val relYaw = rawYaw - baseline.baseYawDeg
        val relPitch = rawPitch - baseline.basePitchDeg
        val relRoll = rawRoll - baseline.baseRollDeg
        val relGazeX = analysis.smoothedGazeX - baseline.baseGazeX
        val relGazeY = analysis.smoothedGazeY - baseline.baseGazeY

        if (!analysis.bothEyesDetected) {
            return DirectionDetection(
                detected = false,
                relativeYawDeg = relYaw,
                relativePitchDeg = relPitch,
                relativeRollDeg = relRoll,
                measuredYawDeg = rawYaw,
                measuredPitchDeg = rawPitch,
                measuredRollDeg = rawRoll,
                tiltRejected = false,
                progressFraction = 0f,
                confidence = 0f,
                message = "Keep both eyes clearly visible",
                relativeGazeX = relGazeX,
                relativeGazeY = relGazeY
            )
        }

        if (analysis.blinkingOrClosed) {
            return DirectionDetection(
                detected = false,
                relativeYawDeg = relYaw,
                relativePitchDeg = relPitch,
                relativeRollDeg = relRoll,
                measuredYawDeg = rawYaw,
                measuredPitchDeg = rawPitch,
                measuredRollDeg = rawRoll,
                tiltRejected = false,
                progressFraction = 0f,
                confidence = 0f,
                message = "Blink detected — keep eyes open looking ${directionHint(direction)}",
                relativeGazeX = relGazeX,
                relativeGazeY = relGazeY,
                blinkSuspended = true
            )
        }

        if (!analysis.lightingOk || !analysis.sharpEnough) {
            return DirectionDetection(
                detected = false,
                relativeYawDeg = relYaw,
                relativePitchDeg = relPitch,
                relativeRollDeg = relRoll,
                measuredYawDeg = rawYaw,
                measuredPitchDeg = rawPitch,
                measuredRollDeg = rawRoll,
                tiltRejected = false,
                progressFraction = 0f,
                confidence = 0f,
                message = analysis.guidance,
                relativeGazeX = relGazeX,
                relativeGazeY = relGazeY
            )
        }

        if (!analysis.faceCentered || !analysis.faceSizeAcceptable) {
            return DirectionDetection(
                detected = false,
                relativeYawDeg = relYaw,
                relativePitchDeg = relPitch,
                relativeRollDeg = relRoll,
                measuredYawDeg = rawYaw,
                measuredPitchDeg = rawPitch,
                measuredRollDeg = rawRoll,
                tiltRejected = false,
                progressFraction = 0f,
                confidence = 0f,
                message = if (analysis.faceWidthRatio > MAX_FACE_WIDTH_RATIO) "Move farther away"
                else if (analysis.faceWidthRatio < MIN_FACE_WIDTH_RATIO) "Move closer"
                else "Centre your face in the oval",
                relativeGazeX = relGazeX,
                relativeGazeY = relGazeY
            )
        }

        // Reject deliberate head movement/tilt substitution — require genuine eye movement while head stays steady
        if (abs(relRoll) > config.maxExcessiveRollDeg ||
            abs(relYaw) > config.maxHeadTurnDuringGazeDeg ||
            abs(relPitch) > config.maxHeadPitchDuringGazeDeg
        ) {
            return DirectionDetection(
                detected = false,
                relativeYawDeg = relYaw,
                relativePitchDeg = relPitch,
                relativeRollDeg = relRoll,
                measuredYawDeg = rawYaw,
                measuredPitchDeg = rawPitch,
                measuredRollDeg = rawRoll,
                tiltRejected = true,
                progressFraction = 0f,
                confidence = 0f,
                message = "Keep head steady — move only your eyes ${directionHint(direction)}",
                relativeGazeX = relGazeX,
                relativeGazeY = relGazeY,
                headMovementRejected = true
            )
        }

        val (deltaTowardTarget, threshold) = when (direction) {
            Direction.LEFT -> -relGazeX to config.gazeHorizontalThreshold
            Direction.RIGHT -> relGazeX to config.gazeHorizontalThreshold
            Direction.UP -> -relGazeY to config.gazeVerticalThreshold
        }

        val progress = (deltaTowardTarget / threshold).coerceIn(0f, 1.5f)
        val confidence = (deltaTowardTarget / (threshold * 1.4f)).coerceIn(0f, 1f)
        if (deltaTowardTarget >= threshold) {
            return DirectionDetection(
                detected = true,
                relativeYawDeg = relYaw,
                relativePitchDeg = relPitch,
                relativeRollDeg = relRoll,
                measuredYawDeg = rawYaw,
                measuredPitchDeg = rawPitch,
                measuredRollDeg = rawRoll,
                tiltRejected = false,
                progressFraction = progress.coerceIn(0f, 1f),
                confidence = confidence.coerceAtLeast(0.72f),
                message = "Hold steady...",
                relativeGazeX = relGazeX,
                relativeGazeY = relGazeY
            )
        }

        val gazeHint = when {
            deltaTowardTarget < -threshold * 0.7f -> "Wrong gaze direction — ${instructionFor(direction)}"
            progress > 0.35f -> "Hold steady looking ${directionHint(direction)}..."
            else -> instructionFor(direction)
        }

        return DirectionDetection(
            detected = false,
            relativeYawDeg = relYaw,
            relativePitchDeg = relPitch,
            relativeRollDeg = relRoll,
            measuredYawDeg = rawYaw,
            measuredPitchDeg = rawPitch,
            measuredRollDeg = rawRoll,
            tiltRejected = false,
            progressFraction = progress.coerceIn(0f, 1f),
            confidence = confidence,
            message = gazeHint,
            relativeGazeX = relGazeX,
            relativeGazeY = relGazeY
        )
    }

    fun instructionFor(direction: Direction): String = when (direction) {
        Direction.LEFT -> "Look LEFT with your eyes"
        Direction.RIGHT -> "Look RIGHT with your eyes"
        Direction.UP -> "Look UP with your eyes"
    }

    /** Estimates normalized iris/pupil centroid (0..1) inside one eye contour ROI via dark-pixel weighting. */
    private fun estimateEyeGazeFromRegion(
        pixels: IntArray,
        w: Int,
        h: Int,
        contour: List<android.graphics.PointF>,
        landmarkX: Float?,
        landmarkY: Float?,
        fallbackRadius: Float
    ): Pair<Float, Float> {
        val minX: Int
        val maxX: Int
        val minY: Int
        val maxY: Int
        if (contour.size >= 6) {
            minX = (contour.minOf { it.x }.roundToInt()).coerceIn(0, w - 2)
            maxX = (contour.maxOf { it.x }.roundToInt()).coerceIn(minX + 2, w - 1)
            minY = (contour.minOf { it.y }.roundToInt()).coerceIn(0, h - 2)
            maxY = (contour.maxOf { it.y }.roundToInt()).coerceIn(minY + 2, h - 1)
        } else if (landmarkX != null && landmarkY != null) {
            val rx = fallbackRadius.roundToInt().coerceAtLeast(6)
            val ry = (fallbackRadius * 0.55f).roundToInt().coerceAtLeast(4)
            minX = (landmarkX.roundToInt() - rx).coerceIn(0, w - 2)
            maxX = (landmarkX.roundToInt() + rx).coerceIn(minX + 2, w - 1)
            minY = (landmarkY.roundToInt() - ry).coerceIn(0, h - 2)
            maxY = (landmarkY.roundToInt() + ry).coerceIn(minY + 2, h - 1)
        } else {
            return 0.5f to 0.5f
        }

        val boxW = max(1, maxX - minX)
        val boxH = max(1, maxY - minY)
        var maxLuma = 0.0
        val sampleLumas = DoubleArray(boxW * boxH)
        for (dy in 0 until boxH) {
            val py = minY + dy
            val rowOffset = py * w
            for (dx in 0 until boxW) {
                val p = pixels[rowOffset + minX + dx]
                val luma = 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)
                sampleLumas[dy * boxW + dx] = luma
                if (luma > maxLuma) maxLuma = luma
            }
        }
        var sumW = 0.0
        var sumX = 0.0
        var sumY = 0.0
        for (dy in 0 until boxH) {
            for (dx in 0 until boxW) {
                val darkness = max(0.0, maxLuma - sampleLumas[dy * boxW + dx])
                val weight = darkness * darkness
                sumW += weight
                sumX += weight * dx
                sumY += weight * dy
            }
        }
        if (sumW <= 1e-3) return 0.5f to 0.5f
        val gx = ((sumX / sumW) / boxW).toFloat().coerceIn(0.05f, 0.95f)
        val gy = ((sumY / sumW) / boxH).toFloat().coerceIn(0.05f, 0.95f)
        return gx to gy
    }

    private fun directionHint(direction: Direction): String = when (direction) {
        Direction.LEFT -> "left"
        Direction.RIGHT -> "right"
        Direction.UP -> "up"
    }

    private fun computeSharpness(
        pixels: IntArray,
        w: Int,
        h: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int
    ): Double {
        val sx0 = x0.coerceIn(1, w - 2)
        val sx1 = x1.coerceIn(sx0 + 1, w - 2)
        val sy0 = y0.coerceIn(1, h - 2)
        val sy1 = y1.coerceIn(sy0 + 1, h - 2)
        var sumSq = 0.0
        var count = 0
        for (y in sy0..sy1 step 2) {
            val row = y * w
            for (x in sx0..sx1 step 2) {
                fun lumaAt(idx: Int): Double {
                    val p = pixels[idx]
                    return 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)
                }
                val center = lumaAt(row + x)
                val lap = 4.0 * center - lumaAt(row + x - 1) - lumaAt(row + x + 1) - lumaAt(row - w + x) - lumaAt(row + w + x)
                sumSq += lap * lap
                count++
            }
        }
        return sqrt(sumSq / max(1, count))
    }
}
