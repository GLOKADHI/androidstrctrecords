package com.strictrecords.app

import android.content.Context
import android.media.session.PlaybackState
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BackgroundMusicRestrictionTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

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

    @org.junit.Before
    fun setUp() {
        resetWorkManagerForTesting()
        runCatching {
            WorkManager.initialize(
                context,
                Configuration.Builder()
                    .setMinimumLoggingLevel(android.util.Log.DEBUG)
                    .build()
            )
        }
        EducationalVideoPlaybackTracker.resetForTesting()
        StrictRecordsLocalDb.resetForTesting()
    }

    @After
    fun tearDown() {
        EducationalVideoPlaybackTracker.resetForTesting()
        FamilyModeManager.clearSession(context)
        context.getSharedPreferences("confirmed_exam_protection", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("strict_session_participant", Context.MODE_PRIVATE).edit().clear().commit()
        runCatching { ExamProtectionManager.reconcile(context, "test_teardown") }
        runCatching { WorkManager.getInstance(context).cancelUniqueWork("exam-protection-boundary") }
        runCatching {
            val db = StrictRecordsLocalDb.getInstance(context)
            db.setConfigValue("emergency_restriction_active", "false")
            db.setConfigValue("remote_app_locks", "{}")
            db.writableDatabase.execSQL("DELETE FROM gym_mode_sessions")
            db.writableDatabase.execSQL("DELETE FROM scheduled_activities")
        }
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        resetWorkManagerForTesting()
        StrictRecordsLocalDb.resetForTesting()
    }

    @Test
    fun testMonitoredMusicPackages() {
        // Spotify packages
        assertTrue(BackgroundMusicRestrictionManager.isMonitoredMusicPackage("com.spotify.music"))
        assertTrue(BackgroundMusicRestrictionManager.isMonitoredMusicPackage("com.spotify.lite"))

        // Samsung Music
        assertTrue(BackgroundMusicRestrictionManager.isMonitoredMusicPackage("com.sec.android.app.music"))

        // Other supported music apps
        assertTrue(BackgroundMusicRestrictionManager.isMonitoredMusicPackage("com.gaana"))
        assertTrue(BackgroundMusicRestrictionManager.isMonitoredMusicPackage("com.jio.media.jiobeats"))

        // StrictRecords must never be treated as an external music app
        assertFalse(BackgroundMusicRestrictionManager.isMonitoredMusicPackage("com.strictrecords.app"))

        // Unrelated apps
        assertFalse(BackgroundMusicRestrictionManager.isMonitoredMusicPackage("com.google.android.youtube"))
        assertFalse(BackgroundMusicRestrictionManager.isMonitoredMusicPackage("com.android.chrome"))
        assertFalse(BackgroundMusicRestrictionManager.isMonitoredMusicPackage(""))
    }

    @Test
    fun testMusicAccessDecisionThresholds() {
        // Spotify: requires 60 points
        val spotifyDenied = DisciplineScoringRules.evaluateRestrictionDecision(59, "com.spotify.music")
        assertTrue("Spotify should be restricted at score 59", spotifyDenied.isRestricted)
        assertEquals(60, spotifyDenied.requiredScore)
        assertEquals(1, spotifyDenied.remainingPoints)

        val spotifyAllowed = DisciplineScoringRules.evaluateRestrictionDecision(60, "com.spotify.music")
        assertFalse("Spotify should be permitted at score 60", spotifyAllowed.isRestricted)
        assertEquals("ALLOWED", spotifyAllowed.action)

        val spotifyHighScore = DisciplineScoringRules.evaluateRestrictionDecision(85, "com.spotify.music")
        assertFalse("Spotify should be permitted at score 85", spotifyHighScore.isRestricted)

        // Samsung Music: requires 60 points
        val samsungDenied = DisciplineScoringRules.evaluateRestrictionDecision(59, "com.sec.android.app.music")
        assertTrue("Samsung Music should be restricted at score 59", samsungDenied.isRestricted)
        assertEquals(60, samsungDenied.requiredScore)

        val samsungAllowed = DisciplineScoringRules.evaluateRestrictionDecision(60, "com.sec.android.app.music")
        assertFalse("Samsung Music should be permitted at score 60", samsungAllowed.isRestricted)

        // Gaana & JioSaavn: require 60 points
        val gaanaDenied = DisciplineScoringRules.evaluateRestrictionDecision(50, "com.gaana")
        assertTrue(gaanaDenied.isRestricted)
        assertEquals(60, gaanaDenied.requiredScore)

        val jioSaavnAllowed = DisciplineScoringRules.evaluateRestrictionDecision(60, "com.jio.media.jiobeats")
        assertFalse(jioSaavnAllowed.isRestricted)

        // Non-music app (YouTube): requires 80 points
        val ytAt60 = DisciplineScoringRules.evaluateRestrictionDecision(60, "com.google.android.youtube")
        assertTrue("YouTube requires 80 points, so restricted at score 60", ytAt60.isRestricted)
        assertEquals(80, ytAt60.requiredScore)
    }

    @Test
    fun testWakeUpPlaybackIsolation() {
        // WakeUpPlaybackService package must not be classified as a music package
        assertFalse(BackgroundMusicRestrictionManager.isMonitoredMusicPackage("com.strictrecords.app"))
        
        // WakeUp verification active state protects playback audio
        assertFalse(WakeUpPlaybackService.isPlaybackActive())
    }

    @Test
    fun testMonitoredMusicPackagesListContainsExpectedPackages() {
        val packages = BackgroundMusicRestrictionManager.MONITORED_MUSIC_PACKAGES
        assertTrue(packages.contains("com.spotify.music"))
        assertTrue(packages.contains("com.spotify.lite"))
        assertTrue(packages.contains("com.sec.android.app.music"))
        assertTrue(packages.contains("com.gaana"))
        assertTrue(packages.contains("com.jio.media.jiobeats"))
        assertFalse(packages.contains("com.strictrecords.app"))
    }

    @Test
    fun testMediaAccessProbeStatusesAndUnexposedPlaybackDetection() {
        // 1. Missing NotificationListener permission
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        val missingResult = MediaAccessProbe.inspect(context, CollegeMusicPassManager.DEFAULT_MUSIC_PACKAGES)
        assertEquals(MediaAccessProbe.MediaAccessStatus.LISTENER_PERMISSION_MISSING, missingResult.status)

        // 2. NotificationListener enabled via Settings.Secure -> AVAILABLE when idle
        val componentFlat = StrictMediaNotificationListener.getComponentName(context).flattenToString()
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", componentFlat)
        assertTrue(MediaAccessProbe.isNotificationListenerEnabled(context))

        // 3. SecurityException on MediaSessionManager -> LISTENER_PERMISSION_MISSING
        val secEx = MediaAccessProbe.inspectObserved(
            listenerEnabled = true,
            observedSessions = emptyList(),
            allowlistedPackages = CollegeMusicPassManager.DEFAULT_MUSIC_PACKAGES,
            securityException = true
        )
        assertEquals(MediaAccessProbe.MediaAccessStatus.LISTENER_PERMISSION_MISSING, secEx.status)

        // 4. Allowlisted app has active MediaController with null PlaybackState -> UNAVAILABLE_UNEXPOSED
        val nullPlayback = MediaAccessProbe.inspectObserved(
            listenerEnabled = true,
            observedSessions = listOf(
                MediaAccessProbe.ObservedControllerInfo("com.spotify.music", playbackState = null, hasUsablePlaybackState = false)
            ),
            allowlistedPackages = CollegeMusicPassManager.DEFAULT_MUSIC_PACKAGES
        )
        assertEquals(MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED, nullPlayback.status)
        assertTrue("com.spotify.music" in nullPlayback.unexposedActivePackages)

        // 5. Allowlisted app in foreground with active OS audio but no controller -> UNAVAILABLE_UNEXPOSED
        val fgAudioUnexposed = MediaAccessProbe.inspectObserved(
            listenerEnabled = true,
            observedSessions = emptyList(),
            allowlistedPackages = CollegeMusicPassManager.DEFAULT_MUSIC_PACKAGES,
            foregroundPackage = "com.sec.android.app.music",
            isAudioActive = true
        )
        assertEquals(MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED, fgAudioUnexposed.status)
        assertTrue("com.sec.android.app.music" in fgAudioUnexposed.unexposedActivePackages)

        // 6. Allowlisted app open in foreground WITHOUT audio playback -> AVAILABLE (not false-positive unavailable)
        val openWithoutPlayback = MediaAccessProbe.inspectObserved(
            listenerEnabled = true,
            observedSessions = emptyList(),
            allowlistedPackages = CollegeMusicPassManager.DEFAULT_MUSIC_PACKAGES,
            foregroundPackage = "com.spotify.music",
            isAudioActive = false
        )
        assertEquals(MediaAccessProbe.MediaAccessStatus.AVAILABLE, openWithoutPlayback.status)
    }

    @Test
    fun testBufferingAndConnectingReconciliationWithCollegeMusicPass() {
        assertTrue(MediaRestrictionPolicyEngine.isPlaybackStateActive(PlaybackState.STATE_PLAYING))
        assertTrue(MediaRestrictionPolicyEngine.isPlaybackStateActive(PlaybackState.STATE_BUFFERING))
        assertTrue(MediaRestrictionPolicyEngine.isPlaybackStateActive(PlaybackState.STATE_CONNECTING))

        assertTrue(MediaRestrictionPolicyEngine.isPlaybackConsumingAllowance(PlaybackState.STATE_PLAYING))
        assertFalse(MediaRestrictionPolicyEngine.isPlaybackConsumingAllowance(PlaybackState.STATE_BUFFERING))
        assertFalse(MediaRestrictionPolicyEngine.isPlaybackConsumingAllowance(PlaybackState.STATE_CONNECTING))

        assertTrue(MediaRestrictionPolicyEngine.isPlaybackTransitionalIntent(PlaybackState.STATE_BUFFERING))
        assertTrue(MediaRestrictionPolicyEngine.isPlaybackTransitionalIntent(PlaybackState.STATE_CONNECTING))
        assertFalse(MediaRestrictionPolicyEngine.isPlaybackTransitionalIntent(PlaybackState.STATE_PLAYING))

        assertEquals(
            CollegeMusicPassManager.PlaybackDetectionState.BUFFERING,
            MediaRestrictionPolicyEngine.toDetectionState(PlaybackState.STATE_BUFFERING)
        )
        assertEquals(
            CollegeMusicPassManager.PlaybackDetectionState.BUFFERING,
            MediaRestrictionPolicyEngine.toDetectionState(PlaybackState.STATE_CONNECTING)
        )
        assertEquals(
            CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE,
            MediaRestrictionPolicyEngine.toDetectionState(null)
        )
    }

    @Test
    fun testPriorityOrderBlocksVlcSunNxtGymEduAndRewardsUnderHigherLocks() {
        val ist = TimeZone.getTimeZone("Asia/Kolkata")
        val vlcDayWall = Calendar.getInstance(ist).apply {
            set(2026, Calendar.NOVEMBER, 8, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val sunNxtWindowWall = Calendar.getInstance(ist).apply {
            set(2026, Calendar.DECEMBER, 17, 20, 45, 0) // 8:45 PM IST (inside 8:25-9:35 PM)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        // Sanity: outside restrictions, VLC on 2026-11-08 and SUN NXT during window are permitted
        assertEquals(
            MediaRestrictionPolicyEngine.DECISION_ALLOWED,
            MediaRestrictionPolicyEngine.evaluateMediaPermission(
                packageName = "org.videolan.vlc",
                mediaState = "PLAYING",
                sessionPhase = "INACTIVE",
                pointsBalance = 0,
                activeReward = false,
                authorizationSource = "NONE",
                nowMs = vlcDayWall
            ).decision
        )
        assertEquals(
            MediaRestrictionPolicyEngine.DECISION_ALLOWED_BY_SUNNXT_SCHEDULE,
            MediaRestrictionPolicyEngine.evaluateMediaPermission(
                packageName = "com.suntv.sunnxt",
                mediaState = "PLAYING",
                sessionPhase = "INACTIVE",
                pointsBalance = 0,
                activeReward = false,
                authorizationSource = "NONE",
                nowMs = sunNxtWindowWall
            ).decision
        )

        // 1. VLC and SUN NXT must NOT bypass STRICT_SESSION FOCUS_ACTIVE or REMOTE_PC_LOCK
        for (pkg in listOf("org.videolan.vlc", "com.suntv.sunnxt")) {
            val wall = if (pkg == "org.videolan.vlc") vlcDayWall else sunNxtWindowWall
            val focusBlocked = MediaRestrictionPolicyEngine.evaluateMediaPermission(
                packageName = pkg,
                mediaState = "PLAYING",
                sessionPhase = "FOCUS_ACTIVE",
                pointsBalance = 100,
                activeReward = false,
                authorizationSource = "NONE",
                isEducationalVideoAllowed = true,
                educationalRemainingSec = 300,
                nowMs = wall
            )
            assertEquals(MediaRestrictionPolicyEngine.DECISION_BLOCKED, focusBlocked.decision)
            assertEquals("STRICT_SESSION_FOCUS_ACTIVE", focusBlocked.authorizationSource)

            val remoteBlocked = MediaRestrictionPolicyEngine.evaluateMediaPermission(
                packageName = pkg,
                mediaState = "PLAYING",
                sessionPhase = "INACTIVE",
                pointsBalance = 100,
                activeReward = true,
                authorizationSource = "YOUTUBE_REWARD",
                isRemoteExplicitlyLocked = true,
                nowMs = wall
            )
            assertEquals(MediaRestrictionPolicyEngine.DECISION_BLOCKED, remoteBlocked.decision)
            assertEquals("REMOTE_PC_LOCK", remoteBlocked.authorizationSource)
        }

        // YOUTUBE_REWARD and GYM_MODE_MUSIC must NOT bypass isHigherPriorityLockActive or REMOTE_PC_LOCK
        val ytHigherBlocked = MediaRestrictionPolicyEngine.evaluateMediaPermission(
            packageName = "com.google.android.youtube",
            mediaState = "PLAYING",
            sessionPhase = "INACTIVE",
            pointsBalance = 100,
            activeReward = true,
            authorizationSource = "YOUTUBE_REWARD",
            rewardExpiryMs = sunNxtWindowWall + 300_000L,
            nowMs = sunNxtWindowWall,
            isHigherPriorityLockActive = true,
            higherPriorityLockSource = "EXAM_PROTECTION"
        )
        assertEquals(MediaRestrictionPolicyEngine.DECISION_BLOCKED, ytHigherBlocked.decision)
        assertEquals("EXAM_PROTECTION", ytHigherBlocked.authorizationSource)

        // 2. evaluateLivePackage must block GYM_MODE_MUSIC, EDUCATIONAL_VIDEO, and SUN_NXT
        //    under Emergency, ExamProtectionManager, and FamilyModeManager
        val db = StrictRecordsLocalDb.getInstance(context)
        val nowMs = System.currentTimeMillis()
        db.ensureGymModeTablesCreated()
        db.writableDatabase.execSQL(
            "INSERT OR REPLACE INTO gym_mode_sessions (session_id, gym_activity_id, activation_time_ms, access_expiry_ms, proof_deadline_ms, status, toggled_off_early, created_at) VALUES ('gym_test_1', 'act_gym', ?, ?, ?, 'ACTIVE', 0, '2026-12-17')",
            arrayOf<Any>(nowMs - 60_000L, nowMs + 3_600_000L, nowMs + 3_600_000L)
        )
        EducationalVideoPlaybackTracker.startTracking("vid_test_11", 600)

        // Confirm Gym & Educational are allowed before higher lock
        assertTrue(MediaRestrictionPolicyEngine.evaluateLivePackage(context, "com.spotify.music", "PLAYING").isPermitted)
        assertTrue(MediaRestrictionPolicyEngine.evaluateLivePackage(context, "com.google.android.youtube", "PLAYING").isPermitted)

        // A) Emergency restriction blocks Gym Music, Educational Video, and SUN NXT
        db.setConfigValue("emergency_restriction_active", "true")
        for (pkg in listOf("com.spotify.music", "com.google.android.youtube", "com.suntv.sunnxt")) {
            val res = MediaRestrictionPolicyEngine.evaluateLivePackage(context, pkg, "PLAYING")
            assertTrue("$pkg must be blocked under Emergency restriction", res.isBlockedOrExpired)
            assertEquals("EMERGENCY_RESTRICTION", res.authorizationSource)
        }
        db.setConfigValue("emergency_restriction_active", "false")

        // B) ExamProtectionManager blocks Gym Music, Educational Video, and SUN NXT
        val examSnapshot = JSONObject().apply {
            put("authority", "BACKEND")
            put("full_snapshot", true)
            put("account_id", "user_lok")
            put("records", JSONArray().put(JSONObject().apply {
                put("booking_id", "exam_1")
                put("kind", "EXAM")
                put("status", "CONFIRMED")
                put("version", 1)
                put("start", db.formatMsToIso(nowMs - 60_000L))
                put("end", db.formatMsToIso(nowMs + 3_600_000L))
                put("source_import_id", "imp_exam_1")
                put("fields", JSONObject().put("exam_name", JSONObject().put("normalized", "Midterm Exam")))
            }))
            put("protection_windows", JSONArray().put(JSONObject().apply {
                put("start_ms", nowMs - 60_000L)
                put("resume_ms", nowMs + 3_600_000L)
                put("exam_ids", JSONArray().put("exam_1"))
                put("versions", JSONObject().put("exam_1", 1))
            }))
        }
        assertTrue(ExamProtectionManager.applyConfirmedSnapshot(context, examSnapshot))
        for (pkg in listOf("com.spotify.music", "com.google.android.youtube", "com.suntv.sunnxt")) {
            val res = MediaRestrictionPolicyEngine.evaluateLivePackage(context, pkg, "PLAYING")
            assertTrue("$pkg must be blocked under ExamProtectionManager", res.isBlockedOrExpired)
            assertEquals("EXAM_PROTECTION", res.authorizationSource)
        }
        context.getSharedPreferences("confirmed_exam_protection", Context.MODE_PRIVATE).edit().clear().commit()

        // C) FamilyModeManager blocks Gym Music, Educational Video, and SUN NXT
        val familySnapshot = JSONObject().apply {
            put("session_id", "fam_1")
            put("account_id", "user_lok")
            put("date", db.nowDate())
            put("start_time", "20:00")
            put("end_time", "22:00")
            put("start_ms", nowMs - 60_000L)
            put("end_ms", nowMs + 3_600_000L)
            put("duration_minutes", 60)
            put("status", FamilyModeRules.STATUS_ACTIVE)
        }
        assertTrue(FamilyModeManager.applySessionSnapshot(context, familySnapshot))
        for (pkg in listOf("com.spotify.music", "com.google.android.youtube", "com.suntv.sunnxt")) {
            val res = MediaRestrictionPolicyEngine.evaluateLivePackage(context, pkg, "PLAYING")
            assertTrue("$pkg must be blocked under FamilyModeManager", res.isBlockedOrExpired)
            assertEquals("FAMILY_MODE", res.authorizationSource)
        }
    }
}
