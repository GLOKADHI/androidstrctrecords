package com.strictrecords.app

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HealthNavigationSimulationTest {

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
        File(context.filesDir, "health_captures").deleteRecursively()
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
                serverPool.execute { handleClientSocket(sock) }
            }
        }, "SimHttpServer").start()

        val ep = "http://127.0.0.1:$serverPort"
        db.saveDeviceRegistration(
            deviceId = "sim_device_1",
            accountId = "user_lok",
            deviceName = "SimGalaxyA55",
            serverEndpoint = ep,
            pairedPcName = "SimPC",
            deviceToken = "sim_token_1"
        )
        TaufaPcBridge.lastWorkingEndpoint = ep
    }

    private fun handleClientSocket(sock: Socket) {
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
                val requestLine = lines.firstOrNull().orEmpty().split(" ")
                val fullTarget = requestLine.getOrNull(1).orEmpty()
                val qIdx = fullTarget.indexOf('?')
                val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
                val rawQuery = if (qIdx >= 0) fullTarget.substring(qIdx + 1) else ""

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
                val bodyJson = if (bodyStr.isNotBlank()) {
                    runCatching { JSONObject(bodyStr) }.getOrElse { JSONObject() }
                } else JSONObject()
                capturedRequests.add(path to bodyJson)

                val respJson = when {
                    path.endsWith("/mifitness/report") -> JSONObject().put("success", true).put("checklist", JSONArray())
                    path.endsWith("/sweatcoin/report") -> JSONObject().put("success", true).put("checklist", JSONArray())
                    path.endsWith("/mifitness/capture") -> {
                        val cat = bodyJson.optString("screen_category")
                        val valid = setOf("DAILY_OVERVIEW", "SLEEP_SUMMARY", "STEPS", "ACTIVE_CALORIES", "TOTAL_CALORIES", "HEART_RATE", "RESTING_HEART_RATE", "EXERCISE_HISTORY")
                        if (cat in valid) {
                            JSONObject().put("success", true).put("capture_id", "sc_mi_${cat.lowercase()}").put("category", cat)
                        } else {
                            JSONObject().put("success", false).put("error", "Unknown Mi Fitness screen category: $cat")
                        }
                    }
                    path.endsWith("/sweatcoin/capture") -> {
                        val cat = bodyJson.optString("screen_category")
                        val valid = setOf("DAILY_OVERVIEW", "VERIFIED_STEPS", "DAILY_EARNINGS", "ACTIVITY_HISTORY")
                        if (cat in valid) {
                            JSONObject().put("success", true).put("capture_id", "sc_sw_${cat.lowercase()}").put("category", cat)
                        } else {
                            JSONObject().put("success", false).put("error", "Unknown Sweatcoin screen category: $cat")
                        }
                    }
                    path.endsWith("/mifitness/unavailable") || path.endsWith("/sweatcoin/unavailable") ->
                        JSONObject().put("success", true)
                    path.endsWith("/mifitness/submit") ->
                        JSONObject().put("success", true).put("status", "SUBMITTED").put("gemma_status", "COMPLETED")
                    path.endsWith("/sweatcoin/submit") ->
                        JSONObject().put("success", true).put("status", "SUBMITTED").put("gemma_status", "COMPLETED")
                    else -> JSONObject().put("success", true).put("query", rawQuery)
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
        File(context.filesDir, "health_captures").deleteRecursively()
        HealthMaintenanceClient.resetEndpointCacheForTesting()
        StrictRecordsLocalDb.resetForTesting()
    }

    private fun drainMainLooperFor(durationMs: Long = 150L, stepMs: Long = 20L, doneCheck: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5000L
        while (!doneCheck() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(stepMs, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun createMockBitmapCapture(pkgProvider: () -> String, screenTitleProvider: () -> String) =
        object : HealthCaptureAutomationEngine.AutomationCaptureDriver {
            private var seq = 0
            override fun isCaptureReady(): Boolean = true
            override fun hideOverlay(onHidden: () -> Unit) = onHidden()
            override fun captureFrame(sourceTrigger: String, onSaved: (File?, String?, String?) -> Unit) {
                seq++
                val bmp = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.rgb((seq * 31) % 250 + 5, (seq * 17) % 250 + 5, (screenTitleProvider().hashCode() and 0xFF)))
                val (file, sha, _) = HealthScreenCaptureService.persistHealthBitmap(
                    context = context,
                    cleanBitmap = bmp,
                    fgPackage = pkgProvider(),
                    sourceTrigger = sourceTrigger
                )
                bmp.recycle()
                onSaved(file, sha, null)
            }
        }

    @Test
    fun simulateMiFitnessAutomationEngine_navigatesAll8SectionsWithoutHangingAndUploadsBeforeSubmit() {
        var currentPkg = "com.strictrecords.app"
        var screen = "HOME"
        val backCount = AtomicInteger(0)

        val simUi = object : HealthCaptureAutomationEngine.AutomationUiDriver {
            override fun isAccessibilityConnected(): Boolean = true
            override fun getForegroundPackage(context: Context): String = currentPkg
            override fun launchApp(context: Context, app: HealthAppRegistry.SupportedHealthApp) {
                currentPkg = app.primaryPackage
                screen = "HOME"
            }

            override fun getVisibleTexts(): List<String> = when (screen) {
                "HOME" -> listOf("Health", "Calories", "1251", "/400 kcal", "Steps", "6676", "Sleep", "7 hrs 42 mins", "Heart rate", "93 BPM", "Resting heart rate", "62 bpm", "Workout", "Device", "Profile")
                "SLEEP" -> listOf("Sleep score 81", "Fell asleep 00:53", "Wake-ups 2", "Deep sleep 30%", "7 hrs 42 mins")
                "STEPS" -> listOf("Steps", "6676 steps")
                "CALORIES" -> listOf("Active calories", "Total calories", "1251 kcal")
                "HR" -> listOf("Heart rate", "93 BPM", "Resting heart rate", "62 bpm")
                "WORKOUT" -> listOf("Workout", "Workout history", "Walking 47 min")
                else -> listOf("Health")
            }

            override fun clickByKeywords(keywords: List<String>, targetApp: HealthAppRegistry.SupportedHealthApp): Boolean {
                val matched = getVisibleTexts().firstOrNull { txt ->
                    keywords.any { kw -> txt.contains(kw, ignoreCase = true) }
                } ?: return false
                screen = when {
                    matched.contains("Sleep", ignoreCase = true) -> "SLEEP"
                    matched.contains("Step", ignoreCase = true) -> "STEPS"
                    matched.contains("Calor", ignoreCase = true) -> "CALORIES"
                    matched.contains("Heart", ignoreCase = true) || matched.contains("Resting", ignoreCase = true) -> "HR"
                    matched.contains("Workout", ignoreCase = true) -> "WORKOUT"
                    else -> "HOME"
                }
                return true
            }

            override fun scrollForward(): Boolean = true
            override fun pressBack(): Boolean {
                backCount.incrementAndGet()
                screen = "HOME"
                return true
            }
        }

        HealthCaptureAutomationEngine.setTestHooks(
            ui = simUi,
            capture = createMockBitmapCapture({ currentPkg }, { screen }),
            timingConfig = HealthCaptureAutomationEngine.TimingConfig(
                initialLaunchDelayMs = 10L,
                readinessPollIntervalMs = 5L,
                foregroundPollMaxAttempts = 4,
                overviewMinSettleMs = 10L,
                detailMinSettleMs = 10L,
                detailMaxWaitMs = 40L,
                scrollSettleMs = 10L,
                backSettleMs = 10L,
                stepIntervalMs = 10L,
                retryDelayMs = 10L,
                hideSettleMs = 5L
            )
        )

        var finishedCount = -1
        HealthCaptureAutomationEngine.addListener(object : HealthCaptureAutomationEngine.AutomationListener {
            override fun onStateChanged(state: HealthCaptureAutomationEngine.EngineState, currentApp: HealthAppRegistry.SupportedHealthApp?, stepDescription: String) {}
            override fun onPageCaptured(app: HealthAppRegistry.SupportedHealthApp, category: String, totalCaptured: Int, file: File?) {}
            override fun onStepFailed(app: HealthAppRegistry.SupportedHealthApp, category: String, reason: String) {}
            override fun onCollectionFinished(app: HealthAppRegistry.SupportedHealthApp, totalCaptured: Int) {
                finishedCount = totalCaptured
            }
            override fun onSyncProgressUpdated() {}
        })

        HealthCaptureAutomationEngine.start(context, preferredApp = HealthAppRegistry.SupportedHealthApp.MI_FITNESS)
        drainMainLooperFor(doneCheck = {
            finishedCount >= 0 && capturedRequests.any { it.first.endsWith("/mifitness/submit") }
        })

        assertEquals(HealthCaptureAutomationEngine.EngineState.COMPLETED, HealthCaptureAutomationEngine.currentState)
        assertEquals(8, finishedCount)

        val capturePaths = capturedRequests.filter { it.first.endsWith("/mifitness/capture") }
            .map { it.second.optString("screen_category") }
            .toSet()
        assertEquals(
            setOf("DAILY_OVERVIEW", "SLEEP_SUMMARY", "STEPS", "ACTIVE_CALORIES", "TOTAL_CALORIES", "HEART_RATE", "RESTING_HEART_RATE", "EXERCISE_HISTORY"),
            capturePaths
        )

        val firstSubmitIdx = capturedRequests.indexOfFirst { it.first.endsWith("/mifitness/submit") }
        val lastUploadIdx = capturedRequests.indexOfLast { it.first.endsWith("/mifitness/capture") }
        assertTrue("Submit must occur AFTER all 8 uploads complete", firstSubmitIdx > lastUploadIdx)
    }

    @Test
    fun simulateSweatcoinAutomationEngine_submitsSweatcoinReportWithCorrectCategories() {
        var currentPkg = "in.sweatco.app"
        var screen = "HOME"

        val simUi = object : HealthCaptureAutomationEngine.AutomationUiDriver {
            override fun isAccessibilityConnected(): Boolean = true
            override fun getForegroundPackage(context: Context): String = currentPkg
            override fun launchApp(context: Context, app: HealthAppRegistry.SupportedHealthApp) {
                currentPkg = app.primaryPackage
            }

            override fun getVisibleTexts(): List<String> = when (screen) {
                "HOME" -> listOf("Home", "Today", "6,820 steps", "Daily boost", "Balance", "245.50", "Activity", "History")
                "STEPS" -> listOf("Verified steps", "6,820 steps converted")
                "BALANCE" -> listOf("Balance", "245.50 SWC", "Daily bonus")
                "HISTORY" -> listOf("Transactions", "Today +5.20 SWC", "Activity history")
                else -> listOf("Home")
            }

            override fun clickByKeywords(keywords: List<String>, targetApp: HealthAppRegistry.SupportedHealthApp): Boolean {
                val matched = getVisibleTexts().firstOrNull { txt ->
                    keywords.any { kw -> txt.contains(kw, ignoreCase = true) }
                } ?: return false
                screen = when {
                    matched.contains("Verified", ignoreCase = true) || matched.contains("steps", ignoreCase = true) -> "STEPS"
                    matched.contains("Balance", ignoreCase = true) || matched.contains("bonus", ignoreCase = true) -> "BALANCE"
                    matched.contains("History", ignoreCase = true) || matched.contains("Transactions", ignoreCase = true) -> "HISTORY"
                    else -> "HOME"
                }
                return true
            }

            override fun scrollForward(): Boolean = true
            override fun pressBack(): Boolean {
                screen = "HOME"
                return true
            }
        }

        HealthCaptureAutomationEngine.setTestHooks(
            ui = simUi,
            capture = createMockBitmapCapture({ currentPkg }, { screen }),
            timingConfig = HealthCaptureAutomationEngine.TimingConfig(10L, 5L, 4, 10L, 10L, 40L, 10L, 10L, 10L, 10L, 5L)
        )

        var finishedCount = -1
        HealthCaptureAutomationEngine.addListener(object : HealthCaptureAutomationEngine.AutomationListener {
            override fun onStateChanged(state: HealthCaptureAutomationEngine.EngineState, currentApp: HealthAppRegistry.SupportedHealthApp?, stepDescription: String) {}
            override fun onPageCaptured(app: HealthAppRegistry.SupportedHealthApp, category: String, totalCaptured: Int, file: File?) {}
            override fun onStepFailed(app: HealthAppRegistry.SupportedHealthApp, category: String, reason: String) {}
            override fun onCollectionFinished(app: HealthAppRegistry.SupportedHealthApp, totalCaptured: Int) {
                finishedCount = totalCaptured
            }
            override fun onSyncProgressUpdated() {}
        })

        HealthCaptureAutomationEngine.start(context, preferredApp = HealthAppRegistry.SupportedHealthApp.SWEATCOIN)
        drainMainLooperFor(doneCheck = {
            finishedCount >= 0 && capturedRequests.any { it.first.endsWith("/sweatcoin/submit") }
        })

        assertEquals(4, finishedCount)
        val sweatCats = capturedRequests.filter { it.first.endsWith("/sweatcoin/capture") }
            .map { it.second.optString("screen_category") }
            .toSet()
        assertEquals(setOf("DAILY_OVERVIEW", "VERIFIED_STEPS", "DAILY_EARNINGS", "ACTIVITY_HISTORY"), sweatCats)
        assertTrue(capturedRequests.any { it.first.endsWith("/sweatcoin/submit") })
        assertFalse("Must not post Sweatcoin to Mi Fitness endpoints", capturedRequests.any { it.first.endsWith("/mifitness/capture") })
    }

    @Test
    fun simulateHealthEvidenceStateMachine_sweatcoinHandlesMintingAndRealisticBalance() {
        var screen = "HOME"
        var mintingChecks = 0
        val clickedQueries = mutableListOf<String>()

        val navUi = object : HealthEvidenceNavigationStateMachine.NavUiDriver {
            override fun isAccessibilityConnected(): Boolean = true
            override fun getForegroundPackage(context: Context): String = "in.sweatco.app"
            override fun launchApp(context: Context, app: HealthNavigationPolicy.RegisteredHealthApp) {}

            override fun getVisibleTexts(): List<String> = when (screen) {
                "HOME" -> listOf("Home", "My Stats", "Settings", "Steps today: 4,210", "245.50")
                "MINTING" -> {
                    mintingChecks++
                    if (mintingChecks < 3) {
                        listOf("Minting coins", "Please wait")
                    } else {
                        screen = "BALANCE"
                        listOf("Balance", "245.50", "Transactions")
                    }
                }
                "BALANCE" -> listOf("Balance", "245.50", "Transactions", "View all transactions")
                "ALL_TX" -> listOf("All transactions", "Today +3.10")
                else -> listOf("Home")
            }

            override fun clickNodeByText(
                query: String,
                actionType: HealthNavigationPolicy.ReadOnlyActionType,
                exact: Boolean
            ): Boolean {
                clickedQueries.add(query)
                return when {
                    query.contains("245.50") || query.contains("Balance", ignoreCase = true) -> {
                        screen = "MINTING"
                        true
                    }
                    query.contains("View all transactions", ignoreCase = true) -> {
                        screen = "ALL_TX"
                        true
                    }
                    else -> false
                }
            }

            override fun scrollForward(): Boolean = true
            override fun performBack(): Boolean {
                screen = "BALANCE"
                return true
            }
        }

        var seq = 0
        val navCap = object : HealthEvidenceNavigationStateMachine.NavCaptureDriver {
            override fun isCaptureReady(): Boolean = true
            override fun hideOverlay() {}
            override fun showOverlay(context: Context, db: StrictRecordsLocalDb) {}
            override fun captureFrame(sourceTrigger: String, onSaved: (File?, String?, String?) -> Unit) {
                seq++
                val bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.rgb(20 + seq * 25, 90, 40))
                val (file, sha, _) = HealthScreenCaptureService.persistHealthBitmap(
                    context = context,
                    cleanBitmap = bmp,
                    fgPackage = "in.sweatco.app",
                    sourceTrigger = sourceTrigger
                )
                bmp.recycle()
                onSaved(file, sha, null)
            }
        }

        HealthEvidenceNavigationStateMachine.setTestHooks(
            ui = navUi,
            capture = navCap,
            navTiming = HealthEvidenceNavigationStateMachine.NavTiming(
                stepDelayMs = 5L,
                clickSettleMs = 5L,
                scrollSettleMs = 5L,
                backSettleMs = 5L,
                mintingPollMs = 5L,
                maxMintingWaits = 5,
                retryDelayMs = 5L,
                launchPollMs = 5L,
                maxLaunchPolls = 3,
                captureHideDelayMs = 5L
            )
        )

        var completedItems: List<HealthEvidenceNavigationStateMachine.CapturedEvidenceItem>? = null
        var errorMsg: String? = null
        HealthEvidenceNavigationStateMachine.onCompletedListener = { _, items -> completedItems = items }
        HealthEvidenceNavigationStateMachine.onErrorListener = { errorMsg = it }

        HealthEvidenceNavigationStateMachine.startWorkflow(context, db)
        drainMainLooperFor(doneCheck = { completedItems != null || errorMsg != null })

        assertEquals(null, errorMsg)
        val items = completedItems!!
        assertTrue("Expected at least 4 Sweatcoin screenshots", items.size >= 4)
        // Crucial: must NOT click Settings just because it starts with "S"!
        assertFalse(clickedQueries.any { it.equals("Settings", ignoreCase = true) })
        assertTrue(clickedQueries.any { it.contains("245.50") || it.contains("Balance", ignoreCase = true) })
        val uploadedCats = capturedRequests.filter { it.first.endsWith("/sweatcoin/capture") }
            .map { it.second.optString("screen_category") }
            .toSet()
        assertEquals(setOf("DAILY_OVERVIEW", "VERIFIED_STEPS", "DAILY_EARNINGS", "ACTIVITY_HISTORY"), uploadedCats)
        assertTrue(capturedRequests.any { it.first.endsWith("/sweatcoin/submit") })
        assertTrue(items.all { it.syncState == HealthEvidenceNavigationStateMachine.EvidenceSyncState.SYNCHRONIZED })
    }

    @Test
    fun batchUploadAllPendingCaptures_completesWithoutDeadlockForMiFitnessAndSweatcoin() {
        val dir = File(context.filesDir, "health_captures").apply { mkdirs() }
        for (i in 1..4) {
            val f = File(dir, "cap_mi_$i.png").apply { writeBytes(byteArrayOf(i.toByte(), 10, 20, 30)) }
            val meta = JSONObject().apply {
                put("capture_id", "mi_$i")
                put("source_app", "EXTERNAL_DISPLAY_MI_FITNESS")
                put("foreground_package", "com.xiaomi.wearable")
                put("captured_at_epoch_ms", 1732250000000L + i)
                put("uploaded", false)
            }
            File(dir, "cap_mi_$i.json").writeText(meta.toString(2))
        }
        for (i in 1..2) {
            val f = File(dir, "cap_sw_$i.png").apply { writeBytes(byteArrayOf((i + 50).toByte(), 40, 50, 60)) }
            val meta = JSONObject().apply {
                put("capture_id", "sw_$i")
                put("source_app", "EXTERNAL_DISPLAY_SWEATCOIN")
                put("foreground_package", "in.sweatco.app")
                put("captured_at_epoch_ms", 1732250100000L + i)
                put("uploaded", false)
            }
            File(dir, "cap_sw_$i.json").writeText(meta.toString(2))
        }

        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var okCount = 0
        var failCount = -1
        val startMs = System.currentTimeMillis()
        var done = false

        HealthCaptureUploadManager.uploadAllPendingCaptures(
            activity = activity,
            db = db,
            onProgress = { _, _, _ -> },
            onComplete = { s, f, _ ->
                okCount = s
                failCount = f
                done = true
            }
        )

        drainMainLooperFor(doneCheck = { done })
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Batch upload timed out! Elapsed=${elapsedMs}ms", done)
        assertEquals(6, okCount)
        assertEquals(0, failCount)
        assertEquals(0, HealthCaptureUploadManager.getPendingCount(context))
        assertTrue(capturedRequests.any { it.first.endsWith("/mifitness/submit") })
        assertTrue(capturedRequests.any { it.first.endsWith("/sweatcoin/submit") })
    }

    @Test
    fun normalizeBackendCategory_mapsLegacyAndAliasCategoriesCleanly() {
        assertEquals("HEART_RATE", HealthCaptureUploadManager.normalizeBackendCategory("MI_FITNESS", "HEART_RATE_SUMMARY"))
        assertEquals("ACTIVE_CALORIES", HealthCaptureUploadManager.normalizeBackendCategory("MI_FITNESS", "CALORIES_BREAKDOWN"))
        assertEquals("EXERCISE_HISTORY", HealthCaptureUploadManager.normalizeBackendCategory("MI_FITNESS", "WORKOUT_HISTORY"))
        assertEquals("TOTAL_CALORIES", HealthCaptureUploadManager.normalizeBackendCategory("MI_FITNESS", "LOWER_METRICS"))

        assertEquals("DAILY_OVERVIEW", HealthCaptureUploadManager.normalizeBackendCategory("SWEATCOIN", "SWEATCOIN_HOME"))
        assertEquals("VERIFIED_STEPS", HealthCaptureUploadManager.normalizeBackendCategory("SWEATCOIN", "SWEATCOIN_STEPS"))
        assertEquals("DAILY_EARNINGS", HealthCaptureUploadManager.normalizeBackendCategory("SWEATCOIN", "SWEATCOIN_BALANCE"))
        assertEquals("ACTIVITY_HISTORY", HealthCaptureUploadManager.normalizeBackendCategory("SWEATCOIN", "SWEATCOIN_ALL_TRANSACTIONS"))
    }

    @Test
    fun simulateHealthEvidenceStateMachine_miFitnessHandlesBpRuntimeErrorAndSyncs() {
        var screen = "HOME"
        val navUi = object : HealthEvidenceNavigationStateMachine.NavUiDriver {
            override fun isAccessibilityConnected(): Boolean = true
            override fun getForegroundPackage(context: Context): String = "com.xiaomi.wearable"
            override fun launchApp(context: Context, app: HealthNavigationPolicy.RegisteredHealthApp) {}

            override fun getVisibleTexts(): List<String> = when (screen) {
                "HOME" -> listOf("Health", "Calories", "Steps", "Sleep", "Heart rate", "Workout", "Blood pressure", "Stress", "Vitality score")
                "STEPS" -> listOf("Steps", "6676")
                "CALORIES" -> listOf("Calories", "1251 kcal")
                "SLEEP" -> listOf("Sleep", "Deep", "7h 42m")
                "HR" -> listOf("Heart rate", "93 BPM", "Resting heart rate")
                "WORKOUT" -> listOf("Workout", "Workout history")
                "BP_ERR" -> listOf("components.exceptionView.runtimeError", "Back")
                "STRESS" -> listOf("Stress", "Normal")
                "VITALITY" -> listOf("Vitality score", "48")
                else -> listOf("Health")
            }

            override fun clickNodeByText(
                query: String,
                actionType: HealthNavigationPolicy.ReadOnlyActionType,
                exact: Boolean
            ): Boolean {
                screen = when {
                    query.equals("Health", ignoreCase = true) -> "HOME"
                    query.equals("Steps", ignoreCase = true) -> "STEPS"
                    query.contains("Calories", ignoreCase = true) -> "CALORIES"
                    query.equals("Sleep", ignoreCase = true) -> "SLEEP"
                    query.contains("Heart rate", ignoreCase = true) || query.equals("BPM", ignoreCase = true) -> "HR"
                    query.contains("Workout", ignoreCase = true) || query.equals("Exercise", ignoreCase = true) -> "WORKOUT"
                    query.contains("Blood pressure", ignoreCase = true) -> "BP_ERR"
                    query.equals("Stress", ignoreCase = true) -> "STRESS"
                    query.contains("Vitality", ignoreCase = true) -> "VITALITY"
                    else -> return false
                }
                return true
            }

            override fun scrollForward(): Boolean = true
            override fun performBack(): Boolean {
                screen = "HOME"
                return true
            }
        }

        var seq = 0
        val navCap = object : HealthEvidenceNavigationStateMachine.NavCaptureDriver {
            override fun isCaptureReady(): Boolean = true
            override fun hideOverlay() {}
            override fun showOverlay(context: Context, db: StrictRecordsLocalDb) {}
            override fun captureFrame(sourceTrigger: String, onSaved: (File?, String?, String?) -> Unit) {
                seq++
                val bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.rgb(10, (seq * 23) % 240 + 10, (screen.hashCode() and 0xFF)))
                val (file, sha, _) = HealthScreenCaptureService.persistHealthBitmap(
                    context = context,
                    cleanBitmap = bmp,
                    fgPackage = "com.xiaomi.wearable",
                    sourceTrigger = sourceTrigger
                )
                bmp.recycle()
                onSaved(file, sha, null)
            }
        }

        HealthEvidenceNavigationStateMachine.setTestHooks(
            ui = navUi,
            capture = navCap,
            navTiming = HealthEvidenceNavigationStateMachine.NavTiming(5L, 5L, 5L, 5L, 5L, 5, 5L, 5L, 3, 5L)
        )

        var completedItems: List<HealthEvidenceNavigationStateMachine.CapturedEvidenceItem>? = null
        var errorMsg: String? = null
        HealthEvidenceNavigationStateMachine.onCompletedListener = { _, items -> completedItems = items }
        HealthEvidenceNavigationStateMachine.onErrorListener = { errorMsg = it }

        HealthEvidenceNavigationStateMachine.startWorkflow(context, db)
        drainMainLooperFor(doneCheck = { completedItems != null || errorMsg != null })

        assertEquals(null, errorMsg)
        val items = completedItems!!
        assertTrue("Expected at least 7 Mi Fitness sections synced", items.size >= 7)
        assertTrue("BP runtimeError must trigger /mifitness/unavailable", capturedRequests.any { it.first.endsWith("/mifitness/unavailable") })
        assertTrue("Must await uploads & submit Mi Fitness report", capturedRequests.any { it.first.endsWith("/mifitness/submit") })
        assertTrue(items.all { it.syncState == HealthEvidenceNavigationStateMachine.EvidenceSyncState.SYNCHRONIZED })
    }
}
