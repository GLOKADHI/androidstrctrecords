@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

/** Matches backend window_state.py without awarding attendance or points. */
object WindowStateRules {
    private val preservedTerminalSubmissions = setOf(
        "SUBMITTED", "VALIDATING", "AI_PROVISIONAL", "VERIFIED",
        "COMPLETED", "REJECTED", "REJECTED_LATE", "PENDING_SYNC",
        "SKIPPED", "EXCUSED", "CANCELLED"
    )
    fun state(saved: String, nowMs: Long, startMs: Long, endMs: Long, eligible: Boolean = true): String = when {
        saved in preservedTerminalSubmissions -> saved
        startMs == Long.MIN_VALUE || endMs <= startMs -> "INVALID_WINDOW"
        nowMs >= endMs -> if (eligible) "MISSED" else "EXPIRED"
        nowMs >= startMs -> "OPEN"
        else -> "UPCOMING"
    }
    const val WAKEUP_START_MINUTES = 420        // 07:00 AM
    const val WAKEUP_END_MINUTES = 660          // 11:00 AM (inclusive)
    const val WAKEUP_END_HOLIDAY_MINUTES = 660  // Unified 11:00 AM cutoff
    const val WAKEUP_END_COLLEGE_MINUTES = 660  // Unified 11:00 AM cutoff

    fun wakeUpEndMinuteOfDay(isCollegeDay: Boolean = false): Int = WAKEUP_END_MINUTES

    fun wakeUpWindowOpen(minuteOfDay: Int, isCollegeDay: Boolean = false): Boolean =
        minuteOfDay in WAKEUP_START_MINUTES..WAKEUP_END_MINUTES

    fun wakeUpEndLabel12h(isCollegeDay: Boolean = false): String = "11:00 AM"

    fun wakeUpWindowLabel12h(isCollegeDay: Boolean = false): String =
        "07:00 AM – 11:00 AM"

    fun wakeUpWindowShortRange(isCollegeDay: Boolean = false): String =
        "7:00 AM–11:00 AM"
}
