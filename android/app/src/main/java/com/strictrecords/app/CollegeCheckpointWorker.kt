@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * Persistent WorkManager reconciliation and upload worker for rolling
 * 60-minute College Attendance checkpoints.
 */
class CollegeCheckpointWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        if (!CollegeCheckpointScheduler.isUserUnlocked(applicationContext)) {
            return Result.retry()
        }
        return try {
            CollegeCheckpointManager.reconcile(
                context = applicationContext,
                triggerNotifications = true,
                evaluateGps = true
            )
            CollegeCheckpointManager.syncPendingSessionsAsync(applicationContext)
            Result.success()
        } catch (t: Throwable) {
            Log.w("CollegeCheckpointWorker", "Checkpoint worker retryable failure: ${t.message}")
            Result.retry()
        }
    }
}

/**
 * Backup AlarmManager broadcast receiver for user-facing rolling college checkpoint alerts.
 * Never attempts background Activity launches or full-screen intents.
 */
class CollegeCheckpointAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!CollegeCheckpointScheduler.isUserUnlocked(context)) return
        val pendingResult = goAsync()
        Thread({
            try {
                CollegeCheckpointManager.reconcile(
                    context = context.applicationContext,
                    triggerNotifications = true,
                    evaluateGps = true
                )
            } catch (t: Throwable) {
                Log.w("CollegeCheckpointAlarm", "Alarm reconciliation warning: ${t.message}")
            } finally {
                runCatching { pendingResult.finish() }
            }
        }, "CollegeCheckpoint-Alarm").start()
    }
}

object CollegeCheckpointScheduler {
    private const val TAG = "CollegeChkScheduler"
    const val UNIQUE_WORK_PREFIX = "sr_college_checkpoint_"
    const val ACTION_COLLEGE_CHECKPOINT_ALARM = "com.strictrecords.app.ACTION_COLLEGE_CHECKPOINT_DUE"

    fun uniqueWorkName(sessionId: String): String = "$UNIQUE_WORK_PREFIX$sessionId"

    fun isUserUnlocked(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val um = context.getSystemService(Context.USER_SERVICE) as? UserManager
            if (um != null && !um.isUserUnlocked) {
                return false
            }
        }
        return true
    }

    /**
     * Reconciles active college sessions and re-arms persistent WorkManager + AlarmManager
     * schedules after reboot, time/timezone change, or app update.
     * Safely no-ops while device is in Direct Boot (user-locked).
     */
    fun reconcile(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        if (!isUserUnlocked(app)) {
            Log.i(TAG, "User locked (Direct Boot) — deferring college checkpoint reconciliation until unlock")
            return
        }
        runCatching {
            CollegeCheckpointManager.reconcile(
                context = app,
                nowMs = nowMs,
                triggerNotifications = false,
                evaluateGps = true
            )
        }.onFailure { err ->
            Log.w(TAG, "Reconcile error: ${err.message}")
        }
    }

    fun scheduleForSession(
        context: Context,
        session: CollegeAttendanceSession,
        checkpoint: CollegeAttendanceCheckpoint,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val app = context.applicationContext
        if (!isUserUnlocked(app)) return
        if (session.status != CollegeCheckpointManager.STATUS_ACTIVE ||
            session.gpsState != CollegeCheckpointManager.GPS_AUTHORIZED ||
            session.endedAtMs != null ||
            checkpoint.status != CollegeCheckpointManager.CP_OPEN
        ) {
            cancelForSession(app, session.sessionId)
            return
        }

        val delayMs = (checkpoint.dueAtMs - nowMs).coerceAtLeast(1_000L)
        val input = workDataOf(
            "session_id" to session.sessionId,
            "checkpoint_id" to checkpoint.checkpointId,
            "due_at_ms" to checkpoint.dueAtMs
        )
        val request = OneTimeWorkRequestBuilder<CollegeCheckpointWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(input)
            .build()

        runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork(
                uniqueWorkName(session.sessionId),
                ExistingWorkPolicy.REPLACE,
                request
            )
        }.onFailure { err ->
            Log.w(TAG, "WorkManager enqueue warning: ${err.message}")
        }

        scheduleAlarm(app, session.sessionId, checkpoint.checkpointId, checkpoint.dueAtMs, nowMs)
    }

    internal fun scheduleAlarm(
        context: Context,
        sessionId: String,
        checkpointId: String,
        dueAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildAlarmPendingIntent(app, sessionId, checkpointId, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            ?: return
        val triggerAt = maxOf(dueAtMs, nowMs + 1_000L)

        try {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (_: SecurityException) {
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi) }
        } catch (t: Throwable) {
            Log.w(TAG, "AlarmManager schedule warning: ${t.message}")
        }
    }

    fun cancelForSession(context: Context, sessionId: String) {
        val app = context.applicationContext
        if (sessionId.isBlank() || !isUserUnlocked(app)) return
        runCatching {
            WorkManager.getInstance(app).cancelUniqueWork(uniqueWorkName(sessionId))
        }
        runCatching {
            val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = buildAlarmPendingIntent(
                app,
                sessionId,
                "",
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                am.cancel(pi)
                pi.cancel()
            }
        }
    }

    private fun buildAlarmPendingIntent(
        context: Context,
        sessionId: String,
        checkpointId: String,
        flags: Int
    ): PendingIntent? {
        val intent = Intent(context, CollegeCheckpointAlarmReceiver::class.java).apply {
            action = ACTION_COLLEGE_CHECKPOINT_ALARM
            data = android.net.Uri.parse("strictrecords://college_checkpoint/$sessionId")
            putExtra("SESSION_ID", sessionId)
            if (checkpointId.isNotBlank()) putExtra("CHECKPOINT_ID", checkpointId)
        }
        return PendingIntent.getBroadcast(
            context,
            sessionId.hashCode() and 0x7fffffff,
            intent,
            flags
        )
    }
}
