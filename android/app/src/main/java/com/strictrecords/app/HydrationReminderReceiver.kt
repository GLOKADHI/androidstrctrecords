@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Receives hourly alarm to display water intake reminders.
 * Checks for Exam Protection, Family Mode, and existing completed checks before notifying.
 */
class HydrationReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != HydrationReminderManager.ACTION_HYDRATION_REMINDER) return

        // 1. Check schedule exemptions
        if (ExamProtectionManager.isSuspended(context) || FamilyModeManager.isFamilyModeActive(context)) {
            Log.d("HydrationReminder", "Skipping hydration reminder: Schedule exemption active.")
            return
        }

        val hour = intent.getIntExtra(HydrationReminderManager.EXTRA_HOUR, -1)
        val timeLabel = intent.getStringExtra(HydrationReminderManager.EXTRA_TIME_LABEL) ?: "Hourly"

        // 2. Check if already submitted or accepted
        val db = StrictRecordsLocalDb.getInstance(context)
        val today = HydrationManager.getTodayDate()
        val slotId = "hydration_user_lok_${today}_${String.format(java.util.Locale.US, "%02d", hour)}"

        var alreadyCompleted = false
        db.readableDatabase.rawQuery(
            "SELECT status, points_awarded FROM hydration_hourly_slots WHERE slot_id = ?",
            arrayOf(slotId)
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val status = cursor.getString(0)
                val points = cursor.getInt(1)
                if (status in listOf("ACCEPTED", "PENDING_VALIDATION") || points > 0) {
                    alreadyCompleted = true
                }
            }
        }

        if (alreadyCompleted) {
            Log.d("HydrationReminder", "Slot $slotId already completed or pending, skipping notification.")
            return
        }

        // 3. Post Notification
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channelId = "strictrecords_hydration"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Hourly Water Intake",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Reminders to log hourly water intake and earn +1 point."
                enableVibration(true)
            }
            notificationManager.createNotificationChannel(channel)
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            setAction("ACTION_OPEN_HYDRATION_TRACKER")
            putExtra("EXTRA_NAVIGATE_TO", "HYDRATION_TRACKER")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

        val pFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pIntent = PendingIntent.getActivity(context, 20000 + hour, openIntent, pFlags)

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("💧 Hourly Water Intake ($timeLabel)")
            .setContentText("Time to log your water intake (+1 point). Capture before & after photo proof.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Time to log your hourly water intake for $timeLabel! Capture Photo 1 (water-filled glass) and Photo 2 (empty glass) to earn +1 verified point."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pIntent)
            .addAction(android.R.drawable.ic_menu_camera, "Open Tracker", pIntent)
            .build()

        notificationManager.notify(20000 + hour, notification)
    }
}
