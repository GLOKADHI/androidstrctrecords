package com.strictrecords.app

import android.content.Context
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TravelAndCollegeMusicPassTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        StrictRecordsLocalDb.resetForTesting()
        TravelModeManager.resetForTesting(context)
        CollegeMusicPassManager.resetForTesting(context)
    }

    @org.junit.After
    fun tearDown() {
        TravelModeManager.resetForTesting(context)
        CollegeMusicPassManager.resetForTesting(context)
        StrictRecordsLocalDb.resetForTesting()
    }

    @Test
    fun travelModeRespectsDefaultOffVerificationGpsGraceRecoveryExpiryAndPriority() {
        val t0 = 1797220000000L // 2026-12-14 IST

        // Default OFF
        assertFalse(TravelModeManager.getConfig(context).enabled)
        val blockedOff = TravelModeManager.activateVerifiedTravel(
            context, TravelModeManager.ActivationSource.HOME_DEPARTURE,
            locationVerified = true, higherPriorityRestrictionActive = false, nowMs = t0
        )
        assertFalse(blockedOff.activated)

        // Enable Travel Mode for 30 minutes
        TravelModeManager.saveConfig(
            context,
            TravelModeManager.TravelModeConfig(enabled = true, unlockDurationMinutes = 30, gpsGraceSeconds = 90)
        )

        // Unverified location rejected
        val unverified = TravelModeManager.activateVerifiedTravel(
            context, TravelModeManager.ActivationSource.COLLEGE_CONFIRMATION,
            locationVerified = false, higherPriorityRestrictionActive = false, nowMs = t0
        )
        assertFalse(unverified.activated)

        // Verified home departure activates
        val active = TravelModeManager.activateVerifiedTravel(
            context, TravelModeManager.ActivationSource.HOME_DEPARTURE,
            locationVerified = true, higherPriorityRestrictionActive = false,
            journeyLabel = "Home -> College", nowMs = t0
        )
        assertTrue(active.activated)
        val session = active.session!!
        assertEquals(t0 + 30 * 60_000L, session.expiresAtMs)

        // Music unlocked for Spotify & Samsung Music, NOT for Instagram, and blocked if Strict Session active
        assertTrue(TravelModeManager.isPackageUnlockedByTravelMode(context, "com.spotify.music", false, t0 + 10_000L))
        assertTrue(TravelModeManager.isPackageUnlockedByTravelMode(context, "com.sec.android.app.music", false, t0 + 10_000L))
        assertFalse(TravelModeManager.isPackageUnlockedByTravelMode(context, "com.instagram.android", false, t0 + 10_000L))
        assertFalse(TravelModeManager.isPackageUnlockedByTravelMode(context, "com.spotify.music", true, t0 + 10_000L))
        assertFalse(TravelModeManager.isPackageUnlockedByTravelMode(context, "com.sec.android.app.music", true, t0 + 10_000L))

        // Duplicate geofence EXIT does NOT reset expiry
        val dup = TravelModeManager.activateVerifiedTravel(
            context, TravelModeManager.ActivationSource.HOME_DEPARTURE,
            locationVerified = true, higherPriorityRestrictionActive = false, nowMs = t0 + 5 * 60_000L
        )
        assertEquals(session.sessionId, dup.session!!.sessionId)
        assertEquals(session.expiresAtMs, dup.session!!.expiresAtMs)

        // GPS lost: enters grace first, then pauses after 90s without extending expiry
        val grace = TravelModeManager.onLocationUncertainty(
            context, TravelModeManager.LocationConfidenceState.LOCATION_TEMPORARILY_UNAVAILABLE, nowMs = t0 + 6 * 60_000L
        )!!
        assertEquals(TravelModeManager.LocationConfidenceState.GPS_RECOVERY_GRACE, grace.locationConfidence)

        val paused = TravelModeManager.onLocationUncertainty(
            context, TravelModeManager.LocationConfidenceState.LOCATION_TEMPORARILY_UNAVAILABLE, nowMs = t0 + 8 * 60_000L
        )!!
        assertEquals(TravelModeManager.SessionStatus.PAUSED_GPS_UNCERTAIN, paused.status)
        assertFalse(TravelModeManager.isPackageUnlockedByTravelMode(context, "com.spotify.music", false, t0 + 8 * 60_000L))

        // GPS recovers -> resumes with original expiry (no extra minutes granted)
        val recovered = TravelModeManager.onLocationRecovered(context, nowMs = t0 + 10 * 60_000L)!!
        assertEquals(TravelModeManager.SessionStatus.ACTIVE, recovered.status)
        assertEquals(session.expiresAtMs, recovered.expiresAtMs)

        // Automatic expiry at absolute deadline
        val expired = TravelModeManager.getActiveSession(context, nowMs = t0 + 31 * 60_000L)!!
        assertEquals(TravelModeManager.SessionStatus.EXPIRED, expired.status)
        assertFalse(TravelModeManager.isPackageUnlockedByTravelMode(context, "com.spotify.music", false, t0 + 31 * 60_000L))
    }

    @Test
    fun collegeMusicPassShares120MinutesPausesOnExitResumesOnReturnAndResetsAtMidnight() {
        val day1Wall = 1797220000000L // 2026-12-14 IST
        val day2Wall = day1Wall + 24L * 60L * 60L * 1000L // 2026-12-15 IST
        val e0 = 100_000L

        // Verify inside college -> unlocks 120 minutes (7200s), but consumes 0s while no audio is playing!
        val p1 = CollegeMusicPassManager.onCollegeLocationVerified(
            context, collegePlaceId = "sathyabama_college", childUid = "child_1",
            nowWallMs = day1Wall, nowElapsedMs = e0
        )
        assertEquals(CollegeMusicPassManager.PassState.MUSIC_UNLOCKED, p1.state)
        assertEquals(7200L, p1.remainingSeconds(e0 + 10 * 60_000L))

        // Start playback -> Spotify used 45 min + YouTube Music used 30 min = 75 min (4500s) -> 45 min (2700s) remaining
        val pPlaying = CollegeMusicPassManager.onMusicPlaybackStarted(context, "com.spotify.music", day1Wall, e0)
        val eAfter75m = e0 + 75L * 60L * 1000L
        assertEquals(2700L, pPlaying.remainingSeconds(eAfter75m))
        assertTrue(CollegeMusicPassManager.isPackageUnlockedByCollegePass(context, "com.spotify.music", false, day1Wall, eAfter75m))
        assertTrue(CollegeMusicPassManager.isPackageUnlockedByCollegePass(context, "com.sec.android.app.music", false, day1Wall, eAfter75m))
        assertTrue(CollegeMusicPassManager.isPackageUnlockedByCollegePass(context, "com.google.android.apps.youtube.music", false, day1Wall, eAfter75m))
        // Higher-priority Strict Session blocks it
        assertFalse(CollegeMusicPassManager.isPackageUnlockedByCollegePass(context, "com.spotify.music", true, day1Wall, eAfter75m))
        assertFalse(CollegeMusicPassManager.isPackageUnlockedByCollegePass(context, "com.sec.android.app.music", true, day1Wall, eAfter75m))

        // User leaves college -> pauses & locks, preserving 45 min (2700s)
        val left = CollegeMusicPassManager.pausePass(
            context, "Left college geofence", CollegeMusicPassManager.PassState.OUTSIDE_COLLEGE,
            nowWallMs = day1Wall, nowElapsedMs = eAfter75m
        )
        assertEquals(CollegeMusicPassManager.PassState.OUTSIDE_COLLEGE, left.state)
        assertEquals(2700L, left.remainingSeconds(eAfter75m + 30L * 60L * 1000L)) // Paused time NOT charged!
        assertFalse(CollegeMusicPassManager.isPackageUnlockedByCollegePass(context, "com.spotify.music", false, day1Wall, eAfter75m + 30L * 60L * 1000L))

        // User returns to college 30 minutes later -> resumes with same 45 min remaining
        val eReturn = eAfter75m + 30L * 60L * 1000L
        val resumed = CollegeMusicPassManager.onCollegeLocationVerified(
            context, collegePlaceId = "sathyabama_college", childUid = "child_1",
            nowWallMs = day1Wall, nowElapsedMs = eReturn
        )
        assertEquals(CollegeMusicPassManager.PassState.MUSIC_UNLOCKED, resumed.state)
        assertEquals(2700L, resumed.remainingSeconds(eReturn))

        // Resume playback and consume remaining 45 minutes -> DAILY_ALLOWANCE_EXHAUSTED
        CollegeMusicPassManager.onMusicPlaybackStarted(context, "com.google.android.apps.youtube.music", day1Wall, eReturn)
        val eExhausted = eReturn + 46L * 60L * 1000L
        val exhausted = CollegeMusicPassManager.getOrRolloverTodayPass(context, day1Wall, eExhausted)
        assertEquals(CollegeMusicPassManager.PassState.DAILY_ALLOWANCE_EXHAUSTED, exhausted.state)
        assertEquals(0L, exhausted.remainingSeconds(eExhausted))

        // Midnight rollover into Day 2 -> fresh 120-min INACTIVE pass requiring new college verification
        val day2Pass = CollegeMusicPassManager.getOrRolloverTodayPass(context, day2Wall, eExhausted + 10_000L)
        assertEquals(CollegeMusicPassManager.PassState.INACTIVE, day2Pass.state)
        assertEquals(7200L, day2Pass.remainingSeconds(eExhausted + 10_000L))
        assertEquals(1, CollegeMusicPassManager.getPassHistory(context).size)

        // Backward device clock manipulation (setting clock back to Day 1) must NOT create extra allowance
        val tamperedPass = CollegeMusicPassManager.getOrRolloverTodayPass(context, day1Wall, eExhausted + 20_000L)
        assertEquals(day2Pass.dateIso, tamperedPass.dateIso)
        assertNotNull(CollegeMusicPassManager.buildCollegeMusicPassCard(context) {})
        assertNotNull(TravelModeManager.buildTravelModeCard(context, {}, {}))
    }

    @Test
    fun verifiedCollegePassUnlocksPlaybackInPolicyEnginesAndRelocksOnExit() {
        val db = StrictRecordsLocalDb.getInstance(context)
        val today = db.nowDate()
        // Baseline (score 0, not verified): Spotify, YouTube Music, and YouTube are restricted
        val beforeSpotifyRule = DisciplineScoringRules.evaluateRestrictionDecision(
            score = 0,
            packageNameOrApp = "com.spotify.music",
            context = context,
            db = db
        )
        assertTrue(beforeSpotifyRule.isRestricted)
        val beforeSpotifyMedia = MediaRestrictionPolicyEngine.evaluateLivePackage(context, "com.spotify.music", "PLAYING")
        assertTrue(beforeSpotifyMedia.isBlockedOrExpired)
        val beforeYtMusicMedia = MediaRestrictionPolicyEngine.evaluateLivePackage(context, "com.google.android.apps.youtube.music", "PLAYING")
        assertTrue(beforeYtMusicMedia.isBlockedOrExpired)

        // Verify inside college geofence -> unlocks 120-min playback-only music pass in BOTH engines
        CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "place_college_sathyabama",
            childUid = "child_test"
        )

        val unlockedSpotifyRule = DisciplineScoringRules.evaluateRestrictionDecision(
            score = 0,
            packageNameOrApp = "com.spotify.music",
            context = context,
            db = db
        )
        assertFalse(unlockedSpotifyRule.isRestricted)
        assertEquals("COLLEGE_MUSIC_PASS_ACTIVE", unlockedSpotifyRule.scoreEligibility)

        val unlockedSpotifyMedia = MediaRestrictionPolicyEngine.evaluateLivePackage(context, "com.spotify.music", "PLAYING")
        assertTrue(unlockedSpotifyMedia.isPermitted)
        assertEquals("COLLEGE_MUSIC_PASS", unlockedSpotifyMedia.authorizationSource)

        val unlockedYtMusicMedia = MediaRestrictionPolicyEngine.evaluateLivePackage(context, "com.google.android.apps.youtube.music", "PLAYING")
        assertTrue(unlockedYtMusicMedia.isPermitted)
        assertEquals("COLLEGE_MUSIC_PASS", unlockedYtMusicMedia.authorizationSource)

        // Non-music apps remain restricted (College Pass is playback-only for music)
        val ytVideoRule = DisciplineScoringRules.evaluateRestrictionDecision(
            score = 0,
            packageNameOrApp = "com.google.android.youtube",
            context = context,
            db = db
        )
        assertTrue(ytVideoRule.isRestricted)

        // Leaving college pauses pass and immediately restores restriction
        CollegeMusicPassManager.pausePass(
            context = context,
            reason = "Left registered college geofence",
            newState = CollegeMusicPassManager.PassState.OUTSIDE_COLLEGE
        )
        val pausedSpotifyRule = DisciplineScoringRules.evaluateRestrictionDecision(
            score = 0,
            packageNameOrApp = "com.spotify.music",
            context = context,
            db = db
        )
        assertTrue(pausedSpotifyRule.isRestricted)
        val pausedYtMusicMedia = MediaRestrictionPolicyEngine.evaluateLivePackage(context, "com.google.android.apps.youtube.music", "PLAYING")
        assertTrue(pausedYtMusicMedia.isBlockedOrExpired)
        assertEquals(today, db.nowDate())
    }

    @Test
    fun collegeMusicPassDecrementsUnderFrequentSubSecondTicksAndAppSwitches() {
        val day1Wall = 1797220000000L
        val e0 = 500_000L

        CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "sathyabama_college",
            childUid = "child_1",
            nowWallMs = day1Wall,
            nowElapsedMs = e0
        )

        // Simulate 20 ticks at 500ms intervals (10 seconds total) while Spotify is playing
        var t = e0
        for (i in 0..20) {
            CollegeMusicPassManager.tickPlayback(
                context = context,
                isPlaying = true,
                activePackage = "com.spotify.music",
                nowWallMs = day1Wall + (t - e0),
                nowElapsedMs = t
            )
            t += 500L
        }
        val after10s = CollegeMusicPassManager.getOrRolloverTodayPass(context, day1Wall + 10_000L, e0 + 10_000L)
        assertEquals(10L, after10s.usedSeconds)
        assertEquals(7190L, after10s.remainingSeconds(e0 + 10_000L))
        assertEquals("01:59:50", CollegeMusicPassManager.formatDurationHms(after10s.remainingSeconds(e0 + 10_000L)))

        // Switch immediately to YouTube Music for 5 more seconds -> total 15s, no double counting
        val eSwitch = e0 + 10_500L
        CollegeMusicPassManager.tickPlayback(context, true, "com.google.android.apps.youtube.music", day1Wall + 10_500L, eSwitch)
        val eAfter15s = e0 + 15_000L
        val after15s = CollegeMusicPassManager.tickPlayback(context, true, "com.google.android.apps.youtube.music", day1Wall + 15_000L, eAfter15s)
        assertEquals(15L, after15s.usedSeconds)
        assertEquals(7185L, after15s.remainingSeconds(eAfter15s))

        // App open without playback (isPlaying = false) pauses accounting
        val paused = CollegeMusicPassManager.tickPlayback(context, false, "com.google.android.apps.youtube.music", day1Wall + 15_000L, eAfter15s)
        assertFalse(paused.isAudioActivelyPlaying)
        assertEquals(15L, paused.usedSeconds)
        assertEquals(7185L, paused.remainingSeconds(eAfter15s + 60_000L))

        // Start again, then leave college -> pausePass clears isAudioActivelyPlaying
        CollegeMusicPassManager.tickPlayback(context, true, "com.spotify.music", day1Wall + 75_000L, eAfter15s + 60_000L)
        val exited = CollegeMusicPassManager.pausePass(
            context = context,
            reason = "Left college geofence",
            newState = CollegeMusicPassManager.PassState.OUTSIDE_COLLEGE,
            nowWallMs = day1Wall + 80_000L,
            nowElapsedMs = eAfter15s + 65_000L
        )
        assertFalse(exited.isAudioActivelyPlaying)
        assertEquals(20L, exited.usedSeconds)

        // Re-verify college -> must NOT start consuming until audio actually plays
        val reVerified = CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "sathyabama_college",
            childUid = "child_1",
            nowWallMs = day1Wall + 90_000L,
            nowElapsedMs = eAfter15s + 75_000L
        )
        assertFalse(reVerified.isAudioActivelyPlaying)
        assertEquals(7180L, reVerified.remainingSeconds(eAfter15s + 135_000L))
    }

    @Test
    fun samsungMusicAndSpotifyAllowedInCollegeAndTravelModeWithoutDoubleCounting() {
        val db = StrictRecordsLocalDb.getInstance(context)

        // Outside College Mode and Travel Mode, Samsung Music is NOT globally whitelisted
        assertTrue(
            DisciplineScoringRules.evaluateRestrictionDecision(
                score = 0,
                packageNameOrApp = "com.sec.android.app.music",
                context = context,
                db = db
            ).isRestricted
        )
        assertTrue(
            MediaRestrictionPolicyEngine.evaluateLivePackage(context, "com.sec.android.app.music", "PLAYING").isBlockedOrExpired
        )

        // 1. Travel Mode unlocks both Spotify and Samsung Music in both policy engines
        TravelModeManager.saveConfig(
            context,
            TravelModeManager.TravelModeConfig(enabled = true, unlockDurationMinutes = 30)
        )
        val travelRes = TravelModeManager.activateVerifiedTravel(
            context = context,
            source = TravelModeManager.ActivationSource.HOME_DEPARTURE,
            locationVerified = true,
            higherPriorityRestrictionActive = false
        )
        assertTrue(travelRes.activated)

        val travelSamsungRule = DisciplineScoringRules.evaluateRestrictionDecision(
            score = 0,
            packageNameOrApp = "com.sec.android.app.music",
            context = context,
            db = db
        )
        assertFalse(travelSamsungRule.isRestricted)
        assertEquals("TRAVEL_MODE_ACTIVE", travelSamsungRule.scoreEligibility)

        val travelSpotifyRule = DisciplineScoringRules.evaluateRestrictionDecision(
            score = 0,
            packageNameOrApp = "com.spotify.music",
            context = context,
            db = db
        )
        assertFalse(travelSpotifyRule.isRestricted)
        assertEquals("TRAVEL_MODE_ACTIVE", travelSpotifyRule.scoreEligibility)

        val travelSamsungMedia = MediaRestrictionPolicyEngine.evaluateLivePackage(context, "com.sec.android.app.music", "PLAYING")
        assertTrue(travelSamsungMedia.isPermitted)
        assertEquals("TRAVEL_MODE_MUSIC", travelSamsungMedia.authorizationSource)

        // Ending Travel Mode re-locks Samsung Music
        TravelModeManager.endSessionByUser(context)
        assertTrue(
            DisciplineScoringRules.evaluateRestrictionDecision(
                score = 0,
                packageNameOrApp = "com.sec.android.app.music",
                context = context,
                db = db
            ).isRestricted
        )

        // 2. College Mode unlocks Samsung Music + Spotify and switching between them does NOT double-count
        val wall0 = 1797220000000L
        val e0 = 800_000L
        CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "sathyabama_college",
            childUid = "child_1",
            nowWallMs = wall0,
            nowElapsedMs = e0
        )

        // Play Spotify for 10s, then switch directly to Samsung Music for 10s -> exactly 20s used
        CollegeMusicPassManager.tickPlayback(context, true, "com.spotify.music", wall0, e0)
        CollegeMusicPassManager.tickPlayback(context, true, "com.spotify.music", wall0 + 10_000L, e0 + 10_000L)
        CollegeMusicPassManager.tickPlayback(context, true, "com.sec.android.app.music", wall0 + 10_500L, e0 + 10_500L)
        val afterSwitch = CollegeMusicPassManager.tickPlayback(context, true, "com.sec.android.app.music", wall0 + 20_000L, e0 + 20_000L)
        assertEquals(20L, afterSwitch.usedSeconds)
        assertEquals(7180L, afterSwitch.remainingSeconds(e0 + 20_000L))
        assertEquals("com.sec.android.app.music", afterSwitch.activePlaybackPackage)
    }

    @Test
    fun collegeMusicPassDoesNotChargeBufferingOrConnectingTimeAndFormatsStatusLabels() {
        val startWall = System.currentTimeMillis()
        CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "sathyabama_college",
            childUid = "child_1",
            nowWallMs = startWall,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        val initialPass = CollegeMusicPassManager.getOrRolloverTodayPass(context, startWall, SystemClock.elapsedRealtime())
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.READY, initialPass.playbackState)
        assertEquals(
            "No active playback · 02:00:00 remaining",
            CollegeMusicPassManager.formatPlaybackStatusLine(initialPass, SystemClock.elapsedRealtime())
        )

        // Start Spotify playback (STATE_PLAYING) for 10 seconds
        val playingStart = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_PLAYING)
            ),
            nowWallMs = startWall,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.PLAYING, playingStart.playbackState)
        assertTrue(playingStart.isAudioActivelyPlaying)
        assertEquals(
            "Spotify · Playing · Timer running",
            CollegeMusicPassManager.formatPlaybackStatusLine(playingStart, SystemClock.elapsedRealtime())
        )

        ShadowSystemClock.advanceBy(10L, TimeUnit.SECONDS)
        val after10sPlaying = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_PLAYING)
            ),
            nowWallMs = startWall + 10_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(10L, after10sPlaying.usedSeconds)

        // Transition to STATE_BUFFERING for 30 seconds -> must pause timer and NOT charge buffering time
        val buffering = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_BUFFERING)
            ),
            nowWallMs = startWall + 10_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.BUFFERING, buffering.playbackState)
        assertFalse(buffering.isAudioActivelyPlaying)
        assertEquals(0L, buffering.activeSinceElapsedMs)
        assertTrue(
            CollegeMusicPassManager.formatPlaybackStatusLine(buffering, SystemClock.elapsedRealtime())
                .contains("Buffering · Timer paused")
        )
        assertEquals(
            "Buffering · Timer paused",
            CollegeMusicPassManager.formatPlaybackStatusLine(
                buffering.copy(activePlaybackPackage = ""),
                SystemClock.elapsedRealtime()
            )
        )

        ShadowSystemClock.advanceBy(30L, TimeUnit.SECONDS)
        // Transition to STATE_CONNECTING for 20 more seconds -> still BUFFERING, still 10s used
        val connecting = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_CONNECTING)
            ),
            nowWallMs = startWall + 40_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.BUFFERING, connecting.playbackState)
        assertEquals(10L, connecting.usedSeconds)

        ShadowSystemClock.advanceBy(20L, TimeUnit.SECONDS)
        // Resume STATE_PLAYING for 5 seconds -> total must be 15s (50s buffering/connecting not charged)
        BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_PLAYING)
            ),
            nowWallMs = startWall + 60_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        ShadowSystemClock.advanceBy(5L, TimeUnit.SECONDS)
        val afterResume = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_PLAYING)
            ),
            nowWallMs = startWall + 65_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(15L, afterResume.usedSeconds)

        // STATE_STOPPED -> STOPPED, then STATE_NONE -> NO_PLAYBACK
        val stopped = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_STOPPED)
            ),
            nowWallMs = startWall + 65_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.STOPPED, stopped.playbackState)
        assertFalse(stopped.isAudioActivelyPlaying)

        val noPlayback = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_NONE)
            ),
            nowWallMs = startWall + 66_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.NO_PLAYBACK, noPlayback.playbackState)
        assertEquals(
            "No active playback · 01:59:45 remaining",
            CollegeMusicPassManager.formatPlaybackStatusLine(noPlayback, SystemClock.elapsedRealtime())
        )
    }

    @Test
    fun collegeMusicPassMarksDetectionUnavailableOnSecurityExceptionWithoutChargingTime() {
        val startWall = System.currentTimeMillis()
        CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "sathyabama_college",
            childUid = "child_1",
            nowWallMs = startWall,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )

        // Play Spotify for 10 seconds
        BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_PLAYING)
            ),
            nowWallMs = startWall,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        ShadowSystemClock.advanceBy(10L, TimeUnit.SECONDS)

        // MediaSessionManager throws SecurityException (Notification Access revoked/missing)
        val unavailable = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackWithSessionQuery(
            context = context,
            querySessions = { throw SecurityException("Missing Notification Access") },
            nowWallMs = startWall + 10_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE, unavailable.playbackState)
        assertFalse(unavailable.isAudioActivelyPlaying)
        assertEquals(0L, unavailable.activeSinceElapsedMs)
        assertEquals(10L, unavailable.usedSeconds)
        assertEquals(
            "Detection Unavailable · Timer paused",
            CollegeMusicPassManager.formatPlaybackStatusLine(unavailable, SystemClock.elapsedRealtime())
        )

        // Advancing time while detection is unavailable must NOT charge unverified time
        ShadowSystemClock.advanceBy(60L, TimeUnit.SECONDS)
        val stillUnavailable = CollegeMusicPassManager.getOrRolloverTodayPass(
            context,
            nowWallMs = startWall + 70_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE, stillUnavailable.playbackState)
        assertEquals(10L, stillUnavailable.usedSeconds)
        assertEquals(7190L, stillUnavailable.remainingSeconds(SystemClock.elapsedRealtime()))
    }

    @Test
    fun collegeMusicPassOverlappingSpotifyAndSamsungMusicNeverDoubleCounts() {
        val startWall = System.currentTimeMillis()
        CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "sathyabama_college",
            childUid = "child_1",
            nowWallMs = startWall,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )

        // Both Spotify and Samsung Music report STATE_PLAYING concurrently for 15 seconds
        val overlappingSessions = listOf(
            BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_PLAYING),
            BackgroundMusicRestrictionManager.ObservedMediaSession("com.sec.android.app.music", PlaybackState.STATE_PLAYING)
        )
        BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = overlappingSessions,
            nowWallMs = startWall,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        for (sec in 1..15) {
            ShadowSystemClock.advanceBy(1L, TimeUnit.SECONDS)
            BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
                context = context,
                sessions = overlappingSessions,
                nowWallMs = startWall + sec * 1000L,
                nowElapsedMs = SystemClock.elapsedRealtime()
            )
        }
        val afterOverlap = CollegeMusicPassManager.getOrRolloverTodayPass(
            context,
            nowWallMs = startWall + 15_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(15L, afterOverlap.usedSeconds)
        assertEquals(7185L, afterOverlap.remainingSeconds(SystemClock.elapsedRealtime()))

        // Spotify pauses while Samsung Music continues playing for 10 more seconds -> total 25s
        val handoffSessions = listOf(
            BackgroundMusicRestrictionManager.ObservedMediaSession("com.spotify.music", PlaybackState.STATE_PAUSED),
            BackgroundMusicRestrictionManager.ObservedMediaSession("com.sec.android.app.music", PlaybackState.STATE_PLAYING)
        )
        val handedOff = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = handoffSessions,
            nowWallMs = startWall + 15_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals("com.sec.android.app.music", handedOff.activePlaybackPackage)
        assertEquals(
            "Samsung Music · Playing · Timer running",
            CollegeMusicPassManager.formatPlaybackStatusLine(handedOff, SystemClock.elapsedRealtime())
        )

        ShadowSystemClock.advanceBy(10L, TimeUnit.SECONDS)
        val afterSamsung = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = handoffSessions,
            nowWallMs = startWall + 25_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(25L, afterSamsung.usedSeconds)
        assertEquals(7175L, afterSamsung.remainingSeconds(SystemClock.elapsedRealtime()))

        // Pause Samsung Music -> timer pauses immediately with Samsung Music label
        val paused = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession("com.sec.android.app.music", PlaybackState.STATE_PAUSED)
            ),
            nowWallMs = startWall + 25_000L,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.PAUSED, paused.playbackState)
        assertFalse(paused.isAudioActivelyPlaying)
        assertEquals(
            "Samsung Music · Paused · Timer paused",
            CollegeMusicPassManager.formatPlaybackStatusLine(paused, SystemClock.elapsedRealtime())
        )
        ShadowSystemClock.advanceBy(45L, TimeUnit.SECONDS)
        assertEquals(25L, paused.effectiveUsedSeconds(SystemClock.elapsedRealtime()))
    }

    @Test
    fun collegeMusicPassEnforcesIdempotentAsiaKolkataMidnightOnlyResetAndPersistsMetadata() {
        val ist = TimeZone.getTimeZone("Asia/Kolkata")
        fun istWall(year: Int, monthZeroBased: Int, day: Int, hour: Int, min: Int, sec: Int): Long {
            return Calendar.getInstance(ist).apply {
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, monthZeroBased)
                set(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, min)
                set(Calendar.SECOND, sec)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }

        val day1Start = istWall(2026, Calendar.DECEMBER, 14, 23, 50, 0)
        val day1BeforeMidnight = istWall(2026, Calendar.DECEMBER, 14, 23, 59, 59)
        val day2AfterMidnight = istWall(2026, Calendar.DECEMBER, 15, 0, 0, 1)
        val day2Later = istWall(2026, Calendar.DECEMBER, 15, 0, 5, 0)
        val day2Noon = istWall(2026, Calendar.DECEMBER, 15, 12, 0, 0)

        val e0 = 1_000_000L
        CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "sathyabama_college",
            childUid = "child_1",
            nowWallMs = day1Start,
            nowElapsedMs = e0
        )

        // Play Spotify for 300s (5 minutes)
        CollegeMusicPassManager.onMusicPlaybackStarted(context, "com.spotify.music", day1Start, e0)
        val after5Min = CollegeMusicPassManager.onMusicPlaybackStarted(
            context, "com.spotify.music", day1Start + 300_000L, e0 + 300_000L
        )
        assertEquals(300L, after5Min.usedSeconds)
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.PLAYING, after5Min.playbackState)
        assertEquals("com.spotify.music", after5Min.activePlaybackPackage)
        assertTrue(after5Min.lastTransitionWallMs > 0L)
        assertEquals(day1Start + 300_000L, after5Min.lastPersistedWallMs)

        // Verify JSON round-trip and backward compatibility with legacy JSON lacking new fields
        val roundTripped = CollegeMusicPassManager.DailyCollegeMusicPass.fromJson(after5Min.toJson())!!
        assertEquals(after5Min.playbackState, roundTripped.playbackState)
        assertEquals(after5Min.lastTransitionWallMs, roundTripped.lastTransitionWallMs)
        assertEquals(after5Min.lastPersistedWallMs, roundTripped.lastPersistedWallMs)
        assertEquals(after5Min.activePlaybackPackage, roundTripped.activePlaybackPackage)

        val legacyJson = JSONObject().apply {
            put("date_iso", "2026-12-14")
            put("used_seconds", 120L)
            put("state", "MUSIC_UNLOCKED")
            put("is_audio_actively_playing", false)
        }
        val fromLegacy = CollegeMusicPassManager.DailyCollegeMusicPass.fromJson(legacyJson)!!
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.READY, fromLegacy.playbackState)
        assertEquals(0L, fromLegacy.lastTransitionWallMs)
        assertEquals(0L, fromLegacy.lastPersistedWallMs)
        assertEquals("", fromLegacy.activePlaybackPackage)

        // Simulate device reboot (elapsedRealtime drops to 5_000L) on same IST day -> must NOT reset usedSeconds
        val afterReboot = CollegeMusicPassManager.getOrRolloverTodayPass(
            context = context,
            nowWallMs = day1Start + 360_000L,
            nowElapsedMs = 5_000L
        )
        assertEquals("2026-12-14", afterReboot.dateIso)
        assertEquals(300L, afterReboot.usedSeconds)
        assertFalse(afterReboot.isAudioActivelyPlaying)
        assertEquals(0L, afterReboot.activeSinceElapsedMs)

        // Temporary GPS loss past grace + re-verification before midnight -> must NOT reset usedSeconds
        CollegeMusicPassManager.onGpsLost(context, graceSeconds = 90L, nowWallMs = day1Start + 400_000L, nowElapsedMs = 45_000L)
        val gpsPaused = CollegeMusicPassManager.onGpsLost(context, graceSeconds = 90L, nowWallMs = day1Start + 500_000L, nowElapsedMs = 145_000L)
        assertEquals(CollegeMusicPassManager.PassState.LOCATION_UNCERTAIN, gpsPaused.state)
        assertEquals(300L, gpsPaused.usedSeconds)

        val recoveredBeforeMidnight = CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "sathyabama_college",
            childUid = "child_1",
            nowWallMs = day1BeforeMidnight,
            nowElapsedMs = 200_000L
        )
        assertEquals("2026-12-14", recoveredBeforeMidnight.dateIso)
        assertEquals(300L, recoveredBeforeMidnight.usedSeconds)
        assertEquals(6900L, recoveredBeforeMidnight.remainingSeconds(200_000L))

        // Cross IST midnight -> resets exactly once to 0 used / 7200 remaining and archives Day 1
        val day2Pass = CollegeMusicPassManager.getOrRolloverTodayPass(
            context = context,
            nowWallMs = day2AfterMidnight,
            nowElapsedMs = 202_000L
        )
        assertEquals("2026-12-15", day2Pass.dateIso)
        assertEquals(CollegeMusicPassManager.PassState.INACTIVE, day2Pass.state)
        assertEquals(0L, day2Pass.usedSeconds)
        assertEquals(7200L, day2Pass.remainingSeconds(202_000L))
        assertEquals(1, CollegeMusicPassManager.getPassHistory(context).size)
        assertEquals(300L, CollegeMusicPassManager.getPassHistory(context).first().usedSeconds)

        // Idempotent on Day 2: repeated rollover calls do not duplicate history or wipe Day 2 usage
        val day2Again = CollegeMusicPassManager.getOrRolloverTodayPass(context, day2Later, 500_000L)
        assertEquals("2026-12-15", day2Again.dateIso)
        assertEquals(1, CollegeMusicPassManager.getPassHistory(context).size)

        CollegeMusicPassManager.onCollegeLocationVerified(context, "sathyabama_college", "child_1", nowWallMs = day2Later, nowElapsedMs = 500_000L)
        CollegeMusicPassManager.onMusicPlaybackStarted(context, "com.spotify.music", day2Later, 500_000L)
        CollegeMusicPassManager.onMusicPlaybackPaused(context, day2Later + 60_000L, 560_000L)
        val day2NoonCheck = CollegeMusicPassManager.getOrRolloverTodayPass(context, day2Noon, 900_000L)
        assertEquals("2026-12-15", day2NoonCheck.dateIso)
        assertEquals(60L, day2NoonCheck.usedSeconds)
        assertEquals(7140L, day2NoonCheck.remainingSeconds(900_000L))
    }

    @Test
    fun collegeMusicPassWiresAllowedPackagesConfigConfiguredTimezoneAndPeriodicFlush() {
        val db = StrictRecordsLocalDb.getInstance(context)
        db.setConfigValue("college_music_allowed_packages", "[\"com.gaana\",\"com.google.android.youtube\",\"com.netflix.mediaclient\"]")

        val resolved = CollegeMusicPassManager.resolveAllowedMusicPackages(context)
        assertTrue(resolved.contains("com.spotify.music"))
        assertTrue(resolved.contains("com.sec.android.app.music"))
        assertTrue(resolved.contains("com.google.android.apps.youtube.music"))
        assertTrue(resolved.contains("com.gaana"))
        assertFalse(resolved.contains("com.google.android.youtube"))
        assertFalse(resolved.contains("com.netflix.mediaclient"))

        // Configure America/New_York schedule timezone in routine_schedules
        val todayIst = CollegeMusicPassManager.localDateIso(System.currentTimeMillis())
        db.writableDatabase.execSQL(
            "INSERT OR REPLACE INTO routine_schedules (schedule_id, account_id, schedule_version, schedule_date, timezone, status, updated_at) VALUES (?, 'user_lok', 99, ?, 'America/New_York', 'SCHEDULED', '2026-12-17T00:00:00Z')",
            arrayOf("sched_ny_test", todayIst)
        )
        db.invalidateCachedTimezone()
        assertEquals("America/New_York", CollegeMusicPassManager.resolveConfiguredTimeZone(context).id)

        // 2026-12-15 04:30:00 UTC is 2026-12-15 10:00 IST, but still 2026-12-14 23:30 EST!
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.DECEMBER, 15, 4, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val beforeNyMidnight = utcCal.timeInMillis
        val afterNyMidnight = beforeNyMidnight + 60L * 60_000L // 05:30 UTC = 00:30 EST on 2026-12-15
        assertEquals("2026-12-14", CollegeMusicPassManager.localDateIso(context, beforeNyMidnight))
        assertEquals("2026-12-15", CollegeMusicPassManager.localDateIso(context, afterNyMidnight))
        assertTrue(CollegeMusicPassManager.nextMidnightResetLabel(context, beforeNyMidnight).contains("00:00 EST"))

        val e0 = 100_000L
        CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "college_1",
            nowWallMs = beforeNyMidnight,
            nowElapsedMs = e0
        )
        val playingGaana = CollegeMusicPassManager.onMusicPlaybackStarted(context, "com.gaana", beforeNyMidnight, e0)
        assertTrue(playingGaana.isTimerRunning)
        assertEquals("com.gaana", playingGaana.activePackage)

        // Before 30s interval, periodic flush with minIntervalMs=30s is a no-op; at 31s it flushes!
        val skippedFlush = CollegeMusicPassManager.flushActivePlayback(
            context = context,
            nowWallMs = beforeNyMidnight + 10_000L,
            nowElapsedMs = e0 + 10_000L,
            minIntervalMs = CollegeMusicPassManager.PERIODIC_FLUSH_INTERVAL_MS
        )
        assertEquals(0L, skippedFlush.usedSeconds)

        val periodicFlushed = CollegeMusicPassManager.flushActivePlayback(
            context = context,
            nowWallMs = beforeNyMidnight + 31_000L,
            nowElapsedMs = e0 + 31_000L,
            minIntervalMs = CollegeMusicPassManager.PERIODIC_FLUSH_INTERVAL_MS
        )
        assertEquals(31L, periodicFlushed.usedSeconds)

        // Pause immediately flushes remaining seconds
        val paused = CollegeMusicPassManager.onMusicPlaybackPaused(
            context = context,
            nowWallMs = beforeNyMidnight + 40_000L,
            nowElapsedMs = e0 + 40_000L
        )
        assertEquals(40L, paused.usedSeconds)
        assertFalse(paused.isTimerRunning)

        val uiState = CollegeMusicPassManager.getUiState(context, beforeNyMidnight + 40_000L, e0 + 40_000L)
        assertEquals("com.gaana", uiState.activePackage)
        assertEquals(7200L, uiState.dailyAllowanceSeconds)
        assertEquals(7160L, uiState.remainingSeconds)
        assertFalse(uiState.isTimerRunning)
        assertTrue(uiState.nextMidnightResetLabel.contains("00:00 EST"))

        // Crossing America/New_York midnight resets pass cleanly
        val rolledOver = CollegeMusicPassManager.getOrRolloverTodayPass(
            context = context,
            nowWallMs = afterNyMidnight,
            nowElapsedMs = e0 + 3_600_000L
        )
        assertEquals("2026-12-15", rolledOver.dateIso)
        assertEquals(0L, rolledOver.usedSeconds)

        // Clean up timezone override
        db.writableDatabase.execSQL("DELETE FROM routine_schedules WHERE schedule_id = 'sched_ny_test'")
        db.invalidateCachedTimezone()
        db.setConfigValue("college_music_allowed_packages", "")
    }

    @Test
    fun travelModeTracksMonotonicPlaybackSeparatelyAndUnexposedPlaybackReportsDetectionUnavailable() {
        val t0 = 1797220000000L
        val e0 = 200_000L
        TravelModeManager.saveConfig(
            context,
            TravelModeManager.TravelModeConfig(enabled = true, unlockDurationMinutes = 30)
        )
        val activated = TravelModeManager.activateVerifiedTravel(
            context = context,
            source = TravelModeManager.ActivationSource.HOME_DEPARTURE,
            locationVerified = true,
            higherPriorityRestrictionActive = false,
            nowMs = t0
        )
        assertTrue(activated.activated)
        val originalExpiry = activated.session!!.expiresAtMs

        // Start Spotify playback under Travel Mode -> monotonic elapsedRealtime accounting starts, expiresAtMs unchanged
        val playing = TravelModeManager.onPlaybackDetectionUpdated(
            context = context,
            detectionState = CollegeMusicPassManager.PlaybackDetectionState.PLAYING,
            activePackage = "com.spotify.music",
            nowWallMs = t0 + 1_000L,
            nowElapsedMs = e0
        )!!
        assertEquals(originalExpiry, playing.expiresAtMs)
        assertTrue(playing.isPlaybackTimerRunning)
        assertEquals(12_000L, playing.effectiveAccumulatedPlaybackMs(e0 + 12_000L))

        // Buffering pauses monotonic playback timer without altering expiresAtMs
        val buffering = TravelModeManager.onPlaybackDetectionUpdated(
            context = context,
            detectionState = CollegeMusicPassManager.PlaybackDetectionState.BUFFERING,
            activePackage = "com.spotify.music",
            nowWallMs = t0 + 13_000L,
            nowElapsedMs = e0 + 12_000L
        )!!
        assertEquals(12_000L, buffering.accumulatedPlaybackMs)
        assertEquals(12_000L, buffering.accumulatedElapsedMs)
        assertEquals(0L, buffering.activeSinceElapsedMs)
        assertEquals(12_000L, buffering.effectiveAccumulatedPlaybackMs(e0 + 40_000L))
        assertEquals(originalExpiry, buffering.expiresAtMs)

        // Unexposed MediaSession (playbackState == null) reports DETECTION_UNAVAILABLE, NOT NO_PLAYBACK
        CollegeMusicPassManager.onCollegeLocationVerified(
            context = context,
            collegePlaceId = "college_1",
            nowWallMs = t0 + 50_000L,
            nowElapsedMs = e0 + 50_000L
        )
        val unexposedCollege = BackgroundMusicRestrictionManager.syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = listOf(
                BackgroundMusicRestrictionManager.ObservedMediaSession(
                    packageName = "com.spotify.music",
                    playbackState = null
                )
            ),
            nowWallMs = t0 + 50_000L,
            nowElapsedMs = e0 + 50_000L
        )
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE, unexposedCollege.playbackState)
        assertEquals(MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED, unexposedCollege.mediaAccessStatus)

        val travelAfterUnexposed = TravelModeManager.getActiveSession(context, t0 + 50_000L, e0 + 50_000L)!!
        assertEquals(CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE, travelAfterUnexposed.playbackDetectionState)
        assertEquals(MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED, travelAfterUnexposed.mediaAccessStatus)

        // Reboot guard on TravelSession preserves accumulatedPlaybackMs and clears stale activeSinceElapsedMs
        TravelModeManager.onPlaybackDetectionUpdated(
            context = context,
            detectionState = CollegeMusicPassManager.PlaybackDetectionState.PLAYING,
            activePackage = "com.spotify.music",
            nowWallMs = t0 + 60_000L,
            nowElapsedMs = e0 + 60_000L
        )
        val rebooted = TravelModeManager.getActiveSession(context, t0 + 65_000L, 1_000L)!!
        assertEquals(0L, rebooted.activeSinceElapsedMs)
        assertEquals(12_000L, rebooted.accumulatedPlaybackMs)
        assertEquals(originalExpiry, rebooted.expiresAtMs)
    }
}
