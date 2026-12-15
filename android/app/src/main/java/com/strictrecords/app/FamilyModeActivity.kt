@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Dedicated full-screen Android Family Mode experience styled in the calm EverydayIsUseful
 * coastal visual language across both Light Mode (Summer Day) and Dark Mode (Tropical Monsoon).
 *
 * Preserves all existing lock-screen integration, countdown ring, start/end interval,
 * microphone privacy badge, and Windows PC inactivity verification logic.
 */
class FamilyModeActivity : Activity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(EverydayTropicalTheme.compactDisplayContext(newBase))
    }

    private val handler = Handler(Looper.getMainLooper())
    private var isDestroyedActivity = false

    // Views
    private lateinit var rootLayout: FrameLayout
    private lateinit var backdropView: TropicalDesignComponents.TropicalBackdropView
    private lateinit var contentColumn: LinearLayout
    private lateinit var lockIcon: ImageView
    private lateinit var timeText: TextView
    private lateinit var dateText: TextView
    private lateinit var ringSection: LinearLayout
    private lateinit var ringView: FamilyModeCountdownRingView
    private lateinit var countdownDigits: TextView
    private lateinit var durationSubtitle: TextView
    private lateinit var mainMessageText: TextView
    private lateinit var supportingMessageText: TextView
    private lateinit var micBadgeButton: TextView
    private lateinit var endButton: TextView
    private lateinit var brandingText: TextView
    private lateinit var interruptionCard: LinearLayout
    private lateinit var interruptionDetailsText: TextView

    // Configuration views (shown when no active session)
    private lateinit var configSection: LinearLayout
    private lateinit var configHeading: TextView
    private lateinit var configSubtitle: TextView
    private lateinit var pcStatusPill: TextView
    private lateinit var btnActivate: TextView
    private lateinit var selectedDurationText: TextView
    private lateinit var intervalPreviewText: TextView
    private var selectedMinutes = 90 // Default 1h 30m
    private val durations = listOf(30 to "30 min", 60 to "1 hour", 90 to "1h 30m", 120 to "2 hours")
    private val chipViews = mutableListOf<TextView>()

    private val themeListener: (EverydayTropicalTheme.ThemeMode) -> Unit = {
        runOnUiThread {
            if (!isDestroyedActivity && !isFinishing) {
                applyThemeStyles()
                refreshUi()
            }
        }
    }

    private val updateRunnable = object : Runnable {
        override fun run() {
            if (isDestroyedActivity) return
            refreshUi()
            handler.postDelayed(this, 1000L)
        }
    }

    private var syncCounter = 0

    private fun applySystemBars() {
        val isLight = EverydayTropicalTheme.isLight(this)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.decorView.post {
                runCatching {
                    window.insetsController?.setSystemBarsAppearance(if (isLight) mask else 0, mask)
                }
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EverydayTropicalTheme.ensureInitialized(this)

        // Show when locked & turn screen on where supported (without bypassing keyguard)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        applySystemBars()
        buildUi()
        applyThemeStyles()
        refreshUi()
        EverydayTropicalTheme.addListener(themeListener)
    }

    override fun onResume() {
        super.onResume()
        if (::backdropView.isInitialized) backdropView.onHostResume()
        applyThemeStyles()
        FamilyModeManager.reconcile(this, "activity_resume")
        FamilyModeManager.syncWithBackend(this) {
            runOnUiThread { refreshUi() }
        }
        handler.removeCallbacks(updateRunnable)
        handler.post(updateRunnable)
    }

    override fun onPause() {
        super.onPause()
        if (::backdropView.isInitialized) backdropView.onHostPause()
        handler.removeCallbacks(updateRunnable)
    }

    override fun onDestroy() {
        EverydayTropicalTheme.removeListener(themeListener)
        super.onDestroy()
        isDestroyedActivity = true
        handler.removeCallbacks(updateRunnable)
    }

    private fun dp(value: Float): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun buildUi() {
        rootLayout = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // 1. Calm painted tropical coastal scenery backdrop
        backdropView = TropicalDesignComponents.TropicalBackdropView(
            this,
            EverydayTropicalTheme.TropicalScene.FAMILY_MODE
        ).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        rootLayout.addView(backdropView)

        // Main content column (adaptive max width for tablets/foldables)
        val maxW = dp(520f)
        val screenW = resources.displayMetrics.widthPixels
        contentColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24f), dp(48f), dp(24f), dp(32f))
            layoutParams = FrameLayout.LayoutParams(
                if (screenW > maxW) maxW else ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_HORIZONTAL
            )
        }

        rootLayout.setOnApplyWindowInsetsListener { _, insets ->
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
            contentColumn.setPadding(dp(24f), topInset + dp(24f), dp(24f), bottomInset + dp(24f))
            insets
        }

        // TOP SECTION: Lock Icon, Clock Time, Date
        val topSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        lockIcon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_lock_lock)
            contentDescription = "Family Mode lock screen active"
            layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply {
                bottomMargin = dp(8f)
            }
        }
        topSection.addView(lockIcon)

        // Large Clock Time (e.g. "4:47 PM")
        timeText = TextView(this).apply {
            textSize = 44f
            typeface = EverydayTropicalTheme.monoBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        topSection.addView(timeText)

        // Date (e.g. "Friday, Nov 13")
        dateText = TextView(this).apply {
            textSize = 15.5f
            typeface = EverydayTropicalTheme.sansBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            setPadding(0, dp(4f), 0, 0)
        }
        topSection.addView(dateText)

        contentColumn.addView(topSection)

        // Spacer between Top and Center Section
        contentColumn.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        })

        // ════════════════════════════════════════════════════════
        // SECTION A: ACTIVE COUNTDOWN EXPERIENCE
        // ════════════════════════════════════════════════════════
        ringSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        val ringContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(232f), dp(232f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }

        ringView = FamilyModeCountdownRingView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        ringContainer.addView(ringView)

        val ringCenterColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        countdownDigits = TextView(this).apply {
            textSize = 36f
            typeface = EverydayTropicalTheme.monoBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        ringCenterColumn.addView(countdownDigits)

        durationSubtitle = TextView(this).apply {
            textSize = 13.5f
            typeface = EverydayTropicalTheme.sansRegular(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            setPadding(0, dp(4f), 0, 0)
        }
        ringCenterColumn.addView(durationSubtitle)

        ringContainer.addView(ringCenterColumn)
        ringSection.addView(ringContainer)

        ringSection.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(22f))
        })

        mainMessageText = TextView(this).apply {
            textSize = 24f
            typeface = EverydayTropicalTheme.serifBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            text = "Family Time in Progress"
        }
        ringSection.addView(mainMessageText)

        supportingMessageText = TextView(this).apply {
            textSize = 14.5f
            typeface = EverydayTropicalTheme.sansRegular(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(8f), dp(16f), 0)
            text = "Keep your phone down.\nBe present with your family."
            setLineSpacing(dp(3f).toFloat(), 1f)
        }
        ringSection.addView(supportingMessageText)

        interruptionCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(12f), dp(14f), dp(12f), 0)
            }
        }
        interruptionDetailsText = TextView(this).apply {
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            setLineSpacing(dp(2f).toFloat(), 1f)
        }
        interruptionCard.addView(interruptionDetailsText)
        ringSection.addView(interruptionCard)
        contentColumn.addView(ringSection)

        // ════════════════════════════════════════════════════════
        // SECTION B: CONFIGURATION & SCHEDULER VIEW (when inactive)
        // ════════════════════════════════════════════════════════
        configSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18f), dp(18f), dp(18f), dp(18f))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            visibility = View.GONE
        }

        configHeading = TextView(this).apply {
            text = "Reserve Family Time"
            textSize = 24f
            typeface = EverydayTropicalTheme.serifBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
        }
        configSection.addView(configHeading)

        configSubtitle = TextView(this).apply {
            text = "Reserve dedicated uninterrupted time for your family.\nHourly proof checkpoints and phone monitoring pause during this block.\nWindows PC inactivity is verified."
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(8f), dp(10f), dp(14f))
            setLineSpacing(dp(3f).toFloat(), 1f)
        }
        configSection.addView(configSubtitle)

        // Duration Chips (>=48dp accessible touch targets, >=13sp)
        val chipContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12f)
            }
        }
        chipViews.clear()
        durations.forEach { (mins, label) ->
            val chip = TextView(this).apply {
                text = label
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansBold(this@FamilyModeActivity)
                minimumHeight = dp(48f)
                gravity = Gravity.CENTER
                contentDescription = "Select family duration $label"
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(dp(3f), 0, dp(3f), 0)
                }
                setOnClickListener {
                    selectedMinutes = mins
                    updateChipsUi()
                }
            }
            chipViews.add(chip)
            chipContainer.addView(chip)
        }
        configSection.addView(chipContainer)

        selectedDurationText = TextView(this).apply {
            text = "Selected Duration: 1h 30m"
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(4f))
        }
        configSection.addView(selectedDurationText)

        intervalPreviewText = TextView(this).apply {
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.monoRegular(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(14f))
        }
        configSection.addView(intervalPreviewText)

        // PC Status pill
        val reg = StrictRecordsLocalDb.getInstance(this).getDeviceRegistration()
        val pcName = reg?.optString("paired_pc_name")?.takeIf { it.isNotBlank() } ?: "Windows Lok PC"
        pcStatusPill = TextView(this).apply {
            text = "Connected Inactivity Monitor: $pcName ✓"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(16f)
            }
        }
        configSection.addView(pcStatusPill)

        // Big Activate Now Button with confirmation
        btnActivate = TextView(this).apply {
            text = "Start Family Mode Now"
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            minimumHeight = dp(52f)
            contentDescription = "Start Family Mode"
            setPadding(dp(32f), dp(13f), dp(32f), dp(13f))
            layoutParams = LinearLayout.LayoutParams(
                dp(270f),
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(4f)
            }
            setOnClickListener {
                val durLabel = FamilyModeRules.formatDurationSubtitle(selectedMinutes)
                TropicalDesignComponents.confirmationDialog(
                    context = this@FamilyModeActivity,
                    title = "Start Family Mode?",
                    message = "Begin a $durLabel Family Mode block now? Hourly checkpoints pause while Windows PC inactivity is monitored.",
                    confirmLabel = "Start Now"
                ) {
                    FamilyModeManager.startImmediateSession(this@FamilyModeActivity, selectedMinutes) {
                        runOnUiThread { refreshUi() }
                    }
                }
            }
        }
        configSection.addView(btnActivate)
        contentColumn.addView(configSection)

        // Spacer before bottom
        contentColumn.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        })

        // Microphone Privacy Badge Button (>=48dp touch target, >=13sp)
        micBadgeButton = TextView(this).apply {
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            minimumHeight = dp(48f)
            contentDescription = "Open Android Microphone Access privacy setting"
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(16f)
            }
            setOnClickListener {
                try {
                    startActivity(FamilyMicrophonePrivacyHelper.createPrivacySettingsIntent())
                } catch (_: Exception) {
                    Toast.makeText(this@FamilyModeActivity, "Open Android Privacy or Quick Settings to toggle Microphone Access", Toast.LENGTH_SHORT).show()
                }
            }
        }
        contentColumn.addView(micBadgeButton)

        // BOTTOM ACTION: "End Family Mode" Button with confirmation
        endButton = TextView(this).apply {
            text = "End Family Mode"
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(this@FamilyModeActivity)
            gravity = Gravity.CENTER
            minimumHeight = dp(52f)
            contentDescription = "End Family Mode"
            setPadding(dp(32f), dp(13f), dp(32f), dp(13f))
            layoutParams = LinearLayout.LayoutParams(
                dp(260f),
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(16f)
            }
            setOnClickListener {
                val session = FamilyModeManager.getCurrentSession(this@FamilyModeActivity)
                if (session != null && session.status == FamilyModeRules.STATUS_INTERRUPTED_PC_ACTIVITY) {
                    FamilyModeManager.clearSession(this@FamilyModeActivity)
                    finish()
                } else {
                    TropicalDesignComponents.confirmationDialog(
                        context = this@FamilyModeActivity,
                        title = "End Family Mode Early?",
                        message = "Ending Family Mode resumes normal hourly proof checkpoints and monitoring according to your schedule.",
                        confirmLabel = "End Session",
                        cancelLabel = "Continue Family Time",
                        isDestructive = true
                    ) {
                        FamilyModeManager.endActiveSession(this@FamilyModeActivity, "User clicked End Family Mode") {
                            runOnUiThread {
                                Toast.makeText(this@FamilyModeActivity, "Family Mode Ended", Toast.LENGTH_SHORT).show()
                                finish()
                            }
                        }
                    }
                }
            }
        }
        contentColumn.addView(endButton)

        // BRANDING: "StrictRecords"
        brandingText = TextView(this).apply {
            text = "StrictRecords"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            letterSpacing = 0.14f
            typeface = EverydayTropicalTheme.serifRegular(this@FamilyModeActivity)
            gravity = Gravity.CENTER
        }
        contentColumn.addView(brandingText)

        rootLayout.addView(contentColumn)
        setContentView(rootLayout)
        rootLayout.requestApplyInsets()
    }

    private fun updateChipsUi() {
        val p = EverydayTropicalTheme.palette(this)
        chipViews.forEachIndexed { idx, cv ->
            val (mins, _) = durations[idx]
            val isSel = mins == selectedMinutes
            cv.setTextColor(Color.parseColor(if (isSel) p.onForest else p.textPrimary))
            cv.background = GradientDrawable().apply {
                setColor(Color.parseColor(if (isSel) p.surfaceForest else p.surfaceAlt))
                setStroke(dp(1f), Color.parseColor(if (isSel) p.accentGold else p.border))
                cornerRadius = dp(99f).toFloat()
            }
        }
        selectedDurationText.text = "Selected Duration: ${FamilyModeRules.formatDurationSubtitle(selectedMinutes).removePrefix("of ").trim()}"
        updateIntervalPreview()
    }

    private fun applyThemeStyles() {
        val p = EverydayTropicalTheme.palette(this)
        applySystemBars()
        backdropView.applyScene(EverydayTropicalTheme.TropicalScene.FAMILY_MODE, force = true)
        ringView.refreshThemeColors()

        lockIcon.setColorFilter(Color.parseColor(p.accentGold))
        timeText.setTextColor(Color.parseColor(p.textPrimary))
        dateText.setTextColor(Color.parseColor(p.textSecondary))
        countdownDigits.setTextColor(Color.parseColor(p.textPrimary))
        durationSubtitle.setTextColor(Color.parseColor(p.textSecondary))
        mainMessageText.setTextColor(Color.parseColor(p.textPrimary))
        supportingMessageText.setTextColor(Color.parseColor(p.textSecondary))

        interruptionCard.background = GradientDrawable().apply {
            setColor(Color.parseColor(p.errorSoft))
            setStroke(dp(1f), Color.parseColor(p.error))
            cornerRadius = dp(16f).toFloat()
        }
        interruptionDetailsText.setTextColor(Color.parseColor(p.error))

        configSection.background = TropicalDesignComponents.cardDrawable(
            this,
            fillHex = p.surface,
            strokeHex = p.border,
            cornerDp = 20f
        )
        configHeading.setTextColor(Color.parseColor(p.textPrimary))
        configSubtitle.setTextColor(Color.parseColor(p.textSecondary))
        selectedDurationText.setTextColor(Color.parseColor(p.accentGold))
        intervalPreviewText.setTextColor(Color.parseColor(p.textSecondary))

        pcStatusPill.setTextColor(Color.parseColor(p.green))
        pcStatusPill.background = GradientDrawable().apply {
            setColor(Color.parseColor(p.greenSoft))
            setStroke(dp(1f), Color.parseColor(p.green))
            cornerRadius = dp(99f).toFloat()
        }

        btnActivate.setTextColor(Color.parseColor(p.onForest))
        btnActivate.background = GradientDrawable().apply {
            setColor(Color.parseColor(p.surfaceForest))
            setStroke(dp(1.2f), Color.parseColor(p.accentGold))
            cornerRadius = dp(99f).toFloat()
        }

        micBadgeButton.background = GradientDrawable().apply {
            setColor(Color.parseColor(p.surface))
            setStroke(dp(1f), Color.parseColor(p.border))
            cornerRadius = dp(99f).toFloat()
        }

        endButton.setTextColor(Color.parseColor(p.textPrimary))
        endButton.background = GradientDrawable().apply {
            setColor(Color.parseColor(p.surface))
            setStroke(dp(1f), Color.parseColor(p.borderFocus))
            cornerRadius = dp(99f).toFloat()
        }

        brandingText.setTextColor(Color.parseColor(p.textDim))
        updateChipsUi()
    }

    private fun updateIntervalPreview() {
        val nowMs = System.currentTimeMillis()
        val endMs = nowMs + selectedMinutes * 60 * 1000L
        val startFormatted = FamilyModeRules.formatClockTime(nowMs)
        val endFormatted = FamilyModeRules.formatClockTime(endMs)
        intervalPreviewText.text = "Interval: $startFormatted – $endFormatted (Asia/Kolkata)"
    }

    private fun refreshUi() {
        val p = EverydayTropicalTheme.palette(this)
        val nowMs = System.currentTimeMillis()
        timeText.text = FamilyModeRules.formatClockTime(nowMs)
        dateText.text = FamilyModeRules.formatDate(nowMs)

        val session = FamilyModeManager.getCurrentSession(this)

        // Sync with backend every 5 seconds
        syncCounter++
        if (syncCounter % 5 == 0) {
            FamilyModeManager.syncWithBackend(this)
        }

        // Update microphone privacy badge
        val micStatus = FamilyMicrophonePrivacyHelper.checkPrivacyState(this)
        micBadgeButton.text = FamilyMicrophonePrivacyHelper.getDisplayBadgeText(micStatus)
        val micColor = if (micStatus == FamilyModeRules.MIC_ENABLED) p.green else p.amber
        micBadgeButton.setTextColor(Color.parseColor(micColor))

        if (session == null || !FamilyModeRules.isActive(session, nowMs)) {
            // Check if interrupted
            if (session != null && session.status == FamilyModeRules.STATUS_INTERRUPTED_PC_ACTIVITY) {
                ringSection.visibility = View.VISIBLE
                configSection.visibility = View.GONE
                endButton.visibility = View.VISIBLE
                showInterruptionState(session)
            } else {
                // Inactive: Show reservation and activation configuration screen
                ringSection.visibility = View.GONE
                configSection.visibility = View.VISIBLE
                endButton.visibility = View.GONE
                updateIntervalPreview()
            }
            return
        }

        // Active Family Mode
        ringSection.visibility = View.VISIBLE
        configSection.visibility = View.GONE
        endButton.visibility = View.VISIBLE
        interruptionCard.visibility = View.GONE
        countdownDigits.textSize = 36f
        mainMessageText.text = "Family Time in Progress"
        mainMessageText.setTextColor(Color.parseColor(p.textPrimary))
        supportingMessageText.text = "Keep your phone down.\nBe present with your family."
        endButton.text = "End Family Mode"

        val remainingMs = FamilyModeRules.remainingMs(session, nowMs)
        val progress = FamilyModeRules.progress(session, nowMs)

        countdownDigits.text = FamilyModeRules.formatRemaining(remainingMs)
        durationSubtitle.text = FamilyModeRules.formatDurationSubtitle(session.durationMinutes)
        ringView.setProgress(progress, false)

        if (remainingMs <= 0) {
            FamilyModeManager.reconcile(this, "timer_expired")
        }
    }

    private fun showInterruptionState(session: FamilyModeRules.Session) {
        val p = EverydayTropicalTheme.palette(this)
        val interruption = FamilyModeRules.parseInterruption(session)
        val app = interruption?.processName?.takeIf { it.isNotBlank() } ?: "computer application"
        val pc = interruption?.pcDeviceName?.takeIf { it.isNotBlank() } ?: "PC"
        val ts = interruption?.timestamp?.takeIf { it.isNotBlank() } ?: "recently"

        ringView.setProgress(1f, true)
        countdownDigits.text = "STOPPED"
        countdownDigits.textSize = 26f
        durationSubtitle.text = "PC Activity"

        mainMessageText.text = "Family Mode Interrupted"
        mainMessageText.setTextColor(Color.parseColor(p.error))
        supportingMessageText.text = "PC activity detected. Family Mode has ended."

        interruptionCard.visibility = View.VISIBLE
        interruptionDetailsText.text = "Detected at: $ts\nActive App: $app\nDevice: $pc\nRegular schedule has resumed."

        endButton.text = "Return to Routine"
    }
}
