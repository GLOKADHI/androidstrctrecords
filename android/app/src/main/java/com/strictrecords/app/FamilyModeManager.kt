@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Singleton coordinator for Family Mode on Android.
 * Manages active session state, background persistence, ongoing notification,
 * scheduling enforcement suspension, and cross-device sync.
 */
object FamilyModeManager {

    private const val TAG = "FamilyModeManager"
    private const val PREFS = "family_mode_prefs"
    private const val KEY_SNAPSHOT = "active_session_json"
    private const val KEY_WAS_ACTIVE = "was_active"
    const val CHANNEL_ID = "strictrecords_family_mode"
    const val NOTIFICATION_ID = 8842

    const val ACTION_FAMILY_MODE_BOUNDARY = "com.strictrecords.app.FAMILY_MODE_BOUNDARY"
    const val ACTION_END_FAMILY_MODE = "com.strictrecords.app.ACTION_END_FAMILY_MODE"

    private val executor = Executors.newSingleThreadExecutor()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getSnapshotJson(c: Context): JSONObject {
        val raw = prefs(c).getString(KEY_SNAPSHOT, "{}") ?: "{}"
        return try { JSONObject(raw) } catch (e: Exception) { JSONObject() }
    }

    fun getCurrentSession(c: Context): FamilyModeRules.Session? {
        val json = getSnapshotJson(c)
        return FamilyModeRules.parseSession(json)
    }

    fun isFamilyModeActive(c: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val session = getCurrentSession(c) ?: return false
        return FamilyModeRules.isActive(session, nowMs)
    }

    @Synchronized
    fun applySessionSnapshot(c: Context, incoming: JSONObject): Boolean {
        val session = FamilyModeRules.parseSession(incoming) ?: return false
        prefs(c).edit().putString(KEY_SNAPSHOT, incoming.toString()).apply()
        reconcile(c, "apply_snapshot")
        return true
    }

    @Synchronized
    fun clearSession(c: Context) {
        prefs(c).edit().remove(KEY_SNAPSHOT).putBoolean(KEY_WAS_ACTIVE, false).apply()
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_ID)
        StrictEnforcementService.activeInstance?.resumeAfterFamilyMode()
    }

    @Synchronized
    fun reconcile(context: Context, source: String) {
        val c = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val session = getCurrentSession(c)
        val active = FamilyModeRules.isActive(session, nowMs)
        val wasActive = prefs(c).getBoolean(KEY_WAS_ACTIVE, false)

        if (active && session != null) {
            prefs(c).edit().putBoolean(KEY_WAS_ACTIVE, true).apply()

            // 1. Suspend ordinary enforcement & productivity popups
            StrictEnforcementService.activeInstance?.pauseForFamilyMode()
            FloatingDisciplineBotOverlay.hide()
            StrictBotOverlayController.hidePopupImmediate()
            FloatingAccessibilityCountdownOverlay.hide()
            StrictBotReminderPopup.dismissForExamProtection()

            // 2. Dismiss routine & hourly checkin notifications
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 23) {
                nm.activeNotifications.filter {
                    if (Build.VERSION.SDK_INT >= 26) {
                        it.notification.channelId in setOf(
                            WakeUpAlarmReceiver.CHANNEL_ID,
                            "strictrecords_hourly_checkins",
                            "strictbot_reminders"
                        )
                    } else false
                }.forEach { nm.cancel(it.id) }
            }

            // 3. Post ongoing lock-screen-visible notification
            showOngoingNotification(c, session, nowMs)

            // 4. Schedule end boundary alarm
            scheduleBoundaryAlarm(c, session.endMs)

            Log.i(TAG, "Family Mode ACTIVE: session=${session.sessionId} end=${session.endTimeIso} source=$source")
        } else {
            prefs(c).edit().putBoolean(KEY_WAS_ACTIVE, false).apply()
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIFICATION_ID)

            if (wasActive) {
                Log.i(TAG, "Family Mode RESUMED/ENDED: source=$source")
                StrictEnforcementService.activeInstance?.resumeAfterFamilyMode()

                val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
                val keyguard = c.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                if (StrictEnforcementService.activeInstance == null && pm.isInteractive && !keyguard.isKeyguardLocked) {
                    StrictEnforcementService.start(c)
                }

                // Check if session was interrupted or completed normally
                if (session != null) {
                    if (session.status == FamilyModeRules.STATUS_INTERRUPTED_PC_ACTIVITY) {
                        showInterruptedNotification(c, session)
                    } else if (session.status == FamilyModeRules.STATUS_COMPLETED || nowMs >= session.endMs) {
                        showCompletedNotification(c, session)
                    }
                }
            }
        }
    }

    private fun ensureChannel(c: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "StrictRecords Family Mode",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Shows live remaining countdown and status during Family Mode"
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun showOngoingNotification(c: Context, session: FamilyModeRules.Session, nowMs: Long) {
        ensureChannel(c)
        val remainingMs = FamilyModeRules.remainingMs(session, nowMs)
        val remainingFormatted = FamilyModeRules.formatRemaining(remainingMs)
        val durationSubtitle = FamilyModeRules.formatDurationSubtitle(session.durationMinutes)

        val openIntent = Intent(c, FamilyModeActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            c, 991, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val endIntent = Intent(c, FamilyModeReceiver::class.java).apply {
            action = ACTION_END_FAMILY_MODE
        }
        val endPending = PendingIntent.getBroadcast(
            c, 992, endIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(c, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Family Time in Progress")
            .setContentText("Remaining: $remainingFormatted $durationSubtitle • Keep phone down")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Keep your phone down. Be present with your family.\nRemaining: $remainingFormatted ($durationSubtitle)"))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "End Family Mode", endPending)

        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, builder.build())
    }

    private fun showInterruptedNotification(c: Context, session: FamilyModeRules.Session) {
        ensureChannel(c)
        val interruption = FamilyModeRules.parseInterruption(session)
        val appName = interruption?.processName?.takeIf { it.isNotBlank() } ?: "computer application"
        val pcName = interruption?.pcDeviceName?.takeIf { it.isNotBlank() } ?: "PC"

        val openIntent = Intent(c, FamilyModeActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            c, 993, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(c, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("FAMILY MODE INTERRUPTED")
            .setContentText("PC activity detected on $pcName ($appName). Monitoring resumed.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("PC activity detected on $pcName in $appName.\nFamily Mode has ended and regular schedule has resumed."))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openPending)

        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID + 1, builder.build())
    }

    private fun showCompletedNotification(c: Context, session: FamilyModeRules.Session) {
        ensureChannel(c)
        val builder = NotificationCompat.Builder(c, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Family Mode Completed")
            .setContentText("Protected family time has concluded. You may now restore microphone access.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Your protected family time has completed peacefully.\nDiscipline monitoring has resumed."))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID + 2, builder.build())
    }

    private fun scheduleBoundaryAlarm(c: Context, boundaryMs: Long) {
        if (boundaryMs <= System.currentTimeMillis()) return
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(c, FamilyModeReceiver::class.java).apply {
            action = ACTION_FAMILY_MODE_BOUNDARY
        }
        val pending = PendingIntent.getBroadcast(
            c, 994, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, boundaryMs, pending)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, boundaryMs, pending)
            }
        } catch (e: SecurityException) {
            am.set(AlarmManager.RTC_WAKEUP, boundaryMs, pending)
        }
    }

    private fun resolveServerBaseUrl(c: Context): String {
        val db = StrictRecordsLocalDb.getInstance(c)
        val reg = db.getDeviceRegistration()
        val saved = reg?.optString("server_endpoint", "")?.trimEnd('/') ?: ""
        if (saved.isNotEmpty() && !saved.contains("127.0.0.1") && !saved.contains("localhost")) {
            return saved
        }
        val discovered = db.discoverServerEndpoint(c, scanLan = false).trimEnd('/')
        if (discovered.isNotEmpty() && !discovered.contains("127.0.0.1") && !discovered.contains("localhost")) {
            return discovered
        }
        return "http://127.0.0.1:8765"
    }

    fun syncWithBackend(c: Context, callback: ((Boolean) -> Unit)? = null) {
        executor.execute {
            try {
                val baseUrl = resolveServerBaseUrl(c)
                val url = URL("$baseUrl/api/family_mode/state?account_id=user_lok")
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.requestMethod = "GET"

                if (conn.responseCode == 200) {
                    val reader = BufferedReader(InputStreamReader(conn.inputStream))
                    val body = reader.readText()
                    reader.close()
                    val obj = JSONObject(body)
                    if (obj.optBoolean("success")) {
                        val activeObj = obj.optJSONObject("active_session")
                        if (activeObj != null) {
                            applySessionSnapshot(c, activeObj)
                        } else {
                            val cur = getCurrentSession(c)
                            if (cur != null && cur.status == FamilyModeRules.STATUS_ACTIVE) {
                                clearSession(c)
                            }
                        }
                        callback?.invoke(true)
                        return@execute
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Backend sync error: ${e.message}")
            }
            callback?.invoke(false)
        }
    }

    fun startImmediateSession(c: Context, durationMinutes: Int, callback: ((Boolean) -> Unit)? = null) {
        val nowMs = System.currentTimeMillis()
        val endMs = nowMs + durationMinutes * 60 * 1000L
        val sessionId = "fam_${System.currentTimeMillis()}"

        // 1. Immediately create local active session (offline resilient)
        val localSessionJson = JSONObject().apply {
            put("session_id", sessionId)
            put("account_id", "user_lok")
            put("start_time", FamilyModeRules.formatIso(nowMs))
            put("end_time", FamilyModeRules.formatIso(endMs))
            put("start_ms", nowMs)
            put("end_ms", endMs)
            put("duration_minutes", durationMinutes)
            put("status", FamilyModeRules.STATUS_ACTIVE)
            put("description", "Immediate Family Time")
            put("microphone_requirement", "REQUIRED")
            put("pc_device_id", "windows_lok_pc")
            put("pc_device_name", "Lok PC")
            put("pc_monitoring_enabled", true)
            put("is_immediate", true)
        }
        applySessionSnapshot(c, localSessionJson)

        // 2. Try to sync to backend
        executor.execute {
            try {
                val baseUrl = resolveServerBaseUrl(c)
                val url = URL("$baseUrl/api/family_mode/activate_immediate")
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")

                val payload = JSONObject().apply {
                    put("account_id", "user_lok")
                    put("duration_minutes", durationMinutes)
                    put("description", "Immediate Family Time")
                    put("microphone_requirement", "REQUIRED")
                    put("pc_device_id", "windows_lok_pc")
                    put("pc_device_name", "Lok PC")
                    put("pc_monitoring_enabled", true)
                }
                val writer = OutputStreamWriter(conn.outputStream)
                writer.write(payload.toString())
                writer.flush()
                writer.close()

                if (conn.responseCode in 200..299) {
                    val reader = BufferedReader(InputStreamReader(conn.inputStream))
                    val body = reader.readText()
                    reader.close()
                    val obj = JSONObject(body)
                    if (obj.optBoolean("success")) {
                        obj.optJSONObject("session")?.let { applySessionSnapshot(c, it) }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Backend immediate activation deferred: ${e.message}")
            }
            callback?.invoke(true)
        }
    }

    fun endActiveSession(c: Context, reason: String = "User ended Family Mode", callback: ((Boolean) -> Unit)? = null) {
        val app = c.applicationContext
        val session = getCurrentSession(app)
        val sessionId = session?.sessionId.orEmpty()
        val accountId = session?.accountId ?: "user_lok"
        val idempotencyKey = "fm_end_${sessionId}_${System.currentTimeMillis()}"

        // Immediately clear local active session and record pending end sync so UI terminates right away
        clearSession(app)
        if (sessionId.isNotBlank()) {
            app.getSharedPreferences("strictrecords_family_mode_prefs", Context.MODE_PRIVATE).edit()
                .putString("pending_end_session_id", sessionId)
                .putString("pending_end_idempotency_key", idempotencyKey)
                .apply()
        }
        callback?.invoke(true)

        executor.execute {
            try {
                val baseUrl = resolveServerBaseUrl(app)
                val url = URL("$baseUrl/api/family_mode/cancel")
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 4000
                conn.readTimeout = 4000
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")

                val payload = JSONObject().apply {
                    put("account_id", accountId)
                    put("session_id", sessionId)
                    put("reason", reason)
                    put("idempotency_key", idempotencyKey)
                }
                OutputStreamWriter(conn.outputStream).use { writer ->
                    writer.write(payload.toString())
                    writer.flush()
                }

                if (conn.responseCode in 200..299) {
                    app.getSharedPreferences("strictrecords_family_mode_prefs", Context.MODE_PRIVATE).edit()
                        .remove("pending_end_session_id")
                        .remove("pending_end_idempotency_key")
                        .apply()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to cancel on backend (will sync when online): ${e.message}")
            }
        }
    }
}
