package com.strictrecords.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CollegeLocationSyncAndCardTest {

    private fun sampleCollegePlace(): VerifiedPlacesManager.VerifiedPlace =
        VerifiedPlacesManager.VerifiedPlace(
            placeId = "place_college_sathyabama",
            placeName = VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME,
            category = VerifiedPlacesManager.PlaceCategory.COLLEGE,
            latitude = 12.87290,
            longitude = 80.22210,
            geofenceRadiusMeters = 150.0,
            gpsAccuracyMeters = 14.0,
            confirmedAt = "2026-12-16 09:00:00",
            confirmedAtUtc = "2026-12-16T03:30:00Z",
            confirmationStatus = "CONFIRMED",
            capturedAtMs = 1_797_391_800_000L
        )

    @Test
    fun stableOperationIdIsDeterministicAcrossRetries() {
        val op1 = VerifiedPlacesManager.buildStableOperationId(
            action = "UPSERT",
            placeId = "place_college_sathyabama",
            originalConfirmedAtUtc = "2026-12-16T03:30:00Z",
            version = 2
        )
        val op2 = VerifiedPlacesManager.buildStableOperationId(
            action = "upsert",
            placeId = "place_college_sathyabama",
            originalConfirmedAtUtc = "2026-12-16T03:30:00Z",
            version = 2
        )
        assertEquals(op1, op2)
        assertTrue(op1.startsWith("place_op_upsert_place_college_sathyabama_"))
    }

    @Test
    fun pendingPlaceSyncOpRoundTripsOriginalGpsMetadata() {
        val op = VerifiedPlacesManager.PendingPlaceSyncOp(
            operationId = "place_op_upsert_place_college_sathyabama_20261216T033000Z_v1",
            placeId = "place_college_sathyabama",
            action = "UPSERT",
            uid = "uid_student_123",
            originalConfirmedAtUtc = "2026-12-16T03:30:00Z",
            originalCapturedAtMs = 1_797_391_800_000L,
            originalAccuracyMeters = 14.5
        )
        val decoded = VerifiedPlacesManager.PendingPlaceSyncOp.fromJson(op.toJson())
        assertNotNull(decoded)
        assertEquals(op.operationId, decoded!!.operationId)
        assertEquals("uid_student_123", decoded.uid)
        assertEquals("2026-12-16T03:30:00Z", decoded.originalConfirmedAtUtc)
        assertEquals(1_797_391_800_000L, decoded.originalCapturedAtMs)
        assertEquals(14.5, decoded.originalAccuracyMeters!!, 0.001)
    }

    @Test
    fun cardNeverShowsCollegeVerifiedWhenCurrentGpsUnavailable() {
        val nowMs = 1_797_400_000_000L
        val pass = CollegeMusicPassManager.DailyCollegeMusicPass(
            dateIso = "2026-12-16",
            collegePlaceId = "place_college_sathyabama",
            state = CollegeMusicPassManager.PassState.MUSIC_UNLOCKED,
            isAudioActivelyPlaying = false,
            latestVerifiedAtMs = nowMs - 600_000L
        )
        val summary = JSONObject().apply {
            put("status", "VERIFIED")
            put("verified_at_ist", "16 Dec, 09:40 AM IST")
            put("accuracy_meters", 16.0)
        }
        val model = HomeDashboardUi.buildCollegeAttendanceCardModel(
            data = HomeDashboardUi.CollegeQuickVerifyData(
                collegePlace = sampleCollegePlace(),
                hasLocationPermission = true,
                isChecking = false,
                lastFix = null,
                musicPass = pass,
                remainingSeconds = 7200L,
                pendingSyncCount = 1,
                lastVerificationSummary = summary
            ),
            nowWallMs = nowMs
        )

        assertNotEquals("COLLEGE VERIFIED", model.badgeText)
        assertEquals("Registered", model.institutionRegistration)
        assertEquals("16 Dec, 09:40 AM IST · ±16 m", model.lastSuccessfulVerification)
        assertEquals("Unavailable", model.currentGps)
        assertEquals("Not freshly verified", model.currentVerification)
        assertEquals("Pending (1)", model.cloudSynchronization)
        assertEquals("02:00:00 remaining", model.musicRemainingLine)
        assertEquals("120-minute daily allowance", model.musicAllowanceLine)
        assertEquals("Authorized: Spotify · Samsung Music · approved music apps", model.musicAuthorizedLine)
        assertEquals("Not Playing · Timer Paused", model.musicPlaybackStateLine)
    }

    @Test
    fun cardShowsFreshVerificationAndActiveSpotifyPlaybackWhenLiveGpsVerified() {
        val nowMs = 1_797_400_000_000L
        val college = sampleCollegePlace()
        val liveFix = VerifiedPlacesManager.ActivityLocationFix(
            status = VerifiedPlacesManager.GlobalLocationStatus.VERIFIED,
            matchedPlace = college,
            selectedPlaceId = college.placeId,
            selectedPlaceName = college.placeName,
            selectedCategory = college.category.name,
            latitude = 12.87292,
            longitude = 80.22212,
            accuracyMeters = 12.0,
            distanceMeters = 4.0,
            provider = "gps",
            permissionDenied = false,
            capturedAtUtc = "2026-12-16T04:10:00Z",
            capturedAtIst = "16 Dec, 09:40 AM IST",
            explanation = "Verified",
            fixTimestampMs = nowMs - 5_000L
        )
        val pass = CollegeMusicPassManager.DailyCollegeMusicPass(
            dateIso = "2026-12-16",
            collegePlaceId = college.placeId,
            state = CollegeMusicPassManager.PassState.MUSIC_UNLOCKED,
            isAudioActivelyPlaying = true,
            activePlaybackPackage = "com.spotify.music",
            latestVerifiedAtMs = nowMs - 5_000L
        )
        val model = HomeDashboardUi.buildCollegeAttendanceCardModel(
            data = HomeDashboardUi.CollegeQuickVerifyData(
                collegePlace = college,
                hasLocationPermission = true,
                isChecking = false,
                lastFix = liveFix,
                musicPass = pass,
                remainingSeconds = 6900L,
                pendingSyncCount = 0
            ),
            nowWallMs = nowMs
        )

        assertEquals("COLLEGE VERIFIED", model.badgeText)
        assertEquals("Registered", model.institutionRegistration)
        assertEquals("16 Dec, 09:40 AM IST · ±12 m", model.lastSuccessfulVerification)
        assertEquals("Live", model.currentGps)
        assertEquals("Freshly verified", model.currentVerification)
        assertEquals("Synced", model.cloudSynchronization)
        assertEquals("01:55:00 remaining", model.musicRemainingLine)
        assertEquals("Spotify · Playing · Timer Running", model.musicPlaybackStateLine)
    }

    @Test
    fun cardShowsHourlyCheckpointFieldsPausedGpsAndDetectionUnavailable() {
        val nowMs = 1_797_400_000_000L
        val college = sampleCollegePlace()
        val liveFix = VerifiedPlacesManager.ActivityLocationFix(
            status = VerifiedPlacesManager.GlobalLocationStatus.VERIFIED,
            matchedPlace = college,
            selectedPlaceId = college.placeId,
            selectedPlaceName = college.placeName,
            selectedCategory = college.category.name,
            latitude = 12.87292,
            longitude = 80.22212,
            accuracyMeters = 10.0,
            distanceMeters = 3.0,
            provider = "gps",
            permissionDenied = false,
            capturedAtUtc = "2026-12-17T04:10:00Z",
            capturedAtIst = "17 Dec, 09:40 AM IST",
            explanation = "Verified",
            fixTimestampMs = nowMs - 2_000L
        )
        val activeSession = CollegeAttendanceSession(
            sessionId = "COL_SES_20261217_01",
            attendanceDate = "2026-12-17",
            placeId = college.placeId,
            placeName = college.placeName,
            startedAtMs = nowMs - 900_000L,
            status = CollegeCheckpointManager.STATUS_ACTIVE,
            gpsState = CollegeCheckpointManager.GPS_AUTHORIZED,
            lastCheckpointIndex = 2,
            nextCheckpointDueMs = nowMs + 2_700_000L
        )
        val openCp = CollegeAttendanceCheckpoint(
            checkpointId = "COL_CHK_COL_SES_20261217_01_02",
            sessionId = activeSession.sessionId,
            checkpointIndex = 2,
            windowStartMs = nowMs - 900_000L,
            dueAtMs = nowMs + 2_700_000L,
            status = CollegeCheckpointManager.CP_OPEN
        )
        val cpSnap = CollegeCheckpointManager.CollegeSessionUiSnapshot(
            hasActiveSession = true,
            session = activeSession,
            currentCheckpoint = openCp,
            checkpoints = listOf(openCp),
            completedCount = 1,
            missedCount = 0,
            remainingMs = 2_700_000L,
            formattedCountdown = "45:00",
            pendingEvidenceState = "AWAITING_REVIEW",
            placeId = college.placeId,
            placeName = college.placeName,
            statusLabel = CollegeCheckpointManager.STATUS_ACTIVE,
            gpsState = CollegeCheckpointManager.GPS_AUTHORIZED,
            lastSyncedAtMs = nowMs
        )
        val unexposedPass = CollegeMusicPassManager.DailyCollegeMusicPass(
            dateIso = "2026-12-17",
            collegePlaceId = college.placeId,
            state = CollegeMusicPassManager.PassState.MUSIC_UNLOCKED,
            isAudioActivelyPlaying = false,
            playbackState = CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE,
            mediaAccessStatus = MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED
        )
        val activeModel = HomeDashboardUi.buildCollegeAttendanceCardModel(
            data = HomeDashboardUi.CollegeQuickVerifyData(
                collegePlace = college,
                hasLocationPermission = true,
                isChecking = false,
                lastFix = liveFix,
                musicPass = unexposedPass,
                remainingSeconds = 7200L,
                pendingSyncCount = 0,
                checkpointSnapshot = cpSnap,
                nextMidnightResetLabel = "18 Dec, 00:00 IST"
            ),
            nowWallMs = nowMs
        )
        assertEquals("Interval #2", activeModel.hourlyIntervalLine)
        assertEquals("45:00", activeModel.nextCheckpointCountdownLine)
        assertEquals("1 completed", activeModel.completedCheckpointsLine)
        assertEquals("AWAITING_REVIEW", activeModel.pendingEvidenceStateLine)
        assertTrue(activeModel.showSubmitCheckpointCta)
        assertEquals("Detection Unavailable · Timer Paused", activeModel.musicPlaybackStateLine)
        assertEquals("Next reset: 18 Dec, 00:00 IST", activeModel.nextMidnightResetLine)

        // Paused GPS suspension must NEVER show COLLEGE VERIFIED
        val pausedSnap = cpSnap.copy(
            statusLabel = CollegeCheckpointManager.STATUS_PAUSED_GPS_SUSPENDED,
            gpsState = CollegeCheckpointManager.GPS_SUSPENDED
        )
        val pausedModel = HomeDashboardUi.buildCollegeAttendanceCardModel(
            data = HomeDashboardUi.CollegeQuickVerifyData(
                collegePlace = college,
                hasLocationPermission = true,
                isChecking = false,
                lastFix = liveFix,
                musicPass = unexposedPass,
                remainingSeconds = 7200L,
                pendingSyncCount = 0,
                checkpointSnapshot = pausedSnap
            ),
            nowWallMs = nowMs
        )
        assertNotEquals("COLLEGE VERIFIED", pausedModel.badgeText)
        assertEquals("PAUSED · GPS SUSPENDED", pausedModel.badgeText)
        assertFalse(pausedModel.showSubmitCheckpointCta)
    }
}
