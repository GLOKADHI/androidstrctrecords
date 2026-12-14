@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/** A presentation snapshot of an existing activity window, never a new schedule. */
internal data class ReminderSchedule(
    val activityName: String,
    val startMs: Long,
    val endMs: Long,
    val timeZoneId: String? = null
)

/**
 * Read-only reminder text and progress derived from the caller's authoritative clock.
 * Display expiry is deliberately absent: the original hosts still own dismissal.
 */
internal data class ReminderUiState(
    val activityName: String,
    val headerSubtitle: String,
    val timingPrefix: String,
    val remainingLabel: String,
    val countdownLabel: String,
    val scheduleLabel: String,
    val progress: Int,
    val phase: Phase
) {
    enum class Phase { UPCOMING, OPEN, ENDED, UNKNOWN }

    companion object {
        private const val DEFAULT_OPENING_DURATION_MS = 60_000L
        private const val DEFAULT_MESSAGE = "A scheduled activity needs your attention."

        fun from(
            schedule: ReminderSchedule?,
            nowMs: Long,
            openingDurationMs: Long = DEFAULT_OPENING_DURATION_MS,
            fallbackMessage: String = DEFAULT_MESSAGE,
            locale: Locale = Locale.getDefault(),
            timeZone: TimeZone = TimeZone.getTimeZone(schedule?.timeZoneId ?: TimeZone.getDefault().id)
        ): ReminderUiState {
            if (schedule == null || schedule.activityName.isBlank() || schedule.startMs < 0L ||
                schedule.endMs <= schedule.startMs || nowMs < 0L) {
                return ReminderUiState(
                    activityName = fallbackMessage.trim().ifBlank { DEFAULT_MESSAGE },
                    headerSubtitle = "Scheduled reminder",
                    timingPrefix = "Schedule unavailable",
                    remainingLabel = "Time unavailable",
                    countdownLabel = "—",
                    scheduleLabel = "Schedule unavailable",
                    progress = 0,
                    phase = Phase.UNKNOWN
                )
            }

            val phase = when {
                nowMs < schedule.startMs -> Phase.UPCOMING
                nowMs < schedule.endMs -> Phase.OPEN
                else -> Phase.ENDED
            }
            val remainingMs = when (phase) {
                Phase.UPCOMING -> schedule.startMs - nowMs
                Phase.OPEN -> schedule.endMs - nowMs
                else -> 0L
            }
            // Avoid both early "00:00" and overflow from adding 999 to a large duration.
            val seconds = remainingMs / 1_000L + if (remainingMs % 1_000L == 0L) 0L else 1L
            val remaining = durationLabel(seconds, locale)
            val denominator = when (phase) {
                Phase.UPCOMING -> openingDurationMs.takeIf { it > 0L } ?: DEFAULT_OPENING_DURATION_MS
                Phase.OPEN -> schedule.endMs - schedule.startMs
                else -> 1L
            }
            val progress = ((remainingMs.toDouble() / denominator.toDouble())
                .coerceIn(0.0, 1.0) * 1_000.0).roundToInt()
            val clock = SimpleDateFormat("HH:mm", locale).apply { this.timeZone = timeZone }
            val scheduleLabel = "${clock.format(Date(schedule.startMs))} – ${clock.format(Date(schedule.endMs))}"

            return ReminderUiState(
                activityName = schedule.activityName.trim(),
                headerSubtitle = when (phase) {
                    Phase.UPCOMING -> "Opens in $remaining"
                    Phase.OPEN -> "Open now"
                    Phase.ENDED -> "Window ended"
                    Phase.UNKNOWN -> "Scheduled reminder"
                },
                timingPrefix = when (phase) {
                    Phase.UPCOMING -> "Next activity opens in"
                    Phase.OPEN -> "Activity closes in"
                    Phase.ENDED -> "Activity window ended"
                    Phase.UNKNOWN -> "Schedule unavailable"
                },
                remainingLabel = remaining,
                countdownLabel = if (seconds >= 3_600L) {
                    String.format(locale, "%d:%02d:%02d", seconds / 3_600L, (seconds / 60L) % 60L, seconds % 60L)
                } else {
                    String.format(locale, "%02d:%02d", seconds / 60L, seconds % 60L)
                },
                scheduleLabel = scheduleLabel,
                progress = progress,
                phase = phase
            )
        }

        private fun durationLabel(seconds: Long, locale: Locale): String {
            val numbers = NumberFormat.getIntegerInstance(locale).apply { isGroupingUsed = false }
            val parts = mutableListOf<String>()
            fun add(value: Long, singular: String) {
                if (value > 0L) parts += "${numbers.format(value)} $singular${if (value == 1L) "" else "s"}"
            }
            add(seconds / 3_600L, "hour")
            add((seconds / 60L) % 60L, "minute")
            add(seconds % 60L, "second")
            return parts.joinToString(" ").ifBlank { "${numbers.format(0L)} seconds" }
        }
    }
}
