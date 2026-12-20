@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Health Evidence Navigation State Machine.
 *
 * Implements deterministic default workflows:
 * 1. Mi Fitness: Health overview -> Lower metrics -> Steps -> Calories -> Sleep -> Heart rate -> Workouts -> BP -> Stress -> Complete.
 * 2. Sweatcoin: Home -> My Stats & Verified Steps -> Locate Balance -> Wait for Minting -> Earnings/Balance -> Transactions -> Complete.
 *
 * Enforces STRICT READ-ONLY navigation policy, awaits real uploads/reports, and triggers Gemma visual recovery when stuck.
 */
object HealthEvidenceNavigationStateMachine {

    private const val TAG = "HealthNavEngine"
    const val MIN_SCREEN_LOAD_WAIT_MS: Long = HealthNavigationPolicy.MIN_SCREEN_LOAD_WAIT_MS
    private val mainHandler = Handler(Looper.getMainLooper())
    private val syncExecutor = Executors.newSingleThreadExecutor()

    /**
     * Testable accessibility UI driver for simulation and real device execution.
     */
    interface NavUiDriver {
        fun isAccessibilityConnected(): Boolean
        fun isAccessibilityEnabledInSettings(context: Context): Boolean = isAccessibilityConnected()
        fun getForegroundPackage(context: Context): String
        fun launchApp(context: Context, app: HealthNavigationPolicy.RegisteredHealthApp)
        fun getVisibleTexts(): List<String>
        fun clickNodeByText(
            query: String,
            actionType: HealthNavigationPolicy.ReadOnlyActionType,
            exact: Boolean = false
        ): Boolean
        fun scrollForward(): Boolean
        fun performBack(): Boolean
    }

    /**
     * Testable capture driver for simulation and MediaProjection execution.
     */
    interface NavCaptureDriver {
        fun isCaptureReady(): Boolean
        fun hideOverlay()
        fun showOverlay(context: Context, db: StrictRecordsLocalDb)
        fun captureFrame(sourceTrigger: String, onSaved: (File?, String?, String?) -> Unit)
    }

    data class NavTiming(
        val stepDelayMs: Long = 400L,
        val clickSettleMs: Long = 900L,
        val scrollSettleMs: Long = 750L,
        val backSettleMs: Long = 750L,
        val mintingPollMs: Long = 1000L,
        val maxMintingWaits: Int = 15,
        val retryDelayMs: Long = 600L,
        val launchPollMs: Long = 500L,
        val maxLaunchPolls: Int = 30,
        val captureHideDelayMs: Long = 180L,
        val screenLoadTimeoutMs: Long = MIN_SCREEN_LOAD_WAIT_MS,
        val clockMs: () -> Long = { System.currentTimeMillis() }
    )

    private val defaultUiDriver = object : NavUiDriver {
        override fun isAccessibilityConnected(): Boolean = StrictAccessibilityService.activeInstance != null

        override fun isAccessibilityEnabledInSettings(context: Context): Boolean =
            HealthNavigationPolicy.isStrictAccessibilityEnabledInSettings(context)

        override fun getForegroundPackage(context: Context): String =
            FloatingHealthAssistantController.getForegroundAppPackage(context)

        override fun launchApp(context: Context, app: HealthNavigationPolicy.RegisteredHealthApp) {
            val mapped = when (app) {
                HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS -> HealthAppRegistry.SupportedHealthApp.MI_FITNESS
                HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN -> HealthAppRegistry.SupportedHealthApp.SWEATCOIN
            }
            HealthAppRegistry.launchApp(context, mapped)
        }

        override fun getVisibleTexts(): List<String> =
            StrictAccessibilityService.activeInstance?.getAllVisibleTexts() ?: emptyList()

        override fun clickNodeByText(
            query: String,
            actionType: HealthNavigationPolicy.ReadOnlyActionType,
            exact: Boolean
        ): Boolean {
            val service = StrictAccessibilityService.activeInstance ?: return false
            val node = service.safeFindNodeByText(query, exact = exact) ?: return false
            return service.performSafeClick(node, actionType)
        }

        override fun scrollForward(): Boolean =
            StrictAccessibilityService.activeInstance?.performSafeScrollDown() ?: false

        override fun performBack(): Boolean =
            StrictAccessibilityService.activeInstance?.performSafeBack() ?: false
    }

    private val defaultCaptureDriver = object : NavCaptureDriver {
        override fun isCaptureReady(): Boolean = HealthScreenCaptureService.activeInstance != null
        override fun hideOverlay() = FloatingHealthAssistantController.hide()
        override fun showOverlay(context: Context, db: StrictRecordsLocalDb) =
            FloatingHealthAssistantController.show(context, db)
        override fun captureFrame(sourceTrigger: String, onSaved: (File?, String?, String?) -> Unit) {
            val service = HealthScreenCaptureService.activeInstance
            if (service == null) {
                onSaved(null, null, "Screen capture service not active")
                return
            }
            service.captureCurrentFrame(sourceTrigger, onSaved)
        }
    }

    @Volatile private var uiDriver: NavUiDriver = defaultUiDriver
    @Volatile private var captureDriver: NavCaptureDriver = defaultCaptureDriver
    @Volatile private var timing: NavTiming = NavTiming()
    private val inFlightUploadLatches = CopyOnWriteArrayList<CountDownLatch>()
    private var mintingWaitCount = 0
    private var launchPollCount = 0
    private var stepWaitStartedAtMs = 0L

    internal fun setTestHooks(
        ui: NavUiDriver? = null,
        capture: NavCaptureDriver? = null,
        navTiming: NavTiming? = null
    ) {
        uiDriver = ui ?: defaultUiDriver
        captureDriver = capture ?: defaultCaptureDriver
        timing = navTiming ?: NavTiming()
    }

    internal fun getCapturedItemsSnapshot(): List<CapturedEvidenceItem> = capturedItems.toList()
    internal fun getNavigationHistorySnapshot(): List<String> = navigationHistory.toList()

    const val PROFILE_MIFITNESS = "MIFITNESS_DEFAULT_NAV_V1"
    const val PROFILE_SWEATCOIN = "SWEATCOIN_DEFAULT_NAV_V1"

    enum class EvidenceSyncState {
        CAPTURED,
        UPLOADED,
        ANALYZED,
        SYNCHRONIZED,
        FAILED
    }

    enum class MiFitnessStep {
        MIFITNESS_LAUNCH,
        HEALTH_TAB_VERIFIED,
        CAPTURE_HEALTH_OVERVIEW,
        SCROLL_HEALTH_DASHBOARD,
        CAPTURE_LOWER_METRICS,
        OPEN_STEPS_IF_AVAILABLE,
        CAPTURE_STEPS_RESULT,
        RETURN_TO_HEALTH_AFTER_STEPS,
        OPEN_CALORIES_IF_AVAILABLE,
        CAPTURE_CALORIES_RESULT,
        RETURN_TO_HEALTH_AFTER_CALORIES,
        OPEN_SLEEP_IF_AVAILABLE,
        CAPTURE_SLEEP_RESULT,
        RETURN_TO_HEALTH_AFTER_SLEEP,
        OPEN_HEART_RATE_IF_AVAILABLE,
        CAPTURE_HEART_RATE_RESULT,
        RETURN_TO_HEALTH_AFTER_HEART_RATE,
        OPEN_WORKOUTS_IF_AVAILABLE,
        CAPTURE_WORKOUT_HISTORY,
        RETURN_TO_HEALTH_AFTER_WORKOUTS,
        OPEN_BLOOD_PRESSURE_IF_AVAILABLE,
        CAPTURE_OR_RECORD_UNAVAILABLE_BP,
        RETURN_TO_HEALTH_AFTER_BP,
        OPEN_STRESS_IF_AVAILABLE,
        CAPTURE_STRESS_RESULT,
        RETURN_TO_HEALTH_AFTER_STRESS,
        CHECK_REMAINING_METRICS,
        MIFITNESS_COLLECTION_COMPLETE
    }

    enum class SweatcoinStep {
        SWEATCOIN_LAUNCH,
        HOME_VERIFIED,
        CAPTURE_MY_STATS,
        CAPTURE_DAILY_GOAL,
        CAPTURE_VISIBLE_ACTIVITY,
        LOCATE_ACCOUNT_BALANCE,
        OPEN_BALANCE_PAGE,
        WAIT_FOR_MINTING,
        VERIFY_BALANCE_PAGE,
        CAPTURE_BALANCE,
        CAPTURE_SPEND_AND_BONUSES,
        CAPTURE_TODAY_TRANSACTIONS,
        SCROLL_IF_MORE_TRANSACTIONS,
        SWEATCOIN_COLLECTION_COMPLETE
    }

    data class CapturedEvidenceItem(
        val captureId: String,
        val app: HealthNavigationPolicy.RegisteredHealthApp,
        val step: String,
        val category: String,
        val sha256: String,
        val filePath: String,
        val timestamp: Long,
        val displayedDate: String?,
        val gemmaAssisted: Boolean = false,
        val extractedData: Map<String, String> = emptyMap(),
        @Volatile var syncState: EvidenceSyncState = EvidenceSyncState.CAPTURED
    )

    @Volatile var isRunning: Boolean = false
        private set

    @Volatile var currentApp: HealthNavigationPolicy.RegisteredHealthApp? = null
        private set

    @Volatile var currentMiStep: MiFitnessStep = MiFitnessStep.MIFITNESS_LAUNCH
        private set

    @Volatile var currentSweatStep: SweatcoinStep = SweatcoinStep.SWEATCOIN_LAUNCH
        private set

    private var retryCount = 0
    private val navigationHistory = mutableListOf<String>()
    private val capturedItems = mutableListOf<CapturedEvidenceItem>()
    private val capturedHashes = mutableSetOf<String>()

    fun getEvidenceLifecycleSummary(): Map<EvidenceSyncState, Int> =
        capturedItems.groupingBy { it.syncState }.eachCount()

    // Listeners for UI state updates
    var onStepChangedListener: ((String, String) -> Unit)? = null
    var onCompletedListener: ((HealthNavigationPolicy.RegisteredHealthApp, List<CapturedEvidenceItem>) -> Unit)? = null
    var onErrorListener: ((String) -> Unit)? = null

    fun reset() {
        mainHandler.removeCallbacksAndMessages(null)
        isRunning = false
        currentApp = null
        currentMiStep = MiFitnessStep.MIFITNESS_LAUNCH
        currentSweatStep = SweatcoinStep.SWEATCOIN_LAUNCH
        retryCount = 0
        mintingWaitCount = 0
        launchPollCount = 0
        stepWaitStartedAtMs = 0L
        navigationHistory.clear()
        capturedItems.clear()
        capturedHashes.clear()
        inFlightUploadLatches.clear()
    }

    /**
     * Starts the automated evidence collection based on the detected foreground application
     * or an explicit [preferredApp] (auto-launching if not currently foregrounded).
     */
    fun startWorkflow(
        context: Context,
        db: StrictRecordsLocalDb,
        preferredApp: HealthNavigationPolicy.RegisteredHealthApp? = null
    ) {
        if (isRunning) {
            Log.w(TAG, "Navigation workflow is already active.")
            return
        }

        val fgPkg = uiDriver.getForegroundPackage(context)
        val detected = HealthNavigationPolicy.RegisteredHealthApp.fromPackage(fgPkg)
        val app = detected ?: preferredApp

        if (app == null) {
            Toast.makeText(context, "Please open Mi Fitness or Sweatcoin to begin health evidence collection.", Toast.LENGTH_LONG).show()
            onErrorListener?.invoke("Please open Mi Fitness or Sweatcoin to begin collection.")
            return
        }

        val gate = HealthNavigationPolicy.evaluateNavigationGate(
            accessibilityEnabledInSettings = uiDriver.isAccessibilityEnabledInSettings(context),
            accessibilityServiceConnected = uiDriver.isAccessibilityConnected(),
            mediaProjectionActive = captureDriver.isCaptureReady()
        )
        if (!gate.canStartAutomation) {
            Toast.makeText(context, "${gate.blockingTitle}: ${gate.blockingMessage}", Toast.LENGTH_LONG).show()
            onErrorListener?.invoke(gate.blockingMessage)
            if (!gate.mediaProjectionActive && gate.accessibilityEnabledInSettings && gate.accessibilityServiceConnected) {
                context.startActivity(Intent(context, HealthScreenCaptureActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
            return
        }

        reset()
        isRunning = true
        currentApp = app
        stepWaitStartedAtMs = timing.clockMs()
        Log.i(TAG, "Starting deterministic health navigation for ${app.name} (fg: $fgPkg)")

        if (detected == null) {
            uiDriver.launchApp(context, app)
            mainHandler.postDelayed({ waitForForegroundThenBegin(context, db, app) }, timing.launchPollMs)
            return
        }

        beginAppStep(context, db, app)
    }

    private fun waitForForegroundThenBegin(
        context: Context,
        db: StrictRecordsLocalDb,
        app: HealthNavigationPolicy.RegisteredHealthApp
    ) {
        if (!isRunning) return
        val fgPkg = uiDriver.getForegroundPackage(context)
        val fgApp = HealthNavigationPolicy.RegisteredHealthApp.fromPackage(fgPkg)
        if (fgApp == app) {
            stepWaitStartedAtMs = 0L
            beginAppStep(context, db, app)
            return
        }
        val elapsed = if (stepWaitStartedAtMs > 0L) timing.clockMs() - stepWaitStartedAtMs else 0L
        if (launchPollCount < timing.maxLaunchPolls || elapsed < timing.screenLoadTimeoutMs) {
            launchPollCount++
            mainHandler.postDelayed({ waitForForegroundThenBegin(context, db, app) }, timing.launchPollMs)
        } else {
            stopWorkflow("Timed out after ${elapsed}ms waiting for ${app.name} to open (fg=$fgPkg)")
        }
    }

    private fun beginAppStep(
        context: Context,
        db: StrictRecordsLocalDb,
        app: HealthNavigationPolicy.RegisteredHealthApp
    ) {
        when (app) {
            HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS -> {
                currentMiStep = MiFitnessStep.MIFITNESS_LAUNCH
                executeMiFitnessStep(context, db)
            }
            HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN -> {
                currentSweatStep = SweatcoinStep.SWEATCOIN_LAUNCH
                executeSweatcoinStep(context, db)
            }
        }
    }

    fun stopWorkflow(reason: String = "User stopped") {
        if (!isRunning) return
        isRunning = false
        Log.i(TAG, "Health navigation workflow stopped: $reason")
        onErrorListener?.invoke(reason)
    }

    // ────────────────────────────────────────────────────────────────
    // PHASE 2: MI FITNESS DETERMINISTIC NAVIGATION
    // ────────────────────────────────────────────────────────────────

    private fun executeMiFitnessStep(context: Context, db: StrictRecordsLocalDb) {
        if (!isRunning) return
        if (!uiDriver.isAccessibilityConnected()) return handleFailure(context, db, "Accessibility service disconnected")

        val stepName = currentMiStep.name
        navigationHistory.add(stepName)
        onStepChangedListener?.invoke("MI_FITNESS", stepName)
        Log.d(TAG, "MiFitness step: $stepName")

        when (currentMiStep) {
            MiFitnessStep.MIFITNESS_LAUNCH,
            MiFitnessStep.HEALTH_TAB_VERIFIED -> {
                if (stepWaitStartedAtMs == 0L) stepWaitStartedAtMs = timing.clockMs()
                val texts = uiDriver.getVisibleTexts()
                val hasHealth = texts.any {
                    it.equals("Health", ignoreCase = true) ||
                        it.equals("Steps", ignoreCase = true) ||
                        it.equals("Calories", ignoreCase = true)
                }
                if (hasHealth) {
                    stepWaitStartedAtMs = 0L
                    uiDriver.clickNodeByText("Health", HealthNavigationPolicy.ReadOnlyActionType.OPEN_READ_ONLY_TAB)
                    advanceMiStep(context, db, MiFitnessStep.CAPTURE_HEALTH_OVERVIEW, delayMs = timing.scrollSettleMs)
                } else {
                    val elapsed = timing.clockMs() - stepWaitStartedAtMs
                    if (elapsed < timing.screenLoadTimeoutMs) {
                        mainHandler.postDelayed({ executeMiFitnessStep(context, db) }, timing.launchPollMs)
                    } else {
                        stepWaitStartedAtMs = 0L
                        handleFailure(context, db, "Health tab not visible in Mi Fitness after ${elapsed}ms")
                    }
                }
            }

            MiFitnessStep.CAPTURE_HEALTH_OVERVIEW -> {
                captureEvidence(context, db, "DAILY_OVERVIEW", "Mi Fitness Health Overview") { success ->
                    if (success) {
                        advanceMiStep(context, db, MiFitnessStep.SCROLL_HEALTH_DASHBOARD, delayMs = timing.stepDelayMs)
                    } else {
                        handleFailure(context, db, "Failed to capture Health Overview")
                    }
                }
            }

            MiFitnessStep.SCROLL_HEALTH_DASHBOARD -> {
                val scrolled = uiDriver.scrollForward()
                if (scrolled) {
                    advanceMiStep(context, db, MiFitnessStep.CAPTURE_LOWER_METRICS, delayMs = timing.scrollSettleMs)
                } else {
                    advanceMiStep(context, db, MiFitnessStep.OPEN_STEPS_IF_AVAILABLE, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.CAPTURE_LOWER_METRICS -> {
                captureEvidence(context, db, "TOTAL_CALORIES", "Mi Fitness Lower Metrics & Calories") { success ->
                    if (success) {
                        advanceMiStep(context, db, MiFitnessStep.OPEN_STEPS_IF_AVAILABLE, delayMs = timing.stepDelayMs)
                    } else {
                        handleFailure(context, db, "Failed to capture lower metrics")
                    }
                }
            }

            MiFitnessStep.OPEN_STEPS_IF_AVAILABLE -> {
                if (uiDriver.clickNodeByText("Steps", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS)) {
                    advanceMiStep(context, db, MiFitnessStep.CAPTURE_STEPS_RESULT, delayMs = timing.clickSettleMs)
                } else {
                    advanceMiStep(context, db, MiFitnessStep.OPEN_CALORIES_IF_AVAILABLE, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.CAPTURE_STEPS_RESULT -> {
                captureEvidence(context, db, "STEPS", "Mi Fitness Daily Steps") {
                    advanceMiStep(context, db, MiFitnessStep.RETURN_TO_HEALTH_AFTER_STEPS, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.RETURN_TO_HEALTH_AFTER_STEPS -> {
                uiDriver.performBack()
                advanceMiStep(context, db, MiFitnessStep.OPEN_CALORIES_IF_AVAILABLE, delayMs = timing.backSettleMs)
            }

            MiFitnessStep.OPEN_CALORIES_IF_AVAILABLE -> {
                val opened = uiDriver.clickNodeByText("Calories", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS) ||
                    uiDriver.clickNodeByText("Active calories", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS)
                if (opened) {
                    advanceMiStep(context, db, MiFitnessStep.CAPTURE_CALORIES_RESULT, delayMs = timing.clickSettleMs)
                } else {
                    advanceMiStep(context, db, MiFitnessStep.OPEN_SLEEP_IF_AVAILABLE, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.CAPTURE_CALORIES_RESULT -> {
                captureEvidence(context, db, "ACTIVE_CALORIES", "Mi Fitness Active & Total Calories") {
                    advanceMiStep(context, db, MiFitnessStep.RETURN_TO_HEALTH_AFTER_CALORIES, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.RETURN_TO_HEALTH_AFTER_CALORIES -> {
                uiDriver.performBack()
                advanceMiStep(context, db, MiFitnessStep.OPEN_SLEEP_IF_AVAILABLE, delayMs = timing.backSettleMs)
            }

            MiFitnessStep.OPEN_SLEEP_IF_AVAILABLE -> {
                if (uiDriver.clickNodeByText("Sleep", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS)) {
                    advanceMiStep(context, db, MiFitnessStep.CAPTURE_SLEEP_RESULT, delayMs = timing.clickSettleMs)
                } else {
                    advanceMiStep(context, db, MiFitnessStep.OPEN_HEART_RATE_IF_AVAILABLE, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.CAPTURE_SLEEP_RESULT -> {
                if (stepWaitStartedAtMs == 0L) stepWaitStartedAtMs = timing.clockMs()
                val texts = uiDriver.getVisibleTexts()
                val isSleepScreen = texts.any { it.contains("Sleep", ignoreCase = true) || it.contains("Deep", ignoreCase = true) }
                if (isSleepScreen) {
                    stepWaitStartedAtMs = 0L
                    captureEvidence(context, db, "SLEEP_SUMMARY", "Mi Fitness Sleep Detail") {
                        advanceMiStep(context, db, MiFitnessStep.RETURN_TO_HEALTH_AFTER_SLEEP, delayMs = timing.stepDelayMs)
                    }
                } else {
                    val elapsed = timing.clockMs() - stepWaitStartedAtMs
                    if (elapsed < timing.screenLoadTimeoutMs) {
                        mainHandler.postDelayed({ executeMiFitnessStep(context, db) }, timing.launchPollMs)
                    } else {
                        stepWaitStartedAtMs = 0L
                        handleFailure(context, db, "Sleep detail screen did not open after ${elapsed}ms")
                    }
                }
            }

            MiFitnessStep.RETURN_TO_HEALTH_AFTER_SLEEP -> {
                uiDriver.performBack()
                advanceMiStep(context, db, MiFitnessStep.OPEN_HEART_RATE_IF_AVAILABLE, delayMs = timing.backSettleMs)
            }

            MiFitnessStep.OPEN_HEART_RATE_IF_AVAILABLE -> {
                val opened = uiDriver.clickNodeByText("Heart rate", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS) ||
                    uiDriver.clickNodeByText("BPM", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS)
                if (opened) {
                    advanceMiStep(context, db, MiFitnessStep.CAPTURE_HEART_RATE_RESULT, delayMs = timing.clickSettleMs)
                } else {
                    advanceMiStep(context, db, MiFitnessStep.OPEN_WORKOUTS_IF_AVAILABLE, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.CAPTURE_HEART_RATE_RESULT -> {
                captureEvidence(context, db, "HEART_RATE", "Mi Fitness Heart Rate") {
                    val scrolled = uiDriver.scrollForward()
                    if (scrolled) {
                        mainHandler.postDelayed({
                            captureEvidence(context, db, "RESTING_HEART_RATE", "Mi Fitness Resting Heart Rate") {
                                advanceMiStep(context, db, MiFitnessStep.RETURN_TO_HEALTH_AFTER_HEART_RATE, delayMs = timing.stepDelayMs)
                            }
                        }, timing.scrollSettleMs)
                    } else {
                        advanceMiStep(context, db, MiFitnessStep.RETURN_TO_HEALTH_AFTER_HEART_RATE, delayMs = timing.stepDelayMs)
                    }
                }
            }

            MiFitnessStep.RETURN_TO_HEALTH_AFTER_HEART_RATE -> {
                uiDriver.performBack()
                advanceMiStep(context, db, MiFitnessStep.OPEN_WORKOUTS_IF_AVAILABLE, delayMs = timing.backSettleMs)
            }

            MiFitnessStep.OPEN_WORKOUTS_IF_AVAILABLE -> {
                val opened = uiDriver.clickNodeByText("Workout", HealthNavigationPolicy.ReadOnlyActionType.OPEN_READ_ONLY_TAB) ||
                    uiDriver.clickNodeByText("Workouts", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS) ||
                    uiDriver.clickNodeByText("Workout history", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS) ||
                    uiDriver.clickNodeByText("Exercise", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS)
                if (opened) {
                    advanceMiStep(context, db, MiFitnessStep.CAPTURE_WORKOUT_HISTORY, delayMs = timing.clickSettleMs)
                } else {
                    advanceMiStep(context, db, MiFitnessStep.OPEN_BLOOD_PRESSURE_IF_AVAILABLE, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.CAPTURE_WORKOUT_HISTORY -> {
                captureEvidence(context, db, "EXERCISE_HISTORY", "Mi Fitness Workout History") {
                    advanceMiStep(context, db, MiFitnessStep.RETURN_TO_HEALTH_AFTER_WORKOUTS, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.RETURN_TO_HEALTH_AFTER_WORKOUTS -> {
                // Return to Health tab (if tab switched) or navigate back
                val healthSelected = uiDriver.clickNodeByText("Health", HealthNavigationPolicy.ReadOnlyActionType.OPEN_READ_ONLY_TAB)
                if (!healthSelected) {
                    uiDriver.performBack()
                }
                advanceMiStep(context, db, MiFitnessStep.OPEN_BLOOD_PRESSURE_IF_AVAILABLE, delayMs = timing.backSettleMs)
            }

            MiFitnessStep.OPEN_BLOOD_PRESSURE_IF_AVAILABLE -> {
                if (uiDriver.clickNodeByText("Blood pressure", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS)) {
                    advanceMiStep(context, db, MiFitnessStep.CAPTURE_OR_RECORD_UNAVAILABLE_BP, delayMs = timing.clickSettleMs)
                } else {
                    advanceMiStep(context, db, MiFitnessStep.OPEN_STRESS_IF_AVAILABLE, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.CAPTURE_OR_RECORD_UNAVAILABLE_BP -> {
                val texts = uiDriver.getVisibleTexts()
                val isCrash = texts.any { it.contains("exceptionView", ignoreCase = true) || it.contains("runtimeError", ignoreCase = true) }
                if (isCrash) {
                    Log.w(TAG, "Mi Fitness Blood Pressure view hit runtimeError; returning safely.")
                    HealthMaintenanceClient.markMiFitnessScreenUnavailable(db, db.nowDate(), "RESTING_HEART_RATE", "Blood pressure view runtimeError") {}
                    advanceMiStep(context, db, MiFitnessStep.RETURN_TO_HEALTH_AFTER_BP, delayMs = timing.stepDelayMs)
                } else {
                    captureEvidence(context, db, "DAILY_OVERVIEW", "Mi Fitness BP Detail") {
                        advanceMiStep(context, db, MiFitnessStep.RETURN_TO_HEALTH_AFTER_BP, delayMs = timing.stepDelayMs)
                    }
                }
            }

            MiFitnessStep.RETURN_TO_HEALTH_AFTER_BP -> {
                uiDriver.performBack()
                advanceMiStep(context, db, MiFitnessStep.OPEN_STRESS_IF_AVAILABLE, delayMs = timing.backSettleMs)
            }

            MiFitnessStep.OPEN_STRESS_IF_AVAILABLE -> {
                if (uiDriver.clickNodeByText("Stress", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS)) {
                    advanceMiStep(context, db, MiFitnessStep.CAPTURE_STRESS_RESULT, delayMs = timing.clickSettleMs)
                } else {
                    advanceMiStep(context, db, MiFitnessStep.CHECK_REMAINING_METRICS, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.CAPTURE_STRESS_RESULT -> {
                captureEvidence(context, db, "TOTAL_CALORIES", "Mi Fitness Stress / Lower Detail") {
                    advanceMiStep(context, db, MiFitnessStep.RETURN_TO_HEALTH_AFTER_STRESS, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.RETURN_TO_HEALTH_AFTER_STRESS -> {
                uiDriver.performBack()
                advanceMiStep(context, db, MiFitnessStep.CHECK_REMAINING_METRICS, delayMs = timing.backSettleMs)
            }

            MiFitnessStep.CHECK_REMAINING_METRICS -> {
                if (uiDriver.clickNodeByText("Vitality score", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS)) {
                    mainHandler.postDelayed({
                        captureEvidence(context, db, "ACTIVE_CALORIES", "Mi Fitness Vitality Score") {
                            uiDriver.performBack()
                            advanceMiStep(context, db, MiFitnessStep.MIFITNESS_COLLECTION_COMPLETE, delayMs = timing.backSettleMs)
                        }
                    }, timing.clickSettleMs)
                } else {
                    advanceMiStep(context, db, MiFitnessStep.MIFITNESS_COLLECTION_COMPLETE, delayMs = timing.stepDelayMs)
                }
            }

            MiFitnessStep.MIFITNESS_COLLECTION_COMPLETE -> {
                finalizeCollection(context, db, HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS)
            }
        }
    }

    private fun advanceMiStep(context: Context, db: StrictRecordsLocalDb, next: MiFitnessStep, delayMs: Long = timing.stepDelayMs) {
        retryCount = 0
        currentMiStep = next
        mainHandler.postDelayed({
            executeMiFitnessStep(context, db)
        }, delayMs)
    }

    // ────────────────────────────────────────────────────────────────
    // PHASE 3: SWEATCOIN DETERMINISTIC NAVIGATION
    // ────────────────────────────────────────────────────────────────

    private fun executeSweatcoinStep(context: Context, db: StrictRecordsLocalDb) {
        if (!isRunning) return
        if (!uiDriver.isAccessibilityConnected()) return handleFailure(context, db, "Accessibility service disconnected")

        val stepName = currentSweatStep.name
        navigationHistory.add(stepName)
        onStepChangedListener?.invoke("SWEATCOIN", stepName)
        Log.d(TAG, "Sweatcoin step: $stepName")

        when (currentSweatStep) {
            SweatcoinStep.SWEATCOIN_LAUNCH,
            SweatcoinStep.HOME_VERIFIED -> {
                if (stepWaitStartedAtMs == 0L) stepWaitStartedAtMs = timing.clockMs()
                val texts = uiDriver.getVisibleTexts()
                val hasHome = texts.any {
                    it.equals("Home", ignoreCase = true) ||
                        it.contains("My Stats", ignoreCase = true) ||
                        it.contains("Steps", ignoreCase = true) ||
                        it.contains("Daily boost", ignoreCase = true) ||
                        it.contains("Sweatcoin", ignoreCase = true) ||
                        it.contains("Balance", ignoreCase = true)
                }
                if (hasHome) {
                    stepWaitStartedAtMs = 0L
                    advanceSweatStep(context, db, SweatcoinStep.CAPTURE_MY_STATS, delayMs = timing.stepDelayMs)
                } else {
                    val elapsed = timing.clockMs() - stepWaitStartedAtMs
                    if (elapsed < timing.screenLoadTimeoutMs) {
                        mainHandler.postDelayed({ executeSweatcoinStep(context, db) }, timing.launchPollMs)
                    } else {
                        stepWaitStartedAtMs = 0L
                        handleFailure(context, db, "Sweatcoin Home not visible after ${elapsed}ms")
                    }
                }
            }

            SweatcoinStep.CAPTURE_MY_STATS,
            SweatcoinStep.CAPTURE_DAILY_GOAL -> {
                captureEvidence(context, db, "DAILY_OVERVIEW", "Sweatcoin Home Overview") { success ->
                    if (success) {
                        advanceSweatStep(context, db, SweatcoinStep.CAPTURE_VISIBLE_ACTIVITY, delayMs = timing.stepDelayMs)
                    } else {
                        handleFailure(context, db, "Failed to capture Sweatcoin Home")
                    }
                }
            }

            SweatcoinStep.CAPTURE_VISIBLE_ACTIVITY -> {
                uiDriver.scrollForward()
                mainHandler.postDelayed({
                    captureEvidence(context, db, "VERIFIED_STEPS", "Sweatcoin Verified Steps") { success ->
                        if (success) {
                            advanceSweatStep(context, db, SweatcoinStep.LOCATE_ACCOUNT_BALANCE, delayMs = timing.stepDelayMs)
                        } else {
                            handleFailure(context, db, "Failed to capture Sweatcoin Steps")
                        }
                    }
                }, timing.scrollSettleMs)
            }

            SweatcoinStep.LOCATE_ACCOUNT_BALANCE,
            SweatcoinStep.OPEN_BALANCE_PAGE -> {
                val texts = uiDriver.getVisibleTexts()
                val balanceQuery = texts.firstOrNull {
                    it.contains("Balance", ignoreCase = true) ||
                        it.contains("Wallet", ignoreCase = true) ||
                        it.contains("Sweatcoins", ignoreCase = true) ||
                        it.matches("^\\s*\\d{1,6}\\.\\d{1,2}(\\s*(SWC|sweatcoin|coins?))?\\s*$".toRegex(RegexOption.IGNORE_CASE))
                }
                val clicked = if (balanceQuery != null) {
                    uiDriver.clickNodeByText(balanceQuery, HealthNavigationPolicy.ReadOnlyActionType.OPEN_READ_ONLY_DASHBOARD)
                } else {
                    uiDriver.clickNodeByText("Balance", HealthNavigationPolicy.ReadOnlyActionType.OPEN_READ_ONLY_DASHBOARD)
                }

                if (clicked) {
                    mintingWaitCount = 0
                    advanceSweatStep(context, db, SweatcoinStep.WAIT_FOR_MINTING, delayMs = timing.clickSettleMs)
                } else if (retryCount == 0 && uiDriver.scrollForward()) {
                    retryCount++
                    mainHandler.postDelayed({ executeSweatcoinStep(context, db) }, timing.scrollSettleMs)
                } else {
                    // Proceed cleanly to earnings capture from current screen if balance is inline
                    advanceSweatStep(context, db, SweatcoinStep.CAPTURE_BALANCE, delayMs = timing.stepDelayMs)
                }
            }

            SweatcoinStep.WAIT_FOR_MINTING,
            SweatcoinStep.VERIFY_BALANCE_PAGE -> {
                if (stepWaitStartedAtMs == 0L) stepWaitStartedAtMs = timing.clockMs()
                val texts = uiDriver.getVisibleTexts()
                val isMinting = texts.any { it.contains("Minting coins", ignoreCase = true) || it.equals("Loading...", ignoreCase = true) }
                val hasBalance = texts.any {
                    it.contains("Balance", ignoreCase = true) ||
                        it.contains("Transactions", ignoreCase = true) ||
                        it.contains("Earned", ignoreCase = true) ||
                        it.contains("Wallet", ignoreCase = true)
                }
                val elapsed = timing.clockMs() - stepWaitStartedAtMs
                if (!isMinting && hasBalance) {
                    stepWaitStartedAtMs = 0L
                    advanceSweatStep(context, db, SweatcoinStep.CAPTURE_BALANCE, delayMs = timing.stepDelayMs)
                    return
                }
                if (mintingWaitCount < timing.maxMintingWaits || elapsed < timing.screenLoadTimeoutMs) {
                    mintingWaitCount++
                    Log.i(TAG, "Waiting for Sweatcoin balance/minting (${mintingWaitCount}/${timing.maxMintingWaits}, ${elapsed}ms)…")
                    mainHandler.postDelayed({
                        executeSweatcoinStep(context, db)
                    }, timing.mintingPollMs)
                    return
                }
                stepWaitStartedAtMs = 0L
                handleFailure(context, db, "Balance page did not load within ${elapsed}ms")
            }

            SweatcoinStep.CAPTURE_BALANCE,
            SweatcoinStep.CAPTURE_SPEND_AND_BONUSES -> {
                captureEvidence(context, db, "DAILY_EARNINGS", "Sweatcoin Balance & Earnings") { success ->
                    if (success) {
                        advanceSweatStep(context, db, SweatcoinStep.CAPTURE_TODAY_TRANSACTIONS, delayMs = timing.stepDelayMs)
                    } else {
                        handleFailure(context, db, "Failed to capture Balance page")
                    }
                }
            }

            SweatcoinStep.CAPTURE_TODAY_TRANSACTIONS -> {
                captureEvidence(context, db, "ACTIVITY_HISTORY", "Sweatcoin Transactions & Activity") { success ->
                    if (success) {
                        advanceSweatStep(context, db, SweatcoinStep.SCROLL_IF_MORE_TRANSACTIONS, delayMs = timing.stepDelayMs)
                    } else {
                        advanceSweatStep(context, db, SweatcoinStep.SWEATCOIN_COLLECTION_COMPLETE, delayMs = timing.stepDelayMs)
                    }
                }
            }

            SweatcoinStep.SCROLL_IF_MORE_TRANSACTIONS -> {
                val clickedViewAll = uiDriver.clickNodeByText("View all transactions", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS) ||
                    uiDriver.clickNodeByText("See all", HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS)
                if (clickedViewAll) {
                    mainHandler.postDelayed({
                        captureEvidence(context, db, "ACTIVITY_HISTORY", "Sweatcoin All Transactions") {
                            uiDriver.performBack()
                            advanceSweatStep(context, db, SweatcoinStep.SWEATCOIN_COLLECTION_COMPLETE, delayMs = timing.backSettleMs)
                        }
                    }, timing.clickSettleMs)
                } else {
                    advanceSweatStep(context, db, SweatcoinStep.SWEATCOIN_COLLECTION_COMPLETE, delayMs = timing.stepDelayMs)
                }
            }

            SweatcoinStep.SWEATCOIN_COLLECTION_COMPLETE -> {
                finalizeCollection(context, db, HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN)
            }
        }
    }

    private fun finalizeCollection(
        context: Context,
        db: StrictRecordsLocalDb,
        app: HealthNavigationPolicy.RegisteredHealthApp
    ) {
        val total = capturedItems.size
        syncExecutor.execute {
            for (latch in inFlightUploadLatches) {
                try {
                    latch.await(15, TimeUnit.SECONDS)
                } catch (_: Exception) {}
            }
            inFlightUploadLatches.clear()

            val reportLatch = CountDownLatch(1)
            var reportRes = JSONObject()
            val onReportDone: (JSONObject) -> Unit = { res ->
                reportRes = res
                reportLatch.countDown()
            }
            if (app == HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN) {
                HealthMaintenanceClient.submitSweatcoinDailyReport(db, db.nowDate(), onReportDone)
            } else {
                HealthMaintenanceClient.submitMiFitnessDailyReport(db, db.nowDate(), onReportDone)
            }
            try {
                reportLatch.await(20, TimeUnit.SECONDS)
            } catch (_: Exception) {}

            val reportOk = reportRes.optBoolean("success", false)
            val gemmaStr = reportRes.optString("gemma_status", "")
            val analyzed = reportRes.optBoolean("analyzed", false) ||
                gemmaStr.equals("COMPLETED", ignoreCase = true) ||
                gemmaStr.equals("Complete", ignoreCase = true)
            val synchronized = reportRes.optBoolean("synchronized", false) || (reportOk && analyzed)
            val appKey = if (app == HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN) "SWEATCOIN" else "MI_FITNESS"
            if (reportOk) {
                HealthCaptureUploadManager.markAppCapturesFromReportResponse(context, appKey, reportRes)
                for (item in capturedItems) {
                    if (item.syncState == EvidenceSyncState.UPLOADED) {
                        if (analyzed) {
                            item.syncState = EvidenceSyncState.ANALYZED
                        }
                        if (synchronized) {
                            item.syncState = EvidenceSyncState.SYNCHRONIZED
                        }
                    }
                }
            }

            mainHandler.post {
                isRunning = false
                captureDriver.hideOverlay()
                val label = if (app == HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN) "Sweatcoin" else "Mi Fitness"
                Toast.makeText(context, "✓ $label evidence collection complete! ($total screens)", Toast.LENGTH_LONG).show()
                onCompletedListener?.invoke(app, capturedItems.toList())
            }
        }
    }

    private fun advanceSweatStep(context: Context, db: StrictRecordsLocalDb, next: SweatcoinStep, delayMs: Long = 400) {
        retryCount = 0
        currentSweatStep = next
        mainHandler.postDelayed({
            executeSweatcoinStep(context, db)
        }, delayMs)
    }

    // ────────────────────────────────────────────────────────────────
    // FAILURE & BOUNDED GEMMA RECOVERY
    // ────────────────────────────────────────────────────────────────

    private fun handleFailure(context: Context, db: StrictRecordsLocalDb, reason: String) {
        val app = currentApp ?: return
        retryCount++
        Log.w(TAG, "Navigation failure (attempt $retryCount/3): $reason")

        when (retryCount) {
            1 -> {
                mainHandler.postDelayed({
                    if (app == HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS) {
                        executeMiFitnessStep(context, db)
                    } else {
                        executeSweatcoinStep(context, db)
                    }
                }, timing.retryDelayMs)
            }
            2 -> {
                Log.i(TAG, "Triggering Gemma Visual Recovery for ${app.name}...")
                val visibleTexts = uiDriver.getVisibleTexts()
                val expectedStep = if (app == HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS) currentMiStep.name else currentSweatStep.name
                val expectedPage = if (app == HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS) currentMiStep.name.replace("CAPTURE_", "").replace("OPEN_", "") else currentSweatStep.name

                GemmaVisualRecoveryManager.performRecoveryAnalysis(
                    context = context,
                    db = db,
                    app = app,
                    expectedStep = expectedStep,
                    expectedPage = expectedPage,
                    lastSuccessfulAction = navigationHistory.lastOrNull() ?: "NONE",
                    visibleTexts = visibleTexts,
                    history = navigationHistory,
                    errorMessage = reason
                ) { decision, err ->
                    if (decision != null && !decision.requiresUserAction && decision.confidence != "LOW") {
                        executeRecoveryAction(context, db, decision)
                    } else {
                        stopWorkflow("Gemma recovery requested user guidance: ${decision?.reason ?: err ?: reason}")
                        Toast.makeText(context, "Please guide navigation: ${decision?.reason ?: reason}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            else -> {
                stopWorkflow("Navigation stuck after bounded recovery attempts: $reason")
                Toast.makeText(context, "Navigation stopped. Please open the expected screen manually.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun executeRecoveryAction(
        context: Context,
        db: StrictRecordsLocalDb,
        decision: GemmaVisualRecoveryManager.RecoveryDecision
    ) {
        if (!uiDriver.isAccessibilityConnected()) {
            stopWorkflow("Accessibility service disconnected during recovery")
            return
        }

        val fgPkg = uiDriver.getForegroundPackage(context)
        val validation = GemmaVisualRecoveryManager.validateRecommendation(decision, fgPkg)
        if (!validation.isPermitted) {
            stopWorkflow("Gemma recommended action rejected by read-only policy: ${validation.reason}")
            return
        }

        val rec = decision.recommendedAction
        Log.i(TAG, "Executing verified Gemma recovery action: ${rec.type} on '${rec.targetDescription}'")

        when (rec.type) {
            "BACK" -> {
                uiDriver.performBack()
                mainHandler.postDelayed({ resumeAfterRecovery(context, db) }, timing.backSettleMs)
            }
            "WAIT" -> {
                mainHandler.postDelayed({ resumeAfterRecovery(context, db) }, timing.mintingPollMs)
            }
            "SCROLL" -> {
                uiDriver.scrollForward()
                mainHandler.postDelayed({ resumeAfterRecovery(context, db) }, timing.scrollSettleMs)
            }
            "TAP" -> {
                val targetDesc = rec.targetDescription ?: ""
                if (uiDriver.clickNodeByText(targetDesc, HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS)) {
                    mainHandler.postDelayed({ resumeAfterRecovery(context, db) }, timing.clickSettleMs)
                    return
                }
                stopWorkflow("Could not locate target node for verified recovery tap: $targetDesc")
            }
            else -> {
                stopWorkflow("Unsupported recovery action: ${rec.type}")
            }
        }
    }

    private fun resumeAfterRecovery(context: Context, db: StrictRecordsLocalDb) {
        retryCount = 0
        if (currentApp == HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS) {
            executeMiFitnessStep(context, db)
        } else if (currentApp == HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN) {
            executeSweatcoinStep(context, db)
        }
    }

    // ────────────────────────────────────────────────────────────────
    // EVIDENCE CAPTURE & SIDE-CAR METADATA
    // ────────────────────────────────────────────────────────────────

    private fun captureEvidence(
        context: Context,
        db: StrictRecordsLocalDb,
        category: String,
        label: String,
        waitStartedMs: Long = timing.clockMs(),
        previousTexts: List<String>? = null,
        onDone: (Boolean) -> Unit
    ) {
        if (!captureDriver.isCaptureReady()) {
            onDone(false)
            return
        }

        val app = currentApp ?: HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS
        val fgPkg = uiDriver.getForegroundPackage(context)
        val visibleTexts = uiDriver.getVisibleTexts()
        val readiness = HealthNavigationSkills.evaluatePageReadiness(
            app = app,
            pageId = category,
            foregroundPackage = fgPkg,
            visibleTexts = visibleTexts,
            previousTexts = previousTexts
        )
        if (!readiness.ready) {
            if (readiness.state == HealthNavigationSkills.PageReadinessState.PAGE_INTERRUPTED) {
                Log.w(TAG, "Capture blocked (${readiness.state}): ${readiness.reason}")
                onStepChangedListener?.invoke(app.name, "${readiness.state.name}: ${readiness.reason}")
                onDone(false)
                return
            }
            val elapsed = timing.clockMs() - waitStartedMs
            if (elapsed < timing.screenLoadTimeoutMs) {
                onStepChangedListener?.invoke(app.name, "${readiness.state.name}: ${readiness.reason}")
                mainHandler.postDelayed({
                    if (!isRunning) {
                        onDone(false)
                        return@postDelayed
                    }
                    captureEvidence(context, db, category, label, waitStartedMs, visibleTexts, onDone)
                }, timing.launchPollMs)
                return
            }
            Log.w(TAG, "Readiness timeout after ${elapsed}ms for $category (${readiness.state}): ${readiness.reason}")
            onStepChangedListener?.invoke(app.name, "LOADING_TIMEOUT: ${readiness.reason}")
            onDone(false)
            return
        }

        onStepChangedListener?.invoke(app.name, "CAPTURING: $label")
        captureDriver.hideOverlay()

        mainHandler.postDelayed({
            captureDriver.captureFrame("AUTO_NAV_$category") { file, sha256, err ->
                mainHandler.post {
                    captureDriver.showOverlay(context, db)
                }

                if (file != null && file.exists() && sha256 != null) {
                    if (!capturedHashes.add(sha256)) {
                        Log.w(TAG, "Skipped duplicate screenshot capture ($category, sha=${sha256.take(8)})")
                        file.delete()
                        onDone(true)
                        return@captureFrame
                    }
                    val targetApp = if (app == HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN) "SWEATCOIN" else "MI_FITNESS"
                    val normCat = HealthCaptureUploadManager.normalizeBackendCategory(targetApp, category)
                    val item = CapturedEvidenceItem(
                        captureId = "cap_${System.currentTimeMillis()}_${normCat.lowercase(Locale.US)}",
                        app = app,
                        step = if (app == HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS) currentMiStep.name else currentSweatStep.name,
                        category = normCat,
                        sha256 = sha256,
                        filePath = file.absolutePath,
                        timestamp = System.currentTimeMillis(),
                        displayedDate = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date()),
                        syncState = EvidenceSyncState.CAPTURED
                    )
                    capturedItems.add(item)
                    Log.i(TAG, "✓ Captured evidence: $label ($normCat) -> ${file.name}")

                    val uploadLatch = CountDownLatch(1)
                    inFlightUploadLatches.add(uploadLatch)

                    val capItem = HealthCaptureUploadManager.CaptureItem(
                        file = file,
                        jsonFile = File(file.parentFile, "${file.nameWithoutExtension}.json").takeIf { it.exists() },
                        meta = JSONObject().apply {
                            put("source_app", targetApp)
                            put("category", normCat)
                            put("sha256", sha256)
                        },
                        sourceApp = targetApp,
                        category = normCat,
                        timestamp = item.timestamp,
                        isUploaded = false,
                        sha256 = sha256,
                        foregroundPackage = ""
                    )
                    HealthCaptureUploadManager.uploadSingleCapture(context, db, capItem, targetApp, normCat) { ok, uErr ->
                        item.syncState = if (ok) EvidenceSyncState.UPLOADED else EvidenceSyncState.FAILED
                        if (ok) Log.i(TAG, "✓ Uploaded $normCat to $targetApp")
                        else Log.w(TAG, "Auto-upload for $normCat failed: $uErr")
                        uploadLatch.countDown()
                    }

                    onDone(true)
                } else {
                    Log.e(TAG, "Evidence capture failed: $err")
                    onDone(false)
                }
            }
        }, timing.captureHideDelayMs)
    }
}
