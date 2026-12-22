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
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale

/** A real CameraX preview and capture flow for one selected dish/view. */
class DietDishCameraActivity : Activity(), LifecycleOwner {
    companion object {
        const val EXTRA_DISH_ID = "diet_camera_dish_id"
        const val EXTRA_VIEW_ANGLE = "diet_camera_view_angle"
        const val EXTRA_PHOTO_PATH = "diet_camera_photo_path"
        const val EXTRA_PHOTO_SHA256 = "diet_camera_photo_sha256"
        const val EXTRA_CAPTURED_AT = "diet_camera_captured_at"
        const val EXTRA_RESULT_DISH_ID = "diet_camera_result_dish_id"
        const val EXTRA_RESULT_VIEW_ANGLE = "diet_camera_result_view_angle"
        private const val REQUEST_CAMERA_PERMISSION = 611
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private lateinit var previewView: PreviewView
    private lateinit var previewFrame: FrameLayout
    private lateinit var captureButton: Button
    private lateinit var acceptButton: Button
    private lateinit var flashButton: Button
    private lateinit var switchButton: Button
    private lateinit var statusText: TextView
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var frameAnalysis: ImageAnalysis? = null
    private var camera: Camera? = null
    private var hasValidCameraFrame = false
    private var facing = CameraSelector.LENS_FACING_BACK
    private var flashEnabled = false
    private var capturedFile: File? = null
    private var capturedAtMs = 0L
    private var dishId = ""
    private var viewAngle = ""
    private var previewImage: ImageView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        dishId = intent.getStringExtra(EXTRA_DISH_ID).orEmpty()
        viewAngle = intent.getStringExtra(EXTRA_VIEW_ANGLE).orEmpty()
        if (dishId.isBlank() || viewAngle !in setOf("TOP_VIEW", "SIDE_VIEW", "TOP_SIDE_VIEW", "INTERMEDIATE_VIEW")) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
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
        if (capturedFile == null &&
            camera == null &&
            checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        }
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
        frameAnalysis?.clearAnalyzer()
        cameraProvider?.unbindAll()
        super.onDestroy()
    }

    private fun buildUi() {
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val title = TextView(this).apply {
            text = "FOOD PHOTO · ${viewAngle.replace('_', ' ')}"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        root.addView(TextView(this).apply {
            text = "Dish ID: ${dishId.take(12)}"
            textSize = 11f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }, LinearLayout.LayoutParams(-1, -2))

        previewFrame = FrameLayout(this).apply { setBackgroundColor(Color.rgb(20, 24, 28)) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        previewFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        root.addView(previewFrame, LinearLayout.LayoutParams(-1, 0, 1f))

        statusText = TextView(this).apply {
            text = "Center the dish and capture the requested angle."
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        root.addView(statusText, LinearLayout.LayoutParams(-1, -2))

        val tools = LinearLayout(this).apply { gravity = Gravity.CENTER }
        switchButton = Button(this).apply {
            text = "Switch camera"
            setOnClickListener {
                facing = if (facing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                flashEnabled = false
                startCamera()
            }
        }
        flashButton = Button(this).apply {
            text = "Flash off"
            setOnClickListener { toggleFlash() }
        }
        tools.addView(switchButton, LinearLayout.LayoutParams(0, -2, 1f))
        tools.addView(flashButton, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(tools, LinearLayout.LayoutParams(-1, -2))

        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER }
        captureButton = Button(this).apply {
            text = "Capture photo"
            isEnabled = false
            setOnClickListener { if (capturedFile == null) capturePhoto() else retake() }
        }
        acceptButton = Button(this).apply {
            text = "Accept"
            visibility = View.GONE
            setOnClickListener { acceptCapture() }
        }
        actions.addView(captureButton, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(acceptButton, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun startCamera() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        hasValidCameraFrame = false
        captureButton.isEnabled = false
        statusText.text = "Waiting for live camera frame…"
        val future = ProcessCameraProvider.getInstance(applicationContext)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val selector = CameraSelector.Builder().requireLensFacing(facing).build()
                if (!provider.hasCamera(selector)) {
                    if (facing == CameraSelector.LENS_FACING_FRONT) {
                        facing = CameraSelector.LENS_FACING_BACK
                        startCamera()
                    } else {
                        statusText.text = "No compatible camera is available on this device."
                    }
                    return@addListener
                }
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(95)
                    .setFlashMode(if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                    .build()
                frameAnalysis?.clearAnalyzer()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { useCase ->
                        useCase.setAnalyzer(ContextCompat.getMainExecutor(this)) { imageProxy ->
                            val isValid = imageProxy.width > 0 &&
                                imageProxy.height > 0 &&
                                imageProxy.imageInfo.timestamp > 0L
                            imageProxy.close()
                            if (isValid && !hasValidCameraFrame && capturedFile == null) {
                                hasValidCameraFrame = true
                                captureButton.isEnabled = true
                                statusText.text = "Live preview ready · ${viewAngle.replace('_', ' ')}"
                            }
                        }
                    }
                frameAnalysis = analysis
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, selector, preview, imageCapture, analysis)
                updateFlashButton()
            } catch (e: Exception) {
                camera = null
                hasValidCameraFrame = false
                captureButton.isEnabled = false
                statusText.text = "Camera could not start: ${e.message ?: e.javaClass.simpleName}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggleFlash() {
        val activeCamera = camera ?: return
        if (!activeCamera.cameraInfo.hasFlashUnit()) {
            Toast.makeText(this, "Flash is not available on this camera.", Toast.LENGTH_SHORT).show()
            return
        }
        flashEnabled = !flashEnabled
        activeCamera.cameraControl.enableTorch(flashEnabled)
        imageCapture?.flashMode = if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        updateFlashButton()
    }

    private fun updateFlashButton() {
        val supported = camera?.cameraInfo?.hasFlashUnit() == true && facing == CameraSelector.LENS_FACING_BACK
        flashButton.isEnabled = supported
        flashButton.text = if (!supported) "No flash" else if (flashEnabled) "Flash on" else "Flash off"
    }

    private fun capturePhoto() {
        val capture = imageCapture ?: run {
            Toast.makeText(this, "Camera is still starting.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!hasValidCameraFrame) {
            Toast.makeText(this, "Waiting for first valid camera frame…", Toast.LENGTH_SHORT).show()
            return
        }
        val directory = File(filesDir, "diet_photos").apply { mkdirs() }
        val file = File(directory, "${safeFilePart(dishId)}_${viewAngle.lowercase(Locale.US)}_${System.currentTimeMillis()}.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        captureButton.isEnabled = false
        statusText.text = "Capturing original photo…"
        capture.takePicture(options, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                if (file.exists() && file.length() >= 1024L) {
                    BitmapFactory.decodeFile(file.absolutePath, bounds)
                }
                if (!file.exists() || file.length() < 1024L || bounds.outWidth < 160 || bounds.outHeight < 160) {
                    file.delete()
                    captureButton.isEnabled = hasValidCameraFrame
                    statusText.text = "The captured image was empty or invalid. Please try again."
                    return
                }
                capturedFile = file
                capturedAtMs = System.currentTimeMillis()
                previewProvider()?.unbindAll()
                statusText.text = "Loading preview…"
                ImageDecodeOptimizer.loadFileThumbnailAsync(file, reqWidth = 1080, reqHeight = 1080) { bitmap ->
                    if (isFinishing || isDestroyed) return@loadFileThumbnailAsync
                    if (capturedFile?.absolutePath != file.absolutePath) return@loadFileThumbnailAsync
                    if (bitmap == null) {
                        retake()
                        statusText.text = "Could not preview the photo. Please retake it."
                        return@loadFileThumbnailAsync
                    }
                    previewImage = ImageView(this@DietDishCameraActivity).apply {
                        setImageBitmap(bitmap)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setBackgroundColor(Color.BLACK)
                    }
                    previewFrame.removeAllViews()
                    previewFrame.addView(previewImage, FrameLayout.LayoutParams(-1, -1))
                    captureButton.text = "Retake"
                    captureButton.isEnabled = true
                    acceptButton.visibility = View.VISIBLE
                    switchButton.isEnabled = false
                    flashButton.isEnabled = false
                    statusText.text = "Review the original image. Retake or accept this view."
                }
            }

            override fun onError(exception: ImageCaptureException) {
                captureButton.isEnabled = true
                statusText.text = "Photo capture failed: ${exception.message ?: "CameraX error"}"
            }
        })
    }

    private fun retake() {
        capturedFile?.delete()
        capturedFile = null
        capturedAtMs = 0L
        hasValidCameraFrame = false
        previewImage = null
        acceptButton.visibility = View.GONE
        captureButton.text = "Capture photo"
        captureButton.isEnabled = false
        switchButton.isEnabled = true
        previewFrame.removeAllViews()
        previewFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        startCamera()
    }

    private fun acceptCapture() {
        val file = capturedFile?.takeIf { it.isFile && it.length() > 0L } ?: return
        try {
            val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
            val metadata = JSONObject().apply {
                put("dish_id", dishId)
                put("view_angle", viewAngle)
                put("captured_at_epoch_ms", capturedAtMs)
                put("sha256", digest)
                put("original_path", file.absolutePath)
            }
            FileOutputStream(File(file.parentFile, file.nameWithoutExtension + ".json")).use {
                it.write(metadata.toString(2).toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            setResult(RESULT_OK, Intent().apply {
                putExtra(EXTRA_PHOTO_PATH, file.absolutePath)
                putExtra(EXTRA_PHOTO_SHA256, digest)
                putExtra(EXTRA_CAPTURED_AT, capturedAtMs)
                putExtra(EXTRA_RESULT_DISH_ID, dishId)
                putExtra(EXTRA_RESULT_VIEW_ANGLE, viewAngle)
            })
            finish()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not retain photo metadata: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun previewProvider(): ProcessCameraProvider? = cameraProvider

    private fun safeFilePart(value: String): String = value.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA_PERMISSION && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else if (requestCode == REQUEST_CAMERA_PERMISSION) {
            Toast.makeText(this, "Camera permission is required to capture a food photo.", Toast.LENGTH_LONG).show()
            finish()
        }
    }
}
