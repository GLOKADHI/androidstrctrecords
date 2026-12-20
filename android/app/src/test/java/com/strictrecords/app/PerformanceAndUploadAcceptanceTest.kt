package com.strictrecords.app

import android.content.ComponentCallbacks2
import android.content.ContentValues
import android.content.Context
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PerformanceAndUploadAcceptanceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetAllSingletons()
    }

    @After
    fun tearDown() {
        resetAllSingletons()
    }

    private fun resetAllSingletons() {
        StartupStageCoordinator.resetForTesting()
        ResourceAwareTaskCoordinator.resetForTesting()
        ScreenStateCacheManager.shared.clearAll()
        LivingEnvironmentAnimator.setTestAnimatorScaleOverride(null)
        LivingEnvironmentAnimator.invalidatePolicyCache()
        LivingEnvironmentAnimator.sharedAmbientTicker.resetForTest()
        BatteryExecutionManager.setStrictSessionActive(false)
        BatteryExecutionManager.setActiveVerificationRunning(false)
        BatteryExecutionManager.setScreenLocked(false)
        BatteryExecutionManager.setUiForeground(true)
        FirebaseStorageClient.resetStorageBucketCircuitBreaker(context)
        StrictRecordsLocalDb.resetForTesting()
        context.deleteDatabase("strictrecords_android.db")
        context.getSharedPreferences("strictrecords_coordinator_deferred_v1", Context.MODE_PRIVATE).edit().clear().commit()
        FirebaseConfig.prefs(context).edit().clear().commit()
    }

    // -------------------------------------------------------------------------
    // 1. StartupStageCoordinator: 4-stage progression, Stage 3/4 deferral & idempotency
    // -------------------------------------------------------------------------

    @Test
    fun startupStageCoordinator_defersStage3And4UntilPostFirstFrameAndRunsIdempotentInit() {
        StartupStageCoordinator.markStage1Started(context)
        assertEquals(StartupStageCoordinator.Stage.STAGE_1_SHELL, StartupStageCoordinator.currentStage())

        val stage3Runs = AtomicInteger(0)
        val stage4Runs = AtomicInteger(0)
        val stage3Latch = CountDownLatch(1)
        val stage4Latch = CountDownLatch(1)

        StartupStageCoordinator.scheduleStage3("deferred_ml_warmup") {
            stage3Runs.incrementAndGet()
            stage3Latch.countDown()
        }
        StartupStageCoordinator.scheduleStage3("deferred_ml_warmup") {
            stage3Runs.incrementAndGet()
        }
        StartupStageCoordinator.scheduleStage4("deferred_cloud_reconcile") {
            stage4Runs.incrementAndGet()
            stage4Latch.countDown()
        }

        // Before first frame, Stage 3 and Stage 4 must remain deferred
        assertEquals(0, stage3Runs.get())
        assertEquals(0, stage4Runs.get())

        StartupStageCoordinator.markStage2VisibleDataStarted()
        assertEquals(StartupStageCoordinator.Stage.STAGE_2_VISIBLE_DATA, StartupStageCoordinator.currentStage())
        assertEquals(0, stage3Runs.get())
        assertEquals(0, stage4Runs.get())

        // Render first frame and advance Robolectric main looper past Stage 3 (1500ms) + Stage 4 (+350ms)
        StartupStageCoordinator.markFirstInteractiveFrameRendered(context)
        val mainLooper = shadowOf(Looper.getMainLooper())
        mainLooper.idleFor(1_600, TimeUnit.MILLISECONDS)
        assertTrue(StartupStageCoordinator.isStageAtLeast(StartupStageCoordinator.Stage.STAGE_3_DEFERRED_FEATURES))
        assertTrue("Stage 3 task should run after post-first-frame delay", stage3Latch.await(3, TimeUnit.SECONDS))

        mainLooper.idleFor(500, TimeUnit.MILLISECONDS)
        assertTrue(StartupStageCoordinator.isStageAtLeast(StartupStageCoordinator.Stage.STAGE_4_BACKGROUND_SYNC))
        assertTrue("Stage 4 task should run after Stage 3 promotion", stage4Latch.await(3, TimeUnit.SECONDS))
        assertEquals("Duplicate Stage 3 key must run once", 1, stage3Runs.get())
        assertEquals("Stage 4 task must run once", 1, stage4Runs.get())

        // Idempotent ensureFeatureInitialized
        val featureInitCount = AtomicInteger(0)
        StartupStageCoordinator.ensureFeatureInitialized("camerax_wakeup") { featureInitCount.incrementAndGet() }
        StartupStageCoordinator.ensureFeatureInitialized("camerax_wakeup") { featureInitCount.incrementAndGet() }
        assertTrue(StartupStageCoordinator.isFeatureInitialized("camerax_wakeup"))
        assertEquals(1, featureInitCount.get())
    }

    // -------------------------------------------------------------------------
    // 2. ResourceAwareTaskCoordinator: priorities, capacity eviction, dedup, cpuHeavyGate, trim, persistTag
    // -------------------------------------------------------------------------

    @Test
    fun resourceAwareTaskCoordinator_enforcesCapacityDeduplicationCpuGateTrimAndPersistence() {
        ResourceAwareTaskCoordinator.initialize(context)
        ResourceAwareTaskCoordinator.onAppForegroundChanged(true)

        // (a) Mutual exclusion via cpuHeavyGate (Semaphore(1))
        val concurrentCount = AtomicInteger(0)
        val maxObservedConcurrent = AtomicInteger(0)
        val gateLatch = CountDownLatch(6)
        val pool = Executors.newFixedThreadPool(4)
        try {
            repeat(6) {
                pool.submit {
                    ResourceAwareTaskCoordinator.runWithCpuHeavyPermit(
                        priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE,
                        timeoutMs = 5_000L
                    ) {
                        val active = concurrentCount.incrementAndGet()
                        maxObservedConcurrent.updateAndGet { prev -> maxOf(prev, active) }
                        Thread.sleep(25)
                        concurrentCount.decrementAndGet()
                    }
                    gateLatch.countDown()
                }
            }
            assertTrue(gateLatch.await(8, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals("cpuHeavyGate must prevent concurrent heavy execution", 1, maxObservedConcurrent.get())

        // (b) taskKey deduplication & P3 eviction under backpressure (never dropping P0/P1)
        // Hold cpuHeavyGate on a background thread while filling the 128-capacity queue on CPU_HEAVY lane
        val holdPermitLatch = CountDownLatch(1)
        val releasePermitLatch = CountDownLatch(1)
        val blockerStarted = CountDownLatch(1)
        val blockerAccepted = ResourceAwareTaskCoordinator.enqueueUnique(
            taskKey = "cpu_blocker",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P0_CRITICAL,
            isCpuHeavy = true
        ) {
            blockerStarted.countDown()
            holdPermitLatch.await(5, TimeUnit.SECONDS)
            releasePermitLatch.countDown()
        }
        assertTrue(blockerAccepted)
        assertTrue(blockerStarted.await(3, TimeUnit.SECONDS))

        // Fill queue with 128 P3 tasks while lane is blocked
        val p3Executed = AtomicInteger(0)
        repeat(128) { idx ->
            ResourceAwareTaskCoordinator.enqueueUnique(
                taskKey = "p3_fill_$idx",
                priority = ResourceAwareTaskCoordinator.TaskPriority.P3_DEFERRABLE,
                isCpuHeavy = true
            ) {
                p3Executed.incrementAndGet()
            }
        }
        // Duplicate taskKey must deduplicate (return false)
        val dupAccepted = ResourceAwareTaskCoordinator.enqueueUnique(
            taskKey = "p3_fill_0",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P3_DEFERRABLE,
            isCpuHeavy = true
        ) { p3Executed.incrementAndGet() }
        // Either already executed or deduplicated; verify deduplication explicitly with a fresh deferred key under SEVERE_PLUS
        assertFalse("Duplicate pending/deferred taskKey should be deduplicated or not stacked", dupAccepted)

        // Submit P0 and P1 while saturated -> must evict P3 and never drop P0/P1
        val p0Latch = CountDownLatch(1)
        val p1Latch = CountDownLatch(1)
        assertTrue(
            ResourceAwareTaskCoordinator.enqueueUnique(
                taskKey = "p0_critical_probe",
                priority = ResourceAwareTaskCoordinator.TaskPriority.P0_CRITICAL,
                isCpuHeavy = true
            ) { p0Latch.countDown() }
        )
        assertTrue(
            ResourceAwareTaskCoordinator.enqueueUnique(
                taskKey = "p1_interactive_probe",
                priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE,
                isCpuHeavy = true
            ) { p1Latch.countDown() }
        )
        val snapBeforeRelease = ResourceAwareTaskCoordinator.getDiagnosticsSnapshot()
        assertTrue("P3 eviction should have occurred under capacity", (snapBeforeRelease["totalEvicted"] as Long) >= 2L)

        // Release blocker and ensure P0/P1 complete
        holdPermitLatch.countDown()
        assertTrue(releasePermitLatch.await(3, TimeUnit.SECONDS))
        assertTrue("P0 task must never be dropped", p0Latch.await(5, TimeUnit.SECONDS))
        assertTrue("P1 task must never be dropped", p1Latch.await(5, TimeUnit.SECONDS))

        // (c) onTrimMemory pressure levels & trim callbacks
        val observedPressures = mutableListOf<ResourceAwareTaskCoordinator.MemoryPressureLevel>()
        ResourceAwareTaskCoordinator.registerMemoryTrimListener("test_listener") { lvl ->
            observedPressures.add(lvl)
        }
        ResourceAwareTaskCoordinator.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        assertEquals(ResourceAwareTaskCoordinator.MemoryPressureLevel.MODERATE, ResourceAwareTaskCoordinator.currentMemoryPressure())
        ResourceAwareTaskCoordinator.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(ResourceAwareTaskCoordinator.MemoryPressureLevel.LOW, ResourceAwareTaskCoordinator.currentMemoryPressure())
        ResourceAwareTaskCoordinator.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        assertEquals(ResourceAwareTaskCoordinator.MemoryPressureLevel.CRITICAL, ResourceAwareTaskCoordinator.currentMemoryPressure())
        assertEquals(
            listOf(
                ResourceAwareTaskCoordinator.MemoryPressureLevel.MODERATE,
                ResourceAwareTaskCoordinator.MemoryPressureLevel.LOW,
                ResourceAwareTaskCoordinator.MemoryPressureLevel.CRITICAL
            ),
            observedPressures
        )

        // (d) persistTag persistence across reset & re-init
        // Under CRITICAL memory, P2 network task is deferred AND persisted via persistTag
        ResourceAwareTaskCoordinator.enqueueUnique(
            taskKey = "persisted_upload_task",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED,
            isCpuHeavy = true,
            persistTag = "custom_persist_tag"
        ) { /* deferred */ }
        val prefsSnapshot = context.getSharedPreferences("strictrecords_coordinator_deferred_v1", Context.MODE_PRIVATE).all
        assertTrue("Deferred P2 task with persistTag must persist to SharedPreferences", prefsSnapshot.containsKey("persisted_upload_task"))

        ResourceAwareTaskCoordinator.resetForTesting()
        val restoredKeys = mutableListOf<String>()
        val restoreLatch = CountDownLatch(1)
        ResourceAwareTaskCoordinator.registerDeferredPersistHandler("custom_persist_tag") { _, key ->
            restoredKeys.add(key)
            restoreLatch.countDown()
        }
        ResourceAwareTaskCoordinator.initialize(context)
        // initialize schedules restoration after 1500ms via timerExecutor
        assertTrue("Persisted deferred spec should restore after re-init", restoreLatch.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("persisted_upload_task"), restoredKeys)
    }

    // -------------------------------------------------------------------------
    // 3. ScreenStateCacheManager & LivingEnvironmentAnimator Motion Policy
    // -------------------------------------------------------------------------

    @Test
    fun screenStateCacheManager_evictsPayloadsWhilePreservingUiState_andMotionPolicyRespondsToConstraints() {
        val cache = ScreenStateCacheManager(maxCachedPayloads = 10, defaultSoftTtlMs = 30_000L)
        cache.saveScreenState(destination = "POINTS", scrollY = 480, primaryFilter = "TODAY")
        repeat(4) { idx -> cache.putCachedPayload("k_$idx", "payload_$idx") }

        cache.evictPayloads(0.5f)
        val remaining = (0 until 4).count { cache.hasCachedPayload("k_$it") }
        assertEquals(2, remaining)
        assertEquals(480, cache.getScreenState("POINTS")?.scrollY)
        assertEquals("TODAY", cache.getScreenState("POINTS")?.primaryFilter)

        cache.evictPayloads(0f)
        assertEquals(0, (0 until 4).count { cache.hasCachedPayload("k_$it") })
        assertNotNull("UI scroll/filter state must survive payload eviction", cache.getScreenState("POINTS"))

        // LivingEnvironmentAnimator motion policy checks
        ResourceAwareTaskCoordinator.initialize(context)
        BatteryExecutionManager.setUiForeground(true)
        BatteryExecutionManager.setScreenLocked(false)
        LivingEnvironmentAnimator.setTestAnimatorScaleOverride(1.0f)

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(pm).setIsPowerSaveMode(false)
        ResourceAwareTaskCoordinator.setThermalPressure(ResourceAwareTaskCoordinator.ThermalPressureLevel.NORMAL)
        ResourceAwareTaskCoordinator.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) // sets foreground false briefly
        BatteryExecutionManager.setUiForeground(true)
        ResourceAwareTaskCoordinator.onAppForegroundChanged(true)
        LivingEnvironmentAnimator.invalidatePolicyCache()

        val activePolicy = LivingEnvironmentAnimator.evaluateMotionPolicy(context)
        assertTrue("Active user with normal thermal & battery saver off should allow ambient", activePolicy.isAmbientEnabled)

        // (a) Battery Saver disables ambient
        shadowOf(pm).setIsPowerSaveMode(true)
        LivingEnvironmentAnimator.invalidatePolicyCache()
        val saverPolicy = LivingEnvironmentAnimator.evaluateMotionPolicy(context)
        assertFalse(saverPolicy.isAmbientEnabled)
        assertEquals(0f, saverPolicy.motionScale)
        assertEquals(0, saverPolicy.maxParticleCount)
        shadowOf(pm).setIsPowerSaveMode(false)

        // (b) SEVERE_PLUS thermal disables ambient
        ResourceAwareTaskCoordinator.updateThermalStatus(PowerManager.THERMAL_STATUS_SEVERE)
        LivingEnvironmentAnimator.invalidatePolicyCache()
        val thermalPolicy = LivingEnvironmentAnimator.evaluateMotionPolicy(context)
        assertFalse(thermalPolicy.isAmbientEnabled)
        assertTrue(thermalPolicy.powerSuspended)
        ResourceAwareTaskCoordinator.updateThermalStatus(PowerManager.THERMAL_STATUS_NONE)

        // (c) LOCKED_IDLE disables ambient
        BatteryExecutionManager.setUiForeground(false)
        BatteryExecutionManager.setScreenLocked(true)
        LivingEnvironmentAnimator.invalidatePolicyCache()
        val lockedPolicy = LivingEnvironmentAnimator.evaluateMotionPolicy(context)
        assertFalse(lockedPolicy.isAmbientEnabled)
        assertTrue(lockedPolicy.powerSuspended)
    }

    // -------------------------------------------------------------------------
    // 4. SupabaseOutboxStore Coalescing/Quarantine & Firestore Schema Sanitization
    // -------------------------------------------------------------------------

    @Test
    fun outboxCoalescesMetaQuarantinesPermissionDeniedAndSanitizesFirestorePayloads() {
        val db = StrictRecordsLocalDb.getInstance(context)
        SupabaseOutboxStore.ensureTables(db.writableDatabase)

        // Repeated meta/profile enqueues coalesce automatically to 1 PENDING row
        SupabaseOutboxStore.enqueueChange(
            db, "meta", "profile", "UPSERT",
            JSONObject().put("confirmed_score", 10).put("score_date", "2026-12-20")
        )
        SupabaseOutboxStore.enqueueChange(
            db, "meta", "profile", "UPSERT",
            JSONObject().put("confirmed_score", 25).put("coin_balance", 99)
        )
        assertEquals(1, SupabaseOutboxStore.getPendingCount(db))

        // Legacy duplicate PENDING meta rows are deduplicated keeping latest
        val wdb = db.writableDatabase
        wdb.insert(SupabaseOutboxStore.TABLE_OUTBOX, null, ContentValues().apply {
            put("operation_id", "legacy_meta_1")
            put("entity_table", "meta")
            put("entity_key", "profile")
            put("action", "UPSERT")
            put("payload_json", """{"confirmed_score":1}""")
            put("status", SupabaseOutboxStore.STATUS_PENDING)
            put("created_at_ms", 100L)
            put("updated_at_ms", 100L)
        })
        wdb.insert(SupabaseOutboxStore.TABLE_OUTBOX, null, ContentValues().apply {
            put("operation_id", "legacy_meta_2")
            put("entity_table", "meta")
            put("entity_key", "profile")
            put("action", "UPSERT")
            put("payload_json", """{"confirmed_score":2}""")
            put("status", SupabaseOutboxStore.STATUS_PENDING)
            put("created_at_ms", 200L)
            put("updated_at_ms", 200L)
        })
        val removed = SupabaseOutboxStore.deduplicatePendingCoalescedRows(db)
        assertTrue("deduplicatePendingCoalescedRows should prune legacy duplicate meta rows", removed >= 2)
        assertEquals(1, SupabaseOutboxStore.getPendingCount(db))

        // Quarantine PERMISSION_DENIED permanently
        val batch = SupabaseOutboxStore.getPendingBatch(db, 10)
        assertEquals(1, batch.size)
        SupabaseOutboxStore.scheduleRetryWithBackoff(
            db = db,
            operationIds = listOf(batch[0].operationId),
            error = "PERMISSION_DENIED: Missing or insufficient permissions.",
            quarantineIfPermanent = true
        )
        assertEquals(0, SupabaseOutboxStore.getPendingCount(db))
        assertEquals(1, SupabaseOutboxStore.getQuarantinedCount(db))
        assertTrue(SupabaseOutboxStore.getPendingBatch(db, 10).isEmpty())

        // Pre-write schema sanitization for meta & points_transactions
        val sanitizedMeta = FirebaseFirestoreSyncEngine.sanitizeOutboxDocMap(
            entityTable = "meta",
            rawMap = mutableMapOf(
                "user_id" to "u1",
                "workspace_id" to "ws1",
                "confirmed_score" to 15,
                "display_name" to "Student",
                "score_date" to "2026-12-20",
                "coin_balance" to 500,
                "student_email" to "hidden@example.com",
                "ledger_generation" to 3
            )
        )
        assertTrue(sanitizedMeta.containsKey("confirmed_score"))
        assertTrue(sanitizedMeta.containsKey("display_name"))
        assertFalse("Disallowed meta field score_date must be stripped", sanitizedMeta.containsKey("score_date"))
        assertFalse("Disallowed meta field coin_balance must be stripped", sanitizedMeta.containsKey("coin_balance"))
        assertFalse("Disallowed meta field student_email must be stripped", sanitizedMeta.containsKey("student_email"))

        val sanitizedTx = FirebaseFirestoreSyncEngine.sanitizeOutboxDocMap(
            entityTable = "points_transactions",
            rawMap = mutableMapOf(
                "event_id" to "ev_tx_1",
                "tx_date" to "2026-12-20",
                "date" to "2026-12-20",
                "event_type" to "WAKE_UP_REWARD",
                "points" to 15,
                "audit_json" to """{"source":"wakeup","tier":"9AM"}"""
            )
        )
        assertFalse("audit_json must be stripped from Firestore points_transactions doc", sanitizedTx.containsKey("audit_json"))
        assertTrue("audit map must be preserved from audit_json", sanitizedTx["audit"] is Map<*, *>)

        // Verify local SQLite score_events preserves audit_json column intact while outbox tx omits audit_json
        val auditObj = JSONObject()
            .put("event_id", "ev_score_local_1")
            .put("source", "wakeup")
            .put("tier", "9AM")
            .put("ledger_state", "PROVISIONAL")
        db.addScoreEvent(
            date = "2026-12-20",
            isDevMode = false,
            eventType = "WAKE_UP_REWARD",
            description = "Wake-Up Reward",
            points = 15,
            audit = auditObj
        )
        val localAuditJson = db.readableDatabase.rawQuery(
            "SELECT audit_json FROM score_events WHERE event_id = ?",
            arrayOf("ev_score_local_1")
        ).use { c -> if (c.moveToFirst()) c.getString(0) else "" }
        assertTrue("Local SQLite score_events.audit_json must remain populated", localAuditJson.contains("wakeup"))
        val outboxTxPayload = db.readableDatabase.rawQuery(
            "SELECT payload_json FROM cloud_sync_outbox WHERE entity_table = 'points_transactions' AND entity_key = ?",
            arrayOf("ev_score_local_1")
        ).use { c -> if (c.moveToFirst()) c.getString(0) else "" }
        assertTrue("Outbox points_transactions payload must exist", outboxTxPayload.isNotBlank())
        assertFalse("Outbox points_transactions payload must not include audit_json", JSONObject(outboxTxPayload).has("audit_json"))
    }

    // -------------------------------------------------------------------------
    // 5. Spark Circuit Breaker, allowDerivativePreview Upgrade, Prune Safety & Summary Counts
    // -------------------------------------------------------------------------

    @Test
    fun storageCircuitBreaker_derivativeUpgrade_pruneProtection_andSummaryCounts() {
        // Configure synthetic project/bucket so circuit key is non-empty
        FirebaseConfig.prefs(context).edit()
            .putString("firebase_project_id", "test-spark-proj")
            .putString("firebase_storage_bucket", "test-spark-proj.firebasestorage.app")
            .commit()

        val t0 = 1_700_000_000_000L
        assertFalse(FirebaseStorageClient.isStorageBucketCircuitOpen(context, nowMs = t0))
        FirebaseStorageClient.markStorageBucketUnavailable(context, "HTTP 404 Object does not exist", nowMs = t0)
        assertTrue("Circuit must stay open within 6h TTL", FirebaseStorageClient.isStorageBucketCircuitOpen(context, nowMs = t0 + (5L * 3600_000L + 59L * 60_000L)))
        assertFalse("Circuit must close after 6h TTL", FirebaseStorageClient.isStorageBucketCircuitOpen(context, nowMs = t0 + 6L * 3600_000L))

        // allowDerivativePreview upgrade on unacknowledged OVERSIZED_DOCUMENT row
        val db = StrictRecordsLocalDb.getInstance(context)
        EvidenceProcessingManager.ensureTable(db)
        val oversizedBytes = ByteArray(1024) { 0x42 }
        val initial = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = "sub_upgrade_1",
            activityId = "act_wake_1",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-20",
            category = "WAKE_UP",
            description = "Left pose",
            fileBytes = oversizedBytes,
            fileName = "left.jpg",
            allowDerivativePreview = false,
            scheduleNow = false
        )
        assertFalse(initial.allowDerivativePreview)

        // Simulate prior OVERSIZED_DOCUMENT failure
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING)
                put("failure_kind", UploadFailureKind.OVERSIZED_DOCUMENT.name)
                put("retry_required", 1)
                put("last_upload_error", "OVERSIZED_DOCUMENT")
            },
            "submission_id = ?",
            arrayOf("sub_upgrade_1")
        )

        val upgraded = PersistentUploadQueueManager.enqueueSubmission(
            context = context,
            db = db,
            submissionId = "sub_upgrade_1",
            activityId = "act_wake_1",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = "2026-12-20",
            category = "WAKE_UP",
            description = "Left pose",
            fileBytes = oversizedBytes,
            fileName = "left.jpg",
            allowDerivativePreview = true,
            scheduleNow = false
        )
        assertTrue("Existing unacknowledged row must upgrade allowDerivativePreview=true", upgraded.allowDerivativePreview)
        assertEquals(PersistentUploadQueueManager.States.QUEUED, upgraded.state)
        assertEquals(UploadFailureKind.NONE.name, upgraded.failureKind)

        // Premature deletion protection in pruneExpiredPendingProofs
        val oldMs = System.currentTimeMillis() - (48L * 3600_000L)
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply { put("last_progress_at_ms", oldMs) },
            "submission_id = ?",
            arrayOf("sub_upgrade_1")
        )
        // Insert an acknowledged terminal HOURLY proof > 48h old (eligible for prune) and an unacknowledged terminal/non-terminal (NOT eligible)
        val termAcked = PersistentUploadQueueManager.enqueueSubmission(
            context = context, db = db, submissionId = "sub_acked_old",
            activityId = "act_hr_1", taskType = "HOURLY", date = "2026-12-18",
            category = "STUDY", description = "Old acked", fileBytes = oversizedBytes,
            fileName = "hr.jpg", scheduleNow = false
        )
        assertNotNull(termAcked)
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", PersistentUploadQueueManager.States.COMPLETED)
                put("server_acknowledgement", "firestore_ack:u1:sub_acked_old:1")
                put("acknowledged_at_ms", oldMs)
                put("last_progress_at_ms", oldMs)
            },
            "submission_id = ?",
            arrayOf("sub_acked_old")
        )

        val prunedCount = EvidencePipelineRepository.pruneExpiredPendingProofs(context, maxAgeMs = 12L * 3600_000L)
        assertEquals(1, prunedCount)
        assertNotNull("Unacknowledged pending record MUST NOT be pruned", PersistentUploadQueueManager.getSubmissionRecord(context, "sub_upgrade_1"))
        assertNull("Old terminal+acknowledged hourly record should be pruned", PersistentUploadQueueManager.getSubmissionRecord(context, "sub_acked_old"))

        // Summary counts: ANALYZING_AI + acked counts as uploaded; QUEUED without ack does not
        val ackedAiSub = PersistentUploadQueueManager.enqueueSubmission(
            context = context, db = db, submissionId = "sub_ai_acked",
            activityId = "act_wake_2", taskType = "WAKE_UP_HEAD_POSE_CHALLENGE", date = "2026-12-20",
            category = "WAKE_UP", description = "Right pose", fileBytes = oversizedBytes,
            fileName = "right.jpg", scheduleNow = false
        )
        assertNotNull(ackedAiSub)
        db.writableDatabase.update(
            PersistentUploadQueueManager.TABLE_NAME,
            ContentValues().apply {
                put("state", "ANALYZING_AI")
                put("server_acknowledgement", "firestore_ack:u1:sub_ai_acked:2")
                put("acknowledged_at_ms", System.currentTimeMillis())
            },
            "submission_id = ?",
            arrayOf("sub_ai_acked")
        )
        val counts = EvidenceProcessingManager.getSummaryCounts(context)
        assertEquals(2, counts.totalSubmitted)
        assertEquals("Acknowledged ANALYZING_AI record must count as uploaded", 1, counts.uploaded)
        assertEquals(2, counts.pendingValidation)

        // Cleanup durable test files created on disk
        File(context.filesDir, "durable_proofs").deleteRecursively()
    }

    // -------------------------------------------------------------------------
    // 6. WakeUpVerificationState Sync + Wake-Up Tiered Scoring & Positive-Only Points
    // -------------------------------------------------------------------------

    @Test
    fun wakeUpStateSyncAndTieredRewardAndPositiveOnlyPolicy() {
        val state = WakeUpVerificationState(isDemoMode = false, scanRequiredMs = 1_000L)
        state.onChallengeCaptured(WakeUpEyeScanAnalyzer.Direction.LEFT)
        state.onChallengeCaptured(WakeUpEyeScanAnalyzer.Direction.RIGHT)
        state.onChallengeCaptured(WakeUpEyeScanAnalyzer.Direction.UP)
        assertEquals(3, state.capturedCount)

        state.onLocalCaptureCompletedQueuedForUpload("Saved locally while offline")
        assertTrue(state.queuedForBackgroundUpload)
        assertFalse(state.acknowledgedByServer)
        assertEquals(WakeUpVerificationState.SubmissionPipelineState.AWAITING_ACK, state.pipelineState)
        assertEquals(WakeUpVerificationState.FlowPhase.COMPLETED, state.phase)
        assertEquals(0, state.creditedPoints)

        val trackedIds = setOf("sub_1", "sub_2", "sub_3")
        val ackedRecords = trackedIds.map { id ->
            EvidencePipelineRecord(
                submissionId = id,
                evidenceId = "ev_$id",
                batchId = "batch_1",
                activityId = "act_wake",
                taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
                category = "WAKE_UP",
                direction = "LEFT",
                date = "2026-12-20",
                fileName = "$id.jpg",
                localFilePath = "/tmp/$id.jpg",
                mimeType = "image/jpeg",
                originalByteSize = 100_000L,
                storedByteSize = 100_000L,
                originalSha256 = "abc",
                derivativeSha256 = "",
                transformationType = FirestoreInlineEvidenceCodec.TRANSFORMATION_NONE,
                fullOriginalUploaded = false,
                storageMode = "FIRESTORE_INLINE",
                payloadFormat = "INLINE_PREVIEW_JPEG_BASE64",
                queueState = PersistentUploadQueueManager.States.AI_VALIDATION_PENDING,
                currentStage = PipelineStage.QUEUEING_AI_ANALYSIS,
                stages = emptyList(),
                transport = TransportProgressState(
                    provider = UploadProvider.FIRESTORE_INLINE,
                    transferState = ImageTransferState.UPLOADED,
                    firestoreOpState = FirestoreWriteOpState.COMMIT_ACKNOWLEDGED
                ),
                retryCount = 0,
                nextRetryAtMs = 0L,
                retryRequired = false,
                failureKind = UploadFailureKind.NONE,
                lastError = "",
                serverAcknowledgement = "firestore_ack:u1:$id:123",
                acknowledgedAtIso = "2026-12-20T09:30:00Z",
                acknowledgedAtMs = 1_797_739_000_000L,
                lastRequestAtMs = 1_797_739_000_000L,
                updatedAtMs = 1_797_739_000_000L,
                firestoreDocRef = "workspaces/u1/evidence/ev_$id",
                aiJob = null,
                pointsAwarded = 0,
                pointsTransactionStatus = "PENDING"
            )
        }

        state.syncUploadCountsFromPipeline(ackedRecords, trackedIds)
        assertEquals(3, state.uploadedCount)
        assertTrue(state.acknowledgedByServer)
        assertFalse(state.queuedForBackgroundUpload)
        assertEquals(WakeUpVerificationState.SubmissionPipelineState.ANALYZING_AI, state.pipelineState)

        // Wake-Up Tiered Scoring (15 / 10 / 5 / 0 until 11:00 AM)
        assertEquals(15, WakeUpRewardPolicy.evaluateForLocalTime("2026-12-20", 9, 0).pointsAwarded)
        assertEquals(10, WakeUpRewardPolicy.evaluateForLocalTime("2026-12-20", 9, 1).pointsAwarded)
        assertEquals(10, WakeUpRewardPolicy.evaluateForLocalTime("2026-12-20", 10, 0).pointsAwarded)
        assertEquals(5, WakeUpRewardPolicy.evaluateForLocalTime("2026-12-20", 10, 1).pointsAwarded)
        assertEquals(5, WakeUpRewardPolicy.evaluateForLocalTime("2026-12-20", 11, 0).pointsAwarded)
        assertEquals(0, WakeUpRewardPolicy.evaluateForLocalTime("2026-12-20", 11, 1).pointsAwarded)

        // Positive-Only Points Invariant
        assertEquals(0, PositivePointsLedgerPolicy.enforceNonNegativeDelta(-25))
        assertEquals(0, PositivePointsLedgerPolicy.enforceNonNegativeDelta(0))
        assertEquals(15, PositivePointsLedgerPolicy.enforceNonNegativeDelta(15))
    }
}
