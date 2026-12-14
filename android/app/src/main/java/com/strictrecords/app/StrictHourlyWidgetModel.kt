@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

enum class HourlyWidgetState {
    UPCOMING,
    OPEN_NOW,
    VERIFIED,
    MISSED,
    ALL_CLOSED
}

data class StrictHourlyWidgetData(
    val state: HourlyWidgetState,
    val activityId: String?,
    val title: String,
    val slotDisplay: String,
    val windowOpenMs: Long,
    val windowCloseMs: Long,
    val countdownTargetMs: Long,
    val countdownPrefix: String,
    val proofStatusText: String,
    val badgeText: String,
    val badgeColor: String,
    val nextActivityText: String?,
    val deadlineText: String,
    val progressPercent: Int,
    val isPendingSync: Boolean,
    val hasActiveWindow: Boolean
)

object StrictHourlyWidgetRepository {
    const val DEFAULT_ZONE = "Asia/Kolkata"

    fun load(context: Context): StrictHourlyWidgetData {
        return try {
            val db = StrictRecordsLocalDb.getInstance(context)
            val today = db.nowDate()
            val nowMs = db.authoritativeNowMs()
            val allHourly = db.getDailyActivities(today).filter {
                it.type == "HOURLY" && it.status !in listOf("EXCUSED", "CANCELLED")
            }

            if (allHourly.isEmpty()) {
                return emptyState()
            }

            // Find current open hourly slot (if any)
            val openAct = allHourly.firstOrNull { act ->
                val s = db.parseIsoToMs(act.windowStart)
                val e = db.parseIsoToMs(act.windowEnd)
                nowMs in s until e
            }

            // Otherwise find next upcoming hourly slot
            val upcomingAct = if (openAct == null) {
                allHourly.firstOrNull { act ->
                    val s = db.parseIsoToMs(act.windowStart)
                    nowMs < s
                }
            } else null

            // Otherwise last activity of day
            val targetAct = openAct ?: upcomingAct ?: allHourly.lastOrNull()
            if (targetAct == null) {
                return emptyState()
            }

            val wStartMs = db.parseIsoToMs(targetAct.windowStart)
            val wEndMs = db.parseIsoToMs(targetAct.windowEnd)
            val slotStartMs = (wEndMs - 3600_000L).coerceAtLeast(0L)

            val openFormatted = ScheduleClock.display(wStartMs, DEFAULT_ZONE, "h:mm a")
            val closeFormatted = ScheduleClock.display(wEndMs, DEFAULT_ZONE, "h:mm a")
            val slotStartFormatted = ScheduleClock.display(slotStartMs, DEFAULT_ZONE, "h:mm a")
            val slotDisplay = "$slotStartFormatted – $closeFormatted"

            val actDetails = runCatching { JSONObject(targetAct.detailsJson) }.getOrDefault(JSONObject())
            val isSubmittedOrVerified = targetAct.status in listOf("SUBMITTED", "VALIDATING", "VERIFIED", "APPROVED", "COMPLETED") ||
                actDetails.optString("submission_id").isNotBlank() ||
                actDetails.optString("validation_status") in listOf("APPROVED", "VERIFIED")

            val isExplicitlyRejected = targetAct.status in listOf("REJECTED", "REJECTED_LATE") ||
                actDetails.optString("validation_status") == "REJECTED"

            val isPendingSync = try {
                db.readableDatabase.rawQuery(
                    "SELECT 1 FROM sync_events_queue WHERE sync_status = 'PENDING' LIMIT 1", null
                ).use { it.moveToFirst() }
            } catch (_: Exception) { false }

            // Find next activity for the expanded widget
            val nextAct = allHourly.firstOrNull { db.parseIsoToMs(it.windowStart) > wStartMs }
            val nextActivityText = if (nextAct != null) {
                val nEnd = db.parseIsoToMs(nextAct.windowEnd)
                val nStart = nEnd - 3600_000L
                val nStartFmt = ScheduleClock.display(nStart, DEFAULT_ZONE, "h:mm a")
                val nEndFmt = ScheduleClock.display(nEnd, DEFAULT_ZONE, "h:mm a")
                "Next: $nStartFmt – $nEndFmt Hourly Check"
            } else {
                "Next: No further hourly checks today"
            }

            // Slot progress percentage (0..100)
            val progressPercent = if (wEndMs > slotStartMs) {
                (((nowMs - slotStartMs).toDouble() / (wEndMs - slotStartMs).toDouble()) * 100).toInt().coerceIn(0, 100)
            } else 0

            when {
                // 1. Proof window is actively open
                nowMs in wStartMs until wEndMs -> {
                    if (isSubmittedOrVerified) {
                        StrictHourlyWidgetData(
                            state = HourlyWidgetState.VERIFIED,
                            activityId = targetAct.activityId,
                            title = "Hourly Discipline Check",
                            slotDisplay = slotDisplay,
                            windowOpenMs = wStartMs,
                            windowCloseMs = wEndMs,
                            countdownTargetMs = 0L,
                            countdownPrefix = "",
                            proofStatusText = "Proof submitted for this hour (+8 pts)",
                            badgeText = "✓ VERIFIED",
                            badgeColor = "#22C55E",
                            nextActivityText = nextActivityText,
                            deadlineText = "Deadline: $closeFormatted",
                            progressPercent = progressPercent,
                            isPendingSync = isPendingSync,
                            hasActiveWindow = false
                        )
                    } else {
                        StrictHourlyWidgetData(
                            state = HourlyWidgetState.OPEN_NOW,
                            activityId = targetAct.activityId,
                            title = "Hourly Discipline Check",
                            slotDisplay = slotDisplay,
                            windowOpenMs = wStartMs,
                            windowCloseMs = wEndMs,
                            countdownTargetMs = wEndMs,
                            countdownPrefix = "CLOSES IN",
                            proofStatusText = "Proof window open now · Closes at $closeFormatted",
                            badgeText = "PROOF WINDOW OPEN",
                            badgeColor = "#00E5FF",
                            nextActivityText = nextActivityText,
                            deadlineText = "Deadline: $closeFormatted",
                            progressPercent = progressPercent,
                            isPendingSync = isPendingSync,
                            hasActiveWindow = true
                        )
                    }
                }

                // 2. Window is upcoming in the future
                nowMs < wStartMs -> {
                    StrictHourlyWidgetData(
                        state = HourlyWidgetState.UPCOMING,
                        activityId = targetAct.activityId,
                        title = "Hourly Discipline Check",
                        slotDisplay = slotDisplay,
                        windowOpenMs = wStartMs,
                        windowCloseMs = wEndMs,
                        countdownTargetMs = wStartMs,
                        countdownPrefix = "OPENS IN",
                        proofStatusText = "Proof window opens at $openFormatted",
                        badgeText = "NEXT HOURLY CHECK",
                        badgeColor = "#38BDF8",
                        nextActivityText = nextActivityText,
                        deadlineText = "Deadline: $closeFormatted",
                        progressPercent = progressPercent,
                        isPendingSync = isPendingSync,
                        hasActiveWindow = false
                    )
                }

                // 3. Past window: Submitted/Verified
                isSubmittedOrVerified -> {
                    StrictHourlyWidgetData(
                        state = HourlyWidgetState.VERIFIED,
                        activityId = targetAct.activityId,
                        title = "Hourly Discipline Check",
                        slotDisplay = slotDisplay,
                        windowOpenMs = wStartMs,
                        windowCloseMs = wEndMs,
                        countdownTargetMs = 0L,
                        countdownPrefix = "",
                        proofStatusText = "Check completed & verified (+8 pts)",
                        badgeText = "✓ VERIFIED",
                        badgeColor = "#22C55E",
                        nextActivityText = nextActivityText,
                        deadlineText = "Completed at $closeFormatted",
                        progressPercent = 100,
                        isPendingSync = isPendingSync,
                        hasActiveWindow = false
                    )
                }

                // 4. Past window: Missed or Rejected
                else -> {
                    val isAllPassed = upcomingAct == null && openAct == null
                    if (isAllPassed) {
                        StrictHourlyWidgetData(
                            state = HourlyWidgetState.ALL_CLOSED,
                            activityId = targetAct.activityId,
                            title = "Hourly Discipline Check",
                            slotDisplay = "Completed for today",
                            windowOpenMs = wStartMs,
                            windowCloseMs = wEndMs,
                            countdownTargetMs = 0L,
                            countdownPrefix = "",
                            proofStatusText = "No further hourly checks today",
                            badgeText = "DAY COMPLETE",
                            badgeColor = "#38BDF8",
                            nextActivityText = "All routines completed",
                            deadlineText = "All windows closed",
                            progressPercent = 100,
                            isPendingSync = isPendingSync,
                            hasActiveWindow = false
                        )
                    } else {
                        StrictHourlyWidgetData(
                            state = HourlyWidgetState.MISSED,
                            activityId = targetAct.activityId,
                            title = "Hourly Discipline Check",
                            slotDisplay = slotDisplay,
                            windowOpenMs = wStartMs,
                            windowCloseMs = wEndMs,
                            countdownTargetMs = 0L,
                            countdownPrefix = "",
                            proofStatusText = "Window closed at $closeFormatted · Missed",
                            badgeText = "CHECK MISSED",
                            badgeColor = "#EF4444",
                            nextActivityText = nextActivityText,
                            deadlineText = "Closed at $closeFormatted",
                            progressPercent = 100,
                            isPendingSync = isPendingSync,
                            hasActiveWindow = false
                        )
                    }
                }
            }
        } catch (e: Exception) {
            emptyState()
        }
    }

    private fun emptyState(): StrictHourlyWidgetData {
        return StrictHourlyWidgetData(
            state = HourlyWidgetState.ALL_CLOSED,
            activityId = null,
            title = "Hourly Discipline Check",
            slotDisplay = "No Active Schedule",
            windowOpenMs = 0L,
            windowCloseMs = 0L,
            countdownTargetMs = 0L,
            countdownPrefix = "",
            proofStatusText = "Open StrictRoutines to review schedule",
            badgeText = "NO SCHEDULE",
            badgeColor = "#64748B",
            nextActivityText = null,
            deadlineText = "Schedule unavailable",
            progressPercent = 0,
            isPendingSync = false,
            hasActiveWindow = false
        )
    }
}
