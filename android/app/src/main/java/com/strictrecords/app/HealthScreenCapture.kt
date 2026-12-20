@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Genuine Android MediaProjection external display capture system.
 * Allows capturing ANY foreground application (Mi Fitness, Sweatcoin, Google Fit, etc.)
 * by capturing the ENTIRE display on user demand through a floating toolbar or notification action.
 */
class HealthScreenCaptureActivity : Activity() {

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            // Explain to the user about selecting Entire Screen
            Toast.makeText(this, "Select 'Entire screen' to allow capturing Mi Fitness and Sweatcoin.", Toast.LENGTH_LONG).show()
            startActivityForResult(manager.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION)
        }
    }

    @Deprecated("Legacy activity result API used by current architecture")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == REQ_MEDIA_PROJECTION && result == RESULT_OK && data != null) {
            val db = StrictRecordsLocalDb.getInstance(applicationContext)

            val serviceIntent = Intent(this, HealthScreenCaptureService::class.java).apply {
                putExtra(HealthScreenCaptureService.EXTRA_RESULT_CODE, result)
                putExtra(HealthScreenCaptureService.EXTRA_CONSENT_DATA, data)
            }

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }
                // Also trigger floating toolbar if overlay permission granted
                FloatingHealthAssistantController.show(applicationContext, db)
            } catch (e: Exception) {
                Log.e("HealthScreenCapture", "Failed to start capture service: ${e.message}", e)
                Toast.makeText(this, "Screen capture service could not start: ${e.message}", Toast.LENGTH_LONG).show()
            }
        } else {
            Toast.makeText(this, "Screen capture permission was not granted.", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    companion object {
        private const val REQ_MEDIA_PROJECTION = 830
    }
}

class HealthScreenCaptureService : Service() {

    companion object {
        const val TAG = "HealthScreenCapture"
        const val CHANNEL_ID = "health_external_capture"
        const val NOTIFICATION_ID = 8304

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_CONSENT_DATA = "capture_consent"
        const val EXTRA_CAPTURE_FILE = "HEALTH_CAPTURE_FILE"
        const val EXTRA_CAPTURE = "HEALTH_CAPTURE_FILE"

        const val ACTION_CAPTURE = "com.strictrecords.app.ACTION_CAPTURE_EXTERNAL_SCREEN"
        const val ACTION_STOP = "com.strictrecords.app.ACTION_STOP_EXTERNAL_CAPTURE"

        @Volatile
        var activeInstance: HealthScreenCaptureService? = null
            private set

        private val BUFFER_RETRY_DELAYS_MS = longArrayOf(0L, 80L, 120L, 160L, 220L)
        private const val CACHED_FRAME_MAX_AGE_MS = 2500L

        internal fun persistHealthBitmap(
            context: Context,
            cleanBitmap: Bitmap,
            fgPackage: String,
            sourceTrigger: String
        ): Triple<File, String, String> {
            val registeredApp = HealthNavigationPolicy.RegisteredHealthApp.fromPackage(fgPackage)
            val sourceIdentifier = when (registeredApp) {
                HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS -> "EXTERNAL_DISPLAY_MI_FITNESS"
                HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN -> "EXTERNAL_DISPLAY_SWEATCOIN"
                else -> "EXTERNAL_DISPLAY_OTHER"
            }
            val profileId = when (registeredApp) {
                HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS -> HealthEvidenceNavigationStateMachine.PROFILE_MIFITNESS
                HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN -> HealthEvidenceNavigationStateMachine.PROFILE_SWEATCOIN
                else -> "GENERIC_NAV_V1"
            }

            val maxEdge = maxOf(cleanBitmap.width, cleanBitmap.height)
            val encodedBitmap = if (maxEdge > 1440) {
                val scale = 1440f / maxEdge.toFloat()
                val targetW = (cleanBitmap.width * scale).toInt().coerceAtLeast(1)
                val targetH = (cleanBitmap.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(cleanBitmap, targetW, targetH, true)
            } else {
                cleanBitmap
            }

            val dir = File(context.filesDir, "health_captures").apply { mkdirs() }
            val filename = "health_${sourceIdentifier.lowercase()}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.webp"
            val file = File(dir, filename)

            try {
                file.outputStream().use { fos ->
                    val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                    encodedBitmap.compress(fmt, 85, fos)
                    fos.fd.sync()
                }
            } finally {
                if (encodedBitmap !== cleanBitmap) {
                    encodedBitmap.recycle()
                }
            }

            val sha256 = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }

            val nowMs = System.currentTimeMillis()
            val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val appKey = when (registeredApp) {
                HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS -> "MI_FITNESS"
                HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN -> "SWEATCOIN"
                else -> "OTHER"
            }
            val inferredCategory = HealthCaptureUploadManager.inferCategoryFromTrigger(appKey, sourceTrigger)

            val meta = JSONObject().apply {
                put("capture_id", "cap_$nowMs")
                put("source_app", sourceIdentifier)
                put("app_key", appKey)
                put("navigation_profile", profileId)
                put("foreground_package", fgPackage)
                put("section_category", inferredCategory ?: "")
                if (!inferredCategory.isNullOrBlank()) {
                    put("category", inferredCategory)
                }
                put("file_path", file.absolutePath)
                put("storage_directory", dir.absolutePath)
                put("captured_at_epoch_ms", nowMs)
                put("captured_at_iso", isoFmt.format(Date(nowMs)))
                put("width", cleanBitmap.width)
                put("height", cleanBitmap.height)
                put("file_size_bytes", file.length())
                put("sha256", sha256)
                put("trigger", sourceTrigger)
                put("lifecycle_state", "CAPTURED")
                put("uploaded", false)
                put("backend_ack_received", false)
                put("analyzed", false)
                put("synchronized", false)
            }
            File(dir, "${file.nameWithoutExtension}.json").writeText(meta.toString(2))
            return Triple(file, sha256, sourceIdentifier)
        }
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val thread = HandlerThread("HealthScreenCaptureThread")
    private lateinit var handler: Handler
    private var captureCount = 0
    @Volatile
    private var isCapturingFrame = false
    @Volatile
    private var captureStartedAtMs = 0L
    private val cachedFrameLock = Any()
    private var cachedBitmap: Bitmap? = null
    private var cachedBitmapAtMs: Long = 0L

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_CAPTURE -> {
                    captureCurrentFrame("NOTIFICATION_ACTION")
                }
                ACTION_STOP -> {
                    stopSelf()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        thread.start()
        handler = Handler(thread.looper)

        val filter = IntentFilter().apply {
            addAction(ACTION_CAPTURE)
            addAction(ACTION_STOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(actionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(actionReceiver, filter)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (projection != null) {
            // Already running; if intent is asking for capture
            if (intent?.action == ACTION_CAPTURE) {
                captureCurrentFrame("INTENT_START")
            }
            return START_STICKY
        }

        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                CHANNEL_ID,
                "Health Eye External Screen Capture",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active while capturing external health app screens"
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(chan)
        }

        val note = buildNotification("Capture Active: $captureCount screens saved", "Open Mi Fitness or Sweatcoin and tap 'Capture Screen'")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, note)
        }

        try {
            val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: Activity.RESULT_CANCELED
            @Suppress("DEPRECATION")
            val consent = intent?.getParcelableExtra<Intent>(EXTRA_CONSENT_DATA)

            if (resultCode != Activity.RESULT_OK || consent == null) {
                Log.e(TAG, "Invalid consent or resultCode in onStartCommand")
                stopSelf()
                return START_NOT_STICKY
            }

            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val capture = manager.getMediaProjection(resultCode, consent) ?: run { Log.e(TAG, "getMediaProjection returned null"); stopSelf(); return START_NOT_STICKY }
            projection = capture

            capture.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "MediaProjection stopped by system")
                    stopSelf()
                }
            }, handler)

            val metrics = resources.displayMetrics
            val width = metrics.widthPixels.coerceAtLeast(1)
            val height = metrics.heightPixels.coerceAtLeast(1)

            val images = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
            images.setOnImageAvailableListener({ r ->
                cacheLatestImageFromReader(r)
            }, handler)
            reader = images

            display = capture.createVirtualDisplay(
                "HealthEyeExternalDisplay",
                width,
                height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                images.surface,
                null,
                handler
            )

            Log.i(TAG, "MediaProjection and VirtualDisplay successfully initialized ($width x $height)")
            IndependentHeartbeatManager.updateScreenSharingState(enabled = true)
            Toast.makeText(this, "Health Eye capture ready! Switch to your health app.", Toast.LENGTH_SHORT).show()

        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize MediaProjection: ${e.message}", e)
            stopSelf()
        }

        return START_STICKY
    }

    private fun extractCleanBitmap(image: android.media.Image): Bitmap {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width

        val bitmap = Bitmap.createBitmap(
            image.width + rowPadding / pixelStride,
            image.height,
            Bitmap.Config.ARGB_8888
        )
        bitmap.copyPixelsFromBuffer(plane.buffer)
        val cleanBitmap = Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
        if (cleanBitmap !== bitmap) {
            bitmap.recycle()
        }
        return cleanBitmap
    }

    private fun isLikelyBlankFrame(bitmap: Bitmap): Boolean {
        if (bitmap.width <= 100 || bitmap.height <= 100) return false
        val stepW = (bitmap.width / 10).coerceAtLeast(1)
        val stepH = (bitmap.height / 10).coerceAtLeast(1)
        var nonBlackCount = 0
        var sumLuma = 0.0
        var sumLumaSq = 0.0
        val total = 100.0
        for (x in 0 until 10) {
            for (y in 0 until 10) {
                val pixel = bitmap.getPixel(x * stepW, y * stepH)
                val r = android.graphics.Color.red(pixel)
                val g = android.graphics.Color.green(pixel)
                val b = android.graphics.Color.blue(pixel)
                val luma = 0.299 * r + 0.587 * g + 0.114 * b
                sumLuma += luma
                sumLumaSq += luma * luma
                if (luma > 8.0) {
                    nonBlackCount++
                }
            }
        }
        if (nonBlackCount == 0) return true
        val mean = sumLuma / total
        val variance = (sumLumaSq / total) - (mean * mean)
        // Reject near-black or uniform solid-color splash/loading frames
        return (mean < 10.0) || (variance < 6.0)
    }

    private fun cacheLatestImageFromReader(r: ImageReader) {
        if (isCapturingFrame) return
        try {
            val img = r.acquireLatestImage() ?: return
            img.use { image ->
                val bmp = extractCleanBitmap(image)
                synchronized(cachedFrameLock) {
                    cachedBitmap?.recycle()
                    cachedBitmap = bmp
                    cachedBitmapAtMs = System.currentTimeMillis()
                }
            }
        } catch (_: Exception) {}
    }

    /**
     * Captures the current display frame from the ImageReader buffer, retrying briefly on
     * static screens and falling back to a fresh cached surface frame when available.
     * Never drops [onSaved].
     */
    fun captureCurrentFrame(sourceTrigger: String = "MANUAL", onSaved: ((File?, String?, String?) -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (isCapturingFrame) {
            if (now - captureStartedAtMs < 4000L) {
                // Retry once after short delay instead of dropping callback
                handler.postDelayed({
                    if (!isCapturingFrame) {
                        captureCurrentFrame(sourceTrigger, onSaved)
                    } else {
                        onSaved?.invoke(null, null, "Capture already in progress")
                    }
                }, 260L)
                return
            }
            Log.w(TAG, "Recovering stale isCapturingFrame lock after ${now - captureStartedAtMs}ms")
            isCapturingFrame = false
        }

        isCapturingFrame = true
        captureStartedAtMs = now
        attemptAcquireAndPersist(attempt = 0, sourceTrigger = sourceTrigger, onSaved = onSaved)
    }

    private fun attemptAcquireAndPersist(
        attempt: Int,
        sourceTrigger: String,
        onSaved: ((File?, String?, String?) -> Unit)?
    ) {
        handler.post {
            val images = reader
            if (images == null) {
                isCapturingFrame = false
                onSaved?.invoke(null, null, "ImageReader unavailable")
                return@post
            }

            try {
                val image = images.acquireLatestImage()
                var cleanBitmap: Bitmap? = null
                if (image != null) {
                    image.use { img ->
                        cleanBitmap = extractCleanBitmap(img)
                    }
                } else {
                    if (attempt + 1 < BUFFER_RETRY_DELAYS_MS.size) {
                        val nextDelay = BUFFER_RETRY_DELAYS_MS[attempt + 1]
                        handler.postDelayed({
                            attemptAcquireAndPersist(attempt + 1, sourceTrigger, onSaved)
                        }, nextDelay)
                        return@post
                    }
                    // Final fallback: consume latest cached surface frame if recent (static UI screen)
                    synchronized(cachedFrameLock) {
                        val age = System.currentTimeMillis() - cachedBitmapAtMs
                        val cached = cachedBitmap
                        if (cached != null && !cached.isRecycled && age in 0L..CACHED_FRAME_MAX_AGE_MS) {
                            cleanBitmap = cached.copy(Bitmap.Config.ARGB_8888, false)
                            Log.i(TAG, "Using recent cached surface frame (${age}ms old) for static screen")
                        }
                    }
                }

                val readyBitmap = cleanBitmap
                if (readyBitmap == null) {
                    isCapturingFrame = false
                    Handler(mainLooper).post {
                        Toast.makeText(this, "Screen buffer not ready. Please try again.", Toast.LENGTH_SHORT).show()
                    }
                    onSaved?.invoke(null, null, "Buffer empty")
                    return@post
                }

                try {
                    if (isLikelyBlankFrame(readyBitmap)) {
                        Log.w(TAG, "Captured frame rejected: black/blank/uniform loading screen (trigger=$sourceTrigger)")
                        if (!sourceTrigger.equals("MANUAL", ignoreCase = true)) {
                            readyBitmap.recycle()
                            isCapturingFrame = false
                            onSaved?.invoke(null, null, "BLANK_OR_BLACK_FRAME: Rejected black or uniform loading screen")
                            return@post
                        }
                        Handler(mainLooper).post {
                            Toast.makeText(this, "Warning: frame appears blank or restricted", Toast.LENGTH_SHORT).show()
                        }
                    }

                    val fgPackage = FloatingHealthAssistantController.getForegroundAppPackage(this)
                    val (file, sha256, sourceIdentifier) = persistHealthBitmap(
                        context = this,
                        cleanBitmap = readyBitmap,
                        fgPackage = fgPackage,
                        sourceTrigger = sourceTrigger
                    )
                    // Keep latest captured copy in cache for immediate consecutive capture on static screens
                    synchronized(cachedFrameLock) {
                        cachedBitmap?.recycle()
                        cachedBitmap = readyBitmap.copy(Bitmap.Config.ARGB_8888, false)
                        cachedBitmapAtMs = System.currentTimeMillis()
                    }

                    IndependentHeartbeatManager.recordFrameProduced()
                    captureCount++

                    val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIFICATION_ID, buildNotification(
                        "Health Eye: $captureCount screens saved",
                        "Last: ${sourceIdentifier.replace("EXTERNAL_DISPLAY_", "")} ($fgPackage)"
                    ))

                    Handler(mainLooper).post {
                        FloatingHealthAssistantController.updateCaptureCount(captureCount)
                        Toast.makeText(this, "✓ Captured $sourceIdentifier! ($captureCount total)", Toast.LENGTH_SHORT).show()
                    }

                    isCapturingFrame = false
                    onSaved?.invoke(file, sha256, null)
                } finally {
                    if (!readyBitmap.isRecycled) {
                        readyBitmap.recycle()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error capturing frame: ${e.message}", e)
                isCapturingFrame = false
                Handler(mainLooper).post {
                    Toast.makeText(this, "Capture error: ${e.message}", Toast.LENGTH_SHORT).show()
                }
                onSaved?.invoke(null, null, e.message)
            }
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        val captureIntent = Intent(ACTION_CAPTURE)
        val capturePi = PendingIntent.getBroadcast(
            this,
            911,
            captureIntent,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(ACTION_STOP)
        val stopPi = PendingIntent.getBroadcast(
            this,
            912,
            stopIntent,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        )

        val reviewIntent = Intent(this, MainActivity::class.java).apply {
            putExtra("NAVIGATE_TO", "HEALTH_MAINTENANCE")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val reviewPi = PendingIntent.getActivity(
            this,
            913,
            reviewIntent,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder.setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(reviewPi)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_camera, "📸 CAPTURE CURRENT SCREEN", capturePi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "⏹ STOP CAPTURE", stopPi)
            .build()
    }

    override fun onDestroy() {
        activeInstance = null
        try {
            unregisterReceiver(actionReceiver)
        } catch (_: Exception) {}

        FloatingHealthAssistantController.hide()

        handler.removeCallbacksAndMessages(null)
        synchronized(cachedFrameLock) {
            cachedBitmap?.recycle()
            cachedBitmap = null
        }
        display?.release()
        reader?.close()
        projection?.stop()
        IndependentHeartbeatManager.updateScreenSharingState(enabled = false, intentionalStop = true)
        thread.quitSafely()
        super.onDestroy()
        Log.i(TAG, "HealthScreenCaptureService destroyed. Captured $captureCount images total.")
    }
}
