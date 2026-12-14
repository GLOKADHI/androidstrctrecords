@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * StrictRecords — CameraX capture activity for Hourly Water Intake.
 * Handles Photo 1 (BEFORE — WATER FILLED) and Photo 2 (AFTER — EMPTY GLASS).
 */
class HydrationCameraActivity : Activity(), LifecycleOwner {

    companion object {
        const val EXTRA_CAPTURE_STEP = "hydration_capture_step" // "BEFORE" or "AFTER"
        const val EXTRA_SLOT_ID = "hydration_slot_id"
        const val EXTRA_TIME_LABEL = "hydration_time_label"
        const val EXTRA_PHOTO_PATH = "hydration_photo_path"
        const val EXTRA_PHOTO_SHA256 = "hydration_photo_sha256"
        const val EXTRA_CAPTURED_AT = "hydration_captured_at"
        private const val REQUEST_CAMERA_PERMISSION = 612
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private lateinit var previewView: PreviewView
    private lateinit var previewFrame: FrameLayout
    private lateinit var captureButton: Button
    private lateinit var acceptButton: Button
    private lateinit var retakeButton: Button
    private lateinit var flashButton: Button
    private lateinit var switchButton: Button
    private lateinit var headerBanner: LinearLayout
    private lateinit var titleText: TextView
    private lateinit var subText: TextView
    private lateinit var statusText: TextView
    private lateinit var topControls: LinearLayout
    private var previewImage: ImageView? = null

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var facing = CameraSelector.LENS_FACING_BACK
    private var flashEnabled = false

    private var captureStep = "BEFORE"
    private var slotId = ""
    private var timeLabel = ""
    private var capturedFile: File? = null
    private var capturedAtIso = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        captureStep = intent.getStringExtra(EXTRA_CAPTURE_STEP)?.uppercase(Locale.US) ?: "BEFORE"
        slotId = intent.getStringExtra(EXTRA_SLOT_ID).orEmpty()
        timeLabel = intent.getStringExtra(EXTRA_TIME_LABEL).orEmpty()

        buildUi()

        if (checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissions(arrayOf(android.Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION)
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
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA_PERMISSION && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            Toast.makeText(this, "Camera permission is required for water intake proof.", Toast.LENGTH_LONG).show()
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun pillBg(hex: String, radiusDp: Int = 12, strokeHex: String? = null) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.parseColor(hex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
        }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#071B13"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Top Header
        headerBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(14))
            setBackgroundColor(Color.parseColor("#102B20"))
        }

        val stepBadge = if (captureStep == "BEFORE") "Photo 1 of 2 — Before" else "Photo 2 of 2 — After"
        titleText = TextView(this).apply {
            text = if (captureStep == "BEFORE") "💧 $stepBadge: Water-Filled Glass" else "💧 $stepBadge: Empty Glass"
            setTextColor(Color.parseColor(if (captureStep == "BEFORE") "#A6D69A" else "#D4B56B"))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
        }
        headerBanner.addView(titleText)

        subText = TextView(this).apply {
            text = if (captureStep == "BEFORE")
                "Point camera at the glass filled with water. Ensure water level is clearly visible."
            else
                "Point camera at the same glass after drinking. Ensure empty state is clearly visible."
            setTextColor(Color.parseColor("#B5C8B9"))
            textSize = 14f
            setPadding(0, dp(4), 0, 0)
        }
        headerBanner.addView(subText)
        root.addView(headerBanner)

        // Camera Preview Frame
        previewFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        previewFrame.addView(previewView)

        // Captured Preview Image (shown upon capture)
        previewImage = ImageView(this).apply {
            contentDescription = "Captured water intake photo preview"
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        previewFrame.addView(previewImage)

        // Flash & Camera Flip buttons overlay
        topControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(dp(16), dp(16), dp(16), 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        flashButton = Button(this).apply {
            text = "⚡ Flash Off"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.parseColor("#F1F0E7"))
            minimumHeight = dp(48)
            background = pillBg("#D9102B20", 24, "#2E5A42")
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { toggleFlash() }
        }
        topControls.addView(flashButton)

        switchButton = Button(this).apply {
            text = "🔄 Flip"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.parseColor("#F1F0E7"))
            minimumHeight = dp(48)
            background = pillBg("#D9102B20", 24, "#2E5A42")
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { toggleFacing() }
        }
        val lpSwitch = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(10) }
        topControls.addView(switchButton, lpSwitch)

        previewFrame.addView(topControls)
        root.addView(previewFrame)

        // Bottom Controls
        val bottomControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(24))
            setBackgroundColor(Color.parseColor("#102B20"))
        }

        statusText = TextView(this).apply {
            text = "Ready to capture $captureStep photo"
            setTextColor(Color.parseColor("#F1F0E7"))
            textSize = 14.5f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        }
        bottomControls.addView(statusText)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        captureButton = Button(this).apply {
            text = "📸 Take Photo"
            isAllCaps = false
            setTextColor(Color.parseColor("#071B13"))
            background = pillBg("#A6D69A", 14, "#A6D69A")
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            minimumHeight = dp(48)
            setPadding(dp(24), dp(12), dp(24), dp(12))
            setOnClickListener { takePhoto() }
        }
        btnRow.addView(captureButton)

        retakeButton = Button(this).apply {
            text = "↺ Retake"
            isAllCaps = false
            setTextColor(Color.parseColor("#F1F0E7"))
            background = pillBg("#244735", 14, "#2E5A42")
            textSize = 15f
            minimumHeight = dp(48)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            visibility = View.GONE
            setOnClickListener { resetPreview() }
        }
        btnRow.addView(retakeButton)

        acceptButton = Button(this).apply {
            text = "✓ Accept Photo"
            isAllCaps = false
            setTextColor(Color.parseColor("#071B13"))
            background = pillBg("#A6D69A", 14, "#A6D69A")
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            minimumHeight = dp(48)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            visibility = View.GONE
            setOnClickListener { acceptCapturedPhoto() }
        }
        val lpAccept = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(12) }
        btnRow.addView(acceptButton, lpAccept)

        bottomControls.addView(btnRow)
        root.addView(bottomControls)

        setContentView(root)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                bindCamera()
            } catch (e: Exception) {
                Toast.makeText(this, "Failed to start camera: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }
        imageCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setJpegQuality(85)
            .build()
        val selector = CameraSelector.Builder().requireLensFacing(facing).build()

        try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, imageCapture)
            updateFlash()
        } catch (e: Exception) {
            Toast.makeText(this, "Camera binding error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleFlash() {
        flashEnabled = !flashEnabled
        flashButton.text = if (flashEnabled) "⚡ Flash On" else "⚡ Flash Off"
        updateFlash()
    }

    private fun updateFlash() {
        camera?.cameraControl?.enableTorch(flashEnabled)
    }

    private fun toggleFacing() {
        facing = if (facing == CameraSelector.LENS_FACING_BACK)
            CameraSelector.LENS_FACING_FRONT
        else
            CameraSelector.LENS_FACING_BACK
        switchButton.text = if (facing == CameraSelector.LENS_FACING_BACK) "🔄 Back" else "🔄 Front"
        bindCamera()
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val capturesDir = File(filesDir, "hydration_captures")
        if (!capturesDir.exists()) capturesDir.mkdirs()

        val ts = System.currentTimeMillis()
        val file = File(capturesDir, "hydration_${captureStep.lowercase()}_$ts.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(file).build()

        captureButton.isEnabled = false
        statusText.text = "Capturing image..."

        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    capturedFile = file
                    val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                    sdf.timeZone = TimeZone.getTimeZone("UTC")
                    capturedAtIso = sdf.format(Date(ts))

                    showCapturedPreview(file)
                }

                override fun onError(exception: ImageCaptureException) {
                    captureButton.isEnabled = true
                    statusText.text = "Capture failed: ${exception.message}"
                    Toast.makeText(this@HydrationCameraActivity, "Capture failed", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun showCapturedPreview(file: File) {
        try {
            cameraProvider?.unbindAll()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                resetPreview()
                statusText.text = "The captured image was empty. Please retake it."
                return
            }
            var sampleSize = 1
            while (bounds.outWidth / (sampleSize * 2) >= 1080 && bounds.outHeight / (sampleSize * 2) >= 1920) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            if (bitmap == null) {
                resetPreview()
                statusText.text = "Could not preview the photo. Please retake it."
                return
            }

            previewImage?.setImageBitmap(bitmap)
            previewFrame.removeAllViews()
            previewFrame.addView(previewImage, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
            previewFrame.addView(topControls)

            captureButton.visibility = View.GONE
            retakeButton.visibility = View.VISIBLE
            acceptButton.visibility = View.VISIBLE
            switchButton.isEnabled = false
            flashButton.isEnabled = false

            val sizeKb = file.length() / 1024
            statusText.text = "Photo captured ($sizeKb KB). Verify image clarity."
        } catch (_: Throwable) {
            resetPreview()
        }
    }

    private fun resetPreview() {
        capturedFile?.delete()
        capturedFile = null
        capturedAtIso = ""

        previewImage?.setImageBitmap(null)
        previewFrame.removeAllViews()
        previewFrame.addView(previewView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        previewFrame.addView(topControls)

        captureButton.visibility = View.VISIBLE
        captureButton.isEnabled = true
        retakeButton.visibility = View.GONE
        acceptButton.visibility = View.GONE
        switchButton.isEnabled = true
        flashButton.isEnabled = true

        statusText.text = "Ready to capture $captureStep photo"
        startCamera()
    }

    private fun acceptCapturedPhoto() {
        val file = capturedFile ?: return
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buf = ByteArray(8192)
            var read: Int
            while (stream.read(buf).also { read = it } != -1) {
                digest.update(buf, 0, read)
            }
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }

        // Immediately persist to draft storage
        HydrationManager.saveDraftPhoto(
            this,
            captureStep,
            slotId,
            file.absolutePath,
            sha256,
            capturedAtIso
        )

        val resultIntent = Intent().apply {
            putExtra(EXTRA_CAPTURE_STEP, captureStep)
            putExtra(EXTRA_SLOT_ID, slotId)
            putExtra(EXTRA_PHOTO_PATH, file.absolutePath)
            putExtra(EXTRA_PHOTO_SHA256, sha256)
            putExtra(EXTRA_CAPTURED_AT, capturedAtIso)
        }
        setResult(RESULT_OK, resultIntent)
        NavigationTransitions.finishWithTransition(this)
    }
}
