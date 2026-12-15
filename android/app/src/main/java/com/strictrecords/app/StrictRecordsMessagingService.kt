package com.strictrecords.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class StrictRecordsMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        FirebaseNotificationPushManager.registerToken(this, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        val notificationId = data["notification_id"].orEmpty()
        if (notificationId.isBlank()) {
            Log.w(TAG, "Dropped FCM alert without a notification id")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            Log.i(TAG, "Push received but Android notification permission is not granted")
            return
        }
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "StrictRecords alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Important StrictRecords account and monitoring alerts"
            })
        }
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) return
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val pending = PendingIntent.getActivity(
            this,
            notificationId.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = data["title"]?.take(80)?.ifBlank { null } ?: "StrictRecords alert"
        val body = data["body"]?.take(240)?.ifBlank { null }
            ?: data["message"]?.take(240)?.ifBlank { null }
            ?: "Open StrictRecords to review this update."
        val category = data["category"]?.take(40)?.ifBlank { null }
            ?: data["type"]?.take(40)?.ifBlank { null }
            ?: "Alert"
        InAppNotificationStore.recordNotification(
            context = this,
            id = notificationId,
            title = title,
            message = body,
            category = category,
            timestampMs = System.currentTimeMillis()
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_strictrecords_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        NotificationManagerCompat.from(this).notify(notificationId.hashCode(), notification)
        FirebaseNotificationPushManager.recordPosted(this, notificationId)
    }

    companion object {
        const val EXTRA_NOTIFICATION_ID = "strictrecords_notification_id"
        private const val TAG = "StrictRecordsFCM"
        private const val CHANNEL_ID = "strictrecords_alerts"
    }
}
