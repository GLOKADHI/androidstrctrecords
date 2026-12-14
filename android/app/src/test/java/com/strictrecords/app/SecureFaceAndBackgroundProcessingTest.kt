package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SecureFaceAndBackgroundProcessingTest {

    private lateinit var context: Context
    private lateinit var db: StrictRecordsLocalDb

    private data class PostedNotif(
        val notifId: Int,
        val channelId: String,
        val title: String,
        val body: String,
        val highPriority: Boolean
    )

    private val postedNotifications = mutableListOf<PostedNotif>()

    @Before
    fun setup() {
        StrictRecordsLocalDb.resetForTesting()
        context = ApplicationProvider.getApplicationContext()
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
        db = StrictRecordsLocalDb.getInstance(context)
        db.writableDatabase.execSQL(
            """
            INSERT OR REPLACE INTO device_registration (
                device_id, account_id, device_name, device_type,
                server_endpoint, paired_pc_name, device_token, registered_at, status
            ) VALUES ('test_dev_offline', 'user_lok', 'Test Phone', 'ANDROID', 'http://127.0.0.1:59999', 'Offline PC', 'test_tok', '2026-12-09T00:00:00Z', 'REGISTERED')
            """.trimIndent()
        )
        db.invalidateDeviceRegistrationCache()
        FaceTemplateStore.setCipherForTesting(FaceTemplateStore.createJvmAesGcmCipherForTesting())
        FaceTemplateStore.deleteTemplateAuthorized(context, adminAuthorized = true, reason = "test_reset")
        postedNotifications.clear()
        ProofNotificationHelper.setTestingHooks(
            poster = object : ProofNotificationHelper.Poster {
                override fun post(
                    context: Context,
                    notifId: Int,
                    channelId: String,
                    title: String,
                    body: String,
                    highPriority: Boolean
                ) {
                    postedNotifications.add(PostedNotif(notifId, channelId, title, body, highPriority))
                }
            },
            useMemoryDedup = true
        )
    }

    @After
    fun teardown() {
        FaceTemplateStore.deleteTemplateAuthorized(context, adminAuthorized = true, reason = "test_cleanup")
        FaceTemplateStore.setCipherForTesting(null)
        ProofNotificationHelper.setTestingHooks(null, useMemoryDedup = false)
        StrictRecordsLocalDb.resetForTesting()
    }

    private fun syntheticDescriptor(seed: Int, jitter: Float = 0f): FloatArray {
        val raw = FloatArray(FaceDescriptorRules.EMBEDDING_DIM) { i ->
            val phase = (i + 1) * (seed * 0.73f)
            sin(phase.toDouble()).toFloat() + cos((i * seed * 0.19f).toDouble()).toFloat() * 0.5f +
                (if (i % 2 == 0) jitter else -jitter)
        }
        return FaceDescriptorRules.l2Normalize(raw)
    }

    private fun liveObservation(
        idx: Long,
        tsMs: Long,
        hash: String = "hash_$idx",
        luma: Double = 135.0,
        contrast: Double = 42.0,
        sharpness: Double = 36.0,
        faceCount: Int = 1,
        occluded: Boolean = false,
        yaw: Float = 0f,
        pitch: Float = 0f,
        leftEye: Float = 0.92f,
        rightEye: Float = 0.92f,
        noseX: Float = 0.50f,
        eyesMidX: Float = 0.50f,
        mad: Double = 5.4,
        bezel: Double = 0.08,
        glare: Double = 0.02
    ) = PresentationAttackRules.FrameObservation(
        frameId = idx,
        timestampMs = tsMs,
        sha256 = hash,
        meanLuma = luma,
        contrastScore = contrast,
        sharpnessScore = sharpness,
        faceCount = faceCount,
        faceCentered = true,
        faceSizeOk = true,
        occludedOrMissingLandmarks = occluded,
        yawDeg = yaw,
        pitchDeg = pitch,
        rollDeg = 0f,
        leftEyeOpenProb = leftEye,
        rightEyeOpenProb = rightEye,
        noseTipNormX = noseX,
        noseTipNormY = 0.55f,
        eyesMidNormX = eyesMidX,
        eyesMidNormY = 0.44f,
        madFromPrev = mad,
        bezelEdgeScore = bezel,
        glareRatio = glare,
        upperTextureVar = if (occluded) 1.5 else 24.0,
        lowerTextureVar = if (occluded) 1.5 else 24.0,
        promptIssuedAtMs = 1000L
    )

    @Test
    fun registeredFaceMatches_andDifferentPersonRejected() {
        val userEnroll = listOf(
            syntheticDescriptor(seed = 3, jitter = 0.01f),
            syntheticDescriptor(seed = 3, jitter = -0.01f),
            syntheticDescriptor(seed = 3, jitter = 0.02f),
            syntheticDescriptor(seed = 3, jitter = 0.00f)
        )
        val enrollRes = FaceTemplateStore.enrollTemplate(context, userEnroll, actor = "user_lok")
        assertTrue(enrollRes.success)
        assertTrue(FaceTemplateStore.isEnrolled(context))

        val sameUserProbe = listOf(
            syntheticDescriptor(seed = 3, jitter = 0.015f),
            syntheticDescriptor(seed = 3, jitter = -0.012f),
            syntheticDescriptor(seed = 3, jitter = 0.005f)
        )
        val sameRes = FaceTemplateStore.verifyProbe(context, sameUserProbe)
        assertEquals(PresentationAttackRules.SpoofVerdict.APPROVED, sameRes.verdict)
        assertTrue(sameRes.matched)

        val intruderProbe = listOf(
            syntheticDescriptor(seed = 19, jitter = 0.01f),
            syntheticDescriptor(seed = 19, jitter = -0.01f),
            syntheticDescriptor(seed = 19, jitter = 0.00f)
        )
        val intruderRes = FaceTemplateStore.verifyProbe(context, intruderProbe)
        assertEquals(PresentationAttackRules.SpoofVerdict.REJECTED, intruderRes.verdict)
        assertFalse(intruderRes.matched)
        assertEquals("FACE_MISMATCH", intruderRes.reasonCode)
        // Must not expose internal similarity floats in ordinary user message
        assertFalse(intruderRes.userMessage.contains("0."))
    }

    @Test
    fun singleTemplateLock_blocksSilentOverwrite_requiresAdminAuthorization() {
        val personA = listOf(
            syntheticDescriptor(seed = 5, jitter = 0.01f),
            syntheticDescriptor(seed = 5, jitter = -0.01f),
            syntheticDescriptor(seed = 5, jitter = 0.00f)
        )
        assertTrue(FaceTemplateStore.enrollTemplate(context, personA).success)
        val originalId = FaceTemplateStore.getPublicStatus(context).templateId

        val personB = listOf(
            syntheticDescriptor(seed = 11, jitter = 0.01f),
            syntheticDescriptor(seed = 11, jitter = -0.01f),
            syntheticDescriptor(seed = 11, jitter = 0.00f)
        )
        val unauthorizedOverwrite = FaceTemplateStore.enrollTemplate(
            context = context,
            frameEmbeddings = personB,
            adminReplaceAuthorized = false
        )
        assertFalse(unauthorizedOverwrite.success)
        assertEquals(originalId, FaceTemplateStore.getPublicStatus(context).templateId)

        // Unauthorized deletion also blocked
        assertFalse(FaceTemplateStore.deleteTemplateAuthorized(context, adminAuthorized = false))
        assertTrue(FaceTemplateStore.isEnrolled(context))

        // Authorized Admin replacement succeeds and writes audit event
        val authorizedReplace = FaceTemplateStore.enrollTemplate(
            context = context,
            frameEmbeddings = personB,
            actor = "administrator",
            adminReplaceAuthorized = true,
            replaceReason = "Authorized admin reset"
        )
        assertTrue(authorizedReplace.success)
        assertTrue(authorizedReplace.replacedExisting)

        val auditCount = db.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM admin_audit_logs WHERE field_changed = 'biometric_face_template' AND action_type IN ('FACE_TEMPLATE_REGISTERED', 'FACE_TEMPLATE_REPLACED')",
            emptyArray()
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        assertTrue(auditCount >= 2)
    }

    @Test
    fun templateEncryptedAtRestAndInTransitEnvelope() {
        val frames = listOf(
            syntheticDescriptor(seed = 7, jitter = 0.005f),
            syntheticDescriptor(seed = 7, jitter = -0.005f),
            syntheticDescriptor(seed = 7, jitter = 0.0f)
        )
        assertTrue(FaceTemplateStore.enrollTemplate(context, frames).success)

        val encFile = File(context.filesDir, "biometrics/enrolled_face_template.enc")
        assertTrue(encFile.exists())
        val rawSize = FaceDescriptorRules.EMBEDDING_DIM * 4
        assertTrue(encFile.length() > rawSize)

        val transit = FaceTemplateStore.encryptTransitEnvelope("""{"passed":true}""", "session_secret_xyz")
        assertEquals("AES-256-GCM", transit.getString("alg"))
        assertTrue(transit.getString("iv_b64").isNotBlank())
        assertTrue(transit.getString("ciphertext_b64").isNotBlank())
        assertFalse(transit.toString().contains("passed"))
    }

    @Test
    fun antiSpoofPipeline_rejectsMultiFacePrintedPhotoScreenReplayPoorLightAndObscured() {
        // 1. Two faces in frame
        val twoFaces = listOf(
            liveObservation(1, 1100L, faceCount = 2),
            liveObservation(2, 1300L, faceCount = 1),
            liveObservation(3, 1500L, faceCount = 1)
        )
        val twoRes = PresentationAttackRules.evaluateSequence(twoFaces)
        assertEquals(PresentationAttackRules.SpoofVerdict.REJECTED, twoRes.verdict)
        assertEquals("MULTIPLE_FACES", twoRes.reasonCode)

        // 2. Printed / static photo (no pixel change)
        val staticPrint = listOf(
            liveObservation(1, 1100L, mad = 0.3),
            liveObservation(2, 1300L, mad = 0.2),
            liveObservation(3, 1500L, mad = 0.4),
            liveObservation(4, 1700L, mad = 0.2)
        )
        val staticRes = PresentationAttackRules.evaluateSequence(staticPrint)
        assertEquals(PresentationAttackRules.SpoofVerdict.REJECTED, staticRes.verdict)
        assertEquals("SPOOF_STATIC_IMAGE", staticRes.reasonCode)

        // 3. Another phone displaying a photo (rectangular bezel + glare)
        val phoneScreen = listOf(
            liveObservation(1, 1100L, bezel = 0.55, glare = 0.22, yaw = -8f, noseX = 0.48f),
            liveObservation(2, 1300L, bezel = 0.52, glare = 0.19, yaw = 0f, noseX = 0.50f),
            liveObservation(3, 1500L, bezel = 0.54, glare = 0.21, yaw = 8f, noseX = 0.52f),
            liveObservation(4, 1700L, bezel = 0.51, glare = 0.20, yaw = 0f, noseX = 0.50f)
        )
        val screenRes = PresentationAttackRules.evaluateSequence(phoneScreen)
        assertEquals(PresentationAttackRules.SpoofVerdict.REJECTED, screenRes.verdict)
        assertEquals("SPOOF_SCREEN_REPLAY", screenRes.reasonCode)

        // 4. Replayed repeated identical frames
        val repeatedReplay = listOf(
            liveObservation(1, 1100L, hash = "same_sha256"),
            liveObservation(2, 1300L, hash = "same_sha256"),
            liveObservation(3, 1500L, hash = "unique_3"),
            liveObservation(4, 1700L, hash = "unique_4")
        )
        val replayRes = PresentationAttackRules.evaluateSequence(repeatedReplay)
        assertEquals(PresentationAttackRules.SpoofVerdict.REJECTED, replayRes.verdict)
        assertEquals("SPOOF_REPEATED_FRAMES", replayRes.reasonCode)

        // 5. Planar yaw rotation without 3D nose-eye parallax (tilting a printed portrait card)
        val planarTurn = listOf(
            liveObservation(1, 1100L, yaw = -10f, noseX = 0.500f, eyesMidX = 0.500f),
            liveObservation(2, 1300L, yaw = -3f, noseX = 0.501f, eyesMidX = 0.500f),
            liveObservation(3, 1500L, yaw = 6f, noseX = 0.502f, eyesMidX = 0.500f),
            liveObservation(4, 1700L, yaw = 9f, noseX = 0.501f, eyesMidX = 0.500f)
        )
        val planarRes = PresentationAttackRules.evaluateSequence(planarTurn)
        assertEquals(PresentationAttackRules.SpoofVerdict.NEEDS_REVIEW, planarRes.verdict)
        assertEquals("SPOOF_PLANAR_NO_PARALLAX", planarRes.reasonCode)

        // 6. Poor lighting
        val darkFrames = listOf(
            liveObservation(1, 1100L, luma = 16.0, contrast = 4.0),
            liveObservation(2, 1300L, luma = 18.0, contrast = 5.0),
            liveObservation(3, 1500L, luma = 14.0, contrast = 4.5)
        )
        val darkRes = PresentationAttackRules.evaluateSequence(darkFrames)
        assertEquals(PresentationAttackRules.SpoofVerdict.NEEDS_RETRY, darkRes.verdict)
        assertEquals("POOR_LIGHTING", darkRes.reasonCode)

        // 7. Partially obscured face
        val obscuredFrames = listOf(
            liveObservation(1, 1100L, occluded = true),
            liveObservation(2, 1300L, occluded = true),
            liveObservation(3, 1500L, occluded = false)
        )
        val obscuredRes = PresentationAttackRules.evaluateSequence(obscuredFrames)
        assertEquals(PresentationAttackRules.SpoofVerdict.NEEDS_RETRY, obscuredRes.verdict)
        assertEquals("FACE_OBSCURED", obscuredRes.reasonCode)

        // 8. Genuine live user completing active blink + yaw turn with 3D parallax -> APPROVED
        val challenges = listOf(
            PresentationAttackRules.ActiveChallenge.BLINK_ONCE,
            PresentationAttackRules.ActiveChallenge.TURN_SLIGHTLY_RIGHT
        )
        val genuineLive = listOf(
            liveObservation(1, 1100L, leftEye = 0.90f, rightEye = 0.90f, yaw = 0f, noseX = 0.500f, eyesMidX = 0.500f),
            liveObservation(2, 1300L, leftEye = 0.12f, rightEye = 0.14f, yaw = 3f, noseX = 0.508f, eyesMidX = 0.500f),
            liveObservation(3, 1500L, leftEye = 0.88f, rightEye = 0.91f, yaw = 10f, noseX = 0.525f, eyesMidX = 0.502f),
            liveObservation(4, 1700L, leftEye = 0.93f, rightEye = 0.92f, yaw = 1f, noseX = 0.501f, eyesMidX = 0.500f)
        )
        val liveRes = PresentationAttackRules.evaluateSequence(genuineLive, requiredChallenges = challenges)
        assertEquals(PresentationAttackRules.SpoofVerdict.APPROVED, liveRes.verdict)
        assertEquals("LIVE_VERIFIED", liveRes.reasonCode)
    }

    @Test
    fun wakeUpState_supportsRandomizedGazeChallengesWithoutExtraDirections() {
        val randomized = WakeUpVerificationState(isDemoMode = false, randomizeDirections = true)
        assertEquals(3, randomized.totalChallengeCount)
        assertEquals(
            setOf(
                WakeUpEyeScanAnalyzer.Direction.LEFT,
                WakeUpEyeScanAnalyzer.Direction.RIGHT,
                WakeUpEyeScanAnalyzer.Direction.UP
            ),
            randomized.challengeDirections.toSet()
        )
    }

    @Test
    fun backgroundUploadQueue_retainsEvidenceFileAndStageAcrossDisconnectOrRestart() {
        val subId = "sub_durable_bg_001"
        val sampleFile = File(context.filesDir, "proofs/$subId.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0xFF.toByte(), 0xD9.toByte()))
        }
        val queued = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = subId,
            activityId = "act_durable_001",
            taskType = "HOURLY",
            date = db.nowDate(),
            category = "STUDY",
            description = "Study checkpoint",
            fileBytes = sampleFile.readBytes(),
            fileName = sampleFile.name,
            existingFilePath = sampleFile.absolutePath
        )
        assertEquals(PersistentUploadQueueManager.States.QUEUED, queued.state)

        // Simulate user closing the dialog / app restart / offline disconnect before upload finishes:
        // authoritative SQLite record & saved image file must remain intact.
        val restored = PersistentUploadQueueManager.getSubmissionRecord(context, subId)
        assertNotNull(restored)
        assertEquals("act_durable_001", restored!!.activityId)
        assertTrue(File(restored.evidenceFileReference).exists())
        assertEquals(
            "Uploading evidence…",
            ProcessingBlurOverlayHelper.stageDisplayText(restored.state, restored.aiValidationStatus)
        )
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test
    fun processingBlurOverlay_hidesNeverClaimsDonePrematurelyAndCleansUp() {
        val uploadingText = ProcessingBlurOverlayHelper.stageDisplayText("UPLOADING")
        assertFalse(uploadingText.contains("completed", ignoreCase = true))
        assertTrue(uploadingText.contains("Uploading", ignoreCase = true))

        val analysingText = ProcessingBlurOverlayHelper.stageDisplayText("AI_VALIDATING")
        assertFalse(analysingText.contains("completed", ignoreCase = true))
        assertTrue(analysingText.contains("Analysing", ignoreCase = true))

        val container = FrameLayout(context)
        val preview = LinearLayout(context)
        container.addView(preview)

        ProcessingBlurOverlayHelper.applyOverlay(
            context = context,
            container = container,
            contentView = preview,
            isProcessing = true,
            statusText = uploadingText
        )
        val scrim = container.findViewWithTag<View>("strict_processing_blur_overlay")
        assertNotNull(scrim)
        assertEquals(View.VISIBLE, scrim!!.visibility)

        ProcessingBlurOverlayHelper.applyOverlay(
            context = context,
            container = container,
            contentView = preview,
            isProcessing = false,
            statusText = ProcessingBlurOverlayHelper.stageDisplayText("COMPLETED")
        )
        assertEquals(View.GONE, scrim.visibility)
    }

    @Test
    fun completionNotifications_verifyAuthoritativeLedgerAndPreventDuplicates() {
        val subId = "sub_test_dedup_001"
        val date = db.nowDate()
        val actId = "act_test_001"
        val evId = "ev_test_001"

        // Upload notification fires only once
        assertTrue(ProofNotificationHelper.notifyUploaded(context, subId, "Gemini"))
        assertFalse(ProofNotificationHelper.notifyUploaded(context, subId, "Gemini"))
        assertEquals(1, postedNotifications.size)
        assertTrue(postedNotifications[0].body.contains("Evidence uploaded successfully"))

        // Without ledger entry, notifyApproved MUST NOT report "+8"
        val subNoLedger = "sub_no_ledger_002"
        assertTrue(ProofNotificationHelper.notifyApproved(context, db, subNoLedger, date, "act_missing", "ev_missing", 8))
        assertFalse(postedNotifications.last().body.contains("+8"))

        // With real committed ProofAwardLedger credit, notifyApproved reports +8 once and suppresses duplicate
        val auditJson = JSONObject()
            .put("activity_id", actId)
            .put("submission_id", subId)
            .put("evidence_id", evId)
            .toString()
        ProofAwardLedger.insertOnce(
            db.writableDatabase,
            ContentValues().apply {
                put("event_id", "se_test_$evId")
                put("date", date)
                put("is_dev_mode", 0)
                put("event_type", "PROOF_APPROVED")
                put("description", "Verified test hourly check")
                put("points", 8)
                put("timestamp", db.nowIso())
                put("audit_json", auditJson)
            }
        )
        assertTrue(ProofNotificationHelper.notifyApproved(context, db, subId, date, actId, evId, 8))
        assertFalse(ProofNotificationHelper.notifyApproved(context, db, subId, date, actId, evId, 8))
        assertTrue(postedNotifications.last().body.contains("Points credited: +8"))

        // Terminal final already sent -> retryable failure notification suppressed
        assertFalse(ProofNotificationHelper.notifyRetryableFailure(context, subId))

        // Fresh retryable failure notification deduplicates properly
        val subRetry = "sub_retry_003"
        assertTrue(ProofNotificationHelper.notifyRetryableFailure(context, subRetry))
        assertFalse(ProofNotificationHelper.notifyRetryableFailure(context, subRetry))
        assertTrue(postedNotifications.last().body.contains("will retry"))
    }

    @Test
    fun faceRegistration_neverOverwritesExistingWhenBackendConfirmationFails() {
        val original = listOf(
            syntheticDescriptor(seed = 2, jitter = 0.005f),
            syntheticDescriptor(seed = 2, jitter = -0.005f),
            syntheticDescriptor(seed = 2, jitter = 0.008f),
            syntheticDescriptor(seed = 2, jitter = 0.0f)
        )
        assertTrue(FaceTemplateStore.enrollTemplate(context, original).success)
        val originalId = FaceTemplateStore.getPublicStatus(context).templateId

        val next = listOf(
            syntheticDescriptor(seed = 14, jitter = 0.005f),
            syntheticDescriptor(seed = 14, jitter = -0.005f),
            syntheticDescriptor(seed = 14, jitter = 0.008f),
            syntheticDescriptor(seed = 14, jitter = 0.0f)
        )
        val (prep, err) = FaceTemplateStore.prepareEnrollment(context, next, adminReplaceAuthorized = true)
        assertNotNull(err, prep)

        // 1) Invalid capture bytes -> MUST fail and preserve existing template
        val badUploadRes = FaceTemplateStore.uploadAndConfirmRegistration(
            context = context,
            prepared = prep!!,
            referenceJpegBytes = ByteArray(32) { 1 },
            adminReplaceAuthorized = true
        )
        assertFalse(badUploadRes.success)
        assertEquals(originalId, FaceTemplateStore.getPublicStatus(context).templateId)

        // 2) No paired server + valid capture + adminReplaceAuthorized -> commits offline cleanly with backendConfirmed=false
        val offlineRes = FaceTemplateStore.uploadAndConfirmRegistration(
            context = context,
            prepared = prep,
            referenceJpegBytes = ByteArray(512) { 1 },
            adminReplaceAuthorized = true
        )
        assertTrue(offlineRes.success)
        assertFalse(offlineRes.syncedWithBackend)
        assertFalse(FaceTemplateStore.getPublicStatus(context).backendConfirmed)
    }

    @Test
    fun verifiedPlaces_enforces9To3WindowAndAfter4PmRulesWithoutInventingCoords() {
        assertFalse(VerifiedPlacesManager.hasConfirmedCollege(context))

        val sathyabama = VerifiedPlacesManager.VerifiedPlace(
            placeId = "place_college_test1",
            placeName = VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME,
            category = VerifiedPlacesManager.PlaceCategory.COLLEGE,
            latitude = 12.8725,
            longitude = 80.2215,
            geofenceRadiusMeters = 450.0,
            gpsAccuracyMeters = 18.0,
            confirmedAt = db.nowIso()
        )
        val office = VerifiedPlacesManager.VerifiedPlace(
            placeId = "place_office_test1",
            placeName = "Downtown Office",
            category = VerifiedPlacesManager.PlaceCategory.OFFICE,
            latitude = 13.0200,
            longitude = 80.2400,
            geofenceRadiusMeters = 300.0,
            gpsAccuracyMeters = 12.0,
            confirmedAt = db.nowIso()
        )
        VerifiedPlacesManager.savePlacesLocal(context, listOf(sathyabama, office))
        assertTrue(VerifiedPlacesManager.hasConfirmedCollege(context))

        // 11 AM inside college geofence -> verified + live drinking allowed
        val evCollege11am = VerifiedPlacesManager.evaluateLocation(
            places = listOf(sathyabama, office),
            latitude = 12.8726,
            longitude = 80.2214,
            accuracyMeters = 20.0,
            permissionDenied = false,
            istHour = 11
        )
        assertEquals(VerifiedPlacesManager.LocationState.LOCATION_VERIFIED, evCollege11am.state)
        assertTrue(evCollege11am.in9AmTo3PmWindow)
        assertTrue(evCollege11am.allowLiveDrinkingWithoutTransparentBottle)

        // 11 AM outside all saved places -> OUTSIDE_CONFIRMED_PLACE
        val evOutside = VerifiedPlacesManager.evaluateLocation(
            places = listOf(sathyabama, office),
            latitude = 12.9500,
            longitude = 80.1500,
            accuracyMeters = 22.0,
            permissionDenied = false,
            istHour = 11
        )
        assertEquals(VerifiedPlacesManager.LocationState.OUTSIDE_CONFIRMED_PLACE, evOutside.state)
        assertFalse(evOutside.allowLiveDrinkingWithoutTransparentBottle)

        // Permission denied vs GPS inaccurate vs missing
        assertEquals(
            VerifiedPlacesManager.LocationState.PERMISSION_DENIED,
            VerifiedPlacesManager.evaluateLocation(listOf(sathyabama), null, null, null, true, 11).state
        )
        assertEquals(
            VerifiedPlacesManager.LocationState.GPS_INACCURATE,
            VerifiedPlacesManager.evaluateLocation(listOf(sathyabama), 12.8725, 80.2215, 900.0, false, 11).state
        )
        assertEquals(
            VerifiedPlacesManager.LocationState.LOCATION_UNAVAILABLE,
            VerifiedPlacesManager.evaluateLocation(listOf(sathyabama), null, null, null, false, 11).state
        )

        // 3 PM restores standard proof; 4 PM requires location confirmation
        val ev3pm = VerifiedPlacesManager.evaluateLocation(listOf(sathyabama), 12.8725, 80.2215, 18.0, false, 15)
        assertTrue(ev3pm.after3PmIst)
        assertFalse(ev3pm.allowLiveDrinkingWithoutTransparentBottle)

        val ev4pm = VerifiedPlacesManager.evaluateLocation(listOf(sathyabama), 12.8725, 80.2215, 18.0, false, 16, confirmedByUser = false)
        assertTrue(ev4pm.after4PmIst)
        assertTrue(ev4pm.requiresLocationConfirmationAfter4Pm)
    }

    @Test
    fun liveDrinking_rejectsDuplicatesAndAlreadyCompletedSlots() = kotlinx.coroutines.runBlocking {
        val date = HydrationManager.getTodayDate()
        val slotId = "hydration_user_lok_${date}_11"
        val dir = File(context.filesDir, "test_live_clip").apply { mkdirs() }
        val f1 = File(dir, "f1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6)) }
        val f2 = File(dir, "f2.jpg").apply { writeBytes(byteArrayOf(7, 8, 9, 10, 11, 12)) }
        val f3 = File(dir, "f3.jpg").apply { writeBytes(byteArrayOf(13, 14, 15, 16, 17, 18)) }

        // Duplicate hash must fail cleanly
        val dupHashRes = HydrationManager.submitLiveDrinkingAndValidate(
            context = context,
            slotId = slotId,
            containerType = "OPAQUE_BOTTLE",
            frameFiles = listOf(f1, f1, f2),
            frameHashes = listOf("same", "same", "other"),
            capturedAtIso = "2026-12-09T11:20:00+05:30",
            personDetected = true,
            motionDetected = true,
            onProgress = {}
        )
        assertTrue(dupHashRes.isFailure)

        // Already completed slot must not accept a second submission
        HydrationManager.getTodaySlots(context)
        db.writableDatabase.execSQL(
            "UPDATE hydration_hourly_slots SET status = 'ACCEPTED', points_awarded = 1 WHERE slot_id = ?",
            arrayOf(slotId)
        )
        val completedRes = HydrationManager.submitLiveDrinkingAndValidate(
            context = context,
            slotId = slotId,
            containerType = "OPAQUE_BOTTLE",
            frameFiles = listOf(f1, f2, f3),
            frameHashes = listOf("h1", "h2", "h3"),
            capturedAtIso = "2026-12-09T11:25:00+05:30",
            personDetected = true,
            motionDetected = true,
            onProgress = {}
        )
        assertTrue(completedRes.isFailure)
    }

    @Test
    fun faceQualityCalibration_acceptsSharpIndoorFacesAndDistinguishesEveryInstruction() {
        // Real indoor sharp front-camera ROI (lapVar=65.0 -> previously std=8.06 failed the old <15 std bug!)
        val sharpIndoor = FaceBiometricEngine.FaceQualityCalibration.evaluate(
            faceCount = 1,
            meanLuma = 128.0,
            faceLuma = 136.0,
            contrast = 38.0,
            faceLaplacianVar = 65.0,
            faceTenengrad = 16.5,
            faceWidthRatio = 0.42f,
            insideFrame = true,
            centered = true,
            occluded = false,
            yawDeg = 3f,
            pitchDeg = -2f,
            rollDeg = 1f
        )
        assertTrue(sharpIndoor.ready)
        assertEquals("READY", sharpIndoor.rejectionCode)
        assertEquals("Good", sharpIndoor.qualityLabel)

        // Genuine heavy motion blur when centered/lit
        val blurred = FaceBiometricEngine.FaceQualityCalibration.evaluate(
            faceCount = 1, meanLuma = 128.0, faceLuma = 136.0, contrast = 32.0,
            faceLaplacianVar = 7.5, faceTenengrad = 4.2, faceWidthRatio = 0.42f,
            insideFrame = true, centered = true, occluded = false, yawDeg = 0f, pitchDeg = 0f, rollDeg = 0f
        )
        assertFalse(blurred.ready)
        assertEquals("MOTION_BLUR", blurred.rejectionCode)
        assertEquals("Hold your phone steady", blurred.instruction)

        // Must NOT report "Blurry" when another cause blocks capture:
        assertEquals(
            "Keep only one face in view",
            FaceBiometricEngine.FaceQualityCalibration.evaluate(
                2, 128.0, 136.0, 32.0, 5.0, 3.0, 0.4f, true, true, false, 0f, 0f, 0f
            ).instruction
        )
        assertEquals(
            "Improve lighting",
            FaceBiometricEngine.FaceQualityCalibration.evaluate(
                1, 22.0, 24.0, 6.0, 5.0, 3.0, 0.4f, true, true, false, 0f, 0f, 0f
            ).instruction
        )
        assertEquals(
            "Move closer",
            FaceBiometricEngine.FaceQualityCalibration.evaluate(
                1, 128.0, 136.0, 32.0, 5.0, 3.0, 0.14f, true, false, false, 0f, 0f, 0f
            ).instruction
        )
        assertEquals(
            "Move farther away",
            FaceBiometricEngine.FaceQualityCalibration.evaluate(
                1, 128.0, 136.0, 32.0, 5.0, 3.0, 0.85f, false, false, false, 0f, 0f, 0f
            ).instruction
        )
        assertEquals(
            "Centre your face",
            FaceBiometricEngine.FaceQualityCalibration.evaluate(
                1, 128.0, 136.0, 32.0, 5.0, 3.0, 0.40f, true, false, false, 0f, 0f, 0f
            ).instruction
        )
        assertEquals(
            "Look straight at the camera",
            FaceBiometricEngine.FaceQualityCalibration.evaluate(
                1, 128.0, 136.0, 32.0, 5.0, 3.0, 0.40f, true, true, false, 24f, 0f, 0f
            ).instruction
        )
    }

    @Test
    fun offlineMode_faceRegistrationAndPlacesAndCollegeHydrationWorkWithoutBackendServer() = kotlinx.coroutines.runBlocking {
        // 1. Offline Face Registration (no paired backend & unreachable endpoint) commits securely on-device
        FaceTemplateStore.deleteTemplateAuthorized(context, adminAuthorized = true, reason = "test_clean")
        val frames = List(4) { i -> syntheticDescriptor(seed = 1, jitter = i * 0.005f) }
        val (prep, err) = FaceTemplateStore.prepareEnrollment(context, frames, adminReplaceAuthorized = false)
        assertNotNull(prep)
        org.junit.Assert.assertNull(err)

        val jpegStub = ByteArray(512) { (it % 127).toByte() }
        val enrollRes = FaceTemplateStore.uploadAndConfirmRegistration(
            context = context,
            prepared = prep!!,
            referenceJpegBytes = jpegStub,
            actor = "user_lok"
        )
        assertTrue(enrollRes.success)
        assertFalse(enrollRes.syncedWithBackend)
        assertTrue(FaceTemplateStore.isEnrolled(context))
        assertFalse(FaceTemplateStore.getPublicStatus(context).backendConfirmed)

        // Matching face verifies offline; stranger face is rejected offline
        assertTrue(FaceTemplateStore.verifyProbe(context, listOf(syntheticDescriptor(seed = 1, jitter = 0.01f))).matched)
        assertFalse(FaceTemplateStore.verifyProbe(context, listOf(syntheticDescriptor(seed = 2))).matched)

        // Delete works offline without backend server
        val (deleted, _) = FaceTemplateStore.deleteOnBackendAndLocal(context, adminPin = "1234", actor = "administrator")
        assertTrue(deleted)
        assertFalse(FaceTemplateStore.isEnrolled(context))

        // 2. Offline Verified Places save/remove works without backend or internet
        val college = VerifiedPlacesManager.VerifiedPlace(
            placeId = VerifiedPlacesManager.newPlaceId(VerifiedPlacesManager.PlaceCategory.COLLEGE),
            placeName = VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME,
            category = VerifiedPlacesManager.PlaceCategory.COLLEGE,
            latitude = 12.8732,
            longitude = 80.2219,
            geofenceRadiusMeters = 400.0,
            gpsAccuracyMeters = 12.0,
            confirmedAt = "2026-12-09T14:30:00+05:30"
        )
        val (savedPlace, _) = VerifiedPlacesManager.saveOrUpdatePlaceWithBackend(context, college)
        assertTrue(savedPlace)
        assertTrue(VerifiedPlacesManager.getSavedPlaces(context).any { it.placeId == college.placeId })

        // 3. Offline College Hydration works without backend and prevents duplicate points on same slot
        val slotId = "hydration_user_lok_offline_test_14"
        db.writableDatabase.execSQL(
            "INSERT OR REPLACE INTO hydration_hourly_slots (slot_id, account_id, date, hour, time_label, window_start, window_end, status, points_awarded, created_at, updated_at) VALUES (?, 'user_lok', ?, 14, '2:00 PM', '2026-12-09 14:00:00', '2026-12-09 14:59:59', 'OPEN', 0, '0', '0')",
            arrayOf(slotId, HydrationManager.getTodayDate())
        )
        val collegeRes = HydrationManager.registerCollegeHydration(
            context = context,
            slotId = slotId,
            locationContext = org.json.JSONObject().put("verified_place_name", VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME),
            onProgress = {}
        )
        assertTrue(collegeRes.isSuccess)
        assertEquals(1, collegeRes.getOrThrow().pointsAwarded)

        // Duplicate call for same slot is rejected
        val dupCollegeRes = HydrationManager.registerCollegeHydration(
            context = context,
            slotId = slotId,
            locationContext = org.json.JSONObject(),
            onProgress = {}
        )
        assertTrue(dupCollegeRes.isFailure)
    }

    @Test
    fun wakeUpRegisteredFaceOnly_scenariosAThroughG_enforcedStrictly() {
        // Scenario F: No enrolled face -> blocked and never auto-enrolled
        FaceTemplateStore.deleteTemplateAuthorized(context, adminAuthorized = true, reason = "scenario_f_clean")
        assertFalse(FaceTemplateStore.isEnrolledForUser(context))
        val unregCheck = FaceTemplateStore.verifySingleFrameForUser(context, syntheticDescriptor(seed = 1))
        assertFalse(unregCheck.enrolled)
        assertEquals("FACE_NOT_REGISTERED", unregCheck.reasonCode)

        val trackerUnreg = LiveIdentitySequenceTracker(minConsecutiveMatches = 2, maxConsecutiveMismatchesBeforeReject = 2)
        val unregUpd = trackerUnreg.observe(
            FaceBiometricEngine.LiveFrameIdentityResult(
                status = FaceBiometricEngine.LiveIdentityStatus.NOT_ENROLLED,
                matched = false,
                faceCount = 1,
                reasonCode = "FACE_NOT_REGISTERED",
                userMessage = "Face registration required"
            )
        )
        assertEquals(LiveIdentitySequenceTracker.Action.REJECT_UNREGISTERED, unregUpd.action)
        assertFalse(FaceTemplateStore.isEnrolled(context)) // Never auto-enrolled during wake-up

        // Enroll User A ("user_lok")
        val userAEnroll = List(4) { i -> syntheticDescriptor(seed = 7, jitter = i * 0.005f) }
        assertTrue(FaceTemplateStore.enrollTemplate(context, userAEnroll, actor = "user_lok").success)
        assertTrue(FaceTemplateStore.isEnrolledForUser(context, "user_lok"))
        assertFalse(FaceTemplateStore.isEnrolledForUser(context, "other_account_id"))

        // User ID binding check: another account cannot reuse user_lok's template
        val wrongAccountSingle = FaceTemplateStore.verifySingleFrameForUser(
            context,
            syntheticDescriptor(seed = 7),
            expectedUserId = "other_account_id"
        )
        assertFalse(wrongAccountSingle.matched)
        assertEquals("TEMPLATE_USER_MISMATCH", wrongAccountSingle.reasonCode)

        // Scenario A: Registered user alone -> consecutive frames confirm identity & sequence passes
        val trackerA = LiveIdentitySequenceTracker(minConsecutiveMatches = 2, maxConsecutiveMismatchesBeforeReject = 2)
        val matchedResult = FaceBiometricEngine.LiveFrameIdentityResult(
            status = FaceBiometricEngine.LiveIdentityStatus.MATCHED_REGISTERED_USER,
            matched = true,
            faceCount = 1,
            reasonCode = "FACE_IDENTITY_MATCHED",
            userMessage = "Matched"
        )
        assertEquals(LiveIdentitySequenceTracker.Action.CONTINUE_WARMING_UP, trackerA.observe(matchedResult).action)
        assertEquals(LiveIdentitySequenceTracker.Action.CONTINUE_CONFIRMED, trackerA.observe(matchedResult).action)
        assertTrue(
            FaceTemplateStore.verifyProbe(
                context,
                List(4) { i -> syntheticDescriptor(seed = 7, jitter = i * 0.006f) },
                expectedUserId = "user_lok"
            ).matched
        )

        // Scenario B: Different person alone + mid-sequence swap -> rejected
        val strangerSingle = FaceTemplateStore.verifySingleFrameForUser(context, syntheticDescriptor(seed = 23))
        assertFalse(strangerSingle.matched)
        assertEquals("FACE_MISMATCH", strangerSingle.reasonCode)
        val trackerB = LiveIdentitySequenceTracker(minConsecutiveMatches = 2, maxConsecutiveMismatchesBeforeReject = 2)
        val mismatchRes = FaceBiometricEngine.LiveFrameIdentityResult(
            status = FaceBiometricEngine.LiveIdentityStatus.MISMATCH_OTHER_PERSON,
            matched = false,
            faceCount = 1,
            reasonCode = "FACE_MISMATCH",
            userMessage = "Mismatch"
        )
        assertEquals(LiveIdentitySequenceTracker.Action.CONTINUE_WARMING_UP, trackerB.observe(mismatchRes).action)
        assertEquals(LiveIdentitySequenceTracker.Action.REJECT_IDENTITY_MISMATCH, trackerB.observe(mismatchRes).action)

        // Mid-sequence identity swap (3 registered + 1 stranger frame) must be REJECTED
        val swappedSequence = listOf(
            syntheticDescriptor(seed = 7, jitter = 0.002f),
            syntheticDescriptor(seed = 7, jitter = 0.004f),
            syntheticDescriptor(seed = 7, jitter = 0.003f),
            syntheticDescriptor(seed = 23, jitter = 0.001f)
        )
        val swappedProbeRes = FaceTemplateStore.verifyProbe(context, swappedSequence, expectedUserId = "user_lok")
        assertFalse(swappedProbeRes.matched)
        assertEquals(PresentationAttackRules.SpoofVerdict.REJECTED, swappedProbeRes.verdict)

        // Scenario C & D: Two people / Registered user with another person entering -> immediate rejection
        val trackerCD = LiveIdentitySequenceTracker(minConsecutiveMatches = 2, maxConsecutiveMismatchesBeforeReject = 2)
        assertEquals(LiveIdentitySequenceTracker.Action.CONTINUE_CONFIRMED, trackerCD.observe(matchedResult).let { trackerCD.observe(matchedResult) }.action)
        val multiFaceUpd = trackerCD.observe(
            FaceBiometricEngine.LiveFrameIdentityResult(
                status = FaceBiometricEngine.LiveIdentityStatus.MULTIPLE_FACES,
                matched = false,
                faceCount = 2,
                reasonCode = "MULTIPLE_FACES",
                userMessage = "Multiple faces detected. Only the registered user must be in view."
            )
        )
        assertEquals(LiveIdentitySequenceTracker.Action.REJECT_MULTIPLE_FACES, multiFaceUpd.action)
        assertEquals("Multiple faces detected. Only the registered user must be in view.", multiFaceUpd.message)

        // Until reset when only registered user remains
        trackerCD.reset()
        assertEquals(LiveIdentitySequenceTracker.Action.CONTINUE_CONFIRMED, trackerCD.observe(matchedResult).let { trackerCD.observe(matchedResult) }.action)

        // Scenario E: Printed photo / screen replay / static frames fail PAD even for same face
        val printedFlat = listOf(
            liveObservation(1, 1000L, yaw = -14f, noseX = 0.500f, eyesMidX = 0.500f),
            liveObservation(2, 1400L, yaw = 0f, noseX = 0.502f, eyesMidX = 0.500f),
            liveObservation(3, 1800L, yaw = 14f, noseX = 0.501f, eyesMidX = 0.500f),
            liveObservation(4, 2200L, yaw = 1f, noseX = 0.500f, eyesMidX = 0.500f)
        )
        assertEquals("SPOOF_PLANAR_NO_PARALLAX", PresentationAttackRules.evaluateSequence(printedFlat).reasonCode)

        // Scenario G: Repeated failed attempts trigger rate limit cooldown & audit trail; reset clears streak
        WakeUpSecurityPolicy.recordSuccess(context, "TEST_CLEAN")
        repeat(WakeUpSecurityPolicy.MAX_FAILURES_BEFORE_COOLDOWN - 1) {
            assertEquals(0L, WakeUpSecurityPolicy.recordFailure(context, "FACE_MISMATCH", nowMs = 10_000L))
        }
        val lockedMs = WakeUpSecurityPolicy.recordFailure(context, "FACE_MISMATCH", nowMs = 10_000L)
        assertTrue(lockedMs > 0L)
        assertTrue(WakeUpSecurityPolicy.getCooldownRemainingMs(context, nowMs = 15_000L) > 0L)
        WakeUpSecurityPolicy.recordSuccess(context, "WAKEUP_REGISTERED_USER_VERIFIED")
        assertEquals(0L, WakeUpSecurityPolicy.getCooldownRemainingMs(context, nowMs = 15_000L))
    }
}
