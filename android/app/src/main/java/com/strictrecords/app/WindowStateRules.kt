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
    const val WAKEUP_END_HOLIDAY_MINUTES = 540  // 09:00 AM
    const val WAKEUP_END_COLLEGE_MINUTES = 660  // 11:00 AM

    fun wakeUpEndMinuteOfDay(isCollegeDay: Boolean): Int =
        if (isCollegeDay) WAKEUP_END_COLLEGE_MINUTES else WAKEUP_END_HOLIDAY_MINUTES

    fun wakeUpWindowOpen(minuteOfDay: Int, isCollegeDay: Boolean = false): Boolean =
        minuteOfDay in WAKEUP_START_MINUTES until wakeUpEndMinuteOfDay(isCollegeDay)

    fun wakeUpEndLabel12h(isCollegeDay: Boolean): String =
        if (isCollegeDay) "11:00 AM" else "09:00 AM"

    fun wakeUpWindowLabel12h(isCollegeDay: Boolean): String =
        "07:00 AM – ${wakeUpEndLabel12h(isCollegeDay)}"

    fun wakeUpWindowShortRange(isCollegeDay: Boolean): String =
        if (isCollegeDay) "7:00 AM–11:00 AM" else "7:00 AM–9:00 AM"
}
