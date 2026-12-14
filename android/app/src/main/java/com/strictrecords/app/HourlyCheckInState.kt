@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure state, formatting, validation, and draft-persistence logic for the
 * StrictRecords Hourly Activity Check-In experience.
 */
object HourlyCheckInState {

    object Colors {
        const val BG = "#030907"
        const val CARD = "#0B1913"
        const val CARD_SECONDARY = "#10221A"
        const val ACTION_BAR = "#07120D"
        const val NEON_GREEN = "#39F56A"
        const val DEEP_GREEN = "#087A38"
        const val WARNING_AMBER = "#FFB547"
        const val ERROR_RED = "#FF505A"
        const val TEXT_PRIMARY = "#F5FAF6"
        const val TEXT_SECONDARY = "#A1B5A8"
        const val BORDER = "#294638"
        const val DARK_ON_GREEN = "#031209"
        const val GREEN_TINT = "#0E2A1B"
        const val AMBER_TINT = "#2B2110"
        const val RED_TINT = "#2C1216"
        const val NEUTRAL_TINT = "#13221C"
    }

    data class CategoryOption(
        val backendId: String,
        val displayLabel: String
    )

    val CATEGORY_OPTIONS: List<CategoryOption> = listOf(
        CategoryOption(backendId = "COLLEGE", displayLabel = "College"),
        CategoryOption(backendId = "STUDY", displayLabel = "Study"),
        CategoryOption(backendId = "EDITING", displayLabel = "Editing"),
        CategoryOption(backendId = "VIDEO SHOOT", displayLabel = "Video shoot"),
        CategoryOption(backendId = "OTHER", displayLabel = "Other")
    )

    const val APPROACHING_THRESHOLD_SECONDS = 300L
    const val MAX_DESCRIPTION_LENGTH = 500
    const val MIN_DESCRIPTION_LENGTH = 5
    const val MAX_PHOTOS = 10
    const val MAX_FILE_BYTES = 25 * 1024 * 1024

    enum class CountdownTone {
        OPEN,
        APPROACHING,
        EXPIRED,
        NOT_OPEN,
        SUBMITTED_APPROVED,
        SUBMITTED_PENDING,
        SUBMITTED_REJECTED,
        HABIT_PROOF
    }

    data class CountdownPresentation(
        val headline: String,
        val subtitle: String,
        val tone: CountdownTone,
        val remainingSeconds: Long,
        val canSubmitByTime: Boolean
    )

    enum class EvidenceStatusKind(val label: String) {
        AWAITING_EVIDENCE("Awaiting evidence"),
        EVIDENCE_ATTACHED("Evidence attached"),
        UPLOADING("Uploading"),
        SUBMITTED("Submitted"),
        AWAITING_REVIEW("Awaiting review"),
        UNDER_REVIEW("Under review"),
        APPROVED("Approved"),
        REJECTED("Rejected"),
        SUBMISSION_FAILED("Submission failed")
    }

    enum class EvidenceStatusTone {
        GREEN,
        AMBER,
        RED,
        NEUTRAL
    }

    data class EvidenceStatusPresentation(
        val kind: EvidenceStatusKind,
        val badgeText: String,
        val detailText: String,
        val tone: EvidenceStatusTone,
        val canRetryReview: Boolean = false
    )

    data class SubmitValidationResult(
        val allowed: Boolean,
        val errorMessage: String = "",
        val errorCode: String = ""
    )

    data class DraftEntry(
        val category: String? = null,
        val description: String = ""
    )

    private val drafts = ConcurrentHashMap<String, DraftEntry>()

    fun saveDraft(activityId: String, category: String?, description: String) {
        if (activityId.isBlank()) return
        drafts[activityId] = DraftEntry(category = category, description = description)
    }

    fun getDraft(activityId: String): DraftEntry? {
        if (activityId.isBlank()) return null
        return drafts[activityId]
    }

    fun clearDraft(activityId: String) {
        if (activityId.isBlank()) return
        drafts.remove(activityId)
    }

    fun clearAllDrafts() {
        drafts.clear()
    }

    fun resolveInitialCategory(
        savedSubmittedCategory: String?,
        draftCategory: String?,
        plannedCategory: String
    ): String {
        val candidate = savedSubmittedCategory?.takeIf { it.isNotBlank() }
            ?: draftCategory?.takeIf { it.isNotBlank() }
            ?: plannedCategory.takeIf { it.isNotBlank() }
            ?: "STUDY"
        val upper = candidate.trim().uppercase(Locale.US)
        return if (CATEGORY_OPTIONS.any { it.backendId == upper }) upper else "OTHER"
    }

    fun displayLabelForCategory(backendId: String): String {
        val upper = backendId.trim().uppercase(Locale.US)
        return CATEGORY_OPTIONS.firstOrNull { it.backendId == upper }?.displayLabel
            ?: backendId.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
    }

    /**
     * Converts raw 24-hour slot ranges such as "12:00-13:00" or "00:00-01:00" into
     * readable 12-hour format such as "12:00 PM – 1:00 PM".
     */
    fun formatSlotDisplay(slotRaw: String): String {
        val clean = slotRaw.trim()
        if (clean.isBlank()) return "Current Hour"
        if (clean.contains("AM", ignoreCase = true) || clean.contains("PM", ignoreCase = true)) {
            return clean.replace("-", " – ").replace("  ", " ")
        }
        val parts = clean.split("-", "–", "—").map { it.trim() }.filter { it.isNotBlank() }
        if (parts.size != 2) return clean
        val start = format24hPartTo12h(parts[0]) ?: return clean
        val end = format24hPartTo12h(parts[1]) ?: return clean
        return "$start – $end"
    }

    private fun format24hPartTo12h(hhmm: String): String? {
        val segs = hhmm.split(":")
        if (segs.size < 2) return null
        val h = segs[0].trim().toIntOrNull() ?: return null
        val m = segs[1].trim().take(2).toIntOrNull() ?: return null
        if (h !in 0..24 || m !in 0..59) return null
        val normalizedH = h % 24
        val amPm = if (normalizedH >= 12) "PM" else "AM"
        val hour12 = when {
            normalizedH == 0 -> 12
            normalizedH > 12 -> normalizedH - 12
            else -> normalizedH
        }
        return String.format(Locale.US, "%d:%02d %s", hour12, m, amPm)
    }

    fun buildReminderMessage(
        isActivityProof: Boolean,
        activityTitle: String,
        windowEndLabel: String,
        isAlreadySubmitted: Boolean,
        isApproved: Boolean,
        isRejected: Boolean
    ): String {
        return when {
            isAlreadySubmitted && isApproved ->
                "Your hourly check-in has been approved. Check your verified evidence status below."
            isAlreadySubmitted && isRejected ->
                "Your hourly check-in submission was rejected. Review the details below."
            isAlreadySubmitted ->
                "Your hourly check-in has been submitted and is awaiting review. Check the live status below."
            isActivityProof ->
                "Your $activityTitle check-in is due. Complete your details and attach photo evidence before $windowEndLabel."
            else ->
                "Your hourly check-in is due. Complete your activity details and attach photo evidence before $windowEndLabel."
        }
    }

    fun resolveCountdown(
        nowMs: Long,
        windowStartMs: Long,
        windowEndMs: Long,
        windowStartLabel: String,
        windowEndLabel: String,
        isActivityProof: Boolean,
        isAlreadySubmitted: Boolean,
        isApproved: Boolean,
        isRejected: Boolean,
        awardedPts: Int
    ): CountdownPresentation {
        if (isAlreadySubmitted) {
            return when {
                isApproved -> CountdownPresentation(
                    headline = "APPROVED (+$awardedPts PTS)",
                    subtitle = "Verified proof recorded · Window closes at $windowEndLabel",
                    tone = CountdownTone.SUBMITTED_APPROVED,
                    remainingSeconds = 0L,
                    canSubmitByTime = false
                )
                isRejected -> CountdownPresentation(
                    headline = "REJECTED (0 PTS)",
                    subtitle = "Submission locked · Window closes at $windowEndLabel",
                    tone = CountdownTone.SUBMITTED_REJECTED,
                    remainingSeconds = 0L,
                    canSubmitByTime = false
                )
                else -> CountdownPresentation(
                    headline = "AWAITING REVIEW",
                    subtitle = "Submission locked · Window closes at $windowEndLabel",
                    tone = CountdownTone.SUBMITTED_PENDING,
                    remainingSeconds = 0L,
                    canSubmitByTime = false
                )
            }
        }
        if (isActivityProof) {
            return CountdownPresentation(
                headline = "PROOF WINDOW OPEN",
                subtitle = "Attach required photo evidence and submit for review",
                tone = CountdownTone.HABIT_PROOF,
                remainingSeconds = 0L,
                canSubmitByTime = true
            )
        }
        if (windowStartMs != Long.MIN_VALUE && nowMs < windowStartMs) {
            val untilSec = ((windowStartMs - nowMs) / 1000L).coerceAtLeast(0L)
            val mm = String.format(Locale.US, "%02d", untilSec / 60L)
            val ss = String.format(Locale.US, "%02d", untilSec % 60L)
            return CountdownPresentation(
                headline = "OPENS IN $mm:$ss",
                subtitle = "Submission window opens at $windowStartLabel",
                tone = CountdownTone.NOT_OPEN,
                remainingSeconds = untilSec,
                canSubmitByTime = false
            )
        }
        if (windowEndMs != Long.MIN_VALUE && nowMs < windowEndMs) {
            val remSec = ((windowEndMs - nowMs) / 1000L).coerceAtLeast(0L)
            val mm = String.format(Locale.US, "%02d", remSec / 60L)
            val ss = String.format(Locale.US, "%02d", remSec % 60L)
            val approaching = remSec <= APPROACHING_THRESHOLD_SECONDS
            return CountdownPresentation(
                headline = "$mm:$ss LEFT",
                subtitle = if (approaching) {
                    "Deadline approaching · Submit before $windowEndLabel"
                } else {
                    "Submission window open until $windowEndLabel"
                },
                tone = if (approaching) CountdownTone.APPROACHING else CountdownTone.OPEN,
                remainingSeconds = remSec,
                canSubmitByTime = true
            )
        }
        return CountdownPresentation(
            headline = "WINDOW EXPIRED",
            subtitle = "Submission window closed at $windowEndLabel",
            tone = CountdownTone.EXPIRED,
            remainingSeconds = 0L,
            canSubmitByTime = false
        )
    }

    fun resolveEvidenceStatus(
        isUploading: Boolean,
        lastUploadError: String?,
        isAlreadySubmitted: Boolean,
        evalStatus: String?,
        reviewDecision: String?,
        reviewStatus: String?,
        activityStatus: String?,
        hasPendingSync: Boolean,
        attachmentCount: Int,
        awardedPts: Int,
        reasonNote: String?,
        duplicateWarning: String?,
        aiAvailable: Boolean
    ): EvidenceStatusPresentation {
        if (isUploading) {
            return EvidenceStatusPresentation(
                kind = EvidenceStatusKind.UPLOADING,
                badgeText = EvidenceStatusKind.UPLOADING.label,
                detailText = "Securing your photo evidence and submitting check-in for review…",
                tone = EvidenceStatusTone.AMBER
            )
        }
        val err = lastUploadError?.trim().orEmpty()
        if (err.isNotBlank() && !isAlreadySubmitted) {
            return EvidenceStatusPresentation(
                kind = EvidenceStatusKind.SUBMISSION_FAILED,
                badgeText = EvidenceStatusKind.SUBMISSION_FAILED.label,
                detailText = "$err Your photo evidence is preserved so you can retry.",
                tone = EvidenceStatusTone.RED
            )
        }

        val normEval = evalStatus?.trim()?.uppercase(Locale.US).orEmpty()
        val normDecision = reviewDecision?.trim()?.uppercase(Locale.US).orEmpty()
        val normReview = reviewStatus?.trim()?.uppercase(Locale.US).orEmpty()
        val normAct = activityStatus?.trim()?.uppercase(Locale.US).orEmpty()

        val approved = normDecision == "APPROVED" ||
            normReview in setOf("APPROVED", "VERIFIED") ||
            normEval in setOf("APPROVED", "VERIFIED") ||
            normAct == "VERIFIED"
        if (approved) {
            return EvidenceStatusPresentation(
                kind = EvidenceStatusKind.APPROVED,
                badgeText = EvidenceStatusKind.APPROVED.label,
                detailText = "Verified and approved (+$awardedPts pts awarded).",
                tone = EvidenceStatusTone.GREEN
            )
        }

        val rejected = normDecision == "REJECTED" ||
            normReview == "REJECTED" ||
            normEval == "REJECTED" ||
            normAct in setOf("REJECTED", "REJECTED_LATE")
        if (rejected) {
            val detail = reasonNote?.takeIf { it.isNotBlank() }
                ?: "Evidence did not pass verification (0 pts awarded)."
            return EvidenceStatusPresentation(
                kind = EvidenceStatusKind.REJECTED,
                badgeText = EvidenceStatusKind.REJECTED.label,
                detailText = detail,
                tone = EvidenceStatusTone.RED
            )
        }

        if (normEval == ProofSubmissionRules.States.RETRYABLE_FAILURE || normReview == "RETRYABLE_FAILURE") {
            return EvidenceStatusPresentation(
                kind = EvidenceStatusKind.SUBMISSION_FAILED,
                badgeText = EvidenceStatusKind.SUBMISSION_FAILED.label,
                detailText = "AI review could not complete. Your evidence is retained and ready to retry (0 pts until approved).",
                tone = EvidenceStatusTone.RED,
                canRetryReview = true
            )
        }

        if (normEval in setOf(ProofSubmissionRules.States.EVALUATING, "VALIDATING") || normAct == "VALIDATING") {
            return EvidenceStatusPresentation(
                kind = EvidenceStatusKind.UNDER_REVIEW,
                badgeText = EvidenceStatusKind.UNDER_REVIEW.label,
                detailText = "Review is currently checking your photo and activity details (0 pts until approved).",
                tone = EvidenceStatusTone.AMBER
            )
        }

        if (isAlreadySubmitted || normEval == ProofSubmissionRules.States.SUBMITTED_PENDING_EVALUATION || normAct == "SUBMITTED" || hasPendingSync) {
            return if (!aiAvailable || hasPendingSync) {
                EvidenceStatusPresentation(
                    kind = EvidenceStatusKind.AWAITING_REVIEW,
                    badgeText = EvidenceStatusKind.AWAITING_REVIEW.label,
                    detailText = "Submission recorded and queued for review. Points are awarded only after approval.",
                    tone = EvidenceStatusTone.AMBER
                )
            } else {
                EvidenceStatusPresentation(
                    kind = EvidenceStatusKind.SUBMITTED,
                    badgeText = EvidenceStatusKind.SUBMITTED.label,
                    detailText = "Submission received. Waiting for verification result (0 pts until approved).",
                    tone = EvidenceStatusTone.GREEN
                )
            }
        }

        if (attachmentCount > 0) {
            val warn = duplicateWarning?.trim().orEmpty()
            return if (warn.isNotBlank()) {
                EvidenceStatusPresentation(
                    kind = EvidenceStatusKind.EVIDENCE_ATTACHED,
                    badgeText = EvidenceStatusKind.EVIDENCE_ATTACHED.label,
                    detailText = warn,
                    tone = EvidenceStatusTone.AMBER
                )
            } else {
                val noun = if (attachmentCount == 1) "photo" else "photos"
                EvidenceStatusPresentation(
                    kind = EvidenceStatusKind.EVIDENCE_ATTACHED,
                    badgeText = EvidenceStatusKind.EVIDENCE_ATTACHED.label,
                    detailText = "$attachmentCount $noun attached and ready to submit for review.",
                    tone = EvidenceStatusTone.GREEN
                )
            }
        }

        return EvidenceStatusPresentation(
            kind = EvidenceStatusKind.AWAITING_EVIDENCE,
            badgeText = EvidenceStatusKind.AWAITING_EVIDENCE.label,
            detailText = "Attach at least one photo of your work before submitting.",
            tone = EvidenceStatusTone.NEUTRAL
        )
    }

    fun validateBeforeSubmit(
        isSubmissionInProgress: Boolean,
        isAlreadySubmitted: Boolean,
        isActivityProof: Boolean,
        activityType: String,
        nowMs: Long,
        windowStartMs: Long,
        windowEndMs: Long,
        windowStartLabel: String,
        windowEndLabel: String,
        chosenCategory: String,
        rawDescription: String,
        isDescriptionOptional: Boolean,
        attachmentSizes: List<Int>
    ): SubmitValidationResult {
        if (isSubmissionInProgress) {
            return SubmitValidationResult(false, "Submission is already in progress.", "IN_PROGRESS")
        }
        if (isAlreadySubmitted) {
            return SubmitValidationResult(
                false,
                "Proof has already been submitted for this slot. Submissions are locked.",
                "ALREADY_SUBMITTED"
            )
        }
        if (!isActivityProof) {
            if (windowStartMs != Long.MIN_VALUE && nowMs < windowStartMs) {
                return SubmitValidationResult(
                    false,
                    "Submission window has not opened yet (opens at $windowStartLabel).",
                    "WINDOW_NOT_OPEN"
                )
            }
            if (windowEndMs != Long.MIN_VALUE && nowMs >= windowEndMs) {
                return SubmitValidationResult(
                    false,
                    "Hourly submission window has closed ($windowEndLabel). Late submissions cannot be accepted.",
                    "WINDOW_EXPIRED"
                )
            }
            if (chosenCategory.isBlank() || !ProofSubmissionRules.isValidCategory("HOURLY", chosenCategory)) {
                return SubmitValidationResult(
                    false,
                    "Select an activity category before submitting.",
                    "MISSING_CATEGORY"
                )
            }
            val descCheck = TaufaAiValidator.validateDescription(rawDescription)
            if (!descCheck.first) {
                return SubmitValidationResult(false, descCheck.second, "INVALID_DESCRIPTION")
            }
        } else if (!isDescriptionOptional && rawDescription.trim().isBlank()) {
            return SubmitValidationResult(
                false,
                "Description is required for $activityType.",
                "INVALID_DESCRIPTION"
            )
        }

        if (attachmentSizes.isEmpty()) {
            val msg = when {
                activityType.equals("BATH", ignoreCase = true) ->
                    "A valid photo proof is mandatory for Bath. Text descriptions alone are not accepted."
                activityType.equals("GYM", ignoreCase = true) ->
                    "A valid photo proof is mandatory for Gym. Text descriptions alone are not accepted."
                activityType.equals("TRAVEL", ignoreCase = true) ->
                    "A valid photo proof is mandatory for Travel. Text descriptions alone are not accepted."
                else ->
                    "Photo evidence is required. Capture a photo or choose an image before submitting."
            }
            return SubmitValidationResult(false, msg, "MISSING_PHOTO")
        }
        if (attachmentSizes.size > MAX_PHOTOS) {
            return SubmitValidationResult(
                false,
                "Cannot attach more than $MAX_PHOTOS photos per submission.",
                "TOO_MANY_PHOTOS"
            )
        }
        if (attachmentSizes.any { it <= 0 }) {
            return SubmitValidationResult(
                false,
                "Attached image is empty or unreadable. Replace it and try again.",
                "EMPTY_FILE"
            )
        }
        if (attachmentSizes.any { it > MAX_FILE_BYTES }) {
            return SubmitValidationResult(
                false,
                "One or more evidence files exceed the 25 MB limit.",
                "FILE_TOO_LARGE"
            )
        }
        return SubmitValidationResult(true)
    }
}
