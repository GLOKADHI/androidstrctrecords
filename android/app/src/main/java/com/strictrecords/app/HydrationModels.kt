@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONObject

/**
 * StrictRecords — Hourly Water Intake Data Models
 */

enum class HydrationSlotStatus {
    UPCOMING,
    OPEN,
    ACCEPTED,
    PENDING_VALIDATION,
    REJECTED,
    EXEMPT,
    MISSED;

    companion object {
        fun fromString(value: String): HydrationSlotStatus {
            return try {
                valueOf(value.uppercase())
            } catch (_: Exception) {
                UPCOMING
            }
        }
    }
}

enum class HydrationValidationStatus {
    APPROVED,
    REJECTED,
    NEEDS_REVIEW;

    companion object {
        fun fromString(value: String): HydrationValidationStatus {
            return try {
                valueOf(value.uppercase())
            } catch (_: Exception) {
                NEEDS_REVIEW
            }
        }
    }
}

data class HydrationSlot(
    val slotId: String,
    val accountId: String = "user_lok",
    val date: String,
    val hour: intHour,
    val timeLabel: String,
    val windowStart: String,
    val windowEnd: String,
    var status: HydrationSlotStatus,
    var submissionId: String? = null,
    var pointsAwarded: Int = 0
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("slot_id", slotId)
            put("account_id", accountId)
            put("date", date)
            put("hour", hour)
            put("time_label", timeLabel)
            put("window_start", windowStart)
            put("window_end", windowEnd)
            put("status", status.name)
            put("submission_id", submissionId ?: JSONObject.NULL)
            put("points_awarded", pointsAwarded)
        }
    }

    companion object {
        fun fromJsonObject(obj: JSONObject): HydrationSlot {
            return HydrationSlot(
                slotId = obj.optString("slot_id"),
                accountId = obj.optString("account_id", "user_lok"),
                date = obj.optString("date"),
                hour = obj.optInt("hour"),
                timeLabel = obj.optString("time_label"),
                windowStart = obj.optString("window_start"),
                windowEnd = obj.optString("window_end"),
                status = HydrationSlotStatus.fromString(obj.optString("status")),
                submissionId = if (obj.isNull("submission_id")) null else obj.optString("submission_id"),
                pointsAwarded = obj.optInt("points_awarded", 0)
            )
        }
    }
}

typealias intHour = Int

data class HydrationSubmission(
    val submissionId: String,
    val accountId: String = "user_lok",
    val slotId: String,
    val date: String,
    val hour: Int,
    var beforePhotoPath: String = "",
    var beforePhotoSha256: String = "",
    var beforeCapturedAt: String = "",
    var afterPhotoPath: String = "",
    var afterPhotoSha256: String = "",
    var afterCapturedAt: String = "",
    var status: HydrationValidationStatus = HydrationValidationStatus.NEEDS_REVIEW,
    var gemmaResponseJson: String = "",
    var pointsAwarded: Int = 0,
    var pointsTransactionId: String? = null,
    var uploadStatus: String = "PENDING"
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("submission_id", submissionId)
            put("account_id", accountId)
            put("slot_id", slotId)
            put("date", date)
            put("hour", hour)
            put("before_photo_path", beforePhotoPath)
            put("before_photo_sha256", beforePhotoSha256)
            put("before_captured_at", beforeCapturedAt)
            put("after_photo_path", afterPhotoPath)
            put("after_photo_sha256", afterPhotoSha256)
            put("after_captured_at", afterCapturedAt)
            put("status", status.name)
            put("gemma_response_json", gemmaResponseJson)
            put("points_awarded", pointsAwarded)
            put("points_transaction_id", pointsTransactionId ?: JSONObject.NULL)
            put("upload_status", uploadStatus)
        }
    }
}

enum class WaterAnalysisState {
    IDLE,
    PROCESSING,
    AWAITING_CONFIRMATION,
    UNCLEAR_NEEDS_MANUAL,
    FAILED,
    CONFIRMED
}

data class GemmaHydrationDecision(
    val submissionId: String,
    val hourlySlotId: String,
    val validationStatus: HydrationValidationStatus,
    val waterVisible: Boolean,
    val glassEmpty: Boolean,
    val sameGlassConsistency: String,
    val sequenceConsistency: String,
    val confidence: String,
    val explanation: String,
    val warnings: List<String> = emptyList(),
    val pointsAwarded: Int = 0,
    val isDrinkingWater: Boolean = waterVisible,
    val containerType: String = "GLASS",
    val estimatedMl: Int = 250,
    val estimatedGlasses: Int = 1,
    val analysisState: WaterAnalysisState = WaterAnalysisState.AWAITING_CONFIRMATION,
    val provider: String = "BACKEND_GEMMA",
    val errorMessage: String? = null
) {
    companion object {
        fun fromJsonObject(obj: JSONObject): GemmaHydrationDecision {
            val beforeObj = obj.optJSONObject("before_image")
            val afterObj = obj.optJSONObject("after_image")
            val warningsList = mutableListOf<String>()
            val warnArray = obj.optJSONArray("warnings")
            if (warnArray != null) {
                for (i in 0 until warnArray.length()) {
                    warningsList.add(warnArray.optString(i))
                }
            }
            val validationStatus = HydrationValidationStatus.fromString(obj.optString("validation_status", "NEEDS_REVIEW"))
            val waterVisible = beforeObj?.optBoolean("water_visible", false) ?: obj.optBoolean("is_drinking_water", false)
            val isDrinkingWater = obj.optBoolean("is_drinking_water", waterVisible)
            val confidence = obj.optString("confidence", "MEDIUM").uppercase()
            val containerType = obj.optString("container_type", "GLASS").ifBlank { "GLASS" }.uppercase()
            val rawGlasses = obj.optInt("estimated_glasses", 0)
            val rawMl = obj.optInt("estimated_ml", 0)
            val estimatedMl = when {
                rawMl in 50..2000 -> rawMl
                rawGlasses in 1..4 -> rawGlasses * 250
                else -> 250
            }
            val estimatedGlasses = when {
                rawGlasses in 1..4 -> rawGlasses
                else -> kotlin.math.round(estimatedMl / 250.0).toInt().coerceIn(1, 4)
            }
            val provider = obj.optString("provider", "BACKEND_GEMMA").ifBlank { "BACKEND_GEMMA" }
            val errorMessage = obj.optString("error_message", "").ifBlank { null }
            val explicitState = obj.optString("analysis_state", "").uppercase()
            val analysisState = when {
                explicitState.isNotBlank() -> runCatching { WaterAnalysisState.valueOf(explicitState) }
                    .getOrDefault(WaterAnalysisState.AWAITING_CONFIRMATION)
                !errorMessage.isNullOrBlank() -> WaterAnalysisState.FAILED
                validationStatus == HydrationValidationStatus.APPROVED && isDrinkingWater && confidence != "LOW" ->
                    WaterAnalysisState.AWAITING_CONFIRMATION
                else -> WaterAnalysisState.UNCLEAR_NEEDS_MANUAL
            }
            return GemmaHydrationDecision(
                submissionId = obj.optString("submission_id"),
                hourlySlotId = obj.optString("hourly_slot_id"),
                validationStatus = validationStatus,
                waterVisible = waterVisible,
                glassEmpty = afterObj?.optBoolean("glass_empty_or_substantially_empty", false) ?: false,
                sameGlassConsistency = obj.optString("same_glass_consistency", "MEDIUM"),
                sequenceConsistency = obj.optString("sequence_consistency", "UNCERTAIN"),
                confidence = confidence,
                explanation = obj.optString("explanation", ""),
                warnings = warningsList,
                pointsAwarded = obj.optInt("points_awarded", 0),
                isDrinkingWater = isDrinkingWater,
                containerType = containerType,
                estimatedMl = estimatedMl,
                estimatedGlasses = estimatedGlasses,
                analysisState = analysisState,
                provider = provider,
                errorMessage = errorMessage
            )
        }
    }
}

data class DailyHydrationSummary(
    val date: String,
    val acceptedChecks: Int,
    val pendingChecks: Int,
    val rejectedChecks: Int,
    val exemptChecks: Int,
    val pointsEarnedToday: Int,
    val nextReminder: String,
    val currentSlot: HydrationSlot?,
    val slots: List<HydrationSlot>
)

data class HydrationDraft(
    val slotId: String? = null,
    val beforePath: String? = null,
    val beforeSha256: String? = null,
    val beforeCapturedAt: String? = null,
    val afterPath: String? = null,
    val afterSha256: String? = null,
    val afterCapturedAt: String? = null
) {
    val isComplete: Boolean
        get() = !beforePath.isNullOrBlank() && !afterPath.isNullOrBlank()

    val capturedCount: Int
        get() = (if (!beforePath.isNullOrBlank()) 1 else 0) + (if (!afterPath.isNullOrBlank()) 1 else 0)
}
