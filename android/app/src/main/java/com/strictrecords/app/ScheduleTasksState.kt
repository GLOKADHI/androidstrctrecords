@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONObject
import java.util.Locale

/**
 * Pure, testable state models and deterministic logic for the redesigned
 * StrictRecords Schedule & Tasks daily planner screen.
 */
object ScheduleTasksState {

    enum class StatusTone {
        SUCCESS,
        GOLD,
        WARNING,
        ERROR,
        INFO,
        NEUTRAL
    }

    enum class ActivityStatus(val displayLabel: String, val tone: StatusTone) {
        COMPLETED("Completed", StatusTone.SUCCESS),
        PENDING("Pending", StatusTone.GOLD),
        UPCOMING("Upcoming", StatusTone.NEUTRAL),
        EXCUSED("Excused", StatusTone.INFO),
        REJECTED("Rejected", StatusTone.ERROR),
        NEEDS_REVIEW("Needs Review", StatusTone.WARNING),
        MISSED("Missed", StatusTone.ERROR)
    }

    enum class ProtocolFilter(val storageKey: String, val label: String) {
        ALL("ALL", "All"),
        VERIFIED("VERIFIED", "Verified"),
        PENDING("PENDING", "Pending"),
        REJECTED("REJECTED", "Rejected"),
        MISSED("MISSED", "Missed"),
        UPCOMING("UPCOMING", "Upcoming");

        companion object {
            fun fromKey(key: String?): ProtocolFilter =
                entries.firstOrNull { it.storageKey.equals(key, ignoreCase = true) } ?: ALL
        }
    }

    data class OverviewState(
        val dateLabel: String,
        val verifiedScore: Int,
        val provisionalPoints: Int,
        val deductionPoints: Int,
        val dailyProgressPercent: Int,
        val completedCount: Int,
        val totalActionableCount: Int,
        val strictSessionActive: Boolean,
        val strictSessionLabel: String,
        val strictSessionDetail: String,
        val strictSessionId: String,
        val hasUsagePermission: Boolean,
        val windowsConnected: Boolean,
        val windowsStatusLabel: String,
        val windowsPcName: String,
        val windowsConnectionTone: StatusTone,
        val nextScheduledLabel: String,
        val pendingSyncCount: Int = 0,
        val isOffline: Boolean = false,
        val isLoading: Boolean = false,
        val errorMessage: String? = null
    )

    data class NextActionState(
        val hasAction: Boolean,
        val activityId: String?,
        val activityType: String,
        val title: String,
        val scheduledTimeLabel: String,
        val deadlineLabel: String,
        val countdownLabel: String,
        val status: ActivityStatus,
        val statusBadge: String,
        val actionLabel: String?,
        val isUrgent: Boolean,
        val canTriggerAction: Boolean,
        val bindLiveCountdown: Boolean = false,
        val rawActivity: DisciplineScoringRules.ScheduledActivityItem? = null
    )

    data class WakeUpPanelState(
        val scheduledTimeLabel: String,
        val verificationStateLabel: String,
        val tone: StatusTone,
        val isCompleted: Boolean,
        val isSubmittedPending: Boolean,
        val isWindowOpen: Boolean,
        val eyeScanDone: Boolean,
        val eyeScanStatus: String,
        val bluetoothDone: Boolean,
        val bluetoothLabel: String,
        val trackDone: Boolean,
        val trackStatus: String,
        val trackProgressPercent: Int,
        val primaryActionLabel: String
    )

    data class TimelineEntry(
        val activityId: String,
        val type: String,
        val dayPart: String,
        val startTimeLabel: String,
        val endTimeLabel: String,
        val timeRangeLabel: String,
        val sortKey: String,
        val title: String,
        val shortDescription: String,
        val status: ActivityStatus,
        val statusLabel: String,
        val tone: StatusTone,
        val pointsLabel: String,
        val detailLines: List<Pair<String, String>>,
        val primaryActionLabel: String? = null,
        val secondaryActionLabel: String? = null,
        val isExcused: Boolean = false,
        val canSubmit: Boolean = false,
        val canFinishGymEarly: Boolean = false,
        val canViewWorkoutAnalysis: Boolean = false,
        val canEditBath: Boolean = false,
        val isBathUnconfirmed: Boolean = false,
        val isTravel: Boolean = false,
        val rawActivity: DisciplineScoringRules.ScheduledActivityItem? = null
    )

    data class QuickBookingChip(
        val id: String,
        val category: String,
        val title: String,
        val subtitle: String,
        val statusLabel: String,
        val tone: StatusTone,
        val rawMovieJson: JSONObject? = null
    )

    data class QuickBookingSummary(
        val examCount: Int = 0,
        val movieCount: Int = 0,
        val travelCount: Int = 0,
        val emergencyTravelCount: Int = 0,
        val activeExamLabel: String? = null,
        val collegeDeadlineText: String? = null,
        val collegeDeadlineExpired: Boolean = false,
        val upcomingChips: List<QuickBookingChip> = emptyList(),
        val officialEventCount: Int = 0,
        val practiceTestSummary: String? = null
    )

    data class HistoryEventItem(
        val recordId: String,
        val rawEventType: String,
        val readableTitle: String,
        val description: String,
        val timestampLabel: String,
        val pointsImpact: Int,
        val statusLabel: String,
        val tone: StatusTone,
        val technicalDetails: List<Pair<String, String>> = emptyList(),
        val rawEventJson: JSONObject? = null
    )

    data class HistoryGroupItem(
        val groupKey: String,
        val readableTitle: String,
        val rawEventType: String,
        val count: Int,
        val latestTimestampLabel: String,
        val totalPointsImpact: Int,
        val statusLabel: String,
        val tone: StatusTone,
        val entries: List<HistoryEventItem>
    )

    data class ProtocolCounts(
        val total: Int,
        val verified: Int,
        val pending: Int,
        val rejected: Int,
        val missed: Int,
        val upcoming: Int,
        val excused: Int
    )

    data class Snapshot(
        val overview: OverviewState,
        val nextAction: NextActionState,
        val wakeUp: WakeUpPanelState,
        val timeline: List<TimelineEntry>,
        val quickBooking: QuickBookingSummary,
        val historyGroups: List<HistoryGroupItem>,
        val rawHistoryCount: Int,
        val initialFilter: ProtocolFilter = ProtocolFilter.ALL,
        val canSkipGym: Boolean = false,
        val gymSkipPending: Boolean = false,
        val gymSkipActivityId: String? = null,
        val collegeCheckpoint: CollegeCheckpointManager.CollegeSessionUiSnapshot? = null
    )

    /**
     * Converts raw technical event types into clear, human-readable labels.
     * The original [rawType] is always retained inside expandable technical details.
     */
    fun humanizeEventType(rawType: String?): String {
        val norm = rawType.orEmpty().trim().uppercase(Locale.US)
        if (norm.isBlank()) return "Activity record"
        return when (norm) {
            "RESTRICTED_APP_PENALTY", "RESTRICTED_APP_DETECTED", "RESTRICTED_APP_VIOLATION" ->
                "Restricted application detected"
            "APP_RESTRICTION_ENFORCED", "APP_BLOCK_ENFORCED", "APP_BLOCKED" ->
                "Application restriction enforced"
            "MONITORING_INTERRUPTION", "MONITORING_INTERRUPTED", "ACCESSIBILITY_INTERRUPTED",
            "ACCESSIBILITY_DISABLED", "USAGE_ACCESS_REVOKED" ->
                "Monitoring interruption"
            "DEVICE_DISCONNECTED", "WINDOWS_DISCONNECTED", "SESSION_DISCONNECTED" ->
                "Device disconnected"
            "PROOF_APPROVED", "HOURLY_PROOF_APPROVED", "EVIDENCE_APPROVED" ->
                "Activity proof verified"
            "PROOF_REJECTED", "HOURLY_PROOF_REJECTED", "EVIDENCE_REJECTED", "REJECTED_LATE" ->
                "Submission rejected"
            "PROOF_SUBMITTED", "HOURLY_PROOF_SUBMITTED" ->
                "Activity proof submitted"
            "MISSED_CHECKPOINT", "HOURLY_MISSED", "WINDOW_MISSED", "CHECKPOINT_MISSED" ->
                "Missed scheduled activity"
            "WAKEUP_VERIFIED", "WAKE_UP_VERIFIED", "WAKEUP_CAMERA_VERIFIED", "WAKEUP_COMPLETE" ->
                "Wake-up verification completed"
            "WAKEUP_MISSED", "WAKE_UP_MISSED" ->
                "Wake-up verification missed"
            "WAKEUP_TRACK_COMPLETE", "MOTIVATION_TRACK_COMPLETE" ->
                "Morning motivation track completed"
            "GYM_VERIFIED", "GYM_COMPLETED", "WORKOUT_VERIFIED" ->
                "Gym session verified"
            "GYM_SKIPPED", "GYM_PENALTY" ->
                "Gym session skipped"
            "TRAVEL_VERIFIED", "TRAVEL_PROOF_APPROVED" ->
                "Travel verification completed"
            "COLLEGE_ATTENDANCE_VERIFIED", "EXAM_ATTENDANCE_VERIFIED" ->
                "College attendance verified"
            "STRICT_SESSION_VIOLATION", "SESSION_VIOLATION" ->
                "Strict session policy violation"
            "STRICT_SESSION_COMPLETED" ->
                "Strict session completed"
            "WATER_LOGGED", "HYDRATION_VERIFIED" ->
                "Hydration log verified"
            "STREAK_BONUS", "DAILY_BONUS", "ON_TIME_BONUS" ->
                "Consistency bonus awarded"
            else -> {
                norm.split('_', '-', ' ')
                    .filter { it.isNotBlank() }
                    .joinToString(" ") { part ->
                        part.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
                    }
                    .ifBlank { "Activity record" }
            }
        }
    }

    /**
     * Groups repeated identical event types into clean expandable summary items while
     * preserving every individual timestamp, points impact, raw event type, and record ID.
     */
    fun groupHistoryEvents(rawEvents: List<HistoryEventItem>): List<HistoryGroupItem> {
        if (rawEvents.isEmpty()) return emptyList()
        val orderedGroups = LinkedHashMap<String, MutableList<HistoryEventItem>>()
        for (event in rawEvents) {
            val key = event.rawEventType.trim().uppercase(Locale.US).ifBlank { event.readableTitle }
            val bucket = orderedGroups.getOrPut(key) { mutableListOf() }
            bucket.add(event)
        }
        return orderedGroups.map { (key, list) ->
            val first = list.first()
            val totalPts = list.sumOf { it.pointsImpact }
            val groupStatus = when {
                totalPts < 0 -> "Penalty"
                totalPts > 0 -> "Awarded"
                else -> first.statusLabel
            }
            HistoryGroupItem(
                groupKey = key,
                readableTitle = first.readableTitle,
                rawEventType = first.rawEventType,
                count = list.size,
                latestTimestampLabel = first.timestampLabel,
                totalPointsImpact = totalPts,
                statusLabel = groupStatus,
                tone = first.tone,
                entries = list.toList()
            )
        }
    }

    /**
     * Deterministically resolves an authoritative raw activity state into [ActivityStatus].
     * Strictly guarantees excused activities (bath overlap, exam exemption, gym/travel excused)
     * are NEVER classified as [ActivityStatus.MISSED].
     */
    fun resolveActivityStatus(
        rawState: String,
        isExcused: Boolean,
        isBath: Boolean = false,
        hasActualSubmission: Boolean = false
    ): ActivityStatus {
        val state = rawState.trim().uppercase(Locale.US)
        if (isExcused || state == "EXCUSED" || state == "EXCUSED_BY_BATH" || state == "EXCUSED_BY_EXAM") {
            return ActivityStatus.EXCUSED
        }
        if (isBath && state !in setOf("VERIFIED", "APPROVED", "COMPLETED")) {
            return ActivityStatus.EXCUSED
        }
        return when (state) {
            "VERIFIED", "APPROVED", "COMPLETED" -> ActivityStatus.COMPLETED
            "REJECTED", "REJECTED_LATE", "PROVISIONAL_REJECT" -> ActivityStatus.REJECTED
            "ADMIN_REVIEW", "UNDER_REVIEW", "NEEDS_REVIEW", "FLAGGED_FOR_REVIEW", "DUPLICATE_REVIEW", "AI_PROVISIONAL" ->
                ActivityStatus.NEEDS_REVIEW
            "SUBMITTED", "VALIDATING", "AI_REVIEW", "PENDING_SYNC", "OPEN", "SUBMISSION_OPEN", "PROOF_OPENS_SOON" ->
                ActivityStatus.PENDING
            "MISSED", "EXPIRED", "CLOSED", "SKIPPED" ->
                if (hasActualSubmission) ActivityStatus.PENDING else ActivityStatus.MISSED
            "TRAVEL_IN_PROGRESS" -> ActivityStatus.PENDING
            else -> ActivityStatus.UPCOMING
        }
    }

    fun filterTimelineEntries(
        entries: List<TimelineEntry>,
        filter: ProtocolFilter
    ): List<TimelineEntry> {
        return when (filter) {
            ProtocolFilter.ALL -> entries
            ProtocolFilter.VERIFIED -> entries.filter { it.status == ActivityStatus.COMPLETED }
            ProtocolFilter.PENDING -> entries.filter {
                it.status == ActivityStatus.PENDING || it.status == ActivityStatus.NEEDS_REVIEW
            }
            ProtocolFilter.REJECTED -> entries.filter { it.status == ActivityStatus.REJECTED }
            ProtocolFilter.MISSED -> entries.filter {
                it.status == ActivityStatus.MISSED && !it.isExcused
            }
            ProtocolFilter.UPCOMING -> entries.filter {
                it.status == ActivityStatus.UPCOMING || (it.status == ActivityStatus.PENDING && it.canSubmit)
            }
        }
    }

    fun computeProtocolCounts(entries: List<TimelineEntry>): ProtocolCounts {
        val verified = entries.count { it.status == ActivityStatus.COMPLETED }
        val pending = entries.count { it.status == ActivityStatus.PENDING || it.status == ActivityStatus.NEEDS_REVIEW }
        val rejected = entries.count { it.status == ActivityStatus.REJECTED }
        val missed = entries.count { it.status == ActivityStatus.MISSED && !it.isExcused }
        val upcoming = entries.count { it.status == ActivityStatus.UPCOMING }
        val excused = entries.count { it.status == ActivityStatus.EXCUSED || it.isExcused }
        return ProtocolCounts(
            total = entries.size,
            verified = verified,
            pending = pending,
            rejected = rejected,
            missed = missed,
            upcoming = upcoming,
            excused = excused
        )
    }

    fun formatDurationSeconds(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0L)
        val hours = s / 3600L
        val minutes = (s % 3600L) / 60L
        val seconds = s % 60L
        return when {
            hours > 0L -> String.format(Locale.US, "%dh %02dm", hours, minutes)
            minutes > 0L -> String.format(Locale.US, "%dm %02ds", minutes, seconds)
            else -> String.format(Locale.US, "%ds", seconds)
        }
    }

    /**
     * Selects a single authoritative Next Action without emitting competing countdowns.
     * Prioritizes:
     * 1. An actively open countdown window (hourly, wake-up, gym, or travel submission).
     * 2. An open/submittable timeline entry.
     * 3. An incomplete wake-up verification whose window is open.
     * 4. The nearest upcoming scheduled checkpoint.
     */
    fun selectNextAction(
        countdown: DisciplineScoringRules.CountdownState?,
        timeline: List<TimelineEntry>,
        wakeUp: WakeUpPanelState,
        formatTime: (String?) -> String = { it.orEmpty() }
    ): NextActionState {
        // 1. Active open window from scheduling engine
        if (countdown != null && countdown.hasActiveWindow && countdown.state.uppercase(Locale.US) in setOf("OPEN", "WARNING")) {
            val matching = timeline.firstOrNull { it.activityId == countdown.activityId }
            val startStr = formatTime(countdown.windowStart)
            val endStr = formatTime(countdown.windowEnd)
            val isWake = countdown.type.equals("WAKE_UP", ignoreCase = true)
            val actionText = when {
                isWake -> "Start Wake-Up Verification"
                countdown.type.equals("GYM", ignoreCase = true) -> "Submit Gym Proof"
                countdown.type.equals("TRAVEL", ignoreCase = true) -> "Submit Travel Proof"
                else -> "Submit Activity Proof"
            }
            return NextActionState(
                hasAction = true,
                activityId = countdown.activityId,
                activityType = countdown.type ?: "HOURLY",
                title = matching?.title ?: countdown.title?.takeIf { it.isNotBlank() }
                    ?: if (isWake) "Morning Wake-Up Verification" else "Hourly Discipline Check",
                scheduledTimeLabel = matching?.timeRangeLabel ?: listOf(startStr, endStr).filter { it.isNotBlank() }.joinToString(" – "),
                deadlineLabel = if (endStr.isNotBlank()) "Closes at $endStr" else "Submission window open",
                countdownLabel = if (countdown.secondsRemaining > 0L) "${formatDurationSeconds(countdown.secondsRemaining)} remaining" else "Open now",
                status = ActivityStatus.PENDING,
                statusBadge = if (countdown.isWarning) "Closing soon" else "Open now",
                actionLabel = actionText,
                isUrgent = countdown.isWarning,
                canTriggerAction = countdown.submissionEligible || !isWake,
                bindLiveCountdown = true,
                rawActivity = matching?.rawActivity
            )
        }

        // 2. Any open timeline activity ready for submission
        val openEntry = timeline.firstOrNull { it.canSubmit && !it.isExcused && it.status != ActivityStatus.COMPLETED }
        if (openEntry != null) {
            return NextActionState(
                hasAction = true,
                activityId = openEntry.activityId,
                activityType = openEntry.type,
                title = openEntry.title,
                scheduledTimeLabel = openEntry.timeRangeLabel,
                deadlineLabel = if (openEntry.endTimeLabel.isNotBlank()) "Deadline ${openEntry.endTimeLabel}" else "Submission open",
                countdownLabel = "Action ready",
                status = openEntry.status,
                statusBadge = openEntry.statusLabel,
                actionLabel = openEntry.primaryActionLabel ?: "Submit Proof",
                isUrgent = false,
                canTriggerAction = true,
                bindLiveCountdown = countdown != null && countdown.activityId == openEntry.activityId,
                rawActivity = openEntry.rawActivity
            )
        }

        // 3. Open wake-up verification waiting for completion
        if (wakeUp.isWindowOpen && !wakeUp.isCompleted && !wakeUp.isSubmittedPending) {
            return NextActionState(
                hasAction = true,
                activityId = "WAKE_UP",
                activityType = "WAKE_UP",
                title = "Wake-Up Verification",
                scheduledTimeLabel = wakeUp.scheduledTimeLabel,
                deadlineLabel = "Complete 3-step morning check",
                countdownLabel = "Window active",
                status = ActivityStatus.PENDING,
                statusBadge = wakeUp.verificationStateLabel,
                actionLabel = wakeUp.primaryActionLabel,
                isUrgent = false,
                canTriggerAction = true,
                bindLiveCountdown = false
            )
        }

        // 4. Nearest upcoming scheduled activity
        if (countdown != null && countdown.secondsUntilOpen > 0L) {
            val matching = timeline.firstOrNull { it.activityId == countdown.activityId }
            val startStr = formatTime(countdown.windowStart)
            val endStr = formatTime(countdown.windowEnd)
            return NextActionState(
                hasAction = true,
                activityId = countdown.activityId,
                activityType = countdown.type ?: "HOURLY",
                title = matching?.title ?: countdown.title?.takeIf { it.isNotBlank() } ?: "Upcoming Activity",
                scheduledTimeLabel = matching?.timeRangeLabel ?: listOf(startStr, endStr).filter { it.isNotBlank() }.joinToString(" – "),
                deadlineLabel = if (startStr.isNotBlank()) "Opens at $startStr" else "Scheduled next",
                countdownLabel = "Opens in ${formatDurationSeconds(countdown.secondsUntilOpen)}",
                status = ActivityStatus.UPCOMING,
                statusBadge = "Upcoming",
                actionLabel = if (matching != null) "View Details" else null,
                isUrgent = false,
                canTriggerAction = matching != null,
                bindLiveCountdown = true,
                rawActivity = matching?.rawActivity
            )
        }

        val nextUpcoming = timeline.firstOrNull { it.status == ActivityStatus.UPCOMING }
        if (nextUpcoming != null) {
            return NextActionState(
                hasAction = true,
                activityId = nextUpcoming.activityId,
                activityType = nextUpcoming.type,
                title = nextUpcoming.title,
                scheduledTimeLabel = nextUpcoming.timeRangeLabel,
                deadlineLabel = if (nextUpcoming.startTimeLabel.isNotBlank()) "Starts at ${nextUpcoming.startTimeLabel}" else "Scheduled today",
                countdownLabel = "Upcoming",
                status = ActivityStatus.UPCOMING,
                statusBadge = "Upcoming",
                actionLabel = "View Details",
                isUrgent = false,
                canTriggerAction = true,
                bindLiveCountdown = false,
                rawActivity = nextUpcoming.rawActivity
            )
        }

        // 5. All windows completed or no scheduled activities
        return NextActionState(
            hasAction = false,
            activityId = null,
            activityType = "NONE",
            title = if (timeline.isEmpty()) "No scheduled activities today" else "All scheduled windows settled",
            scheduledTimeLabel = if (timeline.isEmpty()) "Add a prebooking or sync your schedule" else "Review completed & pending entries below",
            deadlineLabel = "",
            countdownLabel = "",
            status = if (timeline.isEmpty()) ActivityStatus.UPCOMING else ActivityStatus.COMPLETED,
            statusBadge = if (timeline.isEmpty()) "Clear" else "Settled",
            actionLabel = null,
            isUrgent = false,
            canTriggerAction = false,
            bindLiveCountdown = false
        )
    }
}
