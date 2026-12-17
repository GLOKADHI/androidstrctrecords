package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestoreException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.BufferedInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WakeUpInlineFallbackPipelineTest {

    companion object {
        const val TARGET_SUBMISSION_ID = "wk_sub_20261216_3ce369cecbd4"
        const val TARGET_EVIDENCE_ID = "wk_ev_20261216_737d72a4fb0a"
        const val TARGET_FILE_NAME = "wk_ev_20261216_737d72a4fb0a.jpg"
        const val TARGET_BYTES_LEN = 48_029
    }

    private lateinit var context: Context
    private lateinit var db: StrictRecordsLocalDb
    private val servers = mutableListOf<ServerSocket>()
    private val serverExecutor = Executors.newCachedThreadPool()

    @Before
    fun setUp() {
        StrictRecordsLocalDb.resetForTesting()
        context = ApplicationProvider.getApplicationContext()
        FirebaseConfig.clearConfiguration(context)
        FirebaseConfig.prefs(context).edit().clear().commit()
        SupabaseConfig.prefs(context).edit().clear().commit()
        context.getSharedPreferences("strictrecords_secure_config", Context.MODE_PRIVATE).edit().clear().commit()
        runCatching {
            FirebaseApp.getApps(context).forEach { runCatching { it.delete() } }
        }
        File(context.filesDir, "durable_proofs").deleteRecursively()
        File(context.filesDir, WakeUpSubmissionCoordinator.EVIDENCE_FOLDER_NAME).deleteRecursively()
        TaufaPcBridge.lastWorkingEndpoint = null

        db = StrictRecordsLocalDb.getInstance(context)
        EvidenceProcessingManager.ensureTable(db)
        db.writableDatabase.delete(PersistentUploadQueueManager.TABLE_NAME, null, null)
        db.writableDatabase.delete(EvidenceProcessingManager.TABLE_STAGES, null, null)
        db.writableDatabase.delete(EvidenceProcessingManager.TABLE_AI_JOBS, null, null)
        db.writableDatabase.delete("proof_reviews", null, null)
        db.writableDatabase.delete("score_events", null, null)
        db.writableDatabase.insert(
            "device_registration",
            null,
            ContentValues().apply {
                put("device_id", "test_android_unit")
                put("account_id", "user_lok")
                put("device_name", "Pixel Test")
                put("device_type", "ANDROID")
                put("server_endpoint", "http://127.0.0.1:59999")
                put("device_token", "unit_test_tok")
                put("registered_at", "2026-12-16T10:00:00Z")
                put("status", "REGISTERED")
            }
        )
        db.invalidateDeviceRegistrationCache()
        setNetworkAvailable(true)
        EvidencePipelineRepository.refreshFromDb(context)
    }

    @After
    fun tearDown() {
        TaufaPcBridge.lastWorkingEndpoint = null
        servers.forEach { runCatching { it.close() } }
        servers.clear()
        serverExecutor.shutdownNow()
        FirebaseConfig.clearConfiguration(context)
        FirebaseConfig.prefs(context).edit().clear().commit()
        SupabaseConfig.prefs(context).edit().clear().commit()
        StrictRecordsLocalDb.resetForTesting()
    }

    private fun setNetworkAvailable(available: Boolean) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = Shadows.shadowOf(cm)
        val activeNet = cm.activeNetwork
        if (available) {
            if (activeNet != null) {
                val caps = ShadowNetworkCapabilities.newInstance()
                Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                shadowCm.setNetworkCapabilities(activeNet, caps)
            }
        } else {
            if (activeNet != null) {
                val caps = ShadowNetworkCapabilities.newInstance()
                shadowCm.setNetworkCapabilities(activeNet, caps)
            }
        }
    }

    private fun buildWakeUpJpegBytes(totalBytes: Int = TARGET_BYTES_LEN): ByteArray {
        val out = ByteArray(totalBytes)
        out[0] = 0xFF.toByte()
        out[1] = 0xD8.toByte()
        out[2] = 0xFF.toByte()
        out[3] = 0xE0.toByte()
        for (i in 4 until totalBytes - 2) {
            out[i] = ((i * 29 + 13) and 0xFF).toByte()
        }
        out[totalBytes - 2] = 0xFF.toByte()
        out[totalBytes - 1] = 0xD9.toByte()
        return out
    }

    private fun startHttpServer(handler: (String, String) -> Pair<Int, String>): Int {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        servers.add(server)
        serverExecutor.execute {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                serverExecutor.execute {
                    socket.use { s ->
                        val input = BufferedInputStream(s.getInputStream())
                        val headerBuf = StringBuilder()
                        var prev4 = 0
                        while (true) {
                            val b = input.read()
                            if (b == -1) break
                            headerBuf.append(b.toChar())
                            prev4 = ((prev4 shl 8) or (b and 0xFF))
                            if (prev4 == 0x0D0A0D0A) break
                        }
                        val headerLines = headerBuf.toString().split("\r\n")
                        val requestLine = headerLines.firstOrNull().orEmpty()
                        val path = requestLine.split(" ").getOrNull(1)?.substringBefore("?").orEmpty()
                        val contentLength = headerLines
                            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                            ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                        val bodyBytes = if (contentLength > 0) {
                            val buf = ByteArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val r = input.read(buf, read, contentLength - read)
                                if (r <= 0) break
                                read += r
                            }
                            String(buf, 0, read, Charsets.UTF_8)
                        } else {
                            ""
                        }
                        val (code, respBody) = handler(path, bodyBytes)
                        val respBytes = respBody.toByteArray(Charsets.UTF_8)
                        val statusText = if (code in 200..299) "OK" else "ERROR"
                        val respHeaders = "HTTP/1.1 $code $statusText\r\n" +
                            "Content-Type: application/json; charset=utf-8\r\n" +
                            "Content-Length: ${respBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        s.getOutputStream().apply {
                            write(respHeaders.toByteArray(Charsets.US_ASCII))
                            write(respBytes)
                            flush()
                        }
                    }
                }
            }
        }
        return server.localPort
    }

    @Test
    fun scenario1_firestoreInlineFallbackOn48029ByteWakeUpImage_verifiesAckAndCompletesStage7WithoutLoop() {
        val jpegBytes = buildWakeUpJpegBytes(TARGET_BYTES_LEN)
        val expectedSha = FirestoreInlineEvidenceCodec.sha256Hex(jpegBytes)

        // Enqueue exact Wake-Up submission & evidence IDs
        val queued = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = TARGET_SUBMISSION_ID,
            activityId = "act_wakeup_2026-12-16",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Wake-Up Head-Pose Challenge LEFT",
            fileBytes = jpegBytes,
            fileName = TARGET_FILE_NAME,
            batchId = TARGET_SUBMISSION_ID,
            evidenceId = TARGET_EVIDENCE_ID,
            direction = "LEFT",
            scheduleNow = false
        )
        assertEquals(TARGET_EVIDENCE_ID, queued.evidenceId)
        assertEquals(TARGET_BYTES_LEN.toLong(), queued.fileSize)
        assertEquals(expectedSha, queued.originalSha256)

        // Stage 1 -> Cloud Storage unavailable (missing/unprovisioned bucket)
        val localFile = File(queued.evidenceFileReference)
        assertTrue(localFile.isFile)
        FirebaseConfig.prefs(context).edit().putString("firebase_project_id", "x").commit()
        val storageRes = FirebaseStorageClient.uploadEvidenceFile(
            context = context,
            localFile = localFile,
            date = "2026-12-16",
            submissionId = TARGET_SUBMISSION_ID,
            mimeType = "image/jpeg"
        )
        FirebaseConfig.prefs(context).edit().remove("firebase_project_id").commit()
        assertFalse(storageRes.success)
        assertEquals(UploadFailureKind.STORAGE_BUCKET_UNAVAILABLE, storageRes.failureKind)

        // Single-pass Firestore inline fallback encoding & sync allowlist retention (RC1 fix)
        val encodeRes = FirestoreInlineEvidenceCodec.encodeForInlineFallback(jpegBytes, "image/jpeg", allowDerivativePreview = false)
        assertTrue(encodeRes.success)
        val encoded = encodeRes.payload!!
        val canonicalDoc = FirestoreInlineEvidenceCodec.buildCanonicalFirestoreDocument(
            workspaceId = "ws_lok",
            ownerUid = "uid_lok",
            deviceId = "test_android_unit",
            submissionId = TARGET_SUBMISSION_ID,
            evidenceId = TARGET_EVIDENCE_ID,
            batchId = TARGET_SUBMISSION_ID,
            activityId = "act_wakeup_2026-12-16",
            sessionId = "wake_sess_1",
            taskCategory = "WAKE_UP",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            direction = "LEFT",
            date = "2026-12-16",
            captureTimestampIso = "2026-12-16T10:34:50+05:30",
            timezone = "Asia/Kolkata",
            fileName = TARGET_FILE_NAME,
            mimeType = "image/jpeg",
            encoded = encoded,
            nowIso = "2026-12-16T16:04:50Z",
            nowMs = 1_797_437_090_000L
        )
        val sanitized = FirebaseFirestoreSyncEngine.sanitizeEvidenceDocMap(canonicalDoc.toMutableMap())
        assertTrue(sanitized.containsKey("inline_payload_b64"))
        assertEquals(FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL, sanitized["sync_fidelity"])
        assertEquals(FirestoreInlineEvidenceCodec.STORAGE_MODE_INLINE, sanitized["storage_mode"])
        assertEquals(TARGET_BYTES_LEN.toLong(), sanitized["original_byte_size"])
        assertEquals(expectedSha, sanitized["original_sha256"])

        // Transport progress during Firestore inline write must be indeterminate (transferPercent == null)
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = TARGET_SUBMISSION_ID,
            provider = UploadProvider.FIRESTORE_INLINE,
            bytesTransferred = 0L,
            totalBytes = TARGET_BYTES_LEN.toLong(),
            firestoreOpState = FirestoreWriteOpState.WRITING_EVIDENCE,
            syncFidelity = encoded.syncFidelity,
            fullOriginalUploaded = true,
            storageMode = encoded.storageMode,
            payloadFormat = encoded.payloadFormat,
            originalByteSize = encoded.originalByteSize,
            storedByteSize = encoded.storedByteSize,
            originalSha256 = encoded.originalSha256,
            transformationType = encoded.transformationType,
            firestoreDocRef = "workspaces/ws_lok/evidence/$TARGET_SUBMISSION_ID",
            lastRequestAtMs = 1_797_437_090_000L
        )
        val writingRec = EvidencePipelineRepository.getRecord(context, TARGET_SUBMISSION_ID)!!
        assertEquals(UploadProvider.FIRESTORE_INLINE, writingRec.transport.provider)
        assertFalse(writingRec.transport.isDeterminateBytes)
        assertNull(writingRec.transport.transferPercent)
        assertEquals(FirestoreWriteOpState.WRITING_EVIDENCE, writingRec.transport.firestoreOpState)

        // Pre-acknowledgement AI job must be strictly refused (R5)
        assertNull(
            EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(
                context, TARGET_SUBMISSION_ID, "ON_DEVICE_GEMMA_4_E2B"
            )
        )

        // Simulated Source.SERVER verified commit acknowledgement
        val decodedServerBytes = FirestoreInlineEvidenceCodec.decodeBase64(sanitized["inline_payload_b64"] as String)!!
        assertEquals(TARGET_BYTES_LEN, decodedServerBytes.size)
        assertEquals(expectedSha, FirestoreInlineEvidenceCodec.sha256Hex(decodedServerBytes))

        val ackMs = 1_797_437_092_000L
        val ackString = "firestore_ack:ws_lok:$TARGET_SUBMISSION_ID:$ackMs"
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = TARGET_SUBMISSION_ID,
            provider = UploadProvider.FIRESTORE_INLINE,
            bytesTransferred = TARGET_BYTES_LEN.toLong(),
            totalBytes = TARGET_BYTES_LEN.toLong(),
            firestoreOpState = FirestoreWriteOpState.COMMIT_ACKNOWLEDGED,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            fullOriginalUploaded = true,
            firestoreDocRef = "workspaces/ws_lok/evidence/$TARGET_SUBMISSION_ID"
        )
        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = TARGET_SUBMISSION_ID,
            ackString = ackString,
            ackIso = "2026-12-16T16:04:52Z",
            ackMs = ackMs,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            firestoreDocRef = "workspaces/ws_lok/evidence/$TARGET_SUBMISSION_ID"
        )

        // Idempotent AI job creation after ack
        val job1 = EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(
            context, TARGET_SUBMISSION_ID, "ON_DEVICE_GEMMA_4_E2B"
        )
        val job2 = EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(
            context, TARGET_SUBMISSION_ID, "ON_DEVICE_GEMMA_4_E2B"
        )
        assertNotNull(job1)
        assertEquals(job1!!.jobId, job2!!.jobId)

        // Complete Stage 6 & Stage 7
        val wakeReward = WakeUpRewardPolicy.evaluateForLocalTime("2026-12-16", 8, 55, "user_lok")
        EvidencePipelineRepository.completePipelineAfterAi(
            context = context,
            submissionId = TARGET_SUBMISSION_ID,
            finalQueueState = PersistentUploadQueueManager.States.APPROVED,
            pointsAwarded = wakeReward.pointsAwarded,
            pointsTxStatus = "CREDITED",
            aiProvider = "ON_DEVICE_GEMMA_4_E2B",
            aiScore = 96,
            aiReason = "Head pose LEFT verified",
            resultRef = "gemma_wakeup:$TARGET_EVIDENCE_ID"
        )

        val finalRecord = EvidencePipelineRepository.getRecord(context, TARGET_SUBMISSION_ID)!!
        assertTrue(finalRecord.isTerminal)
        assertTrue(finalRecord.isReceiptConfirmed)
        assertEquals(PipelineStage.SAVING_RESULTS_AND_SYNCING, finalRecord.currentStage)
        assertTrue(finalRecord.stages.all { it.status == StageStatus.COMPLETED })
        assertEquals(AiAnalysisJobRecord.STATE_COMPLETED, finalRecord.aiJob?.processingState)
        assertEquals(15, finalRecord.pointsAwarded)
        assertEquals(UploadProvider.FIRESTORE_INLINE, finalRecord.transport.provider)
    }

    @Test
    fun scenario2_offlineNetworkUnavailable_preserves48029ByteFileWithoutBurningRetryBudgetThenCompletesOnReconnect() {
        val jpegBytes = buildWakeUpJpegBytes(TARGET_BYTES_LEN)
        val queued = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = TARGET_SUBMISSION_ID,
            activityId = "act_wakeup_2026-12-16",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Wake-Up Head-Pose Challenge LEFT",
            fileBytes = jpegBytes,
            fileName = TARGET_FILE_NAME,
            evidenceId = TARGET_EVIDENCE_ID,
            direction = "LEFT",
            scheduleNow = false
        )

        setNetworkAvailable(false)
        repeat(3) {
            val ok = PersistentUploadQueueManager.processSubmissionLocked(context, TARGET_SUBMISSION_ID)
            assertFalse(ok)
        }

        val offlineRec = PersistentUploadQueueManager.getSubmissionRecord(context, TARGET_SUBMISSION_ID)!!
        assertEquals(PersistentUploadQueueManager.States.UPLOAD_PAUSED, offlineRec.state)
        assertEquals(UploadFailureKind.NETWORK_UNAVAILABLE.name, offlineRec.failureKind)
        assertEquals(0, offlineRec.retryCount)
        assertFalse(offlineRec.retryRequired)
        assertTrue(PersistentUploadQueueManager.shouldAutoRetryInBackground(offlineRec))

        val durableFile = File(queued.evidenceFileReference)
        assertTrue(durableFile.isFile)
        assertEquals(TARGET_BYTES_LEN.toLong(), durableFile.length())
        assertEquals(queued.originalSha256, FirestoreInlineEvidenceCodec.sha256Hex(durableFile.readBytes()))

        // Reconnect and complete via local proxy endpoint in-process (proving no duplicate records/AI jobs)
        var uploadCalls = 0
        var analyzeCalls = 0
        val port = startHttpServer { path, _ ->
            when (path) {
                "/api/wakeup/vision/upload" -> {
                    uploadCalls++
                    200 to JSONObject()
                        .put("uploaded", true)
                        .put("acknowledged", true)
                        .put("evidence_id", TARGET_EVIDENCE_ID)
                        .put("submission_id", TARGET_SUBMISSION_ID)
                        .put("storage_path", "firestore_inline/2026-12-16/$TARGET_EVIDENCE_ID")
                        .toString()
                }
                "/api/wakeup/vision/analyze" -> {
                    analyzeCalls++
                    200 to JSONObject()
                        .put("verdict", "APPROVED")
                        .put("confidence", 0.94)
                        .put("explanation", "Direction LEFT confirmed")
                        .put("challenge_direction", "LEFT")
                        .toString()
                }
                else -> 404 to "{}"
            }
        }
        db.writableDatabase.execSQL(
            "UPDATE device_registration SET server_endpoint = ?",
            arrayOf("http://127.0.0.1:$port")
        )
        db.invalidateDeviceRegistrationCache()
        TaufaPcBridge.lastWorkingEndpoint = "http://127.0.0.1:$port"
        context.getSharedPreferences("strictrecords_secure_config", Context.MODE_PRIVATE)
            .edit().putString("wakeup_gemini_endpoint", "http://127.0.0.1:$port").commit()
        setNetworkAvailable(true)

        val refFile = File(context.filesDir, "ref_reconnect.jpg").apply { writeBytes(jpegBytes) }
        val req = WakeUpGeminiVisionClient.ChallengeAnalysisRequest(
            verificationSessionId = "wake_sess_reconnect",
            challengeId = "left",
            requestedDirection = WakeUpEyeScanAnalyzer.Direction.LEFT,
            captureTimestampIso = "2026-12-16T09:10:00Z",
            frameId = 1L,
            imageChecksum = queued.originalSha256,
            localHeadPoseResult = JSONObject().put("yaw", -18.0),
            challengeFile = durableFile,
            referenceFile = refFile,
            referenceChecksum = queued.originalSha256,
            date = "2026-12-16",
            evidenceId = TARGET_EVIDENCE_ID,
            submissionId = TARGET_SUBMISSION_ID
        )
        val uploadOut = WakeUpGeminiVisionClient.uploadChallengeEvidence(context, req)
        assertTrue(uploadOut.uploaded)
        assertTrue(uploadOut.acknowledged)

        val analysis1 = WakeUpGeminiVisionClient.analyzeUploadedChallenge(context, req, uploadOut)
        val analysis2 = WakeUpGeminiVisionClient.analyzeUploadedChallenge(context, req, uploadOut)
        assertEquals(WakeUpGeminiVisionClient.Verdict.APPROVED, analysis1.verdict)
        assertEquals(WakeUpGeminiVisionClient.Verdict.APPROVED, analysis2.verdict)
        assertEquals(1, uploadCalls)
        assertEquals(1, analyzeCalls)

        val queueCount = db.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM ${PersistentUploadQueueManager.TABLE_NAME} WHERE submission_id = ?",
            arrayOf(TARGET_SUBMISSION_ID)
        ).use { c -> c.moveToFirst(); c.getInt(0) }
        assertEquals(1, queueCount)
    }

    @Test
    fun scenario3_appRestartReconciliation_restoresProgressAndReconcilesWithoutDuplicates() {
        val jpegBytes = buildWakeUpJpegBytes(TARGET_BYTES_LEN)
        val durable = WakeUpSubmissionCoordinator.preserveCapturedPhoto(
            filesDir = context.filesDir,
            date = "2026-12-16",
            accountId = "user_lok",
            sessionId = "wake_sess_restart",
            direction = "LEFT",
            imageBytes = jpegBytes,
            evidenceIdOverride = TARGET_EVIDENCE_ID,
            submissionIdOverride = TARGET_SUBMISSION_ID
        )
        assertEquals(TARGET_BYTES_LEN.toLong(), durable.fileSizeBytes)

        // First startup reconciliation migrates pending Wake-Up evidence into persistent_upload_queue
        val afterFirst = EvidencePipelineRepository.reconcileOnStartup(context)
        val migrated = afterFirst.firstOrNull { it.submissionId == TARGET_SUBMISSION_ID }
        assertNotNull(migrated)
        assertEquals(TARGET_EVIDENCE_ID, migrated!!.evidenceId)
        assertEquals("LEFT", migrated.direction)
        assertEquals(TARGET_BYTES_LEN.toLong(), migrated.originalByteSize)

        // Simulate process death mid-upload (UPLOADING) -> restart reconciliation resets to QUEUED cleanly
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.UPLOADING)
                put("pipeline_stage", PipelineStage.UPLOADING_WRITING_EVIDENCE.name)
            },
            "submission_id = ?",
            arrayOf(TARGET_SUBMISSION_ID)
        )
        EvidencePipelineRepository.transitionStage(
            context, TARGET_SUBMISSION_ID, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.IN_PROGRESS
        )

        StrictRecordsLocalDb.resetForTesting()
        val afterMidUploadRestart = EvidencePipelineRepository.reconcileOnStartup(context)
        val restored = afterMidUploadRestart.first { it.submissionId == TARGET_SUBMISSION_ID }
        assertEquals(PersistentUploadQueueManager.States.QUEUED, restored.queueState)
        assertEquals(PipelineStage.UPLOADING_WRITING_EVIDENCE, restored.currentStage)
        assertEquals(StageStatus.PENDING, restored.stages.first { it.stageId == PipelineStage.UPLOADING_WRITING_EVIDENCE }.status)

        // Simulate server acknowledgement completed before another restart
        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = TARGET_SUBMISSION_ID,
            ackString = "firestore_ack:ws_lok:$TARGET_SUBMISSION_ID:1797437095000",
            ackIso = "2026-12-16T16:04:55Z",
            ackMs = 1_797_437_095_000L,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            firestoreDocRef = "workspaces/ws_lok/evidence/$TARGET_SUBMISSION_ID"
        )
        StrictRecordsLocalDb.getInstance(context).writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.AI_VALIDATION_PENDING)
            },
            "submission_id = ?",
            arrayOf(TARGET_SUBMISSION_ID)
        )

        StrictRecordsLocalDb.resetForTesting()
        val afterAckRestart = EvidencePipelineRepository.reconcileOnStartup(context)
        val ackRestored = afterAckRestart.first { it.submissionId == TARGET_SUBMISSION_ID }
        assertTrue(ackRestored.isReceiptConfirmed)
        assertEquals(StageStatus.COMPLETED, ackRestored.stages.first { it.stageId == PipelineStage.WAITING_FOR_BACKEND_ACK }.status)
        assertEquals(StageStatus.COMPLETED, ackRestored.stages.first { it.stageId == PipelineStage.VERIFYING_EVIDENCE_INTEGRITY }.status)

        // Queue AI job twice -> strictly 1 row in SQLite
        EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(context, TARGET_SUBMISSION_ID, "ON_DEVICE_GEMMA_4_E2B")
        EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(context, TARGET_SUBMISSION_ID, "ON_DEVICE_GEMMA_4_E2B")

        val localDb = StrictRecordsLocalDb.getInstance(context)
        val queueRows = localDb.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM ${PersistentUploadQueueManager.TABLE_NAME} WHERE submission_id = ?",
            arrayOf(TARGET_SUBMISSION_ID)
        ).use { c -> c.moveToFirst(); c.getInt(0) }
        val aiRows = localDb.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM ${EvidenceProcessingManager.TABLE_AI_JOBS} WHERE submission_id = ?",
            arrayOf(TARGET_SUBMISSION_ID)
        ).use { c -> c.moveToFirst(); c.getInt(0) }
        assertEquals(1, queueRows)
        assertEquals(1, aiRows)
    }

    @Test
    fun scenario4_distinctErrorTaxonomyBoundedBackoffJitterAndManualRetryReset() {
        val jpegBytes = buildWakeUpJpegBytes(TARGET_BYTES_LEN)

        // 4A. FIRESTORE_PERMISSION_DENIED classification
        val (permKind, permMsg) = FirebaseFirestoreSyncEngine.classifyFirestoreException(
            FirebaseFirestoreException("PERMISSION_DENIED", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        )
        assertEquals(UploadFailureKind.FIRESTORE_PERMISSION_DENIED, permKind)
        assertTrue(permMsg.contains("FIRESTORE_PERMISSION_DENIED"))
        assertTrue(ImageUploadTelemetry.isPermanentFailure(permKind))
        assertFalse(ImageUploadTelemetry.isRetryableAutomatically(permKind))

        // 4B. AUTH_ERROR (expired auth) through PersistentUploadQueueManager preserves file and stops auto-retry
        FirebaseConfig.configure(
            context = context,
            projectId = "strictrecords-test",
            applicationId = "1:123456789012:android:abcdef123456",
            apiKey = "AIzaSyDummyFirebaseWebApiKey123456",
            storageBucket = "strictrecords-test.appspot.com",
            workspaceId = "ws_test",
            cloudEnabled = true,
            legacyFallbackEnabled = false
        )
        SupabaseConfig.prefs(context).edit().putBoolean("legacy_pc_fallback_enabled", false).commit()
        FirebaseConfig.prefs(context).edit().putString("fb_user_id", "uid_expired").commit()
        val authSub = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = "sub_auth_expired",
            activityId = "act_1",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Auth expired test",
            fileBytes = jpegBytes,
            fileName = TARGET_FILE_NAME,
            scheduleNow = false
        )
        assertFalse(PersistentUploadQueueManager.processSubmissionLocked(context, "sub_auth_expired"))
        val authAfter = PersistentUploadQueueManager.getSubmissionRecord(context, "sub_auth_expired")!!
        assertEquals(UploadFailureKind.AUTH_ERROR.name, authAfter.failureKind)
        assertTrue(authAfter.retryRequired)
        assertFalse(PersistentUploadQueueManager.shouldAutoRetryInBackground(authAfter))
        assertTrue(File(authSub.evidenceFileReference).isFile)
        FirebaseConfig.clearConfiguration(context)

        // 4C. OVERSIZED_DOCUMENT classification (>250KB without preview + INVALID_ARGUMENT size exception)
        val (overKind, _) = FirebaseFirestoreSyncEngine.classifyFirestoreException(
            FirebaseFirestoreException("Document exceeds maximum size 1048576", FirebaseFirestoreException.Code.INVALID_ARGUMENT)
        )
        assertEquals(UploadFailureKind.OVERSIZED_DOCUMENT, overKind)
        assertTrue(ImageUploadTelemetry.isPermanentFailure(overKind))

        // 4D. INVALID_EVIDENCE (corrupt non-image file)
        val corruptBytes = "NOT_A_VALID_IMAGE_HEADER".toByteArray()
        val invalidSub = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = "sub_invalid_hdr",
            activityId = "act_2",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Invalid header test",
            fileBytes = corruptBytes,
            fileName = "corrupt.jpg",
            scheduleNow = false
        )
        assertFalse(PersistentUploadQueueManager.processSubmissionLocked(context, "sub_invalid_hdr"))
        val invalidAfter = PersistentUploadQueueManager.getSubmissionRecord(context, "sub_invalid_hdr")!!
        assertEquals(UploadFailureKind.INVALID_EVIDENCE.name, invalidAfter.failureKind)
        assertTrue(invalidAfter.retryRequired)
        assertFalse(PersistentUploadQueueManager.shouldAutoRetryInBackground(invalidAfter))
        assertTrue(File(invalidSub.evidenceFileReference).isFile)

        // 4E. CHECKSUM_MISMATCH (local file modified after enqueue -> preserved, not deleted)
        val checksumSub = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = "sub_checksum_bad",
            activityId = "act_3",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Checksum mismatch test",
            fileBytes = jpegBytes,
            fileName = TARGET_FILE_NAME,
            scheduleNow = false
        )
        val mutatedBytes = jpegBytes.copyOf().apply { this[100] = (this[100].toInt() xor 0xFF).toByte() }
        File(checksumSub.evidenceFileReference).writeBytes(mutatedBytes)
        assertFalse(PersistentUploadQueueManager.processSubmissionLocked(context, "sub_checksum_bad"))
        val checksumAfter = PersistentUploadQueueManager.getSubmissionRecord(context, "sub_checksum_bad")!!
        assertEquals(UploadFailureKind.CHECKSUM_MISMATCH.name, checksumAfter.failureKind)
        assertTrue(checksumAfter.retryRequired)
        assertFalse(PersistentUploadQueueManager.shouldAutoRetryInBackground(checksumAfter))
        assertTrue(File(checksumSub.evidenceFileReference).isFile)

        // 4F. BACKEND_TIMEOUT bounded exponential backoff + jitter up to MAX_AUTO_RETRIES=5 -> RETRY_REQUIRED -> manualRetry reset
        val (timeoutKind, _) = FirebaseFirestoreSyncEngine.classifyFirestoreException(TimeoutException("timed out"))
        assertEquals(UploadFailureKind.BACKEND_TIMEOUT, timeoutKind)
        assertTrue(ImageUploadTelemetry.isRetryableAutomatically(timeoutKind))

        for (attempt in 0..6) {
            val backoff = ImageUploadTelemetry.computeBackoffWithJitterMs(attempt, TARGET_SUBMISSION_ID)
            assertTrue("Backoff $backoff must be >= 15000ms", backoff >= 15_000L)
            assertTrue("Backoff $backoff must be <= 304000ms", backoff <= 304_000L)
        }

        val timeoutSub = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = "sub_timeout_5x",
            activityId = "act_4",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Timeout retry test",
            fileBytes = jpegBytes,
            fileName = TARGET_FILE_NAME,
            scheduleNow = false
        )

        repeat(ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED) { idx ->
            val nowMs = System.currentTimeMillis() + (idx + 1) * 60_000L
            db.writableDatabase.update(
                PersistentUploadQueueManager.TABLE_NAME,
                ContentValues().apply {
                    put("state", PersistentUploadQueueManager.States.UPLOADING)
                    put("upload_provider", UploadProvider.CLOUD_STORAGE.name)
                    put("last_progress_at_ms", nowMs - (ImageUploadTelemetry.STALL_THRESHOLD_MS + 5_000L))
                },
                "submission_id = ?",
                arrayOf("sub_timeout_5x")
            )
            val stalledList = PersistentUploadQueueManager.checkAndMarkStalledTransfers(
                context = context,
                nowMs = nowMs,
                stallThresholdMs = ImageUploadTelemetry.STALL_THRESHOLD_MS
            )
            assertTrue(stalledList.any { it.submissionId == "sub_timeout_5x" })
            val mid = PersistentUploadQueueManager.getSubmissionRecord(context, "sub_timeout_5x")!!
            assertEquals(idx + 1, mid.retryCount)
            assertEquals(UploadFailureKind.BACKEND_TIMEOUT.name, mid.failureKind)
        }

        val exhausted = EvidencePipelineRepository.getRecord(context, "sub_timeout_5x")!!
        assertEquals(5, exhausted.retryCount)
        assertTrue(exhausted.retryRequired)
        assertEquals(
            StageStatus.RETRY_REQUIRED,
            exhausted.stages.first { it.stageId == PipelineStage.UPLOADING_WRITING_EVIDENCE }.status
        )
        assertFalse(
            PersistentUploadQueueManager.shouldAutoRetryInBackground(
                PersistentUploadQueueManager.getSubmissionRecord(context, "sub_timeout_5x")!!
            )
        )
        assertTrue(File(timeoutSub.evidenceFileReference).isFile)

        // Manual retry resets retryCount=0, nextRetryAtMs=0, retryRequired=false, lastError=""
        val resetRec = EvidencePipelineRepository.manualRetry(context, "sub_timeout_5x")!!
        assertEquals(0, resetRec.retryCount)
        assertEquals(0L, resetRec.nextRetryAtMs)
        assertFalse(resetRec.retryRequired)
        assertEquals("", resetRec.lastError)
        assertEquals(UploadFailureKind.NONE, resetRec.failureKind)
        assertEquals(
            StageStatus.PENDING,
            resetRec.stages.first { it.stageId == PipelineStage.UPLOADING_WRITING_EVIDENCE }.status
        )
        assertTrue(
            PersistentUploadQueueManager.shouldAutoRetryInBackground(
                PersistentUploadQueueManager.getSubmissionRecord(context, "sub_timeout_5x")!!
            )
        )
    }

    @Test
    fun scenario5_wakeUpRewardPolicyAndSingleAiJobIdempotency() {
        val date = "2026-12-16"
        val r900 = WakeUpRewardPolicy.evaluateForLocalTime(date, 9, 0, "user_lok")
        val r1000 = WakeUpRewardPolicy.evaluateForLocalTime(date, 10, 0, "user_lok")
        val r1100 = WakeUpRewardPolicy.evaluateForLocalTime(date, 11, 0, "user_lok")
        val r1101 = WakeUpRewardPolicy.evaluateForLocalTime(date, 11, 1, "user_lok")

        assertEquals(15, r900.pointsAwarded)
        assertEquals(10, r1000.pointsAwarded)
        assertEquals(5, r1100.pointsAwarded)
        assertEquals(0, r1101.pointsAwarded)
        assertFalse(r1101.windowOpen)
        assertTrue(PositivePointsLedgerPolicy.enforceNonNegativeDelta(-25) >= 0)

        // AI job guard refuses pre-ack submission
        val jpegBytes = buildWakeUpJpegBytes(TARGET_BYTES_LEN)
        PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = "sub_ai_guard",
            activityId = "act_ai_guard",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = date,
            category = "WAKE_UP",
            description = "AI guard test",
            fileBytes = jpegBytes,
            fileName = TARGET_FILE_NAME,
            evidenceId = "ev_ai_guard",
            scheduleNow = false
        )
        assertNull(
            EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(
                context, "sub_ai_guard", "ON_DEVICE_GEMMA_4_E2B"
            )
        )

        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = "sub_ai_guard",
            ackString = "firestore_ack:ws_lok:sub_ai_guard:1797437099000",
            ackIso = "2026-12-16T16:04:59Z",
            ackMs = 1_797_437_099_000L
        )
        val firstJob = EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(
            context, "sub_ai_guard", "ON_DEVICE_GEMMA_4_E2B"
        )
        val secondJob = EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(
            context, "sub_ai_guard", "ON_DEVICE_GEMMA_4_E2B"
        )
        assertNotNull(firstJob)
        assertEquals("ai_sub_ai_guard_ev_ai_guard", firstJob!!.jobId)
        assertEquals(firstJob.jobId, secondJob!!.jobId)
    }

    @Test
    fun regression_applyRemoteEvidence_doesNotClobberAcknowledgedOrTerminalState() {
        val jpegBytes = buildWakeUpJpegBytes(TARGET_BYTES_LEN)
        PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = TARGET_SUBMISSION_ID,
            activityId = "act_wakeup_2026-12-16",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Remote evidence regression",
            fileBytes = jpegBytes,
            fileName = TARGET_FILE_NAME,
            evidenceId = TARGET_EVIDENCE_ID,
            scheduleNow = false
        )
        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = TARGET_SUBMISSION_ID,
            ackString = "firestore_ack:ws_lok:$TARGET_SUBMISSION_ID:1797437092000",
            ackIso = "2026-12-16T16:04:52Z",
            ackMs = 1_797_437_092_000L
        )
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.AI_VALIDATION_PENDING)
            },
            "submission_id = ?",
            arrayOf(TARGET_SUBMISSION_ID)
        )

        FirebaseFirestoreSyncEngine.applyRemoteEvidence(
            db,
            JSONObject().apply {
                put("submission_id", TARGET_SUBMISSION_ID)
                put("evidence_id", TARGET_EVIDENCE_ID)
                put("validation_status", "SUBMITTED_PENDING_EVALUATION")
                put("date", "2026-12-16")
            }
        )

        val afterPending = PersistentUploadQueueManager.getSubmissionRecord(context, TARGET_SUBMISSION_ID)!!
        assertEquals(PersistentUploadQueueManager.States.AI_VALIDATION_PENDING, afterPending.state)
        assertTrue(PersistentUploadQueueManager.isUploadConfirmed(afterPending))
    }

    @Test
    fun regression_manualRetry_resetsCurrentStageToResumeStageInsteadOfStage7() {
        val jpegBytes = buildWakeUpJpegBytes(TARGET_BYTES_LEN)
        PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = "sub_manual_stage_reset",
            activityId = "act_stage_reset",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Stage reset regression",
            fileBytes = jpegBytes,
            fileName = TARGET_FILE_NAME,
            evidenceId = "ev_stage_reset",
            scheduleNow = false
        )
        EvidencePipelineRepository.transitionStage(
            context, "sub_manual_stage_reset", PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.RETRY_REQUIRED, error = "Timeout"
        )
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING)
                put("retry_count", 5)
                put("retry_required", 1)
                put("pipeline_stage", PipelineStage.SAVING_RESULTS_AND_SYNCING.name)
            },
            "submission_id = ?",
            arrayOf("sub_manual_stage_reset")
        )

        // Pre-ack manual retry must resume at Stage 1 (PREPARING_EVIDENCE), never stuck at Stage 7
        val preAckReset = EvidencePipelineRepository.manualRetry(context, "sub_manual_stage_reset")!!
        assertEquals(PipelineStage.PREPARING_EVIDENCE, preAckReset.currentStage)
        assertEquals(0, preAckReset.retryCount)
        assertFalse(preAckReset.retryRequired)

        // Post-ack manual retry must resume at Stage 5 (QUEUEING_AI_ANALYSIS), never stuck at Stage 7
        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = "sub_manual_stage_reset",
            ackString = "firestore_ack:ws_lok:sub_manual_stage_reset:1797437095000",
            ackIso = "2026-12-16T16:04:55Z",
            ackMs = 1_797_437_095_000L
        )
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.AI_VALIDATION_PENDING)
                put("pipeline_stage", PipelineStage.SAVING_RESULTS_AND_SYNCING.name)
            },
            "submission_id = ?",
            arrayOf("sub_manual_stage_reset")
        )
        val postAckReset = EvidencePipelineRepository.manualRetry(context, "sub_manual_stage_reset")!!
        assertEquals(PipelineStage.QUEUEING_AI_ANALYSIS, postAckReset.currentStage)
        assertEquals(StageStatus.COMPLETED, postAckReset.stages.first { it.stageId == PipelineStage.WAITING_FOR_BACKEND_ACK }.status)
    }

    @Test
    fun regression_gymLocationFixPersistedInSubmitGymProof_hydratesWithoutLocationRequired() {
        val date = db.nowDate()
        val actId = "act_gym_loc_reg_$date"
        val nowMs = db.authoritativeNowMs()
        val windowStart = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        }.format(java.util.Date(nowMs - 30 * 60_000L))
        val windowEnd = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        }.format(java.util.Date(nowMs + 60 * 60_000L))

        db.writableDatabase.insertWithOnConflict(
            "scheduled_activities",
            null,
            ContentValues().apply {
                put("activity_id", actId)
                put("schedule_id", "sched_$date")
                put("date", date)
                put("type", "GYM")
                put("title", "Gym Workout")
                put("scheduled_time", windowStart)
                put("window_start", windowStart)
                put("window_end", windowEnd)
                put("notification_time", windowStart)
                put("status", "UPCOMING")
                put("validation_status", "PENDING")
                put("details_json", "{}")
            },
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )

        val verifiedFix = VerifiedPlacesManager.ActivityLocationFix(
            status = VerifiedPlacesManager.GlobalLocationStatus.VERIFIED,
            matchedPlace = null,
            selectedPlaceId = "place_gym_1",
            selectedPlaceName = "Campus Gym",
            selectedCategory = "GYM",
            latitude = 12.9716,
            longitude = 77.5946,
            accuracyMeters = 12.0,
            distanceMeters = 18.0,
            provider = "gps",
            permissionDenied = false,
            capturedAtUtc = "2026-12-16T12:00:00Z",
            capturedAtIst = "2026-12-16 05:30 PM IST",
            explanation = "Inside Campus Gym geofence"
        )
        val jpegBytes = buildWakeUpJpegBytes(TARGET_BYTES_LEN)
        val receipt = ProofEvaluationManager.submitGymProof(
            context = context,
            db = db,
            actId = actId,
            date = date,
            photoBytes = jpegBytes,
            photoName = "gym_proof.jpg",
            isDevMode = false,
            gymPlaceId = "place_gym_1",
            gymPlaceName = "Campus Gym",
            locationFix = verifiedFix,
            requireLocation = true
        )
        assertTrue("submitGymProof failed: ${receipt.message}", receipt.success)

        // Confirm upload ack so resumeSingleEvaluationBlocking runs executeGymEvaluation
        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = receipt.submissionId,
            ackString = "firestore_ack:ws_lok:${receipt.submissionId}:1797437096000",
            ackIso = "2026-12-16T16:04:56Z",
            ackMs = 1_797_437_096_000L
        )
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.AI_VALIDATION_PENDING)
            },
            "submission_id = ?",
            arrayOf(receipt.submissionId)
        )

        ProofEvaluationManager.resumeSingleEvaluationBlocking(context, db, receipt.submissionId, null)

        val evalStatus = db.readableDatabase.rawQuery(
            "SELECT status FROM proof_evaluations WHERE submission_id = ?",
            arrayOf(receipt.submissionId)
        ).use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() else "" }
        assertFalse("Must NOT fail with LOCATION_REQUIRED when verified GPS fix was saved", evalStatus == "LOCATION_REQUIRED")
    }

    @Test
    fun regression_healthCaptureUploadQueuedRecord_offlineDoesNotDeadlockSubmissionLock() {
        val jpegBytes = buildWakeUpJpegBytes(TARGET_BYTES_LEN)
        val subId = "mi_fitness_20261216_daily_overview_deadlock"
        val queued = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = subId,
            activityId = "mi_fitness_daily_overview",
            taskType = "HEALTH",
            date = "2026-12-16",
            category = "MI_FITNESS_DAILY_OVERVIEW",
            description = "Health deadlock regression",
            fileBytes = jpegBytes,
            fileName = "health.jpg",
            evidenceId = subId,
            scheduleNow = false
        )
        setNetworkAvailable(false)
        val outcome = EvidencePipelineRepository.withSubmissionLockBlocking(subId) {
            HealthCaptureUploadManager.uploadQueuedRecord(context, queued)
        }
        assertFalse(outcome.success)
    }

    @Test
    fun regression_wakeUpRewardPolicyEnforcesZeroAfter11AmAndPositiveOnlyLedger() {
        val date = "2026-12-16"
        val port = startHttpServer { path, _ ->
            if (path == "/api/wakeup/points/reconcile") {
                200 to JSONObject()
                    .put("success", true)
                    .put("status", "APPROVED_POINTS_CREDITED")
                    .put("transaction_verified", true)
                    .put("transaction_id", "tx_wake_late_0")
                    .put("idempotency_key", "wakeup_award_user_lok_$date")
                    .put("points_awarded", 0)
                    .toString()
            } else {
                404 to "{}"
            }
        }
        TaufaPcBridge.lastWorkingEndpoint = "http://127.0.0.1:$port"
        context.getSharedPreferences("strictrecords_secure_config", Context.MODE_PRIVATE)
            .edit().putString("wakeup_gemini_endpoint", "http://127.0.0.1:$port").commit()

        val durableLate = WakeUpSubmissionCoordinator.preserveCapturedPhoto(
            filesDir = context.filesDir,
            date = date,
            accountId = "user_lok",
            sessionId = "wake_sess_late",
            direction = "LEFT",
            imageBytes = buildWakeUpJpegBytes(TARGET_BYTES_LEN),
            evidenceIdOverride = "wk_ev_late_1105",
            submissionIdOverride = "wk_sub_late_1105"
        )
        val lateRes = WakeUpSubmissionCoordinator.reconcileApprovedWakeUpWithContext(
            context = context,
            record = durableLate,
            points = 15,
            completedAtIso = "${date}T11:05:00+05:30"
        )
        assertEquals(0, lateRes.pointsAwarded)
        assertTrue(lateRes.pointsAwarded >= 0)

        // Verify exact 15 / 10 / 5 / 0 tiers via WakeUpRewardPolicy.evaluateForVerifiedTimestamp
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US)
        assertEquals(15, WakeUpRewardPolicy.evaluateForVerifiedTimestamp(sdf.parse("${date}T08:45:00+05:30")!!.time, "user_lok").pointsAwarded)
        assertEquals(10, WakeUpRewardPolicy.evaluateForVerifiedTimestamp(sdf.parse("${date}T09:30:00+05:30")!!.time, "user_lok").pointsAwarded)
        assertEquals(5, WakeUpRewardPolicy.evaluateForVerifiedTimestamp(sdf.parse("${date}T10:30:00+05:30")!!.time, "user_lok").pointsAwarded)
        assertEquals(0, WakeUpRewardPolicy.evaluateForVerifiedTimestamp(sdf.parse("${date}T11:05:00+05:30")!!.time, "user_lok").pointsAwarded)

        val directRes = ProofAwardLedger.reconcileAndCreditWakeUp(
            store = db.writableDatabase,
            accountId = "user_early_test",
            date = date,
            evidenceId = "wk_ev_early_0845",
            submissionId = "wk_sub_early_0845",
            points = -10, // negative input must be clamped strictly >= 0
            validationStatus = "APPROVED",
            dev = false,
            timestamp = "${date}T08:45:00+05:30"
        )
        assertEquals(0, directRes.pointsAwarded)
        assertTrue(directRes.pointsAwarded >= 0)
    }
}
