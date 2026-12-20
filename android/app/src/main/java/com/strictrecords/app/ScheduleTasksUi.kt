@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Redesigned StrictRecords Schedule & Tasks daily planner UI.
 *
 * Designed in the EverydayIsUseful-inspired tropical visual identity (Dark Mode Tropical Monsoon
 * and Light Mode Summer Day), preserving all existing scheduling, proof validation, wake-up
 * verification, bath/gym/travel/exam/movie prebooking, and points audit logic without nested
 * cards, nested ScrollViews, or competing countdowns.
 */
object ScheduleTasksUi {

    data class Callbacks(
        val onOpenStrictSession: (String) -> Unit = {},
        val onOpenDevices: () -> Unit = {},
        val onTriggerNextAction: (ScheduleTasksState.NextActionState) -> Unit = {},
        val onOpenWakeUpVerification: () -> Unit = {},
        val onVerifyBluetooth: () -> Unit = {},
        val onPlayMotivationTrack: () -> Unit = {},
        val onSubmitHourlyProof: (DisciplineScoringRules.ScheduledActivityItem) -> Unit = {},
        val onSubmitGymProof: (DisciplineScoringRules.ScheduledActivityItem) -> Unit = {},
        val onFinishGymEarly: (DisciplineScoringRules.ScheduledActivityItem) -> Unit = {},
        val onViewWorkoutAnalysis: (DisciplineScoringRules.ScheduledActivityItem) -> Unit = {},
        val onSubmitTravelProof: (DisciplineScoringRules.ScheduledActivityItem) -> Unit = {},
        val onConfigureBath: (isEditing: Boolean) -> Unit = {},
        val onSkipGym: (activityId: String) -> Unit = {},
        val onFilterChanged: (ScheduleTasksState.ProtocolFilter) -> Unit = {},
        val onQuickBookCollegeExam: () -> Unit = {},
        val onOpenCollegeEvidence: () -> Unit = {},
        val onOpenRetrospectiveClaim: () -> Unit = {},
        val onQuickBookMovie: () -> Unit = {},
        val onQuickBookTravel: () -> Unit = {},
        val onQuickBookEmergencyTravel: () -> Unit = {},
        val onQuickBookOfficialEvent: () -> Unit = {},
        val onOpenMovieBookingDetails: (JSONObject) -> Unit = {},
        val onOpenEventAudit: (JSONObject) -> Unit = {},
        val onSubmitCollegeCheckpoint: (CollegeCheckpointManager.CollegeSessionUiSnapshot) -> Unit = {},
        val onBindCountdownViews: (statusBadge: TextView, countdownLabel: TextView, titleLabel: TextView, actionBtn: TextView) -> Unit = { _, _, _, _ -> },
        val onBindTrackProgressBar: (ProgressBar) -> Unit = {}
    )

    /**
     * Captures a pure, authoritative [ScheduleTasksState.Snapshot] from the live database,
     * schedule engine, wake-up state, Windows pairing status, Strict Session service,
     * prebookings, and score/violation ledger.
     */
    fun captureSnapshot(
        context: Context,
        db: StrictRecordsLocalDb,
        st: JSONObject,
        score: Int,
        isDevMode: Boolean,
        currentFilterKey: String,
        windowClock24h: (String) -> String,
        windowClock12h: (String) -> String
    ): ScheduleTasksState.Snapshot {
        val reportDate = db.nowDate()
        val nowMs = db.authoritativeNowMs()
        val verifiedScore = st.optInt("verified_points", score).coerceIn(-999, 100)
        val provisionalPoints = st.optInt("provisional_points", 0).coerceAtLeast(0)
        val deductionPoints = st.optInt("total_deductions", 0).coerceAtLeast(0)

        // Windows connection status (reusing authoritative DevicesPairingState)
        val isRegistered = db.isDeviceRegistered()
        val reg = db.getDeviceRegistration()
        val isNetworkAvailable = HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)
        val rawPairingStatus = db.getConfigValue("pairing_status", if (isRegistered) "REGISTERED" else "NOT_REGISTERED")
        val lastSync = db.getConfigValue("last_sync_time", "Never")
        val lastSyncError = db.getConfigValue("last_sync_error", "").trim().takeIf { it.isNotBlank() }
        val pendingProofsList = runCatching { db.getPendingProofs() }.getOrDefault(emptyList())
        val pendingProofs = pendingProofsList.size
        val pipelineRecords = runCatching { EvidencePipelineRepository.getAllRecords(context) }.getOrDefault(emptyList())
        val pipelineBySubId = pipelineRecords.associateBy { it.submissionId }
        val pipelineByActId = pipelineRecords.filter { it.activityId.isNotBlank() }.groupBy { it.activityId }
        val activePipelineRecords = pipelineRecords.filter { it.hasActiveWork }
        val pendingProofSubIds = pendingProofsList.mapNotNull { it.optString("submission_id").takeIf { id -> id.isNotBlank() } }.toSet()
        val extraPipelinePending = activePipelineRecords.count { it.submissionId !in pendingProofSubIds }
        val pendingSync = st.optInt("pending_sync_events", 0).coerceAtLeast(0) + pendingProofs + extraPipelinePending

        val winOverview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = isRegistered,
            registration = reg,
            rawPairingStatus = rawPairingStatus,
            isNetworkAvailable = isNetworkAvailable,
            pendingSyncCount = pendingSync,
            lastSyncLabel = lastSync,
            lastSyncError = lastSyncError
        )
        val winConnected = winOverview.connectionStatus == DevicesPairingState.WindowsConnectionStatus.CONNECTED
        val winTone = when (winOverview.connectionStatus) {
            DevicesPairingState.WindowsConnectionStatus.CONNECTED -> ScheduleTasksState.StatusTone.SUCCESS
            DevicesPairingState.WindowsConnectionStatus.SYNC_PENDING -> ScheduleTasksState.StatusTone.GOLD
            DevicesPairingState.WindowsConnectionStatus.OFFLINE -> ScheduleTasksState.StatusTone.WARNING
            DevicesPairingState.WindowsConnectionStatus.CONNECTION_LOST -> ScheduleTasksState.StatusTone.ERROR
            DevicesPairingState.WindowsConnectionStatus.PAIRING_REQUIRED -> ScheduleTasksState.StatusTone.NEUTRAL
        }
        val winStatusLabel = winOverview.connectionStatus.label

        // Strict Session live status
        val isMonitoring = AndroidStrictMonitoringService.isServiceRunning
        val sessionId = AndroidStrictMonitoringService.currentSessionId
        val monitorState = AndroidStrictMonitoringService.currentMonitoringState
        val hasUsage = StrictSessionUsageMonitor.hasUsagePermission(context)
        val strictSessionActive = isMonitoring || monitorState !in setOf(
            AndroidStrictMonitoringService.STATE_ANDROID_NOT_JOINED,
            AndroidStrictMonitoringService.STATE_ANDROID_SESSION_COMPLETED,
            "○ IDLE", "", "OFF"
        )
        val strictSessionLabel = if (strictSessionActive) {
            when (monitorState) {
                AndroidStrictMonitoringService.STATE_ANDROID_MONITORING_ACTIVE -> "Active · Monitoring"
                AndroidStrictMonitoringService.STATE_ANDROID_SCREEN_LOCKED,
                AndroidStrictMonitoringService.STATE_ANDROID_LOCKED_SLEEPING -> "Active · Locked"
                AndroidStrictMonitoringService.STATE_ANDROID_PERMISSION_REQUIRED -> "Active · Permission needed"
                AndroidStrictMonitoringService.STATE_ANDROID_APP_USAGE_DETECTED -> "Active · Usage detected"
                else -> "Active"
            }
        } else {
            "Idle"
        }
        val strictSessionDetail = if (strictSessionActive) {
            if (hasUsage) "Enforcement active across session" else "Grant Usage Access to enforce"
        } else {
            "No active Windows Strict Session"
        }

        // Load daily activities, reviews, evaluations, and wake-up flow
        val reportActivities = db.getDailyActivities(reportDate)
        val proofReviews = db.getDailyProofReviews(reportDate)
        val proofEvaluations = db.getDailyProofEvaluations(reportDate, isDevMode)

        val reviewByActId = HashMap<String, JSONObject>(proofReviews.size)
        val reviewBySubId = HashMap<String, JSONObject>(proofReviews.size)
        val reviewByEvId = HashMap<String, JSONObject>(proofReviews.size)
        for (r in proofReviews) {
            val aid = r.optString("activity_id")
            if (aid.isNotBlank() && !reviewByActId.containsKey(aid)) reviewByActId[aid] = r
            val sid = r.optString("submission_id")
            if (sid.isNotBlank() && !reviewBySubId.containsKey(sid)) reviewBySubId[sid] = r
            val eid = r.optString("evidence_id")
            if (eid.isNotBlank() && !reviewByEvId.containsKey(eid)) reviewByEvId[eid] = r
        }

        val evalByActId = HashMap<String, JSONObject>(proofEvaluations.size)
        val evalBySubId = HashMap<String, JSONObject>(proofEvaluations.size)
        for (e in proofEvaluations) {
            val aid = e.optString("activity_id")
            if (aid.isNotBlank() && !evalByActId.containsKey(aid)) evalByActId[aid] = e
            val sid = e.optString("submission_id")
            if (sid.isNotBlank() && !evalBySubId.containsKey(sid)) evalBySubId[sid] = e
        }

        val cachedWakeFlow = db.getWakeUpFlowStatus(reportDate, isDevMode)
        val cachedWakeCompleted = cachedWakeFlow.optBoolean("all_completed", false)
        val cachedDayWakeStatus = db.getDayState(reportDate, isDevMode).optString("wakeup_status", "").uppercase(Locale.US)
        val cachedGateActive = db.getDailyRoutineGate(reportDate).optBoolean("active", false)
        val cachedAttemptId = cachedWakeFlow.optString("attempt_id")
        val cachedWakePendingSync = if (cachedAttemptId.isNotBlank()) {
            val evtId = "evt_wake_" + UUID.nameUUIDFromBytes(cachedAttemptId.toByteArray()).toString()
            db.getSyncEventState(evtId).first in listOf("PENDING", "SYNCED")
        } else false

        val bathConfirmed = db.isBathScheduleConfirmed(reportDate)
        val (canEditBath, _) = db.canEditTodayBathPlan(reportDate)

        fun reviewFor(activity: DisciplineScoringRules.ScheduledActivityItem): JSONObject? {
            if (activity.activityId.isNotBlank()) reviewByActId[activity.activityId]?.let { return it }
            val details = runCatching { JSONObject(activity.detailsJson) }.getOrNull() ?: return null
            val subId = details.optString("submission_id")
            if (subId.isNotBlank()) reviewBySubId[subId]?.let { return it }
            val evId = details.optString("evidence_id", details.optString("evidenceId", ""))
            if (evId.isNotBlank()) reviewByEvId[evId]?.let { return it }
            return null
        }

        fun evalFor(activity: DisciplineScoringRules.ScheduledActivityItem): JSONObject? {
            if (activity.activityId.isNotBlank()) evalByActId[activity.activityId]?.let { return it }
            val details = runCatching { JSONObject(activity.detailsJson) }.getOrNull() ?: return null
            val subId = details.optString("submission_id")
            if (subId.isNotBlank()) evalBySubId[subId]?.let { return it }
            return null
        }

        fun hasRealSubmission(activity: DisciplineScoringRules.ScheduledActivityItem): Boolean {
            val actDetails = runCatching { JSONObject(activity.detailsJson) }.getOrDefault(JSONObject())
            val review = reviewFor(activity)
            val eval = evalFor(activity)
            val reviewStatus = review?.optString("status", "").orEmpty().uppercase(Locale.US)
            val hasApprovedReview = reviewStatus in setOf("APPROVED", "VERIFIED", "COMPLETED")
            val evalStatus = eval?.optString("status", "").orEmpty().uppercase(Locale.US)
            val hasApprovedEval = evalStatus in setOf("APPROVED", "VERIFIED", "COMPLETED")

            if (activity.type == "HOURLY") {
                val cat = review?.optString("category")?.takeIf { it.isNotBlank() && !it.equals("Unavailable", ignoreCase = true) }
                    ?: actDetails.optString("category").takeIf { it.isNotBlank() && !it.equals("Unavailable", ignoreCase = true) }
                    ?: actDetails.optString("activity_category").takeIf { it.isNotBlank() && !it.equals("Unavailable", ignoreCase = true) }
                    ?: actDetails.optString("primary_activity").takeIf { it.isNotBlank() && !it.equals("Unavailable", ignoreCase = true) }
                    ?: db.getScheduledActivityCategory(activity.activityId).takeIf { it.isNotBlank() && !it.equals("Unavailable", ignoreCase = true) }
                if (cat.isNullOrBlank() && !hasApprovedReview && !hasApprovedEval) return false
                val hasSubId = actDetails.optString("submission_id").isNotBlank() || eval?.optString("submission_id")?.isNotBlank() == true
                val hasEvId = actDetails.optString("evidence_id", actDetails.optString("evidenceId", "")).isNotBlank()
                val hasProof = hasSubId || hasEvId || (review != null && !cat.isNullOrBlank()) || eval != null
                return hasProof && (!activity.submittedAt.isNullOrBlank() || eval != null || activity.status.uppercase(Locale.US) in setOf("SUBMITTED", "VALIDATING", "AI_PROVISIONAL", "VERIFIED", "COMPLETED", "REJECTED", "REJECTED_LATE"))
            }
            if (activity.type == "WAKE_UP" || activity.activityId.contains("WAKEUP")) {
                return hasApprovedReview || hasApprovedEval || cachedWakeCompleted ||
                    cachedDayWakeStatus in setOf("PENDING_SERVER", "VERIFIED", "COMPLETED") ||
                    cachedGateActive || cachedWakePendingSync
            }
            val hasSubId = actDetails.optString("submission_id").isNotBlank() || eval?.optString("submission_id")?.isNotBlank() == true
            val hasEvId = actDetails.optString("evidence_id", actDetails.optString("evidenceId", "")).isNotBlank()
            val hasProof = hasSubId || hasEvId || (review != null && hasApprovedReview) || (eval != null && hasApprovedEval)
            return (hasProof || hasApprovedReview || hasApprovedEval) && (!activity.submittedAt.isNullOrBlank() || review != null || eval != null || activity.status.uppercase(Locale.US) in setOf("SUBMITTED", "VALIDATING", "AI_PROVISIONAL", "VERIFIED", "COMPLETED", "REJECTED", "REJECTED_LATE"))
        }

        fun resolveRawState(activity: DisciplineScoringRules.ScheduledActivityItem): String {
            val state = activity.status.uppercase(Locale.US)
            val startMs = db.parseIsoToMs(activity.windowStart)
            val endMs = db.parseIsoToMs(activity.windowEnd)
            val actDetails = runCatching { JSONObject(activity.detailsJson) }.getOrDefault(JSONObject())
            val review = reviewFor(activity)
            val eval = evalFor(activity)
            val reviewState = review?.optString("status", "").orEmpty().uppercase(Locale.US)
            val reviewDecision = review?.optString("decision", "").orEmpty().uppercase(Locale.US)
            val evalState = eval?.optString("status", "").orEmpty().uppercase(Locale.US)
            val submitted = hasRealSubmission(activity)

            val isRejected = state in setOf("REJECTED", "REJECTED_LATE", "PROVISIONAL_REJECT") ||
                reviewState in setOf("REJECTED", "REJECTED_LATE") ||
                reviewDecision == "REJECTED" ||
                evalState in setOf("REJECTED", "REJECTED_LATE") ||
                actDetails.optString("ai_validation_state") == "REJECTED"

            val isVerified = !isRejected && (
                state in setOf("VERIFIED", "COMPLETED", "APPROVED") ||
                reviewState in setOf("APPROVED", "VERIFIED", "COMPLETED") ||
                reviewDecision in setOf("APPROVED", "VERIFIED") ||
                evalState in setOf("APPROVED", "VERIFIED", "COMPLETED") ||
                actDetails.optString("ai_validation_state") in setOf("APPROVED", "VERIFIED")
            )

            if (state in setOf("EXCUSED", "CANCELLED")) return state

            if (activity.type == "HOURLY") {
                if (isVerified) return "VERIFIED"
                if (isRejected) return "REJECTED"
                if (submitted) {
                    if (reviewState in setOf("UNDER_REVIEW", "NEEDS_REVIEW", "ADMIN_REVIEW", "FLAGGED_FOR_REVIEW")) return "ADMIN_REVIEW"
                    if (reviewState in setOf("PENDING", "AI_ANALYZING", "AI_QUEUED", "PROCESSING") || state in setOf("SUBMITTED", "VALIDATING", "AI_PROVISIONAL")) return "AI_REVIEW"
                    return "SUBMITTED"
                }
                if (state == "SKIPPED") return state
                return when {
                    endMs != Long.MIN_VALUE && nowMs >= endMs -> "MISSED"
                    startMs != Long.MIN_VALUE && nowMs >= startMs -> "OPEN"
                    else -> "UPCOMING"
                }
            }

            if (activity.type != "TRAVEL" && startMs != Long.MIN_VALUE && nowMs < startMs && !submitted && !isRejected && !isVerified) {
                return "UPCOMING"
            }
            if (isVerified) return "VERIFIED"
            if (isRejected) return "REJECTED"
            if (submitted && reviewState in setOf("UNDER_REVIEW", "NEEDS_REVIEW", "ADMIN_REVIEW", "FLAGGED_FOR_REVIEW")) return "ADMIN_REVIEW"
            if (submitted && (!activity.submittedAt.isNullOrBlank() || state in setOf("SUBMITTED", "VALIDATING", "AI_PROVISIONAL"))) return "SUBMITTED"
            if (state in setOf("SKIPPED", "EXCUSED", "CANCELLED", "PENDING_SYNC")) return state

            if (activity.type == "TRAVEL") {
                if (TravelBookingRules.isDemoBooking(activity.title, activity.detailsJson)) return "DEMO"
                val depMs = actDetails.optLong("departure_ms", 0L).takeIf { it > 0L } ?: db.parseIsoToMs(activity.scheduledTime)
                val durationHours = actDetails.optInt("duration_hours", 3).coerceIn(1, 24)
                val travelEndMs = actDetails.optLong("travel_end_ms", 0L).takeIf { it > 0L } ?: (depMs + durationHours * 3600_000L)
                val proofStartMs = actDetails.optLong("proof_window_start_ms", 0L).takeIf { it > 0L } ?: travelEndMs
                val proofEndMs = actDetails.optLong("proof_window_end_ms", 0L).takeIf { it > 0L } ?: (proofStartMs + 2 * 3600_000L)
                val travelState = TravelBookingRules.resolveAuthoritativeState(
                    nowMs = nowMs,
                    departureMs = depMs,
                    travelEndMs = travelEndMs,
                    proofStartMs = proofStartMs,
                    proofEndMs = proofEndMs,
                    status = state,
                    hasProofSubmitted = submitted || reviewState.isNotBlank()
                )
                return when (travelState) {
                    TravelBookingRules.TravelStatusState.PREBOOKED -> "UPCOMING"
                    TravelBookingRules.TravelStatusState.TRAVEL_IN_PROGRESS -> "TRAVEL_IN_PROGRESS"
                    TravelBookingRules.TravelStatusState.PROOF_OPENS_SOON -> "PROOF_OPENS_SOON"
                    TravelBookingRules.TravelStatusState.SUBMISSION_OPEN -> "OPEN"
                    TravelBookingRules.TravelStatusState.SUBMITTED_PENDING_REVIEW -> "SUBMITTED"
                    TravelBookingRules.TravelStatusState.VERIFIED -> "VERIFIED"
                    TravelBookingRules.TravelStatusState.MISSED -> "MISSED"
                    TravelBookingRules.TravelStatusState.REJECTED -> "REJECTED"
                }
            }

            return WindowStateRules.state(state, nowMs, startMs, endMs, activity.submissionEligible)
        }

        // Build chronological TimelineEntries
        val timelineEntries = reportActivities.map { activity ->
            val actDetails = runCatching { JSONObject(activity.detailsJson) }.getOrDefault(JSONObject())
            val review = reviewFor(activity)
            val eval = evalFor(activity)
            val rawState = resolveRawState(activity)
            val submitted = hasRealSubmission(activity)

            val isBath = activity.type == "BATH" || activity.activityId.contains("BATH")
            val isTravel = activity.type == "TRAVEL"
            val isGym = activity.type == "GYM"
            val isWake = activity.type == "WAKE_UP" || activity.activityId.contains("WAKEUP")
            val isExcusedByBath = actDetails.optBoolean("suppressed_by_bath", false) ||
                actDetails.optString("reconciliation_status") == "EXCUSED_BY_BATH" ||
                actDetails.optString("attendance_status") == "EXCUSED_BY_BATH" ||
                actDetails.optString("suppression_reason").contains("bath", ignoreCase = true)
            val isExcusedByExam = actDetails.optBoolean("suppressed_by_exam", false) ||
                actDetails.optString("reconciliation_status").contains("EXAM", ignoreCase = true) ||
                actDetails.optString("suppression_reason").contains("exam", ignoreCase = true)
            val isExcusedByGym = actDetails.optBoolean("suppressed_by_gym", false) ||
                actDetails.optString("reconciliation_status").contains("GYM", ignoreCase = true)
            val isExcused = rawState == "EXCUSED" || isExcusedByBath || isExcusedByExam || isExcusedByGym || isBath

            val actSubId = actDetails.optString("submission_id")
            val matchedPipeline = (if (actSubId.isNotBlank()) pipelineBySubId[actSubId] else null)
                ?: pipelineByActId[activity.activityId]?.let { list ->
                    list.firstOrNull { it.hasActiveWork } ?: list.firstOrNull()
                }
                ?: if (isWake) {
                    pipelineRecords.firstOrNull {
                        it.date == reportDate && (
                            it.category.equals("WAKE_UP", ignoreCase = true) ||
                                it.taskType.contains("WAKE_UP", ignoreCase = true) ||
                                it.submissionId.startsWith("wk_sub_")
                            )
                    }
                } else null
            val pipeActive = matchedPipeline != null && matchedPipeline.hasActiveWork
            val pipeFailed = matchedPipeline != null && (
                matchedPipeline.retryRequired ||
                    matchedPipeline.failureKind != UploadFailureKind.NONE ||
                    matchedPipeline.stages.any { it.status == StageStatus.FAILED || it.status == StageStatus.RETRY_REQUIRED }
                )

            val status = ScheduleTasksState.resolveActivityStatus(
                rawState = rawState,
                isExcused = isExcused,
                isBath = isBath,
                hasActualSubmission = submitted || pipeActive
            )

            val start12 = windowClock12h(activity.windowStart)
            val end12 = windowClock12h(activity.windowEnd)
            val sched24 = windowClock24h(activity.scheduledTime)
            val scheduledHour = sched24.take(2).toIntOrNull() ?: 12
            val dayPart = when {
                scheduledHour in 5..11 -> "Morning"
                scheduledHour in 12..16 -> "Afternoon"
                scheduledHour in 17..20 -> "Evening"
                else -> "Night"
            }

            val savedBath = if (isBath) runCatching { db.getSavedBathSchedule(activity) }.getOrNull() else null
            val timeRange = when {
                isTravel && !TravelBookingRules.isDemoBooking(activity.title, activity.detailsJson) -> {
                    val depMs = actDetails.optLong("departure_ms", 0L).takeIf { it > 0L } ?: db.parseIsoToMs(activity.scheduledTime)
                    val durH = actDetails.optInt("duration_hours", 3).coerceIn(1, 24)
                    val endMs = actDetails.optLong("travel_end_ms", 0L).takeIf { it > 0L } ?: (depMs + durH * 3600_000L)
                    "${ScheduleClock.display(depMs, db.scheduleTimezone(), "h:mm a")} – ${ScheduleClock.display(endMs, db.scheduleTimezone(), "h:mm a")}"
                }
                isBath -> {
                    savedBath?.activityIntervalDisplay?.takeIf { it.isNotBlank() }
                        ?: if (start12.isNotEmpty() && end12.isNotEmpty()) "$start12 – $end12" else "Planned bath"
                }
                start12.isNotEmpty() && end12.isNotEmpty() -> "$start12 – $end12"
                else -> windowClock12h(activity.scheduledTime).ifBlank { "Scheduled" }
            }

            val cleanTitle = activity.title
                .replace(Regex("\\s*\\([^)]*\\)"), "")
                .trim()
                .ifBlank {
                    when (activity.type) {
                        "WAKE_UP" -> "Morning Wake-Up Verification"
                        "BATH" -> "Scheduled Bath"
                        "GYM" -> "Gym Session"
                        "TRAVEL" -> "Scheduled Travel"
                        else -> "Hourly Discipline Check"
                    }
                }

            val statusLabel = when {
                isBath && !bathConfirmed -> "Configure"
                isBath -> "Excused"
                isExcusedByBath -> "Excused · Bath"
                isExcusedByExam -> "Excused · Exam"
                isExcusedByGym -> "Excused · Gym"
                pipeActive && pipeFailed -> "Retry required"
                pipeActive && matchedPipeline != null -> "Stage ${matchedPipeline.currentStage.stepNumber}/7"
                rawState == "TRAVEL_IN_PROGRESS" -> "In Progress"
                rawState == "OPEN" -> "Open Now"
                rawState == "AI_REVIEW" || rawState == "SUBMITTED" || rawState == "VALIDATING" -> "Pending Review"
                else -> status.displayLabel
            }

            val categoryNote = review?.optString("category")?.takeIf { it.isNotBlank() && !it.equals("Unavailable", ignoreCase = true) }
                ?: actDetails.optString("category").takeIf { it.isNotBlank() && !it.equals("Unavailable", ignoreCase = true) }
                ?: ""

            val shortDesc = when {
                isBath && !bathConfirmed -> "Tap to confirm today's bath slot (no proof required)"
                isBath -> "Scheduled personal routine · Exempt from hourly proof"
                isExcusedByBath -> "Overlaps scheduled bath slot · Exempt from penalty"
                isExcusedByExam -> "Covered by prebooked exam exemption"
                isExcusedByGym -> "Reconciled with scheduled gym session"
                pipeActive && matchedPipeline != null -> {
                    val pipeErr = UploadDiagnosticsPanelView.sanitizeDiagnosticError(matchedPipeline.lastError)
                    val fidelitySuffix = if (matchedPipeline.transport.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW) {
                        " · Preview Synced (Original Retained Locally)"
                    } else ""
                    if (pipeFailed && pipeErr.isNotBlank()) {
                        "Stage ${matchedPipeline.currentStage.stepNumber}/7: ${matchedPipeline.currentStage.displayName} · $pipeErr"
                    } else {
                        "Stage ${matchedPipeline.currentStage.stepNumber}/7: ${matchedPipeline.currentStage.displayName}$fidelitySuffix"
                    }
                }
                status == ScheduleTasksState.ActivityStatus.COMPLETED ->
                    if (categoryNote.isNotBlank()) "Verified · $categoryNote" else "Proof verified and credited"
                status == ScheduleTasksState.ActivityStatus.NEEDS_REVIEW -> "Submitted · Waiting for review confirmation"
                status == ScheduleTasksState.ActivityStatus.PENDING && rawState == "OPEN" ->
                    "Submission window is open until ${end12.ifBlank { "window close" }}"
                status == ScheduleTasksState.ActivityStatus.PENDING ->
                    "Proof submitted · AI validation in progress"
                status == ScheduleTasksState.ActivityStatus.REJECTED ->
                    actDetails.optString("rejection_reason").takeIf { it.isNotBlank() }
                        ?: "Proof did not pass verification"
                status == ScheduleTasksState.ActivityStatus.MISSED ->
                    "Window closed without verified submission"
                isGym -> "Gym session · Proof opens after workout"
                isTravel -> "Travel booking · Arrival photo proof after trip"
                else -> "Scheduled checkpoint"
            }

            val ptsValue = (eval?.optInt("points_awarded", activity.points) ?: activity.points).coerceAtLeast(0)
            val wakePotentialPts = if (isWake) {
                WakeUpRewardPolicy.evaluateForVerifiedTimestamp(
                    verifiedCompletionEpochMs = nowMs,
                    timeZone = java.util.TimeZone.getTimeZone(db.scheduleTimezone(activity.date))
                ).pointsAwarded
            } else {
                activity.configuredPoints.coerceAtLeast(0)
            }
            val ptsLabel = when {
                isExcused -> "Exempt"
                status == ScheduleTasksState.ActivityStatus.COMPLETED && ptsValue > 0 -> "+$ptsValue pts"
                status == ScheduleTasksState.ActivityStatus.COMPLETED -> "Verified"
                isWake && status == ScheduleTasksState.ActivityStatus.MISSED -> "0 pts · Closed"
                isWake && wakePotentialPts > 0 -> "Potential +$wakePotentialPts pts"
                isWake -> "0 pts · Closed"
                activity.configuredPoints > 0 -> "+${activity.configuredPoints} pts"
                else -> ""
            }

            val sMs = db.parseIsoToMs(activity.windowStart)
            val eMs = db.parseIsoToMs(activity.windowEnd)
            val windowTimeOpen = sMs != Long.MIN_VALUE && eMs != Long.MIN_VALUE && nowMs in sMs until eMs
            val canSubmit = !isExcused && !isBath &&
                status != ScheduleTasksState.ActivityStatus.REJECTED &&
                status != ScheduleTasksState.ActivityStatus.MISSED &&
                (rawState == "OPEN" || (windowTimeOpen && (activity.submissionEligible || activity.type == "HOURLY")))

            val canFinishGymEarly = isGym && !isExcused &&
                status == ScheduleTasksState.ActivityStatus.UPCOMING &&
                sMs != Long.MIN_VALUE && nowMs < sMs

            val canViewWorkoutAnalysis = isGym && (
                status == ScheduleTasksState.ActivityStatus.COMPLETED ||
                status == ScheduleTasksState.ActivityStatus.PENDING ||
                status == ScheduleTasksState.ActivityStatus.NEEDS_REVIEW
            )

            val primaryActionLabel = when {
                isBath && !bathConfirmed -> "Configure Bath"
                isBath && canEditBath -> "Edit Bath"
                isWake && status != ScheduleTasksState.ActivityStatus.COMPLETED && (canSubmit || rawState == "OPEN") -> "Verify Wake-Up"
                isGym && canSubmit -> "Submit Gym Proof"
                isGym && canFinishGymEarly -> "Finish Gym Early"
                isTravel && canSubmit -> "Submit Travel Proof"
                canSubmit -> if (submitted) "Submit Another Proof" else "Submit Proof"
                status == ScheduleTasksState.ActivityStatus.REJECTED && activity.type == "HOURLY" -> "Review Rejection"
                else -> null
            }

            val secondaryActionLabel = when {
                canViewWorkoutAnalysis -> "Workout Analysis"
                else -> null
            }

            val details = mutableListOf<Pair<String, String>>()
            details.add("Activity ID" to activity.activityId)
            details.add("Type" to activity.type)
            details.add("Status" to "$statusLabel ($rawState)")
            details.add("Window" to timeRange)
            if (ptsLabel.isNotBlank()) details.add("Points" to ptsLabel)
            if (categoryNote.isNotBlank()) details.add("Category" to categoryNote)
            if (!activity.submittedAt.isNullOrBlank()) details.add("Submitted At" to activity.submittedAt)
            if (activity.scheduleVersion > 0) details.add("Schedule Version" to "v${activity.scheduleVersion}")
            actDetails.optString("suppression_reason").takeIf { it.isNotBlank() }?.let {
                details.add("Reconciliation" to it)
            }
            actDetails.optString("rejection_reason").takeIf { it.isNotBlank() }?.let {
                details.add("Rejection Reason" to it)
            }
            review?.optString("decision")?.takeIf { it.isNotBlank() }?.let {
                details.add("Review Decision" to it)
            }
            if (matchedPipeline != null) {
                details.add("Pipeline Stage" to "Stage ${matchedPipeline.currentStage.stepNumber}/7: ${matchedPipeline.currentStage.displayName}")
                details.add("Receipt" to if (matchedPipeline.isReceiptConfirmed) "Confirmed" else "Pending")
                if (matchedPipeline.transport.syncFidelity.isNotBlank()) {
                    details.add("Sync Fidelity" to matchedPipeline.transport.syncFidelity)
                }
            }

            ScheduleTasksState.TimelineEntry(
                activityId = activity.activityId,
                type = activity.type,
                dayPart = dayPart,
                startTimeLabel = start12.ifBlank { windowClock12h(activity.scheduledTime) },
                endTimeLabel = end12,
                timeRangeLabel = timeRange,
                sortKey = sched24.ifBlank { activity.scheduledTime },
                title = cleanTitle,
                shortDescription = shortDesc,
                status = status,
                statusLabel = statusLabel,
                tone = if (isBath && !bathConfirmed) ScheduleTasksState.StatusTone.WARNING else status.tone,
                pointsLabel = ptsLabel,
                detailLines = details,
                primaryActionLabel = primaryActionLabel,
                secondaryActionLabel = secondaryActionLabel,
                isExcused = isExcused,
                canSubmit = canSubmit,
                canFinishGymEarly = canFinishGymEarly,
                canViewWorkoutAnalysis = canViewWorkoutAnalysis,
                canEditBath = isBath && canEditBath,
                isBathUnconfirmed = isBath && !bathConfirmed,
                isTravel = isTravel,
                rawActivity = activity
            )
        }

        // Wake-Up Verification compact panel state
        val camOk = st.optInt("wakeup_camera") == 1
        val btOk = st.optInt("wakeup_bt") == 1
        val trkOk = st.optInt("wakeup_track") == 1
        val wakeActivity = reportActivities.firstOrNull { it.type == "WAKE_UP" || it.activityId.contains("WAKEUP") }
        val wakeRawState = wakeActivity?.let { resolveRawState(it) } ?: cachedDayWakeStatus
        val activeWakePipe = pipelineRecords.firstOrNull {
            it.date == reportDate && (
                it.category.equals("WAKE_UP", ignoreCase = true) ||
                    it.taskType.contains("WAKE_UP", ignoreCase = true) ||
                    it.submissionId.startsWith("wk_sub_")
                ) && it.hasActiveWork
        }
        val wakePipeFailed = activeWakePipe != null && (
            activeWakePipe.retryRequired ||
                activeWakePipe.failureKind != UploadFailureKind.NONE ||
                activeWakePipe.stages.any { it.status == StageStatus.FAILED || it.status == StageStatus.RETRY_REQUIRED }
            )
        val wakeCompleted = (camOk && btOk && trkOk) || cachedWakeCompleted || wakeRawState in setOf("VERIFIED", "COMPLETED", "APPROVED")
        val wakePending = !wakeCompleted && (cachedWakePendingSync || activeWakePipe != null || wakeRawState in setOf("SUBMITTED", "PENDING_SERVER", "VALIDATING", "ADMIN_REVIEW"))
        val wakeOpen = !wakeCompleted && (wakeRawState == "OPEN" || cachedGateActive || wakeActivity == null)
        val earbudsName = runCatching { db.getEarbudsConfig() }.getOrDefault("Paired earbuds").ifBlank { "Bluetooth earbuds" }
        val wakeScheduledStr = wakeActivity?.let {
            val s = windowClock12h(it.windowStart)
            val e = windowClock12h(it.windowEnd)
            if (s.isNotBlank() && e.isNotBlank()) "$s – $e" else windowClock12h(it.scheduledTime)
        }?.takeIf { it.isNotBlank() } ?: "Morning window"

        val wakeStateLabel = when {
            wakeCompleted -> "Verified"
            activeWakePipe != null && wakePipeFailed -> "Retry required · Stage ${activeWakePipe.currentStage.stepNumber}/7"
            activeWakePipe != null -> "Stage ${activeWakePipe.currentStage.stepNumber}/7 · ${activeWakePipe.currentStage.displayName}"
            wakePending -> "Pending review"
            camOk || btOk || trkOk -> "In progress"
            wakeOpen -> "Action required"
            else -> "Scheduled"
        }
        val wakeTone = when {
            wakeCompleted -> ScheduleTasksState.StatusTone.SUCCESS
            wakePipeFailed -> ScheduleTasksState.StatusTone.ERROR
            wakePending -> ScheduleTasksState.StatusTone.GOLD
            camOk || btOk || trkOk || wakeOpen -> ScheduleTasksState.StatusTone.WARNING
            else -> ScheduleTasksState.StatusTone.NEUTRAL
        }
        val wakePanel = ScheduleTasksState.WakeUpPanelState(
            scheduledTimeLabel = wakeScheduledStr,
            verificationStateLabel = wakeStateLabel,
            tone = wakeTone,
            isCompleted = wakeCompleted,
            isSubmittedPending = wakePending,
            isWindowOpen = wakeOpen,
            eyeScanDone = camOk,
            eyeScanStatus = when {
                camOk -> "Head-pose verified"
                activeWakePipe != null -> "${activeWakePipe.currentStage.displayName} (${activeWakePipe.evidenceId})"
                else -> "10s face + 4-dir head"
            },
            bluetoothDone = btOk,
            bluetoothLabel = if (btOk) "Earbuds verified" else earbudsName,
            trackDone = trkOk,
            trackStatus = if (trkOk) "Track completed" else "Motivation audio",
            trackProgressPercent = if (trkOk) 100 else 0,
            primaryActionLabel = when {
                wakeCompleted -> "View Verification"
                camOk || btOk || trkOk -> "Continue Verification"
                else -> "Start Verification"
            }
        )

        // Single authoritative Next Action
        val activeCountdown = runCatching { db.getCurrentCountdownState(reportDate) }.getOrNull()
        val nextAction = ScheduleTasksState.selectNextAction(
            countdown = activeCountdown,
            timeline = timelineEntries,
            wakeUp = wakePanel,
            formatTime = { iso -> if (iso.isNullOrBlank()) "" else windowClock12h(iso) }
        )

        // Overview summary
        val actionable = timelineEntries.filterNot { it.isExcused }
        val completedCount = actionable.count { it.status == ScheduleTasksState.ActivityStatus.COMPLETED }
        val progressPercent = if (actionable.isEmpty()) {
            verifiedScore.coerceIn(0, 100)
        } else {
            ((completedCount * 100f) / actionable.size.toFloat()).toInt().coerceIn(0, 100)
        }
        val nextScheduledText = if (nextAction.hasAction) {
            if (nextAction.scheduledTimeLabel.isNotBlank()) {
                "${nextAction.title} · ${nextAction.scheduledTimeLabel}"
            } else {
                nextAction.title
            }
        } else {
            "No upcoming activities"
        }

        val overview = ScheduleTasksState.OverviewState(
            dateLabel = reportDate,
            verifiedScore = verifiedScore,
            provisionalPoints = provisionalPoints,
            deductionPoints = deductionPoints,
            dailyProgressPercent = progressPercent,
            completedCount = completedCount,
            totalActionableCount = actionable.size,
            strictSessionActive = strictSessionActive,
            strictSessionLabel = strictSessionLabel,
            strictSessionDetail = strictSessionDetail,
            strictSessionId = sessionId,
            hasUsagePermission = hasUsage,
            windowsConnected = winConnected,
            windowsStatusLabel = winStatusLabel,
            windowsPcName = winOverview.windowsDeviceName,
            windowsConnectionTone = winTone,
            nextScheduledLabel = nextScheduledText,
            pendingSyncCount = pendingSync,
            isOffline = !isNetworkAvailable,
            isLoading = false,
            errorMessage = lastSyncError
        )

        // Quick Booking summary (Exam / College, Movie, Travel, Emergency Travel)
        val examsArr = runCatching { db.listExamPrebookings() }.getOrNull()
        val moviesList = runCatching { db.getUpcomingMovieBookings(reportDate) }.getOrDefault(emptyList())
        val travelList = runCatching { db.getUpcomingTravelBookings(reportDate) }.getOrDefault(emptyList())
        val emergencyList = runCatching { db.getEmergencyTravelRequests(reportDate) }.getOrDefault(emptyList())
        val officialArr = runCatching { db.listOfficialEventBookings() }.getOrNull()
        val deadlineInfo = runCatching { CollegeAttendanceManager.getDeadlineInfo(reportDate) }.getOrNull()

        val chips = mutableListOf<ScheduleTasksState.QuickBookingChip>()
        var activeExamLabel: String? = null
        if (examsArr != null) {
            for (i in 0 until examsArr.length()) {
                val ex = examsArr.optJSONObject(i) ?: continue
                val name = ex.optString("exam_name", "Exam").ifBlank { "Exam" }
                val date = ex.optString("exam_date", ex.optString("date", ""))
                val status = ex.optString("status", "OPTED-IN")
                if (activeExamLabel == null) activeExamLabel = "$name${if (date.isNotBlank()) " · $date" else ""}"
                chips.add(
                    ScheduleTasksState.QuickBookingChip(
                        id = ex.optString("booking_id", "exam_$i"),
                        category = "EXAM",
                        title = name,
                        subtitle = date.ifBlank { "Academic exemption" },
                        statusLabel = status.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) },
                        tone = ScheduleTasksState.StatusTone.INFO
                    )
                )
            }
        }
        moviesList.forEachIndexed { idx, movie ->
            val title = movie.optString("movie_title", movie.optString("title", "Movie booking")).ifBlank { "Movie booking" }
            val date = movie.optString("show_date", movie.optString("date", ""))
            val showTime = movie.optString("show_time", "")
            val sub = listOf(date, showTime).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Prebooked show" }
            chips.add(
                ScheduleTasksState.QuickBookingChip(
                    id = movie.optString("booking_id", "movie_$idx"),
                    category = "MOVIE",
                    title = title,
                    subtitle = sub,
                    statusLabel = movie.optString("status", "Booked").lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) },
                    tone = ScheduleTasksState.StatusTone.GOLD,
                    rawMovieJson = movie
                )
            )
        }
        travelList.forEach { tr ->
            chips.add(
                ScheduleTasksState.QuickBookingChip(
                    id = tr.activityId,
                    category = "TRAVEL",
                    title = tr.title.ifBlank { "Travel journey" },
                    subtitle = "${tr.date} · ${windowClock12h(tr.scheduledTime)}",
                    statusLabel = tr.status.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) },
                    tone = ScheduleTasksState.StatusTone.INFO
                )
            )
        }
        emergencyList.forEach { em ->
            chips.add(
                ScheduleTasksState.QuickBookingChip(
                    id = em.requestId,
                    category = "EMERGENCY_TRAVEL",
                    title = em.destinationLocation?.takeIf { it.isNotBlank() } ?: "Emergency travel",
                    subtitle = em.purpose.ifBlank { "Emergency transit" },
                    statusLabel = em.status.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) },
                    tone = ScheduleTasksState.StatusTone.WARNING
                )
            )
        }

        val quickBooking = ScheduleTasksState.QuickBookingSummary(
            examCount = examsArr?.length() ?: 0,
            movieCount = moviesList.size,
            travelCount = travelList.size,
            emergencyTravelCount = emergencyList.size,
            activeExamLabel = activeExamLabel,
            collegeDeadlineText = deadlineInfo?.let {
                if (it.isExpired) "6:00 PM college deadline passed" else "College claim deadline: ${it.formattedRemaining}"
            },
            collegeDeadlineExpired = deadlineInfo?.isExpired == true,
            upcomingChips = chips,
            officialEventCount = officialArr?.length() ?: 0
        )

        // Activity & Violation History with humanized labels & repeated-event grouping
        val rawEventsArr = db.getScoreEvents(reportDate, isDevMode)
        val rawHistoryItems = ArrayList<ScheduleTasksState.HistoryEventItem>(rawEventsArr.length())
        for (i in 0 until rawEventsArr.length()) {
            val ev = rawEventsArr.optJSONObject(i) ?: continue
            val rawType = ev.optString("event_type", "SCORE_EVENT")
            val pts = ev.optInt("points", 0)
            val ts = ev.optString("timestamp", "")
            val desc = ev.optString("description", "")
            val audit = ev.optJSONObject("audit") ?: JSONObject()
            val recordId = ev.optString("event_id", ev.optString("id", audit.optString("event_id", "rec_${reportDate}_$i")))
            val tone = when {
                pts < 0 -> ScheduleTasksState.StatusTone.ERROR
                pts > 0 -> ScheduleTasksState.StatusTone.SUCCESS
                rawType.contains("INTERRUPT", ignoreCase = true) || rawType.contains("DISCONNECT", ignoreCase = true) ->
                    ScheduleTasksState.StatusTone.WARNING
                else -> ScheduleTasksState.StatusTone.NEUTRAL
            }
            val statusText = when {
                pts < 0 -> "Penalty"
                pts > 0 -> "Verified"
                else -> "Logged"
            }
            val tech = mutableListOf<Pair<String, String>>()
            tech.add("Event Type" to rawType)
            tech.add("Record ID" to recordId)
            if (ts.isNotBlank()) tech.add("Timestamp" to ts)
            tech.add("Points Impact" to "${if (pts > 0) "+" else ""}$pts pts")
            if (audit.has("previous_balance")) tech.add("Previous Balance" to "${audit.optInt("previous_balance")} pts")
            if (audit.has("new_balance")) tech.add("New Balance" to "${audit.optInt("new_balance")} pts")
            ev.optString("related_task_id").takeIf { it.isNotBlank() }?.let { tech.add("Activity ID" to it) }

            rawHistoryItems.add(
                ScheduleTasksState.HistoryEventItem(
                    recordId = recordId,
                    rawEventType = rawType,
                    readableTitle = ScheduleTasksState.humanizeEventType(rawType),
                    description = desc.ifBlank { ScheduleTasksState.humanizeEventType(rawType) },
                    timestampLabel = ts.ifBlank { reportDate },
                    pointsImpact = pts,
                    statusLabel = statusText,
                    tone = tone,
                    technicalDetails = tech,
                    rawEventJson = ev
                )
            )
        }
        val groupedHistory = ScheduleTasksState.groupHistoryEvents(rawHistoryItems)

        // Gym skip availability (preserved from existing rules)
        val gymOccurrence = reportActivities.firstOrNull {
            it.type == "GYM" && it.status in listOf("OPEN", "UPCOMING", "NOTIFIED", "SCHEDULED")
        }
        val gymSkipState = gymOccurrence?.let {
            db.getSyncEventState("gym_skip_${it.activityId}_${if (isDevMode) 1 else 0}").first
        }.orEmpty()
        val gymSkipped = gymOccurrence?.status == "SKIPPED" ||
            st.optString("gym_status").contains("SKIPPED") ||
            st.optInt("gym_penalty_points", 0) > 0
        val canSkipGym = gymOccurrence != null && !gymSkipped &&
            gymOccurrence.status !in listOf("VERIFIED", "COMPLETED", "MISSED", "CLOSED", "EXPIRED")

        val collegeCheckpoint = runCatching {
            CollegeCheckpointManager.getStatusSnapshot(context, reportDate, nowMs)
        }.getOrNull()

        return ScheduleTasksState.Snapshot(
            overview = overview,
            nextAction = nextAction,
            wakeUp = wakePanel,
            timeline = timelineEntries,
            quickBooking = quickBooking,
            historyGroups = groupedHistory,
            rawHistoryCount = rawHistoryItems.size,
            initialFilter = ScheduleTasksState.ProtocolFilter.fromKey(currentFilterKey),
            canSkipGym = canSkipGym,
            gymSkipPending = gymSkipState == "PENDING",
            gymSkipActivityId = gymOccurrence?.activityId,
            collegeCheckpoint = collegeCheckpoint
        )
    }

    /**
     * Renders the complete Schedule & Tasks daily planner hierarchy.
     * Transparent root allows the screen's botanical painting backdrop to breathe cleanly.
     * Zero nested ScrollViews and zero nested card frames.
     */
    fun createView(
        context: Context,
        snapshot: ScheduleTasksState.Snapshot,
        callbacks: Callbacks = Callbacks()
    ): View {
        val pal = EverydayTropicalTheme.palette(context)
        val isCompact = context.resources.configuration.screenWidthDp in 1..360

        fun dp(v: Int): Int = ScheduleTasksComponents.dp(context, v)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "schedule_tasks_root"
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(0, dp(4), 0, dp(48))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // ── 1. TODAY'S OVERVIEW ──────────────────────────────────────────────
        root.addView(buildOverviewSection(context, pal, snapshot.overview, isCompact, callbacks))

        // ── 2. NEXT ACTION PANEL ─────────────────────────────────────────────
        root.addView(buildNextActionSection(context, pal, snapshot.nextAction, snapshot.timeline, callbacks))

        // ── 2B. COLLEGE HOURLY CHECKPOINT STATUS (IF ACTIVE OR RECORDED) ─────
        val cpSnap = snapshot.collegeCheckpoint
        if (cpSnap != null && (cpSnap.hasActiveSession || cpSnap.checkpoints.isNotEmpty())) {
            root.addView(buildCollegeCheckpointSection(context, pal, cpSnap, callbacks))
        }

        // ── 3. WAKE-UP VERIFICATION (COMPACT) ────────────────────────────────
        root.addView(buildWakeUpSection(context, pal, snapshot.wakeUp, isCompact, callbacks))

        // ── 4 & 5. DAILY TIMELINE + PROTOCOL FILTERS ─────────────────────────
        root.addView(buildTimelineAndProtocolSection(context, pal, snapshot, isCompact, callbacks))

        // ── 6. QUICK BOOKING ─────────────────────────────────────────────────
        root.addView(buildQuickBookingSection(context, pal, snapshot.quickBooking, isCompact, callbacks))

        // ── 7. ACTIVITY & VIOLATION HISTORY ──────────────────────────────────
        root.addView(buildHistorySection(context, pal, snapshot.historyGroups, snapshot.rawHistoryCount, callbacks))

        return root
    }

    private fun buildOverviewSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        overview: ScheduleTasksState.OverviewState,
        isCompact: Boolean,
        callbacks: Callbacks
    ): View {
        fun dp(v: Int) = ScheduleTasksComponents.dp(context, v)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "section_todays_overview"
            background = ScheduleTasksComponents.createPlannerSurface(context, pal, radiusDp = 20)
            setPadding(dp(if (isCompact) 14 else 18), dp(16), dp(if (isCompact) 14 else 18), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        // Eyebrow + date
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        topBar.addView(TextView(context).apply {
            text = "TODAY'S PLANNER"
            textSize = 11f
            letterSpacing = 0.09f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.accentGoldText))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBar.addView(TextView(context).apply {
            text = overview.dateLabel
            tag = "telemetry_type"
            textSize = 11f
            typeface = EverydayTropicalTheme.monoRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
        })
        container.addView(topBar)

        // Score & progress headline row
        val scoreRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        val scoreLeft = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        scoreLeft.addView(TextView(context).apply {
            text = "${overview.verifiedScore}"
            tag = "telemetry_type"
            textSize = if (isCompact) 28f else 32f
            typeface = EverydayTropicalTheme.monoBold(context)
            setTextColor(Color.parseColor(if (overview.verifiedScore < 0) pal.error else pal.textPrimary))
            includeFontPadding = false
        })
        scoreLeft.addView(TextView(context).apply {
            text = " / 100 pts"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setPadding(dp(4), 0, 0, dp(4))
        })
        scoreRow.addView(scoreLeft)

        val progressCaption = if (overview.totalActionableCount > 0) {
            "${overview.completedCount}/${overview.totalActionableCount} verified · ${overview.dailyProgressPercent}%"
        } else {
            "${overview.dailyProgressPercent}% daily progress"
        }
        scoreRow.addView(TextView(context).apply {
            text = progressCaption
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.green))
        })
        container.addView(scoreRow)

        // Daily progress bar
        container.addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = overview.dailyProgressPercent.coerceIn(0, 100)
            progressTintList = ColorStateList.valueOf(Color.parseColor(pal.green))
            progressBackgroundTintList = ColorStateList.valueOf(ScheduleTasksComponents.withAlpha(Color.parseColor(pal.border), 0.5f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(6)
            ).apply { bottomMargin = dp(8) }
        })

        // Optional provisional points / deductions line
        if (overview.provisionalPoints > 0 || overview.deductionPoints > 0) {
            val parts = mutableListOf<String>()
            if (overview.provisionalPoints > 0) parts.add("+${overview.provisionalPoints} provisional pending")
            if (overview.deductionPoints > 0) parts.add("-${overview.deductionPoints} pts deductions")
            container.addView(TextView(context).apply {
                text = parts.joinToString("  ·  ")
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(if (overview.deductionPoints > 0) pal.amber else pal.teal))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) }
            })
        }

        container.addView(ScheduleTasksComponents.createHairlineDivider(context, pal, verticalMarginDp = 8))

        // Live status strip: Strict Session + Windows Connection (separated by vertical spacing, zero nested cards)
        val statusGrid = LinearLayout(context).apply {
            orientation = if (isCompact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        fun buildStatusBlock(
            icon: ScheduleTasksComponents.PlannerIcon,
            label: String,
            value: String,
            sub: String,
            tone: ScheduleTasksState.StatusTone,
            onClick: () -> Unit
        ): LinearLayout {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(4), dp(6), dp(4), dp(6))
                isClickable = true
                isFocusable = true
                contentDescription = "$label: $value"
                setOnClickListener { onClick() }
                layoutParams = if (isCompact) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            }
            row.addView(ScheduleTasksComponents.PlannerIconView(
                context, icon, ScheduleTasksComponents.toneColor(pal, tone)
            ).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(10) }
            })
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(context).apply {
                text = label
                textSize = 10.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(pal.textSecondary))
            })
            col.addView(TextView(context).apply {
                text = value
                textSize = 13f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(ScheduleTasksComponents.toneColor(pal, tone))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (sub.isNotBlank()) {
                col.addView(TextView(context).apply {
                    text = sub
                    textSize = 11f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(pal.textDim))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            row.addView(col)
            return row
        }

        val sessionTone = when {
            overview.strictSessionActive && overview.hasUsagePermission -> ScheduleTasksState.StatusTone.SUCCESS
            overview.strictSessionActive -> ScheduleTasksState.StatusTone.WARNING
            else -> ScheduleTasksState.StatusTone.NEUTRAL
        }
        statusGrid.addView(buildStatusBlock(
            icon = ScheduleTasksComponents.PlannerIcon.SHIELD,
            label = "Strict Session",
            value = overview.strictSessionLabel,
            sub = overview.strictSessionDetail,
            tone = sessionTone
        ) { callbacks.onOpenStrictSession(overview.strictSessionId) })

        if (!isCompact) {
            statusGrid.addView(View(context).apply {
                setBackgroundColor(ScheduleTasksComponents.withAlpha(Color.parseColor(pal.border), 0.45f))
                layoutParams = LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), dp(36)).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    leftMargin = dp(8)
                    rightMargin = dp(8)
                }
            })
        }

        statusGrid.addView(buildStatusBlock(
            icon = ScheduleTasksComponents.PlannerIcon.LAPTOP,
            label = "Windows PC",
            value = overview.windowsStatusLabel,
            sub = overview.windowsPcName.ifBlank { "Tap to manage pairing" },
            tone = overview.windowsConnectionTone
        ) { callbacks.onOpenDevices() })

        container.addView(statusGrid)

        // Next scheduled line
        container.addView(ScheduleTasksComponents.createHairlineDivider(context, pal, verticalMarginDp = 8))
        val nextRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        nextRow.addView(TextView(context).apply {
            text = "Next scheduled"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setPadding(0, 0, dp(8), 0)
        })
        nextRow.addView(TextView(context).apply {
            text = overview.nextScheduledLabel
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textPrimary))
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        container.addView(nextRow)

        // Offline / sync notice if real condition applies
        if (overview.isOffline || !overview.errorMessage.isNullOrBlank() || overview.isLoading) {
            val noticeText = when {
                overview.isLoading -> "Refreshing schedule and verification status..."
                overview.isOffline -> "Offline mode · Local schedule shown${if (overview.pendingSyncCount > 0) " (${overview.pendingSyncCount} pending sync)" else ""}"
                overview.errorMessage?.contains("terminated", ignoreCase = true) == true ->
                    "Windows companion stopped — Your queued records are preserved. Reopen the PC companion to resume synchronization."
                else -> "Sync notice: ${overview.errorMessage}"
            }
            val noticeColor = if (overview.isLoading) Color.parseColor(pal.teal) else Color.parseColor(pal.amber)
            container.addView(TextView(context).apply {
                text = noticeText
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(noticeColor)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        }

        return container
    }

    private fun buildNextActionSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        next: ScheduleTasksState.NextActionState,
        timeline: List<ScheduleTasksState.TimelineEntry>,
        callbacks: Callbacks
    ): View {
        fun dp(v: Int) = ScheduleTasksComponents.dp(context, v)
        val accentBorder = if (next.hasAction && next.canTriggerAction) {
            ScheduleTasksComponents.withAlpha(
                Color.parseColor(if (next.isUrgent) pal.amber else pal.accentGold),
                0.70f
            )
        } else null

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "section_next_action"
            background = ScheduleTasksComponents.createPlannerSurface(context, pal, radiusDp = 20, accentBorderColor = accentBorder)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        headerRow.addView(ScheduleTasksComponents.PlannerIconView(
            context,
            ScheduleTasksComponents.PlannerIcon.CLOCK,
            Color.parseColor(if (next.isUrgent) pal.amber else pal.accentGold)
        ).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(8) }
        })

        val statusBadge = TextView(context).apply {
            text = "NEXT ACTION · ${next.statusBadge.uppercase(Locale.US)}"
            textSize = 11f
            letterSpacing = 0.06f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(if (next.isUrgent) pal.amber else pal.accentGoldText))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(statusBadge)

        val countdownTv = TextView(context).apply {
            text = next.countdownLabel
            tag = "telemetry_type"
            textSize = 12f
            typeface = EverydayTropicalTheme.monoBold(context)
            setTextColor(ScheduleTasksComponents.toneColor(pal, if (next.isUrgent) ScheduleTasksState.StatusTone.WARNING else next.status.tone))
            visibility = if (next.countdownLabel.isNotBlank()) View.VISIBLE else View.GONE
        }
        headerRow.addView(countdownTv)
        card.addView(headerRow)

        val titleTv = TextView(context).apply {
            text = next.title
            tag = "editorial_serif"
            textSize = 19f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }
        card.addView(titleTv)

        val metaParts = listOf(next.scheduledTimeLabel, next.deadlineLabel).filter { it.isNotBlank() }
        if (metaParts.isNotEmpty()) {
            card.addView(TextView(context).apply {
                text = metaParts.joinToString("  ·  ")
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textSecondary))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = if (next.actionLabel != null) dp(14) else 0 }
            })
        }

        val actionBtn = ScheduleTasksComponents.createPrimaryActionButton(
            context = context,
            palette = pal,
            label = next.actionLabel ?: "Open Activity",
            urgent = next.isUrgent
        ) {
            if (next.actionLabel == "View Details") {
                val matched = timeline.firstOrNull { it.activityId == next.activityId }
                if (matched != null) {
                    ScheduleTasksComponents.showTimelineDetailsDialog(context, matched)
                } else {
                    callbacks.onTriggerNextAction(next)
                }
            } else {
                callbacks.onTriggerNextAction(next)
            }
        }.apply {
            visibility = if (next.hasAction && next.canTriggerAction && !next.actionLabel.isNullOrBlank()) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        card.addView(actionBtn)

        if (next.bindLiveCountdown) {
            callbacks.onBindCountdownViews(statusBadge, countdownTv, titleTv, actionBtn)
        }

        return card
    }

    private fun buildWakeUpSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        wakeUp: ScheduleTasksState.WakeUpPanelState,
        isCompact: Boolean,
        callbacks: Callbacks
    ): View {
        fun dp(v: Int) = ScheduleTasksComponents.dp(context, v)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "section_wakeup_verification"
            background = ScheduleTasksComponents.createPlannerSurface(context, pal, radiusDp = 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }

        // Compact header row
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        topRow.addView(ScheduleTasksComponents.PlannerIconView(
            context,
            ScheduleTasksComponents.PlannerIcon.SUNRISE,
            ScheduleTasksComponents.toneColor(pal, wakeUp.tone)
        ).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(10) }
        })

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "Wake-Up Verification"
            textSize = 14.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        titleCol.addView(TextView(context).apply {
            text = wakeUp.scheduledTimeLabel
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
        })
        topRow.addView(titleCol)
        topRow.addView(ScheduleTasksComponents.createStatusPill(context, pal, wakeUp.verificationStateLabel, wakeUp.tone))
        container.addView(topRow)

        // Compact 3-step horizontal/wrapped progress list (no nested cards)
        val stepsRow = LinearLayout(context).apply {
            orientation = if (isCompact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        fun buildStepItem(
            icon: ScheduleTasksComponents.PlannerIcon,
            title: String,
            detail: String,
            done: Boolean,
            onClick: () -> Unit
        ): LinearLayout {
            val fg = if (done) Color.parseColor(pal.green) else Color.parseColor(pal.textSecondary)
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(40)
                setPadding(dp(4), dp(4), dp(6), dp(4))
                isClickable = true
                isFocusable = true
                contentDescription = "$title: $detail"
                setOnClickListener { onClick() }
                layoutParams = if (isCompact) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                addView(ScheduleTasksComponents.PlannerIconView(context, icon, fg).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(7) }
                })
                val col = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(context).apply {
                    text = if (done) "$title ✓" else title
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(if (done) Color.parseColor(pal.green) else Color.parseColor(pal.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                col.addView(TextView(context).apply {
                    text = detail
                    textSize = 10.5f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(pal.textDim))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(col)
            }
        }

        stepsRow.addView(buildStepItem(
            ScheduleTasksComponents.PlannerIcon.EYE,
            "Head-Pose",
            wakeUp.eyeScanStatus,
            wakeUp.eyeScanDone
        ) { callbacks.onOpenWakeUpVerification() })

        stepsRow.addView(buildStepItem(
            ScheduleTasksComponents.PlannerIcon.EARBUDS,
            "Bluetooth",
            wakeUp.bluetoothLabel,
            wakeUp.bluetoothDone
        ) { callbacks.onVerifyBluetooth() })

        stepsRow.addView(buildStepItem(
            ScheduleTasksComponents.PlannerIcon.AUDIO,
            "Track",
            wakeUp.trackStatus,
            wakeUp.trackDone
        ) { callbacks.onPlayMotivationTrack() })

        container.addView(stepsRow)

        // Slim motivation track progress bar (bound for live playback updates)
        val trackProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = wakeUp.trackProgressPercent
            progressTintList = ColorStateList.valueOf(Color.parseColor(pal.green))
            progressBackgroundTintList = ColorStateList.valueOf(ScheduleTasksComponents.withAlpha(Color.parseColor(pal.border), 0.45f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(4)
            ).apply { bottomMargin = dp(10) }
        }
        container.addView(trackProgress)
        callbacks.onBindTrackProgressBar(trackProgress)

        // Compact action row (restrained secondary/accent button, not oversized banner)
        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val wakeBtn = ScheduleTasksComponents.createSecondaryActionButton(
            context = context,
            palette = pal,
            label = wakeUp.primaryActionLabel,
            tone = if (wakeUp.isCompleted) ScheduleTasksState.StatusTone.SUCCESS else ScheduleTasksState.StatusTone.GOLD
        ) {
            callbacks.onOpenWakeUpVerification()
        }
        actionRow.addView(wakeBtn)
        container.addView(actionRow)

        return container
    }

    private fun buildTimelineAndProtocolSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        snapshot: ScheduleTasksState.Snapshot,
        isCompact: Boolean,
        callbacks: Callbacks
    ): View {
        fun dp(v: Int) = ScheduleTasksComponents.dp(context, v)
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "section_daily_timeline"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val counts = ScheduleTasksState.computeProtocolCounts(snapshot.timeline)
        wrapper.addView(ScheduleTasksComponents.createSectionHeading(
            context = context,
            palette = pal,
            eyebrow = "DAILY DISCIPLINE PROTOCOL",
            title = "Daily Timeline",
            trailingText = "${counts.verified}/${counts.total} verified"
        ))

        // Compact protocol summary strip (text metrics without heavy nested stat cards)
        if (snapshot.timeline.isNotEmpty()) {
            val summaryParts = mutableListOf<String>()
            summaryParts.add("${counts.verified} Verified")
            if (counts.pending > 0) summaryParts.add("${counts.pending} Pending")
            if (counts.excused > 0) summaryParts.add("${counts.excused} Excused")
            if (counts.missed > 0) summaryParts.add("${counts.missed} Missed")
            if (counts.upcoming > 0) summaryParts.add("${counts.upcoming} Upcoming")
            wrapper.addView(TextView(context).apply {
                text = summaryParts.joinToString("  ·  ")
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textSecondary))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            })
        }

        var selectedFilter = snapshot.initialFilter
        val filterRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, dp(16), 0)
        }
        val filterScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            addView(filterRow)
        }
        wrapper.addView(filterScroll)

        val timelineContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "timeline_items_container"
            background = ScheduleTasksComponents.createPlannerSurface(context, pal, radiusDp = 18)
            setPadding(dp(if (isCompact) 12 else 16), dp(14), dp(if (isCompact) 12 else 16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        wrapper.addView(timelineContainer)

        var renderFilters: () -> Unit = {}
        var renderTimeline: () -> Unit = {}

        fun triggerEntryPrimaryAction(entry: ScheduleTasksState.TimelineEntry) {
            val raw = entry.rawActivity
            when {
                entry.isBathUnconfirmed -> callbacks.onConfigureBath(false)
                entry.canEditBath -> callbacks.onConfigureBath(true)
                entry.type == "WAKE_UP" -> callbacks.onOpenWakeUpVerification()
                entry.type == "GYM" && entry.canSubmit && raw != null -> callbacks.onSubmitGymProof(raw)
                entry.type == "GYM" && entry.canFinishGymEarly && raw != null -> callbacks.onFinishGymEarly(raw)
                entry.type == "TRAVEL" && raw != null -> callbacks.onSubmitTravelProof(raw)
                raw != null -> callbacks.onSubmitHourlyProof(raw)
                else -> ScheduleTasksComponents.showTimelineDetailsDialog(context, entry)
            }
        }

        renderFilters = {
            filterRow.removeAllViews()
            ScheduleTasksState.ProtocolFilter.entries.forEach { filter ->
                val isSelected = filter == selectedFilter
                val pillBg = if (isSelected) {
                    if (pal.isLight) Color.parseColor(pal.surfaceForest) else Color.parseColor(pal.accentGold)
                } else {
                    Color.parseColor(pal.surface)
                }
                val pillFg = if (isSelected) {
                    if (pal.isLight) Color.parseColor(pal.onForest) else Color.parseColor(pal.onAccent)
                } else {
                    Color.parseColor(pal.textSecondary)
                }
                val pillBorder = if (isSelected) null else ScheduleTasksComponents.withAlpha(Color.parseColor(pal.border), 0.65f)
                val countSuffix = when (filter) {
                    ScheduleTasksState.ProtocolFilter.ALL -> counts.total
                    ScheduleTasksState.ProtocolFilter.VERIFIED -> counts.verified
                    ScheduleTasksState.ProtocolFilter.PENDING -> counts.pending
                    ScheduleTasksState.ProtocolFilter.REJECTED -> counts.rejected
                    ScheduleTasksState.ProtocolFilter.MISSED -> counts.missed
                    ScheduleTasksState.ProtocolFilter.UPCOMING -> counts.upcoming
                }
                val label = if (countSuffix > 0) "${filter.label} ($countSuffix)" else filter.label
                filterRow.addView(TextView(context).apply {
                    text = label
                    tag = "tropical_preserve_color"
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(pillFg)
                    minHeight = dp(38)
                    gravity = Gravity.CENTER
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                    background = ScheduleTasksComponents.roundedBg(context, pillBg, 99, pillBorder, 1)
                    isClickable = true
                    isFocusable = true
                    contentDescription = "Filter by ${filter.label}"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(8) }
                    setOnClickListener {
                        if (selectedFilter != filter) {
                            selectedFilter = filter
                            callbacks.onFilterChanged(filter)
                            renderFilters()
                            renderTimeline()
                        }
                    }
                })
            }
        }

        renderTimeline = {
            timelineContainer.removeAllViews()
            val visible = ScheduleTasksState.filterTimelineEntries(snapshot.timeline, selectedFilter)
            if (visible.isEmpty()) {
                timelineContainer.addView(TextView(context).apply {
                    text = if (snapshot.timeline.isEmpty()) {
                        "No activities scheduled for today yet."
                    } else {
                        "No ${selectedFilter.label.lowercase(Locale.US)} activities in today's schedule."
                    }
                    textSize = 13.5f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(pal.textPrimary))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) }
                })
                timelineContainer.addView(TextView(context).apply {
                    text = if (snapshot.timeline.isEmpty()) {
                        "Sync with your schedule or add a prebooking below."
                    } else {
                        "Select All to review your full daily timeline."
                    }
                    textSize = 12f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(pal.textSecondary))
                })
            } else {
                var currentDayPart = ""
                visible.forEachIndexed { idx, entry ->
                    if (entry.dayPart != currentDayPart) {
                        if (currentDayPart.isNotEmpty()) {
                            timelineContainer.addView(ScheduleTasksComponents.createHairlineDivider(context, pal, verticalMarginDp = 10))
                        }
                        currentDayPart = entry.dayPart
                        timelineContainer.addView(TextView(context).apply {
                            text = currentDayPart.uppercase(Locale.US)
                            textSize = 11f
                            letterSpacing = 0.09f
                            typeface = EverydayTropicalTheme.sansBold(context)
                            setTextColor(Color.parseColor(pal.accentGoldText))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(8) }
                        })
                    }

                    val hasNextInGroup = idx < visible.lastIndex && visible[idx + 1].dayPart == entry.dayPart
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = if (hasNextInGroup) dp(4) else 0 }
                    }

                    // Left vertical timeline rail: marker dot + connecting line
                    val railCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            dp(20),
                            ViewGroup.LayoutParams.MATCH_PARENT
                        ).apply { rightMargin = dp(10) }
                    }
                    val dotColor = ScheduleTasksComponents.toneColor(pal, entry.tone)
                    railCol.addView(View(context).apply {
                        background = ScheduleTasksComponents.roundedBg(context, dotColor, 99)
                        layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                            topMargin = dp(5)
                        }
                    })
                    if (hasNextInGroup) {
                        railCol.addView(View(context).apply {
                            setBackgroundColor(ScheduleTasksComponents.withAlpha(Color.parseColor(pal.border), 0.72f))
                            layoutParams = LinearLayout.LayoutParams(dp(2), 0, 1f).apply {
                                topMargin = dp(4)
                                bottomMargin = dp(2)
                            }
                        })
                    }
                    row.addView(railCol)

                    // Right content column
                    val contentCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, 0, 0, dp(if (hasNextInGroup) 12 else 2))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }

                    // Time range + Status pill
                    val metaRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(3) }
                    }
                    metaRow.addView(TextView(context).apply {
                        text = entry.timeRangeLabel
                        tag = "telemetry_type"
                        textSize = 11f
                        typeface = EverydayTropicalTheme.monoRegular(context)
                        setTextColor(Color.parseColor(pal.textSecondary))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            rightMargin = dp(6)
                        }
                    })
                    metaRow.addView(ScheduleTasksComponents.createStatusPill(context, pal, entry.statusLabel, entry.tone))
                    contentCol.addView(metaRow)

                    // Title + Points
                    val titleRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(2) }
                    }
                    titleRow.addView(TextView(context).apply {
                        text = entry.title
                        textSize = 14.5f
                        typeface = EverydayTropicalTheme.sansBold(context)
                        setTextColor(Color.parseColor(pal.textPrimary))
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    if (entry.pointsLabel.isNotBlank()) {
                        titleRow.addView(TextView(context).apply {
                            text = entry.pointsLabel
                            tag = "telemetry_type"
                            textSize = 11.5f
                            typeface = EverydayTropicalTheme.monoBold(context)
                            setTextColor(ScheduleTasksComponents.toneColor(pal, entry.tone))
                            setPadding(dp(8), 0, 0, 0)
                        })
                    }
                    contentCol.addView(titleRow)

                    // Short description
                    if (entry.shortDescription.isNotBlank()) {
                        contentCol.addView(TextView(context).apply {
                            text = entry.shortDescription
                            textSize = 12f
                            typeface = EverydayTropicalTheme.sansRegular(context)
                            setTextColor(Color.parseColor(pal.textSecondary))
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(6) }
                        })
                    }

                    // Action links row: optional primary action + View Details
                    val linksRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    }
                    if (!entry.primaryActionLabel.isNullOrBlank()) {
                        linksRow.addView(TextView(context).apply {
                            text = entry.primaryActionLabel
                            tag = "tropical_preserve_color"
                            textSize = 12f
                            typeface = EverydayTropicalTheme.sansBold(context)
                            setTextColor(Color.parseColor(if (pal.isLight) pal.green else pal.accentGold))
                            minHeight = dp(36)
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(4), dp(14), dp(4))
                            isClickable = true
                            isFocusable = true
                            contentDescription = "${entry.primaryActionLabel} for ${entry.title}"
                            setOnClickListener { triggerEntryPrimaryAction(entry) }
                        })
                    }
                    if (entry.canViewWorkoutAnalysis && entry.rawActivity != null) {
                        linksRow.addView(TextView(context).apply {
                            text = "Workout Analysis"
                            textSize = 12f
                            typeface = EverydayTropicalTheme.sansBold(context)
                            setTextColor(Color.parseColor(pal.teal))
                            minHeight = dp(36)
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(4), dp(14), dp(4))
                            isClickable = true
                            isFocusable = true
                            setOnClickListener { callbacks.onViewWorkoutAnalysis(entry.rawActivity) }
                        })
                    }
                    linksRow.addView(TextView(context).apply {
                        text = "View Details"
                        textSize = 12f
                        typeface = EverydayTropicalTheme.sansBold(context)
                        setTextColor(Color.parseColor(pal.textSecondary))
                        minHeight = dp(36)
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(4), dp(8), dp(4))
                        isClickable = true
                        isFocusable = true
                        contentDescription = "View details for ${entry.title}"
                        setOnClickListener {
                            ScheduleTasksComponents.showTimelineDetailsDialog(
                                context = context,
                                entry = entry,
                                onPrimaryAction = if (!entry.primaryActionLabel.isNullOrBlank()) {
                                    { triggerEntryPrimaryAction(entry) }
                                } else null,
                                onSecondaryAction = if (entry.canViewWorkoutAnalysis && entry.rawActivity != null) {
                                    { callbacks.onViewWorkoutAnalysis(entry.rawActivity) }
                                } else null
                            )
                        }
                    })
                    contentCol.addView(linksRow)
                    row.addView(contentCol)
                    timelineContainer.addView(row)
                }
            }
        }

        renderFilters()
        renderTimeline()

        // Optional Skip Gym secondary control when active gym slot is eligible
        if (snapshot.canSkipGym && !snapshot.gymSkipActivityId.isNullOrBlank()) {
            val skipBtn = ScheduleTasksComponents.createSecondaryActionButton(
                context = context,
                palette = pal,
                label = if (snapshot.gymSkipPending) "Gym skip requested · Pending sync" else "Skip Gym (configured penalty)",
                tone = ScheduleTasksState.StatusTone.ERROR
            ) {
                callbacks.onSkipGym(snapshot.gymSkipActivityId)
            }.apply {
                isEnabled = !snapshot.gymSkipPending
                alpha = if (snapshot.gymSkipPending) 0.6f else 1f
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
            wrapper.addView(skipBtn)
        }

        return wrapper
    }

    private fun buildQuickBookingSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        booking: ScheduleTasksState.QuickBookingSummary,
        isCompact: Boolean,
        callbacks: Callbacks
    ): View {
        fun dp(v: Int) = ScheduleTasksComponents.dp(context, v)
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "section_quick_booking"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val totalActive = booking.examCount + booking.movieCount + booking.travelCount + booking.emergencyTravelCount
        wrapper.addView(ScheduleTasksComponents.createSectionHeading(
            context = context,
            palette = pal,
            eyebrow = "PREBOOKING & EXEMPTIONS",
            title = "Quick Booking",
            trailingText = if (totalActive > 0) "$totalActive active" else null
        ))

        data class BookingTileSpec(
            val icon: ScheduleTasksComponents.PlannerIcon,
            val title: String,
            val subtitle: String,
            val count: Int,
            val tone: ScheduleTasksState.StatusTone,
            val onClick: () -> Unit
        )

        val tiles = listOf(
            BookingTileSpec(
                ScheduleTasksComponents.PlannerIcon.GRADUATION,
                "College & Exam",
                "Attendance · Exams · Interviews · Official events · One unified workflow",
                booking.examCount,
                ScheduleTasksState.StatusTone.INFO,
                callbacks.onQuickBookCollegeExam
            ),
            BookingTileSpec(
                ScheduleTasksComponents.PlannerIcon.FILM,
                "Movie Prebooking",
                "Showtimes · Tickets · Supporting evidence",
                booking.movieCount,
                ScheduleTasksState.StatusTone.GOLD,
                callbacks.onQuickBookMovie
            ),
            BookingTileSpec(
                ScheduleTasksComponents.PlannerIcon.COMPASS,
                "Travel Booking",
                "Scheduled travel · Emergency travel · Journey details",
                booking.travelCount + booking.emergencyTravelCount,
                ScheduleTasksState.StatusTone.SUCCESS,
                {
                    android.app.AlertDialog.Builder(context)
                        .setTitle("Travel Booking")
                        .setItems(arrayOf("Planned Journey (Document Prebooking)", "Emergency Travel Request")) { _, which ->
                            if (which == 0) callbacks.onQuickBookTravel() else callbacks.onQuickBookEmergencyTravel()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            )
        )

        val columns = if (isCompact) 1 else 2
        tiles.chunked(columns).forEachIndexed { rowIdx, pair ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            pair.forEachIndexed { colIdx, tile ->
                val tileView = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(68)
                    background = ScheduleTasksComponents.createPlannerSurface(context, pal, radiusDp = 16)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    isClickable = true
                    isFocusable = true
                    contentDescription = "${tile.title}: ${tile.subtitle}"
                    setOnClickListener { tile.onClick() }
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx == 0 && pair.size > 1) rightMargin = dp(8)
                    }
                }
                val iconTint = ScheduleTasksComponents.toneColor(pal, tile.tone)
                val iconCircle = FrameLayout(context).apply {
                    background = ScheduleTasksComponents.roundedBg(
                        context,
                        ScheduleTasksComponents.withAlpha(ScheduleTasksComponents.toneSoftBg(pal, tile.tone), 0.9f),
                        12
                    )
                    layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { rightMargin = dp(10) }
                    addView(ScheduleTasksComponents.PlannerIconView(context, tile.icon, iconTint).apply {
                        layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
                    })
                }
                tileView.addView(iconCircle)

                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                textCol.addView(TextView(context).apply {
                    text = if (tile.count > 0) "${tile.title} (${tile.count})" else tile.title
                    textSize = 13.5f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(pal.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                textCol.addView(TextView(context).apply {
                    text = tile.subtitle
                    textSize = 11f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(pal.textSecondary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                tileView.addView(textCol)
                row.addView(tileView)
            }
            wrapper.addView(row)
        }

        // Compact active bookings & college attendance links container (only when populated or college deadline present)
        if (booking.upcomingChips.isNotEmpty() || !booking.collegeDeadlineText.isNullOrBlank()) {
            val detailsBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = ScheduleTasksComponents.createPlannerSurface(context, pal, radiusDp = 16)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            if (!booking.collegeDeadlineText.isNullOrBlank()) {
                val deadlineRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                deadlineRow.addView(TextView(context).apply {
                    text = booking.collegeDeadlineText
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(if (booking.collegeDeadlineExpired) pal.amber else pal.green))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                deadlineRow.addView(TextView(context).apply {
                    text = "Submit Evidence"
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(pal.accentGoldText))
                    minHeight = dp(36)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(4), 0, dp(4))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { callbacks.onOpenCollegeEvidence() }
                })
                detailsBox.addView(deadlineRow)
            }

            booking.upcomingChips.forEachIndexed { idx, chip ->
                if (idx > 0 || !booking.collegeDeadlineText.isNullOrBlank()) {
                    detailsBox.addView(ScheduleTasksComponents.createHairlineDivider(context, pal, verticalMarginDp = 8))
                }
                val chipRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(40)
                    isClickable = chip.rawMovieJson != null
                    isFocusable = chip.rawMovieJson != null
                    if (chip.rawMovieJson != null) {
                        setOnClickListener { callbacks.onOpenMovieBookingDetails(chip.rawMovieJson) }
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                val infoCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(8)
                    }
                }
                infoCol.addView(TextView(context).apply {
                    text = chip.title
                    textSize = 13f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(pal.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                infoCol.addView(TextView(context).apply {
                    text = chip.subtitle
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(pal.textSecondary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                chipRow.addView(infoCol)
                chipRow.addView(ScheduleTasksComponents.createStatusPill(context, pal, chip.statusLabel, chip.tone))
                detailsBox.addView(chipRow)
            }

            // Secondary quiet links for Retrospective Claim / Official Event
            detailsBox.addView(ScheduleTasksComponents.createHairlineDivider(context, pal, verticalMarginDp = 8))
            val auxRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            auxRow.addView(TextView(context).apply {
                text = "Past College Claim"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(pal.textSecondary))
                minHeight = dp(36)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), dp(16), dp(4))
                isClickable = true
                isFocusable = true
                setOnClickListener { callbacks.onOpenRetrospectiveClaim() }
            })
            auxRow.addView(TextView(context).apply {
                text = if (booking.officialEventCount > 0) "Official Events (${booking.officialEventCount})" else "Official Event"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(pal.textSecondary))
                minHeight = dp(36)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), dp(8), dp(4))
                isClickable = true
                isFocusable = true
                setOnClickListener { callbacks.onQuickBookOfficialEvent() }
            })
            detailsBox.addView(auxRow)
            wrapper.addView(detailsBox)
        }

        return wrapper
    }

    private fun buildHistorySection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        groups: List<ScheduleTasksState.HistoryGroupItem>,
        rawCount: Int,
        callbacks: Callbacks
    ): View {
        fun dp(v: Int) = ScheduleTasksComponents.dp(context, v)
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "section_activity_history"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        wrapper.addView(ScheduleTasksComponents.createSectionHeading(
            context = context,
            palette = pal,
            eyebrow = "SCORE & POLICY LEDGER",
            title = "Activity & Violation History",
            trailingText = if (rawCount > 0) "$rawCount records" else null
        ))

        val listBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ScheduleTasksComponents.createPlannerSurface(context, pal, radiusDp = 18)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        if (groups.isEmpty()) {
            listBox.addView(TextView(context).apply {
                text = "No activity or violation records today"
                textSize = 13.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(pal.textPrimary))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(3) }
            })
            listBox.addView(TextView(context).apply {
                text = "Verified submissions, bonuses, and policy detections will appear here with full audit details."
                textSize = 12f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textSecondary))
            })
        } else {
            groups.forEachIndexed { idx, group ->
                if (idx > 0) {
                    listBox.addView(ScheduleTasksComponents.createHairlineDivider(context, pal, verticalMarginDp = 10))
                }

                val itemBlock = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                val expandedPanel = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    setPadding(dp(12), dp(8), dp(4), dp(4))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                // Populate every individual occurrence + technical audit metadata inside expandedPanel
                group.entries.forEachIndexed { entryIdx, item ->
                    if (entryIdx > 0) {
                        expandedPanel.addView(ScheduleTasksComponents.createHairlineDivider(context, pal, verticalMarginDp = 6))
                    }
                    val occRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    }
                    occRow.addView(TextView(context).apply {
                        text = item.timestampLabel
                        tag = "telemetry_type"
                        textSize = 11f
                        typeface = EverydayTropicalTheme.monoRegular(context)
                        setTextColor(Color.parseColor(pal.textSecondary))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    occRow.addView(TextView(context).apply {
                        text = "${if (item.pointsImpact > 0) "+" else ""}${item.pointsImpact} pts"
                        tag = "telemetry_type"
                        textSize = 11.5f
                        typeface = EverydayTropicalTheme.monoBold(context)
                        setTextColor(ScheduleTasksComponents.toneColor(pal, item.tone))
                    })
                    expandedPanel.addView(occRow)

                    if (item.description.isNotBlank() && item.description != group.readableTitle) {
                        expandedPanel.addView(TextView(context).apply {
                            text = item.description
                            textSize = 11.5f
                            typeface = EverydayTropicalTheme.sansRegular(context)
                            setTextColor(Color.parseColor(pal.textPrimary))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = dp(2) }
                        })
                    }

                    // Technical details preserving raw event_type & backend recordId
                    expandedPanel.addView(TextView(context).apply {
                        text = "Technical: ${item.rawEventType} · ID ${item.recordId}"
                        tag = "telemetry_type"
                        textSize = 10.5f
                        typeface = EverydayTropicalTheme.monoRegular(context)
                        setTextColor(Color.parseColor(pal.textDim))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(2) }
                    })

                    if (item.rawEventJson != null) {
                        expandedPanel.addView(TextView(context).apply {
                            text = "Open Full Audit"
                            textSize = 11.5f
                            typeface = EverydayTropicalTheme.sansBold(context)
                            setTextColor(Color.parseColor(pal.accentGoldText))
                            minHeight = dp(32)
                            gravity = Gravity.CENTER_VERTICAL
                            isClickable = true
                            isFocusable = true
                            setOnClickListener { callbacks.onOpenEventAudit(item.rawEventJson) }
                        })
                    }
                }

                // Header summary row (tap to expand/collapse technical & individual entries)
                val summaryRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48)
                    isClickable = true
                    isFocusable = true
                    contentDescription = "${group.readableTitle}, ${group.count} occurrences, tap to expand details"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                // Subtle vertical tone bar
                summaryRow.addView(View(context).apply {
                    background = ScheduleTasksComponents.roundedBg(
                        context,
                        ScheduleTasksComponents.toneColor(pal, group.tone),
                        4
                    )
                    layoutParams = LinearLayout.LayoutParams(dp(3), dp(34)).apply { rightMargin = dp(10) }
                })

                val infoCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(8)
                    }
                }
                val titleText = if (group.count > 1) "${group.readableTitle} (×${group.count})" else group.readableTitle
                infoCol.addView(TextView(context).apply {
                    text = titleText
                    textSize = 13.5f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(pal.textPrimary))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })

                val expandHint = TextView(context).apply {
                    text = "${group.latestTimestampLabel} · ${group.statusLabel} · Details"
                    textSize = 11f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(pal.textSecondary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                infoCol.addView(expandHint)
                summaryRow.addView(infoCol)

                val ptsStr = if (group.totalPointsImpact > 0) "+${group.totalPointsImpact} pts" else "${group.totalPointsImpact} pts"
                summaryRow.addView(TextView(context).apply {
                    text = ptsStr
                    tag = "telemetry_type"
                    textSize = 13f
                    typeface = EverydayTropicalTheme.monoBold(context)
                    setTextColor(ScheduleTasksComponents.toneColor(pal, group.tone))
                })

                summaryRow.setOnClickListener {
                    val willShow = expandedPanel.visibility != View.VISIBLE
                    expandedPanel.visibility = if (willShow) View.VISIBLE else View.GONE
                    expandHint.text = if (willShow) {
                        "${group.latestTimestampLabel} · ${group.statusLabel} · Hide details"
                    } else {
                        "${group.latestTimestampLabel} · ${group.statusLabel} · Details"
                    }
                }

                itemBlock.addView(summaryRow)
                itemBlock.addView(expandedPanel)
                listBox.addView(itemBlock)
            }
        }

        wrapper.addView(listBox)
        return wrapper
    }

    private fun buildCollegeCheckpointSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        cpSnap: CollegeCheckpointManager.CollegeSessionUiSnapshot,
        callbacks: Callbacks
    ): View {
        fun dp(v: Int) = ScheduleTasksComponents.dp(context, v)
        val isPaused = cpSnap.statusLabel == CollegeCheckpointManager.STATUS_PAUSED_GPS_SUSPENDED
        val isActive = cpSnap.statusLabel == CollegeCheckpointManager.STATUS_ACTIVE && cpSnap.currentCheckpoint != null
        val tone = when {
            isActive -> ScheduleTasksState.StatusTone.SUCCESS
            isPaused -> ScheduleTasksState.StatusTone.WARNING
            else -> ScheduleTasksState.StatusTone.NEUTRAL
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "section_college_checkpoints"
            background = ScheduleTasksComponents.createPlannerSurface(
                context,
                pal,
                radiusDp = 18,
                accentBorderColor = if (isActive) Color.parseColor(pal.green) else null
            )
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) }
        }
        titleCol.addView(TextView(context).apply {
            text = "COLLEGE HOURLY CHECKPOINTS"
            textSize = 11f
            letterSpacing = 0.07f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.green))
        })
        titleCol.addView(TextView(context).apply {
            text = cpSnap.placeName.ifBlank { "Registered College" }
            textSize = 15.5f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        head.addView(titleCol)
        head.addView(
            ScheduleTasksComponents.createStatusPill(
                context,
                pal,
                cpSnap.statusLabel.replace('_', ' '),
                tone
            )
        )
        card.addView(head)

        val intervalText = cpSnap.currentCheckpoint?.let { "Interval #${it.checkpointIndex}" }
            ?: "Session ${cpSnap.statusLabel.lowercase(Locale.US)}"
        val missedSuffix = if (cpSnap.missedCount > 0) " · ${cpSnap.missedCount} missed" else ""
        card.addView(TextView(context).apply {
            text = "$intervalText · Next due: ${cpSnap.formattedCountdown}\nCompleted: ${cpSnap.completedCount}$missedSuffix · Evidence: ${cpSnap.pendingEvidenceState}"
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setLineSpacing(dp(2).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = if (isActive) dp(10) else 0 }
        })

        if (isActive) {
            card.addView(
                ScheduleTasksComponents.createPrimaryActionButton(
                    context = context,
                    palette = pal,
                    label = "Submit Checkpoint",
                    urgent = false
                ) {
                    callbacks.onSubmitCollegeCheckpoint(cpSnap)
                }.apply {
                    tag = "tasks_submit_college_checkpoint_btn"
                }
            )
        }
        return card
    }
}
