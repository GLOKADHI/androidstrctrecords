@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import java.util.Calendar
import java.util.TimeZone

/**
 * Manages scheduling of hourly reminders for water intake checks via AlarmManager.
 * Does NOT run a continuous background service.
 */
object HydrationReminderManager {

    private const val TAG = "HydrationReminderMgr"
    const val ACTION_HYDRATION_REMINDER = "com.strictrecords.app.ACTION_HYDRATION_REMINDER"
    const val EXTRA_HOUR = "EXTRA_HOUR"
    const val EXTRA_TIME_LABEL = "EXTRA_TIME_LABEL"
    private val IST_TIMEZONE = TimeZone.getTimeZone("Asia/Kolkata")

    fun scheduleTodayReminders(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val currentHour = HydrationManager.getCurrentHourIst()
        val nowMs = System.currentTimeMillis()

        for (hour in HydrationManager.DEFAULT_START_HOUR..HydrationManager.DEFAULT_END_HOUR) {
            val cal = Calendar.getInstance(IST_TIMEZONE).apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val triggerMs = cal.timeInMillis

            // Only schedule if in future or within the first 5 minutes of current hour
            if (triggerMs > nowMs - 5 * 60 * 1000L) {
                val intent = Intent(context, HydrationReminderReceiver::class.java).apply {
                    action = ACTION_HYDRATION_REMINDER
                    putExtra(EXTRA_HOUR, hour)
                    putExtra(EXTRA_TIME_LABEL, HydrationManager.formatHourLabel(hour))
                }
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    10000 + hour,
                    intent,
                    flags
                )

                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        alarmManager.setExactAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP,
                            if (triggerMs < nowMs) nowMs + 1000L else triggerMs,
                            pendingIntent
                        )
                    } else {
                        alarmManager.setExact(
                            AlarmManager.RTC_WAKEUP,
                            if (triggerMs < nowMs) nowMs + 1000L else triggerMs,
                            pendingIntent
                        )
                    }
                } catch (e: SecurityException) {
                    Log.w(TAG, "Exact alarm permission unavailable, falling back to window: ${e.message}")
                    alarmManager.set(
                        AlarmManager.RTC_WAKEUP,
                        triggerMs,
                        pendingIntent
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Error scheduling reminder for hour $hour: ${e.message}")
                }
            }
        }
    }

    fun cancelAllReminders(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        for (hour in HydrationManager.DEFAULT_START_HOUR..HydrationManager.DEFAULT_END_HOUR) {
            val intent = Intent(context, HydrationReminderReceiver::class.java).apply {
                action = ACTION_HYDRATION_REMINDER
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_NO_CREATE
            }
            val pendingIntent = PendingIntent.getBroadcast(context, 10000 + hour, intent, flags)
            if (pendingIntent != null) {
                alarmManager.cancel(pendingIntent)
                pendingIntent.cancel()
            }
        }
    }
}
