@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.os.SystemClock

/**
 * Live Video Food Analysis session & throttling controller.
 * - Throttles CameraX frame sampling (default 2,500ms) so cloud/AI inference is never flooded.
 * - Supports Pause, Resume, and End Scan lifecycle.
 * - Clearly distinguishes object detection from food classification.
 * - Never invents food labels or confidence scores; returns "Unknown food" / "Review required" when uncertain.
 * - Keeps bounding box overlays separate from original evidence images.
 * - Presents nutrition values as estimates requiring explicit user confirmation before saving.
 */
object LiveFoodAnalysisEngine {

    const val UNKNOWN_FOOD_LABEL = "Unknown food"
    const val REVIEW_REQUIRED_LABEL = "Review required"
    const val DEFAULT_UNCERTAINTY_CONFIDENCE_THRESHOLD = 0.60f

    enum class ScanState {
        IDLE,
        CAMERA_PERMISSION_REQUIRED,
        LIVE_SCANNING,
        PAUSED,
        CONFIRMING_MEAL,
        SAVED,
        ENDED
    }

    /**
     * Separates raw object detection from verified food classification.
     */
    enum class RecognitionStage {
        DETECTION_ONLY,
        CLASSIFIED,
        UNCERTAIN
    }

    /**
     * Normalized overlay coordinates rendered in the UI layer only.
     * Never drawn into or mutated onto the original evidence image.
     */
    data class BoundingBox(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    )

    data class DetectedFoodItem(
        val name: String,
        val portionEstimate: String,
        val approxCalories: Int,
        val proteinGrams: Float,
        val carbsGrams: Float,
        val fatGrams: Float,
        val confidence: Float,
        val recognitionStage: RecognitionStage = RecognitionStage.DETECTION_ONLY,
        val statusLabel: String = if (
            confidence.isFinite() &&
            confidence >= DEFAULT_UNCERTAINTY_CONFIDENCE_THRESHOLD &&
            name.isNotBlank() &&
            name != UNKNOWN_FOOD_LABEL
        ) {
            "Classified"
        } else {
            REVIEW_REQUIRED_LABEL
        },
        val overlayBox: BoundingBox? = null,
        val reviewRequired: Boolean = statusLabel == REVIEW_REQUIRED_LABEL ||
            recognitionStage != RecognitionStage.CLASSIFIED ||
            name.isBlank() ||
            name == UNKNOWN_FOOD_LABEL ||
            !confidence.isFinite() ||
            confidence < DEFAULT_UNCERTAINTY_CONFIDENCE_THRESHOLD
    )

    /**
     * Creates a detection-only entry without inventing a food label or confidence score.
     */
    fun fromDetectionOnly(
        overlayBox: BoundingBox? = null,
        portionEstimate: String = ""
    ): DetectedFoodItem = DetectedFoodItem(
        name = UNKNOWN_FOOD_LABEL,
        portionEstimate = portionEstimate,
        approxCalories = 0,
        proteinGrams = 0f,
        carbsGrams = 0f,
        fatGrams = 0f,
        confidence = 0f,
        recognitionStage = RecognitionStage.DETECTION_ONLY,
        statusLabel = REVIEW_REQUIRED_LABEL,
        overlayBox = overlayBox,
        reviewRequired = true
    )

    /**
     * Wraps a classifier output while never fabricating missing labels or confidence scores.
     * Falls back to "Unknown food" / "Review required" whenever the output is missing or uncertain.
     */
    fun fromClassification(
        label: String?,
        confidence: Float?,
        portionEstimate: String = "",
        approxCalories: Int = 0,
        proteinGrams: Float = 0f,
        carbsGrams: Float = 0f,
        fatGrams: Float = 0f,
        overlayBox: BoundingBox? = null,
        minConfidence: Float = DEFAULT_UNCERTAINTY_CONFIDENCE_THRESHOLD
    ): DetectedFoodItem {
        val cleanLabel = label?.trim().orEmpty()
        val validConfidence = confidence?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        val isCertain = cleanLabel.isNotEmpty() &&
            !cleanLabel.equals(UNKNOWN_FOOD_LABEL, ignoreCase = true) &&
            validConfidence != null &&
            validConfidence >= minConfidence

        return if (isCertain) {
            DetectedFoodItem(
                name = cleanLabel,
                portionEstimate = portionEstimate,
                approxCalories = approxCalories.coerceAtLeast(0),
                proteinGrams = proteinGrams.coerceAtLeast(0f),
                carbsGrams = carbsGrams.coerceAtLeast(0f),
                fatGrams = fatGrams.coerceAtLeast(0f),
                confidence = validConfidence!!,
                recognitionStage = RecognitionStage.CLASSIFIED,
                statusLabel = "Classified",
                overlayBox = overlayBox,
                reviewRequired = false
            )
        } else {
            DetectedFoodItem(
                name = UNKNOWN_FOOD_LABEL,
                portionEstimate = portionEstimate,
                approxCalories = 0,
                proteinGrams = 0f,
                carbsGrams = 0f,
                fatGrams = 0f,
                confidence = validConfidence ?: 0f,
                recognitionStage = RecognitionStage.UNCERTAIN,
                statusLabel = REVIEW_REQUIRED_LABEL,
                overlayBox = overlayBox,
                reviewRequired = true
            )
        }
    }

    data class LiveFoodSession(
        val state: ScanState = ScanState.IDLE,
        val lastFrameAnalyzedElapsedMs: Long = -10_000L,
        val items: List<DetectedFoodItem> = emptyList(),
        val disclaimer: String = "Nutritional values are AI estimates, not medical advice.",
        val overlayBoxesSeparateFromEvidence: Boolean = true
    ) {
        fun shouldSampleFrame(nowElapsedMs: Long, throttleMs: Long = 2_500L): Boolean {
            if (state != ScanState.LIVE_SCANNING) return false
            return (nowElapsedMs - lastFrameAnalyzedElapsedMs) >= throttleMs
        }

        fun totalCalories(): Int = items.sumOf { it.approxCalories }

        fun needsReview(): Boolean = items.any {
            it.reviewRequired || it.recognitionStage != RecognitionStage.CLASSIFIED
        }
    }
}
