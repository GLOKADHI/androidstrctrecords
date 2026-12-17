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
 * - Idempotently resets weekly free hearts (3) once per ISO calendar week while preserving
 *   previous-week history and preserving purchased Gym Mode hearts untouched across resets.
 * - Consumes weekly free hearts FIRST; purchased hearts are consumed only when weekly == 0.
 */
object GymModeWeeklyResetManager {
    private const val PREFS_NAME = "gym_mode_weekly_hearts_v1"
    private const val KEY_CURRENT_WEEK_JSON = "current_week_json"
    private const val KEY_HISTORY_JSON = "week_history_json"
    private const val KEY_MAX_WEEK_ID = "max_week_id"
    private const val KEY_RECOVERY_APPLIED_KEY = "recovery_applied_key"
    private const val KEY_LIFETIME_PURCHASED_HEARTS = "lifetime_purchased_hearts"
    private const val KEY_LIFETIME_PURCHASED_CONSUMED = "lifetime_purchased_hearts_consumed"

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
        val recoveryApplied: Boolean = false,
        val weeklyIncludedHearts: Int = totalHearts.coerceIn(0, DEFAULT_WEEKLY_HEARTS),
        val usedWeeklyHearts: Int = (totalHearts.coerceIn(0, DEFAULT_WEEKLY_HEARTS) - remainingHearts.coerceIn(0, DEFAULT_WEEKLY_HEARTS)).coerceAtLeast(0),
        val lifetimePurchasedHearts: Int = 0,
        val lifetimePurchasedHeartsConsumed: Int = 0
    ) {
        val remainingWeeklyHearts: Int
            get() = (weeklyIncludedHearts - usedWeeklyHearts).coerceAtLeast(0)

        val availablePurchasedHearts: Int
            get() = (lifetimePurchasedHearts - lifetimePurchasedHeartsConsumed).coerceAtLeast(0)

        val totalAvailableHearts: Int
            get() = remainingWeeklyHearts + availablePurchasedHearts

        fun toJson(): JSONObject = JSONObject().apply {
            put("week_monday_iso", weekMondayIso)
            put("timezone_id", timezoneId)
            put("total_hearts", totalHearts)
            put("remaining_hearts", remainingHearts)
            put("reset_at_ms", resetAtMs)
            put("recovery_applied", recoveryApplied)
            put("weekly_included_hearts", weeklyIncludedHearts)
            put("used_weekly_hearts", usedWeeklyHearts)
            put("remaining_weekly_hearts", remainingWeeklyHearts)
            put("lifetime_purchased_hearts", lifetimePurchasedHearts)
            put("lifetime_purchased_hearts_consumed", lifetimePurchasedHeartsConsumed)
            put("available_purchased_hearts", availablePurchasedHearts)
            put("total_available_hearts", totalAvailableHearts)
        }

        companion object {
            fun fromJson(obj: JSONObject?): WeeklyHeartsState? {
                if (obj == null) return null
                val week = obj.optString("week_monday_iso").trim()
                if (week.isBlank()) return null
                val totalH = obj.optInt("total_hearts", DEFAULT_WEEKLY_HEARTS).coerceAtLeast(0)
                val weeklyInc = obj.optInt("weekly_included_hearts", totalH).coerceIn(0, DEFAULT_WEEKLY_HEARTS)
                val remH = obj.optInt("remaining_hearts", weeklyInc).coerceIn(0, weeklyInc)
                val usedWeekly = if (obj.has("used_weekly_hearts")) {
                    obj.optInt("used_weekly_hearts", 0).coerceIn(0, weeklyInc)
                } else {
                    (weeklyInc - remH).coerceIn(0, weeklyInc)
                }
                val remWeekly = (weeklyInc - usedWeekly).coerceAtLeast(0)
                val ltPurchased = obj.optInt("lifetime_purchased_hearts", 0).coerceAtLeast(0)
                val ltConsumed = obj.optInt("lifetime_purchased_hearts_consumed", 0).coerceIn(0, ltPurchased)
                return WeeklyHeartsState(
                    weekMondayIso = week,
                    timezoneId = obj.optString("timezone_id", TimeZone.getDefault().id),
                    totalHearts = weeklyInc,
                    remainingHearts = remWeekly,
                    resetAtMs = obj.optLong("reset_at_ms", 0L),
                    recoveryApplied = obj.optBoolean("recovery_applied", false),
                    weeklyIncludedHearts = weeklyInc,
                    usedWeeklyHearts = usedWeekly,
                    lifetimePurchasedHearts = ltPurchased,
                    lifetimePurchasedHeartsConsumed = ltConsumed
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

    private fun persistPurchasedCounters(context: Context, purchased: Int, consumed: Int) {
        val safeP = purchased.coerceAtLeast(0)
        val safeC = consumed.coerceIn(0, safeP)
        prefs(context).edit()
            .putInt(KEY_LIFETIME_PURCHASED_HEARTS, safeP)
            .putInt(KEY_LIFETIME_PURCHASED_CONSUMED, safeC)
            .apply()
    }

    fun reconcileWeeklyHearts(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        configuredWeeklyQuota: Int = DEFAULT_WEEKLY_HEARTS
    ): WeeklyHeartsState {
        val p = prefs(context)
        val candidateWeek = mondayWeekIdFor(nowMs, timeZone)
        val maxSeen = p.getString(KEY_MAX_WEEK_ID, "").orEmpty()
        val activeWeek = if (maxSeen.isNotBlank() && candidateWeek < maxSeen) maxSeen else candidateWeek
        if (activeWeek != maxSeen) {
            p.edit().putString(KEY_MAX_WEEK_ID, activeWeek).apply()
        }

        val raw = p.getString(KEY_CURRENT_WEEK_JSON, null)
        val existing = WeeklyHeartsState.fromJson(raw?.let { runCatching { JSONObject(it) }.getOrNull() })
        val storedPurchased = maxOf(
            p.getInt(KEY_LIFETIME_PURCHASED_HEARTS, 0),
            existing?.lifetimePurchasedHearts ?: 0
        ).coerceAtLeast(0)
        val storedConsumed = maxOf(
            p.getInt(KEY_LIFETIME_PURCHASED_CONSUMED, 0),
            existing?.lifetimePurchasedHeartsConsumed ?: 0
        ).coerceIn(0, storedPurchased)

        if (existing != null && existing.weekMondayIso == activeWeek) {
            // One-time idempotent recovery for week 2026-12-14..2026-12-20 -> 3 weekly hearts (preserving purchased)
            val appliedKey = p.getString(KEY_RECOVERY_APPLIED_KEY, "").orEmpty()
            if (activeWeek == RECOVERY_WEEK_MONDAY_ISO && appliedKey != RECOVERY_IDEMPOTENCY_KEY) {
                val recovered = existing.copy(
                    totalHearts = RECOVERY_HEARTS_ALLOWANCE,
                    remainingHearts = RECOVERY_HEARTS_ALLOWANCE,
                    resetAtMs = nowMs,
                    recoveryApplied = true,
                    weeklyIncludedHearts = RECOVERY_HEARTS_ALLOWANCE,
                    usedWeeklyHearts = 0,
                    lifetimePurchasedHearts = storedPurchased,
                    lifetimePurchasedHeartsConsumed = storedConsumed
                )
                p.edit()
                    .putString(KEY_CURRENT_WEEK_JSON, recovered.toJson().toString())
                    .putString(KEY_RECOVERY_APPLIED_KEY, RECOVERY_IDEMPOTENCY_KEY)
                    .apply()
                persistPurchasedCounters(context, storedPurchased, storedConsumed)
                return recovered
            }
            if (existing.lifetimePurchasedHearts != storedPurchased || existing.lifetimePurchasedHeartsConsumed != storedConsumed) {
                val synced = existing.copy(
                    lifetimePurchasedHearts = storedPurchased,
                    lifetimePurchasedHeartsConsumed = storedConsumed
                )
                p.edit().putString(KEY_CURRENT_WEEK_JSON, synced.toJson().toString()).apply()
                return synced
            }
            return existing
        }

        if (existing != null) {
            val histRaw = p.getString(KEY_HISTORY_JSON, "[]").orEmpty()
            val arr = runCatching { JSONArray(histRaw) }.getOrDefault(JSONArray())
            arr.put(existing.toJson())
            p.edit().putString(KEY_HISTORY_JSON, arr.toString()).apply()
        }

        val quota = configuredWeeklyQuota.coerceIn(1, DEFAULT_WEEKLY_HEARTS)
        val fresh = WeeklyHeartsState(
            weekMondayIso = activeWeek,
            timezoneId = timeZone.id,
            totalHearts = quota,
            remainingHearts = quota,
            resetAtMs = nowMs,
            weeklyIncludedHearts = quota,
            usedWeeklyHearts = 0,
            lifetimePurchasedHearts = storedPurchased,
            lifetimePurchasedHeartsConsumed = storedConsumed
        )
        p.edit().putString(KEY_CURRENT_WEEK_JSON, fresh.toJson().toString()).apply()
        persistPurchasedCounters(context, storedPurchased, storedConsumed)
        return fresh
    }

    /**
     * Consumes one heart following weekly-first priority:
     * 1) Weekly free hearts (`usedWeeklyHearts += 1`)
     * 2) Purchased hearts (`lifetimePurchasedHeartsConsumed += 1`) only when `remainingWeeklyHearts == 0`.
     */
    fun consumeHeartWithSource(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone? = null
    ): Pair<WeeklyHeartsState, String> {
        val raw = prefs(context).getString(KEY_CURRENT_WEEK_JSON, null)
        val prior = WeeklyHeartsState.fromJson(raw?.let { runCatching { JSONObject(it) }.getOrNull() })
        val resolvedTz = timeZone
            ?: prior?.timezoneId?.takeIf { it.isNotBlank() }?.let { TimeZone.getTimeZone(it) }
            ?: TimeZone.getDefault()

        val cur = reconcileWeeklyHearts(context, nowMs, resolvedTz)
        val (updated, source) = when {
            cur.remainingWeeklyHearts > 0 -> {
                val newUsed = (cur.usedWeeklyHearts + 1).coerceAtMost(cur.weeklyIncludedHearts)
                val newRemWeekly = (cur.weeklyIncludedHearts - newUsed).coerceAtLeast(0)
                cur.copy(
                    remainingHearts = newRemWeekly,
                    usedWeeklyHearts = newUsed
                ) to "WEEKLY_INCLUDED"
            }
            cur.availablePurchasedHearts > 0 -> {
                val newConsumed = (cur.lifetimePurchasedHeartsConsumed + 1).coerceAtMost(cur.lifetimePurchasedHearts)
                cur.copy(
                    lifetimePurchasedHeartsConsumed = newConsumed
                ) to "PURCHASED"
            }
            else -> cur to "NONE"
        }
        prefs(context).edit().putString(KEY_CURRENT_WEEK_JSON, updated.toJson().toString()).apply()
        persistPurchasedCounters(context, updated.lifetimePurchasedHearts, updated.lifetimePurchasedHeartsConsumed)
        return updated to source
    }

    fun consumeHeart(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): WeeklyHeartsState = consumeHeartWithSource(context, nowMs).first

    fun addPurchasedHearts(
        context: Context,
        quantity: Int = 1,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): WeeklyHeartsState {
        val qty = quantity.coerceAtLeast(0)
        val cur = reconcileWeeklyHearts(context, nowMs, timeZone)
        if (qty == 0) return cur
        val updated = cur.copy(
            lifetimePurchasedHearts = cur.lifetimePurchasedHearts + qty
        )
        prefs(context).edit().putString(KEY_CURRENT_WEEK_JSON, updated.toJson().toString()).apply()
        persistPurchasedCounters(context, updated.lifetimePurchasedHearts, updated.lifetimePurchasedHeartsConsumed)
        return updated
    }

    fun applyAuthoritativeInventory(
        context: Context,
        weeklyIncludedHearts: Int,
        usedWeeklyHearts: Int,
        lifetimePurchasedHearts: Int,
        lifetimePurchasedHeartsConsumed: Int,
        lastResetWeekKey: String = "",
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): WeeklyHeartsState {
        val cur = reconcileWeeklyHearts(context, nowMs, timeZone)
        val safeWeekly = weeklyIncludedHearts.coerceIn(0, DEFAULT_WEEKLY_HEARTS)
        val safeUsed = usedWeeklyHearts.coerceIn(0, safeWeekly)
        val safeRemWeekly = (safeWeekly - safeUsed).coerceAtLeast(0)
        val safePurchased = lifetimePurchasedHearts.coerceAtLeast(0)
        val safeConsumed = lifetimePurchasedHeartsConsumed.coerceIn(0, safePurchased)
        val resolvedWeek = if (lastResetWeekKey.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) {
            lastResetWeekKey
        } else {
            cur.weekMondayIso
        }
        val updated = cur.copy(
            weekMondayIso = resolvedWeek,
            totalHearts = safeWeekly,
            remainingHearts = safeRemWeekly,
            weeklyIncludedHearts = safeWeekly,
            usedWeeklyHearts = safeUsed,
            lifetimePurchasedHearts = safePurchased,
            lifetimePurchasedHeartsConsumed = safeConsumed
        )
        prefs(context).edit().putString(KEY_CURRENT_WEEK_JSON, updated.toJson().toString()).apply()
        persistPurchasedCounters(context, safePurchased, safeConsumed)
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
