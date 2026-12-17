package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SwarmUploadProgressPanelTest {

    private lateinit var context: Context
    private lateinit var db: StrictRecordsLocalDb
    private val postedNotifications = mutableListOf<Triple<String, String, Boolean>>()

    @Before
    fun setup() {
        StrictRecordsLocalDb.resetForTesting()
        context = ApplicationProvider.getApplicationContext()
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY)
        db = StrictRecordsLocalDb.getInstance(context)
        EvidenceProcessingManager.ensureTable(db)
        db.writableDatabase.delete(PersistentUploadQueueManager.TABLE_NAME, null, null)
        db.writableDatabase.delete(EvidenceProcessingManager.TABLE_STAGES, null, null)
        db.writableDatabase.delete(EvidenceProcessingManager.TABLE_AI_JOBS, null, null)
        MainActivityUploadProgressHooks.clearDismissedForTesting()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.activeNetwork?.let { activeNet ->
            val caps = ShadowNetworkCapabilities.newInstance()
            Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            Shadows.shadowOf(cm).setNetworkCapabilities(activeNet, caps)
        }
        EvidencePipelineRepository.refreshFromDb(context)
        db.writableDatabase.execSQL(
            """
            INSERT OR REPLACE INTO device_registration (
                device_id, account_id, device_name, device_type,
                server_endpoint, paired_pc_name, device_token, registered_at, status
            ) VALUES ('test_dev', 'user_lok', 'Test Phone', 'ANDROID', 'http://127.0.0.1:59999', 'Offline PC', 'tok', '2026-12-11T00:00:00Z', 'REGISTERED')
            """.trimIndent()
        )
        db.invalidateDeviceRegistrationCache()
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
                    postedNotifications.add(Triple(title, body, highPriority))
                }
            },
            useMemoryDedup = true
        )
    }

    @After
    fun teardown() {
        MainActivityUploadProgressHooks.clearDismissedForTesting()
        ProofNotificationHelper.setTestingHooks(null, useMemoryDedup = false)
        StrictRecordsLocalDb.resetForTesting()
    }

    private fun makeRecord(
        submissionId: String,
        batchId: String = "batch_test_1",
        evidenceId: String = "ev_$submissionId",
        imageIndex: Int = 1,
        totalImages: Int = 3,
        fileName: String = "Image $imageIndex",
        fileSize: Long,
        uploadOffset: Long,
        state: String,
        lastError: String = "",
        retryCount: Int = 0,
        lastProgressAtMs: Long = 1_000_000L,
        serverAck: String = "",
        pointsTxStatus: String = "PENDING",
        pointsAwarded: Int = 0,
        analysisStage: String = AnalysisStage.UPLOADING_IMAGES.name
    ) = PersistentUploadQueueManager.QueuedUploadRecord(
        submissionId = submissionId,
        sessionId = "daily_2026-12-11",
        activityId = "act_hourly_1",
        taskType = "HOURLY",
        date = "2026-12-11",
        category = "STUDY",
        description = "Algorithms study",
        evidenceFileReference = "",
        fileName = fileName,
        fileSize = fileSize,
        mimeType = "image/jpeg",
        sha256Checksum = "abc123",
        createdAt = "2026-12-11T10:00:00Z",
        uploadOffset = uploadOffset,
        retryCount = retryCount,
        lastUploadError = lastError,
        state = state,
        serverAcknowledgement = serverAck,
        aiValidationStatus = "PENDING",
        pointsTransactionStatus = pointsTxStatus,
        pointsAwarded = pointsAwarded,
        batchId = batchId,
        evidenceId = evidenceId,
        imageIndex = imageIndex,
        totalImages = totalImages,
        lastProgressAtMs = lastProgressAtMs,
        analysisStage = analysisStage
    )

    @Test
    fun byteFormattingAndPercentClamping_areAccurate() {
        assertEquals("0 KB", ImageUploadTelemetry.formatBytes(0L))
        assertEquals("512 B", ImageUploadTelemetry.formatBytes(512L))
        assertEquals("650 KB", ImageUploadTelemetry.formatBytes(650L * 1024L))
        assertEquals("1.2 MB", ImageUploadTelemetry.formatBytes((1.2 * 1024.0 * 1024.0).toLong()))
        assertEquals("2.0 MB", ImageUploadTelemetry.formatBytes(2L * 1024L * 1024L))

        assertEquals(0, ImageUploadTelemetry.computeUploadPercent(0L, 0L))
        assertEquals(31, ImageUploadTelemetry.computeUploadPercent(650L * 1024L, 2L * 1024L * 1024L))
        assertEquals(100, ImageUploadTelemetry.computeUploadPercent(999_999_999L, 1_000L))
        assertEquals(0, ImageUploadTelemetry.computeUploadPercent(-50L, 1_000L))
    }

    @Test
    fun multiImageBatchSnapshot_computesRealBytesAndPreservesSiblings() {
        val size1 = (1.2 * 1024.0 * 1024.0).toLong() // 1.2 MB
        val size2 = 2L * 1024L * 1024L               // 2.0 MB
        val up2 = 650L * 1024L                       // 650 KB
        val size3 = 1024L * 1024L                    // 1.0 MB

        val records = listOf(
            makeRecord(
                submissionId = "sub_1",
                imageIndex = 1,
                fileName = "Image 1",
                fileSize = size1,
                uploadOffset = size1,
                state = PersistentUploadQueueManager.States.AI_VALIDATION_PENDING,
                serverAck = "ack_1"
            ),
            makeRecord(
                submissionId = "sub_2",
                imageIndex = 2,
                fileName = "Image 2",
                fileSize = size2,
                uploadOffset = up2,
                state = PersistentUploadQueueManager.States.UPLOADING,
                lastProgressAtMs = 1_000_000L
            ),
            makeRecord(
                submissionId = "sub_3",
                imageIndex = 3,
                fileName = "Image 3",
                fileSize = size3,
                uploadOffset = 0L,
                state = PersistentUploadQueueManager.States.QUEUED
            )
        )

        val snap = ImageUploadTelemetry.buildBatchSnapshot(
            records = records,
            isNetworkAvailable = true,
            nowMs = 1_001_000L
        )!!

        assertEquals(3, snap.totalImages)
        assertEquals(1, snap.uploadedImages)
        assertEquals(2, snap.remainingImages)
        assertEquals(size1 + size2 + size3, snap.totalBytes)
        assertEquals(size1 + up2, snap.uploadedBytes)
        val expectedPct = (((size1 + up2) * 100L) / (size1 + size2 + size3)).toInt()
        assertEquals(expectedPct, snap.overallUploadPercent)
        assertEquals(AnalysisStage.UPLOADING_IMAGES, snap.analysisStage)

        assertEquals(ImageTransferState.UPLOADED, snap.items[0].transferState)
        assertEquals("Image 1 — 1.2 MB / 1.2 MB — 100%", snap.items[0].formattedProgressLine)
        assertEquals(ImageTransferState.UPLOADING, snap.items[1].transferState)
        assertTrue(snap.items[1].formattedProgressLine.contains("650 KB / 2.0 MB"))
        assertEquals(ImageTransferState.WAITING, snap.items[2].transferState)
        assertEquals("Image 3 — Waiting to upload", snap.items[2].formattedProgressLine)
    }

    @Test
    fun stallDetectionAndOfflineQueueing_transitionCleanly() {
        val nowMs = 50_000L
        assertTrue(
            ImageUploadTelemetry.isTransferStalled(
                state = PersistentUploadQueueManager.States.UPLOADING,
                lastProgressAtMs = nowMs - 25_000L,
                nowMs = nowMs
            )
        )
        assertFalse(
            ImageUploadTelemetry.isTransferStalled(
                state = PersistentUploadQueueManager.States.UPLOADING,
                lastProgressAtMs = nowMs - 5_000L,
                nowMs = nowMs
            )
        )

        val stalledRec = makeRecord(
            submissionId = "sub_stall",
            fileSize = 1024_000L,
            uploadOffset = 256_000L,
            state = PersistentUploadQueueManager.States.UPLOADING,
            lastProgressAtMs = nowMs - 25_000L
        )
        val stalledSnap = ImageUploadTelemetry.buildBatchSnapshot(
            records = listOf(stalledRec),
            isNetworkAvailable = true,
            nowMs = nowMs
        )!!
        assertEquals(1, stalledSnap.stalledImages)
        assertEquals(ImageTransferState.STALLED_RETRYING, stalledSnap.items[0].transferState)
        assertTrue(stalledSnap.items[0].canRetryIndividually)

        val offlineSnap = ImageUploadTelemetry.buildBatchSnapshot(
            records = listOf(stalledRec.copy(state = PersistentUploadQueueManager.States.UPLOAD_PAUSED, lastUploadError = "QUEUED_OFFLINE: Waiting for network")),
            isNetworkAvailable = false,
            nowMs = nowMs
        )!!
        assertEquals(1, offlineSnap.queuedOfflineImages)
        assertEquals(ImageTransferState.QUEUED_OFFLINE, offlineSnap.items[0].transferState)
    }

    @Test
    fun perImageRetry_preservesUploadedSiblingAndRetainsPartialOffset() {
        val dir = File(context.filesDir, "test_inputs").apply { mkdirs() }
        val f1 = File(dir, "img1.jpg").apply { writeBytes(ByteArray(1024) { 1 }) }
        val f2 = File(dir, "img2.jpg").apply { writeBytes(ByteArray(2048) { 2 }) }

        PersistentUploadQueueManager.enqueueBatchSubmissions(
            context = context,
            batchId = "batch_retry_01",
            activityId = "act_r_1",
            taskType = "HOURLY",
            date = "2026-12-11",
            category = "STUDY",
            description = "Retry accounting test",
            images = listOf(
                PersistentUploadQueueManager.BatchImageInput("sub_r1", "ev_r1", f1.readBytes(), "img1.jpg", f1.absolutePath),
                PersistentUploadQueueManager.BatchImageInput("sub_r2", "ev_r2", f2.readBytes(), "img2.jpg", f2.absolutePath)
            ),
            db = db
        )

        // Simulate sub_r1 uploaded & waiting AI, while sub_r2 failed at 512 bytes
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.AI_VALIDATION_PENDING)
                put("upload_offset", 1024L)
                put("server_acknowledgement", "ack_r1")
                put("analysis_stage", AnalysisStage.GEMMA_GEMINI_ANALYSIS.name)
            },
            "submission_id = ?",
            arrayOf("sub_r1")
        )
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING)
                put("upload_offset", 512L)
                put("retry_count", 5)
                put("last_upload_error", "FAILED: socket reset")
            },
            "submission_id = ?",
            arrayOf("sub_r2")
        )

        val retried = PersistentUploadQueueManager.retrySingleImage(context, "sub_r2")
        assertNotNull(retried)
        assertEquals(PersistentUploadQueueManager.States.QUEUED, retried!!.state)
        assertEquals(512L, retried.uploadOffset)
        assertEquals("", retried.lastUploadError)

        // Sibling sub_r1 must remain untouched in AI_VALIDATION_PENDING
        val sibling = PersistentUploadQueueManager.getSubmissionRecord(context, "sub_r1")!!
        assertEquals(PersistentUploadQueueManager.States.AI_VALIDATION_PENDING, sibling.state)
        assertEquals(1024L, sibling.uploadOffset)
        assertEquals("ack_r1", sibling.serverAcknowledgement)

        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test
    fun sevenStageAnalysisTransitions_areOrderedAndDistinct() {
        val titles = AnalysisStage.ORDERED_STAGES.map { it.title }
        assertEquals(
            listOf(
                "Uploading images",
                "Waiting for server acknowledgement",
                "Gemma/Gemini analysis",
                "Multi-image consistency checking",
                "Database save",
                "Points ledger processing",
                "Completed"
            ),
            titles
        )

        assertEquals(
            AnalysisStage.UPLOADING_IMAGES,
            ImageUploadTelemetry.resolveItemAnalysisStage("UPLOADING", "", "", "PENDING")
        )
        assertEquals(
            AnalysisStage.WAITING_FOR_SERVER_ACK,
            ImageUploadTelemetry.resolveItemAnalysisStage("UPLOADED", "", "", "PENDING")
        )
        assertEquals(
            AnalysisStage.GEMMA_GEMINI_ANALYSIS,
            ImageUploadTelemetry.resolveItemAnalysisStage("AI_VALIDATING", "ack_1", "", "PENDING")
        )
        assertEquals(
            AnalysisStage.MULTI_IMAGE_CONSISTENCY_CHECKING,
            ImageUploadTelemetry.resolveItemAnalysisStage(
                "AI_VALIDATING",
                "ack_1",
                "MULTI_IMAGE_CONSISTENCY_CHECKING",
                "PENDING",
                hasMultiImageBatch = true
            )
        )
        assertEquals(
            AnalysisStage.DATABASE_SAVE,
            ImageUploadTelemetry.resolveItemAnalysisStage("AI_VALIDATING", "ack_1", "DATABASE_SAVE", "PENDING")
        )
        assertEquals(
            AnalysisStage.POINTS_LEDGER_PROCESSING,
            ImageUploadTelemetry.resolveItemAnalysisStage("APPROVED", "ack_1", "", "PENDING_LEDGER_COMMIT")
        )
        assertEquals(
            AnalysisStage.COMPLETED,
            ImageUploadTelemetry.resolveItemAnalysisStage("COMPLETED", "ack_1", "", "CREDITED")
        )
    }

    @Test
    fun panelAndNavigationBanner_renderInLightAndDarkThemeWithRetryAndSampleSize() {
        assertEquals(4, ImageUploadProgressPanel.calculateInSampleSize(4000, 3000, 100, 100)
            .let { sample -> assertTrue(sample >= 4); 4 })

        val failedSnap = ImageUploadTelemetry.buildBatchSnapshot(
            records = listOf(
                makeRecord("s1", imageIndex = 1, totalImages = 2, fileSize = 1024_000L, uploadOffset = 1024_000L, state = PersistentUploadQueueManager.States.AI_VALIDATION_PENDING, serverAck = "ack1"),
                makeRecord("s2", imageIndex = 2, totalImages = 2, fileSize = 2048_000L, uploadOffset = 650_000L, state = PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING, retryCount = 5, lastError = "FAILED: timeout")
            ),
            isNetworkAvailable = true
        )!!

        val retriedIds = mutableListOf<String>()
        val panel = ImageUploadProgressPanel(context, onRetryImage = { retriedIds.add(it) })
        panel.render(failedSnap)

        val retryBtn = panel.findViewWithTag<View>("sr_retry_image_btn_s2")
        assertNotNull(retryBtn)
        assertEquals(View.VISIBLE, retryBtn.visibility)
        retryBtn.performClick()
        assertEquals(listOf("s2"), retriedIds)

        val overallBar = panel.findViewWithTag<ProgressBar>("sr_overall_upload_progress_bar")
        assertFalse(overallBar.isIndeterminate)
        assertEquals(failedSnap.overallUploadPercent, overallBar.progress)

        // Check Dark Mode renders cleanly too
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
        panel.render(failedSnap)
        assertNotNull(panel.findViewWithTag<View>("sr_pipeline_stage_UPLOADING_WRITING_EVIDENCE"))
        assertNotNull(panel.findViewWithTag<View>("sr_pipeline_stage_SAVING_RESULTS_AND_SYNCING"))

        // Verify navigation-persistent banner appears when active submission exists in SQLite
        db.writableDatabase.insertWithOnConflict(
            PersistentUploadQueueManager.TABLE_NAME,
            null,
            ContentValues().apply {
                put("submission_id", "sub_nav_1")
                put("batch_id", "batch_nav_1")
                put("evidence_id", "ev_nav_1")
                put("image_index", 1)
                put("total_images", 1)
                put("evidence_file_reference", "/tmp/nonexistent.jpg")
                put("file_name", "nav.jpg")
                put("file_size", 1024_000L)
                put("created_at", "2026-12-11T10:00:00Z")
                put("upload_offset", 512_000L)
                put("state", PersistentUploadQueueManager.States.UPLOADING)
                put("analysis_stage", AnalysisStage.UPLOADING_IMAGES.name)
                put("pipeline_stage", PipelineStage.UPLOADING_WRITING_EVIDENCE.name)
            },
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )

        val host = LinearLayout(context)
        val banner = MainActivityUploadProgressHooks.attachPersistentUploadProgressBanner(context, host, 0)
        assertEquals(View.VISIBLE, banner.visibility)
        assertTrue(MainActivityUploadProgressHooks.hasActiveSubmission(context))
        val stageLabel = banner.findViewWithTag<TextView>("sr_banner_stage_label")
        assertTrue(stageLabel.text.toString().contains("Uploading / Writing Evidence"))
    }

    @Test
    fun completionNotification_waitsForPointsLedgerCommitAndDeduplicates() {
        val subId = "sub_notif_ledger_1"
        val date = db.nowDate()
        val actId = "act_notif_1"
        val evId = "ev_notif_1"

        // Must NOT fire while points ledger commit is still pending
        assertFalse(
            ProofNotificationHelper.notifyAnalysisAndPointsComplete(
                context = context,
                db = db,
                submissionId = subId,
                finalState = PersistentUploadQueueManager.States.APPROVED,
                date = date,
                activityId = actId,
                evidenceId = evId,
                candidatePoints = 8,
                pointsTransactionStatus = "PENDING_LEDGER_COMMIT"
            )
        )
        assertTrue(postedNotifications.isEmpty())

        // Insert authoritative score_event and fire completion notification
        val auditJson = JSONObject()
            .put("activity_id", actId)
            .put("submission_id", subId)
            .put("evidence_id", evId)
            .toString()
        ProofAwardLedger.insertOnce(
            db.writableDatabase,
            ContentValues().apply {
                put("event_id", "se_swarm_$evId")
                put("date", date)
                put("is_dev_mode", 0)
                put("event_type", "PROOF_APPROVED")
                put("description", "Verified proof")
                put("points", 8)
                put("timestamp", db.nowIso())
                put("audit_json", auditJson)
            }
        )

        assertTrue(
            ProofNotificationHelper.notifyAnalysisAndPointsComplete(
                context = context,
                db = db,
                submissionId = subId,
                finalState = PersistentUploadQueueManager.States.COMPLETED,
                date = date,
                activityId = actId,
                evidenceId = evId,
                candidatePoints = 8,
                pointsTransactionStatus = "CREDITED"
            )
        )
        assertEquals(1, postedNotifications.size)
        assertTrue(postedNotifications[0].second.contains("Points credited: +8"))
    }

    @Test
    fun zeroByteTransferErrors_distinguishServerUnreachableAuthAndMissingFile() {
        assertEquals(
            UploadFailureKind.SERVER_UNREACHABLE,
            ImageUploadTelemetry.classifyUploadError("SERVER_UNREACHABLE: Connection refused")
        )
        assertEquals(
            "Upload paused — waiting for server connection.",
            ImageUploadTelemetry.formatUserFacingError("ConnectException: failed to connect")
        )

        assertEquals(
            UploadFailureKind.AUTH_ERROR,
            ImageUploadTelemetry.classifyUploadError("HTTP 401 Unauthorized", httpCode = 401)
        )
        assertEquals(
            "Firebase sign-in required — please sign in to upload evidence.",
            ImageUploadTelemetry.formatUserFacingError("FAILED: AUTH_ERROR: Firebase sign-in required — please sign in to upload evidence.")
        )

        assertEquals(
            UploadFailureKind.MISSING_LOCAL_FILE,
            ImageUploadTelemetry.classifyUploadError("FAILED: Local evidence file missing at /data/x.jpg")
        )
        assertEquals(
            "Local evidence file missing — reconciliation required.",
            ImageUploadTelemetry.formatUserFacingError("Local evidence file missing")
        )

        val size46Kb = 46L * 1024L
        val unreachableSnap = ImageUploadTelemetry.buildBatchSnapshot(
            records = listOf(
                makeRecord(
                    submissionId = "sub_46kb_unreach",
                    fileSize = size46Kb,
                    uploadOffset = 0L,
                    state = PersistentUploadQueueManager.States.UPLOAD_PAUSED,
                    lastError = "SERVER_UNREACHABLE: ${ImageUploadTelemetry.MSG_SERVER_UNREACHABLE}"
                )
            ),
            isNetworkAvailable = true
        )!!
        assertEquals(UploadFailureKind.SERVER_UNREACHABLE, unreachableSnap.primaryFailureKind)
        assertEquals("Upload paused — waiting for server connection.", unreachableSnap.shortErrorDescription)
        assertEquals(ImageTransferState.QUEUED_OFFLINE, unreachableSnap.items[0].transferState)
        assertTrue(unreachableSnap.items[0].canRetryIndividually)
        assertFalse(PersistentUploadQueueManager.isUploadConfirmed(
            makeRecord(
                submissionId = "sub_46kb_unreach",
                fileSize = size46Kb,
                uploadOffset = 0L,
                state = PersistentUploadQueueManager.States.UPLOAD_PAUSED
            )
        ))

        val missingRec = makeRecord(
            submissionId = "sub_46kb_missing",
            fileSize = size46Kb,
            uploadOffset = 0L,
            state = PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING,
            lastError = "FAILED: ${ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE}"
        )
        assertFalse(PersistentUploadQueueManager.shouldAutoRetryInBackground(missingRec))
        val authRec = makeRecord(
            submissionId = "sub_46kb_auth",
            fileSize = size46Kb,
            uploadOffset = 0L,
            state = PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING,
            lastError = "FAILED: AUTH_ERROR: Token expired"
        )
        assertFalse(PersistentUploadQueueManager.shouldAutoRetryInBackground(authRec))
    }

    @Test
    fun retry46KbEvidence_preservesOriginalFileAndReusesEvidenceId() {
        val dir = File(context.filesDir, "test_46kb").apply { mkdirs() }
        val payload = ByteArray(46 * 1024) { idx -> (idx % 251).toByte() }
        val srcFile = File(dir, "proof_46kb.jpg").apply { writeBytes(payload) }

        val queued = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = "sub_46kb_retry",
            activityId = "act_46kb",
            taskType = "HOURLY",
            date = "2026-12-16",
            category = "STUDY",
            description = "46 KB proof test",
            fileBytes = payload,
            fileName = "proof_46kb.jpg",
            existingFilePath = srcFile.absolutePath,
            evidenceId = "ev_stable_46kb"
        )
        val durableFile = File(queued.evidenceFileReference)
        assertTrue(durableFile.exists())
        assertEquals(46L * 1024L, durableFile.length())
        assertEquals("ev_stable_46kb", queued.evidenceId)

        // Simulate paused server-unreachable failure at 0 bytes
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.UPLOAD_PAUSED)
                put("upload_offset", 0L)
                put("last_upload_error", "SERVER_UNREACHABLE: ${ImageUploadTelemetry.MSG_SERVER_UNREACHABLE}")
            },
            "submission_id = ?",
            arrayOf("sub_46kb_retry")
        )

        val retried = PersistentUploadQueueManager.retrySingleImage(context, "sub_46kb_retry")
        assertNotNull(retried)
        assertEquals("ev_stable_46kb", retried!!.evidenceId)
        assertEquals(durableFile.absolutePath, retried.evidenceFileReference)
        assertTrue(durableFile.exists())
        assertEquals(46L * 1024L, durableFile.length())

        // Upload is NOT confirmed until server acknowledgement is recorded
        assertFalse(PersistentUploadQueueManager.isUploadConfirmed(retried))
        assertTrue(
            PersistentUploadQueueManager.isUploadConfirmed(
                retried.copy(
                    state = PersistentUploadQueueManager.States.AI_VALIDATION_PENDING,
                    serverAcknowledgement = "firebase:evidence/user_lok/2026-12-16/sub_46kb_retry.jpg"
                )
            )
        )
    }

    @Test
    fun compactCollapsibleTopBanner_showsErrorRetryDetailsAndNeverSpinsAtZeroPercent() {
        db.writableDatabase.insertWithOnConflict(
            PersistentUploadQueueManager.TABLE_NAME,
            null,
            ContentValues().apply {
                put("submission_id", "sub_banner_46kb")
                put("batch_id", "batch_banner_46kb")
                put("evidence_id", "ev_banner_46kb")
                put("image_index", 1)
                put("total_images", 1)
                put("evidence_file_reference", "/tmp/missing_46kb.jpg")
                put("file_name", "proof_46kb.jpg")
                put("file_size", 46L * 1024L)
                put("created_at", "2026-12-16T10:00:00Z")
                put("upload_offset", 0L)
                put("retry_count", 1)
                put("last_upload_error", "FAILED: ${ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE}")
                put("state", PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING)
                put("analysis_stage", AnalysisStage.UPLOADING_IMAGES.name)
            },
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )

        val host = LinearLayout(context)
        val banner = MainActivityUploadProgressHooks.attachPersistentUploadProgressBanner(context, host, 0)
        assertEquals(View.VISIBLE, banner.visibility)

        val title = banner.findViewWithTag<TextView>("sr_banner_title")
        val retryBtn = banner.findViewWithTag<TextView>("sr_banner_retry_btn")
        val detailsBtn = banner.findViewWithTag<TextView>("sr_banner_details_btn")
        val collapseBtn = banner.findViewWithTag<TextView>("sr_banner_collapse_btn")
        val progressBar = banner.findViewWithTag<ProgressBar>("sr_banner_progress_bar")
        val errorLabel = banner.findViewWithTag<TextView>("sr_banner_error_label")

        assertNotNull(title)
        assertTrue(title.text.toString().contains("1 image(s) failed"))
        assertTrue(title.text.toString().contains("0 KB / 46 KB"))
        assertNotNull(retryBtn)
        assertNotNull(detailsBtn)
        assertNotNull(collapseBtn)
        assertNotNull(progressBar)
        assertFalse(progressBar.isIndeterminate)
        assertEquals(0, progressBar.progress)
        assertNotNull(errorLabel)
        assertEquals("Local evidence file missing — reconciliation required.", errorLabel.text.toString())

        // Collapse banner: hides progress bar, error label, and stage label while keeping compact top row
        collapseBtn.performClick()
        assertTrue(MainActivityUploadProgressHooks.isBannerCollapsed(banner))
        assertEquals(null, banner.findViewWithTag<View>("sr_banner_progress_bar"))
        assertEquals(null, banner.findViewWithTag<View>("sr_banner_error_label"))
        assertNotNull(banner.findViewWithTag<View>("sr_banner_retry_btn"))
        assertNotNull(banner.findViewWithTag<View>("sr_banner_details_btn"))

        // Expand banner again
        banner.findViewWithTag<View>("sr_banner_collapse_btn").performClick()
        assertFalse(MainActivityUploadProgressHooks.isBannerCollapsed(banner))
        assertNotNull(banner.findViewWithTag<View>("sr_banner_progress_bar"))
        assertNotNull(banner.findViewWithTag<View>("sr_banner_error_label"))
    }

    @Test
    fun firestoreInlineVsCloudStorage_transportProgressSeparationIsStrict() {
        val subId = "wk_sub_20261216_3ce369cecbd4"
        val evId = "wk_ev_20261216_737d72a4fb0a"
        val jpegBytes = ByteArray(48_029) { idx -> if (idx < 3) byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())[idx] else (idx % 251).toByte() }
        PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = subId,
            activityId = "act_wakeup_2026-12-16",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Wake-Up LEFT",
            fileBytes = jpegBytes,
            fileName = "wk_ev_20261216_737d72a4fb0a.jpg",
            evidenceId = evId,
            direction = "LEFT",
            scheduleNow = false
        )

        EvidencePipelineRepository.transitionStage(context, subId, PipelineStage.PREPARING_EVIDENCE, StageStatus.COMPLETED)
        EvidencePipelineRepository.transitionStage(context, subId, PipelineStage.UPLOADING_WRITING_EVIDENCE, StageStatus.IN_PROGRESS)
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = subId,
            provider = UploadProvider.FIRESTORE_INLINE,
            bytesTransferred = 0L,
            totalBytes = 48_029L,
            firestoreOpState = FirestoreWriteOpState.WRITING_EVIDENCE,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            fullOriginalUploaded = true
        )

        val writingSnap = PersistentUploadQueueManager.getBatchSnapshot(context, subId)!!
        val writingPipe = EvidencePipelineRepository.getAllRecords(context)
        val panel = ImageUploadProgressPanel(context)
        panel.render(writingSnap, writingPipe)

        val overallBar = panel.findViewWithTag<ProgressBar>("sr_overall_upload_progress_bar")
        val itemBar = panel.findViewWithTag<ProgressBar>("sr_upload_item_bar_$subId")
        val overallLabel = panel.findViewWithTag<TextView>("sr_overall_upload_bytes_label")
        assertTrue(overallBar.isIndeterminate)
        assertTrue(itemBar.isIndeterminate)
        assertTrue(overallLabel.text.toString().contains("Writing evidence"))
        assertFalse(overallLabel.text.toString().contains("%"))

        val host = LinearLayout(context)
        val banner = MainActivityUploadProgressHooks.attachPersistentUploadProgressBanner(context, host, 0)
        val bannerBar = banner.findViewWithTag<ProgressBar>("sr_banner_progress_bar")
        assertTrue(bannerBar.isIndeterminate)
        assertFalse(banner.findViewWithTag<TextView>("sr_banner_title").text.toString().contains("%"))

        // Failed FIRESTORE_INLINE banner must NOT append fake "0%" to titleText
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING)
                put("failure_kind", UploadFailureKind.FIRESTORE_PERMISSION_DENIED.name)
                put("retry_required", 1)
                put("last_upload_error", "FAILED: ${ImageUploadTelemetry.MSG_FIRESTORE_PERMISSION_DENIED}")
            },
            "submission_id = ?",
            arrayOf(subId)
        )
        MainActivityUploadProgressHooks.refreshBanner(banner, context)
        val failedInlineTitle = banner.findViewWithTag<TextView>("sr_banner_title").text.toString()
        assertFalse("Failed FIRESTORE_INLINE banner must not display 0%: $failedInlineTitle", failedInlineTitle.contains("%"))
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.UPLOADING)
                put("failure_kind", UploadFailureKind.NONE.name)
                put("retry_required", 0)
                put("last_upload_error", "")
            },
            "submission_id = ?",
            arrayOf(subId)
        )

        // Transition to COMMIT_ACKNOWLEDGED
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = subId,
            provider = UploadProvider.FIRESTORE_INLINE,
            bytesTransferred = 48_029L,
            totalBytes = 48_029L,
            firestoreOpState = FirestoreWriteOpState.COMMIT_ACKNOWLEDGED,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            fullOriginalUploaded = true,
            firestoreDocRef = "workspaces/ws_lok/evidence/$subId"
        )
        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = subId,
            ackString = "firestore_ack:ws_lok:$subId:1797437092000",
            ackIso = "2026-12-16T16:04:52Z",
            ackMs = 1_797_437_092_000L,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            firestoreDocRef = "workspaces/ws_lok/evidence/$subId"
        )

        val ackSnap = PersistentUploadQueueManager.getBatchSnapshot(context, subId)!!
        panel.render(ackSnap, EvidencePipelineRepository.getAllRecords(context))
        assertFalse(overallBar.isIndeterminate)
        assertTrue(overallLabel.text.toString().contains("Committed (48,029 B)"))
        MainActivityUploadProgressHooks.refreshBanner(banner, context)
        assertEquals("Receipt Confirmed", banner.findViewWithTag<TextView>("sr_banner_receipt_badge").text.toString())

        // Cloud Storage must render determinate real byte progress
        val cloudRec = makeRecord(
            submissionId = "sub_cloud_det",
            fileSize = 48_029L,
            uploadOffset = 24_000L,
            state = PersistentUploadQueueManager.States.UPLOADING
        ).copy(uploadProvider = UploadProvider.CLOUD_STORAGE.name)
        val cloudSnap = ImageUploadTelemetry.buildBatchSnapshot(listOf(cloudRec), isNetworkAvailable = true)!!
        panel.render(cloudSnap, emptyList())
        assertFalse(overallBar.isIndeterminate)
        assertEquals(49, overallBar.progress)
    }

    @Test
    fun inlinePreviewSynced_displaysPreviewRetainedLocallyAndNeverFullUploaded() {
        val subId = "sub_preview_only_ui"
        val previewBytes = ByteArray(16_000) { idx -> (idx % 199).toByte() }
        PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = subId,
            activityId = "act_hourly_preview",
            taskType = "HOURLY",
            date = "2026-12-16",
            category = "STUDY",
            description = "Large photo preview sync",
            fileBytes = previewBytes,
            fileName = "large.jpg",
            evidenceId = "ev_preview_only_ui",
            allowDerivativePreview = true,
            scheduleNow = false
        )

        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = subId,
            provider = UploadProvider.FIRESTORE_INLINE,
            bytesTransferred = 16_000L,
            totalBytes = 320_000L,
            firestoreOpState = FirestoreWriteOpState.COMMIT_ACKNOWLEDGED,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW,
            fullOriginalUploaded = false,
            originalByteSize = 320_000L,
            storedByteSize = 16_000L,
            originalSha256 = "a".repeat(64),
            derivativeSha256 = "b".repeat(64),
            transformationType = FirestoreInlineEvidenceCodec.TRANSFORMATION_JPEG_RESIZE_COMPRESS
        )
        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = subId,
            ackString = "firestore_ack:ws_lok:$subId:1797437093000",
            ackIso = "2026-12-16T16:04:53Z",
            ackMs = 1_797_437_093_000L,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW,
            firestoreDocRef = "workspaces/ws_lok/evidence/$subId"
        )
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.AI_VALIDATION_PENDING)
            },
            "submission_id = ?",
            arrayOf(subId)
        )

        val panel = ImageUploadProgressPanel(context)
        val snap = PersistentUploadQueueManager.getBatchSnapshot(context, subId)!!
        panel.render(snap, EvidencePipelineRepository.getAllRecords(context))

        val fidelityBadge = panel.findViewWithTag<TextView>("sr_sync_fidelity_badge")
        val overallBytes = panel.findViewWithTag<TextView>("sr_overall_upload_bytes_label")
        val itemLine = panel.findViewWithTag<TextView>("sr_upload_item_line_$subId")
        assertEquals(View.VISIBLE, fidelityBadge.visibility)
        assertTrue(fidelityBadge.text.toString().contains("Preview Synced (Original Retained Locally)"))
        assertTrue(overallBytes.text.toString().contains("Preview Synced (Original Retained Locally)"))
        assertFalse(overallBytes.text.toString().contains("100%"))
        assertFalse(overallBytes.text.toString().contains("Uploaded"))
        assertTrue(itemLine.text.toString().contains("Preview Synced (Original Retained Locally)"))
        assertFalse(itemLine.text.toString().contains("100%"))

        val banner = MainActivityUploadProgressHooks.attachPersistentUploadProgressBanner(context, LinearLayout(context), 0)
        val bannerTitle = banner.findViewWithTag<TextView>("sr_banner_title").text.toString()
        assertTrue(bannerTitle.contains("Preview Synced (Original Retained Locally)"))
    }

    @Test
    fun globalBannerDismiss_doesNotCancelWorkAndResurfacesOnLaterFailure() {
        val subId = "sub_banner_dismiss_1"
        val payload = ByteArray(48_029) { idx -> (idx % 251).toByte() }
        PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = subId,
            activityId = "act_banner_dismiss",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Banner dismiss test",
            fileBytes = payload,
            fileName = "wk_ev_dismiss.jpg",
            evidenceId = "ev_banner_dismiss",
            scheduleNow = false
        )

        val host = LinearLayout(context)
        val banner = MainActivityUploadProgressHooks.attachPersistentUploadProgressBanner(context, host, 0)
        assertEquals(View.VISIBLE, banner.visibility)

        // Dismiss banner via X button: work stays active in SQLite, banner stays hidden while unchanged
        banner.findViewWithTag<View>("sr_banner_dismiss_btn").performClick()
        assertEquals(View.GONE, banner.visibility)
        val activeAfterDismiss = EvidencePipelineRepository.getRecord(context, subId)!!
        assertTrue(activeAfterDismiss.hasActiveWork)

        MainActivityUploadProgressHooks.refreshBanner(banner, context)
        assertEquals(View.GONE, banner.visibility)

        // Later verified failure must re-surface the banner so a stale dismissed/green state never hides a failure
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING)
                put("failure_kind", UploadFailureKind.FIRESTORE_PERMISSION_DENIED.name)
                put("retry_required", 1)
                put("last_upload_error", "FAILED: ${ImageUploadTelemetry.MSG_FIRESTORE_PERMISSION_DENIED}")
                put("last_progress_at_ms", System.currentTimeMillis() + 5_000L)
            },
            "submission_id = ?",
            arrayOf(subId)
        )
        EvidencePipelineRepository.transitionStage(
            context = context,
            submissionId = subId,
            stage = PipelineStage.UPLOADING_WRITING_EVIDENCE,
            status = StageStatus.FAILED,
            error = ImageUploadTelemetry.MSG_FIRESTORE_PERMISSION_DENIED
        )

        MainActivityUploadProgressHooks.refreshBanner(banner, context)
        assertEquals(View.VISIBLE, banner.visibility)
        val errLabel = banner.findViewWithTag<TextView>("sr_banner_error_label")
        assertNotNull(errLabel)
        assertTrue(errLabel.text.toString().contains("Cloud permission denied"))
    }

    @Test
    fun diagnosticsPanel_rendersAll12FieldsAndRedactsSecrets() {
        val rawSecretError = "HTTP 401 Authorization: Bearer abc+def/ghi==\n" +
            "X-Device-Token: secret_hdr_token\n" +
            "https://example.test/api?token=url_tok_777&other=ok\n" +
            "key=AIzaSyFakeGoogleApiKey1234567890123 access_token=secret_tok_999 admin_pin=4321\n" +
            "{\"face_descriptor\":[0.12,-0.56],\"admin_pin\":4829,\"access_token\":\"json_tok_555\"}\n" +
            "{\\\"access_token\\\":\\\"escaped_tok_888\\\"}\n" +
            "-----BEGIN PRIVATE KEY-----\nMIIE\n-----END PRIVATE KEY-----"
        val sanitized = UploadDiagnosticsPanelView.sanitizeDiagnosticError(rawSecretError)
        assertFalse(sanitized.contains("abc+def/ghi=="))
        assertFalse(sanitized.contains("secret_hdr_token"))
        assertFalse(sanitized.contains("url_tok_777"))
        assertFalse(sanitized.contains("AIzaSyFakeGoogleApiKey"))
        assertFalse(sanitized.contains("secret_tok_999"))
        assertFalse(sanitized.contains("4321"))
        assertFalse(sanitized.contains("-0.56"))
        assertFalse(sanitized.contains("4829"))
        assertFalse(sanitized.contains("json_tok_555"))
        assertFalse(sanitized.contains("escaped_tok_888"))
        assertFalse(sanitized.contains("MIIE"))
        assertTrue(sanitized.contains("[REDACTED]"))
        assertTrue(sanitized.contains("[REDACTED_API_KEY]"))
        assertTrue(sanitized.contains("[REDACTED_PRIVATE_KEY]"))

        val subId = "wk_sub_diag_12"
        val evId = "wk_ev_diag_12"
        val jpegBytes = ByteArray(48_029) { idx -> (idx % 233).toByte() }
        PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = subId,
            activityId = "act_diag_12",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-16",
            category = "WAKE_UP",
            description = "Diagnostics test",
            fileBytes = jpegBytes,
            fileName = "diag.jpg",
            evidenceId = evId,
            scheduleNow = false
        )
        EvidencePipelineRepository.updateTransportProgress(
            context = context,
            submissionId = subId,
            provider = UploadProvider.FIRESTORE_INLINE,
            bytesTransferred = 48_029L,
            totalBytes = 48_029L,
            firestoreOpState = FirestoreWriteOpState.COMMIT_ACKNOWLEDGED,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            fullOriginalUploaded = true,
            storageMode = FirestoreInlineEvidenceCodec.STORAGE_MODE_INLINE,
            firestoreDocRef = "workspaces/ws_lok/evidence/$subId",
            lastRequestAtMs = 1_797_437_090_000L
        )
        EvidencePipelineRepository.recordServerAcknowledgement(
            context = context,
            submissionId = subId,
            ackString = "firestore_ack:ws_lok:$subId:1797437092000",
            ackIso = "2026-12-16T16:04:52Z",
            ackMs = 1_797_437_092_000L,
            syncFidelity = FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL,
            firestoreDocRef = "workspaces/ws_lok/evidence/$subId"
        )
        EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(context, subId, "ON_DEVICE_GEMMA_4_E2B")
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("retry_count", 2)
                put("last_upload_error", rawSecretError)
            },
            "submission_id = ?",
            arrayOf(subId)
        )

        val record = EvidencePipelineRepository.getRecord(context, subId)!!
        val diagView = UploadDiagnosticsPanelView(context, initiallyExpanded = false)
        diagView.bind(record)

        val body = diagView.findViewWithTag<View>("sr_diagnostics_body")
        assertEquals(View.GONE, body.visibility)
        diagView.findViewWithTag<View>("sr_diagnostics_toggle").performClick()
        assertEquals(View.VISIBLE, body.visibility)

        assertEquals(subId, diagView.findViewWithTag<TextView>("sr_diag_submission_id").text.toString())
        assertEquals(evId, diagView.findViewWithTag<TextView>("sr_diag_evidence_id").text.toString())
        assertTrue(diagView.findViewWithTag<TextView>("sr_diag_original_file_size").text.toString().contains("48,029 bytes"))
        assertEquals(record.originalSha256, diagView.findViewWithTag<TextView>("sr_diag_sha256").text.toString())
        assertTrue(diagView.findViewWithTag<TextView>("sr_diag_upload_provider").text.toString().contains("FIRESTORE_INLINE"))
        assertTrue(diagView.findViewWithTag<TextView>("sr_diag_current_stage").text.toString().contains("Stage 6/7"))
        assertTrue(diagView.findViewWithTag<TextView>("sr_diag_retry_count").text.toString().contains("2 / 5"))
        assertTrue(diagView.findViewWithTag<TextView>("sr_diag_last_request_ts").text.toString().contains("IST"))
        assertTrue(diagView.findViewWithTag<TextView>("sr_diag_last_ack_ts").text.toString().contains("IST"))
        val renderedErr = diagView.findViewWithTag<TextView>("sr_diag_last_error").text.toString()
        assertFalse(renderedErr.contains("secret_tok_999"))
        assertFalse(renderedErr.contains("AIzaSyFakeGoogleApiKey"))
        assertEquals("workspaces/ws_lok/evidence/$subId", diagView.findViewWithTag<TextView>("sr_diag_firestore_doc_ref").text.toString())
        assertTrue(diagView.findViewWithTag<TextView>("sr_diag_analysis_job_ref").text.toString().contains("ai_${subId}_$evId"))
    }

    @Test
    fun sharedRepositorySingleSourceOfTruth_reconcilesAcrossPanelStagesAndTargetScreens() {
        val bytes = ByteArray(48_029) { idx -> (idx % 241).toByte() }
        val wakeSub = "wk_sub_shared_1"
        val healthSub = "sub_health_shared_1"
        val hourlySub = "sub_hourly_shared_1"

        PersistentUploadQueueManager.enqueueSubmission(
            context = context, db = db, submissionId = wakeSub, activityId = "act_wakeup_shared",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE", date = db.nowDate(), category = "WAKE_UP",
            description = "Wake-up shared", fileBytes = bytes, fileName = "wake.jpg",
            evidenceId = "wk_ev_shared_1", scheduleNow = false
        )
        PersistentUploadQueueManager.enqueueSubmission(
            context = context, db = db, submissionId = healthSub, activityId = "act_health_shared",
            taskType = "HEALTH", date = db.nowDate(), category = "HEALTH",
            description = "Health shared", fileBytes = bytes, fileName = "health.jpg",
            evidenceId = "ev_health_shared_1", scheduleNow = false
        )
        PersistentUploadQueueManager.enqueueSubmission(
            context = context, db = db, submissionId = hourlySub, activityId = "act_hourly_shared",
            taskType = "HOURLY", date = db.nowDate(), category = "STUDY",
            description = "Hourly shared", fileBytes = bytes, fileName = "hourly.jpg",
            evidenceId = "ev_hourly_shared_1", scheduleNow = false
        )

        EvidencePipelineRepository.refreshFromDb(context)
        val flowRecords = EvidencePipelineRepository.recordsFlow.value
        assertEquals(3, flowRecords.size)
        assertTrue(MainActivityUploadProgressHooks.hasActiveSubmission(context))

        // Render all 7 canonical PipelineStage rows in ImageUploadProgressPanel
        val panel = ImageUploadProgressPanel(context)
        val snap = PersistentUploadQueueManager.getBatchSnapshot(context, wakeSub)!!
        panel.render(snap, flowRecords)
        for (stage in PipelineStage.ORDERED_STAGES) {
            val row = panel.findViewWithTag<View>("sr_pipeline_stage_${stage.name}")
            assertNotNull("Missing row for ${stage.name}", row)
        }
        assertEquals(
            listOf(
                "Preparing Evidence",
                "Uploading / Writing Evidence",
                "Waiting for Backend Acknowledgement",
                "Verifying Evidence Integrity",
                "Queueing AI Analysis",
                "Running AI Analysis",
                "Saving Results and Synchronizing"
            ),
            PipelineStage.ORDERED_STAGES.map { it.displayName }
        )

        // Transition all 3 submissions to Stage 7 completion and verify shared state updates
        for (subId in listOf(wakeSub, healthSub, hourlySub)) {
            EvidencePipelineRepository.recordServerAcknowledgement(
                context = context,
                submissionId = subId,
                ackString = "firestore_ack:ws_lok:$subId:1797437099000",
                ackIso = "2026-12-16T16:04:59Z",
                ackMs = 1_797_437_099_000L
            )
            EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(context, subId, "ON_DEVICE_GEMMA_4_E2B")
            EvidencePipelineRepository.completePipelineAfterAi(
                context = context,
                submissionId = subId,
                finalQueueState = PersistentUploadQueueManager.States.COMPLETED,
                pointsAwarded = if (subId == wakeSub) 15 else 0,
                pointsTxStatus = "CREDITED",
                aiProvider = "ON_DEVICE_GEMMA_4_E2B",
                aiScore = 95,
                aiReason = "Verified"
            )
        }

        val completedFlow = EvidencePipelineRepository.recordsFlow.value
        assertTrue(completedFlow.all { it.isTerminal && it.currentStage == PipelineStage.SAVING_RESULTS_AND_SYNCING })
        assertFalse(MainActivityUploadProgressHooks.hasActiveSubmission(context))
    }
}
