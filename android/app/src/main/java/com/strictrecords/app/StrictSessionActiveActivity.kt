@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * StrictRecords — Active Strict Session Companion Screen.
 *
 * Exclusively provides device activity, app usage monitoring, and phone lock/unlock status.
 * Contains ZERO camera previews, video streaming, or microphone proctoring controls.
 *
 * Visual design follows the EverydayIsUseful tropical system (deep forest-green surfaces,
 * restrained antique-gold accents, high-readability numeric typography, minimal scenic distraction)
 * across both Light Mode (Summer Day) and Dark Mode (Tropical Monsoon).
 */
class StrictSessionActiveActivity : Activity() {

    private val palette get() = EverydayTropicalTheme.palette(this)
    private val CLR_BG get() = palette.bg
    private val CLR_SURFACE get() = palette.surface
    private val CLR_SURFACE_ALT get() = palette.surfaceAlt
    private val CLR_BORDER get() = palette.border
    private val CLR_TEXT_PRIMARY get() = palette.textPrimary
    private val CLR_TEXT_SECONDARY get() = palette.textSecondary
    private val CLR_TEXT_MUTED get() = palette.textDim
    private val CLR_GOLD get() = palette.accentGold
    private val CLR_GREEN get() = palette.green
    private val CLR_TEAL get() = palette.teal
    private val CLR_AMBER get() = palette.amber
    private val CLR_RED get() = palette.error

    private val handler = Handler(Looper.getMainLooper())
    private var sessionStartMs: Long = 0L

    // UI View references for live updates
    private lateinit var backdropView: TropicalDesignComponents.TropicalBackdropView
    private lateinit var rootLayout: LinearLayout
    private lateinit var tvBrandLabel: TextView
    private lateinit var tvTitleLabel: TextView
    private lateinit var timerCard: LinearLayout
    private lateinit var tvTimerHeaderLabel: TextView
    private lateinit var tvSessionId: TextView
    private lateinit var tvTimer: TextView
    private lateinit var tvWindowsStatus: TextView
    private lateinit var activityCard: LinearLayout
    private lateinit var tvActivityHeader: TextView
    private val statusLabelViews = mutableListOf<TextView>()
    private val statusValueViews = mutableListOf<TextView>()
    private lateinit var tvAppUsageStatus: TextView
    private lateinit var tvPhoneLockStatus: TextView
    private lateinit var tvLastActivity: TextView
    private lateinit var tvLastUnlock: TextView
    private lateinit var tvLastSync: TextView
    private lateinit var tvPhaseBadge: TextView
    private lateinit var tvPhasePolicy: TextView
    private lateinit var btnGrantUsage: Button
    private lateinit var btnMinimize: Button
    private lateinit var geminiFloatingHelpButton: GeminiFloatingHelpButton

    private val themeListener: (EverydayTropicalTheme.ThemeMode) -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                applyThemeStyles()
                updateUiState()
            }
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    private fun roundedSurface(
        fillHex: String = CLR_SURFACE,
        cornerDp: Int = 16,
        strokeHex: String = CLR_BORDER,
        strokeDp: Int = 1
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Color.parseColor(fillHex))
        cornerRadius = dp(cornerDp).toFloat()
        if (strokeDp > 0) {
            setStroke(dp(strokeDp), Color.parseColor(strokeHex))
        }
    }

    private fun styleStatusPill(pill: TextView, textColorHex: String, bgHex: String, borderHex: String = textColorHex) {
        pill.setTextColor(Color.parseColor(textColorHex))
        pill.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.parseColor(bgHex))
            setStroke(dp(1), Color.parseColor(borderHex))
            cornerRadius = dp(99).toFloat()
        }
    }

    private fun statusPill(textVal: String, textColorHex: String, bgHex: String): TextView {
        return TextView(this).apply {
            text = textVal
            textSize = 10f
            typeface = EverydayTropicalTheme.sansBold(this@StrictSessionActiveActivity)
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
            includeFontPadding = false
            setPadding(dp(11), dp(5), dp(11), dp(5))
            styleStatusPill(this, textColorHex, bgHex)
        }
    }

    private fun applySystemBars() {
        val isLight = palette.isLight
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && window.peekDecorView() != null) {
            window.setDecorFitsSystemWindows(false)
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            runCatching {
                window.insetsController?.setSystemBarsAppearance(if (isLight) mask else 0, mask)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EverydayTropicalTheme.ensureInitialized(this)

        sessionStartMs = SystemClock.elapsedRealtime()

        val rootFrame = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        backdropView = TropicalDesignComponents.TropicalBackdropView(
            this,
            EverydayTropicalTheme.TropicalScene.STRICT_SESSION
        ).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        rootFrame.addView(backdropView)

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val centerWrap = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val maxW = dp(560)
        val screenW = resources.displayMetrics.widthPixels
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(32))
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                if (screenW > maxW) maxW else ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL
            )
        }

        // Inset safety for Android 15/16 edge-to-edge
        rootFrame.setOnApplyWindowInsetsListener { _, insets ->
            val topInset: Int
            val bottomInset: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val top = insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
                val bot = insets.getInsets(WindowInsets.Type.navigationBars())
                topInset = top.top
                bottomInset = bot.bottom
            } else {
                @Suppress("DEPRECATION")
                topInset = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottomInset = insets.systemWindowInsetBottom
            }
            rootLayout.setPadding(dp(20), topInset + dp(20), dp(20), bottomInset + dp(28))
            if (::geminiFloatingHelpButton.isInitialized) {
                geminiFloatingHelpButton.updateBottomInsetOffset(bottomInset + dp(16), dp(16))
            }
            insets
        }

        centerWrap.addView(rootLayout)
        scrollView.addView(centerWrap)
        rootFrame.addView(scrollView)

        geminiFloatingHelpButton = GeminiFloatingHelpButton(this) {
            GeminiHelpChatSheet.open(
                context = this,
                screen = GeminiHelpChatModels.ScreenContext.STRICT_SESSION
            )
        }.apply {
            setScreenContext(GeminiHelpChatModels.ScreenContext.STRICT_SESSION)
        }
        rootFrame.addView(geminiFloatingHelpButton)

        // ── 1. Header Row ──
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(18)
            }
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(10)
            }
        }
        tvBrandLabel = TextView(this).apply {
            text = "STRICT RECORDS"
            textSize = 10f
            typeface = EverydayTropicalTheme.sansBold(this@StrictSessionActiveActivity)
            letterSpacing = 0.10f
        }
        titleCol.addView(tvBrandLabel)

        tvTitleLabel = TextView(this).apply {
            text = "Strict Session Active"
            textSize = 22f
            typeface = EverydayTropicalTheme.serifBold(this@StrictSessionActiveActivity)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
        }
        titleCol.addView(tvTitleLabel)
        headerRow.addView(titleCol)

        tvPhaseBadge = statusPill("FOCUS ACTIVE", CLR_GOLD, palette.accentGoldSoft)
        headerRow.addView(tvPhaseBadge)
        rootLayout.addView(headerRow)

        // ── 2. Session Timer & ID Card (Deep Forest Focus Surface + Gold Border) ──
        timerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        }

        val timerHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        tvTimerHeaderLabel = TextView(this).apply {
            text = "SESSION TIMER"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(this@StrictSessionActiveActivity)
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        timerHeader.addView(tvTimerHeaderLabel)

        tvWindowsStatus = statusPill("Windows: Connected", CLR_GREEN, palette.greenSoft)
        timerHeader.addView(tvWindowsStatus)
        timerCard.addView(timerHeader)

        tvTimer = TextView(this).apply {
            text = "00:00:00"
            textSize = 40f
            typeface = EverydayTropicalTheme.monoBold(this@StrictSessionActiveActivity)
            letterSpacing = 0.03f
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
                bottomMargin = dp(6)
            }
        }
        timerCard.addView(tvTimer)

        tvSessionId = TextView(this).apply {
            text = "Session: " + (AndroidStrictMonitoringService.currentSessionId.ifBlank { "Initializing..." })
            textSize = 11f
            typeface = EverydayTropicalTheme.monoRegular(this@StrictSessionActiveActivity)
        }
        timerCard.addView(tvSessionId)

        tvPhasePolicy = TextView(this).apply {
            text = "Phone usage prohibited during Focus Session"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(this@StrictSessionActiveActivity)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        timerCard.addView(tvPhasePolicy)
        rootLayout.addView(timerCard)

        // ── 3. Device Activity Monitoring Card ──
        activityCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            }
        }

        tvActivityHeader = TextView(this).apply {
            text = "DEVICE ACTIVITY & MONITORING"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(this@StrictSessionActiveActivity)
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        activityCard.addView(tvActivityHeader)

        fun addStatusRow(label: String, initialValue: String): TextView {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                }
            }
            val lblView = TextView(this).apply {
                text = label
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansRegular(this@StrictSessionActiveActivity)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            statusLabelViews.add(lblView)
            row.addView(lblView)

            val valView = TextView(this).apply {
                text = initialValue
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansBold(this@StrictSessionActiveActivity)
            }
            statusValueViews.add(valView)
            row.addView(valView)
            activityCard.addView(row)
            return valView
        }

        tvAppUsageStatus = addStatusRow("App Usage Monitoring", "Monitoring")
        tvPhoneLockStatus = addStatusRow("Phone Lock Status", "Unlocked")
        tvLastActivity = addStatusRow("Last Activity", "StrictRecords")
        tvLastUnlock = addStatusRow("Last Unlock", "None")
        tvLastSync = addStatusRow("Last Synchronization", "Connecting...")

        rootLayout.addView(activityCard)

        // ── 4. Grant Usage Access button (conditional) ──
        btnGrantUsage = Button(this).apply {
            text = "Grant Usage Access Permission"
            isAllCaps = false
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(this@StrictSessionActiveActivity)
            visibility = if (StrictSessionUsageMonitor.hasUsagePermission(this@StrictSessionActiveActivity)) View.GONE else View.VISIBLE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply {
                bottomMargin = dp(12)
            }
            setOnClickListener {
                StrictSessionUsageMonitor.openUsageAccessSettings(this@StrictSessionActiveActivity)
            }
        }
        rootLayout.addView(btnGrantUsage)

        // ── 5. Minimize Button ──
        btnMinimize = Button(this).apply {
            text = "Minimize to Background"
            isAllCaps = false
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(this@StrictSessionActiveActivity)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
            setOnClickListener {
                moveTaskToBack(true)
            }
        }
        rootLayout.addView(btnMinimize)

        setContentView(rootFrame)
        applyThemeStyles()
        rootFrame.requestApplyInsets()
        EverydayTropicalTheme.addListener(themeListener)
    }

    private fun applyThemeStyles() {
        val p = palette
        applySystemBars()
        backdropView.applyScene(EverydayTropicalTheme.TropicalScene.STRICT_SESSION, force = true)

        tvBrandLabel.setTextColor(Color.parseColor(p.accentGold))
        tvTitleLabel.setTextColor(Color.parseColor(p.textPrimary))

        // Focus timer card uses deep forest-green surface in both themes for calm authoritative focus
        val focusFill = if (p.isLight) p.surfaceForest else "#E013271E"
        val focusPrimary = p.onForest
        val focusSecondary = if (p.isLight) "#D6DFD8" else p.textSecondary
        timerCard.background = roundedSurface(focusFill, 18, p.accentGold, 1)
        tvTimerHeaderLabel.setTextColor(Color.parseColor(focusSecondary))
        tvTimer.setTextColor(Color.parseColor(focusPrimary))
        tvSessionId.setTextColor(Color.parseColor(focusSecondary))

        activityCard.background = roundedSurface(p.surface, 18, p.border, 1)
        tvActivityHeader.setTextColor(Color.parseColor(p.accentGold))
        statusLabelViews.forEach { it.setTextColor(Color.parseColor(p.textSecondary)) }
        statusValueViews.forEach { it.setTextColor(Color.parseColor(p.textPrimary)) }

        btnGrantUsage.setTextColor(Color.parseColor(p.onAccent))
        btnGrantUsage.background = roundedSurface(p.accentGold, 99, p.borderFocus, 1)

        btnMinimize.setTextColor(Color.parseColor(p.textPrimary))
        btnMinimize.background = roundedSurface(p.surfaceSolid, 99, p.border, 1)
    }

    private val liveUpdateRunnable = object : Runnable {
        override fun run() {
            updateUiState()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::backdropView.isInitialized) backdropView.onHostResume()
        applyThemeStyles()
        updateUiState()
        handler.post(liveUpdateRunnable)
    }

    override fun onPause() {
        super.onPause()
        if (::backdropView.isInitialized) backdropView.onHostPause()
        handler.removeCallbacks(liveUpdateRunnable)
    }

    override fun onDestroy() {
        EverydayTropicalTheme.removeListener(themeListener)
        super.onDestroy()
    }

    private fun updateUiState() {
        val p = palette
        val sId = AndroidStrictMonitoringService.currentSessionId
        tvSessionId.text = "Session: " + (if (sId.isNotBlank()) sId else "Active")

        // Format elapsed timer
        val elapsedSec = (SystemClock.elapsedRealtime() - sessionStartMs) / 1000L
        val hours = elapsedSec / 3600
        val mins = (elapsedSec % 3600) / 60
        val secs = elapsedSec % 60
        tvTimer.text = String.format(Locale.US, "%02d:%02d:%02d", hours, mins, secs)

        // Windows status
        val isServiceRunning = AndroidStrictMonitoringService.isServiceRunning
        if (isServiceRunning) {
            tvWindowsStatus.text = "Windows: Connected"
            styleStatusPill(tvWindowsStatus, "#9CE2A6", "#1C3B2A", "#6FBC72")
        } else {
            tvWindowsStatus.text = "Windows: Standby"
            styleStatusPill(tvWindowsStatus, "#CBD6CD", "#1A2E25", "#4D6959")
        }

        // App usage permission & status
        val hasUsage = StrictSessionUsageMonitor.hasUsagePermission(this)
        btnGrantUsage.visibility = if (hasUsage) View.GONE else View.VISIBLE
        if (hasUsage) {
            tvAppUsageStatus.text = "Monitoring"
            tvAppUsageStatus.setTextColor(Color.parseColor(CLR_GREEN))
        } else {
            tvAppUsageStatus.text = "Permission Required"
            tvAppUsageStatus.setTextColor(Color.parseColor(CLR_AMBER))
        }

        // Phone lock status
        val lockStatus = StrictSessionUsageMonitor.phoneLockStatus
        tvPhoneLockStatus.text = lockStatus.lowercase().replaceFirstChar { it.uppercase() }
        tvPhoneLockStatus.setTextColor(Color.parseColor(if (lockStatus == "LOCKED") CLR_TEAL else CLR_GREEN))

        // Last activity
        val lastAct = StrictSessionUsageMonitor.lastActivityLabel.ifBlank {
            StrictSessionUsageMonitor.lastActivityPackage.ifBlank { "StrictRecords" }
        }
        tvLastActivity.text = lastAct
        tvLastActivity.setTextColor(Color.parseColor(CLR_TEXT_PRIMARY))

        // Last unlock time
        val unlockDisplay = StrictSessionUsageMonitor.lastUnlockTimeDisplay
        tvLastUnlock.text = if (unlockDisplay != "None") unlockDisplay else "None"
        tvLastUnlock.setTextColor(Color.parseColor(CLR_TEXT_PRIMARY))

        // Last synchronization time
        val lastSyncIso = StrictSessionUsageMonitor.lastSyncTimestampIso
        if (lastSyncIso.isNotBlank()) {
            try {
                val parsed = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).parse(lastSyncIso)
                if (parsed != null) {
                    tvLastSync.text = SimpleDateFormat("h:mm:ss a", Locale.US).format(parsed)
                } else {
                    tvLastSync.text = lastSyncIso
                }
            } catch (_: Exception) {
                tvLastSync.text = lastSyncIso
            }
        } else {
            tvLastSync.text = "Just now"
        }
        tvLastSync.setTextColor(Color.parseColor(CLR_TEXT_PRIMARY))

        // Current phase & policy
        val phase = AndroidStrictMonitoringService.currentSessionPhase
        val phoneAllowed = AndroidStrictMonitoringService.isPhoneUsageAllowed
        tvPhaseBadge.text = phase.replace("_", " ")
        val (badgeFg, badgeBg) = when (phase) {
            "FOCUS_ACTIVE" -> p.accentGold to p.accentGoldSoft
            "FOCUS_BUFFER" -> p.amber to p.amberSoft
            "PROOF_SUBMISSION_OPEN" -> p.green to p.greenSoft
            "APPROVED_EXAM_PROTECTION" -> p.teal to p.tealSoft
            "FAMILY_TIME" -> p.green to p.greenSoft
            else -> p.textSecondary to p.elevated
        }
        styleStatusPill(tvPhaseBadge, badgeFg, badgeBg)

        tvPhasePolicy.text = when (phase) {
            "FOCUS_ACTIVE" -> "Phone usage prohibited during Focus Session"
            "FOCUS_BUFFER" -> "Transition buffer: 2-minute allowed phone usage"
            "PROOF_SUBMISSION_OPEN" -> "Proof submission open: StrictRecords proof allowed"
            "APPROVED_EXAM_PROTECTION" -> "Approved examination protection active: notifications paused"
            "FAMILY_TIME" -> "Family time: normal phone access permitted"
            else -> if (phoneAllowed) "Phone usage allowed" else "Phone usage prohibited"
        }
        // High-contrast tint on dark forest timer card
        tvPhasePolicy.setTextColor(Color.parseColor(if (phoneAllowed) "#9CE2A6" else "#F2C97D"))

        if (::geminiFloatingHelpButton.isInitialized) {
            geminiFloatingHelpButton.refreshPolicyVisibility()
        }
        GeminiHelpChatSheet.dismissIfActiveForRestriction()
    }
}
