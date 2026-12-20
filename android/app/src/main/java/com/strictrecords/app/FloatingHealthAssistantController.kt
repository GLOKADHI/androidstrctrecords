@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Draggable Floating Health Eye Toolbar.
 * Stays visible over registered external applications (Mi Fitness & Sweatcoin).
 *
 * Implements:
 * - Two-App Registry: Exclusively supports Mi Fitness & Sweatcoin. No generic app selector.
 * - Robot-eye icon (drags & minimizes on tap)
 * - "📸 CAPTURE" action button (manual screen grab)
 * - "⚡ AUTO-NAV" action button (runs deterministic navigation + Gemma visual recovery)
 * - Live captured count badge
 * - Minimize / Expand toggle
 * - Stop / Hide capture action
 * - Frame-hiding sequence: hides toolbar during frame acquisition so it does not appear in screenshot.
 */
object FloatingHealthAssistantController {

    private const val TAG = "FloatingHealthAssistant"
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var floatingView: View? = null
    @Volatile
    private var windowManager: WindowManager? = null

    private var currentCount = 0
    private var isMinimized = false

    private lateinit var counterBadge: TextView
    private lateinit var captureButton: TextView
    private lateinit var autoNavButton: TextView
    private lateinit var expandedContent: LinearLayout

    fun isShowing(): Boolean = floatingView != null

    fun updateCaptureCount(count: Int) {
        currentCount = count
        mainHandler.post {
            try {
                if (::counterBadge.isInitialized) {
                    counterBadge.text = "$count"
                    counterBadge.visibility = if (count > 0) View.VISIBLE else View.GONE
                }
            } catch (_: Exception) {}
        }
    }

    fun show(context: Context, db: StrictRecordsLocalDb) {
        if (floatingView != null) return

        if (!android.provider.Settings.canDrawOverlays(context)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted, user can capture via notification")
            return
        }

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 30
            y = 350
        }

        val density = context.resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()

        val root = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val p = EverydayTropicalTheme.palette(context)
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(6f), dp(12f), dp(6f))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(p.surfaceSolid))
                setStroke(dp(1.5f), Color.parseColor(p.green))
                cornerRadius = dp(28f).toFloat()
            }
        }

        // 1. Robot Eye Icon
        val eyeIcon = ImageView(context).apply {
            setImageResource(R.drawable.strictbot_head)
            contentDescription = "Toggle floating health capture toolbar"
            layoutParams = LinearLayout.LayoutParams(dp(40f), dp(40f)).apply {
                rightMargin = dp(8f)
            }
        }
        bar.addView(eyeIcon)

        // 2. Expandable Controls
        expandedContent = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // CAPTURE SCREEN button (Manual)
        captureButton = TextView(context).apply {
            text = "📸 Capture"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(p.textPrimary))
            gravity = Gravity.CENTER
            minHeight = dp(48f)
            contentDescription = "Capture screen now"
            background = GradientDrawable().apply {
                setColor(Color.parseColor(p.surfaceAlt))
                setStroke(dp(1f), Color.parseColor(p.green))
                cornerRadius = dp(18f).toFloat()
            }
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            setOnClickListener {
                onCaptureClicked(context)
            }
        }
        expandedContent.addView(captureButton)

        // AUTO-NAV BUTTON (Deterministic + Gemma Visual Recovery)
        autoNavButton = TextView(context).apply {
            text = "⚡ Auto-Nav"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(p.onAccent))
            gravity = Gravity.CENTER
            minHeight = dp(48f)
            contentDescription = "Run automated health navigation"
            background = GradientDrawable().apply {
                setColor(Color.parseColor(p.green))
                cornerRadius = dp(18f).toFloat()
            }
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = dp(6f)
            }
            setOnClickListener {
                onAutoNavClicked(context, db)
            }
        }
        expandedContent.addView(autoNavButton)

        // Counter badge
        counterBadge = TextView(context).apply {
            text = "$currentCount"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(p.onAccent))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(p.green))
                cornerRadius = dp(12f).toFloat()
            }
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = dp(6f)
            }
            visibility = if (currentCount > 0) View.VISIBLE else View.GONE
        }
        expandedContent.addView(counterBadge)

        // Stop button
        val stopBtn = TextView(context).apply {
            text = "✕"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(p.error))
            gravity = Gravity.CENTER
            minWidth = dp(48f)
            minHeight = dp(48f)
            contentDescription = "Close floating health toolbar"
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            setOnClickListener {
                HealthEvidenceNavigationStateMachine.stopWorkflow("User closed overlay")
                HealthScreenCaptureService.activeInstance?.stopSelf()
                hide()
            }
        }
        expandedContent.addView(stopBtn)

        bar.addView(expandedContent)
        root.addView(bar)

        // Touch listener for dragging & minimizing
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isClick = true

        eyeIcon.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isClick = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                        isClick = false
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    try {
                        wm.updateViewLayout(root, params)
                    } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (isClick) {
                        // Toggle minimize / expand
                        isMinimized = !isMinimized
                        expandedContent.visibility = if (isMinimized) View.GONE else View.VISIBLE
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(root, params)
            floatingView = root
            Log.i(TAG, "Floating health capture toolbar attached to window")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach floating overlay: ${e.message}", e)
        }
    }

    private fun onCaptureClicked(context: Context) {
        val service = HealthScreenCaptureService.activeInstance
        if (service == null) {
            Toast.makeText(context, "Capture service not running. Starting…", Toast.LENGTH_SHORT).show()
            context.startActivity(Intent(context, HealthScreenCaptureActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            return
        }

        // STEP 1: Temporarily hide floating toolbar so it never appears in screenshot
        floatingView?.visibility = View.INVISIBLE

        // STEP 2: Delay 180ms to allow fresh frame buffer without overlay
        mainHandler.postDelayed({
            service.captureCurrentFrame("FLOATING_TOOLBAR") { file, sha256, err ->
                mainHandler.post {
                    // STEP 3: Restore floating toolbar
                    floatingView?.visibility = View.VISIBLE
                    if (err != null) {
                        Toast.makeText(context, "Capture failed: $err", Toast.LENGTH_SHORT).show()
                    } else if (file != null && sha256 != null) {
                        // Automatically upload and synchronize capture to the app
                        HealthCaptureUploadManager.autoUploadCapture(context, file, sha256)
                    }
                }
            }
        }, 180)
    }

    private fun onAutoNavClicked(context: Context, db: StrictRecordsLocalDb) {
        val gate = HealthNavigationPolicy.evaluateNavigationGate(context)
        if (!gate.canStartAutomation) {
            val builder = AlertDialog.Builder(context)
                .setTitle(gate.blockingTitle)
                .setMessage("${gate.blockingMessage}\n\n${gate.actionableInstructions.joinToString("\n")}")
            if (!gate.accessibilityEnabledInSettings || !gate.accessibilityServiceConnected) {
                builder.setPositiveButton("Open Accessibility Settings") { _, _ ->
                    val settingsIntent = Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(settingsIntent)
                }
            } else if (!gate.mediaProjectionActive) {
                builder.setPositiveButton("Grant Screen Capture") { _, _ ->
                    context.startActivity(Intent(context, HealthScreenCaptureActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
            }
            builder.setNegativeButton("Close", null)
            val dlg = builder.create()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                dlg.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            } else {
                @Suppress("DEPRECATION")
                dlg.window?.setType(WindowManager.LayoutParams.TYPE_PHONE)
            }
            try {
                dlg.show()
            } catch (_: Exception) {
                Toast.makeText(context, gate.blockingMessage, Toast.LENGTH_LONG).show()
            }
            return
        }

        val fgPkg = getForegroundAppPackage(context)
        val app = HealthNavigationPolicy.RegisteredHealthApp.fromPackage(fgPkg)

        if (app != null) {
            // Foreground app is registered (Mi Fitness or Sweatcoin) -> start deterministic workflow immediately
            HealthEvidenceNavigationStateMachine.startWorkflow(context, db)
        } else {
            // Neither registered application is foregrounded -> prompt user to open one of the two
            showRegisteredAppLauncherPrompt(context, db)
        }
    }

    /**
     * Replaces any generic app picker with direct launch shortcuts for the two registered apps.
     */
    fun showRegisteredAppLauncherPrompt(context: Context, db: StrictRecordsLocalDb) {
        val pm = context.packageManager
        val miIntent = pm.getLaunchIntentForPackage("com.xiaomi.wearable")
            ?: pm.getLaunchIntentForPackage("com.xiaomi.fit")
            ?: pm.getLaunchIntentForPackage("com.mi.health")
        val sweatIntent = pm.getLaunchIntentForPackage("in.sweatco.app")

        val builder = AlertDialog.Builder(context)
            .setTitle("Two-App Health Registry")
            .setMessage("Please open either Mi Fitness or Sweatcoin to begin deterministic health evidence collection.")

        if (miIntent != null) {
            builder.setPositiveButton("Open Mi Fitness") { _, _ ->
                miIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(miIntent)
            }
        }

        if (sweatIntent != null) {
            builder.setNegativeButton("Open Sweatcoin") { _, _ ->
                sweatIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(sweatIntent)
            }
        }

        builder.setNeutralButton("Cancel", null)

        val dialog = builder.create()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        } else {
            @Suppress("DEPRECATION")
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_PHONE)
        }
        try {
            dialog.show()
        } catch (_: Exception) {
            Toast.makeText(context, "Please open Mi Fitness or Sweatcoin to begin evidence collection.", Toast.LENGTH_LONG).show()
        }
    }

    fun hide() {
        val view = floatingView ?: return
        val wm = windowManager ?: return
        try {
            wm.removeView(view)
        } catch (_: Exception) {}
        floatingView = null
        windowManager = null
        currentCount = 0
    }

    fun temporarilyHide(onHidden: () -> Unit) {
        val view = floatingView
        view?.visibility = View.INVISIBLE
        onHidden()
    }

    fun getForegroundAppPackage(context: Context): String {
        try {
            val accPkg = StrictAccessibilityService.activeInstance?.rootInActiveWindow?.packageName?.toString()
            if (!accPkg.isNullOrBlank() && accPkg != context.packageName) {
                return accPkg
            }
        } catch (_: Exception) {}
        try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? android.app.usage.UsageStatsManager
            if (usm != null) {
                val time = System.currentTimeMillis()
                val stats = usm.queryUsageStats(android.app.usage.UsageStatsManager.INTERVAL_DAILY, time - 1000 * 60, time)
                if (!stats.isNullOrEmpty()) {
                    val sorted = stats.sortedByDescending { it.lastTimeUsed }
                    val top = sorted.firstOrNull()?.packageName
                    if (!top.isNullOrBlank() && top != context.packageName) {
                        return top
                    }
                }
            }
        } catch (_: Exception) {}
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            @Suppress("DEPRECATION")
            val tasks = am?.getRunningTasks(1)
            if (!tasks.isNullOrEmpty()) {
                val topPkg = tasks[0].topActivity?.packageName
                if (!topPkg.isNullOrBlank() && topPkg != context.packageName) {
                    return topPkg
                }
            }
        } catch (_: Exception) {}
        return ""
    }

    fun reviewSavedCapture(activity: Activity, db: StrictRecordsLocalDb, name: String) {
        val appCtx = activity.applicationContext
        val density = activity.resources.displayMetrics.density
        ResourceAwareTaskCoordinator.executeDbOrUi(
            taskKey = "floating_health_review:$name",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            val directory = File(appCtx.filesDir, "health_captures").canonicalFile
            val file = File(directory, name).canonicalFile
            if (file.parentFile != directory || !file.isFile || file.length() > 24L * 1024 * 1024) return@executeDbOrUi
            val verifiedSample = ImageDecodeOptimizer.decodeDownsampledFileBlocking(file, 256, 256) ?: return@executeDbOrUi
            if (verifiedSample.isRecycled) return@executeDbOrUi

            // Read sidecar metadata if present
            val sidecar = File(directory, "${file.nameWithoutExtension}.json")
            val meta = if (sidecar.exists()) {
                try { JSONObject(sidecar.readText()) } catch (_: Exception) { JSONObject() }
            } else JSONObject()

            val sourceApp = meta.optString("source_app", "EXTERNAL_DISPLAY")
            val uploadedCat = meta.optString("uploaded_category", "").ifBlank { meta.optString("section_category", "") }
            val isUploaded = meta.optBoolean("uploaded", false)
            val lifecycle = HealthCaptureUploadManager.resolveLifecycleState(meta)
            val receiptId = meta.optString("receipt_id").ifBlank { meta.optString("backend_capture_id") }
            val sha = meta.optString("sha256", "")
            val uploadStatusText = buildString {
                append("Lifecycle: ${lifecycle.name}")
                if (uploadedCat.isNotBlank()) append(" ($uploadedCat)")
                if (receiptId.isNotBlank()) append("\nBackend Receipt: $receiptId")
                if (sha.isNotBlank()) append("\nSHA-256: ${sha.take(16)}…")
            }
            val capturedAtText = SimpleDateFormat("dd MMM, hh:mm:ss a", Locale.US).format(Date(file.lastModified()))
            val fileSizeKb = file.length() / 1024

            mainHandler.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                val previewPad = (16 * density).toInt()
                val previewHeight = (180 * density).toInt()
                val previewView = ImageView(activity).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, previewHeight)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setPadding(previewPad, previewPad / 2, previewPad, 0)
                    setImageResource(android.R.drawable.ic_menu_gallery)
                }
                ImageDecodeOptimizer.loadFileIntoImageViewAsync(
                    file = file,
                    targetView = previewView,
                    reqWidth = 480,
                    reqHeight = 480
                )

                AlertDialog.Builder(activity)
                    .setTitle("Review Screen: ${sourceApp.replace("EXTERNAL_DISPLAY_", "")}")
                    .setMessage("Path: ${file.absolutePath}\nSize: $fileSizeKb KB\n$uploadStatusText\nCaptured: $capturedAtText")
                    .setView(previewView)
                    .setPositiveButton("Upload Evidence") { _, _ ->
                        val miCats = DailyMiFitnessReportManager.CHECKLIST_CATEGORIES
                        val catNames = miCats.map { "Mi Fitness: ${it.second}" } + listOf("Sweatcoin: Daily Movement", "Sweatcoin: Verified Steps")
                        AlertDialog.Builder(activity)
                            .setTitle("Assign & Upload Screen")
                            .setItems(catNames.toTypedArray()) { _, which ->
                                val (targetApp, targetCat) = if (which < miCats.size) {
                                    val c = miCats[which].first
                                    "MI_FITNESS" to (if (c == "HEART_RATE_SUMMARY") "HEART_RATE" else c)
                                } else if (which == miCats.size) {
                                    "SWEATCOIN" to "DAILY_OVERVIEW"
                                } else {
                                    "SWEATCOIN" to "VERIFIED_STEPS"
                                }

                                val item = HealthCaptureUploadManager.CaptureItem(
                                    file = file,
                                    jsonFile = sidecar.takeIf { it.exists() },
                                    meta = meta,
                                    sourceApp = targetApp,
                                    category = targetCat,
                                    timestamp = file.lastModified(),
                                    isUploaded = isUploaded,
                                    sha256 = meta.optString("sha256"),
                                    foregroundPackage = meta.optString("foreground_package")
                                )

                                Toast.makeText(activity, "Uploading to $targetApp ($targetCat)...", Toast.LENGTH_SHORT).show()
                                HealthCaptureUploadManager.uploadSingleCapture(activity, db, item, targetApp, targetCat) { success, err ->
                                    mainHandler.post {
                                        if (success) {
                                            Toast.makeText(activity, "✓ Uploaded $targetCat successfully!", Toast.LENGTH_LONG).show()
                                        } else {
                                            Toast.makeText(activity, "Upload failed: $err", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                            .show()
                    }
                    .setNeutralButton("Delete") { _, _ ->
                        ResourceAwareTaskCoordinator.executeDbOrUi(
                            taskKey = "floating_health_delete:${file.name}",
                            priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
                        ) {
                            file.delete()
                            sidecar.delete()
                        }
                        Toast.makeText(activity, "Deleted ${file.name}", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
        }
    }
}
