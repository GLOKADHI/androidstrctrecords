@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * StrictRecords Native Android Diet & Health Wellness Dashboard.
 *
 * Dark-green wellness dashboard preserving all underlying Diet, Hydration,
 * Mi Fitness, Sweatcoin, Gym, Gemma AI, Evidence History, and points systems.
 *
 * Layout uses a single vertical scroll container (provided by MainActivity's contentScroll)
 * with smooth expand/collapse sections and zero nested ScrollViews.
 */
object DietAndHealthUi {

    private val BG get() = DietHealthDashboardState.BG
    private val CARD_PRIMARY get() = DietHealthDashboardState.CARD_PRIMARY
    private val CARD_SECONDARY get() = DietHealthDashboardState.CARD_SECONDARY
    private val CARD_ELEVATED get() = DietHealthDashboardState.CARD_ELEVATED
    private val ACCENT_GREEN get() = DietHealthDashboardState.ACCENT_GREEN
    private val ACCENT_GREEN_SOFT get() = DietHealthDashboardState.ACCENT_GREEN_SOFT
    private val WATER_BLUE get() = DietHealthDashboardState.WATER_BLUE
    private val WATER_BLUE_SOFT get() = DietHealthDashboardState.WATER_BLUE_SOFT
    private val WARNING get() = DietHealthDashboardState.WARNING
    private val WARNING_SOFT get() = DietHealthDashboardState.WARNING_SOFT
    private val ERROR get() = DietHealthDashboardState.ERROR
    private val ERROR_SOFT get() = DietHealthDashboardState.ERROR_SOFT
    private val TEXT_PRIMARY get() = DietHealthDashboardState.TEXT_PRIMARY
    private val TEXT_SECONDARY get() = DietHealthDashboardState.TEXT_SECONDARY
    private val BORDER get() = DietHealthDashboardState.BORDER
    private val BORDER_SUBTLE get() = DietHealthDashboardState.BORDER_SUBTLE
    private val ON_ACCENT_GREEN get() = DietHealthDashboardState.ON_ACCENT_GREEN

    private var activeController: Controller? = null

    fun onHydrationPhotoCaptured(step: String, slotId: String, path: String, sha256: String, capturedAt: String) {
        activeController?.handleHydrationPhotoCaptured(step, slotId, path, sha256, capturedAt)
    }

    fun onLiveDrinkingCaptured(
        slotId: String,
        containerType: String,
        framePaths: List<String>,
        frameHashes: List<String>,
        capturedAt: String,
        personDetected: Boolean,
        motionDetected: Boolean
    ) {
        activeController?.handleLiveDrinkingCaptured(
            slotId, containerType, framePaths, frameHashes, capturedAt, personDetected, motionDetected
        )
    }

    fun onVerifiedPlacesUpdated() {
        activeController?.handleVerifiedPlacesUpdated()
    }

    fun createView(
        activity: Activity,
        db: StrictRecordsLocalDb,
        onCaptureDishPhoto: ((dishId: String, viewAngle: String) -> Unit)? = null
    ): View {
        activeController?.detach()
        val controller = Controller(activity, db, onCaptureDishPhoto)
        activeController = controller
        return controller.buildRootView()
    }

    internal fun buildAddDishSelectionDialogForTesting(
        activity: Activity,
        db: StrictRecordsLocalDb,
        slotKey: String
    ): AlertDialog {
        return Controller(activity, db, null).createAddDishSelectionDialog(slotKey)
    }

    private class Controller(
        val activity: Activity,
        val db: StrictRecordsLocalDb,
        val onCaptureDishPhoto: ((dishId: String, viewAngle: String) -> Unit)? = null
    ) {
        private val uiHandler = Handler(Looper.getMainLooper())
        private val density: Float get() = activity.resources.displayMetrics.density

        private val contentContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(dp(16), dp(12), dp(16), dp(36))
            setBackgroundColor(Color.TRANSPARENT)
            tag = "diet_health_dashboard_root"
        }

        private val overviewHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = matchWrap()
            tag = "diet_health_overview_host"
        }
        private val hydrationCardHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = matchWrap()
            tag = "diet_health_hydration_host"
        }
        private val healthCaptureHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = matchWrap()
            tag = "diet_health_capture_host"
        }
        private val nutritionSummaryHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = matchWrap()
            tag = "diet_health_nutrition_host"
        }
        private val mealsHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = matchWrap()
            tag = "diet_health_meals_host"
        }
        private val gymHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = matchWrap()
            tag = "diet_health_gym_host"
        }
        private val evidenceHistoryHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = matchWrap()
            tag = "diet_health_history_host"
        }

        private val SECTION_OVERVIEW = 1 shl 0
        private val SECTION_HYDRATION = 1 shl 1
        private val SECTION_HEALTH_CAPTURE = 1 shl 2
        private val SECTION_NUTRITION = 1 shl 3
        private val SECTION_MEALS = 1 shl 4
        private val SECTION_GYM = 1 shl 5
        private val SECTION_HISTORY = 1 shl 6
        private val ALL_SECTIONS = SECTION_OVERVIEW or SECTION_HYDRATION or SECTION_HEALTH_CAPTURE or
            SECTION_NUTRITION or SECTION_MEALS or SECTION_GYM or SECTION_HISTORY

        private val MIN_RENDER_COALESCE_MS = 220L
        private var pendingSectionMask: Int = 0
        private var pendingAnimateFlag: Boolean = false
        private var lastRenderUptimeMs: Long = 0L
        private var renderScheduled: Boolean = false
        private val coalescedRenderRunnable = Runnable {
            renderScheduled = false
            val mask = pendingSectionMask
            val animate = pendingAnimateFlag
            pendingSectionMask = 0
            pendingAnimateFlag = false
            if (mask != 0 && !activity.isFinishing && !activity.isDestroyed) {
                renderSectionsNow(mask, animate)
            }
        }

        // Backend & local state
        private var overviewData: JSONObject? = null
        private var journalData: JSONObject? = null
        private var gymData: JSONObject? = null
        private var syncData: JSONObject? = null
        private var goalData: JSONObject? = null
        private var miFitnessReport: JSONObject? = null
        private var sweatcoinReport: JSONObject? = null
        private var isRefreshing: Boolean = false

        // Hydration capture state
        private var hydrationBeforePath: String? = null
        private var hydrationBeforeSha256: String? = null
        private var hydrationBeforeCapturedAt: String? = null
        private var hydrationAfterPath: String? = null
        private var hydrationAfterSha256: String? = null
        private var hydrationAfterCapturedAt: String? = null
        private var isHydrationSubmitting: Boolean = false
        private val hydrationProgressLog = mutableListOf<String>()
        private var selectedSlotForCapture: HydrationSlot? = null
        private var hydrationMode: String = "TWO_PHOTO" // TWO_PHOTO or LIVE_DRINKING
        private var liveClipSlotId: String? = null
        private var liveClipPaths: List<String> = emptyList()
        private var liveClipHashes: List<String> = emptyList()
        private var liveContainerType: String = "OPAQUE_BOTTLE"
        private var liveCapturedAt: String? = null
        private var livePersonDetected: Boolean = false
        private var liveMotionDetected: Boolean = false
        private var latestLocationEval: VerifiedPlacesManager.LocationEvaluation? = null
        private var isCheckingLocation: Boolean = false

        // Smooth expand/collapse section states
        private var isHourlyTimelineExpanded: Boolean = false
        private var isMiChecklistExpanded: Boolean = false
        private var isSweatChecklistExpanded: Boolean = false
        private val expandedMeals = mutableSetOf<String>()
        private var isGymSectionExpanded: Boolean = false

        // Verified progress memory for incremental smooth animations (never fabricated)
        private var lastRenderedWaterCompleted: Int? = null
        private var lastRenderedWaterTarget: Int = 15
        private var pendingWaterVerifiedPulse: Boolean = false
        private var lastRenderedActivityPct: Int? = null
        private var lastRenderedMiCaptured: Int? = null
        private var lastRenderedSweatCaptured: Int? = null
        private var miTransientFeedback: LivingSyncPulseIndicatorView.SyncVisualState? = null
        private var sweatTransientFeedback: LivingSyncPulseIndicatorView.SyncVisualState? = null
        private var knownConfirmedDishIds: Set<String> = emptySet()
        private var isInitialDishBaselineCaptured: Boolean = false

        private val automationListener = object : HealthCaptureAutomationEngine.AutomationListener {
            override fun onStateChanged(
                state: HealthCaptureAutomationEngine.EngineState,
                currentApp: HealthAppRegistry.SupportedHealthApp?,
                stepDescription: String
            ) {
                uiHandler.post { scheduleSectionRender(SECTION_HEALTH_CAPTURE, animate = false) }
            }

            override fun onPageCaptured(
                app: HealthAppRegistry.SupportedHealthApp,
                category: String,
                totalCaptured: Int,
                file: File?
            ) {
                uiHandler.post {
                    if (app == HealthAppRegistry.SupportedHealthApp.SWEATCOIN) {
                        sweatTransientFeedback = LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS
                    } else {
                        miTransientFeedback = LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS
                    }
                    refreshData()
                }
            }

            override fun onStepFailed(
                app: HealthAppRegistry.SupportedHealthApp,
                category: String,
                reason: String
            ) {
                uiHandler.post {
                    if (app == HealthAppRegistry.SupportedHealthApp.SWEATCOIN) {
                        sweatTransientFeedback = LivingSyncPulseIndicatorView.SyncVisualState.WARNING
                    } else {
                        miTransientFeedback = LivingSyncPulseIndicatorView.SyncVisualState.WARNING
                    }
                    scheduleSectionRender(SECTION_HEALTH_CAPTURE, animate = false)
                }
            }

            override fun onCollectionFinished(
                app: HealthAppRegistry.SupportedHealthApp,
                totalCaptured: Int
            ) {
                uiHandler.post {
                    if (app == HealthAppRegistry.SupportedHealthApp.SWEATCOIN) {
                        sweatTransientFeedback = LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS
                    } else {
                        miTransientFeedback = LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS
                    }
                    refreshData()
                }
            }

            override fun onSyncProgressUpdated() {
                uiHandler.post { scheduleSectionRender(SECTION_HEALTH_CAPTURE, animate = false) }
            }
        }

        private val uploadProgressListener: (HealthCaptureUploadManager.UploadProgressSnapshot) -> Unit = {
            uiHandler.post {
                scheduleSectionRender(SECTION_HEALTH_CAPTURE or SECTION_HYDRATION, animate = false)
            }
        }

        private var pipelineScope: CoroutineScope? = null
        private var pipelineJob: Job? = null
        private var lastPipelineRenderKey: String = ""

        init {
            loadDraft()
        }

        fun detach() {
            HealthCaptureAutomationEngine.removeListener(automationListener)
            HealthCaptureUploadManager.removeProgressListener(uploadProgressListener)
            uiHandler.removeCallbacks(coalescedRenderRunnable)
            renderScheduled = false
            pendingSectionMask = 0
            pipelineJob?.cancel()
            pipelineJob = null
            pipelineScope?.cancel()
            pipelineScope = null
        }

        private fun loadDraft() {
            val draft = HydrationManager.getDraft(activity)
            hydrationBeforePath = draft.beforePath
            hydrationBeforeSha256 = draft.beforeSha256
            hydrationBeforeCapturedAt = draft.beforeCapturedAt
            hydrationAfterPath = draft.afterPath
            hydrationAfterSha256 = draft.afterSha256
            hydrationAfterCapturedAt = draft.afterCapturedAt
        }

        fun handleHydrationPhotoCaptured(step: String, slotId: String, path: String, sha256: String, capturedAt: String) {
            HydrationManager.saveDraftPhoto(activity, step, slotId, path, sha256, capturedAt)
            loadDraft()
            renderAll(animate = true)
        }

        fun handleLiveDrinkingCaptured(
            slotId: String,
            containerType: String,
            framePaths: List<String>,
            frameHashes: List<String>,
            capturedAt: String,
            personDetected: Boolean,
            motionDetected: Boolean
        ) {
            hydrationMode = "LIVE_DRINKING"
            liveClipSlotId = slotId.ifBlank { selectedSlotForCapture?.slotId }
            liveContainerType = containerType.ifBlank { "OPAQUE_BOTTLE" }
            liveClipPaths = framePaths
            liveClipHashes = frameHashes
            liveCapturedAt = capturedAt
            livePersonDetected = personDetected
            liveMotionDetected = motionDetected
            renderAll(animate = true)
        }

        fun handleVerifiedPlacesUpdated() {
            refreshForegroundLocationCheck()
        }

        private fun refreshForegroundLocationCheck() {
            if (isCheckingLocation) return
            isCheckingLocation = true
            renderAll(animate = false)
            VerifiedPlacesManager.requestForegroundFix(activity) { denied, lat, lon, acc ->
                val eval = VerifiedPlacesManager.evaluateLocation(
                    places = VerifiedPlacesManager.getSavedPlaces(activity),
                    latitude = lat,
                    longitude = lon,
                    accuracyMeters = acc,
                    permissionDenied = denied,
                    istHour = HydrationManager.getCurrentHourIst(),
                    maxGpsAccuracyMeters = VerifiedPlacesManager.configuredMaxGpsAccuracyMeters(activity)
                )
                uiHandler.post {
                    isCheckingLocation = false
                    latestLocationEval = eval
                    if (eval.allowLiveDrinkingWithoutTransparentBottle && hydrationBeforePath.isNullOrBlank() && hydrationAfterPath.isNullOrBlank()) {
                        hydrationMode = "LIVE_DRINKING"
                    }
                    renderAll(animate = true)
                }
            }
        }

        fun buildRootView(): View {
            HealthCaptureAutomationEngine.addListener(automationListener)
            HealthCaptureUploadManager.addProgressListener(uploadProgressListener)
            contentContainer.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    HealthCaptureAutomationEngine.addListener(automationListener)
                    HealthCaptureUploadManager.addProgressListener(uploadProgressListener)
                    pipelineJob?.cancel()
                    pipelineScope?.cancel()
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                    pipelineScope = scope
                    pipelineJob = scope.launch {
                        EvidencePipelineRepository.recordsFlow.collectLatest { allRecords ->
                            val relevant = allRecords.filter {
                                it.category.equals("HYDRATION", ignoreCase = true) ||
                                    it.category.equals("HEALTH", ignoreCase = true) ||
                                    it.category.equals("DIET", ignoreCase = true) ||
                                    it.taskType.contains("HYDRATION", ignoreCase = true) ||
                                    it.taskType.contains("HEALTH", ignoreCase = true)
                            }
                            val nextKey = relevant.joinToString("|") {
                                "${it.submissionId}:${it.currentStage.name}:${it.queueState}:${it.retryCount}:${it.acknowledgedAtMs}:${it.lastError}"
                            }
                            if (nextKey != lastPipelineRenderKey) {
                                val hasPriorOrNonEmpty = lastPipelineRenderKey.isNotEmpty() || nextKey.isNotEmpty()
                                lastPipelineRenderKey = nextKey
                                if (hasPriorOrNonEmpty) {
                                    scheduleSectionRender(
                                        SECTION_HYDRATION or SECTION_HEALTH_CAPTURE or SECTION_HISTORY,
                                        animate = false
                                    )
                                }
                            }
                        }
                    }
                    EvidencePipelineRepository.refreshFromDb(activity)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    HealthCaptureAutomationEngine.removeListener(automationListener)
                    HealthCaptureUploadManager.removeProgressListener(uploadProgressListener)
                    uiHandler.removeCallbacks(coalescedRenderRunnable)
                    renderScheduled = false
                    pendingSectionMask = 0
                    pipelineJob?.cancel()
                    pipelineJob = null
                    pipelineScope?.cancel()
                    pipelineScope = null
                }
            })

            ensureHostsAttached()
            // Immediately render with local cached/offline journal and health report data so UI is never blank
            val date = db.nowDate()
            journalData = DietLocalStore.mergeWithServerJournal(activity, null, date)
            loadCachedHealthReports(date)
            renderSectionsNow(ALL_SECTIONS, animate = false)
            refreshData()
            // Return contentContainer directly (NO nested ScrollView — MainActivity owns the single vertical ScrollView)
            return contentContainer
        }

        private fun ensureHostsAttached() {
            if (contentContainer.childCount > 0) return
            contentContainer.addView(overviewHost)
            contentContainer.addView(hydrationCardHost)
            contentContainer.addView(healthCaptureHost)
            contentContainer.addView(nutritionSummaryHost)
            contentContainer.addView(mealsHost)
            contentContainer.addView(gymHost)
            contentContainer.addView(evidenceHistoryHost)
        }

        private fun loadCachedHealthReports(date: String) {
            if (miFitnessReport == null) {
                miFitnessReport = runCatching {
                    val raw = db.getConfigValue("cached_mifitness_report_$date", "")
                    if (raw.isNotBlank()) JSONObject(raw) else null
                }.getOrNull()
            }
            if (sweatcoinReport == null) {
                sweatcoinReport = runCatching {
                    val raw = db.getConfigValue("cached_sweatcoin_report_$date", "")
                    if (raw.isNotBlank()) JSONObject(raw) else null
                }.getOrNull()
            }
            miFitnessReport = mergeLocalOcrIntoReport(miFitnessReport, "cached_mifitness_ocr_$date", "MI_FITNESS")
            sweatcoinReport = mergeLocalOcrIntoReport(sweatcoinReport, "cached_sweatcoin_ocr_$date", "SWEATCOIN")
        }

        private fun mergeLocalOcrIntoReport(baseReport: JSONObject?, ocrKey: String, appKey: String): JSONObject? {
            val ocrRaw = db.getConfigValue(ocrKey, "")
            if (ocrRaw.isBlank()) return baseReport
            val ocrJson = runCatching { JSONObject(ocrRaw) }.getOrNull() ?: return baseReport
            val out = if (baseReport != null) JSONObject(baseReport.toString()) else JSONObject()
            val curGemma = out.optString("gemma_status", "")
            val hasBackendGemma = DietHealthDashboardState.isGemmaCompleted(curGemma) &&
                out.optJSONObject("gemma_analysis")?.optBoolean("success", false) == true
            if (!hasBackendGemma) {
                val merged = JSONObject(ocrJson.toString())
                out.optJSONObject("extracted_metrics")?.let { existing ->
                    val keys = existing.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (!existing.isNull(k)) merged.put(k, existing.opt(k))
                    }
                }
                out.put("extracted_metrics", merged)
                if (curGemma.isBlank() || curGemma.equals("PENDING", ignoreCase = true)) {
                    out.put("gemma_status", "LOCAL_OCR_CACHED")
                }
            }
            if (!out.has("date")) out.put("date", db.nowDate())
            return out
        }

        private fun refreshData() {
            if (isRefreshing) return
            isRefreshing = true
            val date = db.nowDate()

            var ov = JSONObject()
            var jn = JSONObject()
            var gm = JSONObject()
            var sy = JSONObject()
            var gl = JSONObject()
            var report = JSONObject()
            var sReport = JSONObject()

            val remaining = java.util.concurrent.atomic.AtomicInteger(7)
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)

            val finishRefresh: () -> Unit = {
                if (finished.compareAndSet(false, true)) {
                    uiHandler.post {
                        isRefreshing = false
                        if (report.optBoolean("success", false)) {
                            db.setConfigValue("cached_mifitness_report_$date", report.toString(), syncToCloud = false)
                            miFitnessReport = mergeLocalOcrIntoReport(report, "cached_mifitness_ocr_$date", "MI_FITNESS")
                        } else {
                            loadCachedHealthReports(date)
                        }
                        if (sReport.optBoolean("success", false)) {
                            db.setConfigValue("cached_sweatcoin_report_$date", sReport.toString(), syncToCloud = false)
                            sweatcoinReport = mergeLocalOcrIntoReport(sReport, "cached_sweatcoin_ocr_$date", "SWEATCOIN")
                        } else {
                            loadCachedHealthReports(date)
                        }
                        if (ov.optBoolean("success", false)) overviewData = ov
                        journalData = DietLocalStore.mergeWithServerJournal(
                            activity,
                            jn.takeIf { it.optBoolean("success", false) },
                            date
                        )
                        if (gm.optBoolean("success", false) || gm.has("gym")) gymData = gm
                        if (sy.optBoolean("success", false) || sy.has("last_sync_at")) syncData = sy
                        if (gl.optBoolean("success", false) || gl.has("completion_percentage")) goalData = gl
                        renderAll(animate = false)
                    }
                }
            }

            // Each backend source can finish independently; stop the spinner at 15s,
            // while allowing any late response to update its own card when it arrives.
            uiHandler.postDelayed({ finishRefresh() }, 15_000L)

            fun publishPartial(sectionMask: Int = ALL_SECTIONS, update: () -> Unit) {
                uiHandler.post {
                    update()
                    scheduleSectionRender(sectionMask, animate = false)
                }
            }

            val onOneDone: () -> Unit = {
                if (remaining.decrementAndGet() <= 0) {
                    finishRefresh()
                }
            }

            HealthMaintenanceClient.getOverview(db, date) { res ->
                publishPartial(SECTION_OVERVIEW or SECTION_GYM or SECTION_HEALTH_CAPTURE) {
                    ov = res
                    if (res.optBoolean("success", false)) overviewData = res
                }
                onOneDone()
            }
            HealthMaintenanceClient.getJournal(db, date) { res ->
                publishPartial(SECTION_OVERVIEW or SECTION_NUTRITION or SECTION_MEALS or SECTION_HISTORY) {
                    jn = res
                    journalData = DietLocalStore.mergeWithServerJournal(activity, res.takeIf { it.optBoolean("success", false) }, date)
                }
                onOneDone()
            }
            HealthMaintenanceClient.getGymSummary(db, date) { res ->
                publishPartial(SECTION_GYM or SECTION_HISTORY) {
                    gm = res
                    if (res.optBoolean("success", false) || res.has("gym")) gymData = res
                }
                onOneDone()
            }
            HealthMaintenanceClient.getSyncStatus(db, date) { res ->
                publishPartial(SECTION_OVERVIEW) {
                    sy = res
                    if (res.optBoolean("success", false) || res.has("last_sync_at")) syncData = res
                }
                onOneDone()
            }
            HealthMaintenanceClient.evaluateActivityGoal(db, date) { res ->
                publishPartial(SECTION_OVERVIEW) {
                    gl = res
                    if (res.optBoolean("success", false) || res.has("completion_percentage")) goalData = res
                }
                onOneDone()
            }
            HealthMaintenanceClient.getMiFitnessDailyReport(db, date) { res ->
                publishPartial(SECTION_HEALTH_CAPTURE) {
                    report = res
                    if (res.optBoolean("success", false)) {
                        db.setConfigValue("cached_mifitness_report_$date", res.toString(), syncToCloud = false)
                        miFitnessReport = mergeLocalOcrIntoReport(res, "cached_mifitness_ocr_$date", "MI_FITNESS")
                    }
                }
                onOneDone()
            }
            HealthMaintenanceClient.getSweatcoinDailyReport(db, date) { res ->
                publishPartial(SECTION_HEALTH_CAPTURE) {
                    sReport = res
                    if (res.optBoolean("success", false)) {
                        db.setConfigValue("cached_sweatcoin_report_$date", res.toString(), syncToCloud = false)
                        sweatcoinReport = mergeLocalOcrIntoReport(res, "cached_sweatcoin_ocr_$date", "SWEATCOIN")
                    }
                }
                onOneDone()
            }
        }

        private fun scheduleSectionRender(sectionMask: Int, animate: Boolean = false) {
            pendingSectionMask = pendingSectionMask or sectionMask
            if (animate) pendingAnimateFlag = true
            val elapsed = SystemClock.uptimeMillis() - lastRenderUptimeMs
            val delayMs = if (elapsed >= MIN_RENDER_COALESCE_MS) 16L else (MIN_RENDER_COALESCE_MS - elapsed)
            if (!renderScheduled) {
                renderScheduled = true
                uiHandler.postDelayed(coalescedRenderRunnable, delayMs.coerceAtLeast(16L))
            }
        }

        private fun renderAll(animate: Boolean = false) {
            scheduleSectionRender(ALL_SECTIONS, animate = animate)
        }

        private fun renderSectionsNow(sectionMask: Int, animate: Boolean = false) {
            lastRenderUptimeMs = SystemClock.uptimeMillis()
            ensureHostsAttached()
            if (animate) {
                NavigationTransitions.animateContainerChange(contentContainer)
            }
            loadDraft()

            val date = db.nowDate()
            val needsHydration = (sectionMask and (SECTION_OVERVIEW or SECTION_HYDRATION)) != 0
            val needsNutrition = (sectionMask and (SECTION_OVERVIEW or SECTION_NUTRITION or SECTION_MEALS)) != 0
            val hydrationSummary = if (needsHydration) HydrationManager.getDailySummary(activity) else null
            val nutritionSummary = if (needsNutrition) DietHealthDashboardState.computeNutritionSummary(journalData) else null

            if ((sectionMask and SECTION_OVERVIEW) != 0 && hydrationSummary != null && nutritionSummary != null) {
                val overviewState = DietHealthDashboardState.computeDashboardOverview(
                    dateIso = date,
                    goalData = goalData,
                    hydrationSummary = hydrationSummary,
                    nutritionSummary = nutritionSummary,
                    overviewData = overviewData
                )
                overviewHost.removeAllViews()
                renderDashboardOverview(overviewState)
            }

            if ((sectionMask and SECTION_HYDRATION) != 0 && hydrationSummary != null) {
                hydrationCardHost.removeAllViews()
                renderWaterTrackerAndTimeline(hydrationSummary)
            }

            if ((sectionMask and SECTION_HEALTH_CAPTURE) != 0) {
                healthCaptureHost.removeAllViews()
                renderDailyHealthEvidenceSection()
            }

            if ((sectionMask and SECTION_NUTRITION) != 0 && nutritionSummary != null) {
                nutritionSummaryHost.removeAllViews()
                renderCalorieAndNutritionSummary(nutritionSummary)
            }

            if ((sectionMask and SECTION_MEALS) != 0 && nutritionSummary != null) {
                mealsHost.removeAllViews()
                renderMandatoryMealsSection(nutritionSummary)
            }

            if ((sectionMask and SECTION_GYM) != 0) {
                gymHost.removeAllViews()
                renderGymSection()
            }

            if ((sectionMask and SECTION_HISTORY) != 0) {
                evidenceHistoryHost.removeAllViews()
                renderUnifiedEvidenceHistoryCard(date)
            }

            if (nutritionSummary != null) {
                val allConfirmed = listOf(
                    nutritionSummary.breakfast,
                    nutritionSummary.lunch,
                    nutritionSummary.dinner,
                    nutritionSummary.snacks
                ).flatMap { it.dishes }.filter { it.isConfirmed }.map { it.dishId }.toSet()
                knownConfirmedDishIds = allConfirmed
                isInitialDishBaselineCaptured = true
            }

            // Consume one-shot feedback flags after rendering
            if ((sectionMask and SECTION_HYDRATION) != 0) {
                pendingWaterVerifiedPulse = false
            }
            if ((sectionMask and SECTION_HEALTH_CAPTURE) != 0) {
                miTransientFeedback = null
                sweatTransientFeedback = null
            }
        }

        // ═══════════════════════════════════════════════════════════════════════
        // C. DASHBOARD OVERVIEW
        // ═══════════════════════════════════════════════════════════════════════
        private fun renderDashboardOverview(state: DietHealthDashboardState.DashboardOverviewState) {
            val lighting = LivingEnvironmentAnimator.resolveLightingForLocalTime()

            // Outer frame places clouds, leaves & subtle ambient particles strictly BEHIND card text & buttons
            val outerFrame = FrameLayout(activity).apply {
                background = DietHealthDashboardState.gradientCardDrawable(
                    density,
                    "#0E2218",
                    CARD_PRIMARY,
                    BORDER,
                    18
                )
                clipToOutline = true
                clipChildren = true
                layoutParams = sectionParams(bottomDp = 14)
            }

            val atmosphereBackdrop = LivingAtmosphereBackdropView(activity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            outerFrame.addView(atmosphereBackdrop)

            val container = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.TRANSPARENT)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            // Top bar: Title + Date + Time-of-Day atmosphere label + History / Sync buttons
            val headerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply { bottomMargin = dp(12) }
            }
            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(tv("DIET & HEALTH", 19f, TEXT_PRIMARY, bold = true).apply {
                letterSpacing = 0.03f
            })
            titleCol.addView(tv("${state.formattedDate} · ${lighting.phase.label}", 11.5f, TEXT_SECONDARY).apply {
                setPadding(0, dp(2), 0, 0)
            })
            headerRow.addView(titleCol)

            val btnHistory = pillActionButton(
                label = "History",
                textColor = WATER_BLUE,
                bgHex = WATER_BLUE_SOFT,
                strokeHex = WATER_BLUE
            ) {
                openUnifiedEvidenceHistory(DietHealthDashboardState.EvidenceCategoryFilter.ALL)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) }
            }
            headerRow.addView(btnHistory)

            val btnRefresh = pillActionButton(
                label = if (isRefreshing) "..." else "↻ Sync",
                textColor = ACCENT_GREEN,
                bgHex = ACCENT_GREEN_SOFT,
                strokeHex = ACCENT_GREEN
            ) {
                Toast.makeText(activity, "Refreshing Diet & Health data...", Toast.LENGTH_SHORT).show()
                refreshData()
            }
            headerRow.addView(btnRefresh)
            container.addView(headerRow)

            // 3 Compact Metric Cards: Overall Daily Progress, Daily Activity, Water Intake
            val metricsRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = matchWrap().apply { bottomMargin = dp(12) }
            }
            metricsRow.addView(
                buildOverviewMetricTile(
                    label = "OVERALL",
                    value = "${state.overallProgressPct}%",
                    caption = "${state.mealsLoggedCount}/${state.mealsTotalMandatory} meals",
                    accentHex = ACCENT_GREEN,
                    rightMarginDp = 8
                )
            )
            metricsRow.addView(
                buildOverviewMetricTile(
                    label = "ACTIVITY",
                    value = "${state.activityPct}%",
                    caption = state.activityGateStatus,
                    accentHex = if (state.isActivityEligible) ACCENT_GREEN else WARNING,
                    rightMarginDp = 8
                )
            )
            metricsRow.addView(
                buildOverviewMetricTile(
                    label = "WATER",
                    value = "${state.waterCompleted}/${state.waterTarget}",
                    caption = "${state.waterPct}% · +${state.waterPointsToday} pt",
                    accentHex = WATER_BLUE,
                    rightMarginDp = 0
                )
            )
            container.addView(metricsRow)

            // Daily Activity Goal (70% YouTube Gate) animated ring + progress bar
            val gateBox = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, "#E010231A", BORDER_SUBTLE, 12)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }

            val prevActPct = lastRenderedActivityPct
            val actRing = LivingActivityRingView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply {
                    rightMargin = dp(12)
                }
                setProgress(
                    pct = state.activityPct,
                    eligible = state.isActivityEligible,
                    animate = (prevActPct != null && prevActPct != state.activityPct),
                    previousPctOverride = prevActPct
                )
            }
            gateBox.addView(actRing)

            val gateRight = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val gateTop = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply { bottomMargin = dp(6) }
            }
            gateTop.addView(
                tv(
                    "Daily Activity Goal (70% YouTube Gate)",
                    12f,
                    TEXT_PRIMARY,
                    bold = true
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )
            val gateColor = when (state.activityGateStatus) {
                "ELIGIBLE" -> ACCENT_GREEN
                "NOT APPLIED" -> TEXT_SECONDARY
                else -> WARNING
            }
            gateTop.addView(statusBadge(state.activityGateStatus, gateColor))
            gateRight.addView(gateTop)

            val pBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = state.activityPct
                progressTintList = ColorStateList.valueOf(Color.parseColor(if (state.isActivityEligible) ACCENT_GREEN else WARNING))
                progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(BORDER_SUBTLE))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply {
                    bottomMargin = dp(6)
                }
            }
            if (prevActPct != null && prevActPct != state.activityPct) {
                NavigationTransitions.animateProgressBar(pBar, prevActPct, state.activityPct)
            }
            gateRight.addView(pBar)
            lastRenderedActivityPct = state.activityPct

            val metricReadable = state.activityMetric.replace("_", " ").lowercase(Locale.US)
                .replaceFirstChar { it.uppercase() }
            gateRight.addView(
                tv(
                    "${state.activityActual} / ${state.activityTarget} $metricReadable (${state.activityPct}%) • " +
                        if (state.isActivityEligible) {
                            "70% threshold reached"
                        } else {
                            "Evaluated on workout & calories, not heart-rate BPM"
                        },
                    11f,
                    if (state.isActivityEligible) ACCENT_GREEN else TEXT_SECONDARY
                )
            )
            gateBox.addView(gateRight)
            container.addView(gateBox)

            outerFrame.addView(container)
            overviewHost.addView(outerFrame)
        }

        private fun buildOverviewMetricTile(
            label: String,
            value: String,
            caption: String,
            accentHex: String,
            rightMarginDp: Int
        ): View {
            return LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER, 12)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(rightMarginDp)
                }
                addView(tv(label, 9.5f, TEXT_SECONDARY, bold = true).apply { letterSpacing = 0.08f })
                addView(tv(value, 18f, accentHex, bold = true).apply { setPadding(0, dp(3), 0, dp(2)) })
                addView(tv(caption, 10f, TEXT_SECONDARY).apply { maxLines = 1 })
            }
        }

        // ═══════════════════════════════════════════════════════════════════════
        // D. HOURLY WATER INTAKE TRACKER & E. EXPANDABLE HOURLY SCHEDULE TIMELINE
        // ═══════════════════════════════════════════════════════════════════════
        private fun renderWaterTrackerAndTimeline(summary: DailyHydrationSummary) {
            val currentHour = HydrationManager.getCurrentHourIst()
            val draft = HydrationManager.getDraft(activity)

            val activeSlot = selectedSlotForCapture?.let { sel ->
                summary.slots.firstOrNull { it.slotId == sel.slotId }
            } ?: summary.currentSlot
                ?: summary.slots.firstOrNull { it.status == HydrationSlotStatus.OPEN }
                ?: summary.slots.firstOrNull { it.status == HydrationSlotStatus.UPCOMING }
                ?: summary.slots.lastOrNull()

            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER, 16)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                layoutParams = sectionParams(bottomDp = 14)
            }

            // Section Header
            val headerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
            }
            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(tv("HOURLY WATER INTAKE", 10.5f, WATER_BLUE, bold = true).apply {
                letterSpacing = 0.08f
            })
            titleCol.addView(
                tv(
                    "Hydration Evidence Tracker",
                    16f,
                    TEXT_PRIMARY,
                    bold = true
                )
            )
            headerRow.addView(titleCol)
            headerRow.addView(statusBadge("+${summary.pointsEarnedToday} pts today", ACCENT_GREEN))
            card.addView(headerRow)

            // Realistic animated water vessel reflecting strictly backend-verified hydration progress
            val nonExemptTarget = summary.slots.count { it.status != HydrationSlotStatus.EXEMPT }
                .let { if (it > 0) it else summary.slots.size }
                .coerceAtLeast(1)
            val prevWater = lastRenderedWaterCompleted
            val prevWaterTarget = lastRenderedWaterTarget.coerceAtLeast(1)
            val waterIncreased = prevWater != null && summary.acceptedChecks > prevWater
            val startFrac = prevWater?.let { (it.toFloat() / prevWaterTarget.toFloat()).coerceIn(0f, 1f) }
            val waterSurfaceView = LivingWaterSurfaceView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(98)
                ).apply { bottomMargin = dp(10) }
                setWaterProgress(
                    completed = summary.acceptedChecks,
                    target = nonExemptTarget,
                    animate = (prevWater != null && prevWater != summary.acceptedChecks),
                    triggerVerifiedConfirmation = (waterIncreased || pendingWaterVerifiedPulse),
                    initialStartFraction = startFrac
                )
            }
            card.addView(waterSurfaceView)
            lastRenderedWaterCompleted = summary.acceptedChecks
            lastRenderedWaterTarget = nonExemptTarget

            // Read-only global location indicator (location management lives on Home -> Manage Places)
            val eval = latestLocationEval
            val globalPlaceLine = when {
                currentHour in 9 until 15 && eval?.allowLiveDrinkingWithoutTransparentBottle == true ->
                    "📍 ${eval.matchedPlace?.placeName} (Home Registry) · Live Drinking active"
                currentHour in 9 until 15 ->
                    "📍 Global location checked from Home · College/Office/Travel enables Live Drinking"
                currentHour >= 16 ->
                    "📍 After 4:00 PM IST · Global location confirmed at proof submission"
                else ->
                    eval?.let { "📍 ${it.statusMessage}" } ?: "📍 Managed via Home → Location & Verified Places"
            }
            card.addView(tv(globalPlaceLine, 11f, TEXT_SECONDARY).apply {
                setPadding(dp(2), 0, dp(2), dp(8))
            })

            // Active Slot Panel
            if (activeSlot != null) {
                val mapped = DietHealthDashboardState.mapHydrationSlot(activeSlot, currentHour, draft)
                val slotPanel = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = DietHealthDashboardState.cardDrawable(
                        density,
                        CARD_SECONDARY,
                        if (mapped.isCurrentHour) WATER_BLUE else BORDER,
                        14
                    )
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    layoutParams = matchWrap().apply { bottomMargin = dp(10) }
                }

                // Slot info row: scheduled slot, deadline, status, earned points
                val slotMetaRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = matchWrap().apply { bottomMargin = dp(8) }
                }
                val slotLeft = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                slotLeft.addView(
                    tv(
                        "Slot: ${mapped.windowRangeLabel}" + if (mapped.isCurrentHour) " · NOW" else "",
                        13f,
                        TEXT_PRIMARY,
                        bold = true
                    )
                )
                val evidenceStatusText = resolveEvidenceStatusLabel(
                    mapped = mapped,
                    isLiveModeForSlot = hydrationMode == "LIVE_DRINKING"
                )
                slotLeft.addView(
                    tv(
                        "Deadline: ${mapped.deadlineLabel} • $evidenceStatusText • ${mapped.pointsLabel}",
                        11f,
                        TEXT_SECONDARY
                    ).apply { setPadding(0, dp(2), 0, 0) }
                )
                slotMetaRow.addView(slotLeft)
                slotMetaRow.addView(statusBadge(mapped.displayStatus.label, mapped.displayStatus.colorHex))
                slotPanel.addView(slotMetaRow)

                when (mapped.displayStatus) {
                    DietHealthDashboardState.HydrationDisplayStatus.APPROVED -> {
                        slotPanel.addView(
                            tv(
                                "✓ Verified by Gemma Vision. +1 point credited to your verified score.",
                                12f,
                                ACCENT_GREEN,
                                bold = true
                            )
                        )
                    }
                    DietHealthDashboardState.HydrationDisplayStatus.EXEMPT -> {
                        slotPanel.addView(
                            tv(
                                "Authorized schedule exemption active for this hour. No water check required.",
                                11.5f,
                                WARNING
                            )
                        )
                    }
                    DietHealthDashboardState.HydrationDisplayStatus.SUBMITTED -> {
                        renderSubmittedHydrationReviewPanel(slotPanel, activeSlot)
                    }
                    else -> {
                        // Hydration Method Selector: Transparent Bottle / Glass vs Live Drinking Capture (Opaque / Verified Place)
                        val modeRow = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutParams = matchWrap().apply { bottomMargin = dp(10) }
                        }
                        val isTwoPhoto = hydrationMode != "LIVE_DRINKING"
                        val tabPhoto = TextView(activity).apply {
                            text = "Transparent Bottle / Glass"
                            textSize = 11f
                            setTypeface(typeface, Typeface.BOLD)
                            gravity = Gravity.CENTER
                            minHeight = dp(40)
                            setTextColor(Color.parseColor(if (isTwoPhoto) "#030907" else TEXT_SECONDARY))
                            tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
                            background = DietHealthDashboardState.cardDrawable(
                                density,
                                if (isTwoPhoto) ACCENT_GREEN else CARD_PRIMARY,
                                if (isTwoPhoto) ACCENT_GREEN else BORDER,
                                10
                            )
                            setPadding(dp(8), dp(6), dp(8), dp(6))
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
                            setOnClickListener {
                                if (!isHydrationSubmitting) {
                                    hydrationMode = "TWO_PHOTO"
                                    renderAll(animate = false)
                                }
                            }
                        }
                        val tabLive = TextView(activity).apply {
                            text = "Live Drinking Capture"
                            textSize = 11f
                            setTypeface(typeface, Typeface.BOLD)
                            gravity = Gravity.CENTER
                            minHeight = dp(40)
                            setTextColor(Color.parseColor(if (!isTwoPhoto) "#030907" else TEXT_SECONDARY))
                            tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
                            background = DietHealthDashboardState.cardDrawable(
                                density,
                                if (!isTwoPhoto) WATER_BLUE else CARD_PRIMARY,
                                if (!isTwoPhoto) WATER_BLUE else BORDER,
                                10
                            )
                            setPadding(dp(8), dp(6), dp(8), dp(6))
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            setOnClickListener {
                                if (!isHydrationSubmitting) {
                                    hydrationMode = "LIVE_DRINKING"
                                    renderAll(animate = false)
                                }
                            }
                        }
                        modeRow.addView(tabPhoto)
                        modeRow.addView(tabLive)
                        slotPanel.addView(modeRow)

                        if (isTwoPhoto) {
                            // Two distinct photo actions: Before-water photo & After-water photo
                            val hasBefore = !hydrationBeforePath.isNullOrBlank() && File(hydrationBeforePath!!).exists()
                            val hasAfter = !hydrationAfterPath.isNullOrBlank() && File(hydrationAfterPath!!).exists()

                            val photosFrame = FrameLayout(activity).apply {
                                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
                            }
                            val photosRow = LinearLayout(activity).apply {
                                orientation = LinearLayout.HORIZONTAL
                                layoutParams = FrameLayout.LayoutParams(
                                    FrameLayout.LayoutParams.MATCH_PARENT,
                                    FrameLayout.LayoutParams.WRAP_CONTENT
                                )
                            }
                            photosRow.addView(
                                buildWaterPhotoTile(
                                    title = "Before-Water Photo",
                                    subtitle = "Filled bottle/glass before drinking",
                                    buttonLabel = if (hasBefore) "Retake Before" else "Capture Before-Water",
                                    accentHex = WATER_BLUE,
                                    softBgHex = WATER_BLUE_SOFT,
                                    photoPath = hydrationBeforePath,
                                    step = "BEFORE",
                                    activeSlot = activeSlot,
                                    rightMarginDp = 8
                                )
                            )
                            photosRow.addView(
                                buildWaterPhotoTile(
                                    title = "After-Water Photo",
                                    subtitle = "Empty/lowered level after drinking",
                                    buttonLabel = if (hasAfter) "Retake After" else "Capture After-Water",
                                    accentHex = ACCENT_GREEN,
                                    softBgHex = ACCENT_GREEN_SOFT,
                                    photoPath = hydrationAfterPath,
                                    step = "AFTER",
                                    activeSlot = activeSlot,
                                    rightMarginDp = 0
                                )
                            )
                            photosFrame.addView(photosRow)
                            ProcessingBlurOverlayHelper.applyOverlay(
                                context = activity,
                                container = photosFrame,
                                contentView = photosRow,
                                isProcessing = isHydrationSubmitting,
                                statusText = hydrationProgressLog.lastOrNull()?.take(48) ?: "Analysing evidence…"
                            )
                            slotPanel.addView(photosFrame)

                            // Duplicate prevention & submission readiness bar
                            val sameHash = hasBefore && hasAfter &&
                                !hydrationBeforeSha256.isNullOrBlank() &&
                                hydrationBeforeSha256 == hydrationAfterSha256
                            val readyToSubmit = hasBefore && hasAfter && !sameHash && !isHydrationSubmitting

                            if (sameHash) {
                                slotPanel.addView(
                                    tv(
                                        "Duplicate image detected — capture two distinct photos (full bottle/glass, then empty).",
                                        11f,
                                        ERROR,
                                        bold = true
                                    ).apply { setPadding(0, 0, 0, dp(8)) }
                                )
                            }

                            val submitBtn = TextView(activity).apply {
                                text = when {
                                    isHydrationSubmitting -> "Validating with Gemma Vision..."
                                    readyToSubmit -> "Submit 2/2 Water Evidence (+1 pt on approval)"
                                    hasBefore -> "Capture After-Water Photo to Submit (1/2)"
                                    hasAfter -> "Capture Before-Water Photo to Submit (1/2)"
                                    else -> "Capture Both Before & After Photos (0/2)"
                                }
                                textSize = 12.5f
                                setTypeface(typeface, Typeface.BOLD)
                                gravity = Gravity.CENTER
                                minHeight = dp(48)
                                setTextColor(Color.parseColor(if (readyToSubmit) "#030907" else TEXT_SECONDARY))
                                tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
                                background = DietHealthDashboardState.cardDrawable(
                                    density,
                                    if (readyToSubmit) ACCENT_GREEN else CARD_PRIMARY,
                                    if (readyToSubmit) ACCENT_GREEN else BORDER,
                                    12
                                )
                                setPadding(dp(12), dp(10), dp(12), dp(10))
                                isEnabled = readyToSubmit
                                setOnClickListener {
                                    submitHydrationEvidence(activeSlot)
                                }
                            }
                            slotPanel.addView(submitBtn)
                        } else {
                            // Live Drinking Capture (Opaque/Coloured bottle or 9AM-3PM verified College/Office/Travel)
                            slotPanel.addView(
                                tv(
                                    "Recommended for opaque/coloured bottles or during 9 AM–3 PM at a confirmed College, Office or Travel place. Volume is never fabricated.",
                                    11f,
                                    TEXT_SECONDARY
                                ).apply { setPadding(0, 0, 0, dp(8)) }
                            )
                            val validPaths = liveClipPaths.filter { File(it).exists() && File(it).length() > 0L }
                            val hasClip = validPaths.size >= 3

                            val clipFrame = FrameLayout(activity).apply {
                                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
                            }
                            val clipRow = LinearLayout(activity).apply {
                                orientation = LinearLayout.HORIZONTAL
                                layoutParams = FrameLayout.LayoutParams(
                                    FrameLayout.LayoutParams.MATCH_PARENT,
                                    FrameLayout.LayoutParams.WRAP_CONTENT
                                )
                            }
                            if (validPaths.isNotEmpty()) {
                                validPaths.take(4).forEachIndexed { idx, pPath ->
                                    val clipFile = File(pPath)
                                    if (clipFile.isFile && clipFile.length() > 0L) {
                                        val iv = ImageView(activity).apply {
                                            scaleType = ImageView.ScaleType.CENTER_CROP
                                            background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER, 8)
                                            clipToOutline = true
                                            layoutParams = LinearLayout.LayoutParams(0, dp(68), 1f).apply {
                                                if (idx < validPaths.take(4).lastIndex) rightMargin = dp(6)
                                            }
                                        }
                                        ImageDecodeOptimizer.loadFileIntoImageViewAsync(clipFile, iv, 160, 160)
                                        clipRow.addView(iv)
                                    }
                                }
                            } else {
                                clipRow.addView(
                                    tv(
                                        "No live drinking clip recorded yet. Tap below to record a short front-camera sequence.",
                                        11.5f,
                                        TEXT_SECONDARY
                                    ).apply {
                                        setPadding(dp(10), dp(12), dp(10), dp(12))
                                        background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER_SUBTLE, 10)
                                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                                    }
                                )
                            }
                            clipFrame.addView(clipRow)
                            ProcessingBlurOverlayHelper.applyOverlay(
                                context = activity,
                                container = clipFrame,
                                contentView = clipRow,
                                isProcessing = isHydrationSubmitting && validPaths.isNotEmpty(),
                                statusText = hydrationProgressLog.lastOrNull()?.take(48) ?: "Analysing clip…"
                            )
                            slotPanel.addView(clipFrame)

                            val openClipBtn = TextView(activity).apply {
                                text = if (hasClip) "Retake Live Drinking Clip (${validPaths.size} frames)" else "Open Live Drinking Capture (Front Camera)"
                                textSize = 12f
                                setTypeface(typeface, Typeface.BOLD)
                                gravity = Gravity.CENTER
                                minHeight = dp(46)
                                setTextColor(Color.parseColor(WATER_BLUE))
                                background = DietHealthDashboardState.cardDrawable(density, WATER_BLUE_SOFT, WATER_BLUE, 10)
                                setPadding(dp(10), dp(8), dp(10), dp(8))
                                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
                                isEnabled = !isHydrationSubmitting
                                setOnClickListener {
                                    launchLiveDrinkingCamera(activeSlot)
                                }
                            }
                            slotPanel.addView(openClipBtn)

                            val submitClipBtn = TextView(activity).apply {
                                val readyClip = hasClip && !isHydrationSubmitting
                                text = when {
                                    isHydrationSubmitting -> "Analysing Live Drinking Capture..."
                                    readyClip -> "Submit Live Capture (+1 pt on AI approval)"
                                    else -> "Record Live Drinking Clip First"
                                }
                                textSize = 12.5f
                                setTypeface(typeface, Typeface.BOLD)
                                gravity = Gravity.CENTER
                                minHeight = dp(48)
                                setTextColor(Color.parseColor(if (readyClip) "#030907" else TEXT_SECONDARY))
                                tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
                                background = DietHealthDashboardState.cardDrawable(
                                    density,
                                    if (readyClip) ACCENT_GREEN else CARD_PRIMARY,
                                    if (readyClip) ACCENT_GREEN else BORDER,
                                    12
                                )
                                setPadding(dp(12), dp(10), dp(12), dp(10))
                                isEnabled = readyClip
                                setOnClickListener {
                                    submitLiveDrinkingEvidence(activeSlot)
                                }
                            }
                            slotPanel.addView(submitClipBtn)
                        }
                    }
                }

                // Live pipeline status from EvidencePipelineRepository (single source of truth)
                val hydrationPipeRec = EvidencePipelineRepository.recordsFlow.value.firstOrNull {
                    (it.category.equals("HYDRATION", ignoreCase = true) || it.taskType.contains("HYDRATION", ignoreCase = true)) &&
                        (it.activityId == activeSlot.slotId || it.date == db.nowDate()) &&
                        (it.hasActiveWork || it.retryRequired || it.lastError.isNotBlank())
                }
                if (hydrationPipeRec != null) {
                    val isErr = hydrationPipeRec.retryRequired || hydrationPipeRec.failureKind != UploadFailureKind.NONE
                    val errTxt = UploadDiagnosticsPanelView.sanitizeDiagnosticError(hydrationPipeRec.lastError)
                    val ackTxt = if (hydrationPipeRec.isReceiptConfirmed) "Receipt Confirmed" else "Receipt Pending"
                    val pipeSummary = buildString {
                        append("Pipeline Stage ${hydrationPipeRec.currentStage.stepNumber}/7: ${hydrationPipeRec.currentStage.displayName}")
                        append(" · $ackTxt")
                        if (errTxt.isNotBlank()) append("\n$errTxt")
                    }
                    slotPanel.addView(
                        tv(
                            pipeSummary,
                            10.5f,
                            if (isErr) ERROR else WATER_BLUE,
                            bold = true
                        ).apply {
                            tag = "sr_hydration_pipeline_status"
                            setPadding(dp(8), dp(6), dp(8), dp(6))
                            background = DietHealthDashboardState.cardDrawable(
                                density,
                                CARD_PRIMARY,
                                if (isErr) ERROR else WATER_BLUE,
                                8
                            )
                            layoutParams = matchWrap().apply { topMargin = dp(8) }
                            setOnClickListener {
                                EvidenceProcessingTrackerDialog(activity, hydrationPipeRec.submissionId).show()
                            }
                        }
                    )
                }

                // Live submission progress log (if active/recent)
                if (hydrationProgressLog.isNotEmpty()) {
                    val logBox = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER_SUBTLE, 10)
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        layoutParams = matchWrap().apply { topMargin = dp(8) }
                    }
                    hydrationProgressLog.takeLast(4).forEach { entry ->
                        logBox.addView(tv("• $entry", 10.5f, TEXT_SECONDARY))
                    }
                    slotPanel.addView(logBox)
                }

                card.addView(slotPanel)
            }

            // E. Compact Expandable Hourly Schedule Timeline
            renderExpandableHourlyTimeline(card, summary, currentHour, draft)

            hydrationCardHost.addView(card)
        }

        private fun buildWaterPhotoTile(
            title: String,
            subtitle: String,
            buttonLabel: String,
            accentHex: String,
            softBgHex: String,
            photoPath: String?,
            step: String,
            activeSlot: HydrationSlot,
            rightMarginDp: Int
        ): View {
            val file = photoPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
            val tile = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(
                    density,
                    CARD_PRIMARY,
                    if (file != null) accentHex else BORDER,
                    12
                )
                setPadding(dp(10), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(rightMarginDp)
                }
            }

            tile.addView(tv(title, 11.5f, accentHex, bold = true))
            tile.addView(tv(subtitle, 10f, TEXT_SECONDARY).apply { setPadding(0, dp(2), 0, dp(8)) })

            if (file != null && file.isFile && file.length() > 0L) {
                val thumbView = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = "$title preview"
                    background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER, 8)
                    clipToOutline = true
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(84)
                    ).apply { bottomMargin = dp(8) }
                    setOnClickListener { showPhotoPreviewDialog(title, file.absolutePath) }
                }
                ImageDecodeOptimizer.loadFileIntoImageViewAsync(file, thumbView, 220, 220)
                NavigationTransitions.animateDetailReveal(thumbView)
                tile.addView(thumbView)
            }

            val btnCapture = TextView(activity).apply {
                text = buttonLabel
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dp(44)
                setTextColor(Color.parseColor(if (file == null) accentHex else TEXT_PRIMARY))
                tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
                background = DietHealthDashboardState.cardDrawable(density, softBgHex, accentHex, 10)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                setOnClickListener {
                    launchHydrationCamera(step, activeSlot)
                }
            }
            tile.addView(btnCapture)

            if (file != null) {
                tile.addView(tv("Remove photo", 10.5f, ERROR, bold = true).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(8), dp(6), dp(2))
                    setOnClickListener {
                        HydrationManager.deleteDraftPhoto(activity, step)
                        loadDraft()
                        renderAll(animate = true)
                    }
                })
            }

            return tile
        }

        private fun launchHydrationCamera(step: String, activeSlot: HydrationSlot) {
            selectedSlotForCapture = activeSlot
            val intent = Intent(activity, HydrationCameraActivity::class.java).apply {
                putExtra(HydrationCameraActivity.EXTRA_CAPTURE_STEP, step)
                putExtra(HydrationCameraActivity.EXTRA_SLOT_ID, activeSlot.slotId)
                putExtra(HydrationCameraActivity.EXTRA_TIME_LABEL, activeSlot.timeLabel)
            }
            NavigationTransitions.startActivityWithTransition(activity, intent, 517)
        }

        private fun resolveEvidenceStatusLabel(
            mapped: DietHealthDashboardState.HydrationSlotDisplay,
            isLiveModeForSlot: Boolean
        ): String {
            val validLiveFrames = if (liveClipSlotId.isNullOrBlank() || liveClipSlotId == mapped.slot.slotId) {
                liveClipPaths.count { File(it).exists() && File(it).length() > 0L }
            } else {
                0
            }
            if (!isLiveModeForSlot && validLiveFrames == 0) {
                return mapped.evidenceStatusLabel
            }
            return when (mapped.displayStatus) {
                DietHealthDashboardState.HydrationDisplayStatus.APPROVED -> "Verified"
                DietHealthDashboardState.HydrationDisplayStatus.SUBMITTED -> "Live Clip Awaiting AI"
                DietHealthDashboardState.HydrationDisplayStatus.OPEN,
                DietHealthDashboardState.HydrationDisplayStatus.UPCOMING -> when {
                    validLiveFrames >= 3 -> "Live Clip Ready ($validLiveFrames frames)"
                    validLiveFrames > 0 -> "Live Clip ($validLiveFrames/4 frames)"
                    else -> "Live Capture Ready"
                }
                else -> mapped.evidenceStatusLabel
            }
        }

        private fun launchLiveDrinkingCamera(activeSlot: HydrationSlot) {
            selectedSlotForCapture = activeSlot
            val intent = Intent(activity, LiveDrinkingCameraActivity::class.java).apply {
                putExtra(LiveDrinkingCameraActivity.EXTRA_SLOT_ID, activeSlot.slotId)
                putExtra(LiveDrinkingCameraActivity.EXTRA_TIME_LABEL, activeSlot.timeLabel)
                putExtra(LiveDrinkingCameraActivity.EXTRA_CONTAINER_TYPE, liveContainerType)
            }
            NavigationTransitions.startActivityWithTransition(activity, intent, LiveDrinkingCameraActivity.REQUEST_CODE)
        }

        private fun confirmLocationAndAction(
            activeSlot: HydrationSlot,
            defaultCollege: Boolean = false,
            onConfirmed: (org.json.JSONObject) -> Unit
        ) {
            VerifiedPlacesManager.requestForegroundFix(activity) { denied, lat, lon, acc ->
                uiHandler.post {
                    val places = VerifiedPlacesManager.getSavedPlaces(activity)
                    val hour = HydrationManager.getCurrentHourIst()
                    val eval = VerifiedPlacesManager.evaluateLocation(
                        places = places,
                        latitude = lat,
                        longitude = lon,
                        accuracyMeters = acc,
                        permissionDenied = denied,
                        istHour = hour,
                        maxGpsAccuracyMeters = VerifiedPlacesManager.configuredMaxGpsAccuracyMeters(activity)
                    )
                    latestLocationEval = eval
                    if (hour < 16 && !defaultCollege && eval.state != VerifiedPlacesManager.LocationState.LOCATION_VERIFIED) {
                        onConfirmed(eval.toLocationContextJson(confirmedByUser = false))
                        return@post
                    }
                    if (eval.latitude == null || eval.longitude == null) {
                        android.app.AlertDialog.Builder(activity)
                            .setTitle("GPS Location Unavailable")
                            .setMessage("Real GPS coordinates could not be captured (${eval.statusMessage}).\n\nNo location will be fabricated. You can preserve your hydration evidence with location marked UNAVAILABLE (no points awarded until verified) or retry GPS.")
                            .setPositiveButton("Preserve Evidence (UNAVAILABLE)") { _, _ ->
                                onConfirmed(
                                    eval.toLocationContextJson(confirmedByUser = false)
                                        .put("location_status", "UNAVAILABLE")
                                        .put("gps_unavailable", true)
                                )
                            }
                            .setNeutralButton("Cancel", null)
                            .show()
                        return@post
                    }
                    val matchedLabel = eval.matchedPlace?.let { "${it.placeName} (${it.category.name})" } ?: "Current GPS Location"
                    val msg = buildString {
                        appendLine("Detected location: ${eval.statusMessage}")
                        if (hour >= 16) {
                            appendLine()
                            append("After 4:00 PM IST, confirm your location associated with this hydration submission:")
                        } else {
                            appendLine()
                            append("Confirm location metadata to attach with your drinking evidence:")
                        }
                    }
                    val dlg = android.app.AlertDialog.Builder(activity)
                        .setTitle("Confirm Hydration Location")
                        .setMessage(msg)
                        .setPositiveButton("Confirm ($matchedLabel)") { _, _ ->
                            onConfirmed(eval.toLocationContextJson(confirmedByUser = true))
                        }
                        .setNeutralButton("Cancel", null)
                    dlg.show()
                }
            }
        }

        private fun submitLiveDrinkingEvidence(activeSlot: HydrationSlot) {
            val files = liveClipPaths.map { File(it) }.filter { it.exists() && it.length() > 0L }
            if (files.size < 3) {
                Toast.makeText(activity, "Capture a complete Live Drinking sequence first.", Toast.LENGTH_SHORT).show()
                return
            }
            val capAt = liveCapturedAt ?: DietHealthDashboardState.formatIsoUtcNow()
            confirmLocationAndAction(activeSlot, defaultCollege = false) { locContext ->
                isHydrationSubmitting = true
                hydrationProgressLog.clear()
                hydrationProgressLog.add("Saved locally — preparing live drinking clip for validation…")
                renderAll(animate = false)

                CoroutineScope(Dispatchers.Main).launch {
                    val res = HydrationManager.submitLiveDrinkingAndValidate(
                        context = activity,
                        slotId = activeSlot.slotId,
                        containerType = liveContainerType,
                        frameFiles = files,
                        frameHashes = liveClipHashes,
                        capturedAtIso = capAt,
                        personDetected = livePersonDetected,
                        motionDetected = liveMotionDetected,
                        locationContext = locContext,
                        onProgress = { msg ->
                            uiHandler.post {
                                hydrationProgressLog.add(msg)
                                renderAll(animate = false)
                            }
                        }
                    )
                    isHydrationSubmitting = false
                    res.onSuccess { decision ->
                        if (decision.validationStatus == HydrationValidationStatus.APPROVED) {
                            pendingWaterVerifiedPulse = true
                            liveClipSlotId = null
                            liveClipPaths = emptyList()
                            liveClipHashes = emptyList()
                        }
                        val toastMsg = when (decision.analysisState) {
                            WaterAnalysisState.AWAITING_CONFIRMATION ->
                                "On-device AI analysis ready (${decision.estimatedGlasses} glass / ${decision.estimatedMl} ml). Confirm water quantity to save."
                            WaterAnalysisState.UNCLEAR_NEEDS_MANUAL ->
                                "Saved locally — waiting for PC server. Confirm water quantity manually to complete."
                            else ->
                                "Live Drinking ${decision.validationStatus.name}: ${decision.explanation}"
                        }
                        Toast.makeText(activity, toastMsg, Toast.LENGTH_LONG).show()
                    }.onFailure { err ->
                        pendingWaterVerifiedPulse = false
                        Toast.makeText(activity, err.message ?: "Live drinking submission failed.", Toast.LENGTH_LONG).show()
                    }
                    renderAll(animate = true)
                }
            }
        }

        private fun submitHydrationEvidence(activeSlot: HydrationSlot) {
            val bPath = hydrationBeforePath ?: return
            val aPath = hydrationAfterPath ?: return
            val bFile = File(bPath)
            val aFile = File(aPath)
            val bTime = hydrationBeforeCapturedAt ?: DietHealthDashboardState.formatIsoUtcNow()
            val aTime = hydrationAfterCapturedAt ?: DietHealthDashboardState.formatIsoUtcNow()

            confirmLocationAndAction(activeSlot, defaultCollege = false) { locContext ->
                isHydrationSubmitting = true
                hydrationProgressLog.clear()
                hydrationProgressLog.add("Starting preflight & Gemma Vision check...")
                renderAll(animate = false)

                CoroutineScope(Dispatchers.Main).launch {
                    val res = HydrationManager.submitAndValidate(
                        context = activity,
                        slotId = activeSlot.slotId,
                        beforeFile = bFile,
                        afterFile = aFile,
                        beforeIsoTime = bTime,
                        afterIsoTime = aTime,
                        locationContext = locContext,
                        onProgress = { msg ->
                            uiHandler.post {
                                hydrationProgressLog.add(msg)
                                renderAll(animate = false)
                            }
                        }
                    )
                    isHydrationSubmitting = false
                    res.onSuccess { decision ->
                        val msg = if (decision.analysisState == WaterAnalysisState.AWAITING_CONFIRMATION) {
                            "AI estimate ready: ${decision.estimatedGlasses} glass (${decision.estimatedMl} ml). Tap Confirm Result to save."
                        } else {
                            "Water intake could not be confidently estimated. Confirm quantity or retry analysis."
                        }
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                    }.onFailure { err ->
                        pendingWaterVerifiedPulse = false
                        Toast.makeText(activity, err.message ?: "Hydration analysis failed. Retry or confirm manually.", Toast.LENGTH_LONG).show()
                    }
                    loadDraft()
                    renderAll(animate = true)
                }
            }
        }

        private fun renderSubmittedHydrationReviewPanel(slotPanel: LinearLayout, activeSlot: HydrationSlot) {
            val job = HydrationManager.getOrHydrateAnalysisJob(activity, activeSlot.slotId)
            val isProcessing = isHydrationSubmitting || job?.state == WaterAnalysisState.PROCESSING

            if (isProcessing) {
                val progressText = hydrationProgressLog.lastOrNull()
                    ?: job?.statusText
                    ?: "Analyzing water photos with Gemma Vision..."
                slotPanel.addView(
                    tv(
                        "Analyzing water intake…",
                        12.5f,
                        WATER_BLUE,
                        bold = true
                    ).apply { setPadding(0, 0, 0, dp(4)) }
                )
                slotPanel.addView(
                    tv(
                        progressText,
                        11.5f,
                        TEXT_SECONDARY
                    ).apply { setPadding(0, 0, 0, dp(8)) }
                )
                return
            }

            val decision = job?.decision
            val isUnclearOrFailed = decision == null ||
                job?.state == WaterAnalysisState.UNCLEAR_NEEDS_MANUAL ||
                job?.state == WaterAnalysisState.FAILED

            if (isUnclearOrFailed) {
                slotPanel.addView(
                    tv(
                        "Water intake could not be confidently estimated.",
                        12.5f,
                        WARNING,
                        bold = true
                    ).apply { setPadding(0, 0, 0, dp(4)) }
                )
                val detail = job?.errorMessage
                    ?: decision?.errorMessage
                    ?: decision?.explanation?.takeIf { it.isNotBlank() && it != "Water intake could not be confidently estimated." }
                    ?: "Confirm the quantity you drank below or retry AI analysis."
                slotPanel.addView(
                    tv(
                        detail,
                        11f,
                        TEXT_SECONDARY
                    ).apply { setPadding(0, 0, 0, dp(10)) }
                )
            } else if (decision != null) {
                val summaryCard = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, ACCENT_GREEN, 10)
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    layoutParams = matchWrap().apply { bottomMargin = dp(10) }
                }
                summaryCard.addView(
                    tv(
                        "AI Estimate Ready — Confirm to Save",
                        12f,
                        ACCENT_GREEN,
                        bold = true
                    )
                )
                val waterCheck = if (decision.isDrinkingWater) "Drinking water detected" else "Unclear"
                summaryCard.addView(
                    tv(
                        "$waterCheck • Container: ${decision.containerType} • Est: ${decision.estimatedGlasses} glass (${decision.estimatedMl} ml)",
                        11.5f,
                        TEXT_PRIMARY
                    ).apply { setPadding(0, dp(4), 0, dp(2)) }
                )
                summaryCard.addView(
                    tv(
                        "Confidence: ${decision.confidence} • Source: ${decision.provider}",
                        10.5f,
                        TEXT_SECONDARY
                    )
                )
                if (decision.explanation.isNotBlank()) {
                    summaryCard.addView(
                        tv(
                            decision.explanation,
                            10.5f,
                            TEXT_SECONDARY
                        ).apply { setPadding(0, dp(4), 0, 0) }
                    )
                }
                slotPanel.addView(summaryCard)
            }

            val defaultGlasses = decision?.estimatedGlasses?.coerceIn(1, 4) ?: 1
            val defaultMl = decision?.estimatedMl?.coerceIn(50, 2000) ?: (defaultGlasses * 250)
            val defaultContainer = decision?.containerType?.takeIf { it.isNotBlank() && it != "UNKNOWN" } ?: "GLASS"

            // Primary action: Confirm Result
            val confirmBtn = TextView(activity).apply {
                text = if (isUnclearOrFailed) {
                    "Confirm Result ($defaultGlasses glass · $defaultMl ml)"
                } else {
                    "Confirm Result ($defaultGlasses glass · $defaultMl ml · +1 pt)"
                }
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dp(46)
                setTextColor(Color.parseColor("#030907"))
                tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
                background = DietHealthDashboardState.cardDrawable(density, ACCENT_GREEN, ACCENT_GREEN, 12)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
                setOnClickListener {
                    confirmHydrationResult(
                        activeSlot = activeSlot,
                        submissionId = job?.submissionId ?: activeSlot.submissionId,
                        glasses = defaultGlasses,
                        ml = defaultMl,
                        containerType = defaultContainer,
                        manualOverride = isUnclearOrFailed
                    )
                }
            }
            slotPanel.addView(confirmBtn)

            // Secondary row: Edit Quantity + Retry Analysis
            val secondaryRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = matchWrap()
            }
            val editBtn = TextView(activity).apply {
                text = "Edit Quantity"
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dp(42)
                setTextColor(Color.parseColor(WATER_BLUE))
                background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, WATER_BLUE, 10)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(6)
                }
                setOnClickListener {
                    showEditHydrationQuantityDialog(
                        activeSlot = activeSlot,
                        submissionId = job?.submissionId ?: activeSlot.submissionId,
                        initialGlasses = defaultGlasses,
                        initialContainer = defaultContainer
                    )
                }
            }
            val retryBtn = TextView(activity).apply {
                text = "Retry Analysis"
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dp(42)
                setTextColor(Color.parseColor(WARNING))
                background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, WARNING, 10)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    retryHydrationAnalysisForSlot(activeSlot)
                }
            }
            secondaryRow.addView(editBtn)
            secondaryRow.addView(retryBtn)
            slotPanel.addView(secondaryRow)
        }

        private fun confirmHydrationResult(
            activeSlot: HydrationSlot,
            submissionId: String?,
            glasses: Int,
            ml: Int,
            containerType: String,
            manualOverride: Boolean
        ) {
            CoroutineScope(Dispatchers.Main).launch {
                val res = HydrationManager.confirmHydrationSubmission(
                    context = activity,
                    slotId = activeSlot.slotId,
                    submissionId = submissionId,
                    confirmedGlasses = glasses,
                    confirmedMl = ml,
                    containerType = containerType,
                    manualOverride = manualOverride
                )
                res.onSuccess { logged ->
                    if (logged > 0) {
                        pendingWaterVerifiedPulse = true
                        Toast.makeText(
                            activity,
                            "Saved: $glasses glass ($ml ml). Hydration updated!",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(activity, "Already confirmed for this slot.", Toast.LENGTH_SHORT).show()
                    }
                }.onFailure { err ->
                    Toast.makeText(activity, err.message ?: "Failed to save hydration.", Toast.LENGTH_LONG).show()
                }
                loadDraft()
                renderAll(animate = true)
            }
        }

        private fun showEditHydrationQuantityDialog(
            activeSlot: HydrationSlot,
            submissionId: String?,
            initialGlasses: Int,
            initialContainer: String
        ) {
            val options = arrayOf(
                "1 glass (250 ml)",
                "2 glasses (500 ml)",
                "3 glasses (750 ml)",
                "4 glasses (1000 ml)"
            )
            var selectedIdx = (initialGlasses - 1).coerceIn(0, options.lastIndex)
            AlertDialog.Builder(activity)
                .setTitle("Confirm Water Quantity")
                .setSingleChoiceItems(options, selectedIdx) { _, which ->
                    selectedIdx = which
                }
                .setPositiveButton("Save & Confirm") { _, _ ->
                    val chosenGlasses = selectedIdx + 1
                    val chosenMl = chosenGlasses * 250
                    confirmHydrationResult(
                        activeSlot = activeSlot,
                        submissionId = submissionId,
                        glasses = chosenGlasses,
                        ml = chosenMl,
                        containerType = initialContainer,
                        manualOverride = true
                    )
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        private fun retryHydrationAnalysisForSlot(activeSlot: HydrationSlot) {
            isHydrationSubmitting = true
            hydrationProgressLog.clear()
            hydrationProgressLog.add("Retrying water analysis...")
            renderAll(animate = false)

            CoroutineScope(Dispatchers.Main).launch {
                val res = HydrationManager.retryHydrationAnalysis(
                    context = activity,
                    slotId = activeSlot.slotId,
                    onProgress = { msg ->
                        uiHandler.post {
                            hydrationProgressLog.add(msg)
                            renderAll(animate = false)
                        }
                    }
                )
                isHydrationSubmitting = false
                res.onSuccess { decision ->
                    val msg = if (decision.analysisState == WaterAnalysisState.AWAITING_CONFIRMATION) {
                        "AI estimate ready: ${decision.estimatedGlasses} glass (${decision.estimatedMl} ml)."
                    } else {
                        "Water intake could not be confidently estimated. Confirm quantity manually."
                    }
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(activity, err.message ?: "Retry failed.", Toast.LENGTH_LONG).show()
                }
                loadDraft()
                renderAll(animate = true)
            }
        }

        private fun renderExpandableHourlyTimeline(
            parent: LinearLayout,
            summary: DailyHydrationSummary,
            currentHour: Int,
            draft: HydrationDraft
        ) {
            val missedCount = summary.slots.count { HydrationManager.isSlotMissed(it, currentHour) }
            val toggleRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER_SUBTLE, 12)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener {
                    isHourlyTimelineExpanded = !isHourlyTimelineExpanded
                    renderSectionsNow(SECTION_HYDRATION, animate = true)
                }
            }
            val toggleTextCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            toggleTextCol.addView(tv("Today's Hourly Schedule Checklist", 12.5f, TEXT_PRIMARY, bold = true))
            toggleTextCol.addView(
                tv(
                    "${summary.acceptedChecks} approved • ${summary.pendingChecks} submitted • $missedCount missed • Next: ${summary.nextReminder}",
                    10.5f,
                    TEXT_SECONDARY
                )
            )
            toggleRow.addView(toggleTextCol)
            toggleRow.addView(
                tv(
                    if (isHourlyTimelineExpanded) "Hide ▲" else "Expand ▼",
                    11f,
                    WATER_BLUE,
                    bold = true
                )
            )
            parent.addView(toggleRow)

            if (!isHourlyTimelineExpanded) return

            val timelineWrap = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = matchWrap().apply { topMargin = dp(8) }
            }

            summary.slots.forEach { slot ->
                val mapped = DietHealthDashboardState.mapHydrationSlot(slot, currentHour, draft)
                val rowBg = if (mapped.isCurrentHour) WATER_BLUE_SOFT else CARD_SECONDARY
                val rowBorder = if (mapped.isCurrentHour) WATER_BLUE else BORDER_SUBTLE
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48)
                    background = DietHealthDashboardState.cardDrawable(density, rowBg, rowBorder, 10)
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    layoutParams = matchWrap().apply { bottomMargin = dp(6) }
                    setOnClickListener {
                        selectedSlotForCapture = slot
                        renderAll(animate = true)
                    }
                }

                val leftCol = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                leftCol.addView(
                    tv(
                        slot.timeLabel + if (mapped.isCurrentHour) "  •  CURRENT HOUR" else "",
                        12f,
                        if (mapped.isCurrentHour) WATER_BLUE else TEXT_PRIMARY,
                        bold = true
                    )
                )
                val rowEvidenceText = resolveEvidenceStatusLabel(
                    mapped = mapped,
                    isLiveModeForSlot = hydrationMode == "LIVE_DRINKING" && slot.slotId == (liveClipSlotId ?: selectedSlotForCapture?.slotId)
                )
                leftCol.addView(
                    tv(
                        "Due ${mapped.deadlineLabel} · $rowEvidenceText",
                        10.5f,
                        TEXT_SECONDARY
                    )
                )
                row.addView(leftCol)

                row.addView(
                    tv(
                        mapped.pointsLabel,
                        11f,
                        if (slot.pointsAwarded > 0) ACCENT_GREEN else TEXT_SECONDARY,
                        bold = true
                    ).apply { setPadding(dp(6), 0, dp(8), 0) }
                )
                row.addView(statusBadge(mapped.displayStatus.label, mapped.displayStatus.colorHex))
                timelineWrap.addView(row)
            }

            NavigationTransitions.animateDetailReveal(timelineWrap)
            parent.addView(timelineWrap)
        }

        // ═══════════════════════════════════════════════════════════════════════
        // F. DAILY HEALTH EVIDENCE (UNIFIED SECTION: MI FITNESS & SWEATCOIN)
        // ═══════════════════════════════════════════════════════════════════════
        private fun renderDailyHealthEvidenceSection() {
            val container = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER, 16)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                layoutParams = sectionParams(bottomDp = 14)
            }

            // Section Header + Floating Eye Toggle
            val headerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
            }
            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(tv("DAILY HEALTH EVIDENCE", 10.5f, ACCENT_GREEN, bold = true).apply {
                letterSpacing = 0.08f
            })
            titleCol.addView(tv("Mi Fitness & Sweatcoin Sync", 16f, TEXT_PRIMARY, bold = true))
            headerRow.addView(titleCol)

            val isEyeShowing = FloatingHealthAssistantController.isShowing()
            headerRow.addView(
                pillActionButton(
                    label = if (isEyeShowing) "Eye: ON" else "Eye: OFF",
                    textColor = if (isEyeShowing) ACCENT_GREEN else TEXT_SECONDARY,
                    bgHex = if (isEyeShowing) ACCENT_GREEN_SOFT else CARD_SECONDARY,
                    strokeHex = if (isEyeShowing) ACCENT_GREEN else BORDER
                ) {
                    if (FloatingHealthAssistantController.isShowing()) {
                        FloatingHealthAssistantController.hide()
                    } else {
                        FloatingHealthAssistantController.show(activity, db)
                    }
                    renderAll(animate = false)
                }
            )
            container.addView(headerRow)

            // Active Automation Banner (only shown when automation is running/paused)
            val engineState = HealthCaptureAutomationEngine.currentState
            if (engineState == HealthCaptureAutomationEngine.EngineState.RUNNING ||
                engineState == HealthCaptureAutomationEngine.EngineState.WAITING_FOR_APP ||
                engineState == HealthCaptureAutomationEngine.EngineState.PAUSED
            ) {
                val autoBanner = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = DietHealthDashboardState.cardDrawable(density, ACCENT_GREEN_SOFT, ACCENT_GREEN, 12)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = matchWrap().apply { bottomMargin = dp(10) }
                }
                autoBanner.addView(
                    tv(
                        "Capture ${engineState.name}: ${HealthCaptureAutomationEngine.navigationStatus}",
                        11.5f,
                        ACCENT_GREEN,
                        bold = true
                    ).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
                )
                autoBanner.addView(
                    pillActionButton("Stop", ERROR, ERROR_SOFT, ERROR) {
                        HealthCaptureAutomationEngine.stop()
                        renderAll(animate = false)
                    }
                )
                container.addView(autoBanner)
            }

            // Accessibility & MediaProjection Pre-flight Gate Status (honest disclosure)
            val gate = HealthNavigationPolicy.evaluateNavigationGate(activity)
            if (!gate.canStartAutomation) {
                val gateCard = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = DietHealthDashboardState.cardDrawable(density, WARNING_SOFT, WARNING, 12)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = matchWrap().apply { bottomMargin = dp(10) }
                }
                gateCard.addView(tv("AUTOMATION GATE: ${gate.blockingTitle.uppercase(Locale.US)}", 10.5f, WARNING, bold = true))
                gateCard.addView(tv(gate.blockingMessage, 11f, TEXT_PRIMARY).apply { setPadding(0, dp(3), 0, dp(6)) })
                val gateBtnRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                if (!gate.accessibilityEnabledInSettings || !gate.accessibilityServiceConnected) {
                    gateBtnRow.addView(
                        cardActionButton("Enable Accessibility", "#030907", WARNING, WARNING, rightMarginDp = 6) {
                            activity.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    )
                }
                if (!gate.mediaProjectionActive) {
                    gateBtnRow.addView(
                        cardActionButton("Grant Screen Capture", WATER_BLUE, WATER_BLUE_SOFT, WATER_BLUE, rightMarginDp = 0) {
                            NavigationTransitions.startActivityWithTransition(
                                activity,
                                Intent(activity, HealthScreenCaptureActivity::class.java)
                            )
                        }
                    )
                }
                gateCard.addView(gateBtnRow)
                container.addView(gateCard)
            }

            // Local Storage Disclosure, Step-by-Step Submission Guide, 4-Stage Lifecycle & Upload Evidence Button
            val todayIso = HealthEyeCycleManager.localDateIso()
            val allCaptures = HealthCaptureUploadManager.getAllCaptures(activity)
            val healthCaptures = allCaptures.filter {
                it.sourceApp.equals("MI_FITNESS", ignoreCase = true) || it.sourceApp.equals("SWEATCOIN", ignoreCase = true)
            }
            val todayHealthCaptures = healthCaptures.filter { it.isCapturedOnDate(todayIso) }
            val pendingMiToday = todayHealthCaptures.count { !it.isUploaded && it.sourceApp.equals("MI_FITNESS", ignoreCase = true) }
            val pendingSweatToday = todayHealthCaptures.count { !it.isUploaded && it.sourceApp.equals("SWEATCOIN", ignoreCase = true) }
            val pendingTodayTotal = pendingMiToday + pendingSweatToday

            val prevDayPendingCaptures = healthCaptures.filter { !it.isUploaded && !it.isCapturedOnDate(todayIso) }
            val pendingMiPrevDays = prevDayPendingCaptures.count { it.sourceApp.equals("MI_FITNESS", ignoreCase = true) }
            val pendingSweatPrevDays = prevDayPendingCaptures.count { it.sourceApp.equals("SWEATCOIN", ignoreCase = true) }
            val pendingPrevDaysTotal = pendingMiPrevDays + pendingSweatPrevDays
            val pendingTotal = pendingTodayTotal + pendingPrevDaysTotal

            val storageDir = HealthCaptureUploadManager.getEvidenceStorageDirectory(activity)
            val totalSavedBytes = todayHealthCaptures.sumOf { it.fileSizeBytes }
            val uploadSnap = HealthCaptureUploadManager.currentProgressSnapshot

            val capturedCount = todayHealthCaptures.size
            val uploadedCount = todayHealthCaptures.count {
                it.lifecycleState == HealthCaptureUploadManager.EvidenceLifecycleState.UPLOADED ||
                    it.lifecycleState == HealthCaptureUploadManager.EvidenceLifecycleState.ANALYZED ||
                    it.lifecycleState == HealthCaptureUploadManager.EvidenceLifecycleState.SYNCHRONIZED
            }
            val analyzedCount = todayHealthCaptures.count {
                it.lifecycleState == HealthCaptureUploadManager.EvidenceLifecycleState.ANALYZED ||
                    it.lifecycleState == HealthCaptureUploadManager.EvidenceLifecycleState.SYNCHRONIZED
            }
            val synchronizedCount = todayHealthCaptures.count {
                it.lifecycleState == HealthCaptureUploadManager.EvidenceLifecycleState.SYNCHRONIZED
            }

            val storageCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER_SUBTLE, 12)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = matchWrap().apply { bottomMargin = dp(12) }
                tag = "health_evidence_storage_disclosure"
            }
            storageCard.addView(tv("TODAY'S COLLECTION ($todayIso) & PENDING UPLOAD QUEUE", 10f, WATER_BLUE, bold = true).apply {
                letterSpacing = 0.06f
            })
            val queueSummaryLine = buildString {
                append("Captured today: $capturedCount (${totalSavedBytes / 1024L} KB) · Pending upload from today: $pendingTodayTotal")
                append("\nPending upload from previous days: $pendingPrevDaysTotal")
                if (pendingPrevDaysTotal > 0) {
                    append(" (Mi Fitness: $pendingMiPrevDays · Sweatcoin: $pendingSweatPrevDays)")
                }
            }
            storageCard.addView(
                tv(
                    queueSummaryLine,
                    10.5f,
                    TEXT_PRIMARY
                ).apply { setPadding(0, dp(3), 0, dp(4)) }
            )
            todayHealthCaptures.lastOrNull()?.let { latest ->
                storageCard.addView(
                    tv(
                        "Latest today: ${latest.file.name} · SHA-256: ${latest.sha256.take(16)}… · State: ${latest.lifecycleState.name}",
                        10f,
                        TEXT_SECONDARY
                    ).apply { setPadding(0, 0, 0, dp(4)) }
                )
            }
            storageCard.addView(
                tv(
                    "How submission works: 1) Tap Start Capture (auto-nav waits >=15s & verifies page markers) or use Floating Eye Capture. 2) Screenshots save locally with SHA-256 (CAPTURED) and auto-upload in background. 3) Tap Upload Evidence anytime to push pending files and verify backend receipt (UPLOADED -> ANALYZED -> SYNCHRONIZED).",
                    10f,
                    TEXT_SECONDARY
                ).apply { setPadding(0, 0, 0, dp(8)) }
            )

            // 4 Distinct Lifecycle Badges Row: CAPTURED -> UPLOADED -> ANALYZED -> SYNCHRONIZED
            storageCard.addView(
                buildFourStageLifecycleRow(
                    capturedCount = capturedCount,
                    uploadedCount = uploadedCount,
                    analyzedCount = analyzedCount,
                    synchronizedCount = synchronizedCount
                )
            )

            // Real Upload Byte/File Progress & Backend Receipt Acknowledgement
            val activeUploading = uploadSnap.isUploading ||
                HealthCaptureAutomationEngine.currentState == HealthCaptureAutomationEngine.EngineState.RUNNING
            val effTotalBytes = if (uploadSnap.isUploading && uploadSnap.totalBytes > 0L) {
                uploadSnap.totalBytes
            } else {
                HealthCaptureAutomationEngine.totalEvidenceBytes
            }
            val effSentBytes = if (uploadSnap.isUploading && uploadSnap.totalBytes > 0L) {
                uploadSnap.bytesUploaded
            } else {
                HealthCaptureAutomationEngine.uploadedEvidenceBytes
            }
            if (activeUploading || effTotalBytes > 0L) {
                val pct = if (effTotalBytes > 0L) ((effSentBytes * 100L) / effTotalBytes).toInt().coerceIn(0, 100) else 0
                val progressText = if (uploadSnap.isUploading) {
                    "Uploading ${uploadSnap.currentFileIndex}/${uploadSnap.totalFiles} (${uploadSnap.currentFileName}) · ${effSentBytes / 1024L} KB / ${effTotalBytes / 1024L} KB ($pct%)"
                } else {
                    HealthCaptureAutomationEngine.getOverallProgressText()
                }
                storageCard.addView(tv(progressText, 10.5f, WATER_BLUE, bold = true).apply { setPadding(0, dp(6), 0, dp(3)) })
                storageCard.addView(
                    ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        progress = pct
                        progressTintList = ColorStateList.valueOf(Color.parseColor(ACCENT_GREEN))
                        progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(BORDER_SUBTLE))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply {
                            bottomMargin = dp(6)
                        }
                    }
                )
            }

            val ackReceipt = uploadSnap.lastReceiptId.ifBlank { HealthCaptureAutomationEngine.lastReceiptId }
                .ifBlank { healthCaptures.lastOrNull { it.backendReceiptId.isNotBlank() }?.backendReceiptId.orEmpty() }
            if (ackReceipt.isNotBlank()) {
                storageCard.addView(
                    tv("Backend Receipt Acknowledged: $ackReceipt", 10.5f, ACCENT_GREEN, bold = true)
                        .apply { setPadding(0, dp(2), 0, dp(6)) }
                )
            } else if (!uploadSnap.lastError.isNullOrBlank()) {
                storageCard.addView(
                    tv("Last Upload Notice: ${UploadDiagnosticsPanelView.sanitizeDiagnosticError(uploadSnap.lastError)}", 10.5f, WARNING, bold = true)
                        .apply { setPadding(0, dp(2), 0, dp(6)) }
                )
            }

            // Reconciled 7-Stage Pipeline Status from EvidencePipelineRepository
            val healthPipeRecs = EvidencePipelineRepository.recordsFlow.value.filter {
                it.category.equals("HEALTH", ignoreCase = true) ||
                    it.taskType.contains("HEALTH", ignoreCase = true) ||
                    it.taskType.contains("MI_FITNESS", ignoreCase = true) ||
                    it.taskType.contains("SWEATCOIN", ignoreCase = true)
            }
            val latestHealthPipe = healthPipeRecs.firstOrNull {
                it.hasActiveWork || it.retryRequired || it.failureKind != UploadFailureKind.NONE
            } ?: healthPipeRecs.firstOrNull()
            if (latestHealthPipe != null) {
                val pipeErr = UploadDiagnosticsPanelView.sanitizeDiagnosticError(latestHealthPipe.lastError)
                val isPipeErr = latestHealthPipe.retryRequired || latestHealthPipe.failureKind != UploadFailureKind.NONE
                val pipeLine = buildString {
                    append("Pipeline: Stage ${latestHealthPipe.currentStage.stepNumber}/7 · ${latestHealthPipe.currentStage.displayName}")
                    append(if (latestHealthPipe.isReceiptConfirmed) " · Receipt Confirmed" else " · Receipt Pending")
                    if (latestHealthPipe.transport.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW) {
                        append(" · Preview Synced (Original Retained Locally)")
                    }
                    if (pipeErr.isNotBlank()) append("\n$pipeErr")
                }
                storageCard.addView(
                    tv(
                        pipeLine,
                        10.5f,
                        if (isPipeErr) ERROR else WATER_BLUE,
                        bold = true
                    ).apply {
                        tag = "sr_health_pipeline_status"
                        setPadding(dp(8), dp(6), dp(8), dp(6))
                        background = DietHealthDashboardState.cardDrawable(
                            density,
                            CARD_PRIMARY,
                            if (isPipeErr) ERROR else BORDER,
                            8
                        )
                        layoutParams = matchWrap().apply { bottomMargin = dp(8) }
                        setOnClickListener {
                            EvidenceProcessingTrackerDialog(activity, latestHealthPipe.submissionId).show()
                        }
                    }
                )
            }

            // Prominent Upload Evidence Button (alongside automatic background upload)
            val btnUploadEvidence = TextView(activity).apply {
                text = if (uploadSnap.isUploading) {
                    "Uploading Evidence (${uploadSnap.currentFileIndex}/${uploadSnap.totalFiles})…"
                } else if (pendingTotal > 0) {
                    "Upload Evidence ($pendingTotal Pending)"
                } else {
                    "Upload Evidence"
                }
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dp(44)
                tag = "btn_upload_health_evidence"
                setTextColor(Color.parseColor(ON_ACCENT_GREEN))
                background = DietHealthDashboardState.cardDrawable(
                    density,
                    if (pendingTotal > 0) ACCENT_GREEN else WATER_BLUE,
                    if (pendingTotal > 0) ACCENT_GREEN else WATER_BLUE,
                    10,
                    0
                )
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener {
                    if (pendingTotal == 0) {
                        Toast.makeText(
                            activity,
                            "All saved health screenshots in ${storageDir.name} are already uploaded ($uploadedCount/$capturedCount).",
                            Toast.LENGTH_LONG
                        ).show()
                        openUnifiedEvidenceHistory(DietHealthDashboardState.EvidenceCategoryFilter.ALL)
                        return@setOnClickListener
                    }
                    isEnabled = false
                    text = "Uploading Evidence…"
                    HealthCaptureUploadManager.uploadAllPendingCaptures(
                        activity = activity,
                        db = db,
                        onProgress = { cur, tot, label ->
                            uiHandler.post { text = "Uploading $cur/$tot…" }
                        },
                        onComplete = { _, _, summaryMsg ->
                            uiHandler.post {
                                isEnabled = true
                                Toast.makeText(activity, summaryMsg, Toast.LENGTH_LONG).show()
                                refreshData()
                            }
                        }
                    )
                }
            }
            storageCard.addView(btnUploadEvidence)

            // View Captured Screenshots (Health Eye Gallery)
            val btnViewGallery = TextView(activity).apply {
                text = "View Captured Screenshots"
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dp(40)
                tag = "btn_view_captured_screenshots"
                setTextColor(Color.parseColor("#B5E7A0"))
                background = DietHealthDashboardState.cardDrawable(
                    density,
                    "#0F291C",
                    "#214B2F",
                    10,
                    1
                )
                setPadding(dp(12), dp(8), dp(12), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
                setOnClickListener {
                    activity.startActivity(Intent(activity, HealthEyeGalleryActivity::class.java))
                }
            }
            storageCard.addView(btnViewGallery)

            // Reset Today's Navigation Button (resets only navigation cursor/in-memory state; never deletes evidence)
            val btnResetNavigation = TextView(activity).apply {
                text = "Reset Today's Navigation"
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dp(40)
                tag = "btn_reset_today_navigation"
                setTextColor(Color.parseColor(WARNING))
                background = DietHealthDashboardState.cardDrawable(
                    density,
                    WARNING_SOFT,
                    WARNING,
                    10,
                    1
                )
                setPadding(dp(12), dp(8), dp(12), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
                setOnClickListener {
                    AlertDialog.Builder(activity)
                        .setTitle("Reset today's navigation session?")
                        .setMessage("This will restart the Mi Fitness and Sweatcoin collection navigation. Previously captured screenshots and pending uploads will remain safe.")
                        .setPositiveButton("Reset Navigation") { _, _ ->
                            val resolvedUid = db.getConfigValue("child_uid", "")
                                .ifBlank { db.getConfigValue("user_id", "") }
                            val result = HealthEyeCycleManager.resetTodayNavigationSession(
                                context = activity,
                                userId = resolvedUid
                            )
                            val msg = if (result.inProgressUploadProtected) {
                                "Today's navigation session reset. Active upload remains protected."
                            } else {
                                "Today's navigation session reset. Captured screenshots & pending uploads preserved."
                            }
                            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                            renderAll(animate = false)
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            storageCard.addView(btnResetNavigation)
            container.addView(storageCard)

            // Card 1: Mi Fitness Integration Card
            val miState = DietHealthDashboardState.extractMiFitnessState(
                isInstalled = HealthAppRegistry.isAppInstalled(activity, HealthAppRegistry.SupportedHealthApp.MI_FITNESS),
                installedVersion = HealthAppRegistry.getInstalledVersion(activity, HealthAppRegistry.SupportedHealthApp.MI_FITNESS),
                miFitnessReport = miFitnessReport,
                syncData = syncData,
                overviewData = overviewData,
                pendingLocalCaptures = pendingMiToday,
                pendingPreviousDaysCaptures = pendingMiPrevDays
            )
            container.addView(buildMiFitnessCard(miState))

            // Card 2: Sweatcoin Integration Card
            val sweatState = DietHealthDashboardState.extractSweatcoinState(
                isInstalled = HealthAppRegistry.isAppInstalled(activity, HealthAppRegistry.SupportedHealthApp.SWEATCOIN),
                installedVersion = HealthAppRegistry.getInstalledVersion(activity, HealthAppRegistry.SupportedHealthApp.SWEATCOIN),
                sweatcoinReport = sweatcoinReport,
                overviewData = overviewData,
                pendingLocalCaptures = pendingSweatToday,
                pendingPreviousDaysCaptures = pendingSweatPrevDays
            )
            container.addView(buildSweatcoinCard(sweatState))

            healthCaptureHost.addView(container)
        }

        private fun buildMiFitnessCard(state: DietHealthDashboardState.MiFitnessCardState): View {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER, 14)
                setPadding(dp(14), dp(14), dp(14), dp(14))
                layoutParams = matchWrap().apply { bottomMargin = dp(12) }
            }

            // Detect real synchronization / capture / error states
            val engineState = HealthCaptureAutomationEngine.currentState
            val isEngineActiveForMi = (
                engineState == HealthCaptureAutomationEngine.EngineState.RUNNING ||
                    engineState == HealthCaptureAutomationEngine.EngineState.WAITING_FOR_APP
                ) && HealthCaptureAutomationEngine.activeApp != HealthAppRegistry.SupportedHealthApp.SWEATCOIN
            val hasUploadingOrActive = isEngineActiveForMi || DailyMiFitnessReportManager.CHECKLIST_CATEGORIES.any { cat ->
                HealthCaptureAutomationEngine.getSectionStatus(cat.first) == "Uploading"
            }
            val hasFailedSection = DailyMiFitnessReportManager.CHECKLIST_CATEGORIES.any { cat ->
                HealthCaptureAutomationEngine.getSectionStatus(cat.first) == "Failed"
            }
            val prevMiCap = lastRenderedMiCaptured
            val miIncreased = prevMiCap != null && state.capturedSections > prevMiCap
            lastRenderedMiCaptured = state.capturedSections

            val syncState = when {
                miTransientFeedback == LivingSyncPulseIndicatorView.SyncVisualState.WARNING || hasFailedSection ->
                    LivingSyncPulseIndicatorView.SyncVisualState.WARNING
                hasUploadingOrActive -> LivingSyncPulseIndicatorView.SyncVisualState.SYNCING
                miTransientFeedback == LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS || miIncreased ->
                    LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS
                else -> LivingSyncPulseIndicatorView.SyncVisualState.IDLE
            }

            // Header + Live Sync Indicator
            val topRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
            }
            val syncOrb = LivingSyncPulseIndicatorView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) }
                setSyncState(
                    syncState,
                    triggerFeedback = (miTransientFeedback != null || miIncreased)
                )
            }
            topRow.addView(syncOrb)

            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(tv("Mi Fitness", 14.5f, TEXT_PRIMARY, bold = true))
            titleCol.addView(
                tv(
                    "${state.connectionStatus} • Last sync: ${state.lastSync}",
                    11f,
                    TEXT_SECONDARY
                )
            )
            topRow.addView(titleCol)
            topRow.addView(
                statusBadge(
                    state.evidenceStatus,
                    if (syncState == LivingSyncPulseIndicatorView.SyncVisualState.WARNING) ERROR
                    else if (state.capturedSections >= state.totalSections) ACCENT_GREEN
                    else if (state.capturedSections > 0) WATER_BLUE
                    else TEXT_SECONDARY
                )
            )
            card.addView(topRow)

            if (syncState == LivingSyncPulseIndicatorView.SyncVisualState.WARNING) {
                NavigationTransitions.animateWarningFeedback(card)
            } else if (miIncreased || miTransientFeedback == LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS) {
                NavigationTransitions.animateApprovalConfirmation(card)
            }

            // Capture progress indicator bar
            val miBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = state.totalSections.coerceAtLeast(1)
                progress = state.capturedSections.coerceIn(0, max)
                progressTintList = ColorStateList.valueOf(
                    Color.parseColor(
                        if (syncState == LivingSyncPulseIndicatorView.SyncVisualState.WARNING) WARNING
                        else if (state.capturedSections >= state.totalSections) ACCENT_GREEN
                        else WATER_BLUE
                    )
                )
                progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(BORDER_SUBTLE))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply {
                    bottomMargin = dp(10)
                }
            }
            if (prevMiCap != null && prevMiCap != state.capturedSections) {
                NavigationTransitions.animateProgressBar(miBar, prevMiCap, state.capturedSections)
            }
            card.addView(miBar)

            // Metrics grid (Steps, Heart Rate, Sleep, Activity)
            val metricRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
            }
            metricRow.addView(miniStatBox("Steps", state.steps?.toString() ?: "—", ACCENT_GREEN, 6))
            metricRow.addView(miniStatBox("Heart Rate", state.heartRateBpm?.let { "$it bpm" } ?: "—", WARNING, 6))
            metricRow.addView(miniStatBox("Sleep", state.sleepDataStatus, WATER_BLUE, 6))
            metricRow.addView(miniStatBox("Activity", state.activityDataStatus, TEXT_PRIMARY, 0))
            card.addView(metricRow)

            // Primary Upload Screenshots button (direct gallery multi-select + auto-classify)
            card.addView(
                cardActionButton("Upload Screenshots", ON_ACCENT_GREEN, ACCENT_GREEN, ACCENT_GREEN, rightMarginDp = 0) {
                    launchDirectHealthScreenshotUpload(HealthAppRegistry.SupportedHealthApp.MI_FITNESS)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    }
                }
            )

            // Secondary Row: Open Mi Fitness, Auto-Capture, Evidence History
            val actionsRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
            }
            actionsRow.addView(
                cardActionButton("Open Mi Fitness", TEXT_PRIMARY, CARD_PRIMARY, BORDER, rightMarginDp = 6) {
                    launchExternalHealthApp(HealthAppRegistry.SupportedHealthApp.MI_FITNESS)
                }
            )
            actionsRow.addView(
                cardActionButton("Auto Capture", TEXT_PRIMARY, CARD_PRIMARY, BORDER, rightMarginDp = 6) {
                    startHealthCaptureFlow(HealthAppRegistry.SupportedHealthApp.MI_FITNESS)
                }
            )
            actionsRow.addView(
                cardActionButton("History", WATER_BLUE, WATER_BLUE_SOFT, WATER_BLUE, rightMarginDp = 0) {
                    openUnifiedEvidenceHistory(DietHealthDashboardState.EvidenceCategoryFilter.MI_FITNESS)
                }
            )
            card.addView(actionsRow)

            // Expandable 8-section checklist + Gemma AI submission
            val checklistToggle = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(40)
                setPadding(dp(4), dp(4), dp(4), dp(4))
                setOnClickListener {
                    isMiChecklistExpanded = !isMiChecklistExpanded
                    renderSectionsNow(SECTION_HEALTH_CAPTURE, animate = true)
                }
            }
            checklistToggle.addView(
                tv(
                    "Capture Checklist (${state.capturedSections}/${state.totalSections}) • Gemma: ${state.gemmaStatus}",
                    11f,
                    TEXT_SECONDARY,
                    bold = true
                ).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
            )
            checklistToggle.addView(
                tv(if (isMiChecklistExpanded) "Hide ▲" else "Sections ▼", 11f, ACCENT_GREEN, bold = true)
            )
            card.addView(checklistToggle)

            if (isMiChecklistExpanded) {
                val checklist = miFitnessReport?.optJSONArray("checklist")
                val checklistWrap = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = matchWrap()
                }
                DailyMiFitnessReportManager.CHECKLIST_CATEGORIES.forEachIndexed { idx, cat ->
                    val entry = (0 until (checklist?.length() ?: 0)).mapNotNull { checklist?.optJSONObject(it) }
                        .firstOrNull {
                            it.optString("category") == cat.first ||
                                (cat.first == "HEART_RATE" && it.optString("category") == "HEART_RATE_SUMMARY")
                        }
                    val backendStatus = entry?.optString("status", "PENDING") ?: "PENDING"
                    val localStatus = HealthCaptureAutomationEngine.getSectionStatus(cat.first)
                    val (label, col) = resolveCaptureSectionStatus(backendStatus, localStatus, state.gemmaStatus)

                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(40)
                        setPadding(dp(8), dp(6), dp(8), dp(6))
                        background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER_SUBTLE, 8)
                        layoutParams = matchWrap().apply { topMargin = dp(4) }
                        setOnClickListener {
                            showSectionCaptureActionDialog(
                                appKey = "MI_FITNESS",
                                categoryKey = if (cat.first == "HEART_RATE_SUMMARY") "HEART_RATE" else cat.first,
                                categoryLabel = cat.second
                            )
                        }
                    }
                    row.addView(tv(cat.second, 11.5f, TEXT_PRIMARY).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    row.addView(tv(label, 10.5f, col, bold = true))
                    NavigationTransitions.animateDetailReveal(row, staggerIndex = idx, baseDurationMs = 190L)
                    checklistWrap.addView(row)
                }

                if (state.capturedSections > 0 && !DietHealthDashboardState.isGemmaCompleted(state.gemmaStatus)) {
                    val btnSubmit = TextView(activity).apply {
                        text = "Submit Mi Fitness Report to Gemma AI"
                        textSize = 12f
                        setTypeface(typeface, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        minHeight = dp(44)
                        setTextColor(Color.parseColor("#030907"))
                        tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
                        background = DietHealthDashboardState.cardDrawable(density, ACCENT_GREEN, ACCENT_GREEN, 10, 0)
                        layoutParams = matchWrap().apply { topMargin = dp(8) }
                        setOnClickListener {
                            Toast.makeText(activity, "Submitting Mi Fitness daily report to Gemma AI...", Toast.LENGTH_SHORT).show()
                            HealthMaintenanceClient.submitMiFitnessDailyReport(db, db.nowDate()) { res ->
                                uiHandler.post {
                                    val ok = res.optBoolean("success", false)
                                    miTransientFeedback = if (ok) {
                                        LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS
                                    } else {
                                        LivingSyncPulseIndicatorView.SyncVisualState.WARNING
                                    }
                                    Toast.makeText(
                                        activity,
                                        if (ok) res.optString("message", "Mi Fitness report submitted!")
                                        else res.optString("error", "Submission failed."),
                                        Toast.LENGTH_LONG
                                    ).show()
                                    refreshData()
                                }
                            }
                        }
                    }
                    checklistWrap.addView(btnSubmit)
                }
                card.addView(checklistWrap)
            }

            return card
        }

        private fun buildSweatcoinCard(state: DietHealthDashboardState.SweatcoinCardState): View {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER, 14)
                setPadding(dp(14), dp(14), dp(14), dp(14))
                layoutParams = matchWrap()
            }

            val engineState = HealthCaptureAutomationEngine.currentState
            val isEngineActiveForSweat = (
                engineState == HealthCaptureAutomationEngine.EngineState.RUNNING ||
                    engineState == HealthCaptureAutomationEngine.EngineState.WAITING_FOR_APP
                ) && HealthCaptureAutomationEngine.activeApp == HealthAppRegistry.SupportedHealthApp.SWEATCOIN
            val hasUploadingOrActive = isEngineActiveForSweat || HealthAppRegistry.SupportedHealthApp.SWEATCOIN.categories.any { cat ->
                HealthCaptureAutomationEngine.getSectionStatus(cat.key) == "Uploading"
            }
            val hasFailedSection = HealthAppRegistry.SupportedHealthApp.SWEATCOIN.categories.any { cat ->
                HealthCaptureAutomationEngine.getSectionStatus(cat.key) == "Failed"
            }
            val prevSweatCap = lastRenderedSweatCaptured
            val sweatIncreased = prevSweatCap != null && state.capturedSections > prevSweatCap
            lastRenderedSweatCaptured = state.capturedSections

            val syncState = when {
                sweatTransientFeedback == LivingSyncPulseIndicatorView.SyncVisualState.WARNING || hasFailedSection ->
                    LivingSyncPulseIndicatorView.SyncVisualState.WARNING
                hasUploadingOrActive -> LivingSyncPulseIndicatorView.SyncVisualState.SYNCING
                sweatTransientFeedback == LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS || sweatIncreased ->
                    LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS
                else -> LivingSyncPulseIndicatorView.SyncVisualState.IDLE
            }

            // Header + Live Sync Indicator
            val topRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
            }
            val syncOrb = LivingSyncPulseIndicatorView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) }
                setSyncState(
                    syncState,
                    triggerFeedback = (sweatTransientFeedback != null || sweatIncreased)
                )
            }
            topRow.addView(syncOrb)

            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(tv("Sweatcoin", 14.5f, TEXT_PRIMARY, bold = true))
            titleCol.addView(
                tv(
                    "${state.connectionStatus} • Last sync: ${state.lastSync}",
                    11f,
                    TEXT_SECONDARY
                )
            )
            topRow.addView(titleCol)
            topRow.addView(
                statusBadge(
                    state.evidenceStatus,
                    if (syncState == LivingSyncPulseIndicatorView.SyncVisualState.WARNING) ERROR
                    else if (state.capturedSections >= state.totalSections) ACCENT_GREEN
                    else if (state.capturedSections > 0) WATER_BLUE
                    else TEXT_SECONDARY
                )
            )
            card.addView(topRow)

            if (syncState == LivingSyncPulseIndicatorView.SyncVisualState.WARNING) {
                NavigationTransitions.animateWarningFeedback(card)
            } else if (sweatIncreased || sweatTransientFeedback == LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS) {
                NavigationTransitions.animateApprovalConfirmation(card)
            }

            val sweatBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = state.totalSections.coerceAtLeast(1)
                progress = state.capturedSections.coerceIn(0, max)
                progressTintList = ColorStateList.valueOf(
                    Color.parseColor(
                        if (syncState == LivingSyncPulseIndicatorView.SyncVisualState.WARNING) WARNING
                        else if (state.capturedSections >= state.totalSections) ACCENT_GREEN
                        else WATER_BLUE
                    )
                )
                progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(BORDER_SUBTLE))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply {
                    bottomMargin = dp(10)
                }
            }
            if (prevSweatCap != null && prevSweatCap != state.capturedSections) {
                NavigationTransitions.animateProgressBar(sweatBar, prevSweatCap, state.capturedSections)
            }
            card.addView(sweatBar)

            // Metrics: Daily Steps, Previous Day, Delta %, Bonus Rule
            val metricRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
            }
            metricRow.addView(miniStatBox("Today Steps", state.dailySteps?.toString() ?: "—", ACCENT_GREEN, 6))
            metricRow.addView(miniStatBox("Yesterday", state.previousDaySteps?.toString() ?: "—", TEXT_PRIMARY, 6))
            val deltaLabel = state.deltaPct?.let {
                val sign = if (it >= 0) "+" else ""
                String.format(Locale.US, "%s%.1f%%", sign, it)
            } ?: "—"
            metricRow.addView(
                miniStatBox(
                    "Change",
                    deltaLabel,
                    if (state.qualifiesForTenPercentBonus) ACCENT_GREEN else WARNING,
                    6
                )
            )
            metricRow.addView(
                miniStatBox(
                    "Bonus",
                    if (state.bonusPointsAwarded > 0) "+${state.bonusPointsAwarded} pts"
                    else if (state.qualifiesForTenPercentBonus) "Eligible +5"
                    else "+5 if >10%",
                    if (state.bonusPointsAwarded > 0 || state.qualifiesForTenPercentBonus) ACCENT_GREEN else TEXT_SECONDARY,
                    0
                )
            )
            card.addView(metricRow)

            card.addView(
                tv(
                    state.comparisonSummary,
                    11f,
                    if (state.qualifiesForTenPercentBonus) ACCENT_GREEN else TEXT_SECONDARY
                ).apply { setPadding(0, 0, 0, dp(10)) }
            )

            // Primary Upload Screenshots button (direct gallery multi-select + auto-classify)
            card.addView(
                cardActionButton("Upload Screenshots", ON_ACCENT_GREEN, ACCENT_GREEN, ACCENT_GREEN, rightMarginDp = 0) {
                    launchDirectHealthScreenshotUpload(HealthAppRegistry.SupportedHealthApp.SWEATCOIN)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    }
                }
            )

            // Secondary Row: Open Sweatcoin, Auto-Capture, Evidence History
            val actionsRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
            }
            actionsRow.addView(
                cardActionButton("Open Sweatcoin", TEXT_PRIMARY, CARD_PRIMARY, BORDER, rightMarginDp = 6) {
                    launchExternalHealthApp(HealthAppRegistry.SupportedHealthApp.SWEATCOIN)
                }
            )
            actionsRow.addView(
                cardActionButton("Auto Capture", TEXT_PRIMARY, CARD_PRIMARY, BORDER, rightMarginDp = 6) {
                    startHealthCaptureFlow(HealthAppRegistry.SupportedHealthApp.SWEATCOIN)
                }
            )
            actionsRow.addView(
                cardActionButton("History", WATER_BLUE, WATER_BLUE_SOFT, WATER_BLUE, rightMarginDp = 0) {
                    openUnifiedEvidenceHistory(DietHealthDashboardState.EvidenceCategoryFilter.SWEATCOIN)
                }
            )
            card.addView(actionsRow)

            // Expandable 4-section checklist + Gemma AI submit
            val checklistToggle = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(40)
                setPadding(dp(4), dp(4), dp(4), dp(4))
                setOnClickListener {
                    isSweatChecklistExpanded = !isSweatChecklistExpanded
                    renderSectionsNow(SECTION_HEALTH_CAPTURE, animate = true)
                }
            }
            checklistToggle.addView(
                tv(
                    "Capture Checklist (${state.capturedSections}/${state.totalSections}) • Gemma: ${state.gemmaStatus}",
                    11f,
                    TEXT_SECONDARY,
                    bold = true
                ).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
            )
            checklistToggle.addView(
                tv(if (isSweatChecklistExpanded) "Hide ▲" else "Sections ▼", 11f, ACCENT_GREEN, bold = true)
            )
            card.addView(checklistToggle)

            if (isSweatChecklistExpanded) {
                val checklist = sweatcoinReport?.optJSONArray("checklist")
                val checklistWrap = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = matchWrap()
                }
                HealthAppRegistry.SupportedHealthApp.SWEATCOIN.categories.forEachIndexed { idx, cat ->
                    val entry = (0 until (checklist?.length() ?: 0)).mapNotNull { checklist?.optJSONObject(it) }
                        .firstOrNull { it.optString("category") == cat.key }
                    val backendStatus = entry?.optString("status", "PENDING") ?: "PENDING"
                    val localStatus = HealthCaptureAutomationEngine.getSectionStatus(cat.key)
                    val (label, col) = resolveCaptureSectionStatus(backendStatus, localStatus, state.gemmaStatus)

                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(40)
                        setPadding(dp(8), dp(6), dp(8), dp(6))
                        background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER_SUBTLE, 8)
                        layoutParams = matchWrap().apply { topMargin = dp(4) }
                        setOnClickListener {
                            showSectionCaptureActionDialog(
                                appKey = "SWEATCOIN",
                                categoryKey = cat.key,
                                categoryLabel = cat.label
                            )
                        }
                    }
                    row.addView(tv(cat.label, 11.5f, TEXT_PRIMARY).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    row.addView(tv(label, 10.5f, col, bold = true))
                    NavigationTransitions.animateDetailReveal(row, staggerIndex = idx, baseDurationMs = 190L)
                    checklistWrap.addView(row)
                }

                if (state.capturedSections > 0 && !DietHealthDashboardState.isGemmaCompleted(state.gemmaStatus)) {
                    val btnSubmit = TextView(activity).apply {
                        text = "Submit Sweatcoin Report to Gemma AI"
                        textSize = 12f
                        setTypeface(typeface, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        minHeight = dp(44)
                        setTextColor(Color.parseColor("#030907"))
                        tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
                        background = DietHealthDashboardState.cardDrawable(density, ACCENT_GREEN, ACCENT_GREEN, 10, 0)
                        layoutParams = matchWrap().apply { topMargin = dp(8) }
                        setOnClickListener {
                            Toast.makeText(activity, "Submitting Sweatcoin daily report to Gemma AI...", Toast.LENGTH_SHORT).show()
                            HealthMaintenanceClient.submitSweatcoinDailyReport(db, db.nowDate()) { res ->
                                uiHandler.post {
                                    val ok = res.optBoolean("success", false)
                                    sweatTransientFeedback = if (ok) {
                                        LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS
                                    } else {
                                        LivingSyncPulseIndicatorView.SyncVisualState.WARNING
                                    }
                                    Toast.makeText(
                                        activity,
                                        if (ok) res.optString("message", "Sweatcoin report submitted!")
                                        else res.optString("error", "Submission failed."),
                                        Toast.LENGTH_LONG
                                    ).show()
                                    refreshData()
                                }
                            }
                        }
                    }
                    checklistWrap.addView(btnSubmit)
                }
                card.addView(checklistWrap)
            }

            return card
        }

        private fun buildFourStageLifecycleRow(
            capturedCount: Int,
            uploadedCount: Int,
            analyzedCount: Int,
            synchronizedCount: Int
        ): View {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = matchWrap().apply { bottomMargin = dp(4) }
            }
            val stages = listOf(
                Triple("CAPTURED", capturedCount, WATER_BLUE),
                Triple("UPLOADED", uploadedCount, ACCENT_GREEN),
                Triple("ANALYZED", analyzedCount, ACCENT_GREEN),
                Triple("SYNCHRONIZED", synchronizedCount, ACCENT_GREEN)
            )
            stages.forEachIndexed { idx, (label, count, activeColor) ->
                val active = count > 0
                row.addView(
                    tv(
                        "$label ($count)",
                        9f,
                        if (active) activeColor else TEXT_SECONDARY,
                        bold = active
                    ).apply {
                        gravity = Gravity.CENTER
                        maxLines = 1
                        background = DietHealthDashboardState.cardDrawable(
                            density,
                            CARD_PRIMARY,
                            if (active) activeColor else BORDER_SUBTLE,
                            6
                        )
                        setPadding(dp(4), dp(4), dp(4), dp(4))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx < stages.lastIndex) rightMargin = dp(4)
                        }
                    }
                )
            }
            return row
        }

        private fun resolveCaptureSectionStatus(
            backendStatus: String,
            localStatus: String,
            gemmaStatus: String
        ): Pair<String, String> = when {
            backendStatus == "CAPTURED" && DietHealthDashboardState.isGemmaCompleted(gemmaStatus) -> "SYNCHRONIZED" to ACCENT_GREEN
            localStatus == "SYNCHRONIZED" -> "SYNCHRONIZED" to ACCENT_GREEN
            localStatus == "ANALYZED" -> "ANALYZED" to ACCENT_GREEN
            backendStatus == "CAPTURED" || localStatus == "UPLOADED" -> "UPLOADED" to WATER_BLUE
            backendStatus == "UNAVAILABLE" || localStatus == "Unavailable" -> "Unavailable" to WARNING
            localStatus == "Uploading" -> "Uploading" to WATER_BLUE
            localStatus == "CAPTURED" || localStatus == "Captured" -> "CAPTURED" to WATER_BLUE
            localStatus == "Failed" -> "Failed" to ERROR
            else -> "Pending" to TEXT_SECONDARY
        }

        private fun launchExternalHealthApp(app: HealthAppRegistry.SupportedHealthApp) {
            val launched = try {
                HealthAppRegistry.launchApp(activity, app)
            } catch (_: Throwable) {
                false
            }
            if (!launched) {
                Toast.makeText(
                    activity,
                    "${app.displayName} is not installed or could not be opened on this device.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        private fun launchDirectHealthScreenshotUpload(app: HealthAppRegistry.SupportedHealthApp) {
            val host = activity as? MainActivity
            if (host == null) {
                Toast.makeText(activity, "Screen picker unavailable.", Toast.LENGTH_SHORT).show()
                return
            }
            val appKey = if (app == HealthAppRegistry.SupportedHealthApp.SWEATCOIN) "SWEATCOIN" else "MI_FITNESS"
            host.pickHealthScreenshots(app.displayName) { uris ->
                if (uris.isEmpty()) return@pickHealthScreenshots
                Toast.makeText(activity, "Importing ${uris.size} ${app.displayName} screenshot(s)...", Toast.LENGTH_SHORT).show()
                HealthCaptureUploadManager.importAndUploadGalleryScreenshots(
                    context = activity,
                    db = db,
                    targetApp = appKey,
                    uris = uris,
                    onProgress = null,
                    onComplete = { _, _, msg ->
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                        refreshData()
                    }
                )
            }
        }

        private fun startHealthCaptureFlow(app: HealthAppRegistry.SupportedHealthApp) {
            if (!HealthAppRegistry.isAppInstalled(activity, app)) {
                Toast.makeText(
                    activity,
                    "${app.displayName} is not installed. Install it before starting health evidence capture.",
                    Toast.LENGTH_LONG
                ).show()
                return
            }

            // Mandatory Accessibility Service & MediaProjection Gate before automated navigation
            val gate = HealthNavigationPolicy.evaluateNavigationGate(activity)
            if (!gate.canStartAutomation) {
                if (!gate.accessibilityEnabledInSettings || !gate.accessibilityServiceConnected) {
                    AlertDialog.Builder(activity)
                        .setTitle(gate.blockingTitle)
                        .setMessage("${gate.blockingMessage}\n\n${gate.actionableInstructions.joinToString("\n")}")
                        .setPositiveButton("Open Accessibility Settings") { _, _ ->
                            activity.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    Toast.makeText(
                        activity,
                        "Grant screen capture permission to collect ${app.displayName} evidence.",
                        Toast.LENGTH_SHORT
                    ).show()
                    NavigationTransitions.startActivityWithTransition(
                        activity,
                        Intent(activity, HealthScreenCaptureActivity::class.java)
                    )
                }
                return
            }

            FloatingHealthAssistantController.hide()
            HealthCaptureAutomationEngine.start(activity, preferredApp = app)
            renderAll(animate = false)
        }

        private fun showSectionCaptureActionDialog(appKey: String, categoryKey: String, categoryLabel: String) {
            val allCaptures = HealthCaptureUploadManager.getAllCaptures(activity)
            val choices = if (allCaptures.isNotEmpty()) {
                arrayOf(
                    "Choose from ${allCaptures.size} Saved Captures",
                    "Capture this screen now",
                    "Mark unavailable with reason"
                )
            } else {
                arrayOf("Capture this screen now", "Mark unavailable with reason")
            }

            AlertDialog.Builder(activity)
                .setTitle(categoryLabel)
                .setItems(choices) { _, idx ->
                    val action = if (allCaptures.isNotEmpty()) {
                        when (idx) {
                            0 -> "PICK"
                            1 -> "CAPTURE"
                            else -> "UNAVAILABLE"
                        }
                    } else {
                        if (idx == 0) "CAPTURE" else "UNAVAILABLE"
                    }

                    when (action) {
                        "PICK" -> {
                            val labels = allCaptures.map {
                                "${it.displayDate} · ${it.sourceApp} (${it.sizeKb} KB)${if (it.isUploaded) " [Uploaded]" else ""}"
                            }.toTypedArray()
                            AlertDialog.Builder(activity)
                                .setTitle("Attach screenshot to $categoryLabel")
                                .setItems(labels) { _, pickIdx ->
                                    val picked = allCaptures[pickIdx]
                                    Toast.makeText(activity, "Uploading to $categoryLabel...", Toast.LENGTH_SHORT).show()
                                    HealthCaptureUploadManager.uploadSingleCapture(
                                        activity, db, picked, appKey, categoryKey
                                    ) { ok, err ->
                                        uiHandler.post {
                                            if (appKey == "SWEATCOIN") {
                                                sweatTransientFeedback = if (ok) {
                                                    LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS
                                                } else {
                                                    LivingSyncPulseIndicatorView.SyncVisualState.WARNING
                                                }
                                            } else {
                                                miTransientFeedback = if (ok) {
                                                    LivingSyncPulseIndicatorView.SyncVisualState.SUCCESS
                                                } else {
                                                    LivingSyncPulseIndicatorView.SyncVisualState.WARNING
                                                }
                                            }
                                            Toast.makeText(
                                                activity,
                                                if (ok) "✓ $categoryLabel uploaded!" else "Upload failed: $err",
                                                Toast.LENGTH_LONG
                                            ).show()
                                            if (ok) refreshData() else renderAll(animate = false)
                                        }
                                    }
                                }.show()
                        }
                        "CAPTURE" -> {
                            NavigationTransitions.startActivityWithTransition(
                                activity,
                                Intent(activity, HealthScreenCaptureActivity::class.java)
                            )
                        }
                        "UNAVAILABLE" -> {
                            val reasonInput = EditText(activity).apply {
                                hint = "Reason why this screen is unavailable"
                            }
                            AlertDialog.Builder(activity)
                                .setTitle("Mark $categoryLabel Unavailable")
                                .setView(reasonInput)
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Save") { _, _ ->
                                    val reason = reasonInput.text.toString().trim()
                                    if (reason.isNotBlank()) {
                                        val cb: (JSONObject) -> Unit = { resp ->
                                            uiHandler.post {
                                                if (resp.optBoolean("success")) refreshData()
                                                else Toast.makeText(activity, resp.optString("error", "Save failed"), Toast.LENGTH_LONG).show()
                                            }
                                        }
                                        if (appKey == "SWEATCOIN") {
                                            HealthMaintenanceClient.markSweatcoinScreenUnavailable(db, db.nowDate(), categoryKey, reason, cb)
                                        } else {
                                            HealthMaintenanceClient.markMiFitnessScreenUnavailable(db, db.nowDate(), categoryKey, reason, cb)
                                        }
                                    }
                                }.show()
                        }
                    }
                }.show()
        }

        // ═══════════════════════════════════════════════════════════════════════
        // G. CALORIE & NUTRITION SUMMARY
        // ═══════════════════════════════════════════════════════════════════════
        private fun renderCalorieAndNutritionSummary(nutrition: DietHealthDashboardState.NutritionSummaryState) {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER, 16)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                layoutParams = sectionParams(bottomDp = 14)
            }

            // Header
            val topRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
            }
            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(tv("CALORIE & NUTRITION SUMMARY", 10.5f, ACCENT_GREEN, bold = true).apply {
                letterSpacing = 0.08f
            })
            titleCol.addView(tv(nutrition.totalCaloriesLabel, 22f, TEXT_PRIMARY, bold = true))
            topRow.addView(titleCol)

            val aiColor = when {
                nutrition.aiEstimationStatus.contains("Confirmed") -> ACCENT_GREEN
                nutrition.aiEstimationStatus.contains("AI") -> WATER_BLUE
                else -> TEXT_SECONDARY
            }
            topRow.addView(statusBadge(nutrition.aiEstimationStatus, aiColor))
            card.addView(topRow)

            // Macro grid: Protein, Carbs, Fat, Fiber
            val macroRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
            }
            macroRow.addView(miniStatBox("Protein", "${nutrition.totalProtein.roundToInt()} g", ACCENT_GREEN, 6))
            macroRow.addView(miniStatBox("Carbs", "${nutrition.totalCarbs.roundToInt()} g", WATER_BLUE, 6))
            macroRow.addView(miniStatBox("Fat", "${nutrition.totalFat.roundToInt()} g", WARNING, 6))
            macroRow.addView(miniStatBox("Fiber", "${nutrition.totalFiber.roundToInt()} g", TEXT_PRIMARY, 0))
            card.addView(macroRow)

            // Meal-wise contribution breakdown
            val mealBreakRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER_SUBTLE, 12)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
            }
            listOf(nutrition.breakfast, nutrition.lunch, nutrition.dinner).forEachIndexed { idx, m ->
                val col = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(tv(m.title, 10.5f, TEXT_SECONDARY, bold = true))
                col.addView(
                    tv(
                        if (m.isSkipped) "Skipped" else m.calorieLabel,
                        11.5f,
                        if (m.dishCount > 0) TEXT_PRIMARY else TEXT_SECONDARY,
                        bold = true
                    )
                )
                mealBreakRow.addView(col)
                if (idx < 2) {
                    mealBreakRow.addView(View(activity).apply {
                        setBackgroundColor(Color.parseColor(BORDER))
                        layoutParams = LinearLayout.LayoutParams(dp(1), dp(26))
                    })
                }
            }
            card.addView(mealBreakRow)

            // Button to open Detailed Nutrition History
            val btnNutritionHistory = TextView(activity).apply {
                text = "Open Detailed Nutrition History →"
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dp(46)
                setTextColor(Color.parseColor(ACCENT_GREEN))
                tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
                background = DietHealthDashboardState.cardDrawable(density, ACCENT_GREEN_SOFT, BORDER, 10)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener { showDetailedNutritionHistoryDialog(nutrition) }
            }
            card.addView(btnNutritionHistory)

            nutritionSummaryHost.addView(card)
        }

        private fun showDetailedNutritionHistoryDialog(nutrition: DietHealthDashboardState.NutritionSummaryState) {
            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor(BG))
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }
            root.addView(tv("DETAILED NUTRITION HISTORY", 10.5f, ACCENT_GREEN, bold = true).apply {
                letterSpacing = 0.08f
            })
            root.addView(tv("${db.nowDate()} • ${nutrition.totalCaloriesLabel}", 16f, TEXT_PRIMARY, bold = true).apply {
                setPadding(0, dp(2), 0, dp(12))
            })

            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            listOf(nutrition.breakfast, nutrition.lunch, nutrition.dinner, nutrition.snacks).forEach { meal ->
                val mBox = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER, 12)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = matchWrap().apply { bottomMargin = dp(8) }
                }
                mBox.addView(tv("${meal.title} (${meal.calorieLabel})", 13f, ACCENT_GREEN, bold = true))
                if (meal.isSkipped) {
                    mBox.addView(tv("Skipped: ${meal.skipReason ?: "Authorized reason"}", 11.5f, WARNING))
                } else if (meal.dishes.isEmpty()) {
                    mBox.addView(tv("No dishes recorded yet.", 11.5f, TEXT_SECONDARY))
                } else {
                    meal.dishes.forEach { d ->
                        val calText = if (d.calLow > 0 || d.calHigh > 0) "${d.calLow.roundToInt()}–${d.calHigh.roundToInt()} kcal" else "Pending"
                        mBox.addView(
                            tv(
                                "• ${d.dishName}: $calText (P ${d.proteinMid.roundToInt()}g · C ${d.carbsMid.roundToInt()}g · F ${d.fatMid.roundToInt()}g)",
                                11.5f,
                                TEXT_PRIMARY
                            ).apply { setPadding(0, dp(4), 0, 0) }
                        )
                    }
                }
                body.addView(mBox)
            }

            val scroll = ScrollView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(340))
                addView(body)
            }
            root.addView(scroll)

            val dlg = AlertDialog.Builder(activity)
                .setView(root)
                .setPositiveButton("Close", null)
                .create()
            NavigationTransitions.applyDialogReveal(dlg, root)
            dlg.show()
        }

        // ═══════════════════════════════════════════════════════════════════════
        // H. MANDATORY DAILY MEALS (BREAKFAST, LUNCH, DINNER)
        // ═══════════════════════════════════════════════════════════════════════
        private fun renderMandatoryMealsSection(nutrition: DietHealthDashboardState.NutritionSummaryState) {
            val sectionHeader = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply {
                    topMargin = dp(2)
                    bottomMargin = dp(8)
                }
            }
            sectionHeader.addView(tv("MANDATORY DAILY MEALS", 11f, ACCENT_GREEN, bold = true).apply {
                letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            sectionHeader.addView(tv("3 distinct meal capture methods", 10.5f, TEXT_SECONDARY))
            mealsHost.addView(sectionHeader)

            // Clean 3-option Food Capture Quick Strip
            val activeMealSlot = when (HydrationManager.getCurrentHourIst()) {
                in 5..11 -> "BREAKFAST"
                in 12..16 -> "LUNCH"
                else -> "DINNER"
            }
            val mealMethodsRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
            }
            mealMethodsRow.addView(
                cardActionButton("1. 3-View AI Photo", ACCENT_GREEN, ACCENT_GREEN_SOFT, ACCENT_GREEN, rightMarginDp = 6) {
                    val dishId = "dish_${System.currentTimeMillis()}"
                    NavigationTransitions.startActivityWithTransition(
                        activity,
                        Intent(activity, DietDishDetailCaptureActivity::class.java).apply {
                            putExtra(DietDishDetailCaptureActivity.EXTRA_DISH_ID, dishId)
                            putExtra(DietDishDetailCaptureActivity.EXTRA_MEAL_SLOT, activeMealSlot)
                            putExtra(DietDishDetailCaptureActivity.EXTRA_DISH_NAME, "Detecting with Gemma...")
                            putExtra(DietDishDetailCaptureActivity.EXTRA_CATEGORY, "AUTO_DETECT")
                            putExtra(DietDishDetailCaptureActivity.EXTRA_REGISTRATION_MODE, DietLocalStore.REG_METHOD_IMAGE_AI)
                        }
                    )
                }
            )
            mealMethodsRow.addView(
                cardActionButton("2. Food Catalogue", WATER_BLUE, WATER_BLUE_SOFT, WATER_BLUE, rightMarginDp = 6) {
                    showManualAddDishDialog(activeMealSlot)
                }
            )
            mealMethodsRow.addView(
                cardActionButton("3. Live Food Scan", "#9FB4FF", "#141E30", "#6B85E0", rightMarginDp = 0) {
                    NavigationTransitions.startActivityWithTransition(
                        activity,
                        Intent(activity, DietLiveFoodScannerActivity::class.java).apply {
                            putExtra(DietLiveFoodScannerActivity.EXTRA_DISH_ID, "dish_${System.currentTimeMillis()}")
                            putExtra(DietLiveFoodScannerActivity.EXTRA_MEAL_SLOT, activeMealSlot)
                            putExtra(DietLiveFoodScannerActivity.EXTRA_DATE, db.nowDate())
                        }
                    )
                }
            )
            mealsHost.addView(mealMethodsRow)

            listOf(nutrition.breakfast, nutrition.lunch, nutrition.dinner).forEach { meal ->
                renderMealCard(meal)
            }
            val snackHeader = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply {
                    topMargin = dp(4)
                    bottomMargin = dp(6)
                }
            }
            snackHeader.addView(tv("OPTIONAL SNACKS", 10.5f, TEXT_SECONDARY, bold = true).apply {
                letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            mealsHost.addView(snackHeader)
            renderMealCard(nutrition.snacks)
        }

        private fun renderMealCard(meal: DietHealthDashboardState.MealNutritionSummary) {
            val isExpanded = expandedMeals.contains(meal.slotKey)
            val isMealConfirmed = meal.status.uppercase(Locale.US) in setOf("CONFIRMED", "COMPLETED")
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(
                    density,
                    if (isExpanded) CARD_ELEVATED else CARD_PRIMARY,
                    if (isExpanded || isMealConfirmed) ACCENT_GREEN else BORDER,
                    16,
                    strokeDp = if (isExpanded) 2 else 1
                )
                setPadding(dp(14), dp(14), dp(14), dp(14))
                layoutParams = sectionParams(bottomDp = 12)
            }

            // Compact clickable meal header
            val headerWrap = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setOnClickListener {
                    if (isExpanded) expandedMeals.remove(meal.slotKey) else expandedMeals.add(meal.slotKey)
                    renderSectionsNow(SECTION_MEALS, animate = true)
                }
            }

            val topRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(tv(meal.title, 15.5f, TEXT_PRIMARY, bold = true))
            titleCol.addView(tv(meal.defaultTimeWindow, 11f, TEXT_SECONDARY))
            topRow.addView(titleCol)

            val stColor = when (meal.status.uppercase(Locale.US)) {
                "CONFIRMED", "COMPLETED" -> ACCENT_GREEN
                "ANALYZED", "LOGGED" -> WATER_BLUE
                "SKIPPED" -> WARNING
                else -> TEXT_SECONDARY
            }
            topRow.addView(statusBadge(meal.status, stColor))
            topRow.addView(
                tv(if (isExpanded) "▲" else "▼", 12f, TEXT_SECONDARY, bold = true).apply {
                    setPadding(dp(8), 0, dp(2), 0)
                }
            )
            headerWrap.addView(topRow)

            // Compact Summary Strip (Detected dishes, calories, evidence progress)
            val dishesPreview = when {
                meal.isSkipped -> "Skipped: ${meal.skipReason ?: "Authorized reason"}"
                meal.dishes.isEmpty() -> "No dishes logged yet"
                else -> meal.dishes.joinToString(", ") { it.dishName }
            }
            headerWrap.addView(
                tv(dishesPreview, 12f, if (meal.dishes.isEmpty()) TEXT_SECONDARY else TEXT_PRIMARY).apply {
                    maxLines = 1
                    setPadding(0, dp(8), 0, dp(4))
                }
            )

            val metaRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val evidenceText = when {
                meal.isSkipped -> "Exempted"
                meal.requiredPhotos > 0 -> "Evidence: ${meal.capturedPhotos}/${meal.requiredPhotos} views"
                meal.dishCount > 0 -> "${meal.dishCount} catalogue dish(es)"
                else -> "0/3 views"
            }
            metaRow.addView(
                tv("${meal.calorieLabel}  •  $evidenceText", 11f, TEXT_SECONDARY).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )

            // Direct Add Meal CTA right in compact card
            val btnAddMeal = pillActionButton("+ Add Meal", "#030907", ACCENT_GREEN, ACCENT_GREEN) {
                expandedMeals.add(meal.slotKey)
                showAddDishSelectionDialog(meal.slotKey)
            }
            metaRow.addView(btnAddMeal)

            if (meal.slotKey == "DINNER" && !meal.isSkipped && meal.dishes.isEmpty()) {
                metaRow.addView(
                    pillActionButton("Skip", WARNING, WARNING_SOFT, WARNING) {
                        showSkipDinnerDialog()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { leftMargin = dp(6) }
                    }
                )
            }

            headerWrap.addView(metaRow)
            card.addView(headerWrap)

            // Expanded Dish & 3-View Evidence Details with smooth fade-in
            if (isExpanded) {
                val expandedWrap = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = matchWrap()
                }
                val divider = View(activity).apply {
                    setBackgroundColor(Color.parseColor(BORDER_SUBTLE))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                        topMargin = dp(10)
                        bottomMargin = dp(10)
                    }
                }
                expandedWrap.addView(divider)

                if (meal.dishes.isEmpty()) {
                    expandedWrap.addView(
                        tv(
                            "Tap '+ Add Meal' to capture 3-view AI photo evidence (Top 90°, Side 0–15°, Top-Side 45°) or log manually from the catalogue.",
                            11.5f,
                            TEXT_SECONDARY
                        )
                    )
                } else {
                    meal.dishes.forEachIndexed { idx, dish ->
                        val dishView = buildDishDetailCard(meal.slotKey, dish)
                        NavigationTransitions.animateDetailReveal(dishView, staggerIndex = idx, baseDurationMs = 210L)
                        expandedWrap.addView(dishView)
                    }
                }
                NavigationTransitions.animateDetailReveal(expandedWrap, baseDurationMs = 200L)
                card.addView(expandedWrap)
            }

            mealsHost.addView(card)
        }

        private fun buildDishDetailCard(
            slotKey: String,
            dish: DietHealthDashboardState.DishNutritionExtract
        ): View {
            val raw = dish.rawDish
            val dishCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER, 12)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
            }

            // Dish header: Name + Calories + Badge
            val top = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply { bottomMargin = dp(6) }
            }
            val leftCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            leftCol.addView(tv(dish.dishName, 13.5f, TEXT_PRIMARY, bold = true))

            val pieceCount = raw.optInt("piece_count", 1)
            val qtyUnit = raw.optString("quantity_unit", if (raw.optString("food_category") == "VOLUME_BASED") "Servings" else "Pieces")
            val calStr = if (dish.calLow > 0 || dish.calHigh > 0) "${dish.calLow.roundToInt()}–${dish.calHigh.roundToInt()} kcal" else "Calories pending"
            leftCol.addView(
                tv(
                    "$calStr • $pieceCount $qtyUnit • P ${dish.proteinMid.roundToInt()}g · C ${dish.carbsMid.roundToInt()}g · F ${dish.fatMid.roundToInt()}g",
                    10.5f,
                    TEXT_SECONDARY
                )
            )
            top.addView(leftCol)

            val badgeText = when {
                dish.isConfirmed -> "Confirmed"
                dish.isAnalyzed -> "AI Ready"
                dish.isManualText -> "Manual"
                else -> "${dish.photoCount}/3 Views"
            }
            val badgeCol = when {
                dish.isConfirmed -> ACCENT_GREEN
                dish.isAnalyzed -> WATER_BLUE
                else -> WARNING
            }
            top.addView(statusBadge(badgeText, badgeCol))
            dishCard.addView(top)

            // 3-View Photo Evidence Row (Top 90°, Side 0–15°, Top-Side 45°)
            if (!dish.isManualText) {
                val photosArr = raw.optJSONArray("photos") ?: JSONArray()
                val photosByAngle = mutableMapOf<String, JSONObject>()
                for (i in 0 until photosArr.length()) {
                    val p = photosArr.optJSONObject(i) ?: continue
                    val ang = p.optString("view_angle")
                    if (ang.isNotBlank()) photosByAngle[ang] = p
                }

                val angleSpecs = listOf(
                    Triple("TOP_VIEW", "Top (90°)", 6),
                    Triple("SIDE_VIEW", "Side (0–15°)", 6),
                    Triple("TOP_SIDE_VIEW", "45° View", 0)
                )

                val angleRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = matchWrap().apply {
                        topMargin = dp(4)
                        bottomMargin = dp(8)
                    }
                }

                angleSpecs.forEach { (angleKey, angleLabel, endMarginDp) ->
                    val pObj = photosByAngle[angleKey]
                    val filePath = pObj?.optString("file_path")?.takeIf { it.isNotBlank() && File(it).exists() }
                    val hasPhoto = pObj != null

                    val angleTile = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        background = DietHealthDashboardState.cardDrawable(
                            density,
                            CARD_PRIMARY,
                            if (hasPhoto) ACCENT_GREEN else BORDER_SUBTLE,
                            10
                        )
                        setPadding(dp(6), dp(8), dp(6), dp(8))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            rightMargin = dp(endMarginDp)
                        }
                    }

                    angleTile.addView(
                        tv(angleLabel, 10f, if (hasPhoto) ACCENT_GREEN else TEXT_SECONDARY, bold = true).apply {
                            gravity = Gravity.CENTER
                        }
                    )

                    if (filePath != null) {
                        val photoFile = File(filePath)
                        if (photoFile.isFile && photoFile.length() > 0L) {
                            val previewIv = ImageView(activity).apply {
                                scaleType = ImageView.ScaleType.CENTER_CROP
                                contentDescription = "${dish.dishName} $angleLabel photo"
                                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER, 6)
                                clipToOutline = true
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    dp(52)
                                ).apply {
                                    topMargin = dp(6)
                                    bottomMargin = dp(4)
                                }
                                setOnClickListener { showPhotoPreviewDialog("${dish.dishName} · $angleLabel", filePath) }
                            }
                            ImageDecodeOptimizer.loadFileIntoImageViewAsync(photoFile, previewIv, 150, 150)
                            NavigationTransitions.animateDetailReveal(previewIv, baseDurationMs = 220L)
                            angleTile.addView(previewIv)
                        }
                    } else {
                        angleTile.addView(
                            tv(if (hasPhoto) "✓ Saved" else "No Photo", 10f, if (hasPhoto) ACCENT_GREEN else TEXT_SECONDARY).apply {
                                gravity = Gravity.CENTER
                                setPadding(0, dp(10), 0, dp(8))
                            }
                        )
                    }

                    // Capture / Replace button
                    angleTile.addView(
                        tv(if (hasPhoto) "Replace" else "Capture", 10.5f, WATER_BLUE, bold = true).apply {
                            gravity = Gravity.CENTER
                            minHeight = dp(32)
                            setOnClickListener {
                                triggerDishAngleCapture(dish, slotKey, angleKey)
                            }
                        }
                    )

                    // Remove photo where allowed (local unsynced / unconfirmed)
                    if (hasPhoto && !dish.isConfirmed) {
                        angleTile.addView(
                            tv("Remove", 9.5f, ERROR).apply {
                                gravity = Gravity.CENTER
                                setPadding(dp(4), dp(2), dp(4), 0)
                                setOnClickListener {
                                    DietLocalStore.removePhotoFromDish(activity, dish.dishId, angleKey)
                                    journalData = DietLocalStore.mergeWithServerJournal(activity, journalData, db.nowDate())
                                    renderAll(animate = true)
                                }
                            }
                        )
                    }

                    angleRow.addView(angleTile)
                }
                dishCard.addView(angleRow)
            }

            // Dish Action Row: Analyse / Reanalyse, Correct Dish & Portion, Confirm, Remove
            val actionRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = matchWrap()
            }

            if (!dish.isManualText && dish.photoCount >= 3) {
                actionRow.addView(
                    cardActionButton(
                        label = if (dish.isAnalyzed) "Reanalyse" else "Analyse AI",
                        textColor = ON_ACCENT_GREEN,
                        bgHex = ACCENT_GREEN,
                        strokeHex = ACCENT_GREEN,
                        rightMarginDp = 6
                    ) {
                        runDishGemmaAnalysis(dish, slotKey)
                    }
                )
            }

            actionRow.addView(
                cardActionButton(
                    label = "Correct / Portion",
                    textColor = WATER_BLUE,
                    bgHex = WATER_BLUE_SOFT,
                    strokeHex = WATER_BLUE,
                    rightMarginDp = 6
                ) {
                    showRecalculateDialog(raw)
                }
            )

            if (!dish.isConfirmed) {
                actionRow.addView(
                    cardActionButton(
                        label = "Confirm",
                        textColor = ACCENT_GREEN,
                        bgHex = ACCENT_GREEN_SOFT,
                        strokeHex = ACCENT_GREEN,
                        rightMarginDp = 6
                    ) {
                        confirmDishEntry(dish)
                    }
                )
            }

            actionRow.addView(
                pillActionButton("✕", ERROR, ERROR_SOFT, ERROR) {
                    confirmDeleteDish(dish)
                }
            )
            dishCard.addView(actionRow)

            // Green confirmation pulse only when a dish transitions into confirmed status
            if (isInitialDishBaselineCaptured && dish.isConfirmed && !knownConfirmedDishIds.contains(dish.dishId)) {
                dishCard.background = DietHealthDashboardState.cardDrawable(density, ACCENT_GREEN_SOFT, ACCENT_GREEN, 12, 2)
                NavigationTransitions.animateApprovalConfirmation(dishCard)
            }

            return dishCard
        }

        private fun triggerDishAngleCapture(
            dish: DietHealthDashboardState.DishNutritionExtract,
            slotKey: String,
            angleKey: String
        ) {
            if (onCaptureDishPhoto != null) {
                onCaptureDishPhoto.invoke(dish.dishId, angleKey)
                return
            }
            val raw = dish.rawDish
            val isCountable = raw.optString("food_category", "COUNTABLE") != "VOLUME_BASED"
            val intent = Intent(activity, DietDishDetailCaptureActivity::class.java).apply {
                putExtra(DietDishDetailCaptureActivity.EXTRA_DISH_ID, dish.dishId)
                putExtra(DietDishDetailCaptureActivity.EXTRA_MEAL_SLOT, slotKey)
                putExtra(DietDishDetailCaptureActivity.EXTRA_DISH_NAME, dish.dishName)
                putExtra(DietDishDetailCaptureActivity.EXTRA_CATEGORY, raw.optString("category", "CUSTOM"))
                putExtra(DietDishDetailCaptureActivity.EXTRA_VARIETY, raw.optString("variety", dish.dishName))
                putExtra(DietDishDetailCaptureActivity.EXTRA_INGREDIENTS, raw.optString("ingredients_text", ""))
                putExtra(DietDishDetailCaptureActivity.EXTRA_COOKING_METHOD, raw.optString("cooking_method", ""))
                putExtra(DietDishDetailCaptureActivity.EXTRA_IS_COUNTABLE, isCountable)
                putExtra(DietDishDetailCaptureActivity.EXTRA_PIECE_COUNT, raw.optInt("piece_count", 1))
                putExtra(DietDishDetailCaptureActivity.EXTRA_REGISTRATION_MODE, DietLocalStore.REG_METHOD_IMAGE_AI)
            }
            NavigationTransitions.startActivityWithTransition(activity, intent)
        }

        private fun runDishGemmaAnalysis(
            dish: DietHealthDashboardState.DishNutritionExtract,
            slotKey: String
        ) {
            Toast.makeText(activity, "Sending ${dish.dishName} to Gemma AI for analysis...", Toast.LENGTH_SHORT).show()
            DietLocalStore.updateDishStatus(activity, dish.dishId, DietLocalStore.STATUS_ANALYZING)
            HealthMaintenanceClient.submitDishForAnalysis(
                db = db,
                dishId = dish.dishId,
                mealSlot = slotKey,
                dishName = dish.dishName,
                date = db.nowDate()
            ) { res ->
                uiHandler.post {
                    if (res.optBoolean("success", false)) {
                        val analysis = res.optJSONObject("analysis") ?: res.optJSONObject("gemini_analysis")
                        if (analysis != null) {
                            DietLocalStore.saveGemmaAnalysis(activity, dish.dishId, analysis)
                        }
                        DietLocalStore.updateDishStatus(activity, dish.dishId, DietLocalStore.STATUS_ANALYZED)
                        Toast.makeText(activity, "AI nutrition analysis updated ✓", Toast.LENGTH_SHORT).show()
                        refreshData()
                    } else {
                        DietLocalStore.updateDishStatus(
                            activity,
                            dish.dishId,
                            DietLocalStore.STATUS_ANALYSIS_FAILED,
                            res.optString("error", "AI analysis failed")
                        )
                        Toast.makeText(activity, res.optString("error", "AI analysis failed."), Toast.LENGTH_LONG).show()
                        renderAll(animate = false)
                    }
                }
            }
        }

        private fun confirmDishEntry(dish: DietHealthDashboardState.DishNutritionExtract) {
            DietLocalStore.confirmDish(activity, dish.dishId, dish.dishName)
            HealthMaintenanceClient.confirmOrCorrectDish(
                db = db,
                dishId = dish.dishId,
                confirmedName = dish.dishName,
                weightLow = null,
                weightHigh = null,
                calLow = dish.calLow.takeIf { it > 0 },
                calHigh = dish.calHigh.takeIf { it > 0 }
            ) {
                uiHandler.post {
                    Toast.makeText(activity, "${dish.dishName} confirmed ✓", Toast.LENGTH_SHORT).show()
                    journalData = DietLocalStore.mergeWithServerJournal(activity, journalData, db.nowDate())
                    refreshData()
                }
            }
        }

        private fun confirmDeleteDish(dish: DietHealthDashboardState.DishNutritionExtract) {
            AlertDialog.Builder(activity)
                .setTitle("Remove ${dish.dishName}?")
                .setMessage("This removes the dish and recalculates your daily calorie totals.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove") { _, _ ->
                    DietLocalStore.deleteDish(activity, dish.dishId)
                    HealthMaintenanceClient.deleteDish(db, dish.dishId) {
                        uiHandler.post {
                            journalData = DietLocalStore.mergeWithServerJournal(activity, journalData, db.nowDate())
                            renderAll(animate = true)
                            refreshData()
                        }
                    }
                }.show()
        }

        // ═══════════════════════════════════════════════════════════════════════
        // I. GYM & WORKOUT INTEGRATION (SEPARATE EXPANDABLE SECTION)
        // ═══════════════════════════════════════════════════════════════════════
        private fun renderGymSection() {
            val gymState = DietHealthDashboardState.extractGymState(gymData, overviewData)
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(
                    density,
                    CARD_PRIMARY,
                    if (gymState.hasPenalty) ERROR else BORDER,
                    16
                )
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = sectionParams(bottomDp = 14)
            }

            // Expandable header
            val headerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setOnClickListener {
                    isGymSectionExpanded = !isGymSectionExpanded
                    renderSectionsNow(SECTION_GYM, animate = true)
                }
            }
            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(tv("GYM & WORKOUT INTEGRATION", 10.5f, ACCENT_GREEN, bold = true).apply {
                letterSpacing = 0.08f
            })
            titleCol.addView(tv(gymState.workoutEvidenceLabel, 13.5f, TEXT_PRIMARY, bold = true))
            headerRow.addView(titleCol)

            val stColor = when {
                gymState.hasPenalty -> ERROR
                gymState.status in setOf("EVIDENCE_VERIFIED", "VERIFIED", "APPROVED") -> ACCENT_GREEN
                gymState.hasWorkout -> WATER_BLUE
                else -> TEXT_SECONDARY
            }
            headerRow.addView(statusBadge(gymState.statusLabel, stColor))
            headerRow.addView(
                tv(if (isGymSectionExpanded) "▲" else "▼", 12f, TEXT_SECONDARY, bold = true).apply {
                    setPadding(dp(8), 0, dp(2), 0)
                }
            )
            card.addView(headerRow)

            // Penalty / points highlight visible even when collapsed
            if (!gymState.pointsOrHeartsImpact.isNullOrBlank()) {
                card.addView(
                    tv(
                        gymState.pointsOrHeartsImpact,
                        11.5f,
                        if (gymState.hasPenalty) ERROR else ACCENT_GREEN,
                        bold = true
                    ).apply { setPadding(0, dp(6), 0, 0) }
                )
            }

            if (isGymSectionExpanded) {
                val gymExpandedWrap = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = matchWrap()
                }
                val statsRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = matchWrap().apply {
                        topMargin = dp(10)
                        bottomMargin = dp(10)
                    }
                }
                statsRow.addView(miniStatBox("Duration", "${gymState.durationMinutes} min", ACCENT_GREEN, 6))
                statsRow.addView(miniStatBox("Active Cal", "${gymState.activeCalories} kcal", WARNING, 6))
                statsRow.addView(miniStatBox("Workouts", "${gymState.workoutCount}", WATER_BLUE, 0))
                gymExpandedWrap.addView(statsRow)

                gymExpandedWrap.addView(
                    tv("Scheduled requirement: ${gymState.scheduledRequirement}", 11.5f, TEXT_SECONDARY).apply {
                        setPadding(0, 0, 0, dp(4))
                    }
                )
                gymExpandedWrap.addView(
                    tv("Integration status: ${gymState.integrationStatus}", 11.5f, TEXT_SECONDARY).apply {
                        setPadding(0, 0, 0, dp(10))
                    }
                )

                val actionRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                actionRow.addView(
                    cardActionButton("+ Log Workout", ON_ACCENT_GREEN, ACCENT_GREEN, ACCENT_GREEN, rightMarginDp = 8) {
                        showLogWorkoutDialog()
                    }
                )
                actionRow.addView(
                    cardActionButton("Gym Evidence", WATER_BLUE, WATER_BLUE_SOFT, WATER_BLUE, rightMarginDp = 0) {
                        openUnifiedEvidenceHistory(DietHealthDashboardState.EvidenceCategoryFilter.GYM)
                    }
                )
                gymExpandedWrap.addView(actionRow)
                NavigationTransitions.animateDetailReveal(gymExpandedWrap, baseDurationMs = 200L)
                card.addView(gymExpandedWrap)
            }

            gymHost.addView(card)
        }

        // ═══════════════════════════════════════════════════════════════════════
        // J. UNIFIED EVIDENCE HISTORY ENTRY CARD
        // ═══════════════════════════════════════════════════════════════════════
        private fun renderUnifiedEvidenceHistoryCard(date: String) {
            val allEvidence = DietHealthDashboardState.collectUnifiedEvidenceItems(activity, db, journalData, gymData)

            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER, 16)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = sectionParams(bottomDp = 12)
            }

            val topRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
            }
            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(tv("EVIDENCE HISTORY & ORIGINALS", 10.5f, WATER_BLUE, bold = true).apply {
                letterSpacing = 0.08f
            })
            titleCol.addView(
                tv(
                    "${allEvidence.size} stored evidence item(s) • $date",
                    13.5f,
                    TEXT_PRIMARY,
                    bold = true
                )
            )
            topRow.addView(titleCol)
            card.addView(topRow)

            // Quick category filter chips directly jumping to filtered Unified Evidence History
            val chipRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val chipScroll = HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
                addView(chipRow)
            }
            DietHealthDashboardState.EvidenceCategoryFilter.values()
                .filter { it != DietHealthDashboardState.EvidenceCategoryFilter.ALL }
                .forEach { cat ->
                    val count = allEvidence.count { it.category == cat }
                    chipRow.addView(
                        tv("${cat.label} ($count)", 11f, if (count > 0) TEXT_PRIMARY else TEXT_SECONDARY, bold = count > 0).apply {
                            background = DietHealthDashboardState.cardDrawable(
                                density,
                                CARD_SECONDARY,
                                if (count > 0) ACCENT_GREEN else BORDER_SUBTLE,
                                18
                            )
                            setPadding(dp(10), dp(6), dp(10), dp(6))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { rightMargin = dp(6) }
                            setOnClickListener { openUnifiedEvidenceHistory(cat) }
                        }
                    )
                }
            card.addView(chipScroll)

            val btnOpenAll = TextView(activity).apply {
                text = "Open Unified Evidence History →"
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setTextColor(Color.parseColor(ON_ACCENT_GREEN))
                background = DietHealthDashboardState.cardDrawable(density, ACCENT_GREEN, ACCENT_GREEN, 12, 0)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                setOnClickListener {
                    openUnifiedEvidenceHistory(DietHealthDashboardState.EvidenceCategoryFilter.ALL)
                }
            }
            card.addView(btnOpenAll)

            evidenceHistoryHost.addView(card)
        }

        private fun openUnifiedEvidenceHistory(filter: DietHealthDashboardState.EvidenceCategoryFilter) {
            UnifiedHealthEvidenceHistoryDialog(
                activity = activity,
                db = db,
                journalData = journalData,
                gymData = gymData,
                initialFilter = filter,
                onDataChanged = { refreshData() }
            ).show()
        }

        // ═══════════════════════════════════════════════════════════════════════
        // DIALOGS (KEYBOARD-SAFE, PRESERVING ALL CATALOGUE & PORTION RULES)
        // ═══════════════════════════════════════════════════════════════════════

        /**
         * Three-Mode Dish Registration Selector:
         *  1) 3-View AI Photo Capture (Recommended)
         *  2) Select from Food Catalogue / Manual Entry
         *  3) Live Food Scan (Gemini AI) -> opens [DietLiveFoodScannerActivity]
         */
        private fun showAddDishSelectionDialog(slotKey: String) {
            val dialog = createAddDishSelectionDialog(slotKey, animateReveal = true)
            dialog.show()
        }

        internal fun createAddDishSelectionDialog(
            slotKey: String,
            animateReveal: Boolean = false
        ): AlertDialog {
            val slotTitle = slotKey.lowercase(Locale.US).replaceFirstChar { it.uppercase() }
            val scrollView = ScrollView(activity).apply {
                isFillViewport = false
                setBackgroundColor(Color.parseColor(BG))
                tag = "add_meal_dialog_scroll"
            }
            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor(BG))
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }
            root.addView(tv("ADD MEAL TO ${slotKey.uppercase(Locale.US)}", 10.5f, ACCENT_GREEN, bold = true).apply {
                letterSpacing = 0.08f
            })
            root.addView(tv("Choose how to log your $slotTitle dish", 15f, TEXT_PRIMARY, bold = true).apply {
                setPadding(0, dp(2), 0, dp(12))
            })

            var dialog: AlertDialog? = null

            // Option A: 3-View AI Camera Capture (Unchanged functionality)
            val optA = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, ACCENT_GREEN_SOFT, ACCENT_GREEN, 14)
                setPadding(dp(14), dp(14), dp(14), dp(14))
                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
                tag = "add_meal_option_3_view"
                isClickable = true
                isFocusable = true
                isSelected = false
                setOnClickListener {
                    dialog?.dismiss()
                    val dishId = "dish_${System.currentTimeMillis()}"
                    val captureIntent = Intent(activity, DietDishDetailCaptureActivity::class.java).apply {
                        putExtra(DietDishDetailCaptureActivity.EXTRA_DISH_ID, dishId)
                        putExtra(DietDishDetailCaptureActivity.EXTRA_MEAL_SLOT, slotKey)
                        putExtra(DietDishDetailCaptureActivity.EXTRA_DISH_NAME, "Detecting with Gemma...")
                        putExtra(DietDishDetailCaptureActivity.EXTRA_CATEGORY, "AUTO_DETECT")
                        putExtra(DietDishDetailCaptureActivity.EXTRA_VARIETY, "")
                        putExtra(DietDishDetailCaptureActivity.EXTRA_INGREDIENTS, "")
                        putExtra(DietDishDetailCaptureActivity.EXTRA_COOKING_METHOD, "")
                        putExtra(DietDishDetailCaptureActivity.EXTRA_IS_COUNTABLE, false)
                        putExtra(DietDishDetailCaptureActivity.EXTRA_PIECE_COUNT, 1)
                        putExtra(DietDishDetailCaptureActivity.EXTRA_REGISTRATION_MODE, DietLocalStore.REG_METHOD_IMAGE_AI)
                    }
                    NavigationTransitions.startActivityWithTransition(activity, captureIntent)
                }
            }
            optA.addView(tv("1. 3-View AI Photo Capture (Recommended)", 13.5f, ACCENT_GREEN, bold = true))
            optA.addView(
                tv(
                    "Capture Top (90°), Side (0–15°), and Top-Side (45°) photos for Gemma AI dish recognition & calorie estimation.",
                    11.5f,
                    TEXT_PRIMARY
                ).apply { setPadding(0, dp(4), 0, 0) }
            )
            root.addView(optA)

            // Option B: Manual Catalogue Entry (Unchanged functionality)
            val optB = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, WATER_BLUE, 14)
                setPadding(dp(14), dp(14), dp(14), dp(14))
                layoutParams = matchWrap().apply { bottomMargin = dp(10) }
                tag = "add_meal_option_manual_catalogue"
                isClickable = true
                isFocusable = true
                isSelected = false
                setOnClickListener {
                    dialog?.dismiss()
                    showManualAddDishDialog(slotKey)
                }
            }
            optB.addView(tv("2. Select from Food Catalogue / Manual Entry", 13.5f, WATER_BLUE, bold = true))
            optB.addView(
                tv(
                    "Choose dish variety, pieces or volume servings (rice/oats/kanji rules preserved), then optionally capture 3-view photos.",
                    11.5f,
                    TEXT_PRIMARY
                ).apply { setPadding(0, dp(4), 0, 0) }
            )
            root.addView(optB)

            // Option C: Live Food Scan (Gemini AI) -> Opens dedicated Live Food Scanner
            val scanAccentHex = "#9FB4FF"
            val scanSurfaceHex = "#141E30"
            val scanBorderHex = "#6B85E0"
            val optC = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, scanSurfaceHex, scanBorderHex, 14)
                setPadding(dp(14), dp(14), dp(14), dp(14))
                layoutParams = matchWrap()
                minimumHeight = dp(48)
                tag = "add_meal_option_live_food_scan"
                isClickable = true
                isFocusable = true
                isSelected = false
                setOnClickListener {
                    dialog?.dismiss()
                    val dishId = "dish_${System.currentTimeMillis()}"
                    val scannerIntent = Intent(activity, DietLiveFoodScannerActivity::class.java).apply {
                        putExtra(DietLiveFoodScannerActivity.EXTRA_DISH_ID, dishId)
                        putExtra(DietLiveFoodScannerActivity.EXTRA_MEAL_SLOT, slotKey)
                        putExtra(DietLiveFoodScannerActivity.EXTRA_DATE, db.nowDate())
                    }
                    NavigationTransitions.startActivityWithTransition(activity, scannerIntent)
                }
            }
            val optCTitleRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap()
            }
            optCTitleRow.addView(
                ImageView(activity).apply {
                    setImageResource(R.drawable.ic_live_food_scan)
                    setColorFilter(Color.parseColor(scanAccentHex))
                    contentDescription = "Live Food Scan camera icon"
                    tag = "live_food_scan_option_icon"
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                        rightMargin = dp(8)
                    }
                }
            )
            optCTitleRow.addView(
                tv(
                    activity.getString(R.string.live_food_scan_option_title),
                    13.5f,
                    scanAccentHex,
                    bold = true
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )
            optC.addView(optCTitleRow)
            optC.addView(
                tv(
                    activity.getString(R.string.live_food_scan_option_desc),
                    11.5f,
                    TEXT_PRIMARY
                ).apply { setPadding(0, dp(4), 0, 0) }
            )
            root.addView(optC)

            scrollView.addView(
                root,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            val builtDialog = AlertDialog.Builder(activity)
                .setView(scrollView)
                .setNegativeButton("Cancel", null)
                .create()
            dialog = builtDialog
            if (animateReveal) {
                NavigationTransitions.applyDialogReveal(builtDialog, scrollView)
            }
            return builtDialog
        }

        private fun showManualAddDishDialog(slotKey: String) {
            val inner = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor(BG))
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }

            var selectedCategory: FoodCatalog.FoodCategory? = FoodCatalog.CATEGORIES.firstOrNull()
            var selectedVariety: FoodCatalog.FoodVariety? = selectedCategory?.varieties?.firstOrNull()
            var pieceCount = selectedVariety?.defaultPieceCount ?: 1
            var isCountable = selectedCategory?.classification == FoodCatalog.Classification.COUNTABLE

            inner.addView(tv("Search or select from catalogue:", 11.5f, TEXT_SECONDARY))

            val allVarieties = FoodCatalog.CATEGORIES.flatMap { cat -> cat.varieties.map { v -> Pair(cat, v) } }
            val varietyNames = allVarieties.map { it.second.name }

            val etSearch = AutoCompleteTextView(activity).apply {
                hint = "Search (e.g. Ghee Dosa, Idli, Rice, Oats, Kanji…)"
                textSize = 13.5f
                setTextColor(Color.parseColor(TEXT_PRIMARY))
                setHintTextColor(Color.parseColor(TEXT_SECONDARY))
                threshold = 1
                setAdapter(ArrayAdapter(activity, android.R.layout.simple_dropdown_item_1line, varietyNames))
            }
            inner.addView(etSearch)

            // Category chips
            val chipContainer = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val chipScroll = HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = matchWrap().apply {
                    topMargin = dp(8)
                    bottomMargin = dp(8)
                }
                addView(chipContainer)
            }
            inner.addView(chipScroll)

            inner.addView(tv("Select Dish / Variety:", 11f, TEXT_SECONDARY))
            val varietySpinner = Spinner(activity).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
                    bottomMargin = dp(8)
                }
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER, 8)
            }
            inner.addView(varietySpinner)

            // Portion row
            val portionRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = matchWrap().apply { bottomMargin = dp(8) }
            }
            val portionLabel = tv("Portion Quantity:", 12f, TEXT_PRIMARY).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnMinus = tv("−", 16f, ACCENT_GREEN, bold = true).apply {
                gravity = Gravity.CENTER
                minWidth = dp(44)
                minHeight = dp(44)
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, ACCENT_GREEN, 8)
            }
            val countDisplay = tv("$pieceCount pcs", 13f, TEXT_PRIMARY, bold = true).apply {
                setPadding(dp(10), dp(4), dp(10), dp(4))
            }
            val btnPlus = tv("+", 16f, ACCENT_GREEN, bold = true).apply {
                gravity = Gravity.CENTER
                minWidth = dp(44)
                minHeight = dp(44)
                background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, ACCENT_GREEN, 8)
            }
            portionRow.addView(portionLabel)
            portionRow.addView(btnMinus)
            portionRow.addView(countDisplay)
            portionRow.addView(btnPlus)
            inner.addView(portionRow)

            val etIngredients = EditText(activity).apply {
                hint = "Key ingredients (optional)"
                textSize = 12.5f
                setTextColor(Color.parseColor(TEXT_PRIMARY))
                setHintTextColor(Color.parseColor(TEXT_SECONDARY))
            }
            val etCooking = EditText(activity).apply {
                hint = "Cooking method (e.g. Tawa roasted, Steamed)"
                textSize = 12.5f
                setTextColor(Color.parseColor(TEXT_PRIMARY))
                setHintTextColor(Color.parseColor(TEXT_SECONDARY))
            }
            inner.addView(etIngredients)
            inner.addView(etCooking)

            fun updatePortionLabel() {
                val dishText = etSearch.text.toString()
                val effectiveCountable = FoodCatalog.isCountable(dishText, selectedCategory?.id)
                isCountable = effectiveCountable
                if (isCountable) {
                    portionLabel.text = "Countable Portion (Pieces):"
                    countDisplay.text = "$pieceCount ${if (pieceCount == 1) "piece" else "pieces"}"
                } else {
                    portionLabel.text = "Volume Serving (Rice/Oats/Kanji):"
                    countDisplay.text = "$pieceCount serving(s)"
                }
            }

            btnMinus.setOnClickListener {
                if (pieceCount > 1) {
                    pieceCount--
                    updatePortionLabel()
                }
            }
            btnPlus.setOnClickListener {
                pieceCount++
                updatePortionLabel()
            }

            fun populateVarietiesForCategory(cat: FoodCatalog.FoodCategory) {
                selectedCategory = cat
                isCountable = cat.classification == FoodCatalog.Classification.COUNTABLE
                varietySpinner.adapter = ArrayAdapter(
                    activity,
                    android.R.layout.simple_spinner_dropdown_item,
                    cat.varieties.map { it.name }
                )
                if (cat.varieties.isNotEmpty()) {
                    selectedVariety = cat.varieties[0]
                    etSearch.setText(selectedVariety?.name.orEmpty())
                    etIngredients.setText(selectedVariety?.defaultIngredients.orEmpty())
                    etCooking.setText(selectedVariety?.defaultCookingMethod.orEmpty())
                    pieceCount = selectedVariety?.defaultPieceCount ?: 1
                }
                updatePortionLabel()
            }

            val chipViews = mutableListOf<TextView>()
            FoodCatalog.CATEGORIES.forEachIndexed { idx, cat ->
                val isFirst = idx == 0
                val chip = tv("${cat.icon} ${cat.displayName}", 11.5f, if (isFirst) "#030907" else TEXT_PRIMARY, bold = true).apply {
                    background = DietHealthDashboardState.cardDrawable(
                        density,
                        if (isFirst) ACCENT_GREEN else CARD_SECONDARY,
                        if (isFirst) ACCENT_GREEN else BORDER,
                        16
                    )
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(6) }
                    setOnClickListener {
                        chipViews.forEach { c ->
                            c.setTextColor(Color.parseColor(TEXT_PRIMARY))
                            c.background = DietHealthDashboardState.cardDrawable(density, CARD_SECONDARY, BORDER, 16)
                        }
                        setTextColor(Color.parseColor("#030907"))
                        background = DietHealthDashboardState.cardDrawable(density, ACCENT_GREEN, ACCENT_GREEN, 16)
                        populateVarietiesForCategory(cat)
                    }
                }
                chipViews.add(chip)
                chipContainer.addView(chip)
            }

            varietySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    val v = selectedCategory?.varieties?.getOrNull(pos) ?: return
                    selectedVariety = v
                    etSearch.setText(v.name)
                    etIngredients.setText(v.defaultIngredients)
                    etCooking.setText(v.defaultCookingMethod)
                    pieceCount = v.defaultPieceCount
                    updatePortionLabel()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }

            etSearch.setOnItemClickListener { _, _, position, _ ->
                val selectedName = etSearch.adapter.getItem(position).toString()
                FoodCatalog.findVariety(selectedName)?.let { (cat, v) ->
                    selectedCategory = cat
                    selectedVariety = v
                    isCountable = cat.classification == FoodCatalog.Classification.COUNTABLE
                    etIngredients.setText(v.defaultIngredients)
                    etCooking.setText(v.defaultCookingMethod)
                    pieceCount = v.defaultPieceCount
                    updatePortionLabel()
                }
            }

            selectedCategory?.let { populateVarietiesForCategory(it) }

            val scrollWrap = ScrollView(activity).apply { addView(inner) }

            val dialog = AlertDialog.Builder(activity)
                .setTitle("Add Dish to ${slotKey.lowercase(Locale.US).replaceFirstChar { it.uppercase() }}")
                .setView(scrollWrap)
                .setPositiveButton("3-View Camera", null)
                .setNeutralButton("Save Manual", null)
                .setNegativeButton("Cancel", null)
                .create()

            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val finalName = etSearch.text.toString().trim()
                    if (finalName.isBlank()) {
                        Toast.makeText(activity, "Please enter or select a dish name.", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val effectiveCountable = FoodCatalog.isCountable(finalName, selectedCategory?.id)
                    val dishId = "dish_${System.currentTimeMillis()}"
                    val captureIntent = Intent(activity, DietDishDetailCaptureActivity::class.java).apply {
                        putExtra(DietDishDetailCaptureActivity.EXTRA_DISH_ID, dishId)
                        putExtra(DietDishDetailCaptureActivity.EXTRA_MEAL_SLOT, slotKey)
                        putExtra(DietDishDetailCaptureActivity.EXTRA_DISH_NAME, finalName)
                        putExtra(DietDishDetailCaptureActivity.EXTRA_CATEGORY, selectedCategory?.id ?: "CUSTOM")
                        putExtra(DietDishDetailCaptureActivity.EXTRA_VARIETY, selectedVariety?.name ?: finalName)
                        putExtra(DietDishDetailCaptureActivity.EXTRA_INGREDIENTS, etIngredients.text.toString().trim())
                        putExtra(DietDishDetailCaptureActivity.EXTRA_COOKING_METHOD, etCooking.text.toString().trim())
                        putExtra(DietDishDetailCaptureActivity.EXTRA_IS_COUNTABLE, effectiveCountable)
                        putExtra(DietDishDetailCaptureActivity.EXTRA_PIECE_COUNT, pieceCount)
                        putExtra(DietDishDetailCaptureActivity.EXTRA_REGISTRATION_MODE, DietLocalStore.REG_METHOD_IMAGE_AI)
                    }
                    activity.startActivity(captureIntent)
                    dialog.dismiss()
                }

                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    val finalName = etSearch.text.toString().trim()
                    if (finalName.isBlank()) {
                        Toast.makeText(activity, "Please enter or select a dish name.", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val effectiveCountable = FoodCatalog.isCountable(finalName, selectedCategory?.id)
                    val dishId = "dish_${System.currentTimeMillis()}"
                    val ingr = etIngredients.text.toString().trim()
                    val cook = etCooking.text.toString().trim()

                    DietLocalStore.saveDishDraft(
                        context = activity,
                        dishId = dishId,
                        mealSlot = slotKey,
                        dishName = finalName,
                        category = selectedCategory?.id ?: "CUSTOM",
                        variety = selectedVariety?.name ?: finalName,
                        ingredients = ingr,
                        cookingMethod = cook,
                        foodCategory = if (effectiveCountable) "COUNTABLE" else "VOLUME_BASED",
                        pieceCount = pieceCount,
                        date = db.nowDate(),
                        registrationMethod = DietLocalStore.REG_METHOD_MANUAL_TEXT,
                        quantityUnit = if (effectiveCountable) "Pieces" else "Servings"
                    )

                    HealthMaintenanceClient.createDish(
                        db = db,
                        mealSlot = slotKey,
                        dishName = finalName,
                        ingredients = ingr,
                        cookingMethod = cook,
                        date = db.nowDate()
                    ) { res ->
                        if (res.optBoolean("success", false)) {
                            DietLocalStore.updateDishStatus(activity, dishId, DietLocalStore.STATUS_SYNCED)
                        }
                    }

                    Toast.makeText(activity, "Saved $finalName to $slotKey ✓", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    journalData = DietLocalStore.mergeWithServerJournal(activity, journalData, db.nowDate())
                    renderAll(animate = true)
                    refreshData()
                }
            }

            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            dialog.show()
        }

        private fun showRecalculateDialog(dish: JSONObject) {
            val dishId = dish.optString("dish_id")
            val currentName = dish.optString("confirmed_dish_name").ifBlank {
                dish.optString("user_corrected_dish_name").ifBlank { dish.optString("dish_name") }
            }
            val currentPieces = dish.optInt("piece_count", 1).coerceAtLeast(1)
            val currentIngredients = dish.optString("ingredients_text", "")
            val currentCooking = dish.optString("cooking_method", "")
            val isCountable = FoodCatalog.isCountable(currentName, dish.optString("category", null))

            val inner = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor(BG))
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }
            inner.addView(tv("Correct Dish Name & Portion", 15f, TEXT_PRIMARY, bold = true).apply {
                setPadding(0, 0, 0, dp(8))
            })

            val etName = EditText(activity).apply {
                setText(currentName)
                hint = "Dish Name (e.g. Ghee Dosa, Steamed Rice, Oats)"
                setTextColor(Color.parseColor(TEXT_PRIMARY))
                setHintTextColor(Color.parseColor(TEXT_SECONDARY))
            }
            val etPieces = EditText(activity).apply {
                setText(currentPieces.toString())
                hint = if (isCountable) "Countable pieces (e.g. 2)" else "Volume servings (e.g. 1 bowl)"
                inputType = InputType.TYPE_CLASS_NUMBER
                setTextColor(Color.parseColor(TEXT_PRIMARY))
                setHintTextColor(Color.parseColor(TEXT_SECONDARY))
            }
            val etIngredients = EditText(activity).apply {
                setText(currentIngredients)
                hint = "Ingredients (optional)"
                setTextColor(Color.parseColor(TEXT_PRIMARY))
                setHintTextColor(Color.parseColor(TEXT_SECONDARY))
            }
            val etCooking = EditText(activity).apply {
                setText(currentCooking)
                hint = "Cooking method (optional)"
                setTextColor(Color.parseColor(TEXT_PRIMARY))
                setHintTextColor(Color.parseColor(TEXT_SECONDARY))
            }
            inner.addView(tv("Dish Name:", 11f, TEXT_SECONDARY))
            inner.addView(etName)
            inner.addView(
                tv(
                    if (isCountable) "Piece Count:" else "Volume Serving Count (Rice/Oats/Kanji):",
                    11f,
                    TEXT_SECONDARY
                ).apply { setPadding(0, dp(6), 0, 0) }
            )
            inner.addView(etPieces)
            inner.addView(tv("Ingredients:", 11f, TEXT_SECONDARY).apply { setPadding(0, dp(6), 0, 0) })
            inner.addView(etIngredients)
            inner.addView(tv("Cooking Method:", 11f, TEXT_SECONDARY).apply { setPadding(0, dp(6), 0, 0) })
            inner.addView(etCooking)

            val scrollWrap = ScrollView(activity).apply { addView(inner) }

            val dlg = AlertDialog.Builder(activity)
                .setView(scrollWrap)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Recalculate & Save") { _, _ ->
                    val newName = etName.text.toString().trim().ifBlank { currentName }
                    val newQty = (etPieces.text.toString().toIntOrNull() ?: currentPieces).coerceAtLeast(1)
                    val newIngr = etIngredients.text.toString().trim()
                    val newCook = etCooking.text.toString().trim()
                    val countableAfter = FoodCatalog.isCountable(newName, dish.optString("category", null))
                    val unit = if (countableAfter) "Pieces" else "Servings"

                    // Update local estimate immediately without duplicating dish_id
                    val localEstimate = DietLocalStore.estimateNutritionLocally(newName, newName, newQty, unit, newIngr)
                    DietLocalStore.saveCorrectedGemmaAnalysis(activity, dishId, newName, localEstimate)
                    DietLocalStore.getDish(activity, dishId)?.let { stored ->
                        stored.put("piece_count", newQty)
                        stored.put("quantity_unit", unit)
                        stored.put("food_category", if (countableAfter) "COUNTABLE" else "VOLUME_BASED")
                        stored.put("ingredients_text", newIngr)
                        stored.put("cooking_method", newCook)
                    }

                    Toast.makeText(activity, "Recalculating nutrition for $newName...", Toast.LENGTH_SHORT).show()
                    HealthMaintenanceClient.recalculateDishNutrition(
                        db = db,
                        dishId = dishId,
                        correctedDishName = newName,
                        pieceCount = newQty,
                        ingredientsText = newIngr,
                        cookingMethod = newCook,
                        calibrationOverride = null
                    ) { res ->
                        uiHandler.post {
                            if (res.optBoolean("success", false)) {
                                val updatedAnalysis = res.optJSONObject("analysis") ?: res.optJSONObject("gemini_analysis")
                                if (updatedAnalysis != null) {
                                    DietLocalStore.saveCorrectedGemmaAnalysis(activity, dishId, newName, updatedAnalysis)
                                }
                                Toast.makeText(activity, "Nutrition recalculated ✓", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(
                                    activity,
                                    "Saved corrected portion locally (backend: ${res.optString("error", "offline")})",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            journalData = DietLocalStore.mergeWithServerJournal(activity, journalData, db.nowDate())
                            renderAll(animate = true)
                            refreshData()
                        }
                    }
                }
                .create()
            dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            dlg.show()
        }

        private fun showSkipDinnerDialog() {
            val wrap = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            val etReason = EditText(activity).apply {
                hint = "Reason for skipping dinner (e.g. Intermittent fasting)"
            }
            wrap.addView(etReason)
            val dlg = AlertDialog.Builder(activity)
                .setTitle("Skip Dinner")
                .setMessage("Dinner may only be skipped with an authorized reason.")
                .setView(wrap)
                .setPositiveButton("Confirm Skip") { _, _ ->
                    val reason = etReason.text.toString().trim()
                    if (reason.isBlank()) {
                        Toast.makeText(activity, "Reason is mandatory to skip dinner.", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    HealthMaintenanceClient.skipDinner(db, db.nowDate(), reason) { res ->
                        uiHandler.post {
                            if (res.optBoolean("success", false)) {
                                Toast.makeText(activity, "Dinner skipped.", Toast.LENGTH_SHORT).show()
                                refreshData()
                            } else {
                                Toast.makeText(activity, res.optString("error", "Could not skip dinner."), Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .create()
            dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            dlg.show()
        }

        private fun showLogWorkoutDialog() {
            val layout = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(16), dp(20), dp(16))
            }
            val etName = EditText(activity).apply { hint = "Exercise Name (e.g. Bench Press)" }
            val etSets = EditText(activity).apply { hint = "Sets (e.g. 4)"; inputType = InputType.TYPE_CLASS_NUMBER }
            val etReps = EditText(activity).apply { hint = "Reps per set (e.g. 10)"; inputType = InputType.TYPE_CLASS_NUMBER }
            val etWeight = EditText(activity).apply {
                hint = "Weight in kg (e.g. 60)"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            }
            val etDuration = EditText(activity).apply { hint = "Duration minutes (e.g. 45)"; inputType = InputType.TYPE_CLASS_NUMBER }

            layout.addView(etName)
            layout.addView(etSets)
            layout.addView(etReps)
            layout.addView(etWeight)
            layout.addView(etDuration)

            val scrollWrap = ScrollView(activity).apply { addView(layout) }

            val dlg = AlertDialog.Builder(activity)
                .setTitle("Log Gym Exercise")
                .setView(scrollWrap)
                .setPositiveButton("Record") { _, _ ->
                    val name = etName.text.toString().trim().ifBlank { "Strength Workout" }
                    val sets = etSets.text.toString().toIntOrNull() ?: 3
                    val reps = etReps.text.toString().toIntOrNull() ?: 10
                    val weight = etWeight.text.toString().toDoubleOrNull()
                    val dur = etDuration.text.toString().toIntOrNull() ?: 30

                    HealthMaintenanceClient.recordWorkout(
                        db = db,
                        date = db.nowDate(),
                        exerciseName = name,
                        sets = sets,
                        reps = reps,
                        weightKg = weight,
                        durationMins = dur,
                        activeCalories = dur * 6.5
                    ) { res ->
                        uiHandler.post {
                            if (res.optBoolean("success", false)) {
                                Toast.makeText(activity, "Exercise recorded ✓", Toast.LENGTH_SHORT).show()
                                refreshData()
                            } else {
                                Toast.makeText(activity, res.optString("error", "Failed to record."), Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .create()
            dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            dlg.show()
        }

        private fun showPhotoPreviewDialog(title: String, path: String) {
            val file = File(path)
            if (!file.isFile || file.length() <= 0L) {
                Toast.makeText(activity, "Photo file not available locally.", Toast.LENGTH_SHORT).show()
                return
            }
            val wrap = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor(BG))
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            wrap.addView(tv(title, 13.5f, TEXT_PRIMARY, bold = true).apply { setPadding(0, 0, 0, dp(8)) })
            val previewIv = ImageView(activity).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = title
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360))
            }
            ImageDecodeOptimizer.loadFileIntoImageViewAsync(file, previewIv, 900, 900)
            wrap.addView(previewIv)
            AlertDialog.Builder(activity)
                .setView(wrap)
                .setPositiveButton("Close", null)
                .show()
        }

        // ═══════════════════════════════════════════════════════════════════════
        // SHARED UI HELPERS
        // ═══════════════════════════════════════════════════════════════════════

        private fun miniStatBox(label: String, value: String, valueColorHex: String, rightMarginDp: Int): View {
            val isLongText = value.length > 9 || value.contains(" ")
            return LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, BORDER_SUBTLE, 10)
                setPadding(dp(7), dp(7), dp(7), dp(7))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(rightMarginDp)
                }
                addView(tv(label, 9.5f, TEXT_SECONDARY, bold = true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                addView(tv(value, if (isLongText) 10.5f else 12.5f, valueColorHex, bold = true).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(3), 0, 0)
                })
            }
        }

        private fun statusBadge(label: String, accentHex: String): TextView {
            return tv(label, 10f, accentHex, bold = true).apply {
                background = DietHealthDashboardState.cardDrawable(density, CARD_PRIMARY, accentHex, 8)
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
        }

        private fun pillActionButton(
            label: String,
            textColor: String,
            bgHex: String,
            strokeHex: String,
            onClick: () -> Unit
        ): TextView {
            return tv(label, 11.5f, textColor, bold = true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(38)
                background = DietHealthDashboardState.cardDrawable(density, bgHex, strokeHex, 10)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { onClick() }
            }
        }

        private fun cardActionButton(
            label: String,
            textColor: String,
            bgHex: String,
            strokeHex: String,
            rightMarginDp: Int,
            onClick: () -> Unit
        ): TextView {
            return tv(label, 11.5f, textColor, bold = true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(44)
                maxLines = 1
                background = DietHealthDashboardState.cardDrawable(density, bgHex, strokeHex, 10)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(rightMarginDp)
                }
                setOnClickListener { onClick() }
            }
        }

        private fun tv(text: String, sizeSp: Float, colorHex: String, bold: Boolean = false): TextView {
            return TextView(activity).apply {
                this.text = text
                textSize = sizeSp
                setTextColor(Color.parseColor(colorHex))
                tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
                if (bold) setTypeface(typeface, Typeface.BOLD)
            }
        }

        private fun matchWrap() = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        private fun sectionParams(bottomDp: Int) = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(bottomDp) }

        private fun dp(v: Int): Int = (v * density).toInt()
    }
}
