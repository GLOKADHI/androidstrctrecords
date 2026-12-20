@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Tracks how many times the user actually disabled the StrictRecords AccessibilityService.
 * Positive-only policy: zero negative points or automatic penalties.
 */
object AccessibilityOffCounter {

    private const val PREFS_NAME = "strictrecords_accessibility_off_counter_v1"
    private const val KEY_TODAY_DATE = "today_date"
    private const val KEY_DISABLED_TODAY = "disabled_today"
    private const val KEY_LIFETIME_DISABLED = "lifetime_disabled"
    private const val KEY_LAST_DISABLED_MS = "last_disabled_ms"
    private const val KEY_LAST_ENABLED_MS = "last_enabled_ms"
    private const val KEY_LAST_OBSERVED_ENABLED = "last_observed_enabled"
    private const val KEY_HAS_OBSERVED = "has_observed"

    const val DAILY_ESCALATION_THRESHOLD = 10

    data class Snapshot(
        val isActive: Boolean,
        val disabledToday: Int,
        val lifetimeDisabled: Int,
        val lastDisabledLabel: String,
        val lastEnabledLabel: String,
        val thresholdReached: Boolean = disabledToday >= DAILY_ESCALATION_THRESHOLD,
        val exceedsDailyThreshold: Boolean = disabledToday > DAILY_ESCALATION_THRESHOLD
    )

    private fun todayIso(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date())

    private fun formatTime12h(epochMs: Long): String {
        if (epochMs <= 0L) return "—"
        return SimpleDateFormat("hh:mm a", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date(epochMs))
    }

    @Synchronized
    fun recordObservedState(context: Context, isEnabled: Boolean, nowMs: Long = System.currentTimeMillis()): Snapshot {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val today = todayIso()
        val storedDate = prefs.getString(KEY_TODAY_DATE, "").orEmpty()
        var disabledToday = if (storedDate == today) prefs.getInt(KEY_DISABLED_TODAY, 0) else 0
        var lifetimeDisabled = prefs.getInt(KEY_LIFETIME_DISABLED, 0)
        var lastDisabledMs = prefs.getLong(KEY_LAST_DISABLED_MS, 0L)
        var lastEnabledMs = prefs.getLong(KEY_LAST_ENABLED_MS, 0L)
        val hasObserved = prefs.getBoolean(KEY_HAS_OBSERVED, false)
        val prevEnabled = prefs.getBoolean(KEY_LAST_OBSERVED_ENABLED, isEnabled)

        if (!hasObserved) {
            if (isEnabled && lastEnabledMs == 0L) lastEnabledMs = nowMs
            if (!isEnabled && lastDisabledMs == 0L) lastDisabledMs = nowMs
        } else if (prevEnabled && !isEnabled) {
            // Genuine ENABLED -> DISABLED transition
            disabledToday += 1
            lifetimeDisabled += 1
            lastDisabledMs = nowMs
        } else if (!prevEnabled && isEnabled) {
            // Genuine DISABLED -> ENABLED transition
            lastEnabledMs = nowMs
        }

        prefs.edit()
            .putString(KEY_TODAY_DATE, today)
            .putInt(KEY_DISABLED_TODAY, disabledToday)
            .putInt(KEY_LIFETIME_DISABLED, lifetimeDisabled)
            .putLong(KEY_LAST_DISABLED_MS, lastDisabledMs)
            .putLong(KEY_LAST_ENABLED_MS, lastEnabledMs)
            .putBoolean(KEY_LAST_OBSERVED_ENABLED, isEnabled)
            .putBoolean(KEY_HAS_OBSERVED, true)
            .apply()

        return Snapshot(
            isActive = isEnabled,
            disabledToday = disabledToday,
            lifetimeDisabled = lifetimeDisabled,
            lastDisabledLabel = formatTime12h(lastDisabledMs),
            lastEnabledLabel = formatTime12h(lastEnabledMs)
        )
    }

    fun getSnapshot(context: Context): Snapshot {
        val isEnabled = AccessibilityPermissionReminderManager.inspectCurrentState(context).state ==
            AccessibilityServiceOperationalState.ENABLED
        return recordObservedState(context, isEnabled)
    }
}
