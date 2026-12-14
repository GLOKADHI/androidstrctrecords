@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Full-screen secondary App Monitoring configuration screen.
 * Saved selections and consent are changed exclusively by the supplied actions.
 */
internal object AppMonitoringSettingsUi {

    private const val SCREEN_BG_HEX = "#07180E"
    private const val SURFACE_HEX = "#0E2418"
    private const val SURFACE_SELECTED_HEX = "#143121"
    private const val DIVIDER_HEX = "#1E3B2B"

    private fun dp(host: Activity, n: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, n, host.resources.displayMetrics).toInt()

    private fun dividerView(host: Activity, horizontalMarginDp: Float = 0f): View =
        View(host).apply {
            setBackgroundColor(Color.parseColor(DIVIDER_HEX))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(host, 1f).coerceAtLeast(1)
            ).apply {
                if (horizontalMarginDp > 0f) {
                    val m = dp(host, horizontalMarginDp)
                    marginStart = m
                    marginEnd = m
                }
            }
        }

    fun show(
        host: Activity,
        targets: List<TargetAppMonitoringPolicy.InstalledTarget>,
        selected: Set<String>,
        consent: Boolean,
        usageAccess: Boolean,
        diagnostics: String,
        onAgree: (Set<String>) -> Boolean,
        onStop: () -> Unit,
        onCancel: () -> Unit,
        onUsageRecovery: () -> Unit,
        onAccessibility: () -> Unit,
        onOverlay: () -> Unit,
        onBankingProtection: () -> Unit
    ): Dialog {
        // Screen uses a fixed #07180E forest-green backdrop, so text/surface tokens stay high-contrast dark-palette.
        val p = EverydayTropicalTheme.DARK_PALETTE
        val dialog = Dialog(host, android.R.style.Theme_NoTitleBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(SCREEN_BG_HEX))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // 1. Compact secondary header: Back arrow, title, subtitle, right-aligned Usage Access badge
        val header = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(SCREEN_BG_HEX))
            setPadding(dp(host, 12f), dp(host, 10f), dp(host, 14f), dp(host, 10f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        header.addView(TextView(host).apply {
            text = "←"
            textSize = 18f
            typeface = EverydayTropicalTheme.sansBold(host)
            setTextColor(Color.parseColor(p.textPrimary))
            gravity = Gravity.CENTER
            contentDescription = "Back"
            minWidth = dp(host, 44f)
            minHeight = dp(host, 44f)
            background = TropicalDesignComponents.cardDrawable(
                context = host,
                fillHex = SURFACE_HEX,
                strokeHex = p.border,
                cornerDp = 12f
            )
            layoutParams = LinearLayout.LayoutParams(dp(host, 44f), dp(host, 44f)).apply {
                marginEnd = dp(host, 10f)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dialog.dismiss()
                onCancel()
            }
        })

        val headerTitles = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerTitles.addView(TextView(host).apply {
            text = "App Monitoring"
            textSize = 20f
            typeface = EverydayTropicalTheme.serifBold(host)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        headerTitles.addView(TextView(host).apply {
            text = "Choose which apps StrictRecords monitors"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansRegular(host)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(host, 2f), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        header.addView(headerTitles)

        val usageBadge = TropicalDesignComponents.statusIndicator(
            context = host,
            label = if (usageAccess) "Usage: On" else "Usage: Off",
            tone = if (usageAccess) TropicalDesignComponents.BadgeTone.SUCCESS else TropicalDesignComponents.BadgeTone.WARNING
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(host, 8f) }
        }
        header.addView(usageBadge)
        root.addView(header)
        root.addView(dividerView(host))

        // Scrollable body
        val body = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(host, 14f), dp(host, 12f), dp(host, 14f), dp(host, 18f))
        }

        // 2. Compact status summary card: (A) Android Usage Access vs (B) StrictRecords monitoring + count
        val statusCard = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(host, 14f), dp(host, 11f), dp(host, 14f), dp(host, 11f))
            background = TropicalDesignComponents.cardDrawable(
                context = host,
                fillHex = SURFACE_HEX,
                strokeHex = p.border,
                cornerDp = 12f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(host, 14f) }
        }

        val usageRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(host, 8f))
        }
        usageRow.addView(TextView(host).apply {
            text = "Android Usage Access"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(host)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        usageRow.addView(TextView(host).apply {
            text = if (usageAccess) "Granted" else "Permission needed"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(host)
            setTextColor(Color.parseColor(if (usageAccess) p.green else p.amber))
        })
        statusCard.addView(usageRow)
        statusCard.addView(dividerView(host))

        val monitoringRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(host, 8f), 0, 0)
        }
        monitoringRow.addView(TextView(host).apply {
            text = "StrictRecords Monitoring"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(host)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val monitoringSummaryTv = TextView(host).apply {
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.monoBold(host)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(if (consent && usageAccess) p.green else p.textSecondary))
        }
        monitoringRow.addView(monitoringSummaryTv)
        statusCard.addView(monitoringRow)
        body.addView(statusCard)

        // Section header for app list
        val sectionRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(host, 6f) }
        }
        sectionRow.addView(TextView(host).apply {
            text = "Monitored Apps"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.serifBold(host)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val countTv = TextView(host).apply {
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.monoBold(host)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(p.green))
        }
        sectionRow.addView(countTv)
        body.addView(sectionRow)

        val initialSelected: Set<String> = targets
            .filter { it.available && it.target.id in selected }
            .map { it.target.id }
            .toSet()

        val choices = linkedMapOf<String, CheckBox>()
        var onSelectionChanged: (() -> Unit)? = null

        fun selectedIds(): Set<String> =
            choices.filterValues { it.isEnabled && it.isChecked }.keys.toSet()

        fun refreshCounts() {
            val n = choices.values.count { it.isEnabled && it.isChecked }
            countTv.text = "$n selected"
            val stateLabel = when {
                consent && usageAccess -> "Active"
                consent && !usageAccess -> "Paused (no access)"
                else -> "Stopped"
            }
            monitoringSummaryTv.text = "$stateLabel · $n app${if (n == 1) "" else "s"}"
        }

        // 3. Compact application rows (~74dp height, subtle divider, no thick rounded border per row)
        fun appRow(entry: TargetAppMonitoringPolicy.InstalledTarget): View {
            val row = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(host, 74f)
                setPadding(dp(host, 8f), dp(host, 10f), dp(host, 4f), dp(host, 10f))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val icon = ImageView(host).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                entry.installedPackages.firstOrNull()?.let { name ->
                    runCatching { setImageDrawable(host.packageManager.getApplicationIcon(name)) }
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(host, 36f), dp(host, 36f)).apply {
                marginEnd = dp(host, 12f)
            })

            val copy = LinearLayout(host).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            copy.addView(TextView(host).apply {
                text = entry.target.displayName
                textSize = EverydayTropicalTheme.Typography.BODY_SP
                typeface = EverydayTropicalTheme.sansBold(host)
                setTextColor(Color.parseColor(p.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            copy.addView(TextView(host).apply {
                text = if (entry.available) entry.target.category.replace("/", " & ") else "Not installed"
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansRegular(host)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(host, 2f), 0, 0)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(copy)

            val check = CheckBox(host).apply {
                isEnabled = entry.available
                isChecked = entry.available && entry.target.id in selected
                buttonTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(Color.parseColor(p.green), Color.parseColor(p.textDim))
                )
                minWidth = dp(host, 48f)
                minHeight = dp(host, 48f)
                contentDescription = "Monitor ${entry.target.displayName}"
            }
            choices[entry.target.id] = check

            fun decorate() {
                row.setBackgroundColor(
                    Color.parseColor(if (check.isChecked) SURFACE_SELECTED_HEX else SCREEN_BG_HEX)
                )
            }
            check.setOnCheckedChangeListener { _, _ ->
                decorate()
                refreshCounts()
                onSelectionChanged?.invoke()
            }
            row.addView(check)
            decorate()
            if (entry.available) {
                row.isClickable = true
                row.isFocusable = true
                row.setOnClickListener { check.isChecked = !check.isChecked }
            } else {
                row.alpha = 0.6f
            }
            return row
        }

        val available = targets.filter { it.available }
        if (available.isEmpty()) {
            body.addView(TextView(host).apply {
                text = "No supported entertainment apps are currently installed."
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(host)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(dp(host, 4f), dp(host, 10f), dp(host, 4f), dp(host, 14f))
            })
        } else {
            available.forEachIndexed { idx, entry ->
                body.addView(appRow(entry))
                if (idx < available.lastIndex) {
                    body.addView(dividerView(host, horizontalMarginDp = 8f))
                }
            }
        }

        // 4. Compact accordions collapsed by default
        val missing = targets.filterNot { it.available }
        if (missing.isNotEmpty()) {
            val missingCol = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
            missing.forEachIndexed { idx, entry ->
                missingCol.addView(appRow(entry))
                if (idx < missing.lastIndex) {
                    missingCol.addView(dividerView(host, horizontalMarginDp = 4f))
                }
            }
            body.addView(
                TropicalDesignComponents.expandableDetails(
                    context = host,
                    title = "Not installed (${missing.size})",
                    body = missingCol,
                    initiallyExpanded = false
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(host, 12f) }
                }
            )
        }

        val detailsCol = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(host, 4f), 0, dp(host, 8f))
        }
        detailsCol.addView(TextView(host).apply {
            text = "Android grants Usage Access at the app level, and StrictRecords filters events strictly to your selected packages.\n\nBanking, payments, authentication, and system apps remain outside monitoring scope. Unknown foreground states never trigger penalties.\n\nAccessibility and overlay permissions remain separate optional controls."
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(host)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dp(host, 2f).toFloat(), 1f)
        })
        body.addView(
            TropicalDesignComponents.expandableDetails(
                context = host,
                title = "How monitoring & permissions work",
                body = detailsCol,
                initiallyExpanded = false
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(host, 10f) }
            }
        )

        val advCol = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(host, 4f), 0, dp(host, 8f))
        }
        advCol.addView(TextView(host).apply {
            text = diagnostics
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.monoRegular(host)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dp(host, 2f).toFloat(), 1f)
            setPadding(0, 0, 0, dp(host, 10f))
        })
        listOf(
            "Accessibility settings" to onAccessibility,
            "Overlay permission settings" to onOverlay,
            "Banking protection & exclusions" to onBankingProtection
        ).forEach { (label, fn) ->
            advCol.addView(
                TropicalDesignComponents.secondaryButton(host, label, onClick = fn).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(host, 8f) }
                }
            )
        }
        if (!usageAccess) {
            advCol.addView(
                TropicalDesignComponents.secondaryButton(
                    context = host,
                    label = "Fix disabled Usage Access",
                    accentGold = true,
                    onClick = onUsageRecovery
                )
            )
        }
        body.addView(
            TropicalDesignComponents.expandableDetails(
                context = host,
                title = "Advanced settings & status",
                body = advCol,
                initiallyExpanded = false
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(host, 8f) }
            }
        )

        // 5b. Clearly separated Stop Monitoring section with explicit confirmation dialog
        val stopSection = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(host, 14f), dp(host, 12f), dp(host, 14f), dp(host, 12f))
            background = TropicalDesignComponents.cardDrawable(
                context = host,
                fillHex = SURFACE_HEX,
                strokeHex = p.border,
                cornerDp = 12f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(host, 16f) }
        }
        stopSection.addView(TextView(host).apply {
            text = "Pause or Stop Monitoring"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(host)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        stopSection.addView(TextView(host).apply {
            text = if (consent) {
                "Stopping monitoring pauses tracking while preserving your selected apps with zero negative points."
            } else {
                "Monitoring is currently stopped. Your selected apps are preserved with zero negative points."
            }
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansRegular(host)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dp(host, 2f).toFloat(), 1f)
            setPadding(0, dp(host, 4f), 0, dp(host, 10f))
        })
        stopSection.addView(
            TropicalDesignComponents.destructiveButton(
                context = host,
                label = if (consent) "Stop Monitoring" else "Monitoring Stopped",
                enabled = consent
            ) {
                TropicalDesignComponents.confirmationDialog(
                    context = host,
                    title = "Stop App Monitoring?",
                    message = "StrictRecords will stop monitoring your selected apps. Your app selections will be preserved, and you will receive zero negative points.",
                    confirmLabel = "Stop Monitoring",
                    cancelLabel = "Keep Monitoring",
                    isDestructive = true
                ) {
                    dialog.dismiss()
                    onStop()
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        )
        body.addView(stopSection)

        root.addView(
            ScrollView(host).apply {
                isFillViewport = false
                addView(body)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        // 5a. State-dependent bottom action bar (safe insets, never overlapping the last row)
        root.addView(dividerView(host))
        val bottomBar = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(SCREEN_BG_HEX))
            setPadding(dp(host, 14f), dp(host, 10f), dp(host, 14f), dp(host, 12f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val cancelBtn = TropicalDesignComponents.secondaryButton(host, "Back") {
            dialog.dismiss()
            onCancel()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(host, 8f)
            }
        }

        val primaryBtn = TextView(host).apply {
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(host)
            tag = "tropical_preserve_color"
            gravity = Gravity.CENTER
            includeFontPadding = false
            letterSpacing = 0.02f
            minimumHeight = dp(host, EverydayTropicalTheme.Spacing.MIN_TOUCH_TARGET_DP)
            setPadding(dp(host, 16f), dp(host, 12f), dp(host, 16f), dp(host, 12f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f)
        }

        fun updateBottomBar() {
            val dirty = selectedIds() != initialSelected
            cancelBtn.text = if (dirty) "Cancel" else "Back"
            cancelBtn.contentDescription = cancelBtn.text

            val canAct = !usageAccess || dirty
            val useGold = !usageAccess || dirty
            primaryBtn.text = if (!usageAccess) "Grant Usage Access" else "Save Changes"
            primaryBtn.contentDescription = primaryBtn.text
            primaryBtn.isEnabled = canAct
            primaryBtn.isClickable = canAct
            primaryBtn.isFocusable = canAct
            primaryBtn.setTextColor(Color.parseColor(if (canAct) p.onAccent else p.textDim))

            val normalBg = GradientDrawable().apply {
                cornerRadius = dp(host, 99f).toFloat()
                setColor(Color.parseColor(if (canAct && useGold) p.accentGold else p.elevated))
                setStroke(dp(host, 1f), Color.parseColor(if (canAct) p.borderFocus else p.border))
            }
            val pressedBg = GradientDrawable().apply {
                cornerRadius = dp(host, 99f).toFloat()
                setColor(Color.parseColor(p.amber))
                setStroke(dp(host, 1f), Color.parseColor(p.borderFocus))
            }
            val disabledBg = GradientDrawable().apply {
                cornerRadius = dp(host, 99f).toFloat()
                setColor(Color.parseColor(p.elevated))
                setStroke(dp(host, 1f), Color.parseColor(p.border))
            }
            primaryBtn.background = StateListDrawable().apply {
                addState(intArrayOf(-android.R.attr.state_enabled), disabledBg)
                addState(intArrayOf(android.R.attr.state_pressed), pressedBg)
                addState(intArrayOf(), normalBg)
            }
        }

        primaryBtn.setOnClickListener {
            val chosen = selectedIds()
            if (!usageAccess) {
                if (chosen.isNotEmpty()) {
                    if (onAgree(chosen)) dialog.dismiss()
                } else {
                    onUsageRecovery()
                }
            } else if (chosen != initialSelected) {
                if (onAgree(chosen)) dialog.dismiss()
            }
        }

        onSelectionChanged = { updateBottomBar() }
        refreshCounts()
        updateBottomBar()

        bottomBar.addView(cancelBtn)
        bottomBar.addView(primaryBtn)
        root.addView(bottomBar)

        dialog.setContentView(root)
        dialog.setOnCancelListener { onCancel() }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.parseColor(SCREEN_BG_HEX)))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0f }
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                statusBarColor = Color.parseColor(SCREEN_BG_HEX)
                navigationBarColor = Color.parseColor(SCREEN_BG_HEX)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                decorView.setOnApplyWindowInsetsListener { _, insets ->
                    val bars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime()
                    )
                    root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                    insets
                }
            } else {
                @Suppress("DEPRECATION")
                decorView.setOnApplyWindowInsetsListener { _, insets ->
                    @Suppress("DEPRECATION")
                    root.setPadding(
                        insets.systemWindowInsetLeft,
                        insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight,
                        insets.systemWindowInsetBottom
                    )
                    insets
                }
            }
        }
        return dialog
    }
}
