@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * StrictRecords — Calibrated Single-User Face Registration Activity.
 * - Real-time front-camera preview + CameraX ImageAnalysis (720x960, rotation-aware).
 * - Uses calibrated face-ROI Laplacian variance, Tenengrad sharpness, lighting, size,
 *   oval centering, and head-pose thresholds via [FaceBiometricEngine.FaceQualityCalibration].
 * - Captures 4 distinct consistent frames (0/4..4/4), saves each frame before incrementing,
 *   retains partial progress on transient interruptions, and separates upload stages:
 *   Captured -> Saved -> Uploading -> Server acknowledged -> Registration complete.
 */
class FaceRegistrationActivity : Activity(), LifecycleOwner {

    companion object {
        private const val TAG = "StrictFaceReg"
        const val REQUEST_CODE = 9411
        const val EXTRA_ADMIN_REPLACE_AUTHORIZED = "extra_admin_replace_authorized"
        const val EXTRA_ADMIN_PIN = "extra_admin_pin"
        const val EXTRA_REPLACE_REASON = "extra_replace_reason"
        private const val REQUEST_CAMERA_PERMISSION = 421
        private const val REQUIRED_CAPTURES = 4
        private const val MIN_CAPTURE_GAP_MS = 320L
        private const val MAX_CONSECUTIVE_MULTI_FACE_RESET = 12
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private enum class RegStage {
        CAPTURING,
        SAVED_READY,
        UPLOADING,
        UPLOAD_FAILED,
        COMPLETED,
        FAILED
    }

    private data class SavedRegFrame(
        val slotIndex: Int,
        val file: File,
        val sha256: String,
        val embedding: FloatArray,
        val laplacianVar: Double,
        val jpegBytes: ByteArray
    )

    private var stage = RegStage.CAPTURING
    private var adminReplaceAuthorized = false
    private var adminPin = ""
    private var replaceReason = ""

    private val uiHandler = Handler(Looper.getMainLooper())
    private var analysisExecutor: ExecutorService? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var previewUseCase: Preview? = null
    private var analysisUseCase: ImageAnalysis? = null
    private val processingFrame = AtomicBoolean(false)
    private var frameCounter = 0L
    private var lastAnalyzedElapsed = 0L
    private var lastCaptureSavedElapsed = 0L
    private var stabilityStreak = 0
    private var consecutiveMultiFaceFrames = 0
    private var previousGray: IntArray? = null

    private val capturedFrames = mutableListOf<SavedRegFrame>()
    private var preparedEnrollment: FaceTemplateStore.PreparedEnrollment? = null
    private var bestReferenceBytes: ByteArray? = null

    private var yuvBufs: Array<ByteArray>? = null
    private var rgbPixels: IntArray = IntArray(0)
    private var usingFrontCamera = true
    private var activeResolutionLabel = "Front camera starting…"

    // Views
    private lateinit var rootContainer: LinearLayout
    private lateinit var cameraWrap: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var guideOverlay: FaceOvalGuideView
    private lateinit var cameraDetectorChip: TextView
    private lateinit var faceCountBadge: TextView
    private lateinit var qualityBadge: TextView
    private lateinit var instructionTitle: TextView
    private lateinit var instructionSub: TextView
    private lateinit var stagePipelineView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var statusBanner: TextView
    private lateinit var primaryActionBtn: TextView
    private lateinit var retryBtn: TextView
    private lateinit var closeBtn: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        adminReplaceAuthorized = intent.getBooleanExtra(EXTRA_ADMIN_REPLACE_AUTHORIZED, false)
        adminPin = intent.getStringExtra(EXTRA_ADMIN_PIN).orEmpty()
        replaceReason = intent.getStringExtra(EXTRA_REPLACE_REASON).orEmpty()

        analysisExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "StrictFaceReg-Analyzer").apply { isDaemon = true }
        }

        buildUi()

        if (FaceTemplateStore.isEnrolled(this) && !adminReplaceAuthorized) {
            stage = RegStage.COMPLETED
            val p = EverydayTropicalTheme.palette(this)
            faceCountBadge.text = "Profile: Enrolled"
            faceCountBadge.setTextColor(Color.parseColor(p.green))
            qualityBadge.text = "Status: Protected"
            qualityBadge.setTextColor(Color.parseColor(p.green))
            cameraDetectorChip.text = "Registered template encrypted on device & synced"
            instructionTitle.text = "Face Profile Already Registered"
            instructionSub.text = "Use Settings → Account & Profile with Admin PIN to authorize re-registration."
            stagePipelineView.text = "Captured (4/4) -> Saved -> Uploaded -> Server acknowledged -> Registration complete"
            progressBar.progress = 100
            statusBanner.text = "Existing registration cannot be overwritten silently."
            statusBanner.setTextColor(Color.parseColor(p.green))
            primaryActionBtn.visibility = View.VISIBLE
            primaryActionBtn.text = "Done"
            primaryActionBtn.setOnClickListener {
                setResult(RESULT_OK)
                finish()
            }
            retryBtn.visibility = View.GONE
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            cameraDetectorChip.text = "Camera: Permission required · ML Kit Standby"
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val rot = currentDisplayRotation()
        runCatching {
            previewUseCase?.targetRotation = rot
            analysisUseCase?.targetRotation = rot
            val isLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
            cameraWrap.layoutParams = (cameraWrap.layoutParams as LinearLayout.LayoutParams).apply {
                height = dp(if (isLandscape) 220 else 290)
            }
        }
        Log.d(TAG, "onConfigurationChanged rotation=$rot orientation=${newConfig.orientation}")
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onResume() {
        super.onResume()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        if (stage == RegStage.CAPTURING &&
            cameraProvider == null &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        }
    }

    override fun onPause() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        releaseCameraResources()
        super.onPause()
    }

    override fun onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        uiHandler.removeCallbacksAndMessages(null)
        releaseCameraResources()
        analysisExecutor?.shutdownNow()
        analysisExecutor = null
        super.onDestroy()
    }

    private fun releaseCameraResources() {
        val doRelease = Runnable {
            runCatching { cameraProvider?.unbindAll() }
            cameraProvider = null
            WakeUpCameraSession.setCameraXActive(false)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            doRelease.run()
        } else {
            uiHandler.post(doRelease)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                stage = RegStage.FAILED
                cameraDetectorChip.text = "Camera: Permission Denied"
                statusBanner.text = "Camera permission is required for live face registration."
                statusBanner.setTextColor(Color.parseColor(EverydayTropicalTheme.palette(this).error))
                primaryActionBtn.visibility = View.VISIBLE
                primaryActionBtn.text = "Grant Camera Permission"
                primaryActionBtn.setOnClickListener {
                    ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION)
                }
            }
        }
    }

    private fun currentDisplayRotation(): Int =
        runCatching { display?.rotation ?: Surface.ROTATION_0 }.getOrDefault(Surface.ROTATION_0)

    private fun buildUi() {
        val p = EverydayTropicalTheme.palette(this)
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(p.bg))
            setPadding(dp(16), dp(14), dp(16), dp(20))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = if (adminReplaceAuthorized) "Replace Registered Face" else "StrictRecords Face Registration"
            setTextColor(Color.parseColor(p.textPrimary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = EverydayTropicalTheme.serifBold(this@FaceRegistrationActivity)
        })
        titleCol.addView(TextView(this).apply {
            text = "Real-time 4-frame calibrated identity enrollment"
            setTextColor(Color.parseColor(p.textSecondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = EverydayTropicalTheme.sansRegular(this@FaceRegistrationActivity)
        })
        header.addView(titleCol)
        closeBtn = TextView(this).apply {
            text = "Cancel"
            setTextColor(Color.parseColor(p.textSecondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = EverydayTropicalTheme.sansBold(this@FaceRegistrationActivity)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = TropicalDesignComponents.cardDrawable(this@FaceRegistrationActivity, p.surfaceAlt, p.border, 99f)
            setOnClickListener {
                clearPendingFiles()
                setResult(RESULT_CANCELED)
                finish()
            }
        }
        header.addView(closeBtn)
        rootContainer.addView(header)

        cameraDetectorChip = TextView(this).apply {
            text = "Camera: Initializing · ML Kit Face Detector Ready"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = EverydayTropicalTheme.sansBold(this@FaceRegistrationActivity)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = TropicalDesignComponents.cardDrawable(this@FaceRegistrationActivity, p.surfaceSolid, p.border, 10f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        rootContainer.addView(cameraDetectorChip)

        // Status chips row
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        faceCountBadge = TextView(this).apply {
            text = "Faces: —"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = EverydayTropicalTheme.sansBold(this@FaceRegistrationActivity)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = TropicalDesignComponents.cardDrawable(this@FaceRegistrationActivity, p.surfaceSolid, p.border, 99f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
            gravity = Gravity.CENTER
        }
        qualityBadge = TextView(this).apply {
            text = "Quality: Checking…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = EverydayTropicalTheme.sansBold(this@FaceRegistrationActivity)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = TropicalDesignComponents.cardDrawable(this@FaceRegistrationActivity, p.surfaceSolid, p.border, 99f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            gravity = Gravity.CENTER
        }
        chipRow.addView(faceCountBadge)
        chipRow.addView(qualityBadge)
        rootContainer.addView(chipRow)

        // Camera preview with oval guide (protected from notification overlays via safe top layout)
        val previewHeightDp = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 220 else 290
        cameraWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(previewHeightDp)).apply {
                bottomMargin = dp(10)
            }
            background = TropicalDesignComponents.cardDrawable(this@FaceRegistrationActivity, p.surfaceSolid, p.border, 18f)
            clipToOutline = true
        }
        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        guideOverlay = FaceOvalGuideView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        cameraWrap.addView(previewView)
        cameraWrap.addView(guideOverlay)
        rootContainer.addView(cameraWrap)

        // Progress & Pipeline Status Card
        val infoCard = TropicalDesignComponents.standardCard(this, accentGoldBorder = false).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        instructionTitle = TextView(this).apply {
            text = "Step 1 · Capture 4 Frames (0/4)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = EverydayTropicalTheme.sansBold(this@FaceRegistrationActivity)
            setTextColor(Color.parseColor(p.green))
        }
        instructionSub = TextView(this).apply {
            text = "Centre your single face inside the oval and look straight at the camera."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(3), 0, dp(8))
        }
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 5
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply { bottomMargin = dp(6) }
        }
        stagePipelineView = TextView(this).apply {
            text = "Stage: Capturing (0/4) -> Save -> Upload -> Server ack -> Complete"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = EverydayTropicalTheme.sansRegular(this@FaceRegistrationActivity)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, 0, 0, dp(6))
        }
        statusBanner = TextView(this).apply {
            text = "Starting front camera…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = EverydayTropicalTheme.sansBold(this@FaceRegistrationActivity)
            setTextColor(Color.parseColor(p.textPrimary))
        }
        infoCard.addView(instructionTitle)
        infoCard.addView(instructionSub)
        infoCard.addView(progressBar)
        infoCard.addView(stagePipelineView)
        infoCard.addView(statusBanner)
        rootContainer.addView(infoCard)

        // Action Buttons (Primary + Always-Visible Retry)
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        retryBtn = TextView(this).apply {
            text = "Retry Capture"
            gravity = Gravity.CENTER
            minimumHeight = dp(46)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setTextColor(Color.parseColor(p.textPrimary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = EverydayTropicalTheme.sansBold(this@FaceRegistrationActivity)
            background = TropicalDesignComponents.cardDrawable(this@FaceRegistrationActivity, p.surfaceAlt, p.border, 12f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) }
            setOnClickListener { resetAndRetryCapture() }
        }
        primaryActionBtn = TextView(this).apply {
            visibility = View.GONE
            gravity = Gravity.CENTER
            minimumHeight = dp(46)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setTextColor(Color.parseColor("#030907"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = EverydayTropicalTheme.sansBold(this@FaceRegistrationActivity)
            background = TropicalDesignComponents.cardDrawable(this@FaceRegistrationActivity, "#10B981", "#10B981", 12f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f)
        }
        btnRow.addView(retryBtn)
        btnRow.addView(primaryActionBtn)
        rootContainer.addView(btnRow)

        // Privacy notice footer
        val privacyCard = TropicalDesignComponents.standardCard(this, accentGoldBorder = false).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        privacyCard.addView(TextView(this).apply {
            text = "Privacy Notice: Frames are captured only after your face aligns in the guide (4 still frames, no continuous video). Captures are saved locally to verify identity consistency, then an AES-256-GCM encrypted template and verification snapshot are uploaded only when confirmed."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor(p.textSecondary))
        })
        rootContainer.addView(privacyCard)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(rootContainer)
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
    }

    private fun startCamera() {
        StartupStageCoordinator.ensureFeatureInitialized("wakeup_camera_ml") {
            WakeUpEyeScanAnalyzer.ensureInitialized()
            FaceBiometricEngine.ensureInitialized()
        }
        if (WakeUpCameraSession.isCamera2Active()) {
            WakeUpCameraSession.releaseActive()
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

                val rot = currentDisplayRotation()
                val preview = Preview.Builder()
                    .setTargetResolution(Size(720, 960))
                    .setTargetRotation(rot)
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(720, 960))
                    .setTargetRotation(rot)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                val exec = analysisExecutor ?: return@addListener
                analysis.setAnalyzer(exec) { proxy -> processFrame(proxy) }

                val hasFront = runCatching { provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
                val selector = if (hasFront) {
                    usingFrontCamera = true
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    usingFrontCamera = false
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                previewUseCase = preview
                analysisUseCase = analysis
                WakeUpCameraSession.setCameraXActive(true)
                provider.bindToLifecycle(this, selector, preview, analysis)
                activeResolutionLabel = "${if (usingFrontCamera) "Front" else "Back"} Camera Active · ML Kit Detector Ready"
                uiHandler.post { cameraDetectorChip.text = activeResolutionLabel }
            } catch (t: Throwable) {
                WakeUpCameraSession.setCameraXActive(false)
                stage = RegStage.FAILED
                Log.e(TAG, "Camera startup failed", t)
                uiHandler.post {
                    cameraDetectorChip.text = "Camera: Startup Failed"
                    statusBanner.text = "Camera startup failed: ${t.message ?: "unavailable"}"
                    statusBanner.setTextColor(Color.parseColor(EverydayTropicalTheme.palette(this).error))
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun processFrame(proxy: ImageProxy) {
        if (stage != RegStage.CAPTURING) {
            proxy.close()
            return
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - lastAnalyzedElapsed < 120L || !processingFrame.compareAndSet(false, true)) {
            proxy.close()
            return
        }
        lastAnalyzedElapsed = nowElapsed

        var bmp: Bitmap? = null
        var readyToFinalizeSequence = false
        try {
            // Release CameraX ImageProxy immediately after YUV->Bitmap conversion.
            bmp = try {
                toMirroredBitmap(proxy)
            } finally {
                runCatching { proxy.close() }
            }
            val id = ++frameCounter
            val ts = System.currentTimeMillis()
            val inspected = ResourceAwareTaskCoordinator.runWithCpuHeavyPermit(
                priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE,
                timeoutMs = 400L
            ) {
                val jpg = bmpBytes(bmp)
                val sha = MessageDigest.getInstance("SHA-256").digest(jpg).joinToString("") { "%02x".format(it) }
                val (sample, gray) = FaceBiometricEngine.inspectBitmap(
                    source = bmp,
                    frameId = id,
                    timestampMs = ts,
                    sha256 = sha,
                    previousGrayPatch = previousGray,
                    extractEmbedding = true
                )
                Triple(jpg, sha, sample to gray)
            } ?: return

            val jpg = inspected.first
            val sha = inspected.second
            val sample = inspected.third.first
            previousGray = inspected.third.second
            val obs = sample.observation

            if (obs.faceCount > 1) {
                consecutiveMultiFaceFrames++
                stabilityStreak = 0
                if (consecutiveMultiFaceFrames >= MAX_CONSECUTIVE_MULTI_FACE_RESET && capturedFrames.isNotEmpty()) {
                    // Persistent multi-face session integrity reset
                    Log.w(TAG, "ts=$ts frame=$id action=RESET_PERSISTENT_MULTI_FACE count=${obs.faceCount}")
                    capturedFrames.clear()
                    clearPendingFiles()
                    renderLiveFeedback(
                        guidance = "Keep only one face in view (sequence reset)",
                        qualityLabel = "Multiple Faces",
                        ready = false,
                        faceCount = obs.faceCount,
                        lapVar = sample.faceLaplacianVar,
                        w = bmp.width,
                        h = bmp.height
                    )
                    return
                }
                renderLiveFeedback(
                    guidance = "Keep only one face in view",
                    qualityLabel = "Multiple Faces",
                    ready = false,
                    faceCount = obs.faceCount,
                    lapVar = sample.faceLaplacianVar,
                    w = bmp.width,
                    h = bmp.height
                )
                return
            }

            consecutiveMultiFaceFrames = 0

            if (!sample.isRegistrationQualityReady || sample.embedding == null) {
                // Transient failure retries the current frame without wiping 1/4..3/4!
                stabilityStreak = 0
                renderLiveFeedback(
                    guidance = sample.guidance,
                    qualityLabel = sample.qualityLabel,
                    ready = false,
                    faceCount = obs.faceCount,
                    lapVar = sample.faceLaplacianVar,
                    w = bmp.width,
                    h = bmp.height
                )
                return
            }

            // Reject duplicate/frozen identical frames
            if (capturedFrames.any { it.sha256 == sha }) {
                renderLiveFeedback(
                    guidance = "Hold steady — capturing distinct frame ${capturedFrames.size + 1}/$REQUIRED_CAPTURES",
                    qualityLabel = "Good",
                    ready = true,
                    faceCount = 1,
                    lapVar = sample.faceLaplacianVar,
                    w = bmp.width,
                    h = bmp.height
                )
                return
            }

            // Require brief 2-frame stability period & >= 320ms gap before committing next capture
            stabilityStreak++
            if (stabilityStreak >= FaceBiometricEngine.FaceQualityCalibration.MIN_STEP_STABILITY_FRAMES &&
                (nowElapsed - lastCaptureSavedElapsed >= MIN_CAPTURE_GAP_MS || capturedFrames.isEmpty())
            ) {
                // Single-identity continuity check against Frame 1 before accepting Frames 2..4
                if (capturedFrames.isNotEmpty()) {
                    val sim = FaceDescriptorRules.cosineSimilarity(capturedFrames[0].embedding, sample.embedding)
                    if (sim < 0.78f) {
                        Log.w(TAG, "ts=$ts frame=$id code=IDENTITY_SWAP_RESET")
                        capturedFrames.clear()
                        clearPendingFiles()
                        stabilityStreak = 0
                        renderLiveFeedback(
                            guidance = "Face identity changed mid-sequence — restarted at 0/$REQUIRED_CAPTURES",
                            qualityLabel = "Reset",
                            ready = false,
                            faceCount = 1,
                            lapVar = sample.faceLaplacianVar,
                            w = bmp.width,
                            h = bmp.height
                        )
                        return
                    }
                }

                val slot = capturedFrames.size + 1
                val savedFile = savePendingCaptureFile(slot, jpg)
                if (savedFile != null) {
                    capturedFrames.add(
                        SavedRegFrame(
                            slotIndex = slot,
                            file = savedFile,
                            sha256 = sha,
                            embedding = sample.embedding,
                            laplacianVar = sample.faceLaplacianVar,
                            jpegBytes = jpg
                        )
                    )
                    lastCaptureSavedElapsed = nowElapsed
                    stabilityStreak = 0
                    Log.d(TAG, "ts=$ts frame=$id captured=$slot/$REQUIRED_CAPTURES saved=${savedFile.name}")
                }
            }

            if (capturedFrames.size >= REQUIRED_CAPTURES) {
                stage = RegStage.SAVED_READY
                readyToFinalizeSequence = true
                return
            }

            renderLiveFeedback(
                guidance = "Captured ${capturedFrames.size}/$REQUIRED_CAPTURES — keep looking straight",
                qualityLabel = sample.qualityLabel,
                ready = true,
                faceCount = 1,
                lapVar = sample.faceLaplacianVar,
                w = bmp.width,
                h = bmp.height
            )
        } finally {
            bmp?.recycle()
            runCatching { proxy.close() }
            processingFrame.set(false)
            if (readyToFinalizeSequence) {
                ResourceAwareTaskCoordinator.executeNetworkOrUpload(
                    taskKey = "face_reg_prepare_upload_${System.currentTimeMillis()}",
                    priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
                ) {
                    prepareAndUploadCapturedSequence()
                }
            }
        }
    }

    private fun savePendingCaptureFile(slot: Int, jpegBytes: ByteArray): File? {
        return runCatching {
            val dir = File(filesDir, "biometrics/pending_reg").apply { mkdirs() }
            val target = File(dir, "reg_frame_$slot.jpg")
            val tmp = File(dir, "reg_frame_$slot.jpg.tmp")
            tmp.writeBytes(jpegBytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(jpegBytes)
                tmp.delete()
            }
            if (target.isFile && target.length() > 0L) target else null
        }.getOrNull()
    }

    private fun clearPendingFiles() {
        runCatching {
            File(filesDir, "biometrics/pending_reg").listFiles()?.forEach { it.delete() }
        }
    }

    private fun prepareAndUploadCapturedSequence() {
        stage = RegStage.SAVED_READY
        releaseCameraResources()
        uiHandler.post {
            val p = EverydayTropicalTheme.palette(this)
            progressBar.progress = 75
            instructionTitle.text = "Captured & Saved (4/4)"
            instructionTitle.setTextColor(Color.parseColor(p.green))
            instructionSub.text = "Checking 4-frame biometric consistency…"
            stagePipelineView.text = "Captured (4/4) [Done] -> Saved [Done] -> Uploading -> Server ack"
            statusBanner.text = "4/4 frames saved locally. Preparing encrypted template…"
            statusBanner.setTextColor(Color.parseColor(p.green))
            guideOverlay.setStatusColor(Color.parseColor("#10B981"))
        }

        val framesCopy = capturedFrames.toList()
        val embeddings = framesCopy.map { it.embedding }
        val (prep, prepErr) = FaceTemplateStore.prepareEnrollment(
            context = this,
            frameEmbeddings = embeddings,
            adminReplaceAuthorized = adminReplaceAuthorized
        )
        if (prep == null) {
            stage = RegStage.FAILED
            uiHandler.post {
                val p = EverydayTropicalTheme.palette(this)
                progressBar.progress = 0
                instructionTitle.text = "Consistency Check Failed"
                instructionTitle.setTextColor(Color.parseColor(p.error))
                instructionSub.text = prepErr ?: "Captured frames belonged to inconsistent poses or faces."
                stagePipelineView.text = "Failed before upload · Existing registration unchanged"
                statusBanner.text = prepErr ?: "Retry capture with one steady centered face."
                statusBanner.setTextColor(Color.parseColor(p.error))
                guideOverlay.setStatusColor(Color.parseColor("#EF4444"))
                primaryActionBtn.visibility = View.GONE
                retryBtn.visibility = View.VISIBLE
                retryBtn.text = "Retry Capture"
            }
            return
        }

        preparedEnrollment = prep
        bestReferenceBytes = framesCopy.maxByOrNull { it.laplacianVar }?.jpegBytes ?: framesCopy.last().jpegBytes
        performBackendUpload()
    }

    private fun performBackendUpload() {
        val prep = preparedEnrollment ?: return
        val refBytes = bestReferenceBytes ?: return
        stage = RegStage.UPLOADING

        uiHandler.post {
            val p = EverydayTropicalTheme.palette(this)
            progressBar.progress = 85
            instructionTitle.text = "Saving & Syncing Enrollment…"
            instructionTitle.setTextColor(Color.parseColor(p.amber))
            instructionSub.text = "Encrypting template on-device and syncing with server if connected."
            stagePipelineView.text = "Captured (4/4) -> Saved -> Encrypting / Syncing…"
            statusBanner.text = "Securing encrypted biometric template…"
            statusBanner.setTextColor(Color.parseColor(p.amber))
            primaryActionBtn.visibility = View.GONE
            retryBtn.isEnabled = false
        }

        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            taskKey = "face_reg_upload_${prep.templateId}",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            val res = FaceTemplateStore.uploadAndConfirmRegistration(
                context = this,
                prepared = prep,
                referenceJpegBytes = refBytes,
                actor = if (adminReplaceAuthorized) "administrator" else "user_lok",
                adminReplaceAuthorized = adminReplaceAuthorized,
                adminPin = adminPin,
                replaceReason = replaceReason
            )
            uiHandler.post {
                retryBtn.isEnabled = true
                val p = EverydayTropicalTheme.palette(this)
                if (res.success) {
                    stage = RegStage.COMPLETED
                    clearPendingFiles()
                    progressBar.progress = 100
                    if (res.syncedWithBackend) {
                        instructionTitle.text = "Registration Complete (REGISTERED)"
                        instructionSub.text = "Encrypted locally & acknowledged by backend. Separate wake-up liveness checks remain active."
                        stagePipelineView.text = "Captured (4/4) -> Saved -> Uploaded -> Server acknowledged -> Complete"
                    } else {
                        instructionTitle.text = "Face Registered (Offline Mode)"
                        instructionSub.text = "Encrypted securely on-device with Android Keystore. Server sync will complete automatically when connected."
                        stagePipelineView.text = "Captured (4/4) -> Saved -> Encrypted Locally (Offline · Sync Queued)"
                    }
                    instructionTitle.setTextColor(Color.parseColor(p.green))
                    statusBanner.text = res.message
                    statusBanner.setTextColor(Color.parseColor(p.green))
                    guideOverlay.setStatusColor(Color.parseColor("#10B981"))
                    retryBtn.visibility = View.GONE
                    primaryActionBtn.visibility = View.VISIBLE
                    primaryActionBtn.text = "Continue"
                    primaryActionBtn.setOnClickListener {
                        setResult(RESULT_OK)
                        finish()
                    }
                    Toast.makeText(
                        this,
                        if (res.syncedWithBackend) "Face registration completed successfully." else "Face registered securely on-device (offline mode).",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    // Recoverable rejection: keep saved 4/4 captures and let user retry
                    stage = RegStage.UPLOAD_FAILED
                    progressBar.progress = 75
                    instructionTitle.text = "Registration Rejected — Captures Preserved"
                    instructionTitle.setTextColor(Color.parseColor(p.error))
                    instructionSub.text = res.message
                    stagePipelineView.text = "Captured (4/4) [Saved] -> Policy rejection (existing profile intact)"
                    statusBanner.text = res.message
                    statusBanner.setTextColor(Color.parseColor(p.error))
                    guideOverlay.setStatusColor(Color.parseColor("#F59E0B"))
                    retryBtn.visibility = View.VISIBLE
                    retryBtn.text = "Recapture 4/4"
                    primaryActionBtn.visibility = View.VISIBLE
                    primaryActionBtn.text = "Retry Upload"
                    primaryActionBtn.setOnClickListener { performBackendUpload() }
                }
            }
        }
    }

    private fun resetAndRetryCapture() {
        capturedFrames.clear()
        clearPendingFiles()
        preparedEnrollment = null
        bestReferenceBytes = null
        stabilityStreak = 0
        consecutiveMultiFaceFrames = 0
        lastCaptureSavedElapsed = 0L
        stage = RegStage.CAPTURING
        primaryActionBtn.visibility = View.GONE
        retryBtn.visibility = View.VISIBLE
        retryBtn.text = "Retry Capture"
        progressBar.progress = 5
        stagePipelineView.text = "Stage: Capturing (0/4) -> Save -> Upload -> Server ack -> Complete"
        startCamera()
    }

    private fun renderLiveFeedback(
        guidance: String,
        qualityLabel: String,
        ready: Boolean,
        faceCount: Int,
        lapVar: Double,
        w: Int,
        h: Int
    ) {
        uiHandler.post {
            if (stage != RegStage.CAPTURING) return@post
            val p = EverydayTropicalTheme.palette(this)
            cameraDetectorChip.text = "${if (usingFrontCamera) "Front" else "Back"} Camera (${w}x$h) · ML Kit Ready"
            faceCountBadge.text = when (faceCount) {
                0 -> "Faces: 0 Detected"
                1 -> "Faces: 1 (Single)"
                else -> "Faces: $faceCount (Too Many!)"
            }
            faceCountBadge.setTextColor(Color.parseColor(if (faceCount == 1) p.green else p.error))

            qualityBadge.text = "Quality: $qualityLabel"
            qualityBadge.setTextColor(
                Color.parseColor(
                    when {
                        qualityLabel == "Good" -> p.green
                        faceCount > 1 -> p.error
                        else -> p.amber
                    }
                )
            )

            val guideColor = when {
                faceCount != 1 -> Color.parseColor("#EF4444")
                ready -> Color.parseColor("#10B981")
                else -> Color.parseColor("#F59E0B")
            }
            guideOverlay.setStatusColor(guideColor)

            val count = capturedFrames.size
            instructionTitle.text = "Capturing Single Face ($count/$REQUIRED_CAPTURES)"
            instructionTitle.setTextColor(Color.parseColor(if (ready) p.green else p.textPrimary))
            instructionSub.text = "Captured frames saved locally: $count/$REQUIRED_CAPTURES"
            progressBar.progress = 10 + count * 16
            stagePipelineView.text = "Stage: Capturing ($count/$REQUIRED_CAPTURES) -> Save -> Upload -> Server ack"
            statusBanner.text = guidance
            statusBanner.setTextColor(Color.parseColor(if (ready) p.green else if (faceCount != 1) p.error else p.amber))
        }
    }

    private fun bmpBytes(bmp: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
        return out.toByteArray()
    }

    private fun toMirroredBitmap(image: ImageProxy): Bitmap {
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
                val y298 = 298 * max(0, yy)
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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private class FaceOvalGuideView(context: Context) : View(context) {
        private var color = Color.parseColor("#F59E0B")
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 7f
        }

        fun setStatusColor(c: Int) {
            if (color != c) {
                color = c
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val ovalW = w * 0.62f
            val ovalH = h * 0.74f
            val rect = RectF((w - ovalW) / 2f, (h - ovalH) / 2f, (w + ovalW) / 2f, (h + ovalH) / 2f)
            strokePaint.color = color
            canvas.drawOval(rect, strokePaint)
        }
    }
}
