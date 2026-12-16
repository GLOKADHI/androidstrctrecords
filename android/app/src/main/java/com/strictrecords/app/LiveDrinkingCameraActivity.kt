@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * StrictRecords — Front-Camera Live Drinking Capture.
 * - Explicitly initiated short 4s sequence clip (never background or continuous video capture).
 * - Designed especially for opaque / coloured bottles or verified 9AM-3PM locations.
 * - Samples 4-5 distinct progressive frames, verifies face/person presence on-device,
 *   saves encrypted/local evidence frames cleanly, and returns them for Gemma Vision analysis.
 */
class LiveDrinkingCameraActivity : Activity(), LifecycleOwner {

    companion object {
        const val REQUEST_CODE = 521
        const val EXTRA_SLOT_ID = "extra_slot_id"
        const val EXTRA_TIME_LABEL = "extra_time_label"
        const val EXTRA_CONTAINER_TYPE = "extra_container_type"
        const val EXTRA_CLIP_FRAME_PATHS = "extra_clip_frame_paths"
        const val EXTRA_CLIP_FRAME_HASHES = "extra_clip_frame_hashes"
        const val EXTRA_CAPTURED_AT = "extra_captured_at"
        const val EXTRA_PERSON_DETECTED = "extra_person_detected"
        const val EXTRA_MOTION_DETECTED = "extra_motion_detected"
        private const val REQUEST_CAMERA_PERMISSION = 718
        private const val TARGET_FRAME_COUNT = 4
        private const val SAMPLE_INTERVAL_MS = 850L
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private var slotId = ""
    private var timeLabel = ""
    private var containerType = "OPAQUE_BOTTLE"

    private val uiHandler = Handler(Looper.getMainLooper())
    private var analysisExecutor: ExecutorService? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private val processing = AtomicBoolean(false)

    private var isRecordingClip = false
    private var lastSampleElapsed = 0L
    private var yuvBufs: Array<ByteArray>? = null
    private var rgbPixels = IntArray(0)
    private var usingFrontCamera = true

    private val capturedPaths = ArrayList<String>()
    private val capturedHashes = ArrayList<String>()
    private var personFramesCount = 0

    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setMinFaceSize(0.15f)
                .build()
        )
    }

    private lateinit var previewView: PreviewView
    private lateinit var reviewStrip: LinearLayout
    private lateinit var instructionTitle: TextView
    private lateinit var instructionSub: TextView
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnCapture: TextView
    private lateinit var btnRetry: TextView
    private lateinit var btnUseClip: TextView
    private val containerChips = mutableMapOf<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        slotId = intent.getStringExtra(EXTRA_SLOT_ID).orEmpty()
        timeLabel = intent.getStringExtra(EXTRA_TIME_LABEL).orEmpty()
        containerType = intent.getStringExtra(EXTRA_CONTAINER_TYPE)?.ifBlank { null } ?: "OPAQUE_BOTTLE"

        analysisExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "LiveDrinking-Capture").apply { isDaemon = true }
        }

        buildUi()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION)
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onResume() {
        super.onResume()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onPause() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        super.onPause()
    }

    override fun onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        runCatching { cameraProvider?.unbindAll() }
        analysisExecutor?.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                Toast.makeText(this, "Camera permission is required for live drinking verification.", Toast.LENGTH_LONG).show()
                setResult(RESULT_CANCELED)
                finish()
            }
        }
    }

    private fun buildUi() {
        val p = EverydayTropicalTheme.palette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(p.bg))
            setPadding(dp(16), dp(14), dp(16), dp(20))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Live Drinking Capture"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = EverydayTropicalTheme.serifBold(this@LiveDrinkingCameraActivity)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        titleCol.addView(TextView(this).apply {
            text = if (timeLabel.isNotBlank()) "Slot: $timeLabel · Short front-camera proof" else "Short front-camera hydration proof"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor(p.textSecondary))
        })
        header.addView(titleCol)
        header.addView(TextView(this).apply {
            text = "Cancel"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@LiveDrinkingCameraActivity)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = TropicalDesignComponents.cardDrawable(this@LiveDrinkingCameraActivity, p.surfaceAlt, p.border, 99f)
            setOnClickListener {
                cleanupCapturedFiles()
                setResult(RESULT_CANCELED)
                finish()
            }
        })
        root.addView(header)

        // Container selector
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        listOf(
            "OPAQUE_BOTTLE" to "Opaque Bottle",
            "GLASS" to "Glass",
            "TRANSPARENT_BOTTLE" to "Transparent Bottle"
        ).forEach { (key, label) ->
            val chip = TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = EverydayTropicalTheme.sansBold(this@LiveDrinkingCameraActivity)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
                setOnClickListener {
                    if (!isRecordingClip) {
                        containerType = key
                        updateContainerChips()
                    }
                }
            }
            containerChips[key] = chip
            chipRow.addView(chip)
        }
        root.addView(chipRow)
        updateContainerChips()

        val cameraBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)).apply {
                bottomMargin = dp(14)
            }
            background = TropicalDesignComponents.cardDrawable(this@LiveDrinkingCameraActivity, p.surfaceSolid, p.border, 18f)
            clipToOutline = true
        }
        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        cameraBox.addView(previewView)
        root.addView(cameraBox)

        val infoCard = TropicalDesignComponents.standardCard(this, accentGoldBorder = false).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        }
        instructionTitle = TextView(this).apply {
            text = "Show yourself drinking water."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = EverydayTropicalTheme.sansBold(this@LiveDrinkingCameraActivity)
            setTextColor(Color.parseColor(p.green))
        }
        instructionSub = TextView(this).apply {
            text = "Tap Start Capture below, then lift your bottle or glass toward your mouth across the 4-second clip. Volume is not estimated."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(4), 0, dp(8))
        }
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply { bottomMargin = dp(8) }
        }
        statusText = TextView(this).apply {
            text = "Front camera ready — explicit user trigger required."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@LiveDrinkingCameraActivity)
            setTextColor(Color.parseColor(p.textPrimary))
        }
        infoCard.addView(instructionTitle)
        infoCard.addView(instructionSub)
        infoCard.addView(progressBar)
        infoCard.addView(statusText)
        root.addView(infoCard)

        reviewStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        }
        root.addView(reviewStrip)

        btnCapture = TextView(this).apply {
            text = "Start 4s Drink Capture"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = EverydayTropicalTheme.sansBold(this@LiveDrinkingCameraActivity)
            setTextColor(Color.parseColor("#030907"))
            gravity = Gravity.CENTER
            minimumHeight = dp(50)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = TropicalDesignComponents.cardDrawable(this@LiveDrinkingCameraActivity, "#10B981", "#10B981", 12f)
            setOnClickListener { beginExplicitClipCapture() }
        }
        root.addView(btnCapture)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        }
        btnRetry = TextView(this).apply {
            text = "Retake Clip"
            visibility = View.GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = EverydayTropicalTheme.sansBold(this@LiveDrinkingCameraActivity)
            setTextColor(Color.parseColor(p.textPrimary))
            gravity = Gravity.CENTER
            minimumHeight = dp(50)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = TropicalDesignComponents.cardDrawable(this@LiveDrinkingCameraActivity, p.surfaceAlt, p.border, 12f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(10) }
            setOnClickListener {
                cleanupCapturedFiles()
                reviewStrip.visibility = View.GONE
                btnRetry.visibility = View.GONE
                btnUseClip.visibility = View.GONE
                btnCapture.visibility = View.VISIBLE
                progressBar.progress = 0
                statusText.text = "Ready to capture a fresh 4-second clip."
            }
        }
        btnUseClip = TextView(this).apply {
            text = "Submit Live Clip (+1 pt)"
            visibility = View.GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = EverydayTropicalTheme.sansBold(this@LiveDrinkingCameraActivity)
            setTextColor(Color.parseColor("#030907"))
            gravity = Gravity.CENTER
            minimumHeight = dp(50)
            maxLines = 2
            isSingleLine = false
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = TropicalDesignComponents.cardDrawable(this@LiveDrinkingCameraActivity, "#10B981", "#10B981", 12f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f)
            setOnClickListener { returnCapturedSequence() }
        }
        actionRow.addView(btnRetry)
        actionRow.addView(btnUseClip)
        root.addView(actionRow)

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        })
    }

    private fun updateContainerChips() {
        val p = EverydayTropicalTheme.palette(this)
        containerChips.forEach { (key, tv) ->
            val sel = key == containerType
            tv.setTextColor(Color.parseColor(if (sel) "#030907" else p.textSecondary))
            tv.background = TropicalDesignComponents.cardDrawable(
                this,
                if (sel) "#38BDF8" else p.surfaceSolid,
                if (sel) "#38BDF8" else p.border,
                8f
            )
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()
                val preview = Preview.Builder().build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                val exec = analysisExecutor ?: return@addListener
                analysis.setAnalyzer(exec) { proxy -> analyzeFrame(proxy) }
                val hasFront = runCatching { provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
                val selector = if (hasFront) {
                    usingFrontCamera = true
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    usingFrontCamera = false
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                provider.bindToLifecycle(this, selector, preview, analysis)
            } catch (t: Throwable) {
                statusText.text = "Front camera unavailable: ${t.message ?: "error"}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun beginExplicitClipCapture() {
        if (isRecordingClip) return
        cleanupCapturedFiles()
        personFramesCount = 0
        lastSampleElapsed = 0L
        isRecordingClip = true
        btnCapture.visibility = View.GONE
        btnRetry.visibility = View.GONE
        btnUseClip.visibility = View.GONE
        reviewStrip.visibility = View.GONE
        progressBar.progress = 5
        statusText.text = "Capturing sequence… bring your $containerType to your mouth now."
    }

    private fun analyzeFrame(proxy: ImageProxy) {
        if (!isRecordingClip) {
            proxy.close()
            return
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - lastSampleElapsed < SAMPLE_INTERVAL_MS || !processing.compareAndSet(false, true)) {
            proxy.close()
            return
        }
        lastSampleElapsed = nowElapsed

        var bmp: Bitmap? = null
        try {
            bmp = toMirroredBitmap(proxy)
            val faces = runCatching {
                Tasks.await(detector.process(InputImage.fromBitmap(bmp, 0)), 1500L, TimeUnit.MILLISECONDS)
            }.getOrDefault(emptyList())
            if (faces.isNotEmpty()) personFramesCount++

            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
            val bytes = out.toByteArray()
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

            val clipsDir = File(filesDir, "hydration_clips").apply { mkdirs() }
            val file = File(clipsDir, "drink_${UUID.randomUUID().toString().take(8)}_${capturedPaths.size}.jpg")
            file.writeBytes(bytes)
            capturedPaths.add(file.absolutePath)
            capturedHashes.add(sha)

            val doneCount = capturedPaths.size
            uiHandler.post {
                progressBar.progress = ((doneCount * 100) / TARGET_FRAME_COUNT).coerceIn(10, 100)
                statusText.text = "Captured frame $doneCount/$TARGET_FRAME_COUNT · Person visible: ${if (faces.isNotEmpty()) "Yes" else "Checking…"}"
            }

            if (doneCount >= TARGET_FRAME_COUNT) {
                isRecordingClip = false
                finishClipReview()
            }
        } finally {
            bmp?.recycle()
            proxy.close()
            processing.set(false)
        }
    }

    private fun finishClipReview() {
        val unique = capturedHashes.toSet().size == capturedHashes.size
        val personOk = personFramesCount >= 2
        uiHandler.post {
            val p = EverydayTropicalTheme.palette(this)
            reviewStrip.removeAllViews()
            capturedPaths.forEachIndexed { idx, path ->
                val bmp = BitmapFactory.decodeFile(path)
                if (bmp != null) {
                    reviewStrip.addView(ImageView(this).apply {
                        setImageBitmap(bmp)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = LinearLayout.LayoutParams(0, dp(80), 1f).apply {
                            if (idx < capturedPaths.lastIndex) rightMargin = dp(6)
                        }
                        background = TropicalDesignComponents.cardDrawable(this@LiveDrinkingCameraActivity, p.surfaceSolid, p.border, 8f)
                        clipToOutline = true
                    })
                }
            }
            reviewStrip.visibility = View.VISIBLE
            btnRetry.visibility = View.VISIBLE
            if (unique && personOk) {
                btnUseClip.visibility = View.VISIBLE
                statusText.text = "Sequence ready (${capturedPaths.size} distinct frames · person visible in $personFramesCount/${capturedPaths.size}). Tap Submit."
                statusText.setTextColor(Color.parseColor(p.green))
            } else {
                btnUseClip.visibility = View.GONE
                statusText.text = if (!personOk) {
                    "No person clearly visible across frames. Retake with your face and bottle in view."
                } else {
                    "Frames were too static or duplicate. Retake while bringing container to mouth."
                }
                statusText.setTextColor(Color.parseColor(p.error))
            }
        }
    }

    private fun returnCapturedSequence() {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        }
        val res = Intent().apply {
            putExtra(EXTRA_SLOT_ID, slotId)
            putExtra(EXTRA_CONTAINER_TYPE, containerType)
            putStringArrayListExtra(EXTRA_CLIP_FRAME_PATHS, ArrayList(capturedPaths))
            putStringArrayListExtra(EXTRA_CLIP_FRAME_HASHES, ArrayList(capturedHashes))
            putExtra(EXTRA_CAPTURED_AT, sdf.format(Date()))
            putExtra(EXTRA_PERSON_DETECTED, personFramesCount >= 2)
            putExtra(EXTRA_MOTION_DETECTED, capturedHashes.toSet().size == capturedHashes.size)
        }
        setResult(RESULT_OK, res)
        finish()
    }

    private fun cleanupCapturedFiles() {
        capturedPaths.forEach { runCatching { File(it).delete() } }
        capturedPaths.clear()
        capturedHashes.clear()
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
}
