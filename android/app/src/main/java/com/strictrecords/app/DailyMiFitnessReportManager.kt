@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Manages the mandatory 8:30 PM (Asia/Kolkata) daily Mi Fitness report schedule,
 * notifications, and dynamic screenshot checklist.
 */
object DailyMiFitnessReportManager {
    private const val TAG = "MiFitnessDailyReport"
    const val CHANNEL_ID = "strictrecords_health_report"
    const val NOTIFICATION_ID = 8302030
    const val ACTION_DAILY_REMINDER = "com.strictrecords.app.ACTION_DAILY_MIFITNESS_REMINDER"

    val CHECKLIST_CATEGORIES = listOf(
        "DAILY_OVERVIEW" to "Daily overview",
        "SLEEP_SUMMARY" to "Sleep summary",
        "STEPS" to "Steps",
        "ACTIVE_CALORIES" to "Active calories",
        "TOTAL_CALORIES" to "Total calories",
        "HEART_RATE" to "Heart-rate summary",
        "RESTING_HEART_RATE" to "Resting heart rate",
        "EXERCISE_HISTORY" to "Exercise and workout history"
    )

    fun scheduleDaily830PmReminder(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val now = Calendar.getInstance(tz)

        val target = Calendar.getInstance(tz).apply {
            set(Calendar.HOUR_OF_DAY, 20)
            set(Calendar.MINUTE, 30)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        if (target.before(now)) {
            target.add(Calendar.DAY_OF_YEAR, 1)
        }

        val intent = Intent(context, DailyMiFitnessReminderReceiver::class.java).apply {
            action = ACTION_DAILY_REMINDER
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(context, 830, intent, flags)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, target.timeInMillis, pi)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, target.timeInMillis, pi)
            }
            Log.i(TAG, "Scheduled daily 8:30 PM Mi Fitness reminder for ${target.time}")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule exact alarm: ${e.message}")
            am.set(AlarmManager.RTC_WAKEUP, target.timeInMillis, pi)
        }
    }

    fun showDailyReminderNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                CHANNEL_ID,
                "Daily Health Report Reminder",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Daily 8:30 PM reminder to capture Mi Fitness summaries"
                enableVibration(true)
            }
            nm.createNotificationChannel(chan)
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("NAVIGATE_TO", "HEALTH_MAINTENANCE")
        }
        val openFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val openPi = PendingIntent.getActivity(context, 831, openIntent, openFlags)

        val captureIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("LAUNCH_HEALTH_ASSISTANT", true)
            putExtra("START_MIFITNESS_CAPTURE", true)
        }
        val capturePi = PendingIntent.getActivity(context, 832, captureIntent, openFlags)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("STRICTRECORDS — Daily Health Report")
            .setContentText("Your Mi Fitness dashboard submission is due. Open Mi Fitness and capture today's health summaries.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Your Mi Fitness dashboard submission is due. Open Mi Fitness and capture today's health summaries."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openPi)
            .addAction(R.drawable.ic_launcher, "Start Health Capture", capturePi)
            .setAutoCancel(true)
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }
}

class DailyMiFitnessReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        Log.i("DailyMiFitnessReminder", "8:30 PM Mi Fitness reminder alarm fired.")
        DailyMiFitnessReportManager.showDailyReminderNotification(context)
        DailyMiFitnessReportManager.scheduleDaily830PmReminder(context)
    }
}
