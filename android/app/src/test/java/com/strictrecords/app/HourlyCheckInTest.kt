package com.strictrecords.app

import android.app.Activity
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Local JVM & Robolectric test suite covering all 17 Hourly Activity Check-In scenarios:
 * 1. Window open
 * 2. Countdown accuracy
 * 3. Deadline expiry
 * 4. Speak reminder
 * 5. Mute reminder
 * 6. Activity selection
 * 7. Description entry & draft preservation
 * 8. Camera capture & replace
 * 9. Gallery selection & remove
 * 10. Missing photo validation
 * 11. AI provider unavailable
 * 12. Manual review / backend queue fallback
 * 13. Upload failure & evidence preservation for retry
 * 14. Duplicate submission prevention
 * 15. Successful submission & approval transition
 * 16. Backend rejection
 * 17. App background/resume accuracy
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HourlyCheckInTest {

    private lateinit var activity: Activity

    @Before
    fun setUp() {
        HourlyCheckInState.clearAllDrafts()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        StrictBotPopupSpeech.setVoiceEnabled(activity, true)
    }

    private fun buildDefaultHolder(
        actId: String = "ACT-20261203-1300-HOURLY",
        isAlreadySubmitted: Boolean = false,
        isApproved: Boolean = false,
        isRejected: Boolean = false,
        initialCategory: String = "STUDY",
        initialDescription: String = "",
        onCategory: (String) -> Unit = {},
        onDescription: (String) -> Unit = {},
        onCamera: () -> Unit = {},
        onGallery: () -> Unit = {},
        onReplace: (Int) -> Unit = {},
        onRemove: (Int) -> Unit = {},
        onRetryUpload: () -> Unit = {},
        onRetryAi: () -> Unit = {},
        onSubmit: () -> Unit = {}
    ): HourlyCheckInUi.ViewHolder {
        return HourlyCheckInUi.build(
            context = activity,
            config = HourlyCheckInUi.Config(
                actId = actId,
                schedVer = 2,
                activityTitle = "Hourly Discipline Check (12:00-13:00)",
                activityType = "HOURLY",
                isActivityProof = false,
                isGym = false,
                isTravel = false,
                isBath = false,
                slotDisplay = HourlyCheckInState.formatSlotDisplay("12:00-13:00"),
                windowStartLabel = "12:50 PM",
                windowEndLabel = "1:10 PM",
                isAlreadySubmitted = isAlreadySubmitted,
                isApproved = isApproved,
                isRejected = isRejected,
                initialCategory = initialCategory,
                initialDescription = initialDescription,
                reminderEventKey = "task:$actId:2",
                onClose = {},
                onCategorySelected = onCategory,
                onDescriptionChanged = onDescription,
                onChooseOrCapturePhoto = {},
                onQuickCamera = onCamera,
                onQuickGallery = onGallery,
                onReplacePhoto = onReplace,
                onRemovePhoto = onRemove,
                onRetryUpload = onRetryUpload,
                onRetryAiReview = onRetryAi,
                onSubmit = onSubmit
            )
        )
    }

    // 1. Window open
    @Test
    fun scenario01_windowOpenDisplaysSlotWindowAndEnablesSubmit() {
        assertEquals("12:00 PM – 1:00 PM", HourlyCheckInState.formatSlotDisplay("12:00-13:00"))
        assertEquals("12:00 AM – 1:00 AM", HourlyCheckInState.formatSlotDisplay("00:00-01:00"))

        val holder = buildDefaultHolder()
        val startMs = 1_700_000_000_000L
        val endMs = startMs + 20 * 60_000L
        val nowMs = startMs + 5 * 60_000L // 15:00 left

        val countdown = HourlyCheckInState.resolveCountdown(
            nowMs = nowMs,
            windowStartMs = startMs,
            windowEndMs = endMs,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            isActivityProof = false,
            isAlreadySubmitted = false,
            isApproved = false,
            isRejected = false,
            awardedPts = 0
        )
        HourlyCheckInUi.renderCountdown(activity, holder, countdown, isSubmitting = false, isAlreadySubmitted = false)

        assertEquals("15:00 LEFT", holder.countdownHeadline.text.toString())
        assertEquals(HourlyCheckInState.CountdownTone.OPEN, countdown.tone)
        assertTrue(holder.btnSubmit.isEnabled)
        assertEquals("Submit for review", holder.btnSubmit.text.toString())
    }

    // 2. Countdown accuracy (normal green vs approaching amber <= 5 min)
    @Test
    fun scenario02_countdownTransitionsToApproachingAmberUnderFiveMinutes() {
        val startMs = 1_700_000_000_000L
        val endMs = startMs + 20 * 60_000L

        val sixMinLeft = HourlyCheckInState.resolveCountdown(
            nowMs = endMs - 361_000L,
            windowStartMs = startMs,
            windowEndMs = endMs,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            isActivityProof = false,
            isAlreadySubmitted = false,
            isApproved = false,
            isRejected = false,
            awardedPts = 0
        )
        assertEquals("06:01 LEFT", sixMinLeft.headline)
        assertEquals(HourlyCheckInState.CountdownTone.OPEN, sixMinLeft.tone)

        val fourMinLeft = HourlyCheckInState.resolveCountdown(
            nowMs = endMs - 245_000L,
            windowStartMs = startMs,
            windowEndMs = endMs,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            isActivityProof = false,
            isAlreadySubmitted = false,
            isApproved = false,
            isRejected = false,
            awardedPts = 0
        )
        assertEquals("04:05 LEFT", fourMinLeft.headline)
        assertEquals(HourlyCheckInState.CountdownTone.APPROACHING, fourMinLeft.tone)
        assertTrue(fourMinLeft.canSubmitByTime)
    }

    // 3. Deadline expiry
    @Test
    fun scenario03_deadlineExpiryLocksSubmitAndBlocksValidation() {
        val holder = buildDefaultHolder()
        val startMs = 1_700_000_000_000L
        val endMs = startMs + 20 * 60_000L
        val expiredNow = endMs + 1_000L

        val countdown = HourlyCheckInState.resolveCountdown(
            nowMs = expiredNow,
            windowStartMs = startMs,
            windowEndMs = endMs,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            isActivityProof = false,
            isAlreadySubmitted = false,
            isApproved = false,
            isRejected = false,
            awardedPts = 0
        )
        HourlyCheckInUi.renderCountdown(activity, holder, countdown, isSubmitting = false, isAlreadySubmitted = false)

        assertEquals("WINDOW EXPIRED", holder.countdownHeadline.text.toString())
        assertEquals(HourlyCheckInState.CountdownTone.EXPIRED, countdown.tone)
        assertFalse(holder.btnSubmit.isEnabled)

        val check = HourlyCheckInState.validateBeforeSubmit(
            isSubmissionInProgress = false,
            isAlreadySubmitted = false,
            isActivityProof = false,
            activityType = "HOURLY",
            nowMs = expiredNow,
            windowStartMs = startMs,
            windowEndMs = endMs,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            chosenCategory = "STUDY",
            rawDescription = "Reviewed calculus chapters and completed practice set.",
            isDescriptionOptional = false,
            attachmentSizes = listOf(4096)
        )
        assertFalse(check.allowed)
        assertEquals("WINDOW_EXPIRED", check.errorCode)
    }

    // 4. Speak reminder
    @Test
    fun scenario04_speakReminderEnablesVoiceAndRendersRequiredCopy() {
        StrictBotPopupSpeech.setVoiceEnabled(activity, false)
        val holder = buildDefaultHolder()
        assertTrue(
            holder.reminderMessageView.text.toString().contains(
                "Your hourly check-in is due. Complete your activity details and attach photo evidence before 1:10 PM."
            )
        )
        assertEquals("Unmute", holder.muteButton.text.toString())

        holder.speakButton.performClick()
        assertTrue(StrictBotPopupSpeech.isVoiceEnabled(activity))
        assertEquals("Mute", holder.muteButton.text.toString())
        holder.speechController.release()
    }

    // 5. Mute reminder
    @Test
    fun scenario05_muteReminderPersistsMutedStateAndSuppressesAutoAnnounce() {
        StrictBotPopupSpeech.setVoiceEnabled(activity, true)
        val holder = buildDefaultHolder()
        assertEquals("Mute", holder.muteButton.text.toString())

        holder.muteButton.performClick()
        assertFalse(StrictBotPopupSpeech.isVoiceEnabled(activity))
        assertEquals("Unmute", holder.muteButton.text.toString())
        assertEquals("Voice muted", holder.voiceStatusView.text.toString())

        // Auto-announce while muted must keep voice muted and not re-enable
        holder.speechController.announceIfEnabled()
        assertFalse(StrictBotPopupSpeech.isVoiceEnabled(activity))
        assertEquals("Voice muted", holder.voiceStatusView.text.toString())
        holder.speechController.release()
    }

    // 6. Activity selection
    @Test
    fun scenario06_activityCategorySelectionPreservesBackendIdentifiers() {
        var selectedBackendId = ""
        val holder = buildDefaultHolder(onCategory = { selectedBackendId = it })

        // Verify all 5 categories exist and are accepted by backend rules
        val expected = listOf("COLLEGE", "STUDY", "EDITING", "VIDEO SHOOT", "OTHER")
        expected.forEach { backendId ->
            assertNotNull("Missing chip for $backendId", holder.categoryChips[backendId])
            assertTrue("Backend rejected $backendId", ProofSubmissionRules.isValidCategory("HOURLY", backendId))
        }

        holder.categoryChips["VIDEO SHOOT"]!!.performClick()
        assertEquals("VIDEO SHOOT", selectedBackendId)
        assertTrue(holder.categoryChips["VIDEO SHOOT"]!!.isSelected)
        assertFalse(holder.categoryChips["STUDY"]!!.isSelected)

        holder.categoryChips["OTHER"]!!.performClick()
        assertEquals("OTHER", selectedBackendId)
        assertTrue(holder.categoryChips["OTHER"]!!.isSelected)
    }

    // 7. Description entry & draft preservation
    @Test
    fun scenario07_descriptionEntryUpdatesCounterValidatesAndPersistsDraft() {
        val actId = "ACT-DRAFT-1300"
        var latestDesc = ""
        val holder = buildDefaultHolder(
            actId = actId,
            onDescription = {
                latestDesc = it
                HourlyCheckInState.saveDraft(actId, "EDITING", it)
            }
        )

        holder.descInput.setText("done")
        assertEquals("4 / 500", holder.charCounter.text.toString())
        assertEquals(View.VISIBLE, holder.descHintError.visibility)

        val validText = "Edited 12 minutes of interview timeline and exported draft audio."
        holder.descInput.setText(validText)
        assertEquals("${validText.length} / 500", holder.charCounter.text.toString())
        assertEquals(View.GONE, holder.descHintError.visibility)
        assertEquals(validText, latestDesc)

        // Verify draft survives dialog reopen
        val restored = HourlyCheckInState.getDraft(actId)
        assertNotNull(restored)
        assertEquals("EDITING", restored?.category)
        assertEquals(validText, restored?.description)

        HourlyCheckInState.clearDraft(actId)
        assertNull(HourlyCheckInState.getDraft(actId))
    }

    // 8. Camera capture & replace preview
    @Test
    fun scenario08_cameraCaptureAttachesPreviewAndSupportsReplace() {
        var cameraClicked = false
        var replacedIndex = -1
        val holder = buildDefaultHolder(
            onCamera = { cameraClicked = true },
            onReplace = { replacedIndex = it }
        )

        // Tap quick camera button (first child in quickMediaRow)
        holder.quickMediaRow.getChildAt(0).performClick()
        assertTrue(cameraClicked)

        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        HourlyCheckInUi.renderPhotoAttachments(
            context = activity,
            holder = holder,
            attachments = listOf(MainActivity.AttachedProof(fakeJpeg, "camera_shot.jpg")),
            isLocked = false,
            onReplace = { replacedIndex = it },
            onRemove = {}
        )
        assertEquals(View.VISIBLE, holder.previewsScroll.visibility)
        assertEquals("1 ATTACHED", holder.photoBadge.text.toString())
        assertTrue(holder.photoStatusLabel.text.toString().contains("camera_shot.jpg"))

        // Trigger Replace button inside preview card
        val previewCard = holder.previewsContainer.getChildAt(0) as android.widget.LinearLayout
        val actionRow = previewCard.getChildAt(2) as android.widget.LinearLayout
        actionRow.getChildAt(0).performClick()
        assertEquals(0, replacedIndex)
    }

    // 9. Gallery selection & remove
    @Test
    fun scenario09_gallerySelectionRendersMultiplePreviewsAndSupportsRemove() {
        var galleryClicked = false
        var removedIndex = -1
        val holder = buildDefaultHolder(onGallery = { galleryClicked = true })

        holder.quickMediaRow.getChildAt(1).performClick()
        assertTrue(galleryClicked)

        val img1 = MainActivity.AttachedProof(ByteArray(2048) { 1 }, "notes_page1.jpg")
        val img2 = MainActivity.AttachedProof(ByteArray(3072) { 2 }, "notes_page2.jpg")
        HourlyCheckInUi.renderPhotoAttachments(
            context = activity,
            holder = holder,
            attachments = listOf(img1, img2),
            isLocked = false,
            onReplace = {},
            onRemove = { removedIndex = it }
        )
        assertEquals("2/10 ATTACHED", holder.photoBadge.text.toString())
        assertEquals(2, holder.previewsContainer.childCount)

        val secondCard = holder.previewsContainer.getChildAt(1) as android.widget.LinearLayout
        val actionRow = secondCard.getChildAt(2) as android.widget.LinearLayout
        actionRow.getChildAt(1).performClick()
        assertEquals(1, removedIndex)
    }

    // 10. Missing photo validation
    @Test
    fun scenario10_missingPhotoBlocksSubmissionWithClearMessage() {
        val startMs = 1_700_000_000_000L
        val endMs = startMs + 20 * 60_000L
        val result = HourlyCheckInState.validateBeforeSubmit(
            isSubmissionInProgress = false,
            isAlreadySubmitted = false,
            isActivityProof = false,
            activityType = "HOURLY",
            nowMs = startMs + 60_000L,
            windowStartMs = startMs,
            windowEndMs = endMs,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            chosenCategory = "STUDY",
            rawDescription = "Finished algorithms lab assignment and tested edge cases.",
            isDescriptionOptional = false,
            attachmentSizes = emptyList()
        )
        assertFalse(result.allowed)
        assertEquals("MISSING_PHOTO", result.errorCode)
        assertTrue(result.errorMessage.contains("Photo evidence is required"))
    }

    // 11. AI provider unavailable
    @Test
    fun scenario11_aiUnavailableShowsContextualQueueMessageNotLegacyText() {
        val unavailableHealth = AiServiceHealthManager.HealthRecord(
            activeProvider = "UNAVAILABLE",
            taufaStatus = "UNAVAILABLE",
            openaiStatus = "UNAVAILABLE",
            isChecking = false
        )
        val presentation = ProofAiReadiness.resolve(
            health = unavailableHealth,
            evaluating = false,
            previousFailure = false,
            hasBackendQueue = true
        )
        assertEquals(
            "AI review currently unavailable. Your submission will be queued for review.",
            presentation.text
        )
        assertEquals(ProofAiReadiness.Tone.WARNING, presentation.tone)
        assertFalse(presentation.text.contains("No verified AI provider available"))

        val availableHealth = unavailableHealth.copy(
            activeProvider = "TAUFA_AI",
            taufaStatus = "CONNECTED"
        )
        val readyPresentation = ProofAiReadiness.resolve(availableHealth)
        assertEquals(
            "AI review available — your evidence will be checked for consistency.",
            readyPresentation.text
        )
        assertEquals(ProofAiReadiness.Tone.READY, readyPresentation.tone)
    }

    // 12. Manual review / backend queue fallback
    @Test
    fun scenario12_manualQueueFallbackAndNoQueueHonesty() {
        val unavailableHealth = AiServiceHealthManager.HealthRecord(
            activeProvider = "UNAVAILABLE",
            taufaStatus = "UNAVAILABLE",
            openaiStatus = "UNAVAILABLE",
            isChecking = false
        )
        val noQueue = ProofAiReadiness.resolve(unavailableHealth, hasBackendQueue = false)
        assertEquals(ProofAiReadiness.Tone.ERROR, noQueue.tone)
        assertTrue(noQueue.text.contains("no review queue is active", ignoreCase = true))

        val queuedStatus = HourlyCheckInState.resolveEvidenceStatus(
            isUploading = false,
            lastUploadError = null,
            isAlreadySubmitted = true,
            evalStatus = ProofSubmissionRules.States.SUBMITTED_PENDING_EVALUATION,
            reviewDecision = null,
            reviewStatus = null,
            activityStatus = "SUBMITTED",
            hasPendingSync = true,
            attachmentCount = 0,
            awardedPts = 0,
            reasonNote = null,
            duplicateWarning = null,
            aiAvailable = false
        )
        assertEquals(HourlyCheckInState.EvidenceStatusKind.AWAITING_REVIEW, queuedStatus.kind)
        assertEquals(HourlyCheckInState.EvidenceStatusTone.AMBER, queuedStatus.tone)
        assertTrue(queuedStatus.detailText.contains("Points are awarded only after approval"))
    }

    // 13. Upload failure preserves evidence for retry
    @Test
    fun scenario13_uploadFailurePreservesEvidenceAndShowsRetryState() {
        val status = HourlyCheckInState.resolveEvidenceStatus(
            isUploading = false,
            lastUploadError = "Network timeout while uploading evidence.",
            isAlreadySubmitted = false,
            evalStatus = null,
            reviewDecision = null,
            reviewStatus = null,
            activityStatus = "OPEN",
            hasPendingSync = false,
            attachmentCount = 1,
            awardedPts = 0,
            reasonNote = null,
            duplicateWarning = null,
            aiAvailable = true
        )
        assertEquals(HourlyCheckInState.EvidenceStatusKind.SUBMISSION_FAILED, status.kind)
        assertEquals(HourlyCheckInState.EvidenceStatusTone.RED, status.tone)
        assertTrue(status.detailText.contains("preserved", ignoreCase = true))

        // Retryable AI evaluation failure exposes Retry AI review action
        val aiFailure = HourlyCheckInState.resolveEvidenceStatus(
            isUploading = false,
            lastUploadError = null,
            isAlreadySubmitted = true,
            evalStatus = ProofSubmissionRules.States.RETRYABLE_FAILURE,
            reviewDecision = null,
            reviewStatus = "RETRYABLE_FAILURE",
            activityStatus = "SUBMITTED",
            hasPendingSync = false,
            attachmentCount = 0,
            awardedPts = 0,
            reasonNote = null,
            duplicateWarning = null,
            aiAvailable = false
        )
        assertEquals(HourlyCheckInState.EvidenceStatusKind.SUBMISSION_FAILED, aiFailure.kind)
        assertTrue(aiFailure.canRetryReview)
    }

    // 14. Duplicate submission prevention
    @Test
    fun scenario14_duplicateAndInFlightSubmissionsAreBlocked() {
        val startMs = 1_700_000_000_000L
        val endMs = startMs + 20 * 60_000L

        val inFlight = HourlyCheckInState.validateBeforeSubmit(
            isSubmissionInProgress = true,
            isAlreadySubmitted = false,
            isActivityProof = false,
            activityType = "HOURLY",
            nowMs = startMs + 60_000L,
            windowStartMs = startMs,
            windowEndMs = endMs,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            chosenCategory = "STUDY",
            rawDescription = "Completed chapter 4 notes and diagrams.",
            isDescriptionOptional = false,
            attachmentSizes = listOf(4096)
        )
        assertFalse(inFlight.allowed)
        assertEquals("IN_PROGRESS", inFlight.errorCode)

        val duplicate = HourlyCheckInState.validateBeforeSubmit(
            isSubmissionInProgress = false,
            isAlreadySubmitted = true,
            isActivityProof = false,
            activityType = "HOURLY",
            nowMs = startMs + 60_000L,
            windowStartMs = startMs,
            windowEndMs = endMs,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            chosenCategory = "STUDY",
            rawDescription = "Completed chapter 4 notes and diagrams.",
            isDescriptionOptional = false,
            attachmentSizes = listOf(4096)
        )
        assertFalse(duplicate.allowed)
        assertEquals("ALREADY_SUBMITTED", duplicate.errorCode)
    }

    // 15. Successful submission & approval transition (no points until verified/approved)
    @Test
    fun scenario15_successfulSubmissionLifecycleAwardsPointsOnlyAfterApproval() {
        val uploading = HourlyCheckInState.resolveEvidenceStatus(
            isUploading = true,
            lastUploadError = null,
            isAlreadySubmitted = false,
            evalStatus = null,
            reviewDecision = null,
            reviewStatus = null,
            activityStatus = "OPEN",
            hasPendingSync = false,
            attachmentCount = 1,
            awardedPts = 0,
            reasonNote = null,
            duplicateWarning = null,
            aiAvailable = true
        )
        assertEquals(HourlyCheckInState.EvidenceStatusKind.UPLOADING, uploading.kind)

        val underReview = HourlyCheckInState.resolveEvidenceStatus(
            isUploading = false,
            lastUploadError = null,
            isAlreadySubmitted = true,
            evalStatus = ProofSubmissionRules.States.EVALUATING,
            reviewDecision = null,
            reviewStatus = null,
            activityStatus = "VALIDATING",
            hasPendingSync = false,
            attachmentCount = 0,
            awardedPts = 0,
            reasonNote = null,
            duplicateWarning = null,
            aiAvailable = true
        )
        assertEquals(HourlyCheckInState.EvidenceStatusKind.UNDER_REVIEW, underReview.kind)
        assertTrue(underReview.detailText.contains("0 pts until approved"))

        val approved = HourlyCheckInState.resolveEvidenceStatus(
            isUploading = false,
            lastUploadError = null,
            isAlreadySubmitted = true,
            evalStatus = ProofSubmissionRules.States.APPROVED,
            reviewDecision = "APPROVED",
            reviewStatus = "APPROVED",
            activityStatus = "VERIFIED",
            hasPendingSync = false,
            attachmentCount = 0,
            awardedPts = 8,
            reasonNote = null,
            duplicateWarning = null,
            aiAvailable = true
        )
        assertEquals(HourlyCheckInState.EvidenceStatusKind.APPROVED, approved.kind)
        assertEquals(HourlyCheckInState.EvidenceStatusTone.GREEN, approved.tone)
        assertTrue(approved.detailText.contains("+8 pts"))
    }

    // 16. Backend rejection
    @Test
    fun scenario16_backendRejectionShowsRejectedStatusZeroPointsAndLocksSubmit() {
        val holder = buildDefaultHolder(isAlreadySubmitted = true, isRejected = true)
        val rejectedStatus = HourlyCheckInState.resolveEvidenceStatus(
            isUploading = false,
            lastUploadError = null,
            isAlreadySubmitted = true,
            evalStatus = ProofSubmissionRules.States.REJECTED,
            reviewDecision = "REJECTED",
            reviewStatus = "REJECTED",
            activityStatus = "REJECTED",
            hasPendingSync = false,
            attachmentCount = 0,
            awardedPts = 0,
            reasonNote = "Photo did not match stated Study activity.",
            duplicateWarning = null,
            aiAvailable = true
        )
        HourlyCheckInUi.renderEvidenceStatus(activity, holder, rejectedStatus)
        assertEquals("Rejected", holder.evidenceStatusBadge.text.toString())
        assertEquals("Photo did not match stated Study activity.", holder.evidenceStatusDetail.text.toString())

        val countdown = HourlyCheckInState.resolveCountdown(
            nowMs = 1_700_000_100_000L,
            windowStartMs = 1_700_000_000_000L,
            windowEndMs = 1_700_001_200_000L,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            isActivityProof = false,
            isAlreadySubmitted = true,
            isApproved = false,
            isRejected = true,
            awardedPts = 0
        )
        HourlyCheckInUi.renderCountdown(activity, holder, countdown, isSubmitting = false, isAlreadySubmitted = true)
        assertFalse(holder.btnSubmit.isEnabled)
        assertEquals("REJECTED (0 PTS)", holder.countdownHeadline.text.toString())
    }

    // 17. App background/resume accuracy
    @Test
    fun scenario17_backgroundResumeRecalculatesAuthoritativeCountdownAndRetainsDraft() {
        val actId = "ACT-RESUME-1300"
        val startMs = 1_700_000_000_000L
        val endMs = startMs + 20 * 60_000L

        HourlyCheckInState.saveDraft(actId, "COLLEGE", "Attended algorithms lecture and wrote lab notes.")
        val beforeBg = HourlyCheckInState.resolveCountdown(
            nowMs = startMs + 2 * 60_000L, // 18:00 left
            windowStartMs = startMs,
            windowEndMs = endMs,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            isActivityProof = false,
            isAlreadySubmitted = false,
            isApproved = false,
            isRejected = false,
            awardedPts = 0
        )
        assertEquals("18:00 LEFT", beforeBg.headline)

        // Simulate app backgrounded for 14 minutes -> only 4:00 left upon resume (must NOT reset to 20:00)
        val afterResume = HourlyCheckInState.resolveCountdown(
            nowMs = startMs + 16 * 60_000L,
            windowStartMs = startMs,
            windowEndMs = endMs,
            windowStartLabel = "12:50 PM",
            windowEndLabel = "1:10 PM",
            isActivityProof = false,
            isAlreadySubmitted = false,
            isApproved = false,
            isRejected = false,
            awardedPts = 0
        )
        assertEquals("04:00 LEFT", afterResume.headline)
        assertEquals(HourlyCheckInState.CountdownTone.APPROACHING, afterResume.tone)

        val draftAfterResume = HourlyCheckInState.getDraft(actId)
        assertEquals("COLLEGE", draftAfterResume?.category)
        assertEquals("Attended algorithms lecture and wrote lab notes.", draftAfterResume?.description)
    }
}
