package com.strictrecords.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TravelAndCollegeMusicPassTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        TravelModeManager.resetForTesting(context)
        CollegeMusicPassManager.resetForTesting(context)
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
}
