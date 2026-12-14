@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.os.SystemClock

/**
 * Live Video Food Analysis session & throttling controller.
 * - Throttles CameraX frame sampling (default 2,500ms) so cloud/AI inference is never flooded.
 * - Supports Pause, Resume, and End Scan lifecycle.
 * - Presents nutrition values as estimates requiring explicit user confirmation before saving.
 */
object LiveFoodAnalysisEngine {

    enum class ScanState {
        IDLE,
        CAMERA_PERMISSION_REQUIRED,
        LIVE_SCANNING,
        PAUSED,
        CONFIRMING_MEAL,
        SAVED,
        ENDED
    }

    data class DetectedFoodItem(
        val name: String,
        val portionEstimate: String,
        val approxCalories: Int,
        val proteinGrams: Float,
        val carbsGrams: Float,
        val fatGrams: Float,
        val confidence: Float
    )

    data class LiveFoodSession(
        val state: ScanState = ScanState.IDLE,
        val lastFrameAnalyzedElapsedMs: Long = -10_000L,
        val items: List<DetectedFoodItem> = emptyList(),
        val disclaimer: String = "Nutritional values are AI estimates, not medical advice."
    ) {
        fun shouldSampleFrame(nowElapsedMs: Long, throttleMs: Long = 2_500L): Boolean {
            if (state != ScanState.LIVE_SCANNING) return false
            return (nowElapsedMs - lastFrameAnalyzedElapsedMs) >= throttleMs
        }

        fun totalCalories(): Int = items.sumOf { it.approxCalories }
    }
}
