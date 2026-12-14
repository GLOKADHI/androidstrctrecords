package com.strictrecords.app

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SwarmHealthEvidenceWorkflowTest {

    private lateinit var context: Context
    private lateinit var db: StrictRecordsLocalDb
    private lateinit var serverSocket: ServerSocket
    private val serverRunning = AtomicBoolean(false)
    private val serverPool = Executors.newCachedThreadPool()
    private var serverPort: Int = 0
    private val capturedRequests = CopyOnWriteArrayList<Pair<String, JSONObject>>()

    @Before
    fun setUp() {
        StrictRecordsLocalDb.resetForTesting()
        HealthMaintenanceClient.resetEndpointCacheForTesting()
        HealthCaptureAutomationEngine.resetForTesting()
        HealthEvidenceNavigationStateMachine.reset()
        HealthEvidenceNavigationStateMachine.setTestHooks(null, null, null)

        context = ApplicationProvider.getApplicationContext()
        HealthCaptureUploadManager.getEvidenceStorageDirectory(context).deleteRecursively()
        db = StrictRecordsLocalDb.getInstance(context)

        capturedRequests.clear()
        serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        serverPort = serverSocket.localPort
        serverRunning.set(true)

        Thread({
            while (serverRunning.get()) {
                val sock = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                serverPool.execute { handleSocket(sock) }
            }
        }, "Swarm5TestHttp").start()

        val ep = "http://127.0.0.1:$serverPort"
        db.saveDeviceRegistration(
            deviceId = "swarm5_dev",
            accountId = "user_lok",
            deviceName = "TestPhone",
            serverEndpoint = ep,
            pairedPcName = "TestPC",
            deviceToken = "swarm5_tok"
        )
        TaufaPcBridge.lastWorkingEndpoint = ep
    }

    private fun handleSocket(sock: Socket) {
        try {
            sock.use { s ->
                val inp = BufferedInputStream(s.getInputStream())
                val headerBytes = ArrayList<Byte>()
                var prev4 = 0
                while (true) {
                    val b = inp.read()
                    if (b == -1) return
                    headerBytes.add(b.toByte())
                    prev4 = ((prev4 shl 8) or (b and 0xFF))
                    if (prev4 == 0x0D0A0D0A) break
                }
                val headerText = String(headerBytes.toByteArray(), Charsets.UTF_8)
                val lines = headerText.split("\r\n")
                val fullTarget = lines.firstOrNull().orEmpty().split(" ").getOrNull(1).orEmpty()
                val path = fullTarget.substringBefore('?')
                var contentLen = 0
                for (ln in lines.drop(1)) {
                    if (ln.lowercase().startsWith("content-length:")) {
                        contentLen = ln.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }
                val bodyBuf = ByteArray(contentLen)
                var readTotal = 0
                while (readTotal < contentLen) {
                    val r = inp.read(bodyBuf, readTotal, contentLen - readTotal)
                    if (r <= 0) break
                    readTotal += r
                }
                val bodyStr = String(bodyBuf, 0, readTotal, Charsets.UTF_8)
                val bodyJson = if (bodyStr.isNotBlank()) runCatching { JSONObject(bodyStr) }.getOrElse { JSONObject() } else JSONObject()
                capturedRequests.add(path to bodyJson)

                val respJson = when {
                    path.endsWith("/mifitness/capture") || path.endsWith("/sweatcoin/capture") -> {
                        val cat = bodyJson.optString("screen_category", "DAILY_OVERVIEW")
                        JSONObject()
                            .put("success", true)
                            .put("acknowledged", true)
                            .put("receipt_id", "rcpt_${cat.lowercase()}_01")
                            .put("capture_id", "rcpt_${cat.lowercase()}_01")
                            .put("lifecycle_state", "UPLOADED")
                    }
                    path.endsWith("/mifitness/submit") || path.endsWith("/sweatcoin/submit") -> {
                        JSONObject()
                            .put("success", true)
                            .put("status", "SUBMITTED")
                            .put("gemma_status", "COMPLETED")
                            .put("analyzed", true)
                            .put("synchronized", true)
                            .put("lifecycle_state", "SYNCHRONIZED")
                    }
                    else -> JSONObject().put("success", true)
                }

                val respBytes = respJson.toString().toByteArray(Charsets.UTF_8)
                val headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${respBytes.size}\r\nConnection: close\r\n\r\n"
                s.getOutputStream().apply {
                    write(headers.toByteArray(Charsets.UTF_8))
                    write(respBytes)
                    flush()
                }
            }
        } catch (_: Exception) {}
    }

    @After
    fun tearDown() {
        serverRunning.set(false)
        runCatching { serverSocket.close() }
        HealthCaptureAutomationEngine.resetForTesting()
        HealthEvidenceNavigationStateMachine.reset()
        HealthEvidenceNavigationStateMachine.setTestHooks(null, null, null)
        HealthCaptureUploadManager.getEvidenceStorageDirectory(context).deleteRecursively()
        HealthMaintenanceClient.resetEndpointCacheForTesting()
        StrictRecordsLocalDb.resetForTesting()
    }

    @Test
    fun accessibilityGate_parsesEnabledAccessibilityServicesCorrectly() {
        assertFalse(
            HealthNavigationPolicy.isServiceEnabledInSettingsValue(
                accessibilityEnabledFlag = 0,
                enabledServicesRaw = "com.strictrecords.app/.StrictAccessibilityService"
            )
        )
        assertFalse(
            HealthNavigationPolicy.isServiceEnabledInSettingsValue(
                accessibilityEnabledFlag = 1,
                enabledServicesRaw = "com.other.app/.OtherService"
            )
        )
        assertTrue(
            HealthNavigationPolicy.isServiceEnabledInSettingsValue(
                accessibilityEnabledFlag = 1,
                enabledServicesRaw = "com.other/.Service:com.strictrecords.app/.StrictAccessibilityService"
            )
        )
        assertTrue(
            HealthNavigationPolicy.isServiceEnabledInSettingsValue(
                accessibilityEnabledFlag = 1,
                enabledServicesRaw = "com.strictrecords.app/com.strictrecords.app.StrictAccessibilityService"
            )
        )
    }

    @Test
    fun accessibilityGate_blocksAutomationWhenDisabledAndNeverClaimsSuccess() {
        var launchedAnyApp = false
        var capturedAnyFrame = false
        var failedReason = ""

        val disabledUi = object : HealthCaptureAutomationEngine.AutomationUiDriver {
            override fun isAccessibilityConnected(): Boolean = false
            override fun isAccessibilityEnabledInSettings(context: Context): Boolean = false
            override fun getForegroundPackage(context: Context): String = "com.strictrecords.app"
            override fun launchApp(context: Context, app: HealthAppRegistry.SupportedHealthApp) {
                launchedAnyApp = true
            }
            override fun getVisibleTexts(): List<String> = emptyList()
            override fun clickByKeywords(keywords: List<String>, targetApp: HealthAppRegistry.SupportedHealthApp): Boolean = false
            override fun scrollForward(): Boolean = false
            override fun pressBack(): Boolean = false
        }

        val cap = object : HealthCaptureAutomationEngine.AutomationCaptureDriver {
            override fun isCaptureReady(): Boolean = true
            override fun hideOverlay(onHidden: () -> Unit) = onHidden()
            override fun captureFrame(sourceTrigger: String, onSaved: (File?, String?, String?) -> Unit) {
                capturedAnyFrame = true
                onSaved(null, null, "Should never capture when gate fails")
            }
        }

        HealthCaptureAutomationEngine.setTestHooks(ui = disabledUi, capture = cap)
        HealthCaptureAutomationEngine.addListener(object : HealthCaptureAutomationEngine.AutomationListener {
            override fun onStateChanged(state: HealthCaptureAutomationEngine.EngineState, currentApp: HealthAppRegistry.SupportedHealthApp?, stepDescription: String) {}
            override fun onPageCaptured(app: HealthAppRegistry.SupportedHealthApp, category: String, totalCaptured: Int, file: File?) {}
            override fun onStepFailed(app: HealthAppRegistry.SupportedHealthApp, category: String, reason: String) {
                failedReason = reason
            }
            override fun onCollectionFinished(app: HealthAppRegistry.SupportedHealthApp, totalCaptured: Int) {}
            override fun onSyncProgressUpdated() {}
        })

        HealthCaptureAutomationEngine.start(context, HealthAppRegistry.SupportedHealthApp.MI_FITNESS)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(HealthCaptureAutomationEngine.EngineState.STOPPED, HealthCaptureAutomationEngine.currentState)
        assertFalse("Must NOT launch Mi Fitness when Accessibility is disabled", launchedAnyApp)
        assertFalse("Must NOT capture frames when Accessibility is disabled", capturedAnyFrame)
        assertFalse(HealthCaptureAutomationEngine.lastGateResult?.canStartAutomation ?: true)
        assertTrue(failedReason.contains("ENABLED_ACCESSIBILITY_SERVICES", ignoreCase = true))

        // State machine must also refuse to start when accessibility is disabled
        var smErr: String? = null
        HealthEvidenceNavigationStateMachine.setTestHooks(
            ui = object : HealthEvidenceNavigationStateMachine.NavUiDriver {
                override fun isAccessibilityConnected(): Boolean = false
                override fun isAccessibilityEnabledInSettings(context: Context): Boolean = false
                override fun getForegroundPackage(context: Context): String = "com.xiaomi.wearable"
                override fun launchApp(context: Context, app: HealthNavigationPolicy.RegisteredHealthApp) {
                    launchedAnyApp = true
                }
                override fun getVisibleTexts(): List<String> = emptyList()
                override fun clickNodeByText(query: String, actionType: HealthNavigationPolicy.ReadOnlyActionType, exact: Boolean): Boolean = false
                override fun scrollForward(): Boolean = false
                override fun performBack(): Boolean = false
            }
        )
        HealthEvidenceNavigationStateMachine.onErrorListener = { smErr = it }
        HealthEvidenceNavigationStateMachine.startWorkflow(context, db, HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS)
        assertFalse(HealthEvidenceNavigationStateMachine.isRunning)
        assertNotNull(smErr)
    }

    @Test
    fun screenWaitPolicy_waitsAtLeast15000MsBeforeTimingOutOnUnloadedScreen() {
        assertEquals(15_000L, HealthCaptureAutomationEngine.MIN_SCREEN_LOAD_WAIT_MS)
        assertEquals(15_000L, HealthEvidenceNavigationStateMachine.MIN_SCREEN_LOAD_WAIT_MS)
        assertTrue(HealthCaptureAutomationEngine.TimingConfig().detailMaxWaitMs >= 15_000L)
        assertTrue(HealthEvidenceNavigationStateMachine.NavTiming().screenLoadTimeoutMs >= 15_000L)

        val virtualNowMs = AtomicLong(1_000_000L)
        var stepFailedCategory = ""
        var stepFailedReason = ""
        var capturedAny = false

        val stuckUi = object : HealthCaptureAutomationEngine.AutomationUiDriver {
            override fun isAccessibilityConnected(): Boolean = true
            override fun isAccessibilityEnabledInSettings(context: Context): Boolean = true
            override fun getForegroundPackage(context: Context): String = "com.xiaomi.wearable"
            override fun launchApp(context: Context, app: HealthAppRegistry.SupportedHealthApp) {}
            override fun getVisibleTexts(): List<String> = listOf("Loading...")
            override fun clickByKeywords(keywords: List<String>, targetApp: HealthAppRegistry.SupportedHealthApp): Boolean = false
            override fun scrollForward(): Boolean = false
            override fun pressBack(): Boolean = false
        }

        val cap = object : HealthCaptureAutomationEngine.AutomationCaptureDriver {
            override fun isCaptureReady(): Boolean = true
            override fun hideOverlay(onHidden: () -> Unit) = onHidden()
            override fun captureFrame(sourceTrigger: String, onSaved: (File?, String?, String?) -> Unit) {
                capturedAny = true
                onSaved(null, null, "Must not capture loading screen")
            }
        }

        HealthCaptureAutomationEngine.setTestHooks(
            ui = stuckUi,
            capture = cap,
            timingConfig = HealthCaptureAutomationEngine.TimingConfig(
                initialLaunchDelayMs = 5L,
                readinessPollIntervalMs = 5L,
                foregroundPollMaxAttempts = 2,
                overviewMinSettleMs = 5L,
                detailMinSettleMs = 5L,
                detailMaxWaitMs = HealthCaptureAutomationEngine.MIN_SCREEN_LOAD_WAIT_MS,
                scrollSettleMs = 5L,
                backSettleMs = 5L,
                stepIntervalMs = 5L,
                retryDelayMs = 5L,
                hideSettleMs = 5L,
                foregroundWaitTimeoutMs = HealthCaptureAutomationEngine.MIN_SCREEN_LOAD_WAIT_MS,
                clockMs = { virtualNowMs.get() }
            )
        )
        HealthCaptureAutomationEngine.addListener(object : HealthCaptureAutomationEngine.AutomationListener {
            override fun onStateChanged(state: HealthCaptureAutomationEngine.EngineState, currentApp: HealthAppRegistry.SupportedHealthApp?, stepDescription: String) {}
            override fun onPageCaptured(app: HealthAppRegistry.SupportedHealthApp, category: String, totalCaptured: Int, file: File?) {}
            override fun onStepFailed(app: HealthAppRegistry.SupportedHealthApp, category: String, reason: String) {
                stepFailedCategory = category
                stepFailedReason = reason
            }
            override fun onCollectionFinished(app: HealthAppRegistry.SupportedHealthApp, totalCaptured: Int) {}
            override fun onSyncProgressUpdated() {}
        })

        HealthCaptureAutomationEngine.start(context, HealthAppRegistry.SupportedHealthApp.MI_FITNESS)
        // Advance virtual clock to 14,500ms (< 15,000ms) -> must STILL be waiting, NOT failed!
        for (i in 1..29) {
            virtualNowMs.addAndGet(500L)
            shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MILLISECONDS)
        }
        assertEquals("", stepFailedCategory)
        assertFalse("Must NOT capture unloaded screen before 15s", capturedAny)

        // Advance past 15,000ms across retries -> must fail/stop honestly without fabricating captures
        for (i in 1..100) {
            virtualNowMs.addAndGet(500L)
            shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MILLISECONDS)
        }
        assertFalse("Must NEVER fabricate screenshot when target page never loaded", capturedAny)
        assertTrue(stepFailedReason.contains("15000") || stepFailedReason.contains("loading", ignoreCase = true) || stepFailedReason.contains("did not load", ignoreCase = true))
        assertFalse(HealthCaptureAutomationEngine.currentState == HealthCaptureAutomationEngine.EngineState.COMPLETED)
    }

    @Test
    fun pageLoadVerificationGate_rejectsSelfAppLoadingAndErrorScreens() {
        val selfCheck = HealthAppRegistry.verifyPageLoaded(
            HealthAppRegistry.SupportedHealthApp.MI_FITNESS,
            "DAILY_OVERVIEW",
            listOf("Diet & Health", "DAILY HEALTH EVIDENCE", "Capture Checklist (0/8)")
        )
        assertFalse(selfCheck.isLoaded)
        assertTrue(selfCheck.isSelfScreen)

        val loadingCheck = HealthAppRegistry.verifyPageLoaded(
            HealthAppRegistry.SupportedHealthApp.SWEATCOIN,
            "DAILY_EARNINGS",
            listOf("Minting coins", "Please wait")
        )
        assertFalse(loadingCheck.isLoaded)
        assertTrue(loadingCheck.isLoading)

        val errCheck = HealthAppRegistry.verifyPageLoaded(
            HealthAppRegistry.SupportedHealthApp.MI_FITNESS,
            "HEART_RATE",
            listOf("components.exceptionView.runtimeError", "Back")
        )
        assertFalse(errCheck.isLoaded)
        assertTrue(errCheck.isErrorScreen)

        val sleepOverviewCard = HealthAppRegistry.verifyPageLoaded(
            HealthAppRegistry.SupportedHealthApp.MI_FITNESS,
            "SLEEP_SUMMARY",
            listOf("Health", "Sleep", "8 hrs 3 mins")
        )
        assertFalse("The overview card must not count as the detailed sleep report", sleepOverviewCard.isLoaded)

        val validMi = HealthAppRegistry.verifyPageLoaded(
            HealthAppRegistry.SupportedHealthApp.MI_FITNESS,
            "SLEEP_SUMMARY",
            listOf("Sleep score 81", "Fell asleep 00:53", "Wake-ups 2", "Deep sleep 30%")
        )
        assertTrue(validMi.isLoaded)

        val validSw = HealthAppRegistry.verifyPageLoaded(
            HealthAppRegistry.SupportedHealthApp.SWEATCOIN,
            "DAILY_OVERVIEW",
            listOf("My Stats", "7747", "Goal achieved")
        )
        assertTrue(validSw.isLoaded)
    }

    @Test
    fun fourStageLifecycleAndReceiptAck_transitionsSeparatelyFromCapturedToSynchronized() {
        val bmp = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val (file, sha, _) = HealthScreenCaptureService.persistHealthBitmap(
            context = context,
            cleanBitmap = bmp,
            fgPackage = "com.xiaomi.wearable",
            sourceTrigger = "AUTO_ENGINE_STEPS"
        )
        bmp.recycle()

        // Stage 1: CAPTURED locally with SHA-256 and exact path
        val afterCapture = HealthCaptureUploadManager.getAllCaptures(context)
        assertEquals(1, afterCapture.size)
        val cap1 = afterCapture.first()
        assertEquals(file.absolutePath, cap1.file.absolutePath)
        assertEquals(sha, cap1.sha256)
        assertEquals(HealthCaptureUploadManager.EvidenceLifecycleState.CAPTURED, cap1.lifecycleState)
        assertFalse(cap1.isUploaded)
        assertFalse(cap1.backendAckReceived)

        // Stage 2: UPLOADED with real byte progress & explicit backend receipt acknowledgement
        var sawByteProgress = false
        val outcome = HealthCaptureUploadManager.uploadSingleCaptureSync(
            context = context,
            db = db,
            item = cap1,
            targetApp = "MI_FITNESS",
            category = "STEPS",
            onByteProgress = { sent, total ->
                if (sent > 0 && total > 0) sawByteProgress = true
            }
        )
        assertTrue(outcome.success)
        assertTrue(outcome.acknowledged)
        assertTrue(sawByteProgress)
        assertEquals("rcpt_steps_01", outcome.receiptId)

        val afterUpload = HealthCaptureUploadManager.getAllCaptures(context).first()
        assertEquals(HealthCaptureUploadManager.EvidenceLifecycleState.UPLOADED, afterUpload.lifecycleState)
        assertTrue(afterUpload.backendAckReceived)
        assertEquals("rcpt_steps_01", afterUpload.backendReceiptId)

        // Stage 3: ANALYZED (distinct from SYNCHRONIZED)
        HealthCaptureUploadManager.markAppCapturesFromReportResponse(
            context = context,
            targetApp = "MI_FITNESS",
            reportResponse = JSONObject()
                .put("success", true)
                .put("status", "IN_PROGRESS")
                .put("gemma_status", "COMPLETED")
                .put("analyzed", true)
                .put("synchronized", false)
        )
        val afterAnalyze = HealthCaptureUploadManager.getAllCaptures(context).first()
        assertEquals(HealthCaptureUploadManager.EvidenceLifecycleState.ANALYZED, afterAnalyze.lifecycleState)

        // Stage 4: SYNCHRONIZED
        HealthCaptureUploadManager.markAppCapturesFromReportResponse(
            context = context,
            targetApp = "MI_FITNESS",
            reportResponse = JSONObject()
                .put("success", true)
                .put("status", "SUBMITTED")
                .put("gemma_status", "COMPLETED")
                .put("analyzed", true)
                .put("synchronized", true)
        )
        val afterSync = HealthCaptureUploadManager.getAllCaptures(context).first()
        assertEquals(HealthCaptureUploadManager.EvidenceLifecycleState.SYNCHRONIZED, afterSync.lifecycleState)
    }

    @Test
    fun healthEvidenceUi_disclosesStoragePathUploadButtonAndFourLifecycleBadges() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        val rootView = DietAndHealthUi.createView(activity, db)
        assertFalse(rootView is ScrollView)
        assertEquals(0, countScrollViews(rootView))

        val texts = collectAllText(rootView)
        val expectedDir = HealthCaptureUploadManager.getEvidenceStorageDirectory(activity).absolutePath
        assertTrue("UI must disclose exact local storage path", texts.any { it.contains(expectedDir) })
        assertTrue("UI must expose prominent Upload Evidence button", texts.any { it.contains("Upload Evidence") })
        assertTrue("UI must show CAPTURED lifecycle badge", texts.any { it.contains("CAPTURED") })
        assertTrue("UI must show UPLOADED lifecycle badge", texts.any { it.contains("UPLOADED") })
        assertTrue("UI must show ANALYZED lifecycle badge", texts.any { it.contains("ANALYZED") })
        assertTrue("UI must show SYNCHRONIZED lifecycle badge", texts.any { it.contains("SYNCHRONIZED") })
        assertFalse("Must never re-add MY VERIFIED PLACES & POLICY", texts.any { it.contains("MY VERIFIED PLACES") })
    }

    private fun countScrollViews(v: View): Int {
        var count = if (v is ScrollView) 1 else 0
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) count += countScrollViews(v.getChildAt(i))
        }
        return count
    }

    private fun collectAllText(v: View): List<String> {
        val list = mutableListOf<String>()
        if (v is TextView && !v.text.isNullOrBlank()) list.add(v.text.toString())
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) list.addAll(collectAllText(v.getChildAt(i)))
        }
        return list
    }
}
