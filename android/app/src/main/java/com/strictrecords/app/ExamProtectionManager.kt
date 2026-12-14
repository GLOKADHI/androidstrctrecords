@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.ExistingPeriodicWorkPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Durable, silent exam state. It never stops the Android process or launches an Activity. */
internal object ExamProtectionManager {
    private const val PREFS="confirmed_exam_protection"
    private const val ACTION="com.strictrecords.app.EXAM_PROTECTION_BOUNDARY"
    private fun prefs(c: Context)=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    fun snapshot(c: Context)=runCatching {JSONObject(prefs(c).getString("snapshot","{}")!!)}.getOrDefault(JSONObject())
    fun active(c: Context,now: Long=StrictRecordsLocalDb.getInstance(c).authoritativeNowMs())=ExamProtectionRules.active(snapshot(c),now)
    fun isSuspended(c: Context)=active(c)!=null

    @Synchronized fun applyConfirmedSnapshot(c: Context,incoming: JSONObject): Boolean {
        if(incoming.optString("authority")!="BACKEND" || !incoming.optBoolean("full_snapshot"))return false
        val old=snapshot(c).optJSONArray("records") ?: JSONArray()
        val fresh=incoming.optJSONArray("records") ?: return false
        if(snapshot(c).optString("account_id").isNotBlank() && snapshot(c).optString("account_id")!=incoming.optString("account_id"))return false
        val versions=(0 until fresh.length()).mapNotNull {fresh.optJSONObject(it)}.associate {it.optString("booking_id") to it.optInt("version")}
        for(i in 0 until old.length()) {
            val record=old.optJSONObject(i) ?: continue
            val version=versions[record.optString("booking_id")] ?: return false
            if(version<record.optInt("version"))return false
        }
        PrebookingProjection.apply(c,incoming)
        if(!prefs(c).edit().putString("snapshot",incoming.toString()).commit())return false
        scheduleSync(c)
        reconcile(c,"backend_sync");return true
    }

    @Synchronized fun reconcile(context: Context,source: String) {
        val c=context.applicationContext;val state=snapshot(c);val now=StrictRecordsLocalDb.getInstance(c).authoritativeNowMs()
        val active=ExamProtectionRules.active(state,now)
        val previous=prefs(c).getBoolean("suspended",false)
        if(active!=null) {
            prefs(c).edit().putBoolean("suspended",true).putLong("resume_at",active.resumeMs).apply()
            StrictEnforcementService.activeInstance?.pauseForExamProtection()
            FloatingDisciplineBotOverlay.hide();StrictBotOverlayController.hidePopupImmediate()
            FloatingAccessibilityCountdownOverlay.hide()
            StrictBotReminderPopup.dismissForExamProtection()
            val nm=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if(Build.VERSION.SDK_INT>=23) nm.activeNotifications.filter {
                if(Build.VERSION.SDK_INT>=26) it.notification.channelId in setOf(WakeUpAlarmReceiver.CHANNEL_ID,"strictrecords_hourly_checkins","strictbot_reminders") else false
            }.forEach {nm.cancel(it.id)}
            if(!previous)log(c,"AUTHORIZED_EXAM_SUSPENSION",source,active.examIds)
        } else {
            prefs(c).edit().putBoolean("suspended",false).remove("resume_at").apply()
            if(previous) {
                log(c,"AUTHORIZED_EXAM_RESUMED",source,emptyList())
                StrictEnforcementService.activeInstance?.resumeAfterExamProtection()
                val pm=c.getSystemService(Context.POWER_SERVICE) as PowerManager
                val keyguard=c.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                if(StrictEnforcementService.activeInstance==null && pm.isInteractive && !keyguard.isKeyguardLocked)
                    StrictEnforcementService.start(c)
                resumeNotification(c)
            }
        }
        schedule(c,state,now)
    }

    private fun schedule(c: Context,state: JSONObject,now: Long) {
        val alarm=c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pending=PendingIntent.getBroadcast(c,8462,Intent(c,ExamProtectionReceiver::class.java).setAction(ACTION),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        alarm.cancel(pending)
        val next=ExamProtectionRules.nextBoundary(state,now)
        if(next==null){WorkManager.getInstance(c).cancelUniqueWork("exam-protection-boundary");return}
        var exact=Build.VERSION.SDK_INT<31 || alarm.canScheduleExactAlarms()
        val wallBoundary=System.currentTimeMillis()+(next-now)
        if(exact) {
            try {alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,wallBoundary,pending)}
            catch(_: SecurityException){exact=false;alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,wallBoundary,pending)}
        } else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,wallBoundary,pending)
        prefs(c).edit().putLong("scheduled_boundary",next).putBoolean("exact_alarm_available",exact).apply()
        val work=OneTimeWorkRequestBuilder<ExamProtectionWorker>().setInitialDelay((next-now).coerceAtLeast(0),TimeUnit.MILLISECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork("exam-protection-boundary",ExistingWorkPolicy.REPLACE,work)
    }

    fun scheduleSync(c: Context) {
        if(!StrictRecordsLocalDb.getInstance(c).isDeviceRegistered())return
        val work=PeriodicWorkRequestBuilder<PrebookingSyncWorker>(15,TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("confirmed-prebooking-sync",ExistingPeriodicWorkPolicy.KEEP,work)
    }

    private fun log(c: Context,event: String,source: String,ids: List<String>) {
        val entries=runCatching {JSONArray(prefs(c).getString("events","[]"))}.getOrDefault(JSONArray())
        val trimmed=JSONArray();for(i in maxOf(0,entries.length()-99) until entries.length())trimmed.put(entries.get(i))
        trimmed.put(JSONObject().put("event",event).put("at_ms",System.currentTimeMillis()).put("source",source).put("exam_ids",JSONArray(ids)))
        prefs(c).edit().putString("events",trimmed.toString()).commit()
        Log.i("ExamProtection","$event source=$source exam_count=${ids.size}")
    }

    private fun resumeNotification(c: Context) {
        if(Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return
        val nm=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel="exam_protection_status"
        if(Build.VERSION.SDK_INT>=26)nm.createNotificationChannel(NotificationChannel(channel,"Exam protection",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(c,8463,Intent(c,MainActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        nm.notify(8463,NotificationCompat.Builder(c,channel).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("StrictRecords — Exam protection ended").setContentText("Your monitoring and routine schedules have resumed where permitted.")
            .setContentIntent(open).setAutoCancel(true).build())
    }
}

class ExamProtectionReceiver: BroadcastReceiver() {
    override fun onReceive(context: Context,intent: Intent) {
        val pending=goAsync()
        Thread {try {ExamProtectionManager.reconcile(context,"alarm_or_system_${intent.action}")}finally {pending.finish()}}.start()
    }
}

class ExamProtectionWorker(context: Context,parameters: WorkerParameters): Worker(context,parameters) {
    override fun doWork(): Result {
        ExamProtectionManager.reconcile(applicationContext,"persistent_work")
        return Result.success()
    }
}

class PrebookingSyncWorker(context: Context,parameters: WorkerParameters): Worker(context,parameters) {
    override fun doWork(): Result {
        ExamProtectionManager.reconcile(applicationContext,"persistent_sync_before_network")
        return try {PrebookingClient.sync(applicationContext);Result.success()}catch(_: Exception){Result.retry()}
    }
}
