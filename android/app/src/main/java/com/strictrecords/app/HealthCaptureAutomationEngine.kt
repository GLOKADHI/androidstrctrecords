@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * State-Machine Automatic Navigation, Scrolling and Screenshot Collection Engine.
 * Exclusively operates over Mi Fitness (com.xiaomi.wearable) and Sweatcoin (in.sweatco.app).
 *
 * Automates:
 * 1. Automatic foreground-app recognition.
 * 2. Section navigation via accessibility node hierarchy.
 * 3. >= 15-second minimum screen load wait budget (`MIN_SCREEN_LOAD_WAIT_MS = 15_000L`) with accessibility node verification.
 * 4. Incremental scrolling over dashboard content.
 * 5. Overlay suppression (floating assistant is hidden during automated capture).
 * 6. MediaProjection frame acquisition and SHA-256 deduplication.
 * 7. Durable local storage and persistent evidence queue registration.
 * 8. Automatic resilient upload to backend with acknowledgement verification.
 * 9. Automatic daily report submission and Gemma AI analysis execution.
 */
object HealthCaptureAutomationEngine {

    private const val TAG = "HealthCaptureEngine"
    const val MIN_SCREEN_LOAD_WAIT_MS: Long = HealthNavigationPolicy.MIN_SCREEN_LOAD_WAIT_MS
    private val mainHandler = Handler(Looper.getMainLooper())
    private val backgroundExecutor = Executors.newSingleThreadExecutor()

    /**
     * Testable UI driver abstraction backed by [StrictAccessibilityService] in production.
     */
    interface AutomationUiDriver {
        fun isAccessibilityConnected(): Boolean
        fun isAccessibilityEnabledInSettings(context: Context): Boolean = isAccessibilityConnected()
        fun getForegroundPackage(context: Context): String?
        fun launchApp(context: Context, app: HealthAppRegistry.SupportedHealthApp)
        fun getVisibleTexts(): List<String>
        fun clickByKeywords(keywords: List<String>, targetApp: HealthAppRegistry.SupportedHealthApp): Boolean
        fun scrollForward(): Boolean
        fun pressBack(): Boolean
    }

    /**
     * Testable screen capture driver abstraction backed by [HealthScreenCaptureService] in production.
     */
    interface AutomationCaptureDriver {
        fun isCaptureReady(): Boolean
        fun hideOverlay(onHidden: () -> Unit)
        fun captureFrame(sourceTrigger: String, onSaved: (File?, String?, String?) -> Unit)
    }

    data class TimingConfig(
        val initialLaunchDelayMs: Long = 1800L,
        val readinessPollIntervalMs: Long = 500L,
        val foregroundPollMaxAttempts: Int = 30,
        val overviewMinSettleMs: Long = 1500L,
        val detailMinSettleMs: Long = 2000L,
        val detailMaxWaitMs: Long = MIN_SCREEN_LOAD_WAIT_MS,
        val scrollSettleMs: Long = 800L,
        val backSettleMs: Long = 900L,
        val stepIntervalMs: Long = 600L,
        val retryDelayMs: Long = 1000L,
        val hideSettleMs: Long = 150L,
        val foregroundWaitTimeoutMs: Long = MIN_SCREEN_LOAD_WAIT_MS,
        val clockMs: () -> Long = { System.currentTimeMillis() }
    )

    private val defaultUiDriver = object : AutomationUiDriver {
        override fun isAccessibilityConnected(): Boolean = StrictAccessibilityService.activeInstance != null

        override fun isAccessibilityEnabledInSettings(context: Context): Boolean =
            HealthNavigationPolicy.isStrictAccessibilityEnabledInSettings(context)

        override fun getForegroundPackage(context: Context): String? {
            val accPkg = StrictAccessibilityService.activeInstance?.rootInActiveWindow?.packageName?.toString()
            if (!accPkg.isNullOrBlank()) return accPkg
            return FloatingHealthAssistantController.getForegroundAppPackage(context).takeIf { it.isNotBlank() }
        }

        override fun launchApp(context: Context, app: HealthAppRegistry.SupportedHealthApp) {
            HealthAppRegistry.launchApp(context, app)
        }

        override fun getVisibleTexts(): List<String> {
            return StrictAccessibilityService.activeInstance?.getAllVisibleTexts() ?: emptyList()
        }

        override fun clickByKeywords(keywords: List<String>, targetApp: HealthAppRegistry.SupportedHealthApp): Boolean {
            val service = StrictAccessibilityService.activeInstance ?: return false
            val rootNode = service.rootInActiveWindow ?: return false
            val targetNode = findNodeByKeywords(rootNode, keywords) ?: return false
            val fgPkg = service.detectCurrentForegroundPackage() ?: targetApp.primaryPackage
            val targetLabel = targetNode.text?.toString() ?: targetNode.contentDescription?.toString()
            val policy = HealthNavigationPolicy.validateAction(
                actionType = HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS,
                foregroundPackage = fgPkg,
                targetText = targetLabel
            )
            if (!policy.isPermitted) {
                Log.w(TAG, "Blocked unsafe node click '$targetLabel': ${policy.reason}")
                return false
            }
            return clickNodeOrParent(targetNode)
        }

        override fun scrollForward(): Boolean {
            val service = StrictAccessibilityService.activeInstance ?: return false
            return service.performSafeScrollDown()
        }

        override fun pressBack(): Boolean {
            val service = StrictAccessibilityService.activeInstance ?: return false
            return try {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            } catch (_: Exception) {
                false
            }
        }
    }

    private val defaultCaptureDriver = object : AutomationCaptureDriver {
        override fun isCaptureReady(): Boolean = HealthScreenCaptureService.activeInstance != null

        override fun hideOverlay(onHidden: () -> Unit) {
            FloatingHealthAssistantController.temporarilyHide(onHidden)
        }

        override fun captureFrame(sourceTrigger: String, onSaved: (File?, String?, String?) -> Unit) {
            val service = HealthScreenCaptureService.activeInstance
            if (service == null) {
                onSaved(null, null, "Screen capture service not active")
                return
            }
            service.captureCurrentFrame(sourceTrigger, onSaved)
        }
    }

    @Volatile
    private var uiDriver: AutomationUiDriver = defaultUiDriver
    @Volatile
    private var captureDriver: AutomationCaptureDriver = defaultCaptureDriver
    @Volatile
    private var timing: TimingConfig = TimingConfig()
    private val inFlightUploads = CopyOnWriteArrayList<CountDownLatch>()
    private val alreadyCollectedCategories = ConcurrentHashMap.newKeySet<String>()
    private val capturedFrameKeys = ConcurrentHashMap.newKeySet<String>()

    internal fun setTestHooks(
        ui: AutomationUiDriver? = null,
        capture: AutomationCaptureDriver? = null,
        timingConfig: TimingConfig? = null
    ) {
        uiDriver = ui ?: defaultUiDriver
        captureDriver = capture ?: defaultCaptureDriver
        timing = timingConfig ?: TimingConfig()
    }

    internal fun resetForTesting() {
        mainHandler.removeCallbacksAndMessages(null)
        currentState = EngineState.IDLE
        activeApp = null
        currentStepIndex = 0
        retryCount = 0
        foregroundWaitCount = 0
        foregroundWaitStartedAtMs = 0L
        navigationStatus = "Idle"
        gemmaStatus = "Pending"
        lastSyncError = null
        lastGateResult = null
        lastReceiptId = ""
        totalEvidenceBytes = 0L
        uploadedEvidenceBytes = 0L
        uploadedCount = 0
        categorySyncStatus.clear()
        categoryLifecycle.clear()
        categoryReceiptIds.clear()
        capturedCategoryHashes.clear()
        capturedFrameKeys.clear()
        alreadyCollectedCategories.clear()
        inFlightUploads.clear()
        setTestHooks(null, null, null)
    }

    private var foregroundWaitCount = 0
    private var foregroundWaitStartedAtMs = 0L

    enum class EngineState {
        IDLE,
        WAITING_FOR_APP,
        RUNNING,
        PAUSED,
        STOPPED,
        COMPLETED
    }

    interface AutomationListener {
        fun onStateChanged(state: EngineState, currentApp: HealthAppRegistry.SupportedHealthApp?, stepDescription: String)
        fun onPageCaptured(app: HealthAppRegistry.SupportedHealthApp, category: String, totalCaptured: Int, file: File?)
        fun onStepFailed(app: HealthAppRegistry.SupportedHealthApp, category: String, reason: String)
        fun onCollectionFinished(app: HealthAppRegistry.SupportedHealthApp, totalCaptured: Int)
        fun onSyncProgressUpdated()
    }

    @Volatile
    var currentState: EngineState = EngineState.IDLE
        private set

    @Volatile
    var activeApp: HealthAppRegistry.SupportedHealthApp? = null
        private set

    @Volatile
    var currentStepIndex = 0
        private set

    @Volatile
    var navigationStatus: String = "Idle"
        private set

    @Volatile
    var gemmaStatus: String = "Pending"
        private set

    @Volatile
    var lastSyncError: String? = null
        private set

    @Volatile
    var lastGateResult: HealthNavigationPolicy.AccessibilityGateResult? = null
        private set

    @Volatile
    var lastReceiptId: String = ""
        private set

    @Volatile
    var totalEvidenceBytes: Long = 0L
        private set

    @Volatile
    var uploadedEvidenceBytes: Long = 0L
        private set

    @Volatile
    var uploadedCount: Int = 0
        private set

    private var retryCount = 0
    private const val MAX_RETRIES = 2

    // Category key -> lifecycle/status ("Pending", "CAPTURED", "Uploading", "UPLOADED", "ANALYZED", "SYNCHRONIZED", "Unavailable", "Failed")
    val categorySyncStatus = ConcurrentHashMap<String, String>()
    val categoryLifecycle = ConcurrentHashMap<String, HealthCaptureUploadManager.EvidenceLifecycleState>()
    val categoryReceiptIds = ConcurrentHashMap<String, String>()

    private val capturedCategoryHashes = mutableMapOf<String, String>()
    private val listeners = CopyOnWriteArrayList<AutomationListener>()

    fun addListener(l: AutomationListener) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeListener(l: AutomationListener) {
        listeners.remove(l)
    }

    fun getSectionStatus(categoryKey: String): String {
        return categorySyncStatus[categoryKey] ?: "Pending"
    }

    fun getSectionLifecycle(categoryKey: String): HealthCaptureUploadManager.EvidenceLifecycleState? {
        return categoryLifecycle[categoryKey]
    }

    fun getOverallProgressText(totalCount: Int = 8): String {
        val syncedCount = categoryLifecycle.values.count { it == HealthCaptureUploadManager.EvidenceLifecycleState.SYNCHRONIZED }
        val analyzedCount = categoryLifecycle.values.count {
            it == HealthCaptureUploadManager.EvidenceLifecycleState.ANALYZED ||
                it == HealthCaptureUploadManager.EvidenceLifecycleState.SYNCHRONIZED
        }
        return when {
            lastGateResult != null && lastGateResult?.canStartAutomation == false ->
                "Blocked: ${lastGateResult?.blockingTitle}"
            lastSyncError != null && uploadedCount < totalCount ->
                "Error: $lastSyncError"
            syncedCount >= totalCount && totalCount > 0 ->
                "SYNCHRONIZED ($syncedCount/$totalCount sections) ✓"
            analyzedCount > 0 && currentState == EngineState.COMPLETED ->
                "ANALYZED ($analyzedCount/$totalCount) · Finalizing sync"
            uploadedCount > 0 || totalEvidenceBytes > 0 -> {
                val upKb = uploadedEvidenceBytes / 1024L
                val totKb = totalEvidenceBytes.coerceAtLeast(uploadedEvidenceBytes) / 1024L
                "Uploading $uploadedCount/$totalCount · $upKb KB / $totKb KB"
            }
            currentState == EngineState.RUNNING -> "Navigation: In progress"
            else -> "Pending capture"
        }
    }

    fun start(context: Context, preferredApp: HealthAppRegistry.SupportedHealthApp? = null) {
        if (currentState == EngineState.RUNNING) {
            Log.w(TAG, "Automation already running")
            return
        }

        val targetApp = preferredApp ?: HealthAppRegistry.detectForegroundApp(context)
            ?: HealthAppRegistry.SupportedHealthApp.MI_FITNESS

        // Mandatory Gate: verify Accessibility Service enabled in Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        // active service connection, and active MediaProjection consent BEFORE launching any external app.
        val gate = HealthNavigationPolicy.evaluateNavigationGate(
            accessibilityEnabledInSettings = uiDriver.isAccessibilityEnabledInSettings(context),
            accessibilityServiceConnected = uiDriver.isAccessibilityConnected(),
            mediaProjectionActive = captureDriver.isCaptureReady()
        )
        lastGateResult = gate
        if (!gate.canStartAutomation) {
            activeApp = targetApp
            currentState = EngineState.STOPPED
            navigationStatus = "Blocked: ${gate.blockingTitle}"
            lastSyncError = gate.blockingMessage
            gemmaStatus = "Blocked"
            Log.w(TAG, "Refusing to start automation for ${targetApp.displayName}: ${gate.blockingMessage}")
            notifyStateChanged(navigationStatus)
            mainHandler.post {
                listeners.forEach { it.onStepFailed(targetApp, "PREFLIGHT_GATE", gate.blockingMessage) }
            }
            return
        }

        // Hide floating assistant overlay completely during automated collection
        try {
            FloatingHealthAssistantController.hide()
        } catch (_: Exception) {}

        capturedCategoryHashes.clear()
        capturedFrameKeys.clear()
        alreadyCollectedCategories.clear()
        categorySyncStatus.clear()
        categoryLifecycle.clear()
        categoryReceiptIds.clear()
        inFlightUploads.clear()
        currentStepIndex = 0
        retryCount = 0
        foregroundWaitCount = 0
        foregroundWaitStartedAtMs = timing.clockMs()
        totalEvidenceBytes = 0L
        uploadedEvidenceBytes = 0L
        uploadedCount = 0
        lastSyncError = null
        lastReceiptId = ""
        navigationStatus = "In progress"
        gemmaStatus = "Pending"

        activeApp = targetApp
        val hasSleepCapture = targetApp == HealthAppRegistry.SupportedHealthApp.MI_FITNESS &&
            hasValidatedSleepCaptureForToday(context)
        for (cat in targetApp.categories) {
            val alreadyCollected = cat.key == "SLEEP_SUMMARY" && hasSleepCapture
            if (alreadyCollected) {
                alreadyCollectedCategories.add(cat.key)
                categorySyncStatus[cat.key] = "Already collected today"
                categoryLifecycle[cat.key] = HealthCaptureUploadManager.EvidenceLifecycleState.ANALYZED
            } else {
                categorySyncStatus[cat.key] = "Pending"
            }
        }

        currentState = EngineState.RUNNING
        notifyStateChanged("Started automatic capture for ${targetApp.displayName}")
        Log.i(TAG, "Starting health capture automation for: ${targetApp.displayName}")

        // Launch app if not currently in foreground
        val currentFgPkg = uiDriver.getForegroundPackage(context)
        if (currentFgPkg == null || !targetApp.matchesPackage(currentFgPkg)) {
            uiDriver.launchApp(context, targetApp)
            mainHandler.postDelayed({ executeCurrentStep(context) }, timing.initialLaunchDelayMs)
        } else {
            mainHandler.postDelayed({ executeCurrentStep(context) }, timing.stepIntervalMs)
        }
    }

    fun pause() {
        if (currentState == EngineState.RUNNING) {
            currentState = EngineState.PAUSED
            mainHandler.removeCallbacksAndMessages(null)
            notifyStateChanged("Automation paused")
            Log.i(TAG, "Health capture paused")
        }
    }

    fun resume(context: Context) {
        if (currentState == EngineState.PAUSED) {
            currentState = EngineState.RUNNING
            notifyStateChanged("Resuming automation...")
            Log.i(TAG, "Health capture resumed")
            executeCurrentStep(context)
        }
    }

    fun stop() {
        currentState = EngineState.STOPPED
        navigationStatus = "Stopped"
        mainHandler.removeCallbacksAndMessages(null)
        try {
            FloatingHealthAssistantController.hide()
        } catch (_: Exception) {}
        notifyStateChanged("Capture stopped")
        Log.i(TAG, "Health capture stopped")
    }

    /**
     * Resets ONLY the in-memory navigation automation cursor and incomplete step state.
     * Preserves all in-flight uploads, byte/upload counters, receipts, and captured evidence.
     */
    fun resetNavigationSession() {
        mainHandler.removeCallbacksAndMessages(null)
        currentState = EngineState.IDLE
        activeApp = null
        currentStepIndex = 0
        retryCount = 0
        foregroundWaitCount = 0
        foregroundWaitStartedAtMs = 0L
        navigationStatus = "Idle"
        lastGateResult = null
        alreadyCollectedCategories.clear()
        capturedFrameKeys.clear()
        notifyStateChanged("Today's navigation session reset")
        Log.i(TAG, "Health navigation session reset (uploads & captured evidence preserved)")
    }

    private fun notifyStateChanged(desc: String) {
        mainHandler.post {
            listeners.forEach {
                it.onStateChanged(currentState, activeApp, desc)
                it.onSyncProgressUpdated()
            }
        }
    }

    private fun notifySyncUpdated() {
        mainHandler.post {
            listeners.forEach { it.onSyncProgressUpdated() }
        }
    }

    private fun executeCurrentStep(context: Context) {
        if (currentState != EngineState.RUNNING) return
        val app = activeApp ?: return
        val categories = app.categories

        if (currentStepIndex >= categories.size) {
            if (capturedCategoryHashes.isEmpty() && alreadyCollectedCategories.isEmpty()) {
                currentState = EngineState.STOPPED
                navigationStatus = "Failed: No verified ${app.displayName} screens captured"
                lastSyncError = lastSyncError ?: "Source app screens did not load or could not be verified."
                gemmaStatus = "Failed"
                notifyStateChanged(navigationStatus)
                return
            }

            currentState = EngineState.COMPLETED
            navigationStatus = "Captured ${capturedCategoryHashes.size}/${categories.size} · Synchronizing..."
            notifyStateChanged(navigationStatus)

            try {
                FloatingHealthAssistantController.hide()
            } catch (_: Exception) {}

            mainHandler.post {
                listeners.forEach { it.onCollectionFinished(app, capturedCategoryHashes.size) }
            }

            triggerAutomaticGemmaAnalysis(context, app)
            return
        }

        // Verify Accessibility Service remains enabled and connected before reading hierarchy
        if (!uiDriver.isAccessibilityEnabledInSettings(context) || !uiDriver.isAccessibilityConnected()) {
            currentState = EngineState.STOPPED
            navigationStatus = "Blocked: Accessibility Service disabled or disconnected"
            lastSyncError = "Accessibility service disabled or disconnected during automation."
            gemmaStatus = "Blocked"
            notifyStateChanged(navigationStatus)
            mainHandler.post {
                listeners.forEach { it.onStepFailed(app, categories[currentStepIndex].key, lastSyncError!!) }
            }
            return
        }

        // Verify target app is in foreground before querying accessibility nodes (wait >= foregroundWaitTimeoutMs)
        val currentFgPkg = uiDriver.getForegroundPackage(context)
        if (currentFgPkg == null || !app.matchesPackage(currentFgPkg)) {
            if (foregroundWaitStartedAtMs == 0L) foregroundWaitStartedAtMs = timing.clockMs()
            val fgElapsed = timing.clockMs() - foregroundWaitStartedAtMs
            if (foregroundWaitCount < timing.foregroundPollMaxAttempts || fgElapsed < timing.foregroundWaitTimeoutMs) {
                foregroundWaitCount++
                if (foregroundWaitCount == 1 || foregroundWaitCount % 6 == 0) {
                    uiDriver.launchApp(context, app)
                }
                notifyStateChanged("Waiting for ${app.displayName} (${fgElapsed / 1000}s/${timing.foregroundWaitTimeoutMs / 1000}s)...")
                mainHandler.postDelayed({ executeCurrentStep(context) }, timing.readinessPollIntervalMs)
                return
            }
            val fgReason = "${app.displayName} did not load in foreground after ${fgElapsed}ms (fg=$currentFgPkg)"
            if (capturedCategoryHashes.isEmpty()) {
                currentState = EngineState.STOPPED
                navigationStatus = "Failed: ${app.displayName} did not load"
                lastSyncError = fgReason
                gemmaStatus = "Failed"
                categorySyncStatus[categories[currentStepIndex].key] = "Failed"
                notifyStateChanged(navigationStatus)
                mainHandler.post {
                    listeners.forEach { it.onStepFailed(app, categories[currentStepIndex].key, fgReason) }
                }
                return
            }
            handleStepRetry(context, categories[currentStepIndex].key, fgReason)
            return
        }
        foregroundWaitCount = 0
        foregroundWaitStartedAtMs = 0L

        val category = categories[currentStepIndex]
        if (category.key in alreadyCollectedCategories) {
            notifyStateChanged("Reusing validated sleep data already collected today")
            notifySyncUpdated()
            currentStepIndex++
            retryCount = 0
            mainHandler.postDelayed({ executeCurrentStep(context) }, timing.stepIntervalMs)
            return
        }
        val stepDesc = "Navigating to ${category.label} (${currentStepIndex + 1}/${categories.size})"
        notifyStateChanged(stepDesc)
        Log.i(TAG, "Executing step $currentStepIndex: ${category.key} (${category.label})")

        // 1. Overview step: verify target overview page actually loaded (poll until verified or >= 15s timeout)
        if (category.key == "DAILY_OVERVIEW") {
            waitForScreenReadiness(
                context = context,
                app = app,
                categoryKey = category.key,
                minWaitMs = timing.overviewMinSettleMs,
                maxWaitMs = timing.detailMaxWaitMs,
                baselineTexts = emptyList()
            ) { waitResult ->
                if (currentState != EngineState.RUNNING) return@waitForScreenReadiness
                if (!waitResult.loaded) {
                    handleStepRetry(context, category.key, waitResult.reason)
                    return@waitForScreenReadiness
                }
                performScreenCaptureForCategory(context, app, category.key) { success ->
                    if (success) {
                        currentStepIndex++
                        retryCount = 0
                        mainHandler.postDelayed({ executeCurrentStep(context) }, timing.stepIntervalMs)
                    } else {
                        handleStepRetry(context, category.key, "Overview capture failed")
                    }
                }
            }
            return
        }

        // 2. Locate navigation node via UiDriver (Accessibility Service in production)
        val preClickTexts = uiDriver.getVisibleTexts()
        if (preClickTexts.isEmpty()) {
            handleStepRetry(context, category.key, "Screen hierarchy empty")
            return
        }

        val clicked = uiDriver.clickByKeywords(category.searchKeywords, app)
        if (clicked) {
            Log.i(TAG, "Navigated to ${category.label}: waiting up to ${timing.detailMaxWaitMs}ms for page load verification...")
            notifyStateChanged("Verifying ${category.label} loaded...")

            waitForScreenReadiness(
                context = context,
                app = app,
                categoryKey = category.key,
                minWaitMs = timing.detailMinSettleMs,
                maxWaitMs = timing.detailMaxWaitMs,
                baselineTexts = preClickTexts
            ) { waitResult ->
                if (currentState != EngineState.RUNNING) return@waitForScreenReadiness

                if (!waitResult.loaded) {
                    if (waitResult.screenChanged) {
                        uiDriver.pressBack()
                    }
                    markSectionUnavailableAfterWait(context, app, category.key, waitResult.reason)
                    return@waitForScreenReadiness
                }

                val isSleepDetail = app == HealthAppRegistry.SupportedHealthApp.MI_FITNESS &&
                    category.key.equals("SLEEP_SUMMARY", ignoreCase = true)
                // Capture the sleep overview first. Other sections retain the established
                // single-page scroll-before-capture behavior.
                val didScroll = if (waitResult.screenChanged && !isSleepDetail) uiDriver.scrollForward() else false
                val captureDelay = if (didScroll) timing.scrollSettleMs else 50L

                mainHandler.postDelayed({
                    if (currentState != EngineState.RUNNING) return@postDelayed
                    val onCaptured: (Boolean) -> Unit = { success ->
                        // Only press BACK if tapping actually opened a sub-page (avoids closing overview!)
                        if (waitResult.screenChanged) {
                            uiDriver.pressBack()
                        }
                        if (success) {
                            currentStepIndex++
                            retryCount = 0
                            mainHandler.postDelayed({ executeCurrentStep(context) }, timing.backSettleMs)
                        } else {
                            handleStepRetry(context, category.key, "Capture frame error")
                        }
                    }
                    if (isSleepDetail) {
                        captureSleepDetailPages(context, app, category.key, onCaptured)
                    } else {
                        performScreenCaptureForCategory(context, app, category.key, onCaptured)
                    }
                }, captureDelay)
            }
        } else {
            // Node not found on visible viewport: scroll once to reveal lower cards before retrying
            if (retryCount == 0 && uiDriver.scrollForward()) {
                retryCount++
                mainHandler.postDelayed({ executeCurrentStep(context) }, timing.scrollSettleMs)
            } else {
                // Only capture inline if the target section's markers are genuinely verified on screen;
                // otherwise wait the full >= 15s load budget before declaring the section unavailable.
                waitForScreenReadiness(
                    context = context,
                    app = app,
                    categoryKey = category.key,
                    minWaitMs = timing.detailMinSettleMs,
                    maxWaitMs = timing.detailMaxWaitMs,
                    baselineTexts = emptyList()
                ) { waitResult ->
                    if (currentState != EngineState.RUNNING) return@waitForScreenReadiness
                    if (!waitResult.loaded) {
                        markSectionUnavailableAfterWait(context, app, category.key, waitResult.reason)
                        return@waitForScreenReadiness
                    }
                    notifyStateChanged("Capturing ${category.label} from verified view...")
                    performScreenCaptureForCategory(context, app, category.key) { success ->
                        if (success) {
                            currentStepIndex++
                            retryCount = 0
                            mainHandler.postDelayed({ executeCurrentStep(context) }, timing.stepIntervalMs)
                        } else {
                            handleStepRetry(context, category.key, "Section '${category.label}' capture failed")
                        }
                    }
                }
            }
        }
    }

    internal data class ScreenReadinessResult(
        val loaded: Boolean,
        val screenChanged: Boolean,
        val elapsedMs: Long,
        val reason: String
    )

    internal fun waitForScreenReadiness(
        context: Context,
        app: HealthAppRegistry.SupportedHealthApp,
        categoryKey: String,
        minWaitMs: Long,
        maxWaitMs: Long,
        baselineTexts: List<String>,
        onReady: (ScreenReadinessResult) -> Unit
    ) {
        val startMs = timing.clockMs()
        val baselineSet = baselineTexts.toSet()
        var previousTexts = emptyList<String>()
        var stableSamples = 0

        fun poll() {
            if (currentState != EngineState.RUNNING) return
            val elapsed = (timing.clockMs() - startMs).coerceAtLeast(0L)
            val nowTexts = uiDriver.getVisibleTexts()
            val fgPkg = uiDriver.getForegroundPackage(context)
            val stillInApp = fgPkg != null && app.matchesPackage(fgPkg)
            val verification = HealthAppRegistry.verifyPageLoaded(
                app = app,
                categoryKey = categoryKey,
                visibleTexts = nowTexts,
                previousTexts = previousTexts,
                requireStability = false
            )
            val changed = baselineSet.isNotEmpty() && nowTexts.isNotEmpty() &&
                (nowTexts.toSet() != baselineSet || abs(nowTexts.size - baselineTexts.size) >= 2)
            if (nowTexts.isNotEmpty() && nowTexts == previousTexts) {
                stableSamples++
            } else {
                stableSamples = 0
            }

            val minPassed = elapsed >= minWaitMs
            val sleepDetail = app == HealthAppRegistry.SupportedHealthApp.MI_FITNESS &&
                categoryKey.equals("SLEEP_SUMMARY", ignoreCase = true)
            val sleepTransitionReady = !sleepDetail ||
                ((baselineSet.isEmpty() || changed) && stableSamples >= 1)
            val verifiedLoaded = minPassed && stillInApp && verification.isLoaded && sleepTransitionReady

            if (verifiedLoaded) {
                onReady(
                    ScreenReadinessResult(
                        loaded = true,
                        screenChanged = changed,
                        elapsedMs = elapsed,
                        reason = verification.reason
                    )
                )
            } else if (elapsed >= maxWaitMs) {
                val failReason = when {
                    !stillInApp -> "${app.displayName} not in foreground (fg=$fgPkg) after ${elapsed}ms"
                    sleepDetail && verification.isLoaded && !sleepTransitionReady ->
                        "Mi Fitness sleep report did not finish transitioning/stabilizing (waited ${elapsed}ms)"
                    else -> "${verification.reason} (waited ${elapsed}ms)"
                }
                onReady(
                    ScreenReadinessResult(
                        loaded = false,
                        screenChanged = changed,
                        elapsedMs = elapsed,
                        reason = failReason
                    )
                )
            } else {
                previousTexts = nowTexts
                mainHandler.postDelayed({ poll() }, timing.readinessPollIntervalMs)
            }
        }

        mainHandler.postDelayed({ poll() }, minWaitMs.coerceAtLeast(10L).coerceAtMost(timing.readinessPollIntervalMs))
    }

    private fun markSectionUnavailableAfterWait(
        context: Context,
        app: HealthAppRegistry.SupportedHealthApp,
        categoryKey: String,
        reason: String
    ) {
        Log.w(TAG, "Section $categoryKey unavailable after >=${timing.detailMaxWaitMs}ms wait: $reason")
        categorySyncStatus[categoryKey] = "Unavailable"
        lastSyncError = reason
        notifySyncUpdated()
        val db = StrictRecordsLocalDb.getInstance(context)
        val normCat = HealthCaptureUploadManager.normalizeBackendCategory(
            if (app == HealthAppRegistry.SupportedHealthApp.SWEATCOIN) "SWEATCOIN" else "MI_FITNESS",
            categoryKey
        )
        if (app == HealthAppRegistry.SupportedHealthApp.SWEATCOIN) {
            HealthMaintenanceClient.markSweatcoinScreenUnavailable(db, db.nowDate(), normCat, reason) {}
        } else {
            HealthMaintenanceClient.markMiFitnessScreenUnavailable(db, db.nowDate(), normCat, reason) {}
        }
        mainHandler.post {
            listeners.forEach { it.onStepFailed(app, categoryKey, reason) }
        }
        currentStepIndex++
        retryCount = 0
        mainHandler.postDelayed({ executeCurrentStep(context) }, timing.stepIntervalMs)
    }

    private fun hasValidatedSleepCaptureForToday(context: Context): Boolean {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        val today = db.nowDate()
        val timezone = java.util.TimeZone.getTimeZone(db.scheduleTimezone())
        val dateFormat = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = timezone
        }
        val dir = HealthCaptureUploadManager.getEvidenceStorageDirectory(context)
        val files = dir.listFiles { f -> f.isFile && f.extension.lowercase(Locale.US) in setOf("png", "jpg", "jpeg", "webp") }
            .orEmpty()
        return files.any { image ->
            val sidecar = File(image.parentFile, "${image.nameWithoutExtension}.json")
            if (!sidecar.isFile) return@any false
            val meta = runCatching { org.json.JSONObject(sidecar.readText()) }.getOrNull() ?: return@any false
            val source = meta.optString("source_app").uppercase(Locale.US)
            val foreground = meta.optString("foreground_package")
            val category = meta.optString("category")
                .ifBlank { meta.optString("section_category") }
                .ifBlank { meta.optString("uploaded_category") }
            val captureMs = meta.optLong("captured_at_epoch_ms", image.lastModified())
            val lifecycle = HealthCaptureUploadManager.resolveLifecycleState(meta)
            source.contains("MI_FITNESS") && foreground.contains("xiaomi", ignoreCase = true) &&
                HealthCaptureUploadManager.normalizeBackendCategory("MI_FITNESS", category) == "SLEEP_SUMMARY" &&
                dateFormat.format(java.util.Date(captureMs)) == today &&
                lifecycle in setOf(
                    HealthCaptureUploadManager.EvidenceLifecycleState.ANALYZED,
                    HealthCaptureUploadManager.EvidenceLifecycleState.SYNCHRONIZED
                )
        }
    }

    /** Captures the overview and visible lower sections of the sleep report, with bounded scrolling. */
    private fun captureSleepDetailPages(
        context: Context,
        app: HealthAppRegistry.SupportedHealthApp,
        category: String,
        onComplete: (Boolean) -> Unit
    ) {
        val visitedScreens = mutableSetOf<String>()
        var capturedPages = 0
        val maxPages = 3

        fun fingerprint(texts: List<String>): String = texts
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .joinToString("|")

        fun captureVisiblePage() {
            if (currentState != EngineState.RUNNING) return
            val beforeTexts = uiDriver.getVisibleTexts()
            val before = fingerprint(beforeTexts)
            if (before.isBlank() || !visitedScreens.add(before)) {
                onComplete(capturedPages > 0)
                return
            }

            notifyStateChanged("Capturing Mi Fitness sleep details (${capturedPages + 1}/$maxPages)")
            performScreenCaptureForCategory(context, app, category) { success ->
                if (!success) {
                    onComplete(capturedPages > 0)
                    return@performScreenCaptureForCategory
                }
                capturedPages++
                if (capturedPages >= maxPages || !uiDriver.scrollForward()) {
                    onComplete(true)
                    return@performScreenCaptureForCategory
                }

                mainHandler.postDelayed({
                    if (currentState != EngineState.RUNNING) return@postDelayed
                    val afterTexts = uiDriver.getVisibleTexts()
                    val after = fingerprint(afterTexts)
                    if (after.isBlank() || after == before || after in visitedScreens) {
                        onComplete(true)
                    } else {
                        captureVisiblePage()
                    }
                }, timing.scrollSettleMs)
            }
        }

        captureVisiblePage()
    }

    private fun handleStepRetry(context: Context, categoryKey: String, reason: String) {
        val app = activeApp ?: return
        if (retryCount < MAX_RETRIES) {
            retryCount++
            Log.w(TAG, "Retrying step for $categoryKey (attempt $retryCount/$MAX_RETRIES): $reason")
            mainHandler.postDelayed({ executeCurrentStep(context) }, timing.retryDelayMs)
        } else {
            Log.e(TAG, "Step failed for $categoryKey after $MAX_RETRIES retries: $reason")
            categorySyncStatus[categoryKey] = "Failed"
            lastSyncError = reason
            notifySyncUpdated()
            mainHandler.post {
                listeners.forEach { it.onStepFailed(app, categoryKey, reason) }
            }
            currentStepIndex++
            retryCount = 0
            mainHandler.postDelayed({ executeCurrentStep(context) }, timing.stepIntervalMs)
        }
    }

    /**
     * Executes screen capture with overlay suppression, local persistence,
     * persistent queue registration, and resilient backend/Firebase upload.
     */
    fun performScreenCaptureForCategory(
        context: Context,
        app: HealthAppRegistry.SupportedHealthApp,
        category: String,
        onComplete: (Boolean) -> Unit
    ) {
        if (!captureDriver.isCaptureReady()) {
            Log.w(TAG, "HealthScreenCaptureService not running")
            categorySyncStatus[category] = "Failed"
            lastSyncError = "Screen capture service not active"
            notifySyncUpdated()
            onComplete(false)
            return
        }

        categorySyncStatus[category] = "CAPTURED"
        categoryLifecycle[category] = HealthCaptureUploadManager.EvidenceLifecycleState.CAPTURED
        notifySyncUpdated()

        captureDriver.hideOverlay {
            mainHandler.postDelayed({
                captureDriver.captureFrame("AUTO_ENGINE_$category") { file, sha256, error ->
                    mainHandler.post {
                        if (file != null && sha256 != null && file.exists()) {
                            val frameKey = "$category:$sha256"
                            if (!capturedFrameKeys.add(frameKey)) {
                                Log.i(TAG, "Skipping duplicate screenshot for $category (hash: $sha256)")
                                notifySyncUpdated()
                                onComplete(true)
                                return@post
                            }

                            capturedCategoryHashes[category] = sha256
                            val totalCount = capturedCategoryHashes.size
                            FloatingHealthAssistantController.updateCaptureCount(totalCount)

                            val fileSize = file.length()
                            totalEvidenceBytes += fileSize
                            val db = StrictRecordsLocalDb.getInstance(context)

                            val appKey = if (app == HealthAppRegistry.SupportedHealthApp.SWEATCOIN) "SWEATCOIN" else "MI_FITNESS"
                            val normCat = HealthCaptureUploadManager.normalizeBackendCategory(appKey, category)

                            categorySyncStatus[category] = "Uploading"
                            categoryLifecycle[category] = HealthCaptureUploadManager.EvidenceLifecycleState.CAPTURED
                            notifySyncUpdated()

                            val uploadLatch = CountDownLatch(1)
                            inFlightUploads.add(uploadLatch)

                            val sidecarFile = File(file.parentFile, "${file.nameWithoutExtension}.json").takeIf { it.exists() }
                            val sidecarMeta = if (sidecarFile != null) {
                                try { org.json.JSONObject(sidecarFile.readText()) } catch (_: Exception) { org.json.JSONObject() }
                            } else org.json.JSONObject()

                            val item = HealthCaptureUploadManager.CaptureItem(
                                file = file,
                                jsonFile = sidecarFile,
                                meta = sidecarMeta,
                                sourceApp = appKey,
                                category = normCat,
                                timestamp = System.currentTimeMillis(),
                                isUploaded = false,
                                sha256 = sha256,
                                foregroundPackage = app.primaryPackage
                            )

                            val baseUploadedBytes = uploadedEvidenceBytes
                            var lastByteDelta = 0L
                            backgroundExecutor.execute {
                                val outcome = HealthCaptureUploadManager.uploadSingleCaptureSync(
                                    context = context,
                                    db = db,
                                    item = item,
                                    targetApp = appKey,
                                    category = normCat,
                                    enqueueOnFailure = true,
                                    onByteProgress = { sent, total ->
                                        val frac = if (total > 0L) sent.toDouble() / total.toDouble() else 0.0
                                        val delta = (fileSize * frac).toLong().coerceIn(0L, fileSize)
                                        if (delta > lastByteDelta) {
                                            lastByteDelta = delta
                                            uploadedEvidenceBytes = (baseUploadedBytes + delta).coerceAtMost(totalEvidenceBytes)
                                            notifySyncUpdated()
                                        }
                                    }
                                )
                                mainHandler.post {
                                    if (outcome.success && outcome.acknowledged) {
                                        categorySyncStatus[category] = "UPLOADED"
                                        categoryLifecycle[category] = HealthCaptureUploadManager.EvidenceLifecycleState.UPLOADED
                                        if (outcome.receiptId.isNotBlank()) {
                                            lastReceiptId = outcome.receiptId
                                            categoryReceiptIds[category] = outcome.receiptId
                                        }
                                        uploadedCount++
                                        uploadedEvidenceBytes = (baseUploadedBytes + fileSize).coerceAtMost(totalEvidenceBytes)
                                        lastSyncError = null
                                        Log.i(TAG, "$appKey $normCat upload acknowledged (receipt=${outcome.receiptId})")
                                    } else {
                                        categorySyncStatus[category] = "Failed"
                                        categoryLifecycle[category] = HealthCaptureUploadManager.EvidenceLifecycleState.CAPTURED
                                        lastSyncError = outcome.error ?: "Upload failed"
                                        Log.w(TAG, "$appKey $normCat upload failed: $lastSyncError")
                                    }
                                    notifySyncUpdated()
                                }
                                uploadLatch.countDown()
                            }

                            listeners.forEach { it.onPageCaptured(app, category, totalCount, file) }
                            onComplete(true)
                        } else {
                            Log.w(TAG, "Capture failed for $category: $error")
                            categorySyncStatus[category] = "Failed"
                            lastSyncError = error ?: "Capture failed"
                            notifySyncUpdated()
                            onComplete(false)
                        }
                    }
                }
            }, timing.hideSettleMs)
        }
    }

    /**
     * Waits for any in-flight screenshot uploads and submits daily report compilation + Gemma analysis.
     */
    private fun triggerAutomaticGemmaAnalysis(
        context: Context,
        app: HealthAppRegistry.SupportedHealthApp
    ) {
        val db = StrictRecordsLocalDb.getInstance(context)
        val date = db.nowDate()
        gemmaStatus = "Analyzing"
        notifyStateChanged("Waiting for uploads before Gemma analysis...")

        backgroundExecutor.execute {
            for (latch in inFlightUploads) {
                try {
                    latch.await(15, TimeUnit.SECONDS)
                } catch (_: Exception) {}
            }
            inFlightUploads.clear()

            if (uploadedCount == 0) {
                mainHandler.post {
                    val sleepAlreadyVerified = alreadyCollectedCategories.contains("SLEEP_SUMMARY")
                    gemmaStatus = if (sleepAlreadyVerified && capturedCategoryHashes.isEmpty()) "Reused" else "Pending"
                    navigationStatus = if (sleepAlreadyVerified && capturedCategoryHashes.isEmpty()) {
                        "Sleep already verified today · no duplicate upload"
                    } else {
                        "Captured locally · Upload pending"
                    }
                    notifyStateChanged(navigationStatus)
                    notifySyncUpdated()
                }
                return@execute
            }

            val appKey = if (app == HealthAppRegistry.SupportedHealthApp.SWEATCOIN) "SWEATCOIN" else "MI_FITNESS"
            val handleResult: (org.json.JSONObject) -> Unit = { res ->
                val success = res.optBoolean("success", false)
                val gemmaStr = res.optString("gemma_status", "")
                val analyzed = res.optBoolean("analyzed", false) ||
                    gemmaStr.equals("COMPLETED", ignoreCase = true) ||
                    gemmaStr.equals("Complete", ignoreCase = true)
                val synchronized = res.optBoolean("synchronized", false) || (success && analyzed)

                if (success) {
                    HealthCaptureUploadManager.markAppCapturesFromReportResponse(context, appKey, res)
                }

                mainHandler.post {
                    if (success && synchronized) {
                        for ((cat, state) in categoryLifecycle) {
                            if (state == HealthCaptureUploadManager.EvidenceLifecycleState.UPLOADED ||
                                state == HealthCaptureUploadManager.EvidenceLifecycleState.ANALYZED) {
                                categoryLifecycle[cat] = HealthCaptureUploadManager.EvidenceLifecycleState.SYNCHRONIZED
                                categorySyncStatus[cat] = "SYNCHRONIZED"
                            }
                        }
                        gemmaStatus = "Complete"
                        navigationStatus = "SYNCHRONIZED ✓"
                        notifyStateChanged("Report: SYNCHRONIZED ✓")
                        Toast.makeText(context, "${app.displayName} Report analyzed and synchronized!", Toast.LENGTH_LONG).show()
                    } else if (success && analyzed) {
                        for ((cat, state) in categoryLifecycle) {
                            if (state == HealthCaptureUploadManager.EvidenceLifecycleState.UPLOADED) {
                                categoryLifecycle[cat] = HealthCaptureUploadManager.EvidenceLifecycleState.ANALYZED
                                categorySyncStatus[cat] = "ANALYZED"
                            }
                        }
                        gemmaStatus = "Analyzed"
                        navigationStatus = "ANALYZED · Sync pending"
                        notifyStateChanged(navigationStatus)
                    } else if (success) {
                        gemmaStatus = "Pending"
                        navigationStatus = "UPLOADED · Analysis pending"
                        notifyStateChanged(navigationStatus)
                    } else {
                        val err = res.optString("error", "Gemma analysis pending")
                        gemmaStatus = if (res.optBoolean("offline", false)) "Queued Offline" else "Failed"
                        lastSyncError = err
                        notifyStateChanged("${app.displayName} analysis: $err")
                    }
                    notifySyncUpdated()
                }
            }

            if (app == HealthAppRegistry.SupportedHealthApp.SWEATCOIN) {
                HealthMaintenanceClient.submitSweatcoinDailyReport(db, date, handleResult)
            } else {
                HealthMaintenanceClient.submitMiFitnessDailyReport(db, date, handleResult)
            }
        }
    }

    /**
     * Traverses accessibility node tree to find node matching target keywords.
     */
    private fun findNodeByKeywords(node: AccessibilityNodeInfo, keywords: List<String>): AccessibilityNodeInfo? {
        val text = node.text?.toString()?.lowercase(Locale.ROOT) ?: ""
        val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT) ?: ""

        for (kw in keywords) {
            val k = kw.lowercase(Locale.ROOT)
            if (text.contains(k) || desc.contains(k)) {
                return node
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findNodeByKeywords(child, keywords)
            if (match != null) return match
        }
        return null
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findScrollableNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var curr: AccessibilityNodeInfo? = node
        while (curr != null) {
            if (curr.isClickable) {
                return curr.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            curr = curr.parent
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }
}
