@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Authoritative Wake-Up Reward Window Policy (Asia/Kolkata):
 * - <= 9:00 AM: +15 points
 * - 9:01 AM to 10:00 AM: +10 points
 * - 10:01 AM to 11:00 AM: +5 points
 * - After 11:00 AM: 0 points ("Wake-Up Reward Window Closed")
 *
 * Positive-only: never deducts negative points for late or missed wake-ups.
 * Awards at most one reward per calendar day using the verified completion timestamp.
 */
object WakeUpRewardPolicy {
    val DEFAULT_TIMEZONE: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")
    const val WINDOW_CLOSED_LABEL = "Wake-Up Reward Window Closed"

    enum class RewardTier(val points: Int, val label: String) {
        BEFORE_OR_AT_9AM(15, "Early Wake-Up (≤ 9:00 AM · +15 pts)"),
        UNTIL_10AM(10, "On-Time Wake-Up (9:01–10:00 AM · +10 pts)"),
        UNTIL_11AM(5, "Extended Wake-Up (10:01–11:00 AM · +5 pts)"),
        WINDOW_CLOSED(0, WINDOW_CLOSED_LABEL)
    }

    data class WakeUpRewardEvaluation(
        val dateIso: String,
        val hour24: Int,
        val minute: Int,
        val tier: RewardTier,
        val pointsAwarded: Int,
        val windowOpen: Boolean,
        val statusLabel: String,
        val idempotencyKey: String
    )

    fun evaluateForLocalTime(
        dateIso: String,
        hour24: Int,
        minute: Int,
        accountId: String = "default"
    ): WakeUpRewardEvaluation {
        val totalMinutes = hour24 * 60 + minute
        val tier = when {
            totalMinutes <= 9 * 60 -> RewardTier.BEFORE_OR_AT_9AM
            totalMinutes <= 10 * 60 -> RewardTier.UNTIL_10AM
            totalMinutes <= 11 * 60 -> RewardTier.UNTIL_11AM
            else -> RewardTier.WINDOW_CLOSED
        }
        val cleanAcc = accountId.trim().ifBlank { "default" }
        return WakeUpRewardEvaluation(
            dateIso = dateIso,
            hour24 = hour24,
            minute = minute,
            tier = tier,
            pointsAwarded = tier.points,
            windowOpen = tier != RewardTier.WINDOW_CLOSED,
            statusLabel = tier.label,
            idempotencyKey = "wakeup_award_${cleanAcc}_$dateIso"
        )
    }

    fun evaluateForVerifiedTimestamp(
        verifiedCompletionEpochMs: Long,
        accountId: String = "default",
        timeZone: TimeZone = DEFAULT_TIMEZONE
    ): WakeUpRewardEvaluation {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = verifiedCompletionEpochMs }
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { this.timeZone = timeZone }
        val dateIso = sdf.format(Date(verifiedCompletionEpochMs))
        return evaluateForLocalTime(
            dateIso = dateIso,
            hour24 = cal.get(Calendar.HOUR_OF_DAY),
            minute = cal.get(Calendar.MINUTE),
            accountId = accountId
        )
    }
}
