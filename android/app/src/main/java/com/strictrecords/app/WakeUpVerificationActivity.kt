@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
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
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Wake-Up Verification (CameraX + Calibrated Eye-Gaze Verification):
 * 1. 10-Second Eye Calibration Scan (neutral eye-contour + open-eye calibration)
 * 2. 3-Direction Eye-Gaze challenges (LEFT -> RIGHT -> UP) with 600ms continuous hold verification & audible detection beep
 * 3. Evidence Upload (0/3..3/3 acknowledged) -> Gemini Vision Analysis
 * 4. Multi-Frame Consistency checks (1 reference + 3 distinct directional frames)
 */
class WakeUpVerificationActivity : Activity(), LifecycleOwner {

    companion object {
        const val REQUEST_CODE = 1190
        const val EXTRA_DATE = "wakeup_date"
        const val EXTRA_IS_DEV_MODE = "wakeup_is_dev_mode"
        const val EXTRA_VERIFIED = "wakeup_verified"
        private const val REQUEST_CAMERA_PERMISSION = 1101
        private const val SCAN_DURATION_MS = 10_000L
        private const val CHALLENGE_TIMEOUT_MS = 15_000L
        private const val HOLD_STABLE_MS = 600L
        private const val MIN_HOLD_FRAMES = 3
        private const val MIN_SAMPLE_INTERVAL_MS = 160L
        private const val TAG = "WakeUpVerifyActivity"
    }

    private data class ChallengeCaptureBundle(
        val record: WakeUpIdentityLivenessVerifier.CapturedChallengeRecord,
        val file: File,
        val telemetryJson: JSONObject,
        val captureTimestampIso: String,
        val durableRecord: WakeUpSubmissionCoordinator.DurableWakeUpSubmission? = null
    )

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(EverydayTropicalTheme.compactDisplayContext(newBase))
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    // Core UI views
    private lateinit var previewView: PreviewView
    private lateinit var overlayView: FaceHeadOverlayView
    private lateinit var directionBannerOverlay: TextView
    private lateinit var headerTitleText: TextView
    private lateinit var headerSubtitleText: TextView
    private lateinit var demoBadgeText: TextView
    private lateinit var statusBadgeText: TextView
    private lateinit var exitBtn: TextView
    private lateinit var stepPills: List<TextView>
    private lateinit var guidanceBannerText: TextView
    private lateinit var timerSummaryText: TextView
    private lateinit var progressBar: ProgressBar

    // Compact lower status panel (separate real workflow states)
    private lateinit var scanMetricValueText: TextView
    private lateinit var calibrationMetricValueText: TextView
    private lateinit var capturedMetricValueText: TextView
    private lateinit var uploadedMetricValueText: TextView
    private lateinit var identityMetricValueText: TextView
    private lateinit var geminiMetricValueText: TextView
    private lateinit var consistencyMetricValueText: TextView
    private lateinit var directionChipViews: Map<WakeUpEyeScanAnalyzer.Direction, TextView>
    private lateinit var outcomeBannerText: TextView
    private lateinit var detailsToggleBtn: TextView
    private lateinit var detailsContainer: LinearLayout
    private lateinit var detailsStatusText: TextView
    private lateinit var pipelineSummaryText: TextView
    private lateinit var wakeupDiagnosticsPanel: UploadDiagnosticsPanelView
    private lateinit var actionBtn: TextView
    private var detailsExpanded = false
    private var pipelineScope: CoroutineScope? = null
    private var pipelineJob: Job? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private var analysisExecutor: ExecutorService? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private val processingFrame = AtomicBoolean(false)
    private val capturingChallengeInFlight = AtomicBoolean(false)
    private val refSaveInFlight = AtomicBoolean(false)
    private val finalVerificationInFlight = AtomicBoolean(false)
    private val postAckReconcileInFlight = AtomicBoolean(false)

    private var verificationDate = ""
    private var isDevMode = false
    private var sessionId = ""
    private val db by lazy { StrictRecordsLocalDb.getInstance(this) }

    // Authoritative workflow, head-pose smoother & calibration state
    private lateinit var flowState: WakeUpVerificationState
    private val poseConfig = WakeUpEyeScanAnalyzer.HeadPoseConfig(holdDurationMs = HOLD_STABLE_MS, minHoldFrames = MIN_HOLD_FRAMES)
    private val smoother = WakeUpEyeScanAnalyzer.PoseSmoother(poseConfig.emaAlpha)
    private val baseline = WakeUpEyeScanAnalyzer.HeadPoseBaseline()
    private var lastSubmittedElapsedMs = 0L
    private var frameCounter = 0L
    private var bestRefSharpness = -1.0
    private var bestRefFrameId = -1L
    private var bestRefFaceScaleRatio = 0f
    private var bestRefFile: File? = null
    private var bestRefChecksum = ""
    private var bestRefEvidenceId = ""
    private var bestRefSubmissionId = ""
    private var bestRefDurableRecord: WakeUpSubmissionCoordinator.DurableWakeUpSubmission? = null

    private fun currentAccountId(): String =
        runCatching { FirebaseAuthManager.currentUserId(this) }.getOrDefault("")
            .ifBlank { runCatching { db.getDeviceRegistration()?.optString("account_id").orEmpty() }.getOrDefault("") }
            .ifBlank { runCatching { FaceTemplateStore.currentUserId(this) }.getOrDefault("") }
            .ifBlank { "user_lok" }

    // Stage 2 challenge tracking (600ms continuous hold)
    private var challengeStartedElapsedMs = 0L
    private var holdStartedElapsedMs = 0L
    private var holdFrameCount = 0
    private var lastCapturedNoticeUntilMs = 0L
    private val capturedBundles = CopyOnWriteArrayList<ChallengeCaptureBundle>()
    private val geminiResults = java.util.concurrent.ConcurrentHashMap<String, WakeUpGeminiVisionClient.ChallengeAnalysisResult>()
    private val liveIdentityTracker = LiveIdentitySequenceTracker(minConsecutiveMatches = 3, maxConsecutiveMismatchesBeforeReject = 2)
    private var liveIdentityGray: IntArray? = null
    @Volatile private var attemptRejectedFlag = false

    // Reusable YUV conversion buffers
    private var yuvBufs: Array<ByteArray>? = null
    private var rgbPixels = IntArray(0)
    @Volatile private var usingFrontCamera = true
    @Volatile private var toneGenerator: ToneGenerator? = null

    private fun ensureToneGenerator(): ToneGenerator? {
        val existing = toneGenerator
        if (existing != null) return existing
        return runCatching {
            ToneGenerator(AudioManager.STREAM_MUSIC, 90).also { toneGenerator = it }
        }.getOrNull()
    }

    private fun persistProofVerdict(validated: Boolean, summary: String) {
        runCatching {
            db.setWakeConfig("camera_proof_verdict", verificationDate, isDevMode, if (validated) "VALIDATED" else "NOT_VALIDATED")
            db.setWakeConfig("camera_proof_reason", verificationDate, isDevMode, summary)
        }
    }

    private fun playDetectionBeep(doubleAck: Boolean = false) {
        runCatching {
            val tone = if (doubleAck) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_BEEP
            val durationMs = if (doubleAck) 220 else 150
            ensureToneGenerator()?.startTone(tone, durationMs)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        verificationDate = intent?.getStringExtra(EXTRA_DATE).orEmpty().ifBlank { db.currentScheduleDate() }
        isDevMode = intent?.getBooleanExtra(EXTRA_IS_DEV_MODE, false) ?: false
        sessionId = "wake_${verificationDate.replace("-", "")}_${UUID.randomUUID().toString().take(8)}"
        flowState = WakeUpVerificationState(isDemoMode = isDevMode, scanRequiredMs = SCAN_DURATION_MS, randomizeDirections = true)

        analysisExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "WakeUp-HeadPose-Analysis").apply { isDaemon = true }
        }

        buildCameraFirstUi()

        if (!FaceTemplateStore.isEnrolledForUser(this)) {
            flowState.onTemplateLoaded(false)
            val err = "Registered face required before wake-up verification."
            flowState.markFailed(err)
            persistProofVerdict(false, err)
            actionBtn.visibility = View.VISIBLE
            actionBtn.text = "Register Face Profile"
            actionBtn.setOnClickListener {
                startActivityForResult(
                    android.content.Intent(this, FaceRegistrationActivity::class.java),
                    FaceRegistrationActivity.REQUEST_CODE
                )
            }
            updateUiFromState()
            return
        }

        flowState.onTemplateLoaded(true)
        if (!isDevMode) {
            val persisted = WakeUpSubmissionCoordinator.latestRecordForDate(filesDir, verificationDate, currentAccountId())
            if (persisted != null && (
                    persisted.state == WakeUpVerificationState.SubmissionPipelineState.POINTS_CREDIT_RECONCILIATION_ERROR ||
                        persisted.state == WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDIT_ERROR
                    )
            ) {
                flowState.onEvidenceSavedLocally(persisted.evidenceId, persisted.submissionId)
                flowState.onPointsCreditReconciliationError(persisted.lastError.ifBlank { "Points ledger reconciliation incomplete" })
                actionBtn.visibility = View.VISIBLE
                actionBtn.text = WakeUpSubmissionCoordinator.RECOVERY_ACTION_RETRY_POINTS
                actionBtn.setOnClickListener { retryPersistedPointsCredit(persisted) }
                updateUiFromState()
                return
            }
        }
        val cooldownMs = WakeUpSecurityPolicy.getCooldownRemainingMs(this)
        if (cooldownMs > 0L) {
            val sec = ((cooldownMs + 999L) / 1000L).toInt()
            val err = "Too many failed identity checks. Security cooldown active (${sec}s remaining)."
            flowState.markFailed(err)
            persistProofVerdict(false, err)
            actionBtn.visibility = View.VISIBLE
            actionBtn.text = "Close"
            actionBtn.setOnClickListener {
                setResult(RESULT_CANCELED)
                finish()
            }
            updateUiFromState()
            return
        }

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION)
        } else {
            startCameraX()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FaceRegistrationActivity.REQUEST_CODE && FaceTemplateStore.isEnrolledForUser(this)) {
            attemptRejectedFlag = false
            liveIdentityTracker.reset()
            liveIdentityGray = null
            flowState = WakeUpVerificationState(isDemoMode = isDevMode, scanRequiredMs = SCAN_DURATION_MS, randomizeDirections = true)
            actionBtn.visibility = View.GONE
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startCameraX()
            } else {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION)
            }
            updateUiFromState()
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        startPipelineObservation()
    }

    override fun onResume() {
        super.onResume()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            cameraProvider == null &&
            flowState.phase != WakeUpVerificationState.FlowPhase.FINALIZING &&
            flowState.phase != WakeUpVerificationState.FlowPhase.COMPLETED &&
            flowState.phase != WakeUpVerificationState.FlowPhase.FAILED
        ) {
            startCameraX()
        }
        updateUiFromState()
    }

    override fun onPause() {
        flowState.onAppBackgrounded()
        holdStartedElapsedMs = 0L
        holdFrameCount = 0
        smoother.reset()
        uiHandler.post { updateUiFromState() }
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        releaseCameraResources()
        super.onPause()
    }

    override fun onStop() {
        stopPipelineObservation()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        stopPipelineObservation()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        uiHandler.removeCallbacksAndMessages(null)
        releaseCameraResources()
        runCatching { toneGenerator?.release() }
        toneGenerator = null
        analysisExecutor?.shutdownNow()
        analysisExecutor = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCameraX()
            } else {
                flowState.markCalibrationFailed("Front camera permission required")
                guidanceBannerText.text = "Allow front camera access to start verification"
                actionBtn.visibility = View.VISIBLE
                actionBtn.text = "Grant Camera Permission"
                actionBtn.setOnClickListener {
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION)
                }
                updateUiFromState()
            }
        }
    }

    private fun buildCameraFirstUi() {
        EverydayTropicalTheme.ensureInitialized(this)
        val p = EverydayTropicalTheme.palette(this)
        val d = resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt().coerceAtLeast(1)
        fun sp(tv: TextView, size: Float) = tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(p.bg))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // 1. Header ("Wake-Up Verification")
        val headerContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(10f), dp(12f), dp(8f))
            setBackgroundColor(Color.parseColor(p.headerBg))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8f)
            }
        }
        headerTitleText = TextView(this).apply {
            text = "Wake-Up Verification"
            tag = "wakeup_header_title"
            setTextColor(Color.parseColor(p.textPrimary))
            sp(this, 17f)
            typeface = EverydayTropicalTheme.serifBold(this@WakeUpVerificationActivity)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        headerSubtitleText = TextView(this).apply {
            text = flowState.headerSubtitle()
            tag = "wakeup_header_subtitle"
            setTextColor(Color.parseColor(p.accentGold))
            sp(this, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2f), 0, 0)
        }
        titleCol.addView(headerTitleText)
        titleCol.addView(headerSubtitleText)
        headerRow.addView(titleCol)

        demoBadgeText = TextView(this).apply {
            text = "DEMO"
            tag = "wakeup_demo_badge"
            visibility = if (isDevMode) View.VISIBLE else View.GONE
            setTextColor(Color.parseColor(p.accentGold))
            sp(this, 10.5f)
            typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
            setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
            background = GradientDrawable().apply {
                cornerRadius = dp(99f).toFloat()
                setColor(Color.parseColor(p.accentGoldSoft))
                setStroke(dp(1f), Color.parseColor(p.accentGold))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6f) }
        }
        headerRow.addView(demoBadgeText)

        statusBadgeText = TextView(this).apply {
            text = "Active"
            tag = "wakeup_status_badge"
            setTextColor(Color.parseColor(p.green))
            sp(this, 11f)
            typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6f) }
        }
        headerRow.addView(statusBadgeText)

        exitBtn = TextView(this).apply {
            text = "Exit"
            tag = "wakeup_exit_btn"
            contentDescription = "Exit Wake-Up Verification"
            setTextColor(Color.parseColor(p.textPrimary))
            sp(this, 13f)
            typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
            gravity = Gravity.CENTER
            minimumWidth = dp(48f)
            minimumHeight = dp(44f)
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor(p.surfaceAlt))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                setResult(RESULT_CANCELED)
                finish()
            }
        }
        headerRow.addView(exitBtn)
        headerContainer.addView(headerRow)

        // 2. 4-Step Indicator Pills
        val labels = listOf(
            "1. Eye Scan",
            "2. Eye Gaze",
            "3. Gemini Analysis",
            "4. Consistency"
        )
        val pills = mutableListOf<TextView>()
        val stepperWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8f) }
        }
        val compactGrid = resources.configuration.screenWidthDp < 560
        if (compactGrid) {
            for (rowIdx in 0..1) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { if (rowIdx == 0) bottomMargin = dp(5f) }
                }
                for (colIdx in 0..1) {
                    val stepIdx = rowIdx * 2 + colIdx
                    val pill = buildStepPill(labels[stepIdx], "wakeup_step_${stepIdx + 1}", dp(8f), dp(5f)) { tv ->
                        sp(tv, 11f)
                    }
                    pill.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx == 0) rightMargin = dp(6f)
                    }
                    pills.add(pill)
                    row.addView(pill)
                }
                stepperWrap.addView(row)
            }
        } else {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            labels.forEachIndexed { idx, lbl ->
                val pill = buildStepPill(lbl, "wakeup_step_${idx + 1}", dp(8f), dp(6f)) { tv ->
                    sp(tv, 11.5f)
                }
                pill.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < labels.lastIndex) rightMargin = dp(6f)
                }
                pills.add(pill)
                row.addView(pill)
            }
            stepperWrap.addView(row)
        }
        stepPills = pills
        headerContainer.addView(stepperWrap)
        root.addView(headerContainer)

        // 3. Large Unobstructed CameraX Viewport
        val cameraStageHost = FrameLayout(this).apply {
            setPadding(dp(12f), dp(6f), dp(12f), dp(4f))
            minimumHeight = dp(280f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val cameraFrame = CameraAspectFrameLayout(this).apply {
            tag = "wakeup_camera_frame"
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = dp(16f).toFloat()
                setColor(Color.parseColor("#081610"))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }

        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        overlayView = FaceHeadOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        cameraFrame.addView(previewView)
        cameraFrame.addView(overlayView)

        // Subtle top-edge pill inside camera frame showing directional arrow prompt without covering face
        directionBannerOverlay = TextView(this).apply {
            tag = "wakeup_direction_overlay"
            text = "Look straight ahead"
            setTextColor(Color.parseColor("#F1F0E7"))
            sp(this, 13f)
            typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            background = GradientDrawable().apply {
                cornerRadius = dp(99f).toFloat()
                setColor(Color.parseColor("#CC0D2319"))
                setStroke(dp(1f), Color.parseColor("#7AA6D69A"))
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = dp(8f) }
        }
        cameraFrame.addView(directionBannerOverlay)

        // Clean bottom-edge instruction & progress bar inside camera frame
        val edgePromptBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(7f), dp(12f), dp(8f))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#DB071B13"))
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        val timerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        guidanceBannerText = TextView(this).apply {
            text = "Look straight at the camera and keep your face centred."
            tag = "wakeup_guidance_text"
            setTextColor(Color.parseColor("#F1F0E7"))
            sp(this, 13f)
            typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8f)
            }
        }
        timerSummaryText = TextView(this).apply {
            text = "10.0s left"
            tag = "wakeup_timer_text"
            setTextColor(Color.parseColor("#D4B56B"))
            sp(this, 12.5f)
            typeface = EverydayTropicalTheme.monoBold(this@WakeUpVerificationActivity)
            maxLines = 1
        }
        timerRow.addView(guidanceBannerText)
        timerRow.addView(timerSummaryText)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            tag = "wakeup_progress_bar"
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(5f)
            ).apply { topMargin = dp(5f) }
        }
        edgePromptBar.addView(timerRow)
        edgePromptBar.addView(progressBar)
        cameraFrame.addView(edgePromptBar)
        cameraStageHost.addView(cameraFrame)
        root.addView(cameraStageHost)

        // 4. Compact Lower Progress Summary (separated states per specification)
        val maxLowerPx = (resources.displayMetrics.heightPixels * 0.42f).toInt().coerceAtLeast(dp(260f))
        val lowerScroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxLowerPx, MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val lowerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "wakeup_lower_panel"
            setPadding(dp(12f), dp(9f), dp(12f), dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = dp(16f).toFloat()
                setColor(Color.parseColor(p.surfaceSolid))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(12f), dp(2f), dp(12f), dp(10f))
            }
        }

        // Top 2x2 separated status cells: Scan | Calibration | Captures | Upload
        fun addStatCell(parent: LinearLayout, label: String, initial: String, endMargin: Boolean): TextView {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(Color.parseColor(p.surfaceLow))
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (endMargin) rightMargin = dp(6f)
                }
            }
            cell.addView(TextView(this).apply {
                text = label
                setTextColor(Color.parseColor(p.textDim))
                sp(this, 10f)
                typeface = EverydayTropicalTheme.sansRegular(this@WakeUpVerificationActivity)
            })
            val valTv = TextView(this).apply {
                text = initial
                setTextColor(Color.parseColor(p.textPrimary))
                sp(this, 12f)
                typeface = EverydayTropicalTheme.monoBold(this@WakeUpVerificationActivity)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            cell.addView(valTv)
            parent.addView(cell)
            return valTv
        }

        val metricsRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(5f) }
        }
        scanMetricValueText = addStatCell(metricsRow1, "Initial Eye Scan", "In progress", true)
        calibrationMetricValueText = addStatCell(metricsRow1, "Eye Calibration", "In progress", false)
        lowerPanel.addView(metricsRow1)

        val metricsRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6f) }
        }
        capturedMetricValueText = addStatCell(metricsRow2, "Directional Captures", "0/${flowState.totalChallengeCount}", true)
        uploadedMetricValueText = addStatCell(metricsRow2, "Evidence Upload", "0/${flowState.totalChallengeCount}", false)
        lowerPanel.addView(metricsRow2)

        // Direction chips with clear arrows
        val dirRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6f) }
        }
        val chipsMap = linkedMapOf<WakeUpEyeScanAnalyzer.Direction, TextView>()
        flowState.challengeDirections.forEachIndexed { idx, dir ->
            val arrow = when (dir) {
                WakeUpEyeScanAnalyzer.Direction.LEFT -> "← LEFT"
                WakeUpEyeScanAnalyzer.Direction.RIGHT -> "RIGHT →"
                WakeUpEyeScanAnalyzer.Direction.UP -> "↑ UP"
            }
            val tv = TextView(this).apply {
                text = arrow
                sp(this, 10.5f)
                typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
                gravity = Gravity.CENTER
                setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < flowState.challengeDirections.lastIndex) rightMargin = dp(5f)
                }
            }
            chipsMap[dir] = tv
            dirRow.addView(tv)
        }
        directionChipViews = chipsMap
        lowerPanel.addView(dirRow)

        fun addInlineStatusRow(label: String): TextView {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2f), 0, dp(2f))
            }
            row.addView(TextView(this).apply {
                text = label
                setTextColor(Color.parseColor(p.textSecondary))
                sp(this, 11.5f)
                typeface = EverydayTropicalTheme.sansRegular(this@WakeUpVerificationActivity)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val tv = TextView(this).apply {
                setTextColor(Color.parseColor(p.textPrimary))
                sp(this, 11.5f)
                typeface = EverydayTropicalTheme.monoBold(this@WakeUpVerificationActivity)
                gravity = Gravity.END
            }
            row.addView(tv)
            lowerPanel.addView(row)
            return tv
        }
        identityMetricValueText = addInlineStatusRow("Registered Identity")
        geminiMetricValueText = addInlineStatusRow("Gemini Analysis")
        consistencyMetricValueText = addInlineStatusRow("Multi-Frame Consistency")

        outcomeBannerText = TextView(this).apply {
            setTextColor(Color.parseColor(p.accentGold))
            sp(this, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
            setPadding(0, dp(4f), 0, dp(2f))
        }
        lowerPanel.addView(outcomeBannerText)

        // Expandable Head-Pose Telemetry & Status Details
        detailsToggleBtn = TextView(this).apply {
            text = "Verification Details & Pose Telemetry ▾"
            tag = "wakeup_details_toggle"
            setTextColor(Color.parseColor(p.teal))
            sp(this, 11.5f)
            typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
            minimumHeight = dp(34f)
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                detailsExpanded = !detailsExpanded
                detailsContainer.visibility = if (detailsExpanded) View.VISIBLE else View.GONE
                text = if (detailsExpanded) "Verification Details & Pose Telemetry ▴" else "Verification Details & Pose Telemetry ▾"
            }
        }
        lowerPanel.addView(detailsToggleBtn)

        detailsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "wakeup_details_body"
            visibility = View.GONE
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor(p.surfaceLow))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4f) }
        }
        detailsStatusText = TextView(this).apply {
            setTextColor(Color.parseColor(p.textSecondary))
            sp(this, 11f)
            typeface = EverydayTropicalTheme.sansRegular(this@WakeUpVerificationActivity)
            setLineSpacing(dp(2f).toFloat(), 1f)
        }
        detailsContainer.addView(detailsStatusText)
        detailsContainer.addView(TextView(this).apply {
            text = "Scope note: Offline ML Kit head-pose tracking confirms measured Euler orientation changes and distinct frame captures. It does not independently certify biometric identity or hardware 3D liveness."
            setTextColor(Color.parseColor(p.textDim))
            sp(this, 10.5f)
            typeface = EverydayTropicalTheme.sansRegular(this@WakeUpVerificationActivity)
            setPadding(0, dp(6f), 0, 0)
        })
        lowerPanel.addView(detailsContainer)

        pipelineSummaryText = TextView(this).apply {
            tag = "wakeup_pipeline_summary"
            visibility = View.GONE
            setTextColor(Color.parseColor(p.teal))
            sp(this, 11f)
            typeface = EverydayTropicalTheme.monoRegular(this@WakeUpVerificationActivity)
            setPadding(0, dp(6f), 0, dp(4f))
        }
        lowerPanel.addView(pipelineSummaryText)

        wakeupDiagnosticsPanel = UploadDiagnosticsPanelView(this, initiallyExpanded = false).apply {
            tag = "wakeup_diagnostics_panel"
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4f) }
        }
        lowerPanel.addView(wakeupDiagnosticsPanel)

        actionBtn = TextView(this).apply {
            visibility = View.GONE
            setTextColor(Color.parseColor(p.onAccent))
            sp(this, 13.5f)
            typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
            gravity = Gravity.CENTER
            minimumHeight = dp(48f)
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(99f).toFloat()
                setColor(Color.parseColor(p.accentGold))
            }
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8f) }
        }
        lowerPanel.addView(actionBtn)
        lowerScroll.addView(lowerPanel)
        root.addView(lowerScroll)

        setContentView(root)
        updateUiFromState()
    }

    private fun buildStepPill(
        label: String,
        viewTag: String,
        padH: Int,
        padV: Int,
        styleFn: (TextView) -> Unit
    ): TextView = TextView(this).apply {
        text = label
        tag = viewTag
        styleFn(this)
        typeface = EverydayTropicalTheme.sansBold(this@WakeUpVerificationActivity)
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(padH, padV, padH, padV)
    }

    private fun startCameraX() {
        StartupStageCoordinator.ensureFeatureInitialized("wakeup_camera_ml") {
            WakeUpEyeScanAnalyzer.ensureInitialized()
            FaceBiometricEngine.ensureInitialized()
        }
        if (WakeUpCameraSession.isCamera2Active()) {
            WakeUpCameraSession.releaseActive()
        }
        if (WakeUpCameraSession.inUse() && WakeUpCameraSession.isCamera2Active()) {
            uiHandler.post {
                flowState.markCalibrationFailed("Camera is busy with another check. Close it and retry.")
                actionBtn.visibility = View.VISIBLE
                actionBtn.text = "Retry Camera"
                actionBtn.setOnClickListener { recreate() }
                updateUiFromState()
            }
            return
        }
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (isFinishing || isDestroyed || lifecycleRegistry.currentState == Lifecycle.State.DESTROYED) {
                return@addListener
            }
            if (WakeUpCameraSession.isCamera2Active()) {
                WakeUpCameraSession.releaseActive()
            }
            try {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()

                val preview = Preview.Builder()
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(android.util.Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                val exec = analysisExecutor ?: return@addListener
                analysis.setAnalyzer(exec) { imageProxy ->
                    processCameraFrame(imageProxy)
                }

                val hasFront = runCatching { provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
                val hasBack = runCatching { provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false)
                val selector = when {
                    hasFront -> {
                        usingFrontCamera = true
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    }
                    hasBack -> {
                        usingFrontCamera = false
                        Log.w(TAG, "Front camera unavailable; using rear camera preview fallback")
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    else -> throw IllegalStateException("No available camera lens on device")
                }

                WakeUpCameraSession.setCameraXActive(true)
                provider.bindToLifecycle(this, selector, preview, analysis)
                IndependentHeartbeatManager.updateCameraState(true, "CAPTURING")
                uiHandler.post {
                    flowState.onCameraReady()
                    updateUiFromState()
                }
            } catch (e: Exception) {
                WakeUpCameraSession.setCameraXActive(false)
                Log.e(TAG, "CameraX startup failed: ${e.message}", e)
                FaceTemplateStore.recordVerificationAudit(this, passed = false, reasonCode = "CAMERA_UNAVAILABLE")
                uiHandler.post {
                    flowState.markCalibrationFailed("Camera unavailable: ${e.message ?: "error"}")
                    actionBtn.visibility = View.VISIBLE
                    actionBtn.text = "Retry Camera"
                    actionBtn.setOnClickListener { recreate() }
                    updateUiFromState()
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun releaseCameraResources() {
        val doRelease = Runnable {
            runCatching { cameraProvider?.unbindAll() }
            cameraProvider = null
            WakeUpCameraSession.setCameraXActive(false)
            IndependentHeartbeatManager.updateCameraState(false, "IDLE")
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            doRelease.run()
        } else {
            uiHandler.post(doRelease)
        }
    }

    private fun abortAttemptForSecurity(reason: String, reasonCode: String) {
        if (attemptRejectedFlag) return
        attemptRejectedFlag = true
        runCatching { ensureToneGenerator()?.startTone(ToneGenerator.TONE_PROP_NACK, 260) }
        val cooldownMs = WakeUpSecurityPolicy.recordFailure(this, reasonCode)
        val fullMsg = if (cooldownMs > 0L) {
            val sec = ((cooldownMs + 999L) / 1000L).toInt()
            "$reason Security cooldown active (${sec}s)."
        } else {
            reason
        }
        capturedBundles.forEach { b ->
            b.durableRecord?.let { dur ->
                WakeUpSubmissionCoordinator.saveRecord(
                    filesDir,
                    dur.copy(
                        state = WakeUpVerificationState.SubmissionPipelineState.REJECTED,
                        validationStatus = "REJECTED",
                        lastError = fullMsg,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
        }
        capturedBundles.clear()
        bestRefFile = null
        bestRefChecksum = ""
        bestRefDurableRecord = null
        bestRefSharpness = -1.0
        holdStartedElapsedMs = 0L
        holdFrameCount = 0
        flowState.markFailed(fullMsg)
        persistProofVerdict(false, fullMsg)
        uiHandler.post {
            releaseCameraResources()
            directionBannerOverlay.text = if (reasonCode == "MULTIPLE_FACES") "Multiple Faces Detected" else "Identity Rejected"
            guidanceBannerText.text = fullMsg
            actionBtn.visibility = View.VISIBLE
            if (cooldownMs > 0L) {
                actionBtn.text = "Close"
                actionBtn.setOnClickListener {
                    setResult(RESULT_CANCELED)
                    finish()
                }
            } else if (reasonCode == "FACE_NOT_REGISTERED" || reasonCode == "TEMPLATE_USER_MISMATCH") {
                actionBtn.text = "Register Face Profile"
                actionBtn.setOnClickListener {
                    startActivityForResult(
                        Intent(this, FaceRegistrationActivity::class.java),
                        FaceRegistrationActivity.REQUEST_CODE
                    )
                }
            } else {
                actionBtn.text = "Retry Wake-Up Verification"
                actionBtn.setOnClickListener { recreate() }
            }
            updateUiFromState()
        }
    }

    private fun processCameraFrame(imageProxy: ImageProxy) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val p = flowState.phase
        if (attemptRejectedFlag ||
            capturingChallengeInFlight.get() ||
            p == WakeUpVerificationState.FlowPhase.FINALIZING ||
            p == WakeUpVerificationState.FlowPhase.COMPLETED ||
            p == WakeUpVerificationState.FlowPhase.FAILED ||
            p == WakeUpVerificationState.FlowPhase.CHALLENGE_RETRY ||
            nowElapsed - lastSubmittedElapsedMs < MIN_SAMPLE_INTERVAL_MS ||
            !processingFrame.compareAndSet(false, true)
        ) {
            imageProxy.close()
            return
        }
        lastSubmittedElapsedMs = nowElapsed
        val frameId = ++frameCounter
        IndependentHeartbeatManager.recordFrameProduced()

        var bitmap: Bitmap? = null
        try {
            // Release CameraX ImageProxy immediately after YUV->Bitmap conversion so buffers never stall.
            bitmap = try {
                imageProxyToMirroredBitmap(imageProxy)
            } finally {
                runCatching { imageProxy.close() }
            }

            val frameOutcome = ResourceAwareTaskCoordinator.runWithCpuHeavyPermit(
                priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE,
                timeoutMs = 400L
            ) {
                val analysis = WakeUpEyeScanAnalyzer.analyze(bitmap, frameId, nowElapsed, baseline, smoother, poseConfig)

                // Mandatory single-person enforcement across ALL live phases: reject immediately if >1 face visible
                if (analysis.faceCount > 1) {
                    flowState.updateDetection(analysis, baseline)
                    return@runWithCpuHeavyPermit Triple(analysis, "ABORT_MULTI", "")
                }

                // Continuous registered-user face recognition (128-D template match; never treats detection alone as identity)
                if (analysis.faceVisible && (frameId == 1L || frameId % 2L == 0L || !liveIdentityTracker.observeResultReady())) {
                    val (idRes, nextGray) = FaceBiometricEngine.verifyLiveIdentityFrame(
                        context = this,
                        source = bitmap,
                        frameId = frameId,
                        timestampMs = System.currentTimeMillis(),
                        previousGrayPatch = liveIdentityGray
                    )
                    liveIdentityGray = nextGray
                    val upd = liveIdentityTracker.observe(idRes)
                    flowState.onIdentityUpdate(upd)
                    when (upd.action) {
                        LiveIdentitySequenceTracker.Action.REJECT_MULTIPLE_FACES ->
                            return@runWithCpuHeavyPermit Triple(analysis, "ABORT_MULTI", "")
                        LiveIdentitySequenceTracker.Action.REJECT_UNREGISTERED ->
                            return@runWithCpuHeavyPermit Triple(analysis, "ABORT_UNREG:${idRes.reasonCode}", upd.message)
                        LiveIdentitySequenceTracker.Action.REJECT_IDENTITY_MISMATCH ->
                            return@runWithCpuHeavyPermit Triple(analysis, "ABORT_MISMATCH", "")
                        else -> Unit
                    }
                }
                Triple(analysis, "OK", "")
            } ?: return

            val analysis = frameOutcome.first
            val outcomeCode = frameOutcome.second
            if (outcomeCode == "ABORT_MULTI") {
                abortAttemptForSecurity(
                    "Multiple faces detected. Only the registered user must be in view.",
                    "MULTIPLE_FACES"
                )
                return
            }
            if (outcomeCode.startsWith("ABORT_UNREG:")) {
                abortAttemptForSecurity(frameOutcome.third, outcomeCode.removePrefix("ABORT_UNREG:"))
                return
            }
            if (outcomeCode == "ABORT_MISMATCH") {
                abortAttemptForSecurity(
                    "Wrong face detected — only the registered user can pass wake-up verification.",
                    "FACE_MISMATCH"
                )
                return
            }

            when (flowState.phase) {
                WakeUpVerificationState.FlowPhase.FACE_SCAN -> handleStage1Frame(bitmap, analysis, nowElapsed)
                WakeUpVerificationState.FlowPhase.HEAD_CHALLENGES -> handleStage2Frame(bitmap, analysis, nowElapsed)
                else -> flowState.updateDetection(analysis, baseline)
            }
            uiHandler.post {
                if (isFinishing || isDestroyed) return@post
                val activeDir = if (flowState.phase == WakeUpVerificationState.FlowPhase.HEAD_CHALLENGES) {
                    flowState.challengeDirections[flowState.currentChallengeIndex]
                } else null
                overlayView.update(
                    analysis = analysis,
                    baseline = baseline,
                    activeDirection = activeDir,
                    holdingTarget = holdStartedElapsedMs > 0L
                )
                updateUiFromState()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Frame processing warning: ${t.message}")
        } finally {
            bitmap?.recycle()
            runCatching { imageProxy.close() }
            processingFrame.set(false)
        }
    }

    private fun LiveIdentitySequenceTracker.observeResultReady(): Boolean = consecutiveMatches > 0

    private fun handleStage1Frame(
        bitmap: Bitmap,
        analysis: WakeUpEyeScanAnalyzer.FrameAnalysis,
        nowElapsed: Long
    ) {
        val identityAligned = liveIdentityTracker.isIdentityConfirmed && liveIdentityTracker.consecutiveMismatches == 0
        if (analysis.isScanFrameValid && liveIdentityTracker.consecutiveMatches >= 1 && liveIdentityTracker.consecutiveMismatches == 0) {
            baseline.observeForCalibration(analysis)
            val shouldUpdateRef = bestRefFile == null || analysis.sharpnessScore > bestRefSharpness * 1.08
            if (shouldUpdateRef && refSaveInFlight.compareAndSet(false, true)) {
                if (bestRefEvidenceId.isBlank()) {
                    bestRefEvidenceId = WakeUpSubmissionCoordinator.generateEvidenceId(verificationDate)
                    bestRefSubmissionId = WakeUpSubmissionCoordinator.generateSubmissionId(verificationDate)
                }
                val refBitmapCopy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                val candSharpness = analysis.sharpnessScore
                val candFrameId = analysis.frameId
                val candScale = if (analysis.faceWidthRatio > 0f) analysis.faceWidthRatio else analysis.interEyeRatio
                val evId = bestRefEvidenceId
                val subId = bestRefSubmissionId
                val enqueued = ResourceAwareTaskCoordinator.enqueueUnique(
                    taskKey = "wakeup_ref_save_${sessionId}_${candFrameId}",
                    priority = ResourceAwareTaskCoordinator.TaskPriority.P0_CRITICAL,
                    isCpuHeavy = true
                ) {
                    try {
                        val refBytes = WakeUpSubmissionCoordinator.compressBitmapToJpegBytes(refBitmapCopy, quality = 88)
                        val durableRef = WakeUpSubmissionCoordinator.preserveCapturedPhoto(
                            filesDir = filesDir,
                            date = verificationDate,
                            accountId = currentAccountId(),
                            sessionId = sessionId,
                            direction = "REFERENCE",
                            imageBytes = refBytes,
                            isDemoMode = isDevMode,
                            evidenceIdOverride = evId,
                            submissionIdOverride = subId
                        )
                        val durableFile = File(durableRef.filePath)
                        if (durableFile.exists() && durableFile.length() > 0L && durableRef.sha256.isNotBlank()) {
                            bestRefSharpness = candSharpness
                            bestRefFrameId = candFrameId
                            bestRefFaceScaleRatio = candScale
                            bestRefFile = durableFile
                            bestRefChecksum = durableRef.sha256
                            bestRefDurableRecord = durableRef
                            flowState.onEvidenceSavedLocally(durableRef.evidenceId, durableRef.submissionId)
                            flowState.onReferenceCaptured()
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "Async reference save failed: ${t.message}")
                    } finally {
                        runCatching { if (!refBitmapCopy.isRecycled) refBitmapCopy.recycle() }
                        refSaveInFlight.set(false)
                    }
                }
                if (!enqueued) {
                    runCatching { if (!refBitmapCopy.isRecycled) refBitmapCopy.recycle() }
                    refSaveInFlight.set(false)
                }
            }
        }
        val gatedAnalysis = if (!identityAligned && analysis.isScanFrameValid) {
            analysis.copy(
                headPoseNeutral = false,
                guidance = if (liveIdentityTracker.consecutiveMismatches > 0) {
                    "IDENTITY_MISMATCH — show registered face only"
                } else {
                    "IDENTITY_MATCHING (${liveIdentityTracker.consecutiveMatches}/${liveIdentityTracker.minConsecutiveMatches}) — look directly ahead"
                }
            )
        } else {
            analysis
        }
        val completed = flowState.observeScanFrame(nowElapsed, gatedAnalysis, baseline)
        if (completed) {
            playDetectionBeep(doubleAck = true)
            challengeStartedElapsedMs = nowElapsed
            holdStartedElapsedMs = 0L
            holdFrameCount = 0
            Log.i(
                TAG,
                "Head calibration completed: samples=${baseline.sampleCount} baseYaw=${"%.1f".format(baseline.baseYawDeg)} basePitch=${"%.1f".format(baseline.basePitchDeg)} baseRoll=${"%.1f".format(baseline.baseRollDeg)}"
            )
            uiHandler.post {
                actionBtn.visibility = View.GONE
                updateUiFromState()
            }
        }
    }

    private fun handleStage2Frame(
        bitmap: Bitmap,
        analysis: WakeUpEyeScanAnalyzer.FrameAnalysis,
        nowElapsed: Long
    ) {
        flowState.updateDetection(analysis, baseline)
        val dir = flowState.challengeDirections[flowState.currentChallengeIndex]
        val elapsedInChallenge = nowElapsed - challengeStartedElapsedMs
        val detection = WakeUpEyeScanAnalyzer.evaluateDirection(
            direction = dir,
            analysis = analysis,
            baseline = baseline,
            config = poseConfig
        )

        if (detection.detected) {
            if (holdStartedElapsedMs == 0L) {
                holdStartedElapsedMs = nowElapsed
                holdFrameCount = 1
            } else {
                holdFrameCount++
            }
            val heldMs = nowElapsed - holdStartedElapsedMs
            flowState.updateChallengeHold(dir, true, heldMs, HOLD_STABLE_MS)

            uiHandler.post {
                val holdPct = ((heldMs * 100L) / HOLD_STABLE_MS).toInt().coerceIn(0, 100)
                timerSummaryText.text = String.format(Locale.US, "Hold %.1fs", (HOLD_STABLE_MS - heldMs).coerceAtLeast(0L) / 1000.0)
                guidanceBannerText.text = "Hold position... ($holdPct%)"
            }

            if (heldMs >= HOLD_STABLE_MS && holdFrameCount >= MIN_HOLD_FRAMES &&
                capturingChallengeInFlight.compareAndSet(false, true)
            ) {
                holdStartedElapsedMs = 0L
                holdFrameCount = 0
                val snapshotCopy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                val challengeIndexSnapshot = flowState.currentChallengeIndex
                val enqueued = ResourceAwareTaskCoordinator.enqueueUnique(
                    taskKey = "wakeup_capture_${sessionId}_${dir.name}_${analysis.frameId}",
                    priority = ResourceAwareTaskCoordinator.TaskPriority.P0_CRITICAL,
                    isCpuHeavy = false
                ) {
                    captureChallengeFrameAsync(snapshotCopy, analysis, dir, detection, challengeIndexSnapshot)
                }
                if (!enqueued) {
                    runCatching { if (!snapshotCopy.isRecycled) snapshotCopy.recycle() }
                    capturingChallengeInFlight.set(false)
                }
            }
            return
        } else {
            holdStartedElapsedMs = 0L
            holdFrameCount = 0
            flowState.updateChallengeHold(dir, false, 0L, HOLD_STABLE_MS)
            uiHandler.post {
                val remSec = ((CHALLENGE_TIMEOUT_MS - elapsedInChallenge).coerceAtLeast(0L)) / 1000.0
                timerSummaryText.text = String.format(Locale.US, "%s · %.1fs", dir.name, remSec)
                guidanceBannerText.text = if (nowElapsed < lastCapturedNoticeUntilMs && flowState.lastCaptureMessage.isNotBlank()) {
                    flowState.lastCaptureMessage
                } else {
                    detection.message
                }
            }
        }

        if (elapsedInChallenge >= CHALLENGE_TIMEOUT_MS) {
            flowState.onChallengeTimedOut(dir)
            uiHandler.post {
                actionBtn.visibility = View.VISIBLE
                actionBtn.text = "Retry ${dir.name.lowercase().replaceFirstChar(Char::titlecase)}"
                actionBtn.setOnClickListener {
                    flowState.onChallengeRetried(dir)
                    challengeStartedElapsedMs = SystemClock.elapsedRealtime()
                    holdStartedElapsedMs = 0L
                    holdFrameCount = 0
                    smoother.reset()
                    actionBtn.visibility = View.GONE
                    updateUiFromState()
                }
                updateUiFromState()
            }
        }
    }

    private fun captureChallengeFrameAsync(
        snapshotBitmap: Bitmap,
        analysis: WakeUpEyeScanAnalyzer.FrameAnalysis,
        dir: WakeUpEyeScanAnalyzer.Direction,
        detection: WakeUpEyeScanAnalyzer.DirectionDetection,
        challengeIndexSnapshot: Int
    ) {
        var keepCaptureLockedForFinal = false
        try {
            if (attemptRejectedFlag || isFinishing || isDestroyed) return

            // Serialize biometric identity verification + JPEG encoding via cpuHeavyGate
            val verifyAndEncode = ResourceAwareTaskCoordinator.runWithCpuHeavyPermit(
                priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE,
                timeoutMs = 15_000L
            ) {
                val (snapIdRes, _) = FaceBiometricEngine.verifyLiveIdentityFrame(
                    context = this,
                    source = snapshotBitmap,
                    frameId = analysis.frameId,
                    timestampMs = System.currentTimeMillis()
                )
                val bytes = if (snapIdRes.status == FaceBiometricEngine.LiveIdentityStatus.MATCHED_REGISTERED_USER) {
                    WakeUpSubmissionCoordinator.compressBitmapToJpegBytes(snapshotBitmap, quality = 88)
                } else {
                    null
                }
                snapIdRes to bytes
            }

            if (verifyAndEncode == null) {
                flowState.onChallengeTimedOut(dir)
                uiHandler.post {
                    guidanceBannerText.text = "Biometric processor busy — tap Retry ${dir.name}"
                    actionBtn.visibility = View.VISIBLE
                    actionBtn.text = "Retry ${dir.name}"
                    actionBtn.setOnClickListener {
                        flowState.onChallengeRetried(dir)
                        challengeStartedElapsedMs = SystemClock.elapsedRealtime()
                        holdStartedElapsedMs = 0L
                        holdFrameCount = 0
                        smoother.reset()
                        actionBtn.visibility = View.GONE
                        updateUiFromState()
                    }
                    updateUiFromState()
                }
                return
            }

            val snapIdRes = verifyAndEncode.first
            if (snapIdRes.status == FaceBiometricEngine.LiveIdentityStatus.MULTIPLE_FACES || snapIdRes.faceCount > 1) {
                abortAttemptForSecurity("Multiple faces detected. Only the registered user must be in view.", "MULTIPLE_FACES")
                return
            }
            if (snapIdRes.status == FaceBiometricEngine.LiveIdentityStatus.NO_FACE ||
                snapIdRes.status == FaceBiometricEngine.LiveIdentityStatus.OBSCURED_OR_MISSING_LANDMARKS
            ) {
                flowState.onChallengeTimedOut(dir)
                uiHandler.post {
                    guidanceBannerText.text = "${snapIdRes.reasonCode}: ${snapIdRes.retryInstruction.ifBlank { snapIdRes.userMessage }}"
                    actionBtn.visibility = View.VISIBLE
                    actionBtn.text = "Retry ${dir.name}"
                    actionBtn.setOnClickListener {
                        flowState.onChallengeRetried(dir)
                        challengeStartedElapsedMs = SystemClock.elapsedRealtime()
                        holdStartedElapsedMs = 0L
                        holdFrameCount = 0
                        smoother.reset()
                        actionBtn.visibility = View.GONE
                        updateUiFromState()
                    }
                    updateUiFromState()
                }
                return
            }
            if (snapIdRes.status == FaceBiometricEngine.LiveIdentityStatus.MISMATCH_OTHER_PERSON ||
                snapIdRes.status == FaceBiometricEngine.LiveIdentityStatus.NOT_ENROLLED ||
                snapIdRes.status == FaceBiometricEngine.LiveIdentityStatus.USER_MISMATCH
            ) {
                abortAttemptForSecurity(
                    "Registered face mismatch during ${dir.name} challenge — only the enrolled user can pass verification.",
                    snapIdRes.reasonCode
                )
                return
            }

            val capturedBytes = verifyAndEncode.second
            if (capturedBytes == null || capturedBytes.isEmpty()) {
                flowState.onChallengeTimedOut(dir)
                uiHandler.post {
                    actionBtn.visibility = View.VISIBLE
                    actionBtn.text = "Retry ${dir.name}"
                    updateUiFromState()
                }
                return
            }

            val candidateChecksum = WakeUpSubmissionCoordinator.computeSha256Hex(capturedBytes)
            val duplicate = candidateChecksum == bestRefChecksum ||
                analysis.frameId == bestRefFrameId ||
                capturedBundles.any { it.record.checksumSha256 == candidateChecksum || it.record.frameId == analysis.frameId }
            if (duplicate) {
                flowState.onChallengeTimedOut(dir)
                uiHandler.post {
                    guidanceBannerText.text = "Unchanged frame rejected — ${WakeUpEyeScanAnalyzer.instructionFor(dir)}"
                    actionBtn.visibility = View.VISIBLE
                    actionBtn.text = "Retry ${dir.name}"
                    actionBtn.setOnClickListener {
                        flowState.onChallengeRetried(dir)
                        challengeStartedElapsedMs = SystemClock.elapsedRealtime()
                        holdStartedElapsedMs = 0L
                        holdFrameCount = 0
                        smoother.reset()
                        actionBtn.visibility = View.GONE
                        updateUiFromState()
                    }
                    updateUiFromState()
                }
                return
            }

            val letter = ('A' + challengeIndexSnapshot)
            val challengeId = "ch_${letter}_${dir.name.lowercase()}"
            val durableChallenge = WakeUpSubmissionCoordinator.preserveCapturedPhoto(
                filesDir = filesDir,
                date = verificationDate,
                accountId = currentAccountId(),
                sessionId = sessionId,
                direction = dir.name,
                imageBytes = capturedBytes,
                isDemoMode = isDevMode
            )
            val durableFile = File(durableChallenge.filePath)
            val checksum = durableChallenge.sha256
            check(durableFile.exists() && durableFile.length() > 0L && checksum.isNotBlank()) {
                "Durable challenge file missing after write"
            }

            val capturedAtMs = System.currentTimeMillis()
            val record = WakeUpIdentityLivenessVerifier.CapturedChallengeRecord(
                verificationSessionId = sessionId,
                challengeId = challengeId,
                direction = dir,
                frameId = analysis.frameId,
                capturedAtMs = capturedAtMs,
                checksumSha256 = checksum,
                yawDeg = detection.measuredYawDeg,
                pitchDeg = detection.measuredPitchDeg,
                rollDeg = detection.measuredRollDeg,
                baseYawDeg = baseline.baseYawDeg,
                basePitchDeg = baseline.basePitchDeg,
                relativeYawDeg = detection.relativeYawDeg,
                relativePitchDeg = detection.relativePitchDeg,
                faceWidthRatio = analysis.faceWidthRatio,
                interEyeRatio = analysis.interEyeRatio,
                sharpnessScore = analysis.sharpnessScore
            )
            val poseTelemetryJson = JSONObject()
                .put("verification_session_id", sessionId)
                .put("challenge_id", challengeId)
                .put("direction", dir.name)
                .put("tracking_model", WakeUpEyeScanAnalyzer.TRACKER_IMPLEMENTATION)
                .put("iris_landmarks_available", WakeUpEyeScanAnalyzer.IRIS_LANDMARKS_AVAILABLE)
                .put("both_eyes_detected", analysis.bothEyesDetected)
                .put("blinking_or_closed", analysis.blinkingOrClosed)
                .put("gaze_x", analysis.smoothedGazeX)
                .put("gaze_y", analysis.smoothedGazeY)
                .put("base_gaze_x", baseline.baseGazeX)
                .put("base_gaze_y", baseline.baseGazeY)
                .put("relative_gaze_x", detection.relativeGazeX)
                .put("relative_gaze_y", detection.relativeGazeY)
                .put("yaw_deg", detection.measuredYawDeg)
                .put("pitch_deg", detection.measuredPitchDeg)
                .put("roll_deg", detection.measuredRollDeg)
                .put("base_yaw_deg", baseline.baseYawDeg)
                .put("base_pitch_deg", baseline.basePitchDeg)
                .put("base_roll_deg", baseline.baseRollDeg)
                .put("relative_yaw_deg", detection.relativeYawDeg)
                .put("relative_pitch_deg", detection.relativePitchDeg)
                .put("confidence", detection.confidence)
                .put("sharpness", analysis.sharpnessScore)

            capturedBundles.add(
                ChallengeCaptureBundle(
                    record = record,
                    file = durableFile,
                    telemetryJson = poseTelemetryJson,
                    captureTimestampIso = db.nowIso(),
                    durableRecord = durableChallenge
                )
            )
            if (!isDevMode) {
                runCatching {
                    PersistentUploadQueueManager.enqueueSubmission(
                        context = applicationContext,
                        db = db,
                        submissionId = durableChallenge.submissionId,
                        activityId = "act_wakeup_$verificationDate",
                        taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
                        date = verificationDate,
                        category = "WAKE_UP",
                        description = "Wake-Up Head-Pose Challenge ${dir.name}",
                        fileBytes = ByteArray(0),
                        fileName = durableFile.name,
                        existingFilePath = durableFile.absolutePath,
                        batchId = sessionId,
                        evidenceId = durableChallenge.evidenceId,
                        direction = dir.name,
                        allowDerivativePreview = true,
                        scheduleNow = false
                    )
                }
            }
            flowState.onEvidenceSavedLocally(durableChallenge.evidenceId, durableChallenge.submissionId)
            lastCapturedNoticeUntilMs = SystemClock.elapsedRealtime() + 1_300L
            Log.i(
                TAG,
                "Captured head-pose dir=${dir.name} yaw=${"%.1f".format(detection.measuredYawDeg)} (rel ${"%.1f".format(detection.relativeYawDeg)}) pitch=${"%.1f".format(detection.measuredPitchDeg)} (rel ${"%.1f".format(detection.relativePitchDeg)})"
            )
            flowState.onChallengeCaptured(dir)
            val allDirectionsDone = flowState.phase == WakeUpVerificationState.FlowPhase.FINALIZING
            playDetectionBeep(doubleAck = allDirectionsDone)

            if (allDirectionsDone) {
                keepCaptureLockedForFinal = true
                runFinalStageVerification()
            } else {
                challengeStartedElapsedMs = SystemClock.elapsedRealtime()
                holdStartedElapsedMs = 0L
                holdFrameCount = 0
                uiHandler.post {
                    actionBtn.visibility = View.GONE
                    updateUiFromState()
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Challenge capture error: ${t.message}", t)
            flowState.onChallengeTimedOut(dir)
            uiHandler.post {
                actionBtn.visibility = View.VISIBLE
                actionBtn.text = "Retry ${dir.name}"
                updateUiFromState()
            }
        } finally {
            runCatching { if (!snapshotBitmap.isRecycled) snapshotBitmap.recycle() }
            if (!keepCaptureLockedForFinal) {
                capturingChallengeInFlight.set(false)
            }
        }
    }

    private fun runFinalStageVerification() {
        if (!finalVerificationInFlight.compareAndSet(false, true)) return
        releaseCameraResources()
        uiHandler.post {
            actionBtn.visibility = View.GONE
            updateUiFromState()
        }

        val reqCount = flowState.totalChallengeCount
        val refFile = bestRefFile
        if (refFile == null || !refFile.exists() || capturedBundles.size != reqCount) {
            finalVerificationInFlight.set(false)
            capturingChallengeInFlight.set(false)
            val err = "Missing reference or directional frames"
            flowState.markFailed(err)
            persistProofVerdict(false, err)
            uiHandler.post {
                actionBtn.visibility = View.VISIBLE
                actionBtn.text = "Retry Wake-Up Verification"
                actionBtn.setOnClickListener { recreate() }
                updateUiFromState()
            }
            return
        }

        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            taskKey = "wakeup_final_verify_$sessionId",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            try {
                // Stage 3A: Deterministic Multi-Frame Consistency & Registered-User Identity Authentication FIRST
                // (Gemma/Gemini is supplementary only and can NEVER approve or override face identity).
                flowState.onConsistencyStarted()
                uiHandler.post { updateUiFromState() }
                val consistencyResult = WakeUpIdentityLivenessVerifier.verifySession(
                    context = this,
                    isDevMode = isDevMode,
                    scanValidMs = flowState.scanValidMs,
                    scanRequiredMs = SCAN_DURATION_MS,
                    referenceFrameId = bestRefFrameId,
                    referenceChecksum = bestRefChecksum,
                    referenceFaceScaleRatio = bestRefFaceScaleRatio,
                    challenges = capturedBundles.map { it.record }
                )

                var bioOk = true
                var bioFailureMsg = ""
                var bioReasonCode = "FACE_IDENTITY_MATCHED"
                var bioRetryHint = ""
                val bioRes = ResourceAwareTaskCoordinator.runWithCpuHeavyPermit(
                    priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE,
                    timeoutMs = 20_000L
                ) {
                    val probeBitmaps = mutableListOf<Bitmap>()
                    val probeHashes = mutableListOf<String>()
                    try {
                        ImageDecodeOptimizer.decodeSampledForInferenceBlocking(refFile, maxDim = 640)?.let {
                            probeBitmaps.add(it)
                            probeHashes.add(bestRefChecksum)
                        }
                        capturedBundles.forEach { b ->
                            ImageDecodeOptimizer.decodeSampledForInferenceBlocking(b.file, maxDim = 640)?.let {
                                probeBitmaps.add(it)
                                probeHashes.add(b.record.checksumSha256)
                            }
                        }
                        FaceBiometricEngine.verifyWakeUpSession(
                            context = this,
                            frameBitmaps = probeBitmaps,
                            previousSha256s = probeHashes,
                            requireMotionVariation = true
                        )
                    } finally {
                        probeBitmaps.forEach { runCatching { if (!it.isRecycled) it.recycle() } }
                    }
                } ?: FaceBiometricEngine.VerificationResult(
                    verdict = PresentationAttackRules.SpoofVerdict.NEEDS_RETRY,
                    matched = false,
                    reasonCode = "BIOMETRIC_BUSY",
                    userMessage = "Biometric verifier busy. Please retry.",
                    flags = listOf("BUSY")
                )

                if (!bioRes.matched || bioRes.verdict != PresentationAttackRules.SpoofVerdict.APPROVED) {
                    bioOk = false
                    bioFailureMsg = bioRes.userMessage
                    bioReasonCode = bioRes.reasonCode
                    bioRetryHint = bioRes.retryInstruction
                }

                flowState.onConsistencyEvaluated(
                    consistencyResult.passed && bioOk,
                    if (!bioOk) "$bioReasonCode: $bioFailureMsg ${if (bioRetryHint.isNotBlank()) "($bioRetryHint)" else ""}".trim()
                    else consistencyResult.reasons.joinToString("; ")
                )

                if (!consistencyResult.passed || !bioOk) {
                    val failureMsg = if (!bioOk) {
                        val cooldownMs = WakeUpSecurityPolicy.recordFailure(this, bioReasonCode)
                        val base = "$bioReasonCode: $bioFailureMsg"
                        val withHint = if (bioRetryHint.isNotBlank()) "$base $bioRetryHint" else base
                        if (cooldownMs > 0L) "$withHint Security cooldown (${((cooldownMs + 999L) / 1000L).toInt()}s)." else withHint
                    } else {
                        FaceTemplateStore.recordVerificationAudit(this, passed = false, reasonCode = "MULTI_FRAME_CONSISTENCY_FAILED")
                        "Multi-frame consistency failed: ${consistencyResult.reasons.joinToString("; ")}"
                    }
                    flowState.markFailed(failureMsg)
                    persistProofVerdict(false, failureMsg)
                    uiHandler.post {
                        actionBtn.visibility = View.VISIBLE
                        actionBtn.text = "Retry Wake-Up Verification"
                        actionBtn.setOnClickListener { recreate() }
                        updateUiFromState()
                    }
                    return@executeNetworkOrUpload
                }

                // Stage 3B: Durable Evidence Preservation, Upload Acknowledgement & Supplementary Gemma/Vision Quality Analysis
                flowState.onUploadStarted()
                uiHandler.post { updateUiFromState() }
                val hasNetwork = HardwareDeviceVerifier.isNetworkOrWifiAvailable(this)
                val uploadedPairs = mutableListOf<Pair<WakeUpGeminiVisionClient.ChallengeAnalysisRequest, WakeUpGeminiVisionClient.EvidenceUploadResult>>()
                for (bundle in capturedBundles) {
                    val dur = bundle.durableRecord ?: WakeUpSubmissionCoordinator.preserveCapturedPhoto(
                        filesDir = filesDir,
                        date = verificationDate,
                        accountId = currentAccountId(),
                        sessionId = sessionId,
                        direction = bundle.record.direction.name,
                        imageBytes = bundle.file.readBytes(),
                        isDemoMode = isDevMode
                    )
                    if (!isDevMode) {
                        runCatching {
                            PersistentUploadQueueManager.enqueueSubmission(
                                context = applicationContext,
                                db = db,
                                submissionId = dur.submissionId,
                                activityId = "act_wakeup_$verificationDate",
                                taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
                                date = verificationDate,
                                category = "WAKE_UP",
                                description = "Wake-Up Head-Pose Challenge ${bundle.record.direction.name}",
                                fileBytes = ByteArray(0),
                                fileName = bundle.file.name,
                                existingFilePath = bundle.file.absolutePath,
                                batchId = sessionId,
                                evidenceId = dur.evidenceId,
                                direction = bundle.record.direction.name,
                                allowDerivativePreview = true,
                                scheduleNow = false
                            )
                        }
                    }
                    val req = WakeUpGeminiVisionClient.ChallengeAnalysisRequest(
                        verificationSessionId = sessionId,
                        challengeId = bundle.record.challengeId,
                        requestedDirection = bundle.record.direction,
                        captureTimestampIso = bundle.captureTimestampIso,
                        frameId = bundle.record.frameId,
                        imageChecksum = bundle.record.checksumSha256,
                        localHeadPoseResult = bundle.telemetryJson,
                        challengeFile = bundle.file,
                        referenceFile = refFile,
                        referenceChecksum = bestRefChecksum,
                        date = verificationDate,
                        evidenceId = dur.evidenceId,
                        submissionId = dur.submissionId
                    )

                    val existingPipe = if (!isDevMode) {
                        EvidencePipelineRepository.withSubmissionLockBlocking(dur.submissionId) {
                            val rec = EvidencePipelineRepository.getRecord(this, dur.submissionId)
                            if (rec != null && rec.isReceiptConfirmed) {
                                WakeUpSubmissionCoordinator.saveRecord(
                                    filesDir,
                                    dur.copy(
                                        state = WakeUpVerificationState.SubmissionPipelineState.ANALYZING_AI,
                                        acknowledged = true,
                                        lastError = "",
                                        updatedAtMs = System.currentTimeMillis()
                                    )
                                )
                            }
                            rec
                        }
                    } else null
                    if (existingPipe != null && existingPipe.isReceiptConfirmed) {
                        val ackRes = WakeUpGeminiVisionClient.EvidenceUploadResult(
                            uploaded = true,
                            acknowledged = true,
                            evidenceId = dur.evidenceId,
                            submissionId = dur.submissionId,
                            sha256 = bundle.record.checksumSha256,
                            storagePath = existingPipe.firestoreDocRef.ifBlank { "firestore_inline/$verificationDate/${dur.evidenceId}" },
                            targetChannel = when (existingPipe.transport.provider) {
                                UploadProvider.FIRESTORE_INLINE -> "FIRESTORE_INLINE"
                                UploadProvider.LOCAL_PROXY -> "LOCAL_PROXY"
                                else -> "FIREBASE_STORAGE"
                            }
                        )
                        flowState.onEvidenceUploadResult(true)
                        flowState.onServerAcknowledged(dur.evidenceId, dur.submissionId)
                        uploadedPairs.add(req to ackRes)
                    } else if (hasNetwork) {
                        flowState.onAwaitingServerAck()
                        uiHandler.post { updateUiFromState() }
                        var capturedAckResult = WakeUpGeminiVisionClient.EvidenceUploadResult(uploaded = false, acknowledged = false)
                        val updatedDur = WakeUpSubmissionCoordinator.uploadWithAcknowledgement(filesDir, dur) {
                            capturedAckResult = WakeUpGeminiVisionClient.uploadChallengeEvidence(this, req)
                            capturedAckResult
                        }
                        val isAcked = updatedDur.acknowledged && capturedAckResult.uploaded && capturedAckResult.acknowledged
                        flowState.onEvidenceUploadResult(isAcked)
                        if (isAcked) {
                            flowState.onServerAcknowledged(updatedDur.evidenceId, updatedDur.submissionId)
                        } else {
                            flowState.onUploadRetryPending(updatedDur.lastError)
                            if (!isDevMode) {
                                EvidenceProcessingManager.enqueueWorkManagerJob(applicationContext, dur.submissionId, replaceExisting = false)
                            }
                        }
                        uploadedPairs.add(req to capturedAckResult)
                    } else {
                        if (!isDevMode) {
                            EvidenceProcessingManager.enqueueWorkManagerJob(applicationContext, dur.submissionId, replaceExisting = false)
                        }
                        flowState.onEvidenceUploadResult(false)
                        flowState.onUploadRetryPending("Offline — queued for background upload")
                        uploadedPairs.add(
                            req to WakeUpGeminiVisionClient.EvidenceUploadResult(
                                uploaded = false,
                                acknowledged = false,
                                evidenceId = dur.evidenceId,
                                submissionId = dur.submissionId,
                                retryPending = true,
                                error = "Offline — queued for background upload"
                            )
                        )
                    }
                    uiHandler.post { updateUiFromState() }
                }

                if (flowState.canStartGeminiAnalysis()) {
                    flowState.onAnalyzingAiStarted()
                    flowState.onGeminiBatchStarted()
                    uiHandler.post { updateUiFromState() }
                    for ((req, upRes) in uploadedPairs) {
                        val lockSubId = upRes.submissionId.ifBlank {
                            req.submissionId.ifBlank { "${req.verificationSessionId}_${req.challengeId}" }
                        }
                        val res = EvidencePipelineRepository.withSubmissionLockBlocking(lockSubId) {
                            val existingRec = EvidencePipelineRepository.getRecord(this, lockSubId)
                            val alreadyAnalyzed = existingRec?.aiJob?.processingState == AiAnalysisJobRecord.STATE_COMPLETED &&
                                existingRec.queueState in setOf(
                                    PersistentUploadQueueManager.States.APPROVED,
                                    PersistentUploadQueueManager.States.REJECTED,
                                    PersistentUploadQueueManager.States.MANUAL_REVIEW,
                                    PersistentUploadQueueManager.States.COMPLETED
                                )
                            if (alreadyAnalyzed && existingRec != null) {
                                val verdict = when (existingRec.queueState) {
                                    PersistentUploadQueueManager.States.APPROVED,
                                    PersistentUploadQueueManager.States.COMPLETED -> WakeUpGeminiVisionClient.Verdict.APPROVED
                                    PersistentUploadQueueManager.States.REJECTED -> WakeUpGeminiVisionClient.Verdict.REJECTED
                                    else -> WakeUpGeminiVisionClient.Verdict.NEEDS_REVIEW
                                }
                                WakeUpGeminiVisionClient.ChallengeAnalysisResult(
                                    verdict = verdict,
                                    confidence = 1.0,
                                    explanation = existingRec.aiJob?.errorMessage?.ifBlank { "Analyzed by background pipeline" }
                                        ?: "Analyzed by background pipeline",
                                    storagePath = upRes.storagePath,
                                    uploaded = true,
                                    challengeDirection = req.requestedDirection.name
                                )
                            } else {
                                ResourceAwareTaskCoordinator.runWithCpuHeavyPermit(
                                    priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE,
                                    timeoutMs = 25_000L
                                ) {
                                    WakeUpGeminiVisionClient.analyzeUploadedChallenge(this, req, upRes)
                                } ?: WakeUpGeminiVisionClient.ChallengeAnalysisResult(
                                    verdict = WakeUpGeminiVisionClient.Verdict.PENDING_OFFLINE,
                                    confidence = 0.0,
                                    explanation = "Vision processor busy; queued for background analysis",
                                    storagePath = upRes.storagePath,
                                    uploaded = true
                                )
                            }
                        }
                        geminiResults[req.challengeId] = res
                        flowState.onGeminiChallengeResult(res)
                        uiHandler.post { updateUiFromState() }
                    }
                } else {
                    flowState.onGemmaAnalysisPending()
                    uiHandler.post { updateUiFromState() }
                }

                val anyOfflineOrPending = !flowState.canStartGeminiAnalysis() ||
                    geminiResults.values.any { it.verdict == WakeUpGeminiVisionClient.Verdict.PENDING_OFFLINE }
                val failedChallenges = geminiResults.entries.filter {
                    it.value.verdict == WakeUpGeminiVisionClient.Verdict.REJECTED ||
                        it.value.verdict == WakeUpGeminiVisionClient.Verdict.NEEDS_RETRY
                }

                // Explicit visual quality/anti-spoof rejection from Gemma still rejects cleanly
                if (failedChallenges.isNotEmpty()) {
                    val fc = failedChallenges.first()
                    FaceTemplateStore.recordVerificationAudit(this, passed = false, reasonCode = "GEMMA_QUALITY_RETRY")
                    val err = "Supplementary Gemma quality check (${fc.key}): ${fc.value.explanation}"
                    capturedBundles.forEach { b ->
                        b.durableRecord?.let { dur ->
                            WakeUpSubmissionCoordinator.applyValidationAndReconcilePoints(
                                filesDir = filesDir,
                                record = dur,
                                validationStatus = "REJECTED",
                                rejectionReason = err
                            ) { ProofAwardLedger.WakeUpCreditReconciliationResult(success = false, status = "REJECTED", transactionVerified = false) }
                        }
                    }
                    flowState.onSubmissionRejected(err)
                    persistProofVerdict(false, err)
                    uiHandler.post {
                        actionBtn.visibility = View.VISIBLE
                        actionBtn.text = "Retry Wake-Up Verification"
                        actionBtn.setOnClickListener { recreate() }
                        updateUiFromState()
                    }
                    return@executeNetworkOrUpload
                }

                val approvedCount = geminiResults.values.count { it.verdict == WakeUpGeminiVisionClient.Verdict.APPROVED }
                val gemmaAnalysisState = when {
                    !flowState.canStartGeminiAnalysis() -> "PENDING_MODEL"
                    approvedCount >= reqCount -> "COMPLETED"
                    anyOfflineOrPending -> "PENDING_MODEL"
                    else -> "PENDING_MODEL"
                }
                val syncStatus = if (flowState.canStartGeminiAnalysis()) "SYNCED" else "QUEUED_UPLOAD"

                val refBytes = refFile.readBytes()
                val challengeJsonArr = JSONArray()
                capturedBundles.forEach { b ->
                    val c = b.record
                    val g = geminiResults[c.challengeId]
                    challengeJsonArr.put(JSONObject().apply {
                        put("challenge_id", c.challengeId)
                        put("verification_session_id", sessionId)
                        put("direction", c.direction.name)
                        put("frame_id", c.frameId)
                        put("captured_at_ms", c.capturedAtMs)
                        put("checksum_sha256", c.checksumSha256)
                        put("yaw_deg", c.yawDeg)
                        put("pitch_deg", c.pitchDeg)
                        put("roll_deg", c.rollDeg)
                        put("base_yaw_deg", c.baseYawDeg)
                        put("base_pitch_deg", c.basePitchDeg)
                        put("relative_yaw_deg", c.relativeYawDeg)
                        put("relative_pitch_deg", c.relativePitchDeg)
                        put("gemini_verdict", g?.verdict?.name ?: "PENDING_UPLOAD")
                        put("gemini_confidence", g?.confidence ?: 0.0)
                        put("storage_path", g?.storagePath ?: "")
                    })
                }

                val ratio = if (flowState.totalSamples > 0) flowState.validSamples.toDouble() / flowState.totalSamples else 1.0
                val metadata = JSONObject().apply {
                    put("policy_version", WakeUpCameraPolicy.VERSION)
                    put("scan_mode", "HEAD_POSE_10S_4DIR")
                    put("verification_session_id", sessionId)
                    put("is_demo_mode", isDevMode)
                    put("session_state", "PASSED")
                    put("duration_ms", flowState.scanValidMs)
                    put("valid_duration_ms", flowState.scanValidMs)
                    put("total_samples", flowState.totalSamples)
                    put("valid_samples", flowState.validSamples)
                    put("unique_frames", flowState.totalSamples)
                    put("valid_sample_ratio", ratio)
                    put("first_frame_elapsed_ms", flowState.firstFrameElapsedMs)
                    put("last_frame_elapsed_ms", flowState.lastFrameElapsedMs)
                    put("accepted_elapsed_ms", flowState.lastFrameElapsedMs)
                    put("final_frame_valid", true)
                    put("stable_face", true)
                    put("face_detected", true)
                    put("eyes_detected", true)
                    put("lighting_ok", true)
                    put("head_pose_ok", true)
                    put("calibration_baseline", JSONObject().apply {
                        put("yaw_deg", baseline.baseYawDeg)
                        put("pitch_deg", baseline.basePitchDeg)
                        put("roll_deg", baseline.baseRollDeg)
                        put("samples", baseline.sampleCount)
                    })
                    put("reference_checksum", bestRefChecksum)
                    put("challenges", challengeJsonArr)
                    put("consistency_status", consistencyResult.status)
                    put("unique_challenge_frames", consistencyResult.uniqueFrameCount)
                    put("identity_verified", bioOk)
                    put("identity_model", FaceDescriptorRules.MODEL_NAME)
                    put("identity_user_id", FaceTemplateStore.currentUserId(this@WakeUpVerificationActivity))
                    put("registered_template_id", FaceTemplateStore.getPublicStatus(this@WakeUpVerificationActivity).templateId)
                    put("diagnostic_stage", if (gemmaAnalysisState == "COMPLETED") "VERIFICATION_COMPLETE" else "GEMMA_ANALYSIS_PENDING")
                    put("gemma_analysis_status", gemmaAnalysisState)
                    put("sync_status", syncStatus)
                    put("detection_mode", "CAMERAX_MLKIT_HEAD_POSE_10S_4DIR_V3")
                    put("verified_at_ms", System.currentTimeMillis())
                }

                val savedFile = db.completeCameraStep(verificationDate, isDevMode, refBytes, metadata)
                val flow = db.getWakeUpFlowStatus(verificationDate, isDevMode)
                val committed = savedFile.isFile && flow.optBoolean("step1_camera", false)
                val errMsg = db.getWakeConfig("camera_save_error", verificationDate, isDevMode, "Validation failed")
                val primaryDurable = bestRefDurableRecord ?: capturedBundles.firstOrNull()?.durableRecord
                if (!committed) {
                    persistProofVerdict(false, errMsg)
                    flowState.onVerificationCommitted(false, errMsg)
                    uiHandler.post {
                        actionBtn.visibility = View.VISIBLE
                        actionBtn.text = "✗ Proof Not Validated · Retry"
                        actionBtn.setOnClickListener { recreate() }
                        updateUiFromState()
                    }
                    return@executeNetworkOrUpload
                }

                if (isDevMode) {
                    WakeUpSecurityPolicy.recordSuccess(this, "WAKEUP_REGISTERED_USER_VERIFIED")
                    persistProofVerdict(true, "Demo wake-up verification validated (0 points)")
                    flowState.onVerificationCommitted(true, "")
                    uiHandler.post {
                        actionBtn.visibility = View.VISIBLE
                        actionBtn.text = "✓ Demo Proof Validated · Continue"
                        actionBtn.setOnClickListener {
                            setResult(RESULT_OK, Intent().putExtra(EXTRA_VERIFIED, true))
                            finish()
                        }
                        updateUiFromState()
                    }
                    return@executeNetworkOrUpload
                }

                // Offline / awaiting backend acknowledgement:
                // Record local capture completion WITHOUT awarding unverified points prematurely,
                // keep original files until BACKEND_ACKNOWLEDGED, and let EvidenceUploadWorker +
                // post-ack reconciliation run Gemini/Gemma & points credit once acked.
                if (!flowState.canStartGeminiAnalysis()) {
                    capturedBundles.forEach { b ->
                        b.durableRecord?.let { dur ->
                            EvidenceProcessingManager.enqueueWorkManagerJob(applicationContext, dur.submissionId, replaceExisting = false)
                        }
                    }
                    WakeUpSecurityPolicy.recordSuccess(this, "WAKEUP_LOCAL_BIOMETRIC_VERIFIED_QUEUED_UPLOAD")
                    flowState.onLocalCaptureCompletedQueuedForUpload("Queued for background upload")
                    val queuedSummary = "${flowState.capturedCount}/$reqCount captured · ${flowState.uploadedCount}/$reqCount uploaded (Queued for background upload)"
                    db.setWakeConfig("camera_proof_verdict", verificationDate, false, "QUEUED_UPLOAD")
                    db.setWakeConfig("camera_proof_reason", verificationDate, false, queuedSummary)
                    uiHandler.post {
                        releaseCameraResources()
                        actionBtn.visibility = View.VISIBLE
                        actionBtn.text = "✓ Done · Uploading in Background"
                        actionBtn.setOnClickListener {
                            setResult(RESULT_OK, Intent().putExtra(EXTRA_VERIFIED, true))
                            finish()
                        }
                        updateUiFromState()
                    }
                    return@executeNetworkOrUpload
                }

                // Auto-submit complete wake-up verification cleanly (earbuds/song optional)
                runCatching { db.finalizeWakeUpVerification(verificationDate, false) }
                val fallbackDurable = primaryDurable ?: WakeUpSubmissionCoordinator.preserveCapturedPhoto(
                    filesDir = filesDir,
                    date = verificationDate,
                    accountId = currentAccountId(),
                    sessionId = sessionId,
                    direction = "REFERENCE",
                    imageBytes = refBytes,
                    isDemoMode = false
                )
                val wakeRewardPts = WakeUpRewardPolicy.evaluateForVerifiedTimestamp(
                    verifiedCompletionEpochMs = db.authoritativeNowMs(),
                    accountId = fallbackDurable.accountId,
                    timeZone = java.util.TimeZone.getTimeZone(db.scheduleTimezone(verificationDate))
                ).pointsAwarded
                val reconciled = WakeUpSubmissionCoordinator.reconcileApprovedWakeUpWithContext(
                    context = this,
                    record = fallbackDurable,
                    points = wakeRewardPts,
                    completedAtIso = db.nowIso()
                )
                val ledgerVerified = reconciled != null &&
                    reconciled.state == WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED &&
                    reconciled.transactionId.isNotBlank()

                if (ledgerVerified && reconciled != null) {
                    WakeUpSecurityPolicy.recordSuccess(this, "WAKEUP_REGISTERED_USER_VERIFIED")
                    val gemmaNote = if (gemmaAnalysisState == "COMPLETED") "Gemma Vision approved" else "Biometric + 10s scan passed (Gemma: $gemmaAnalysisState)"
                    persistProofVerdict(
                        true,
                        "Registered face identity (${FaceTemplateStore.currentUserId(this)}) & eye scan passed · $gemmaNote · +${reconciled.pointsAwarded} pts (tx=${reconciled.transactionId})"
                    )
                    flowState.onPointsCreditedAndVerified(reconciled.transactionId, reconciled.pointsAwarded)
                    uiHandler.post {
                        actionBtn.visibility = View.VISIBLE
                        actionBtn.text = "✓ Approved & +${reconciled.pointsAwarded} pts Credited · Continue"
                        actionBtn.setOnClickListener {
                            setResult(RESULT_OK, Intent().putExtra(EXTRA_VERIFIED, true))
                            finish()
                        }
                        updateUiFromState()
                    }
                } else {
                    val recErr = reconciled?.lastError?.ifBlank { "Points ledger transaction could not be verified" }
                        ?: "Points ledger reconciliation unavailable"
                    persistProofVerdict(false, "POINTS_CREDIT_RECONCILIATION_ERROR: $recErr")
                    flowState.onPointsCreditReconciliationError(recErr)
                    uiHandler.post {
                        actionBtn.visibility = View.VISIBLE
                        actionBtn.text = WakeUpSubmissionCoordinator.RECOVERY_ACTION_RETRY_POINTS
                        actionBtn.setOnClickListener {
                            if (reconciled != null) {
                                retryPersistedPointsCredit(reconciled)
                            } else {
                                runFinalStageVerification()
                            }
                        }
                        updateUiFromState()
                    }
                }
            } finally {
                finalVerificationInFlight.set(false)
                capturingChallengeInFlight.set(false)
            }
        }
    }

    private fun retryPersistedPointsCredit(record: WakeUpSubmissionCoordinator.DurableWakeUpSubmission) {
        actionBtn.isEnabled = false
        actionBtn.text = "Retrying Points Credit..."
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            taskKey = "wakeup_retry_points_${record.submissionId}",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            val wakeRewardPts = WakeUpRewardPolicy.evaluateForVerifiedTimestamp(
                verifiedCompletionEpochMs = db.authoritativeNowMs(),
                accountId = record.accountId,
                timeZone = java.util.TimeZone.getTimeZone(db.scheduleTimezone(verificationDate))
            ).pointsAwarded
            val reconciled = WakeUpSubmissionCoordinator.reconcileApprovedWakeUpWithContext(
                context = this,
                record = record,
                points = wakeRewardPts,
                completedAtIso = db.nowIso()
            )
            val ledgerVerified = reconciled.state == WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED &&
                reconciled.transactionId.isNotBlank()
            uiHandler.post {
                actionBtn.isEnabled = true
                if (ledgerVerified) {
                    persistProofVerdict(
                        true,
                        "Points credit reconciled: +${reconciled.pointsAwarded} pts (tx=${reconciled.transactionId})"
                    )
                    flowState.onPointsCreditedAndVerified(reconciled.transactionId, reconciled.pointsAwarded)
                    actionBtn.visibility = View.VISIBLE
                    actionBtn.text = "✓ Approved & +${reconciled.pointsAwarded} pts Credited · Continue"
                    actionBtn.setOnClickListener {
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_VERIFIED, true))
                        finish()
                    }
                } else {
                    val recErr = reconciled.lastError.ifBlank { "Points ledger transaction still unverified" }
                    persistProofVerdict(false, "POINTS_CREDIT_RECONCILIATION_ERROR: $recErr")
                    flowState.onPointsCreditReconciliationError(recErr)
                    actionBtn.visibility = View.VISIBLE
                    actionBtn.text = WakeUpSubmissionCoordinator.RECOVERY_ACTION_RETRY_POINTS
                    actionBtn.setOnClickListener { retryPersistedPointsCredit(reconciled) }
                }
                updateUiFromState()
            }
        }
    }

    private fun updateUiFromState() {
        val p = EverydayTropicalTheme.palette(this)
        val density = resources.displayMetrics.density

        headerSubtitleText.text = flowState.headerSubtitle()

        val (statusText, statusFg, statusBg) = when (flowState.phase) {
            WakeUpVerificationState.FlowPhase.COMPLETED -> Triple("Validated", p.green, p.greenSoft)
            WakeUpVerificationState.FlowPhase.FAILED -> Triple("Not Validated", p.error, p.errorSoft)
            WakeUpVerificationState.FlowPhase.CHALLENGE_RETRY -> Triple("Retry", p.error, p.errorSoft)
            WakeUpVerificationState.FlowPhase.FACE_SCAN -> if (flowState.scanPaused) Triple("Paused", p.amber, p.amberSoft) else Triple("Active", p.green, p.greenSoft)
            else -> Triple("Active", p.accentGold, p.accentGoldSoft)
        }
        statusBadgeText.text = statusText
        statusBadgeText.setTextColor(Color.parseColor(statusFg))
        statusBadgeText.background = GradientDrawable().apply {
            cornerRadius = 99f * density
            setColor(Color.parseColor(statusBg))
            setStroke((1f * density).toInt(), Color.parseColor(statusFg))
        }

        val states = flowState.stepStates()
        stepPills.forEachIndexed { idx, tv ->
            val st = states.getOrElse(idx) { WakeUpVerificationState.StepPillState.PENDING }
            val (fg, bg) = when (st) {
                WakeUpVerificationState.StepPillState.COMPLETED -> p.green to p.greenSoft
                WakeUpVerificationState.StepPillState.CURRENT -> p.accentGold to p.accentGoldSoft
                WakeUpVerificationState.StepPillState.FAILED -> p.error to p.errorSoft
                WakeUpVerificationState.StepPillState.PENDING -> p.textDim to p.surfaceLow
            }
            tv.setTextColor(Color.parseColor(fg))
            tv.background = GradientDrawable().apply {
                cornerRadius = 8f * density
                setColor(Color.parseColor(bg))
                setStroke((1f * density).toInt(), Color.parseColor(fg))
            }
        }

        when (flowState.phase) {
            WakeUpVerificationState.FlowPhase.FACE_SCAN -> {
                progressBar.progress = flowState.scanProgressPercent
                timerSummaryText.text = if (flowState.scanPaused) {
                    String.format(Locale.US, "Paused · %.1fs", flowState.completedSeconds)
                } else {
                    String.format(Locale.US, "%.1fs left · %.1fs done", flowState.remainingSeconds, flowState.completedSeconds)
                }
                directionBannerOverlay.text = "Look straight ahead"
                guidanceBannerText.text = flowState.latestDetection.adaptiveGuidance
            }
            WakeUpVerificationState.FlowPhase.HEAD_CHALLENGES -> {
                val dir = flowState.challengeDirections[flowState.currentChallengeIndex]
                val arrowLabel = when (dir) {
                    WakeUpEyeScanAnalyzer.Direction.LEFT -> "← Look LEFT (eyes only)"
                    WakeUpEyeScanAnalyzer.Direction.RIGHT -> "Look RIGHT (eyes only) →"
                    WakeUpEyeScanAnalyzer.Direction.UP -> "↑ Look UP (eyes only)"
                }
                directionBannerOverlay.text = arrowLabel
                val reqCount = flowState.totalChallengeCount.coerceAtLeast(1)
                val slice = 100 / reqCount
                val holdBonus = if (flowState.holdRequiredMs > 0L) {
                    ((flowState.holdProgressMs * slice) / flowState.holdRequiredMs).toInt().coerceIn(0, slice)
                } else 0
                progressBar.progress = (flowState.capturedCount * slice + holdBonus).coerceIn(0, 100)
            }
            WakeUpVerificationState.FlowPhase.CHALLENGE_RETRY -> {
                val dir = flowState.challengeDirections[flowState.currentChallengeIndex]
                directionBannerOverlay.text = "Retry ${dir.name}"
                guidanceBannerText.text = "${dir.name} movement not confirmed · Tap Retry below"
                timerSummaryText.text = "Paused"
            }
            WakeUpVerificationState.FlowPhase.FINALIZING -> {
                val reqCount = flowState.totalChallengeCount
                progressBar.progress = 100
                directionBannerOverlay.text = "Processing evidence..."
                if (flowState.uploadedCount < reqCount) {
                    guidanceBannerText.text = "Uploading captured frames (${flowState.uploadedCount}/$reqCount)..."
                    timerSummaryText.text = "${flowState.uploadedCount}/$reqCount uploaded"
                } else {
                    guidanceBannerText.text = "Running Gemini Vision & multi-frame consistency..."
                    timerSummaryText.text = "${flowState.geminiRespondedCount}/$reqCount analyzed"
                }
            }
            WakeUpVerificationState.FlowPhase.COMPLETED -> {
                val reqCount = flowState.totalChallengeCount
                progressBar.progress = 100
                if (flowState.queuedForBackgroundUpload && !isDevMode) {
                    if (flowState.uploadedCount < reqCount) {
                        directionBannerOverlay.text = "${flowState.capturedCount}/$reqCount Captured ✓"
                        guidanceBannerText.text = "${flowState.capturedCount}/$reqCount captured · ${flowState.uploadedCount}/$reqCount uploaded (Queued for background upload)"
                        timerSummaryText.text = "${flowState.uploadedCount}/$reqCount uploaded"
                    } else if (flowState.verifiedPointsTransactionId.isBlank()) {
                        directionBannerOverlay.text = "$reqCount/$reqCount Uploaded ✓"
                        guidanceBannerText.text = "${flowState.capturedCount}/$reqCount captured · ${flowState.uploadedCount}/$reqCount uploaded (Awaiting AI & points settlement)"
                        timerSummaryText.text = "$reqCount/$reqCount uploaded"
                    } else {
                        directionBannerOverlay.text = "$reqCount/$reqCount Directions Validated ✓"
                        guidanceBannerText.text = "All wake-up checks validated"
                        timerSummaryText.text = "10.0s / 10.0s"
                    }
                } else {
                    directionBannerOverlay.text = if (isDevMode) "Demo Proof Validated ✓" else "$reqCount/$reqCount Directions Validated ✓"
                    guidanceBannerText.text = if (isDevMode) "Demo proof validated (non-scoring · 0 points)" else "All wake-up checks validated"
                    timerSummaryText.text = "10.0s / 10.0s"
                }
            }
            WakeUpVerificationState.FlowPhase.FAILED -> {
                directionBannerOverlay.text = "Proof Not Validated ✗"
                guidanceBannerText.text = flowState.failureSummary.ifBlank { "Proof not validated — retry required" }
                timerSummaryText.text = "Not Validated"
            }
        }

        // Separate actual state values
        scanMetricValueText.text = if (flowState.scanCompleted) {
            "Completed (10.0s)"
        } else {
            String.format(Locale.US, "%s (%.1fs)", flowState.initialScanDisplayStatus(), flowState.completedSeconds)
        }
        scanMetricValueText.setTextColor(Color.parseColor(if (flowState.scanCompleted) p.green else p.textPrimary))

        calibrationMetricValueText.text = flowState.calibrationDisplayStatus()
        calibrationMetricValueText.setTextColor(
            Color.parseColor(
                when (flowState.calibrationState) {
                    WakeUpVerificationState.CalibrationState.COMPLETED -> p.green
                    WakeUpVerificationState.CalibrationState.FAILED -> p.error
                    WakeUpVerificationState.CalibrationState.IN_PROGRESS -> p.accentGold
                }
            )
        )

        val reqCount = flowState.totalChallengeCount
        capturedMetricValueText.text = "${flowState.capturedCount}/$reqCount"
        capturedMetricValueText.setTextColor(Color.parseColor(if (flowState.capturedCount == reqCount) p.green else p.accentGold))

        uploadedMetricValueText.text = "${flowState.uploadedCount}/$reqCount"
        uploadedMetricValueText.setTextColor(
            Color.parseColor(
                when {
                    flowState.uploadedCount == reqCount -> p.green
                    flowState.uploadFailedCount > 0 -> p.error
                    else -> p.textPrimary
                }
            )
        )

        identityMetricValueText.text = "[${flowState.diagnosticStage.name}] ${flowState.identityStatusLabel}"
        identityMetricValueText.setTextColor(
            Color.parseColor(
                when {
                    flowState.identityMatchActive -> p.green
                    flowState.identityStatusLabel.contains("MISMATCH") ||
                        flowState.identityStatusLabel.contains("MULTIPLE") ||
                        flowState.identityStatusLabel == "FACE_NOT_REGISTERED" -> p.error
                    else -> p.accentGold
                }
            )
        )

        geminiMetricValueText.text = flowState.geminiDisplayStatus()
        geminiMetricValueText.setTextColor(
            Color.parseColor(
                when {
                    flowState.geminiApprovedCount == reqCount -> p.green
                    flowState.geminiRetryNeededCount > 0 -> p.error
                    flowState.geminiOfflineCount > 0 -> p.amber
                    else -> p.textPrimary
                }
            )
        )

        consistencyMetricValueText.text = flowState.consistencyDisplayStatus()
        consistencyMetricValueText.setTextColor(
            Color.parseColor(
                when {
                    flowState.consistencyEvaluated && flowState.consistencyPassed -> p.green
                    flowState.consistencyEvaluated && !flowState.consistencyPassed -> p.error
                    else -> p.textPrimary
                }
            )
        )

        directionChipViews.forEach { (dir, tv) ->
            val dst = flowState.directionStates[dir] ?: WakeUpVerificationState.DirectionStatus.PENDING
            val (fg, bg) = when (dst) {
                WakeUpVerificationState.DirectionStatus.CAPTURED -> p.green to p.greenSoft
                WakeUpVerificationState.DirectionStatus.HOLDING -> p.teal to p.surfaceAlt
                WakeUpVerificationState.DirectionStatus.ACTIVE -> p.accentGold to p.accentGoldSoft
                WakeUpVerificationState.DirectionStatus.RETRY -> p.error to p.errorSoft
                WakeUpVerificationState.DirectionStatus.PENDING -> p.textDim to p.surfaceLow
            }
            tv.setTextColor(Color.parseColor(fg))
            tv.background = GradientDrawable().apply {
                cornerRadius = 6f * density
                setColor(Color.parseColor(bg))
                setStroke((1f * density).toInt(), Color.parseColor(fg))
            }
        }

        outcomeBannerText.setTextColor(
            Color.parseColor(
                when (flowState.phase) {
                    WakeUpVerificationState.FlowPhase.COMPLETED -> p.green
                    WakeUpVerificationState.FlowPhase.FAILED,
                    WakeUpVerificationState.FlowPhase.CHALLENGE_RETRY -> p.error
                    else -> p.accentGold
                }
            )
        )
        outcomeBannerText.text = when (flowState.phase) {
            WakeUpVerificationState.FlowPhase.COMPLETED -> if (isDevMode) {
                "✓ PROOF VALIDATED — Demo face & eye verification passed (0 points awarded)"
            } else {
                "✓ ${flowState.pipelineDisplayStatus()}"
            }
            WakeUpVerificationState.FlowPhase.FAILED -> "✗ ${flowState.pipelineDisplayStatus()}"
            WakeUpVerificationState.FlowPhase.CHALLENGE_RETRY -> "Tap Retry below and move eyes clearly without turning head"
            WakeUpVerificationState.FlowPhase.FINALIZING -> flowState.pipelineDisplayStatus()
            else -> if (isDevMode) "Demo Mode · Non-scoring preview" else "2D eye-contour calibration active · ${flowState.pipelineDisplayStatus()}"
        }

        val det = flowState.latestDetection
        detailsStatusText.text = buildString {
            appendLine("• Pipeline state: ${flowState.pipelineDisplayStatus()}")
            if (flowState.evidenceId.isNotBlank()) {
                appendLine("• Evidence ID: ${flowState.evidenceId} | Submission ID: ${flowState.submissionId}")
            }
            if (flowState.verifiedPointsTransactionId.isNotBlank()) {
                appendLine("• Points Ledger TX: ${flowState.verifiedPointsTransactionId} (+${flowState.creditedPoints} pts)")
            }
            appendLine("• Eye scan: ${flowState.initialScanDisplayStatus()} (${String.format(Locale.US, "%.1fs / 10s", flowState.completedSeconds)}) · Eyes visible: ${if (det.bothEyesDetected) "Yes" else "No"}")
            appendLine("• Eye calibration (session): ${flowState.calibrationDisplayStatus()} (baseGaze=${String.format(Locale.US, "%.2f, %.2f", det.baseGazeX, det.baseGazeY)})")
            appendLine("• Live gaze: (${String.format(Locale.US, "%.2f, %.2f", det.gazeX, det.gazeY)}) · Δ=(${String.format(Locale.US, "%+.2f, %+.2f", det.relGazeX, det.relGazeY)}) · Blink: ${if (det.blinkingOrClosed) "Suspended" else "Open"}")
            appendLine("• Head stability: yaw Δ${String.format(Locale.US, "%+.1f°", det.relYawDeg)}, pitch Δ${String.format(Locale.US, "%+.1f°", det.relPitchDeg)}, roll ${String.format(Locale.US, "%.1f°", det.rollDeg)}")
            appendLine("• Directional captures: ${flowState.capturedCount}/$reqCount | Evidence upload: ${flowState.uploadedCount}/$reqCount")
            appendLine("• Gemini analysis: ${flowState.geminiDisplayStatus()}")
            appendLine("• Multi-frame consistency: ${flowState.consistencyDisplayStatus()}")
            appendLine("• Tracker note: 2D ML Kit eye-contour pupil estimation (dedicated iris mesh unavailable; paired with Gemma vision review)")
            append("• Mode: ${if (isDevMode) "DEMO (Non-scoring, zero points awarded)" else "Production Morning Verification"}")
        }
    }

    private fun startPipelineObservation() {
        stopPipelineObservation()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        pipelineScope = scope
        pipelineJob = scope.launch {
            EvidencePipelineRepository.recordsFlow.collectLatest { records ->
                renderPipelineRecords(records)
            }
        }
        EvidencePipelineRepository.refreshFromDbAsync(this)
    }

    private fun stopPipelineObservation() {
        pipelineJob?.cancel()
        pipelineJob = null
        pipelineScope?.cancel()
        pipelineScope = null
    }

    private fun renderPipelineRecords(records: List<EvidencePipelineRecord>) {
        if (!::pipelineSummaryText.isInitialized || !::wakeupDiagnosticsPanel.isInitialized) return
        val trackedSubIds = capturedBundles.mapNotNull { it.durableRecord?.submissionId }.toSet()
        if (trackedSubIds.isNotEmpty()) {
            val prevUploaded = flowState.uploadedCount
            flowState.syncUploadCountsFromPipeline(records, trackedSubIds)
            if (flowState.uploadedCount != prevUploaded || flowState.queuedForBackgroundUpload) {
                updateUiFromState()
            }
            if (flowState.queuedForBackgroundUpload &&
                !isDevMode &&
                flowState.verifiedPointsTransactionId.isBlank() &&
                trackedSubIds.size >= flowState.totalChallengeCount
            ) {
                val trackedMatches = records.filter { it.submissionId in trackedSubIds }
                val allAiDone = trackedMatches.size >= flowState.totalChallengeCount &&
                    trackedMatches.all {
                        it.isReceiptConfirmed &&
                            it.queueState in setOf(
                                PersistentUploadQueueManager.States.APPROVED,
                                PersistentUploadQueueManager.States.COMPLETED
                            )
                    }
                if (allAiDone && postAckReconcileInFlight.compareAndSet(false, true)) {
                    ResourceAwareTaskCoordinator.executeNetworkOrUpload(
                        taskKey = "wakeup_post_ack_settle_$sessionId",
                        priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
                    ) {
                        try {
                            val settled = WakeUpSubmissionCoordinator.reconcileCompletedSessionPointsIfReady(
                                context = applicationContext,
                                sessionId = sessionId,
                                date = verificationDate
                            )
                            if (settled != null &&
                                settled.state == WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED &&
                                settled.transactionId.isNotBlank()
                            ) {
                                uiHandler.post {
                                    if (isFinishing || isDestroyed) return@post
                                    flowState.onPointsCreditedAndVerified(settled.transactionId, settled.pointsAwarded)
                                    actionBtn.visibility = View.VISIBLE
                                    actionBtn.text = "✓ Approved & +${settled.pointsAwarded} pts Credited · Continue"
                                    actionBtn.setOnClickListener {
                                        setResult(RESULT_OK, Intent().putExtra(EXTRA_VERIFIED, true))
                                        finish()
                                    }
                                    updateUiFromState()
                                }
                            }
                        } finally {
                            postAckReconcileInFlight.set(false)
                        }
                    }
                }
            }
        }

        val matching = records.filter { rec ->
            rec.submissionId in trackedSubIds ||
                rec.batchId == sessionId ||
                (rec.date == verificationDate && (
                    rec.category.equals("WAKE_UP", ignoreCase = true) ||
                        rec.taskType == "WAKE_UP_HEAD_POSE_CHALLENGE" ||
                        rec.submissionId.startsWith("wk_sub_")
                    ))
        }
        val activeRec = matching.firstOrNull {
            it.retryRequired || it.failureKind != UploadFailureKind.NONE || it.hasActiveWork
        } ?: matching.firstOrNull()

        if (activeRec == null) {
            pipelineSummaryText.visibility = View.GONE
            wakeupDiagnosticsPanel.visibility = View.GONE
            return
        }

        val p = EverydayTropicalTheme.palette(this)
        val hasErr = activeRec.retryRequired || activeRec.failureKind != UploadFailureKind.NONE
        val ackLabel = if (activeRec.isReceiptConfirmed) "Ack Confirmed" else "Ack Pending"
        val aiLabel = activeRec.aiJob?.processingState ?: "AI Queued Pending Ack"
        val errSuffix = UploadDiagnosticsPanelView.sanitizeDiagnosticError(activeRec.lastError)
            .let { if (it.isNotBlank()) "\n$it" else "" }

        pipelineSummaryText.visibility = View.VISIBLE
        pipelineSummaryText.setTextColor(Color.parseColor(if (hasErr) p.error else p.teal))
        pipelineSummaryText.text = "Stage ${activeRec.currentStage.stepNumber}/7: ${activeRec.currentStage.displayName} · $ackLabel · $aiLabel$errSuffix"

        wakeupDiagnosticsPanel.visibility = View.VISIBLE
        wakeupDiagnosticsPanel.bind(activeRec)
    }

    private fun imageProxyToMirroredBitmap(image: ImageProxy): Bitmap {
        val w = image.width
        val h = image.height
        val planes = image.planes
        var bufs = yuvBufs
        if (bufs == null || bufs.size != planes.size) {
            bufs = Array(planes.size) { i -> ByteArray(planes[i].buffer.remaining()) }
            yuvBufs = bufs
        }
        for (i in planes.indices) {
            val need = planes[i].buffer.remaining()
            if (bufs[i].size < need) bufs[i] = ByteArray(need)
            planes[i].buffer.duplicate().get(bufs[i], 0, need)
        }
        val total = w * h
        if (rgbPixels.size != total) rgbPixels = IntArray(total)
        val yRowStride = planes[0].rowStride; val yPixStride = planes[0].pixelStride
        val uRowStride = planes[1].rowStride; val uPixStride = planes[1].pixelStride
        val vRowStride = planes[2].rowStride; val vPixStride = planes[2].pixelStride
        val yData = bufs[0]; val uData = bufs[1]; val vData = bufs[2]
        for (y in 0 until h) {
            val yRow = y * yRowStride
            val uvRow = (y shr 1) * uRowStride
            val vvRow = (y shr 1) * vRowStride
            val outRow = y * w
            for (x in 0 until w) {
                val uvCol = x shr 1
                val yy = (yData[yRow + x * yPixStride].toInt() and 255) - 16
                val u = (uData[uvRow + uvCol * uPixStride].toInt() and 255) - 128
                val v = (vData[vvRow + uvCol * vPixStride].toInt() and 255) - 128
                val y298 = 298 * maxOf(0, yy)
                val r = ((y298 + 409 * v + 128) shr 8).coerceIn(0, 255)
                val g = ((y298 - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)
                val b = ((y298 + 516 * u + 128) shr 8).coerceIn(0, 255)
                rgbPixels[outRow + x] = -0x1000000 or (r shl 16) or (g shl 8) or b
            }
        }
        val raw = Bitmap.createBitmap(rgbPixels, w, h, Bitmap.Config.ARGB_8888)
        val rot = image.imageInfo.rotationDegrees.toFloat()
        val m = Matrix().apply {
            if (rot != 0f) postRotate(rot)
            if (usingFrontCamera) postScale(-1f, 1f)
        }
        val out = Bitmap.createBitmap(raw, 0, 0, w, h, m, true)
        if (out !== raw) raw.recycle()
        return out
    }

    /** Maintains a 3:4 portrait aspect box inside available screen space so the face is unstretched and unzoomed. */
    private class CameraAspectFrameLayout(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val availW = MeasureSpec.getSize(widthMeasureSpec)
            val availH = MeasureSpec.getSize(heightMeasureSpec)
            if (availW > 0 && availH > 0) {
                val fitH = minOf(availH, (availW * 4f / 3f).toInt())
                val fitW = (fitH * 3f / 4f).toInt()
                super.onMeasure(
                    MeasureSpec.makeMeasureSpec(fitW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(fitH, MeasureSpec.EXACTLY)
                )
            } else {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
    }

    /**
     * Face-positioning oval + subtle head-orientation indicator along the oval perimeter.
     * Leaves the user's face and eyes completely unobstructed (zero eye-landmark circles).
     */
    private class FaceHeadOverlayView(context: Context) : View(context) {
        @Volatile private var current: WakeUpEyeScanAnalyzer.FrameAnalysis? = null
        @Volatile private var baselineRef: WakeUpEyeScanAnalyzer.HeadPoseBaseline? = null
        @Volatile private var targetDirection: WakeUpEyeScanAnalyzer.Direction? = null
        @Volatile private var holding: Boolean = false

        private val d = context.resources.displayMetrics.density
        private val ovalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * d
            pathEffect = DashPathEffect(floatArrayOf(10f * d, 6f * d), 0f)
            color = Color.parseColor("#B8A6D69A")
        }
        private val poseDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#D4B56B")
        }
        private val poseHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * d
            color = Color.parseColor("#99A6D69A")
        }

        fun update(
            analysis: WakeUpEyeScanAnalyzer.FrameAnalysis,
            baseline: WakeUpEyeScanAnalyzer.HeadPoseBaseline,
            activeDirection: WakeUpEyeScanAnalyzer.Direction?,
            holdingTarget: Boolean
        ) {
            current = analysis
            baselineRef = baseline
            targetDirection = activeDirection
            holding = holdingTarget
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val a = current
            ovalPaint.color = when {
                a == null -> Color.parseColor("#99A6D69A")
                holding -> Color.parseColor("#EE3FB950")
                targetDirection != null && a.isUsableFaceForPose -> Color.parseColor("#CCD4B56B")
                a.isScanFrameValid -> Color.parseColor("#CC3FB950")
                else -> Color.parseColor("#CCD4B56B")
            }

            // Full-face oval leaving headroom and chin clearance
            val left = w * 0.19f
            val top = h * 0.11f
            val right = w * 0.81f
            val bottom = h * 0.83f
            val oval = RectF(left, top, right, bottom)
            canvas.drawOval(oval, ovalPaint)

            // Subtle detected eye landmarks + unobtrusive perimeter gaze indicator
            if (a != null && a.faceVisible) {
                if (a.bothEyesDetected && a.leftEyeCenterNormX > 0f && a.rightEyeCenterNormX > 0f) {
                    val eyeColor = if (a.blinkingOrClosed) Color.parseColor("#E5A93B") else Color.parseColor("#CC3FB950")
                    val eyeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = 1.6f * d
                        color = eyeColor
                    }
                    val lx = a.leftEyeCenterNormX * w
                    val ly = a.leftEyeCenterNormY * h
                    val rx = a.rightEyeCenterNormX * w
                    val ry = a.rightEyeCenterNormY * h
                    canvas.drawCircle(lx, ly, 10f * d, eyeRingPaint)
                    canvas.drawCircle(rx, ry, 10f * d, eyeRingPaint)
                }

                val base = baselineRef
                val relGx = a.smoothedGazeX - (if (base?.ready == true) base.baseGazeX else 0.5f)
                val relGy = a.smoothedGazeY - (if (base?.ready == true) base.baseGazeY else 0.5f)
                val rxRad = (oval.width() * 0.44f)
                val ryRad = (oval.height() * 0.44f)
                val normX = (relGx / 0.14f).coerceIn(-1f, 1f)
                val normY = (relGy / 0.12f).coerceIn(-1f, 1f)
                val mag = kotlin.math.hypot(normX, normY)
                if (mag > 0.20f) {
                    val scale = 1f / maxOf(1f, mag)
                    val px = oval.centerX() + normX * scale * rxRad * 0.92f
                    val py = oval.centerY() + normY * scale * ryRad * 0.92f
                    poseDotPaint.color = if (holding) Color.parseColor("#3FB950") else Color.parseColor("#D4B56B")
                    canvas.drawCircle(px, py, 9f * d, poseHaloPaint)
                    canvas.drawCircle(px, py, 5f * d, poseDotPaint)
                } else {
                    val tx = oval.centerX()
                    val ty = top - 10f * d
                    poseDotPaint.color = Color.parseColor("#A6D69A")
                    canvas.drawCircle(tx, ty, 4f * d, poseDotPaint)
                }
            }
        }
    }
}
