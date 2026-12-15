@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Authoritative Gym Mode Weekly Hearts Reset Manager.
 *
 * - Weekly cycle begins Monday at 00:00 in the user's configured local timezone.
 * - Uses a unique week identifier based on the local Monday date (e.g. "2026-12-14").
 * - Idempotently resets weekly hearts once per ISO calendar week, preserving previous-week history.
 */
object GymModeWeeklyResetManager {
    private const val PREFS_NAME = "gym_mode_weekly_hearts_v1"
    private const val KEY_CURRENT_WEEK_JSON = "current_week_json"
    private const val KEY_HISTORY_JSON = "week_history_json"
    private const val KEY_MAX_WEEK_ID = "max_week_id"
    private const val KEY_RECOVERY_APPLIED_KEY = "recovery_applied_key"

    const val DEFAULT_WEEKLY_HEARTS = 3
    const val RECOVERY_WEEK_MONDAY_ISO = "2026-12-14"
    const val RECOVERY_IDEMPOTENCY_KEY = "gym_hearts_recovery_2026-12-14_v1"
    const val RECOVERY_HEARTS_ALLOWANCE = 3

    data class WeeklyHeartsState(
        val weekMondayIso: String,
        val timezoneId: String,
        val totalHearts: Int = DEFAULT_WEEKLY_HEARTS,
        val remainingHearts: Int = DEFAULT_WEEKLY_HEARTS,
        val resetAtMs: Long = 0L,
        val recoveryApplied: Boolean = false
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("week_monday_iso", weekMondayIso)
            put("timezone_id", timezoneId)
            put("total_hearts", totalHearts)
            put("remaining_hearts", remainingHearts)
            put("reset_at_ms", resetAtMs)
            put("recovery_applied", recoveryApplied)
        }

        companion object {
            fun fromJson(obj: JSONObject?): WeeklyHeartsState? {
                if (obj == null) return null
                val week = obj.optString("week_monday_iso").trim()
                if (week.isBlank()) return null
                return WeeklyHeartsState(
                    weekMondayIso = week,
                    timezoneId = obj.optString("timezone_id", TimeZone.getDefault().id),
                    totalHearts = obj.optInt("total_hearts", DEFAULT_WEEKLY_HEARTS),
                    remainingHearts = obj.optInt("remaining_hearts", DEFAULT_WEEKLY_HEARTS),
                    resetAtMs = obj.optLong("reset_at_ms", 0L),
                    recoveryApplied = obj.optBoolean("recovery_applied", false)
                )
            }
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun mondayWeekIdFor(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            firstDayOfWeek = Calendar.MONDAY
            set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
        }
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { this.timeZone = timeZone }
        return sdf.format(Date(cal.timeInMillis))
    }

    fun reconcileWeeklyHearts(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        configuredWeeklyQuota: Int = DEFAULT_WEEKLY_HEARTS
    ): WeeklyHeartsState {
        val candidateWeek = mondayWeekIdFor(nowMs, timeZone)
        val maxSeen = prefs(context).getString(KEY_MAX_WEEK_ID, "").orEmpty()
        val activeWeek = if (maxSeen.isNotBlank() && candidateWeek < maxSeen) maxSeen else candidateWeek
        if (activeWeek != maxSeen) {
            prefs(context).edit().putString(KEY_MAX_WEEK_ID, activeWeek).apply()
        }

        val raw = prefs(context).getString(KEY_CURRENT_WEEK_JSON, null)
        val existing = WeeklyHeartsState.fromJson(raw?.let { runCatching { JSONObject(it) }.getOrNull() })

        if (existing != null && existing.weekMondayIso == activeWeek) {
            // One-time idempotent recovery for week 2026-12-14..2026-12-20 -> exactly 3 hearts
            val appliedKey = prefs(context).getString(KEY_RECOVERY_APPLIED_KEY, "").orEmpty()
            if (activeWeek == RECOVERY_WEEK_MONDAY_ISO && appliedKey != RECOVERY_IDEMPOTENCY_KEY) {
                val recovered = existing.copy(
                    totalHearts = RECOVERY_HEARTS_ALLOWANCE,
                    remainingHearts = RECOVERY_HEARTS_ALLOWANCE,
                    resetAtMs = nowMs,
                    recoveryApplied = true
                )
                prefs(context).edit()
                    .putString(KEY_CURRENT_WEEK_JSON, recovered.toJson().toString())
                    .putString(KEY_RECOVERY_APPLIED_KEY, RECOVERY_IDEMPOTENCY_KEY)
                    .apply()
                return recovered
            }
            return existing
        }

        if (existing != null) {
            val histRaw = prefs(context).getString(KEY_HISTORY_JSON, "[]").orEmpty()
            val arr = runCatching { JSONArray(histRaw) }.getOrDefault(JSONArray())
            arr.put(existing.toJson())
            prefs(context).edit().putString(KEY_HISTORY_JSON, arr.toString()).apply()
        }

        val fresh = WeeklyHeartsState(
            weekMondayIso = activeWeek,
            timezoneId = timeZone.id,
            totalHearts = configuredWeeklyQuota.coerceAtLeast(1),
            remainingHearts = configuredWeeklyQuota.coerceAtLeast(1),
            resetAtMs = nowMs
        )
        prefs(context).edit().putString(KEY_CURRENT_WEEK_JSON, fresh.toJson().toString()).apply()
        return fresh
    }

    fun consumeHeart(context: Context, nowMs: Long = System.currentTimeMillis()): WeeklyHeartsState {
        val cur = reconcileWeeklyHearts(context, nowMs)
        val updated = cur.copy(remainingHearts = (cur.remainingHearts - 1).coerceAtLeast(0))
        prefs(context).edit().putString(KEY_CURRENT_WEEK_JSON, updated.toJson().toString()).apply()
        return updated
    }

    fun getHistory(context: Context): List<WeeklyHeartsState> {
        val raw = prefs(context).getString(KEY_HISTORY_JSON, "[]").orEmpty()
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val out = mutableListOf<WeeklyHeartsState>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { WeeklyHeartsState.fromJson(it) }?.let(out::add)
        }
        return out
    }

    internal fun resetForTesting(context: Context) {
        prefs(context).edit().clear().commit()
    }
}
