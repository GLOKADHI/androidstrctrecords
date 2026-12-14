package com.strictrecords.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.lang.ref.WeakReference

/**
 * Botanical UI components for the StrictRecords Accessibility Permission Reminder:
 * 1. Non-blocking Flash Card with 30-second countdown, expandable explanation, and Settings deep-link.
 * 2. Compact persistent Dashboard Status Card showing Active ✓ or Disabled + Enable Now.
 */
object AccessibilityPermissionFlashCardUi {

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeDialogRef: WeakReference<Dialog>? = null
    private var countdownTitleTvRef: WeakReference<TextView>? = null
    private var statusSubtitleTvRef: WeakReference<TextView>? = null
    private var statusBadgeTvRef: WeakReference<TextView>? = null
    private var returnedNoteTvRef: WeakReference<TextView>? = null
    private var tickRunnable: Runnable? = null

    /**
     * Crisp vector-drawn Accessibility emblem matching EverydayTropicalTheme.
     */
    private class AccessibilityEmblemView(
        context: Context,
        private val strokeColorHex: String,
        private val bgColorHex: String
    ) : View(context) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor(bgColorHex)
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor(strokeColorHex)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor(strokeColorHex)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val radius = (minOf(w, h) / 2f) - dp(context, 1.5f)
            strokePaint.strokeWidth = dp(context, 1.75f).toFloat()

            canvas.drawCircle(cx, cy, radius, fillPaint)
            canvas.drawCircle(cx, cy, radius, strokePaint)

            // Head
            canvas.drawCircle(cx, cy - radius * 0.42f, radius * 0.14f, headPaint)
            // Arms
            canvas.drawLine(
                cx - radius * 0.46f,
                cy - radius * 0.12f,
                cx + radius * 0.46f,
                cy - radius * 0.12f,
                strokePaint
            )
            // Spine + legs
            canvas.drawLine(cx, cy - radius * 0.20f, cx, cy + radius * 0.16f, strokePaint)
            canvas.drawLine(cx, cy + radius * 0.14f, cx - radius * 0.28f, cy + radius * 0.56f, strokePaint)
            canvas.drawLine(cx, cy + radius * 0.14f, cx + radius * 0.28f, cy + radius * 0.56f, strokePaint)
        }
    }

    private fun stopCountdownLoop() {
        tickRunnable?.let { mainHandler.removeCallbacks(it) }
        tickRunnable = null
    }

    fun dismissFlashCardIfShowing() {
        stopCountdownLoop()
        val dialog = activeDialogRef?.get()
        if (dialog != null && dialog.isShowing) {
            runCatching { dialog.dismiss() }
        }
        activeDialogRef = null
        countdownTitleTvRef = null
        statusSubtitleTvRef = null
        statusBadgeTvRef = null
        returnedNoteTvRef = null
    }

    private fun formatStatusText(state: AccessibilityServiceOperationalState): String = when (state) {
        AccessibilityServiceOperationalState.ENABLED -> "Accessibility Service — Enabled"
        AccessibilityServiceOperationalState.DISABLED -> "Accessibility Service — Disabled"
        AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL ->
            "Accessibility Service — Enabled (Not Operational)"
        AccessibilityServiceOperationalState.UNKNOWN -> "Accessibility Service — Status Unknown"
    }

    private fun formatTriggerCaption(reason: ReminderTriggerReason): String = when (reason) {
        ReminderTriggerReason.FIRST_ADMIN_LOGIN -> "Triggered after administrator login"
        ReminderTriggerReason.POINTS_RESET_ZERO -> "Triggered after confirmed points reset to 0"
        ReminderTriggerReason.SETTINGS_RETURN -> "Rechecked after returning from Settings"
        ReminderTriggerReason.NONE -> "App-monitoring permission check"
    }

    private fun formatCountdownLabel(decision: AccessibilityReminderDecision): String {
        return if (decision.countdownPaused) {
            "Paused · ${decision.countdownSecondsRemaining}s"
        } else {
            "Auto-collapses in ${decision.countdownSecondsRemaining}s"
        }
    }

    /**
     * Shows, updates, or auto-dismisses the Accessibility Permission Flash Card according to [decision].
     * Never opens a second overlapping dialog or traps the user.
     */
    fun syncFlashCard(
        activity: Activity,
        decision: AccessibilityReminderDecision,
        onStateUpdated: () -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        if (decision.state == AccessibilityServiceOperationalState.ENABLED || !decision.shouldShowFlashCard) {
            dismissFlashCardIfShowing()
            return
        }

        val existing = activeDialogRef?.get()
        if (existing != null && existing.isShowing) {
            val p = EverydayTropicalTheme.palette(activity)
            countdownTitleTvRef?.get()?.let { tv ->
                tv.text = formatCountdownLabel(decision)
                tv.setTextColor(Color.parseColor(if (decision.countdownPaused) p.accentGold else p.amber))
            }
            statusSubtitleTvRef?.get()?.text = formatStatusText(decision.state)
            statusBadgeTvRef?.get()?.text = when (decision.state) {
                AccessibilityServiceOperationalState.DISABLED -> "Disabled"
                AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL -> "Not Operational"
                AccessibilityServiceOperationalState.UNKNOWN -> "Unknown"
                AccessibilityServiceOperationalState.ENABLED -> "Active"
            }
            returnedNoteTvRef?.get()?.apply {
                visibility = if (decision.returnedStillDisabled) View.VISIBLE else View.GONE
            }
            ensureCountdownLoop(activity, onStateUpdated)
            return
        }

        val p = EverydayTropicalTheme.palette(activity)
        val dialog = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setCanceledOnTouchOutside(true)
        }

        val outer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 18f), dp(activity, 18f), dp(activity, 18f), dp(activity, 18f))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 22f).toFloat()
                setColor(Color.parseColor(p.surfaceSolid))
                setStroke(dp(activity, 1.25f), Color.parseColor(p.borderFocus))
            }
        }

        // Top row: Accessibility Icon + Trigger caption + 30s Countdown Pill
        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 12f) }
        }

        val emblem = AccessibilityEmblemView(activity, p.amber, p.amberSoft).apply {
            layoutParams = LinearLayout.LayoutParams(dp(activity, 34f), dp(activity, 34f)).apply {
                rightMargin = dp(activity, 10f)
            }
        }
        topRow.addView(emblem)

        val triggerCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(activity, 8f)
            }
        }
        triggerCol.addView(TextView(activity).apply {
            text = "Accessibility Permission Required"
            textSize = 16.5f
            typeface = EverydayTropicalTheme.serifBold(activity)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        triggerCol.addView(TextView(activity).apply {
            text = formatTriggerCaption(decision.triggerReason)
            textSize = 11.5f
            setTextColor(Color.parseColor(p.textSecondary))
        })
        topRow.addView(triggerCol)

        val countdownPill = TextView(activity).apply {
            text = formatCountdownLabel(decision)
            textSize = 11.5f
            typeface = EverydayTropicalTheme.monoBold(activity)
            setTextColor(Color.parseColor(if (decision.countdownPaused) p.accentGold else p.amber))
            setPadding(dp(activity, 10f), dp(activity, 5f), dp(activity, 10f), dp(activity, 5f))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 99f).toFloat()
                setColor(Color.parseColor(p.amberSoft))
                setStroke(dp(activity, 1f), Color.parseColor(p.amber))
            }
        }
        countdownTitleTvRef = WeakReference(countdownPill)
        topRow.addView(countdownPill)
        outer.addView(topRow)

        // Status row pill box
        val statusBox = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 12f), dp(activity, 9f), dp(activity, 12f), dp(activity, 9f))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 14f).toFloat()
                setColor(Color.parseColor(p.elevated))
                setStroke(dp(activity, 1f), Color.parseColor(p.amber))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 12f) }
        }
        val statusTextTv = TextView(activity).apply {
            text = formatStatusText(decision.state)
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.amber))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusSubtitleTvRef = WeakReference(statusTextTv)
        statusBox.addView(statusTextTv)

        val statusBadge = TropicalDesignComponents.statusIndicator(
            activity,
            when (decision.state) {
                AccessibilityServiceOperationalState.DISABLED -> "Disabled"
                AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL -> "Not Operational"
                AccessibilityServiceOperationalState.UNKNOWN -> "Unknown"
                AccessibilityServiceOperationalState.ENABLED -> "Active"
            },
            TropicalDesignComponents.BadgeTone.WARNING
        )
        statusBadgeTvRef = WeakReference(statusBadge)
        statusBox.addView(statusBadge)
        outer.addView(statusBox)

        // Returned from Settings without enabling note
        val returnedNoteTv = TextView(activity).apply {
            text = "Still disabled after visiting Settings. Find \"StrictRecords\" under Installed Services and turn it on."
            textSize = 12f
            setTextColor(Color.parseColor(p.error))
            visibility = if (decision.returnedStillDisabled) View.VISIBLE else View.GONE
            setPadding(0, 0, 0, dp(activity, 10f))
        }
        returnedNoteTvRef = WeakReference(returnedNoteTv)
        outer.addView(returnedNoteTv)

        // Description (Positive-Only Accessibility Policy)
        outer.addView(TextView(activity).apply {
            text = "Enable Accessibility to keep your StrictRecords features working correctly."
            textSize = 13.5f
            setLineSpacing(dp(activity, 2f).toFloat(), 1f)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, 0, 0, dp(activity, 12f))
        })

        // Expandable "Why is this needed?" privacy explanation
        val whyBody = TextView(activity).apply {
            text = "StrictRecords inspects foreground app package transitions only for your configured restricted apps and sensitive banking-break protection.\n\n" +
                "• Never captures passwords, banking PINs, or private messages.\n" +
                "• Runs on-device to enforce focus sessions reliably.\n" +
                "• You can turn this permission off in Android Accessibility Settings at any time."
            textSize = 12f
            setLineSpacing(dp(activity, 2f).toFloat(), 1f)
            setTextColor(Color.parseColor(p.textSecondary))
        }
        outer.addView(
            TropicalDesignComponents.expandableDetails(
                context = activity,
                title = "Why is this needed?",
                body = whyBody,
                initiallyExpanded = false
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(activity, 14f) }
            }
        )

        // Action buttons: Open Settings (primary) + Dismiss (secondary, zero penalties)
        val enableBtn = TropicalDesignComponents.primaryButton(
            context = activity,
            label = "Open Settings",
            useGold = true
        ) {
            AccessibilityPermissionReminderManager.onEnableAccessibilityClicked(activity)
            onStateUpdated()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 8f) }
        }
        outer.addView(enableBtn)

        val isAccEnabled = decision.state == AccessibilityServiceOperationalState.ENABLED
        val laterBtn = TropicalDesignComponents.secondaryButton(
            context = activity,
            label = if (isAccEnabled) "Dismiss" else "Enable Accessibility first",
            accentGold = false
        ) {
            if (AccessibilityPermissionReminderManager.getCurrentDecision(activity).state ==
                AccessibilityServiceOperationalState.ENABLED
            ) {
                AccessibilityPermissionReminderManager.onRemindLaterClicked(activity)
                dismissFlashCardIfShowing()
                onStateUpdated()
            }
        }.apply {
            isEnabled = isAccEnabled
            isClickable = isAccEnabled
            alpha = if (isAccEnabled) 1f else 0.45f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        outer.addView(laterBtn)

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            val restrictedGuideTv = TextView(activity).apply {
                text = "If Android says \"Restricted setting\", tap Open App Info below → tap top-right ⋮ → Allow restricted settings, then enable Accessibility."
                textSize = 11.5f
                setTextColor(Color.parseColor(EverydayTropicalTheme.palette(activity).textSecondary))
                typeface = EverydayTropicalTheme.sansRegular(activity)
                setLineSpacing(dp(activity, 2f).toFloat(), 1.0f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(activity, 10f) }
            }
            outer.addView(restrictedGuideTv)

            val appInfoBtn = TropicalDesignComponents.secondaryButton(
                context = activity,
                label = "Open App Info (Unblock Restricted Setting)",
                accentGold = true
            ) {
                runCatching {
                    activity.startActivity(
                        android.content.Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.fromParts("package", activity.packageName, null)
                        ).apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
                    )
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(activity, 6f) }
            }
            outer.addView(appInfoBtn)
        }

        if (!AccessibilityGraceManager.canDrawOverlay(activity)) {
            outer.addView(TextView(activity).apply {
                text = "Display Over Other Apps is required for the floating countdown timer:\n" +
                    "1. Tap \"Allow Display Over Other Apps\" below\n" +
                    "2. Select StrictRecords\n" +
                    "3. Turn ON \"Allow display over other apps\""
                textSize = 11.5f
                setTextColor(Color.parseColor(p.amber))
                typeface = EverydayTropicalTheme.sansRegular(activity)
                setLineSpacing(dp(activity, 2f).toFloat(), 1.0f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(activity, 10f) }
            })

            val overlayBtn = TropicalDesignComponents.secondaryButton(
                context = activity,
                label = "Allow Display Over Other Apps",
                accentGold = true
            ) {
                AccessibilityLifecycleCoordinator.openOverlayPermissionSettings(activity)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(activity, 6f) }
            }
            outer.addView(overlayBtn)
        }

        if (!AccessibilityGraceManager.canPostInterruptionNotifications(activity)) {
            outer.addView(TextView(activity).apply {
                text = "Notifications are currently disabled — grant Notification permission so lock-screen and persistent Accessibility-Off reminders stay visible."
                textSize = 11.5f
                setTextColor(Color.parseColor(p.amber))
                typeface = EverydayTropicalTheme.sansRegular(activity)
                setLineSpacing(dp(activity, 2f).toFloat(), 1.0f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(activity, 8f) }
            })
            outer.addView(
                TropicalDesignComponents.secondaryButton(
                    context = activity,
                    label = "Enable Notifications",
                    accentGold = true
                ) {
                    DisciplinePermissionManager.requestCapabilityFromSystem(
                        activity,
                        PermissionCapability.NOTIFICATIONS,
                        onGranted = { onStateUpdated() }
                    )
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(activity, 6f) }
                }
            )
        }

        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            addView(outer)
        }

        dialog.setContentView(scroll)
        dialog.setOnCancelListener {
            AccessibilityPermissionReminderManager.onRemindLaterClicked(activity)
            stopCountdownLoop()
            activeDialogRef = null
            onStateUpdated()
        }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val maxW = (activity.resources.displayMetrics.widthPixels * 0.92f).toInt()
            setLayout(maxW, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        activeDialogRef = WeakReference(dialog)
        runCatching { dialog.show() }
        ensureCountdownLoop(activity, onStateUpdated)
    }

    private fun ensureCountdownLoop(activity: Activity, onStateUpdated: () -> Unit) {
        stopCountdownLoop()
        val runnable = object : Runnable {
            override fun run() {
                if (activity.isFinishing || activity.isDestroyed) {
                    dismissFlashCardIfShowing()
                    return
                }
                val dialog = activeDialogRef?.get()
                if (dialog == null || !dialog.isShowing) {
                    stopCountdownLoop()
                    return
                }
                val updated = AccessibilityPermissionReminderManager.tickCountdownOneSecond(activity)
                if (updated.state == AccessibilityServiceOperationalState.ENABLED || !updated.shouldShowFlashCard) {
                    dismissFlashCardIfShowing()
                    onStateUpdated()
                    return
                }
                val p = EverydayTropicalTheme.palette(activity)
                countdownTitleTvRef?.get()?.let { tv ->
                    tv.text = formatCountdownLabel(updated)
                    tv.setTextColor(Color.parseColor(if (updated.countdownPaused) p.accentGold else p.amber))
                }
                mainHandler.postDelayed(this, 1000L)
            }
        }
        tickRunnable = runnable
        mainHandler.postDelayed(runnable, 1000L)
    }

    /**
     * Compact persistent Dashboard Status Card rendered near top of Home dashboard.
     * Displays:
     * - Enabled & operational -> Status: Active ✓
     * - Disabled / Not Operational / Unknown -> Status: Disabled (or exact status) + Enable Now action
     */
    fun buildDashboardStatusCard(
        context: Context,
        decision: AccessibilityReminderDecision,
        onActionClicked: () -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val isHealthy = decision.state == AccessibilityServiceOperationalState.ENABLED
        val card = TropicalDesignComponents.standardCard(
            context = context,
            accentGoldBorder = !isHealthy
        ).apply {
            tag = "accessibility_dashboard_status_card"
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val emblemStroke = if (isHealthy) p.green else p.amber
        val emblemBg = if (isHealthy) p.greenSoft else p.amberSoft
        row.addView(AccessibilityEmblemView(context, emblemStroke, emblemBg).apply {
            layoutParams = LinearLayout.LayoutParams(dp(context, 30f), dp(context, 30f)).apply {
                rightMargin = dp(context, 10f)
            }
        })

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 8f)
            }
        }
        textCol.addView(TextView(context).apply {
            text = "Accessibility Service"
            textSize = 14.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })

        val statusLine = when (decision.state) {
            AccessibilityServiceOperationalState.ENABLED -> "Status: Active"
            AccessibilityServiceOperationalState.DISABLED -> "Status: Disabled"
            AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL -> "Status: Enabled (Not Operational)"
            AccessibilityServiceOperationalState.UNKNOWN -> "Status: Unknown"
        }
        textCol.addView(TextView(context).apply {
            text = statusLine
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(if (isHealthy) p.green else p.amber))
        })

        if (!isHealthy) {
            val missingOverlay = !AccessibilityGraceManager.canDrawOverlay(context)
            val missingNotif = !AccessibilityGraceManager.canPostInterruptionNotifications(context)
            val subMsg = when {
                decision.pendingReminder && !decision.collapsedAfterExpiry && decision.countdownSecondsRemaining > 0 ->
                    "Reminder countdown active (${decision.countdownSecondsRemaining}s left) — grant access in Settings."
                decision.collapsedAfterExpiry -> "Countdown expired — tap Enable Now to grant access in Settings."
                decision.pendingReminder -> "Action required to restore app-monitoring and enforcement functions."
                else -> "Enable StrictRecords in Android Accessibility Settings."
            }
            textCol.addView(TextView(context).apply {
                text = subMsg
                textSize = 11.5f
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(context, 2f), 0, 0)
            })
            if (missingOverlay) {
                textCol.addView(TextView(context).apply {
                    text = "Overlay permission missing: Enable 'Display over other apps' in Settings for the floating countdown timer."
                    textSize = 11f
                    setTextColor(Color.parseColor(p.amber))
                    setPadding(0, dp(context, 3f), 0, 0)
                })
            }
            if (missingNotif) {
                textCol.addView(TextView(context).apply {
                    text = "Notifications disabled: Enable Notifications for persistent lock-screen Accessibility reminders."
                    textSize = 11f
                    setTextColor(Color.parseColor(p.amber))
                    setPadding(0, dp(context, 2f), 0, 0)
                })
            }
        }
        row.addView(textCol)

        if (isHealthy) {
            row.addView(
                TropicalDesignComponents.statusIndicator(
                    context = context,
                    label = "Active",
                    tone = TropicalDesignComponents.BadgeTone.SUCCESS
                )
            )
        } else {
            row.addView(
                TropicalDesignComponents.primaryButton(
                    context = context,
                    label = "Enable Now",
                    useGold = true
                ) {
                    onActionClicked()
                }.apply {
                    minimumHeight = dp(context, 40f)
                    setPadding(dp(context, 14f), dp(context, 8f), dp(context, 14f), dp(context, 8f))
                }
            )
        }

        card.addView(row)
        return card
    }
}
