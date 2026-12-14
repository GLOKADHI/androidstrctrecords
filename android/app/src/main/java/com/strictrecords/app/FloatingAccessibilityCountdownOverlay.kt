@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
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
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Persistent floating accessibility countdown overlay for StrictRecords.
 *
 * Implements:
 * - Top-right floating pill over eligible apps during the accessibility grace period and overdue phase
 * - Exact live countdown: 04:59, 04:58, ..., 00:01
 * - Exact zero-time display: 00:00 TIME'S UP
 * - Overdue negative counter: -00:01, -00:02, -01:00, -05:00 with Overdue (1s/1m/5m) subline
 * - Three visual urgency states:
 *   - Normal (5:00 to 2:01): Cyan border & text (#00D2FF), calm robot expression
 *   - Warning (2:00 to 0:31): Amber border & text (#FF9500), concerned robot, subtle pulse
 *   - Critical (0:30 to 0:01): Red border & text (#FF3B30), alert robot, warning pulse
 *   - Completed (0:00 & Overdue): Persistent Red border (#FF3B30), TIME'S UP or Overdue counter, triggers centered warning
 * - Compact StrictRecords crowned robot head with subtle breathing & blinking
 * - Minimize / expand control (chevron toggle; minimized view is a compact icon pill)
 * - Tapping the expanded pill opens Android Accessibility Settings or reopens the warning modal
 * - Hidden over Settings screens so as not to cover the system accessibility toggle
 * - Excluded from banking, UPI, and emergency dialers
 * - In-place updates every second without recreating the window view
 * - Complete recovery when AccessibilityService is confirmed enabled and connected
 */
object FloatingAccessibilityCountdownOverlay {

    private const val TAG = "FloatingA11yOverlay"

    enum class UrgencyState(val borderColor: Int, val textColor: Int) {
        NORMAL(Color.parseColor("#00D2FF"), Color.parseColor("#00D2FF")),
        WARNING(Color.parseColor("#FF9500"), Color.parseColor("#FF9500")),
        CRITICAL(Color.parseColor("#FF3B30"), Color.parseColor("#FF3B30")),
        COMPLETED(Color.parseColor("#FF3B30"), Color.parseColor("#FF3B30"))
    }

    private val mainHandler: Handler? by lazy {
        runCatching {
            val looper = Looper.getMainLooper()
            if (looper != null) Handler(looper) else null
        }.getOrNull()
    }

    @Volatile private var windowManager: WindowManager? = null
    @Volatile private var rootView: View? = null
    @Volatile private var cardContainer: FrameLayout? = null
    @Volatile private var expandedView: LinearLayout? = null
    @Volatile private var minimizedView: LinearLayout? = null
    @Volatile private var botViewExpanded: CompactStrictBotView? = null
    @Volatile private var botViewMinimized: CompactStrictBotView? = null
    @Volatile private var labelTextView: TextView? = null
    @Volatile private var warningTextView: TextView? = null
    @Volatile private var countdownTextView: TextView? = null
    @Volatile private var minimizedCountdownView: TextView? = null
    @Volatile private var subtextView: TextView? = null
    @Volatile private var pulseAnimator: ObjectAnimator? = null

    @Volatile private var isAttached = false
    @Volatile private var isMinimized = false
    @Volatile private var isTemporarilyHidden = false
    @Volatile private var currentUrgencyState = UrgencyState.NORMAL
    @Volatile private var lastKnownRemainingMs = 300_000L
    @Volatile private var lastSettingsTapMs = 0L
    @Volatile private var lastRecordedX = -1
    @Volatile private var lastRecordedY = -1

    private var tickRunnable: Runnable? = null
    private var appContext: Context? = null

    fun clampOverlayPosition(
        x: Int,
        y: Int,
        viewWidth: Int,
        viewHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        statusBarHeight: Int,
        navBarHeight: Int,
        marginPx: Int
    ): Pair<Int, Int> {
        val minX = marginPx.coerceAtLeast(0)
        val maxX = (screenWidth - viewWidth - marginPx).coerceAtLeast(minX)
        val minY = (statusBarHeight + marginPx).coerceAtLeast(0)
        val maxY = (screenHeight - viewHeight - navBarHeight - marginPx).coerceAtLeast(minY)
        return Pair(x.coerceIn(minX, maxX), y.coerceIn(minY, maxY))
    }

    // Pure logic methods for unit testing & state transitions

    fun getUrgencyState(remainingMs: Long): UrgencyState {
        return when {
            remainingMs <= 0L -> UrgencyState.COMPLETED
            remainingMs <= 30_000L -> UrgencyState.CRITICAL
            remainingMs <= 120_000L -> UrgencyState.WARNING
            else -> UrgencyState.NORMAL
        }
    }

    fun formatCountdown(remainingMs: Long): String {
        return if (remainingMs > 0L) {
            val safeMs = remainingMs.coerceAtLeast(0L)
            val mm = safeMs / 60_000L
            val ss = (safeMs % 60_000L) / 1000L
            "%02d:%02d".format(Locale.US, mm, ss)
        } else if (remainingMs == 0L) {
            "00:00"
        } else {
            val overdueMs = -remainingMs
            val mm = overdueMs / 60_000L
            val ss = (overdueMs % 60_000L) / 1000L
            "-%02d:%02d".format(Locale.US, mm, ss)
        }
    }

    fun formatSubtext(remainingMs: Long, urgency: UrgencyState): String {
        return when {
            remainingMs > 0L -> {
                val sec = (remainingMs + 999L) / 1000L
                if (urgency == UrgencyState.CRITICAL) {
                    "${sec}s remaining"
                } else if (urgency == UrgencyState.WARNING) {
                    val mm = remainingMs / 60_000L
                    val ss = (remainingMs % 60_000L) / 1000L
                    if (mm > 0) "${mm}m ${ss}s left" else "${ss}s left"
                } else {
                    ""
                }
            }
            remainingMs == 0L -> "TIME'S UP"
            else -> {
                val overdueSec = (-remainingMs) / 1000L
                if (overdueSec < 60L) {
                    "Overdue (${overdueSec}s)"
                } else {
                    val overdueMin = overdueSec / 60L
                    "Overdue (${overdueMin}m)"
                }
            }
        }
    }

    fun isSettingsPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isBlank()) return false
        return pkg == "com.android.settings" ||
            pkg.startsWith("com.android.settings.") ||
            pkg.startsWith("com.google.android.settings") ||
            pkg.startsWith("com.samsung.android.settings") ||
            pkg.contains(".settings") ||
            pkg == "com.miui.securitycenter"
    }

    fun isSystemExcluded(packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isBlank()) return false
        return pkg in FloatingBotStateSelector.SYSTEM_CRITICAL_PACKAGES ||
            pkg.startsWith("com.android.systemui") ||
            pkg.contains("dialer") ||
            pkg.contains("emergency")
    }

    fun isPackageEligible(context: Context?, packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isBlank()) return true // default to visible over launcher/home
        if (isSettingsPackage(pkg)) return false
        if (isSystemExcluded(pkg)) return false
        if (context != null) {
            if (FinancialSafePause.isPauseActive(context)) return false
            if (FinancialSafePause.isProtectedFinancialPackage(context, pkg)) return false
        }
        return true
    }

    // Public Lifecycle & View Controls

    fun isShowing(): Boolean = isAttached && rootView != null

    fun isMinimized(): Boolean = isMinimized

    fun showOrUpdate(context: Context, remainingMs: Long? = null) {
        if (ExamProtectionManager.isSuspended(context) || FamilyModeManager.isFamilyModeActive(context)) { hide(); return }
        val handler = mainHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { showOrUpdate(context, remainingMs) }
            return
        }

        val app = context.applicationContext
        appContext = app

        // 1. Verify overlay permission (SYSTEM_ALERT_WINDOW)
        if (!AccessibilityGraceManager.canDrawOverlay(app)) {
            Log.w(TAG, "Overlay permission not granted; cannot display floating countdown")
            hide()
            return
        }

        // 2. Check authoritative accessibility state - only display while a genuine interruption grace/overdue episode is active
        val snapshot = StrictAccessibilityServiceDetector.inspectSystem(app)
        var status = AccessibilityGraceManager.getUiStatus(app)
        if (snapshot.state == AccessibilityServiceOperationalState.ENABLED && !status.isInterrupted) {
            hide()
            return
        }
        if (snapshot.state == AccessibilityServiceOperationalState.UNKNOWN && !status.isInterrupted) {
            hide()
            return
        }
        if (!status.isInterrupted) {
            status = AccessibilityGraceManager.checkAccessibilityState(app)
        }
        if (!status.isInterrupted) {
            hide()
            return
        }

        val currentRemaining = remainingMs?.takeIf { it != 0L || status.overdueSeconds > 0L }
            ?: status.effectiveCountdownMs
        lastKnownRemainingMs = currentRemaining
        runCatching { FloatingAccessibilityFlashCardOverlay.hide() }

        if (rootView == null) {
            createAndAttachOverlay(app, currentRemaining, status)
        } else {
            updateViewContent(currentRemaining, status)
        }

        val currentPkg = HardwareDeviceVerifier.detectActiveForegroundApp(app)
            ?: UsageAccessMonitor.foreground().packageName.orEmpty()
        val screenInteractive = HardwareDeviceVerifier.isMonitoringScreenAvailable(app)
        val inOwnApp = currentPkg.isNotBlank() && currentPkg == app.packageName
        val shouldHideForScreen = !screenInteractive || inOwnApp || isSettingsPackage(currentPkg) || !isPackageEligible(app, currentPkg)
        rootView?.visibility = if (shouldHideForScreen) View.GONE else View.VISIBLE

        startTicker()
    }

    /** Restores overlay from minimized state when StrictRecords returns to foreground. */
    fun onAppReturnedToForeground(context: Context? = null) {
        val handler = mainHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { onAppReturnedToForeground(context) }
            return
        }
        if (isMinimized) {
            if (rootView != null) {
                setMinimizedState(false)
            } else {
                isMinimized = false
            }
        }
    }

    fun hide() {
        val handler = mainHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { hide() }
            return
        }

        stopTicker()
        stopPulseAnimation()

        rootView?.let { view ->
            try {
                windowManager?.removeView(view)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to remove overlay view: ${e.message}")
            }
        }

        rootView = null
        cardContainer = null
        expandedView = null
        minimizedView = null
        botViewExpanded = null
        botViewMinimized = null
        labelTextView = null
        warningTextView = null
        countdownTextView = null
        minimizedCountdownView = null
        subtextView = null
        windowManager = null
        isAttached = false
        isMinimized = false
        isTemporarilyHidden = false
        lastRecordedX = -1
        lastRecordedY = -1
    }

    fun setScreenTemporarilyHidden(hidden: Boolean) {
        val handler = mainHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { setScreenTemporarilyHidden(hidden) }
            return
        }
        isTemporarilyHidden = hidden
        rootView?.visibility = if (hidden) View.GONE else View.VISIBLE
    }

    fun toggleMinimize() {
        val handler = mainHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { toggleMinimize() }
            return
        }
        setMinimizedState(!isMinimized)
    }

    fun setMinimizedState(minimized: Boolean) {
        if (isMinimized == minimized) return
        isMinimized = minimized
        val root = rootView ?: return
        val context = appContext ?: return
        val density = context.resources.displayMetrics.density

        if (minimized) {
            expandedView?.visibility = View.GONE
            minimizedView?.visibility = View.VISIBLE
            updateLayoutParams(width = (122 * density).toInt(), height = (42 * density).toInt())
        } else {
            minimizedView?.visibility = View.GONE
            expandedView?.visibility = View.VISIBLE
            val expandedW = ((context.resources.displayMetrics.widthPixels * 0.72f).toInt())
                .coerceIn((228 * density).toInt(), (268 * density).toInt())
            updateLayoutParams(width = expandedW, height = ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        updateBorder(currentUrgencyState)
        root.invalidate()
    }

    // Window Creation & Layout

    @SuppressLint("ClickableViewAccessibility")
    private fun createAndAttachOverlay(
        context: Context,
        remainingMs: Long,
        initialStatus: AccessibilityGraceManager.AccessibilityStatus
    ) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val dm = context.resources.displayMetrics
        val density = dm.density
        fun dp(v: Float) = (v * density).toInt().coerceAtLeast(1)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val expandedW = (dm.widthPixels * 0.72f).toInt().coerceIn(dp(228f), dp(268f))
        val initialWidth = if (isMinimized) dp(122f) else expandedW
        val initialHeight = if (isMinimized) dp(42f) else ViewGroup.LayoutParams.WRAP_CONTENT
        val approxHeight = if (isMinimized) dp(42f) else dp(138f)

        val statusBarHeight = getStatusBarHeight(context)
        val navBarHeight = getNavigationBarHeight(context)
        val marginPx = dp(10f)
        val defaultX = (dm.widthPixels - initialWidth - dp(12f)).coerceAtLeast(marginPx)
        val defaultY = statusBarHeight + dp(10f)
        val startX = if (lastRecordedX >= 0) lastRecordedX else defaultX
        val startY = if (lastRecordedY >= 0) lastRecordedY else defaultY
        val clamped = clampOverlayPosition(
            x = startX,
            y = startY,
            viewWidth = initialWidth,
            viewHeight = approxHeight,
            screenWidth = dm.widthPixels,
            screenHeight = dm.heightPixels,
            statusBarHeight = statusBarHeight,
            navBarHeight = navBarHeight,
            marginPx = marginPx
        )

        val params = WindowManager.LayoutParams(
            initialWidth,
            initialHeight,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = clamped.first
            y = clamped.second
        }

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.coerceAtLeast(dp(6f))
        val card = object : FrameLayout(context) {
            private var downRawX = 0f
            private var downRawY = 0f
            private var startLpX = 0
            private var startLpY = 0
            private var dragging = false

            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                        startLpX = params.x
                        startLpY = params.y
                        dragging = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = kotlin.math.abs(ev.rawX - downRawX)
                        val dy = kotlin.math.abs(ev.rawY - downRawY)
                        if (dx > touchSlop || dy > touchSlop) {
                            dragging = true
                            return true
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
                }
                return super.onInterceptTouchEvent(ev)
            }

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startLpX = params.x
                        startLpY = params.y
                        dragging = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - downRawX).toInt()
                        val dy = (event.rawY - downRawY).toInt()
                        if (!dragging && (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop)) {
                            dragging = true
                        }
                        if (dragging) {
                            val vw = width.takeIf { it > 0 } ?: initialWidth
                            val vh = height.takeIf { it > 0 } ?: approxHeight
                            val curDm = context.resources.displayMetrics
                            val pos = clampOverlayPosition(
                                x = startLpX + dx,
                                y = startLpY + dy,
                                viewWidth = vw,
                                viewHeight = vh,
                                screenWidth = curDm.widthPixels,
                                screenHeight = curDm.heightPixels,
                                statusBarHeight = getStatusBarHeight(context),
                                navBarHeight = getNavigationBarHeight(context),
                                marginPx = marginPx
                            )
                            params.x = pos.first
                            params.y = pos.second
                            lastRecordedX = pos.first
                            lastRecordedY = pos.second
                            runCatching { wm.updateViewLayout(this, params) }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragging && isMinimized) {
                            toggleMinimize()
                        }
                        dragging = false
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        dragging = false
                        return true
                    }
                }
                return super.onTouchEvent(event)
            }
        }.apply {
            clipChildren = false
            clipToPadding = false
        }
        cardContainer = card

        // 1. Expanded layout (Compact floating timer card with [Open Settings] + [Minimize])
        val expanded = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            visibility = if (isMinimized) View.GONE else View.VISIBLE
        }
        expandedView = expanded

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4f)
            }
        }
        val botExpanded = CompactStrictBotView(context).apply {
            val botSize = dp(24f)
            layoutParams = LinearLayout.LayoutParams(botSize, botSize).apply {
                marginEnd = dp(6f)
            }
        }
        botViewExpanded = botExpanded
        headerRow.addView(botExpanded)

        val label = TextView(context).apply {
            text = "STRICTRECORDS — ACCESSIBILITY OFF"
            textSize = 10.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f)
        }
        labelTextView = label
        headerRow.addView(label)
        expanded.addView(headerRow)

        val warnLine = TextView(context).apply {
            text = "⚠ Enable Accessibility"
            textSize = 12f
            setTextColor(Color.parseColor("#FDE68A"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(3f)
            }
        }
        warningTextView = warnLine
        expanded.addView(warnLine)

        val countdown = TextView(context).apply {
            text = "Time remaining: ${formatCountdown(remainingMs)}"
            textSize = 15.5f
            setTextColor(UrgencyState.NORMAL.textColor)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(2f)
            }
        }
        countdownTextView = countdown
        expanded.addView(countdown)

        val subtext = TextView(context).apply {
            text = formatSubtext(remainingMs, UrgencyState.NORMAL)
            textSize = 10f
            setTextColor(UrgencyState.NORMAL.textColor)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            includeFontPadding = false
            visibility = if (text.isNotBlank()) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            }
        }
        subtextView = subtext
        expanded.addView(subtext)

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4f)
            }
        }

        val openSettingsBtn = Button(context).apply {
            text = "Open Settings"
            isAllCaps = false
            textSize = 11.5f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            minHeight = dp(32f)
            minimumHeight = dp(32f)
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor("#0284C7"))
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(32f), 1.3f).apply {
                marginEnd = dp(6f)
            }
            setOnClickListener { openAccessibilitySettings(context) }
        }
        actionsRow.addView(openSettingsBtn)

        val minimizeBtn = Button(context).apply {
            text = "Minimize"
            isAllCaps = false
            textSize = 11.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            minHeight = dp(32f)
            minimumHeight = dp(32f)
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor("#26FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(32f), 1.0f)
            setOnClickListener { setMinimizedState(true) }
        }
        actionsRow.addView(minimizeBtn)
        expanded.addView(actionsRow)

        card.addView(expanded, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 2. Minimized layout (Compact floating countdown pill; tap to expand, countdown stays live)
        val minimized = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(4f), dp(10f), dp(4f))
            visibility = if (isMinimized) View.VISIBLE else View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleMinimize() }
        }
        minimizedView = minimized

        val botMinimized = CompactStrictBotView(context).apply {
            val botSize = dp(24f)
            layoutParams = LinearLayout.LayoutParams(botSize, botSize).apply {
                marginEnd = dp(6f)
            }
        }
        botViewMinimized = botMinimized
        minimized.addView(botMinimized)

        val minTimer = TextView(context).apply {
            text = "⚠ ${formatCountdown(remainingMs)}"
            textSize = 12.5f
            setTextColor(UrgencyState.NORMAL.textColor)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            includeFontPadding = false
        }
        minimizedCountdownView = minTimer
        minimized.addView(minTimer)

        card.addView(minimized, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        if (rootView != null) {
            updateViewContent(remainingMs, initialStatus)
            return
        }
        try {
            wm.addView(card, params)
            rootView = card
            isAttached = true
            updateViewContent(remainingMs, initialStatus)
        } catch (e: WindowManager.BadTokenException) {
            Log.w(TAG, "BadTokenException attaching floating overlay (overlay permission/window unavailable): ${e.message}")
            hide()
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException attaching floating overlay: ${e.message}")
            hide()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach floating overlay to window manager: ${e.message}")
            hide()
        }
    }

    private fun updateLayoutParams(width: Int, height: Int) {
        val root = rootView ?: return
        val wm = windowManager ?: return
        val context = appContext ?: return
        val params = root.layoutParams as? WindowManager.LayoutParams ?: return
        val dm = context.resources.displayMetrics
        val marginPx = (10f * dm.density).toInt().coerceAtLeast(1)
        val approxHeight = if (height > 0) height else (138f * dm.density).toInt()
        val clamped = clampOverlayPosition(
            x = params.x,
            y = params.y,
            viewWidth = width,
            viewHeight = approxHeight,
            screenWidth = dm.widthPixels,
            screenHeight = dm.heightPixels,
            statusBarHeight = getStatusBarHeight(context),
            navBarHeight = getNavigationBarHeight(context),
            marginPx = marginPx
        )
        params.width = width
        params.height = height
        params.x = clamped.first
        params.y = clamped.second
        lastRecordedX = clamped.first
        lastRecordedY = clamped.second
        try {
            wm.updateViewLayout(root, params)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update layout params: ${e.message}")
        }
    }

    private fun updateBorder(urgency: UrgencyState) {
        val card = cardContainer ?: return
        val density = card.resources.displayMetrics.density
        val cornerRadius = if (isMinimized) 21f * density else 18f * density
        val strokeWidth = (1.5f * density).toInt().coerceAtLeast(1)

        val bg = GradientDrawable().apply {
            setColor(Color.argb(236, 10, 16, 29)) // dark translucent (#EC0A101D)
            this.cornerRadius = cornerRadius
            setStroke(strokeWidth, urgency.borderColor)
        }
        card.background = bg
    }

    private fun updateViewContent(
        remainingMs: Long,
        status: AccessibilityGraceManager.AccessibilityStatus? = null
    ) {
        val urgency = getUrgencyState(remainingMs)
        val timeString = formatCountdown(remainingMs)
        val sublineText = formatSubtext(remainingMs, urgency)
        val missingType = status?.missingAccessType ?: AccessibilityGraceManager.MISSING_TYPE_ACCESSIBILITY

        labelTextView?.text = when (missingType) {
            AccessibilityGraceManager.MISSING_TYPE_USAGE_ACCESS -> "STRICTRECORDS — USAGE ACCESS OFF"
            AccessibilityGraceManager.MISSING_TYPE_BOTH -> "STRICTRECORDS — PERMISSIONS OFF"
            else -> "STRICTRECORDS — ACCESSIBILITY OFF"
        }

        warningTextView?.text = when {
            remainingMs <= 0L && (status?.recordedPenaltyPoints ?: 0) > 0 ->
                "⚠ Penalty Active (-${status?.recordedPenaltyPoints} pt)"
            missingType == AccessibilityGraceManager.MISSING_TYPE_USAGE_ACCESS -> "⚠ Enable Usage Access"
            missingType == AccessibilityGraceManager.MISSING_TYPE_BOTH -> "⚠ Enable Accessibility & Usage Access"
            else -> "⚠ Enable Accessibility"
        }

        countdownTextView?.apply {
            text = if (remainingMs > 0L) "Time remaining: $timeString" else "Overdue: $timeString"
            setTextColor(urgency.textColor)
        }
        minimizedCountdownView?.apply {
            text = "⚠ $timeString"
            setTextColor(urgency.textColor)
        }

        subtextView?.text = sublineText
        subtextView?.setTextColor(urgency.textColor)
        subtextView?.visibility = if (sublineText.isNotBlank()) View.VISIBLE else View.GONE

        // Update bot expression
        val compactState = when (urgency) {
            UrgencyState.NORMAL -> CompactStrictBotView.UrgencyState.NORMAL
            UrgencyState.WARNING -> CompactStrictBotView.UrgencyState.WARNING
            UrgencyState.CRITICAL -> CompactStrictBotView.UrgencyState.CRITICAL
            UrgencyState.COMPLETED -> CompactStrictBotView.UrgencyState.COMPLETED
        }
        botViewExpanded?.setUrgencyState(compactState)
        botViewMinimized?.setUrgencyState(compactState)

        // Urgency state transition changes
        if (urgency != currentUrgencyState) {
            currentUrgencyState = urgency
            updateBorder(urgency)
            updatePulseAnimation(urgency)
        } else if (cardContainer?.background == null) {
            updateBorder(urgency)
        }
    }

    private fun updatePulseAnimation(urgency: UrgencyState) {
        stopPulseAnimation()
        val card = cardContainer ?: return

        when (urgency) {
            UrgencyState.WARNING -> {
                // Subtle pulse in warning state (1.5s cycle)
                pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
                    card,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.025f, 1.0f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 1.025f, 1.0f)
                ).apply {
                    duration = 1500L
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }
            UrgencyState.CRITICAL, UrgencyState.COMPLETED -> {
                // Slightly faster alert pulse in critical & completed states
                pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
                    card,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.035f, 1.0f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 1.035f, 1.0f)
                ).apply {
                    duration = 800L
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }
            UrgencyState.NORMAL -> {
                card.scaleX = 1.0f
                card.scaleY = 1.0f
            }
        }
    }

    private fun stopPulseAnimation() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        cardContainer?.scaleX = 1.0f
        cardContainer?.scaleY = 1.0f
    }

    // 1-Second Periodic Countdown Ticker

    private fun startTicker() {
        if (tickRunnable != null) return
        val runnable = object : Runnable {
            override fun run() {
                val app = appContext
                if (app == null || !isAttached || rootView == null) {
                    stopTicker()
                    return
                }

                // 1. Verify overlay permission & authoritative accessibility recovery
                if (!AccessibilityGraceManager.canDrawOverlay(app)) {
                    hide()
                    return
                }
                val snapshot = StrictAccessibilityServiceDetector.inspectSystem(app)
                val preStatus = AccessibilityGraceManager.getUiStatus(app)
                if (snapshot.state == AccessibilityServiceOperationalState.ENABLED) {
                    val afterStatus = if (preStatus.isInterrupted) {
                        AccessibilityGraceManager.checkAccessibilityState(app)
                    } else {
                        preStatus
                    }
                    if (!afterStatus.isInterrupted) {
                        Log.i(TAG, "Accessibility restored and connected. Removing floating overlay.")
                        hide()
                        return
                    }
                }

                // 2. Query active foreground app to check eligibility / settings exclusion
                val currentPkg = HardwareDeviceVerifier.detectActiveForegroundApp(app)
                    ?: UsageAccessMonitor.foreground().packageName.orEmpty()

                val screenInteractive = HardwareDeviceVerifier.isMonitoringScreenAvailable(app)
                val inOwnApp = currentPkg.isNotBlank() && currentPkg == app.packageName
                val shouldHideForScreen = !screenInteractive || inOwnApp || isSettingsPackage(currentPkg) || !isPackageEligible(app, currentPkg)

                if (shouldHideForScreen) {
                    if (rootView?.visibility != View.GONE) {
                        rootView?.visibility = View.GONE
                    }
                } else {
                    if (rootView?.visibility != View.VISIBLE) {
                        rootView?.visibility = View.VISIBLE
                    }
                }

                // 3. Compute remaining/overdue time using monotonic clock & persisted state
                val status = AccessibilityGraceManager.getUiStatus(app)
                val effectiveMs = status.effectiveCountdownMs
                lastKnownRemainingMs = effectiveMs

                updateViewContent(effectiveMs, status)

                // 4. Trigger centered warning overlay when grace period completes (at 00:00 and overdue)
                if (effectiveMs <= 0L && !shouldHideForScreen && currentPkg.isNotBlank() &&
                    TargetAppMonitoringPolicy.isTargetPackage(currentPkg)) {
                    AccessibilityWarningOverlay.showOrUpdate(app, currentPkg)
                }

                mainHandler?.postDelayed(this, 1000L)
            }
        }
        tickRunnable = runnable
        mainHandler?.postDelayed(runnable, 1000L)
    }

    private fun stopTicker() {
        tickRunnable?.let { mainHandler?.removeCallbacks(it) }
        tickRunnable = null
    }

    private fun handlePillTap(context: Context) {
        val app = context.applicationContext
        val status = AccessibilityGraceManager.getUiStatus(app)
        val currentPkg = HardwareDeviceVerifier.detectActiveForegroundApp(app)
            ?: UsageAccessMonitor.foreground().packageName.orEmpty()

        if (status.effectiveCountdownMs <= 0L && currentPkg.isNotBlank() &&
            TargetAppMonitoringPolicy.isTargetPackage(currentPkg)) {
            // Overdue state over target app: reopen centered warning modal
            AccessibilityWarningOverlay.showOrUpdate(app, currentPkg)
        } else {
            openAccessibilitySettings(context)
        }
    }

    private fun openAccessibilitySettings(context: Context) {
        val now = SystemClock.uptimeMillis()
        if (now - lastSettingsTapMs < 1000L) return
        lastSettingsTapMs = now

        val app = context.applicationContext
        val status = AccessibilityGraceManager.getUiStatus(app)
        val action = if (status.missingAccessType == AccessibilityGraceManager.MISSING_TYPE_USAGE_ACCESS) {
            Settings.ACTION_USAGE_ACCESS_SETTINGS
        } else {
            Settings.ACTION_ACCESSIBILITY_SETTINGS
        }

        try {
            val intent = Intent(action).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            app.startActivity(intent)
            Toast.makeText(
                app,
                "StrictRoutines • Turn ON Accessibility (if Restricted: App Info → ⋮ → Allow restricted settings)",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch accessibility settings: ${e.message}")
            try {
                app.startActivity(Intent(Settings.ACTION_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                })
            } catch (_: Exception) {}
        }
    }

    private fun getStatusBarHeight(context: Context): Int {
        var result = 0
        val resourceId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resourceId > 0) {
            result = context.resources.getDimensionPixelSize(resourceId)
        }
        val density = context.resources.displayMetrics.density
        return if (result > 0) result else (32 * density).toInt()
    }

    private fun getNavigationBarHeight(context: Context): Int {
        var result = 0
        val resourceId = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        if (resourceId > 0) {
            result = context.resources.getDimensionPixelSize(resourceId)
        }
        val density = context.resources.displayMetrics.density
        return if (result > 0) result else (48 * density).toInt()
    }
}
