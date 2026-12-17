package com.strictrecords.app

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.location.LocationManager
import android.os.Build
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CollegeCheckpointTest {

    private lateinit var context: Application

    private fun resetWorkManagerForTesting() {
        runCatching {
            val implClass = Class.forName("androidx.work.impl.WorkManagerImpl")
            val getInstance = implClass.methods.firstOrNull {
                it.name == "getInstance" && it.parameterCount == 1
            }
            val instance = runCatching { getInstance?.invoke(null, context) }.getOrNull()
            if (instance != null) {
                runCatching {
                    val getWorkDb = implClass.methods.firstOrNull { it.name == "getWorkDatabase" }
                    val db = getWorkDb?.invoke(instance)
                    db?.javaClass?.methods?.firstOrNull { it.name == "close" && it.parameterCount == 0 }?.invoke(db)
                }
            }
            for (fieldName in listOf("sDelegatedInstance", "sDefaultInstance")) {
                runCatching {
                    val f = implClass.getDeclaredField(fieldName)
                    f.isAccessible = true
                    f.set(null, null)
                }
            }
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetWorkManagerForTesting()
        runCatching {
            WorkManager.initialize(
                context,
                Configuration.Builder()
                    .setMinimumLoggingLevel(android.util.Log.DEBUG)
                    .build()
            )
        }
        StrictRecordsLocalDb.resetForTesting()
        CollegeCheckpointManager.resetForTesting(context)
        AppForegroundTracker.resetForTesting()
        CollegeCheckpointPromptDialog.dismissForTesting()

        // Grant foreground location permission by default; tests revoke explicitly when testing suspension
        Shadows.shadowOf(context).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val um = context.getSystemService(Context.USER_SERVICE) as? UserManager
        if (um != null) {
            Shadows.shadowOf(um).setUserUnlocked(true)
        }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm != null) {
            Shadows.shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            Shadows.shadowOf(lm).setLocationEnabled(true)
        }
    }

    @After
    fun tearDown() {
        WakeUpAlarmReceiver.flushPendingAlarmWorkForTesting()
        CollegeCheckpointPromptDialog.dismissForTesting()
        AppForegroundTracker.resetForTesting()
        CollegeCheckpointManager.resetForTesting(context)
        resetWorkManagerForTesting()
        StrictRecordsLocalDb.resetForTesting()
    }

    @Test
    fun manifestDoesNotDeclareBackgroundLocationPermission() {
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val perms = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertFalse(
            "ACCESS_BACKGROUND_LOCATION must never be declared",
            perms.contains("android.permission.ACCESS_BACKGROUND_LOCATION")
        )
    }

    @Test
    fun dbV9ToV10MigrationCreatesTablesAndEnforcesUniqueCheckpointIndex() {
        val dbFile = context.getDatabasePath(StrictRecordsLocalDb.DATABASE_NAME)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // Seed a minimal v9 database directly before opening via StrictRecordsLocalDb (v10)
        val legacyDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS proof_reviews (evidence_id TEXT PRIMARY KEY, date TEXT NOT NULL, user_id TEXT NOT NULL DEFAULT '', task_code TEXT NOT NULL, task_title TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'PENDING', file_path TEXT NOT NULL, submitted_at TEXT NOT NULL)")
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS scheduled_activities (activity_id TEXT PRIMARY KEY, type TEXT NOT NULL, date TEXT NOT NULL, title TEXT NOT NULL, scheduled_time TEXT NOT NULL, window_start TEXT NOT NULL, window_end TEXT NOT NULL, notification_time TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'SCHEDULED')")
        legacyDb.version = 9
        legacyDb.close()

        val localDb = StrictRecordsLocalDb.getInstance(context)
        val writable = localDb.writableDatabase
        assertEquals(10, writable.version)

        val tables = mutableSetOf<String>()
        writable.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
            while (c.moveToNext()) tables.add(c.getString(0))
        }
        assertTrue(tables.contains("college_attendance_sessions"))
        assertTrue(tables.contains("college_attendance_checkpoints"))

        val sessionCols = mutableSetOf<String>()
        writable.rawQuery("PRAGMA table_info(college_attendance_sessions)", null).use { c ->
            while (c.moveToNext()) sessionCols.add(c.getString(1))
        }
        assertTrue(sessionCols.contains("place_name"))
        assertTrue(sessionCols.contains("last_synced_at_ms"))

        val cpCols = mutableSetOf<String>()
        writable.rawQuery("PRAGMA table_info(college_attendance_checkpoints)", null).use { c ->
            while (c.moveToNext()) cpCols.add(c.getString(1))
        }
        assertTrue(cpCols.contains("last_synced_at_ms"))

        // Verify UNIQUE(session_id, checkpoint_index) rejects duplicate index with distinct checkpoint_id
        val now = 1_797_475_200_000L
        val cp1 = CollegeAttendanceCheckpoint("COL_CHK_COL_SES_20261217_01_01", "COL_SES_20261217_01", 1, now, now + 3_600_000L)
        val cpDup = CollegeAttendanceCheckpoint("DIFFERENT_ID_SAME_INDEX", "COL_SES_20261217_01", 1, now, now + 3_600_000L)
        assertTrue(localDb.insertCollegeAttendanceCheckpointIfAbsent(cp1))
        assertFalse(localDb.insertCollegeAttendanceCheckpointIfAbsent(cpDup))
        assertEquals(1, localDb.getCollegeCheckpointsForSession("COL_SES_20261217_01").size)
    }

    @Test
    fun startSessionAnchorsFirstCheckpointAtArrivalAndCompletionOpensNext60mInterval() {
        val arrivalMs = 1_797_479_820_000L // arbitrary non-clock-hour arrival
        val snap1 = CollegeCheckpointManager.startOrResumeSession(
            context = context,
            placeId = "place_sathyabama",
            placeName = "Sathyabama Institute",
            attendanceDate = "2026-12-17",
            timezoneId = "Asia/Kolkata",
            nowMs = arrivalMs,
            triggerSync = false
        )

        assertTrue(snap1.hasActiveSession)
        val session = snap1.session!!
        assertEquals("COL_SES_20261217_01", session.sessionId)
        assertEquals("Sathyabama Institute", session.placeName)
        assertEquals(arrivalMs, session.startedAtMs)

        val cp1 = snap1.currentCheckpoint!!
        assertEquals("COL_CHK_COL_SES_20261217_01_01", cp1.checkpointId)
        assertEquals(1, cp1.checkpointIndex)
        assertEquals(arrivalMs, cp1.windowStartMs)
        assertEquals(arrivalMs + 3_600_000L, cp1.dueAtMs)
        assertEquals(0, cp1.pointsAwarded)

        // Remaining time 15 minutes later = 45 minutes
        val tPlus15m = arrivalMs + 15 * 60_000L
        val midSnap = CollegeCheckpointManager.getStatusSnapshot(context, "2026-12-17", tPlus15m)
        assertEquals(45 * 60_000L, midSnap.remainingMs)
        assertEquals("45:00", midSnap.formattedCountdown)

        // Complete checkpoint #1 at +45m -> closes #1 (0 pts until approval) & opens #2 (+60m)
        val tPlus45m = arrivalMs + 45 * 60_000L
        val snap2 = CollegeCheckpointManager.completeCheckpoint(
            context = context,
            sessionId = session.sessionId,
            checkpointId = cp1.checkpointId,
            evidenceId = "ev_col_01",
            nowMs = tPlus45m,
            triggerSync = false
        )

        assertEquals(2, snap2.checkpoints.size)
        val closed1 = snap2.checkpoints[0]
        assertEquals(CollegeCheckpointManager.CP_SUBMITTED, closed1.status)
        assertEquals("ev_col_01", closed1.evidenceId)
        assertEquals(0, closed1.pointsAwarded)
        assertEquals(tPlus45m, closed1.closedAtMs)

        val cp2 = snap2.currentCheckpoint!!
        assertEquals("COL_CHK_COL_SES_20261217_01_02", cp2.checkpointId)
        assertEquals(2, cp2.checkpointIndex)
        assertEquals(tPlus45m, cp2.windowStartMs)
        assertEquals(tPlus45m + 3_600_000L, cp2.dueAtMs)
        assertEquals(0, cp2.pointsAwarded)

        // Explicit evidence approval grants points only after validation
        val approved1 = CollegeCheckpointManager.applyCheckpointApproval(
            context = context,
            checkpointId = cp1.checkpointId,
            approved = true,
            pointsAwarded = 8,
            nowMs = tPlus45m + 10_000L
        )
        assertEquals(CollegeCheckpointManager.CP_APPROVED, approved1?.status)
        assertEquals(8, approved1?.pointsAwarded)
    }

    @Test
    fun restartDoesNotDuplicateCheckpointsAndEndedSessionCreatesZeroNewCheckpoints() {
        val arrivalMs = 1_797_479_820_000L
        val first = CollegeCheckpointManager.startOrResumeSession(
            context = context,
            placeId = "place_sathyabama",
            placeName = "Sathyabama",
            attendanceDate = "2026-12-17",
            nowMs = arrivalMs,
            triggerSync = false
        )
        val second = CollegeCheckpointManager.startOrResumeSession(
            context = context,
            placeId = "place_sathyabama",
            placeName = "Sathyabama",
            attendanceDate = "2026-12-17",
            nowMs = arrivalMs + 120_000L,
            triggerSync = false
        )
        assertEquals(first.session?.sessionId, second.session?.sessionId)
        assertEquals(1, second.checkpoints.size)

        // End session
        val ended = CollegeCheckpointManager.endSession(
            context = context,
            sessionId = first.session?.sessionId,
            nowMs = arrivalMs + 600_000L,
            triggerSync = false
        )
        assertFalse(ended.hasActiveSession)
        assertEquals(CollegeCheckpointManager.STATUS_COMPLETED, ended.statusLabel)
        assertNull(ended.currentCheckpoint)

        // Reconciling hours later after session ended must create ZERO new checkpoints
        val afterHours = CollegeCheckpointManager.reconcile(
            context = context,
            nowMs = arrivalMs + 4 * 3_600_000L,
            triggerNotifications = false,
            evaluateGps = true
        )
        assertNull(afterHours)
        val allCps = StrictRecordsLocalDb.getInstance(context).getCollegeCheckpointsForSession(first.session!!.sessionId)
        assertEquals(1, allCps.size)
        assertEquals(CollegeCheckpointManager.CP_SUPERSEDED, allCps[0].status)
        assertEquals(0, allCps[0].pointsAwarded)
    }

    @Test
    fun gpsSuspensionPausesCheckpointsBriefJitterDoesNotSuspendAndRecoveryShiftsDueTime() {
        val t0 = 1_797_479_820_000L
        val start = CollegeCheckpointManager.startOrResumeSession(
            context = context,
            placeId = "place_sathyabama",
            placeName = "Sathyabama",
            attendanceDate = "2026-12-17",
            nowMs = t0,
            triggerSync = false
        )
        val sid = start.session!!.sessionId

        // Brief jitter does NOT suspend
        val afterJitter = CollegeCheckpointManager.updateGpsState(
            context = context,
            sessionId = sid,
            authorized = false,
            reason = "BRIEF_SIGNAL_DIP",
            isBriefJitter = true,
            nowMs = t0 + 300_000L,
            triggerSync = false
        )
        assertEquals(CollegeCheckpointManager.STATUS_ACTIVE, afterJitter.statusLabel)
        assertEquals(CollegeCheckpointManager.GPS_AUTHORIZED, afterJitter.gpsState)

        // Genuine permission revocation via reconcile triggers PAUSED_GPS_SUSPENDED
        Shadows.shadowOf(context).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val tPause = t0 + 1_200_000L // +20m
        val paused = CollegeCheckpointManager.reconcile(
            context = context,
            nowMs = tPause,
            triggerNotifications = false,
            evaluateGps = true
        )!!
        assertEquals(CollegeCheckpointManager.STATUS_PAUSED_GPS_SUSPENDED, paused.statusLabel)
        assertEquals(CollegeCheckpointManager.GPS_SUSPENDED, paused.gpsState)
        assertEquals(40 * 60_000L, paused.remainingMs) // frozen at 40m

        // Completing a checkpoint while GPS is suspended must NOT open checkpoint #2
        val whilePausedComplete = CollegeCheckpointManager.completeCheckpoint(
            context = context,
            sessionId = sid,
            evidenceId = "ev_paused",
            nowMs = tPause + 60_000L,
            triggerSync = false
        )
        assertNull(whilePausedComplete.currentCheckpoint)
        assertEquals(1, whilePausedComplete.checkpoints.size)

        // End session 1 cleanly and flush pending alarm work without tearing down the shared SQLite singleton mid-test
        WakeUpAlarmReceiver.flushPendingAlarmWorkForTesting()
        CollegeCheckpointManager.endSession(
            context = context,
            sessionId = sid,
            nowMs = tPause + 120_000L,
            triggerSync = false
        )
        WakeUpAlarmReceiver.flushPendingAlarmWorkForTesting()

        // Now test shifting due_at_ms on a fresh session on 2026-12-18 with an OPEN checkpoint
        CollegeCheckpointManager.resetForTesting(context)
        Shadows.shadowOf(context).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val s2 = CollegeCheckpointManager.startOrResumeSession(
            context = context,
            placeId = "place_sathyabama",
            placeName = "Sathyabama",
            attendanceDate = "2026-12-18",
            nowMs = t0,
            triggerSync = false
        ).session!!
        val originalDue = t0 + 3_600_000L

        CollegeCheckpointManager.updateGpsState(
            context = context,
            sessionId = s2.sessionId,
            authorized = false,
            reason = "LOCATION_PROVIDER_DISABLED",
            isBriefJitter = false,
            nowMs = t0 + 1_000_000L,
            triggerSync = false
        )
        val tRecover = t0 + 1_900_000L // paused for 900_000ms (15m)
        val recovered = CollegeCheckpointManager.updateGpsState(
            context = context,
            sessionId = s2.sessionId,
            authorized = true,
            reason = "GPS_RESTORED",
            isBriefJitter = false,
            nowMs = tRecover,
            triggerSync = false
        )
        assertEquals(CollegeCheckpointManager.STATUS_ACTIVE, recovered.statusLabel)
        assertEquals(CollegeCheckpointManager.GPS_AUTHORIZED, recovered.gpsState)
        assertEquals(900_000L, recovered.session?.totalPausedMs)
        assertEquals(originalDue + 900_000L, recovered.currentCheckpoint?.dueAtMs)
    }

    @Test
    fun missedCheckpointsReconcileCleanlyWithoutFabricatingSubmissionsOrPoints() {
        val t0 = 1_797_479_820_000L
        val started = CollegeCheckpointManager.startOrResumeSession(
            context = context,
            placeId = "place_sathyabama",
            placeName = "Sathyabama",
            attendanceDate = "2026-12-17",
            nowMs = t0,
            triggerSync = false
        )
        val sid = started.session!!.sessionId

        // Ensure backgrounded so notification posts cleanly without Activity
        AppForegroundTracker.setForegroundStateForTesting(false)

        // Jump ahead 2h 20m -> cp #1 and cp #2 missed, only cp #3 open
        val tLater = t0 + (2 * 3_600_000L) + (20 * 60_000L)
        val reconciled = CollegeCheckpointManager.reconcile(
            context = context,
            nowMs = tLater,
            triggerNotifications = true,
            evaluateGps = true
        )!!

        val cps = reconciled.checkpoints
        assertEquals(3, cps.size)
        assertEquals(CollegeCheckpointManager.CP_MISSED_EXPIRED, cps[0].status)
        assertEquals(0, cps[0].pointsAwarded)
        assertNull(cps[0].submittedAtMs)
        assertEquals(CollegeCheckpointManager.CP_MISSED_EXPIRED, cps[1].status)
        assertEquals(0, cps[1].pointsAwarded)
        assertNull(cps[1].submittedAtMs)

        val current = reconciled.currentCheckpoint!!
        assertEquals("COL_CHK_${sid}_03", current.checkpointId)
        assertEquals(CollegeCheckpointManager.CP_OPEN, current.status)
        assertEquals(t0 + 2 * 3_600_000L, current.windowStartMs)
        assertEquals(t0 + 3 * 3_600_000L, current.dueAtMs)
        assertEquals(0, current.pointsAwarded)
        assertEquals(2, reconciled.missedCount)
        assertEquals(0, reconciled.completedCount)
    }

    @Test
    fun backgroundPostsSafeNotificationWithPendingIntentAndForegroundShowsCompactDialog() {
        val t0 = 1_797_479_820_000L
        CollegeCheckpointManager.startOrResumeSession(
            context = context,
            placeId = "place_sathyabama",
            placeName = "Sathyabama",
            attendanceDate = "2026-12-17",
            nowMs = t0,
            triggerSync = false
        )

        // 1. Background: posts standard notification with PendingIntent.getActivity, NO fullScreenIntent
        AppForegroundTracker.setForegroundStateForTesting(false)
        CollegeCheckpointManager.reconcile(
            context = context,
            nowMs = t0 + 3_600_000L + 5_000L,
            triggerNotifications = true,
            evaluateGps = true
        )

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val postedNotifs = Shadows.shadowOf(nm).allNotifications
        assertEquals(1, postedNotifs.size)
        val notif = postedNotifs[0]
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            assertEquals(CollegeCheckpointNotifier.CHANNEL_ID, notif.channelId)
        }
        assertNull("Background checkpoint notification must NEVER use fullScreenIntent", notif.fullScreenIntent)
        assertNotNull("Background checkpoint notification must include PendingIntent.getActivity", notif.contentIntent)
        val shadowPi = Shadows.shadowOf(notif.contentIntent)
        assertTrue(shadowPi.isActivity)
        assertEquals(CollegeCheckpointNotifier.ACTION_OPEN_COLLEGE_CHECKPOINT, shadowPi.savedIntent.action)
        assertEquals(MainActivity::class.java.name, shadowPi.savedIntent.component?.className)

        // 2. Foreground: shows compact in-app dialog instead of background notification
        nm.cancelAll()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        AppForegroundTracker.setForegroundStateForTesting(true, activity)
        CollegeCheckpointManager.reconcile(
            context = context,
            nowMs = t0 + 2 * 3_600_000L + 5_000L,
            triggerNotifications = true,
            evaluateGps = true
        )
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue("Foreground checkpoint boundary should show compact in-app dialog", CollegeCheckpointPromptDialog.isShowing())
        assertEquals(0, Shadows.shadowOf(nm).allNotifications.size)
    }

    @Test
    fun bootReceiverDirectBootGuardDefersWhenLockedAndReconcilesWhenUnlocked() {
        val t0 = System.currentTimeMillis()
        val snap = CollegeCheckpointManager.startOrResumeSession(
            context = context,
            placeId = "place_sathyabama",
            placeName = "Sathyabama",
            nowMs = t0,
            triggerSync = false
        )
        val sessionId = snap.session!!.sessionId

        // Simulate Direct Boot locked state -> LOCKED_BOOT_COMPLETED must return cleanly without touching DB
        val um = context.getSystemService(Context.USER_SERVICE) as UserManager
        Shadows.shadowOf(um).setUserUnlocked(false)
        assertFalse(CollegeCheckpointScheduler.isUserUnlocked(context))

        val receiver = StrictRecordsBootReceiver()
        receiver.onReceive(context, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        // Should not crash or cancel existing work

        // Unlock -> BOOT_COMPLETED reconciles checkpoints, schedules College Music Pass midnight reset, & ensures WorkManager + AlarmManager
        Shadows.shadowOf(um).setUserUnlocked(true)
        assertTrue(CollegeCheckpointScheduler.isUserUnlocked(context))
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        WakeUpAlarmReceiver.flushPendingAlarmWorkForTesting()
        Thread.getAllStackTraces().keys
            .filter { it.name == "StrictRecords-BootA11y" }
            .forEach { runCatching { it.join(2_000L) } }

        val wm = WorkManager.getInstance(context)
        val workInfos = wm
            .getWorkInfosForUniqueWork(CollegeCheckpointScheduler.uniqueWorkName(sessionId))
            .get(5, TimeUnit.SECONDS)
        assertTrue(workInfos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING })

        val midnightResetInfos = wm
            .getWorkInfosForUniqueWork("sr_college_music_pass_midnight_reset")
            .get(5, TimeUnit.SECONDS)
        assertTrue(
            "StrictRecordsBootReceiver must schedule CollegeMusicPassManager midnight reset",
            midnightResetInfos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        )

        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        assertTrue(Shadows.shadowOf(am).scheduledAlarms.isNotEmpty())
    }

    @Test
    fun activeCollegeSessionSuppressesLegacyFixedClockHourAlarms() {
        val db = StrictRecordsLocalDb.getInstance(context)
        val today = db.nowDate()
        val t0 = db.authoritativeNowMs()

        // Start active rolling college session for today
        CollegeCheckpointManager.startOrResumeSession(
            context = context,
            placeId = "place_sathyabama",
            placeName = "Sathyabama",
            attendanceDate = today,
            nowMs = t0,
            triggerSync = false
        )

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancelAll()

        // Fire legacy ACTION_HOURLY_CHECKPOINT -> must be suppressed
        val receiver = WakeUpAlarmReceiver()
        receiver.onReceive(
            context,
            Intent(WakeUpAlarmReceiver.ACTION_HOURLY_CHECKPOINT).apply {
                putExtra("HOUR_SLOT", "10:00-11:00")
            }
        )
        assertEquals(0, Shadows.shadowOf(nm).allNotifications.size)
    }
}
