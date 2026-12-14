@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Floating out-of-app Accessibility Penalty Timer Flash Card.
 *
 * Shows over other apps (Home screen, browsers, entertainment apps) whenever StrictRecords
 * does not detect Accessibility as ON and connected — during both the 5-minute grace penalty
 * countdown and the overdue point-deduction phase.
 *
 * Automatically hides inside StrictRecords itself, inside Android Settings (so the user can
 * toggle Accessibility unobstructed), and over banking/UPI/emergency dialer apps.
 */
object FloatingAccessibilityFlashCardOverlay {

    private const val TAG = "A11yFlashCardOverlay"
    private const val SNOOZE_GRACE_MS = 45_000L
    private const val SNOOZE_OVERDUE_MS = 60_000L

    private val mainHandler: Handler? by lazy {
        runCatching {
            Looper.getMainLooper()?.let { Handler(it) }
        }.getOrNull()
    }

    @Volatile private var windowManager: WindowManager? = null
    @Volatile private var rootView: View? = null
    @Volatile private var badgeView: TextView? = null
    @Volatile private var titleView: TextView? = null
    @Volatile private var timerView: TextView? = null
    @Volatile private var subtitleView: TextView? = null
    @Volatile private var cardLayout: LinearLayout? = null
    @Volatile private var snoozedUntilUptimeMs: Long = 0L
    @Volatile private var lastOverdueTrigger: Boolean = false
    @Volatile private var lastSettingsTapMs: Long = 0L
    @Volatile private var appContext: Context? = null
    private var tickRunnable: Runnable? = null

    fun isShowing(): Boolean = rootView != null

    /** Pure evaluation helper testable without Android WindowManager. */
    fun shouldDisplayForState(
        canDrawOverlays: Boolean,
        isExamOrFamilySuspended: Boolean,
        screenInteractive: Boolean,
        isA11yEnabledAndConnected: Boolean,
        isMissingAccessInterrupted: Boolean,
        foregroundPackage: String?,
        ownPackageName: String,
        isPackageEligible: Boolean,
        nowUptimeMs: Long,
        snoozedUntilMs: Long
    ): Boolean {
        if (!canDrawOverlays || isExamOrFamilySuspended || !screenInteractive) return false
        if (isA11yEnabledAndConnected && !isMissingAccessInterrupted) return false
        val pkg = foregroundPackage?.trim().orEmpty()
        if (pkg.isNotBlank() && pkg == ownPackageName) return false
        if (!isPackageEligible) return false
        if (snoozedUntilMs > nowUptimeMs) return false
        return true
    }

    fun formatPenaltyHeadline(remainingMs: Long, penaltyPoints: Int): String {
        return if (remainingMs > 0L) {
            val safe = remainingMs.coerceAtLeast(0L)
            val mm = safe / 60_000L
            val ss = (safe % 60_000L) / 1000L
            String.format(Locale.US, "Penalty starts in %02d:%02d", mm, ss)
        } else {
            val overdue = (-remainingMs).coerceAtLeast(0L)
            val mm = overdue / 60_000L
            val ss = (overdue % 60_000L) / 1000L
            val ptsNote = if (penaltyPoints > 0) " · -${penaltyPoints} pt(s) deducted" else " · Deducting 1 pt/min"
            String.format(Locale.US, "PENALTY OVERDUE -%02d:%02d%s", mm, ss, ptsNote)
        }
    }

    fun clearSnooze() {
        snoozedUntilUptimeMs = 0L
    }

    fun showOrUpdate(context: Context, foregroundPackage: String? = null, forceExpand: Boolean = false) {
        val app = context.applicationContext
        if (ExamProtectionManager.isSuspended(app) || FamilyModeManager.isFamilyModeActive(app)) {
            hide()
            return
        }
        val handler = mainHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { showOrUpdate(app, foregroundPackage, forceExpand) }
            return
        }
        appContext = app

        if (!forceExpand && FloatingAccessibilityCountdownOverlay.isShowing()) {
            hideViewOnly()
            return
        }

        if (forceExpand) {
            snoozedUntilUptimeMs = 0L
        }

        val snapshot = StrictAccessibilityServiceDetector.inspectSystem(app)
        val isDetectedOn = snapshot.state == AccessibilityServiceOperationalState.ENABLED
        val status = AccessibilityGraceManager.getUiStatus(app)

        // When grace expires into overdue penalty mode, break any prior grace snooze automatically!
        val isOverdue = status.effectiveCountdownMs <= 0L
        if (isOverdue && !lastOverdueTrigger) {
            snoozedUntilUptimeMs = 0L
        }
        lastOverdueTrigger = isOverdue

        val pkg = foregroundPackage?.takeIf { it.isNotBlank() }
            ?: HardwareDeviceVerifier.detectActiveForegroundApp(app)
            ?: UsageAccessMonitor.foreground().packageName.orEmpty()

        val eligiblePkg = if (pkg == app.packageName) false else FloatingAccessibilityCountdownOverlay.isPackageEligible(app, pkg)
        val shouldShow = shouldDisplayForState(
            canDrawOverlays = AccessibilityGraceManager.canDrawOverlay(app),
            isExamOrFamilySuspended = ExamProtectionManager.isSuspended(app) || FamilyModeManager.isFamilyModeActive(app),
            screenInteractive = HardwareDeviceVerifier.isMonitoringScreenAvailable(app),
            isA11yEnabledAndConnected = isDetectedOn,
            isMissingAccessInterrupted = status.isInterrupted,
            foregroundPackage = pkg,
            ownPackageName = app.packageName,
            isPackageEligible = eligiblePkg,
            nowUptimeMs = SystemClock.uptimeMillis(),
            snoozedUntilMs = snoozedUntilUptimeMs
        )

        if (!shouldShow) {
            hideViewOnly()
            return
        }

        if (rootView == null) {
            attachCard(app, status)
        } else {
            updateCardContent(status)
        }
        startTicker()
    }

    fun hide() {
        val handler = mainHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { hide() }
            return
        }
        snoozedUntilUptimeMs = 0L
        lastOverdueTrigger = false
        hideViewOnly()
    }

    private fun hideViewOnly() {
        stopTicker()
        rootView?.let { v ->
            runCatching { windowManager?.removeView(v) }
                .onFailure { Log.w(TAG, "Failed removing flash card overlay: ${it.message}") }
        }
        rootView = null
        badgeView = null
        titleView = null
        timerView = null
        subtitleView = null
        cardLayout = null
        windowManager = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachCard(context: Context, status: AccessibilityGraceManager.AccessibilityStatus) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm
        val density = context.resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt().coerceAtLeast(1)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val statusBarH = run {
            val rid = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (rid > 0) context.resources.getDimensionPixelSize(rid) else dp(32f)
        }

        val params = WindowManager.LayoutParams(
            (context.resources.displayMetrics.widthPixels * 0.92f).toInt().coerceAtMost(dp(420f)),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBarH + dp(14f)
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        }
        cardLayout = card

        // Header row: Badge + Minimize
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            }
        }
        val badge = TextView(context).apply {
            textSize = 11f
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
        }
        badgeView = badge
        header.addView(badge)
        header.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        val minBtn = TextView(context).apply {
            text = "Remind Me Later"
            textSize = 11.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
            background = GradientDrawable().apply {
                cornerRadius = dp(99f).toFloat()
                setColor(Color.parseColor("#26FFFFFF"))
            }
            setOnClickListener {
                runCatching { AccessibilityPermissionReminderManager.onRemindLaterClicked(context) }
                val cur = AccessibilityGraceManager.getUiStatus(context)
                val snoozeMs = if (cur.effectiveCountdownMs <= 0L) SNOOZE_OVERDUE_MS else SNOOZE_GRACE_MS
                snoozedUntilUptimeMs = SystemClock.uptimeMillis() + snoozeMs
                hideViewOnly()
                FloatingAccessibilityCountdownOverlay.showOrUpdate(context, cur.effectiveCountdownMs)
            }
        }
        header.addView(minBtn)
        card.addView(header)

        val title = TextView(context).apply {
            text = "Accessibility Not Detected"
            textSize = 17f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4f)
            }
        }
        titleView = title
        card.addView(title)

        val timer = TextView(context).apply {
            textSize = 15.5f
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            }
        }
        timerView = timer
        card.addView(timer)

        val sub = TextView(context).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setLineSpacing(0f, 1.15f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12f)
            }
        }
        subtitleView = sub
        card.addView(sub)

        val btn = Button(context).apply {
            text = "Turn On StrictRoutines Accessibility"
            isAllCaps = false
            textSize = 14f
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            setTextColor(Color.WHITE)
            minimumHeight = dp(44f)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#0EA5E9"), Color.parseColor("#06B6D4"))
            ).apply {
                cornerRadius = dp(14f).toFloat()
            }
            setOnClickListener { openAccessibilitySettings(context) }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        card.addView(btn)

        val container = FrameLayout(context).apply {
            addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        if (rootView != null) {
            updateCardContent(status)
            return
        }
        try {
            wm.addView(container, params)
            rootView = container
            updateCardContent(status)
        } catch (e: WindowManager.BadTokenException) {
            Log.w(TAG, "BadTokenException attaching flash card overlay: ${e.message}")
            hideViewOnly()
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException attaching flash card overlay: ${e.message}")
            hideViewOnly()
        } catch (e: Exception) {
            Log.e(TAG, "Failed attaching flash card overlay: ${e.message}")
            hideViewOnly()
        }
    }

    private fun updateCardContent(status: AccessibilityGraceManager.AccessibilityStatus) {
        val ctx = cardLayout?.context ?: return
        val density = ctx.resources.displayMetrics.density
        val remMs = status.effectiveCountdownMs
        val isOverdue = remMs <= 0L
        val accentHex = if (isOverdue) "#FF3B30" else "#FF9F0A"
        val badgeBgHex = if (isOverdue) "#3B1418" else "#3B280D"

        cardLayout?.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#F2111827"), Color.parseColor("#F50B111D"))
        ).apply {
            cornerRadius = 20f * density
            setStroke((1.5f * density).toInt().coerceAtLeast(1), Color.parseColor(accentHex))
        }

        badgeView?.apply {
            text = if (isOverdue) "PENALTY ACTIVE" else "ACCESSIBILITY OFF"
            setTextColor(Color.parseColor(accentHex))
            background = GradientDrawable().apply {
                cornerRadius = 99f * density
                setColor(Color.parseColor(badgeBgHex))
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor(accentHex))
            }
        }

        titleView?.text = if (status.missingAccessType == AccessibilityGraceManager.MISSING_TYPE_USAGE_ACCESS) {
            "Usage Access Not Detected"
        } else {
            "Accessibility Not Detected"
        }

        timerView?.apply {
            text = formatPenaltyHeadline(remMs, status.recordedPenaltyPoints)
            setTextColor(Color.parseColor(accentHex))
        }

        subtitleView?.text = if (isOverdue) {
            "Grace timer expired. Enable StrictRoutines Accessibility in Settings to stop 1 pt/min penalty deductions."
        } else {
            "Turn ON StrictRoutines in Android Accessibility Settings before the countdown hits 00:00 to avoid automatic point penalties."
        }
    }

    private fun startTicker() {
        if (tickRunnable != null) return
        val r = object : Runnable {
            override fun run() {
                val app = appContext
                if (app == null || rootView == null) {
                    stopTicker()
                    return
                }
                showOrUpdate(app)
                if (rootView != null) {
                    mainHandler?.postDelayed(this, 1000L)
                }
            }
        }
        tickRunnable = r
        mainHandler?.postDelayed(r, 1000L)
    }

    private fun stopTicker() {
        tickRunnable?.let { mainHandler?.removeCallbacks(it) }
        tickRunnable = null
    }

    private fun openAccessibilitySettings(context: Context) {
        val now = SystemClock.uptimeMillis()
        if (now - lastSettingsTapMs < 900L) return
        lastSettingsTapMs = now
        val app = context.applicationContext
        val status = AccessibilityGraceManager.getUiStatus(app)
        val action = if (status.missingAccessType == AccessibilityGraceManager.MISSING_TYPE_USAGE_ACCESS) {
            Settings.ACTION_USAGE_ACCESS_SETTINGS
        } else {
            Settings.ACTION_ACCESSIBILITY_SETTINGS
        }
        try {
            app.startActivity(Intent(action).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            })
            Toast.makeText(app, "Turn ON StrictRoutines to stop the penalty timer", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            runCatching {
                app.startActivity(Intent(Settings.ACTION_SETTINGS).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK })
            }
        }
    }
}
