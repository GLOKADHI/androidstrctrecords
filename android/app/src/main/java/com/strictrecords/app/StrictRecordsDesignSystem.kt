@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * STRICTRECORDS — LIVING FOREST CONTROL SYSTEM
 *
 * Centralized design tokens, motion policy (respecting Android Reduce Motion),
 * and reusable SR* UI components shared across Home, Tasks & Routine, Diet & Health,
 * Rewards & Marketplace, Points & Evidence Ledger, and Settings.
 */
object StrictRecordsDesignSystem {

    object Tokens {
        // Root surfaces
        const val FOREST_BG = "#07180E"
        const val SECONDARY_BG = "#092014"
        const val SURFACE = "#0F291C"
        const val ELEVATED_SURFACE = "#112E1F"
        const val HOVER_SURFACE = "#173A26"
        const val BORDER = "#1A3C26"
        const val BORDER_SOFT = "#23452F"

        // Accents
        const val PRIMARY_EMERALD = "#82C77D"
        const val SOFT_MINT = "#B5E7A0"
        const val DEEP_GREEN = "#214B2F"
        const val MUTED_GREEN = "#648D68"

        // Gold
        const val PRIMARY_GOLD = "#D9B56D"
        const val SOFT_GOLD = "#E8CB83"

        // Typography colors
        const val TEXT_PRIMARY = "#E4EDE4"
        const val TEXT_SECONDARY = "#91A99A"
        const val TEXT_MUTED = "#6F8877"

        // Semantic status
        const val STATUS_SUCCESS = "#83C88A"
        const val STATUS_WARNING = "#D9B56D"
        const val STATUS_ERROR = "#C87970"
        const val STATUS_INFO = "#82B4A0"

        // Spacing & Geometry (dp)
        const val SCREEN_MARGIN_DP = 14f
        const val CARD_PADDING_DP = 15f
        const val SECTION_GAP_DP = 14f
        const val INNER_GAP_DP = 8f
        const val MIN_TOUCH_TARGET_DP = 48f
        const val RADIUS_CARD_DP = 18f
        const val RADIUS_CONTROL_DP = 14f
        const val RADIUS_CHIP_DP = 99f
    }

    enum class ButtonVariant {
        PRIMARY,
        SECONDARY,
        TEXT,
        DESTRUCTIVE,
        DISABLED,
        LOADING
    }

    /**
     * Shared low-emphasis text button with >=48dp touch target, readable mint contrast,
     * and subtle press feedback.
     */
    fun srTextButton(
        context: Context,
        label: String,
        colorHex: String = Tokens.SOFT_MINT,
        onClick: () -> Unit
    ): TextView {
        val density = context.resources.displayMetrics.density
        val minHeightPx = (Tokens.MIN_TOUCH_TARGET_DP * density).toInt()
        val padH = (12f * density).toInt()
        val padV = (8f * density).toInt()
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(Color.parseColor(colorHex))
            gravity = Gravity.CENTER
            minHeight = minHeightPx
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            contentDescription = label
            Motion.applySubtlePressFeedback(this, context)
            setOnClickListener { onClick() }
        }
    }

    /**
     * Shared Back button with consistent arrow icon, >=48dp touch target,
     * forest-surface border, and accessibility description.
     */
    fun srBackButton(
        context: Context,
        contentDesc: String = "Navigate back",
        onClick: () -> Unit
    ): TextView {
        val density = context.resources.displayMetrics.density
        val sizePx = (Tokens.MIN_TOUCH_TARGET_DP * density).toInt()
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor(Tokens.SURFACE))
            cornerRadius = 14f * density
            setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor(Tokens.BORDER_SOFT))
        }
        return TextView(context).apply {
            text = "←"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(Color.parseColor(Tokens.TEXT_PRIMARY))
            gravity = Gravity.CENTER
            background = bg
            minWidth = sizePx
            minHeight = sizePx
            contentDescription = contentDesc
            isClickable = true
            isFocusable = true
            Motion.applySubtlePressFeedback(this, context)
            setOnClickListener { onClick() }
        }
    }

    enum class StatusTone {
        SUCCESS,
        WARNING,
        ERROR,
        INFO,
        NEUTRAL
    }

    object Motion {
        fun isReduceMotionEnabled(context: Context): Boolean {
            return runCatching {
                val scale = Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1.0f
                )
                scale == 0f
            }.getOrDefault(false)
        }

        fun applySubtlePressFeedback(view: View, context: Context) {
            if (isReduceMotionEnabled(context)) return
            view.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90L).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    }
                }
                false
            }
        }

        fun animateProgress(bar: ProgressBar, targetProgress: Int, context: Context) {
            val clamped = targetProgress.coerceIn(0, bar.max.coerceAtLeast(1))
            if (isReduceMotionEnabled(context)) {
                bar.progress = clamped
                return
            }
            ObjectAnimator.ofInt(bar, "progress", bar.progress, clamped).apply {
                duration = 280L
                interpolator = DecelerateInterpolator()
                start()
            }
        }
    }

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).toInt()

    fun surfaceDrawable(
        context: Context,
        fillHex: String = Tokens.SURFACE,
        strokeHex: String = Tokens.BORDER_SOFT,
        cornerDp: Float = Tokens.RADIUS_CARD_DP,
        strokeWidthDp: Float = 1f
    ): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(context, cornerDp).toFloat()
        setColor(Color.parseColor(fillHex))
        setStroke(dp(context, strokeWidthDp).coerceAtLeast(1), Color.parseColor(strokeHex))
    }

    fun srStatusBadge(
        context: Context,
        label: String,
        tone: StatusTone
    ): TextView {
        val p = EverydayTropicalTheme.palette(context)
        val (bgHex, fgHex, borderHex) = when (tone) {
            StatusTone.SUCCESS -> Triple(p.greenSoft, p.green, p.green)
            StatusTone.WARNING -> Triple(p.amberSoft, p.amber, p.amber)
            StatusTone.ERROR -> Triple(p.errorSoft, p.error, p.error)
            StatusTone.INFO -> Triple(p.tealSoft, p.teal, p.teal)
            StatusTone.NEUTRAL -> Triple(p.surfaceSolid, p.textSecondary, p.border)
        }
        return TextView(context).apply {
            text = label
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(context, 10f), dp(context, 4f), dp(context, 10f), dp(context, 4f))
            background = surfaceDrawable(context, bgHex, borderHex, Tokens.RADIUS_CHIP_DP)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    fun srButton(
        context: Context,
        label: String,
        variant: ButtonVariant = ButtonVariant.PRIMARY,
        debounceMs: Long = 500L,
        onClick: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val (bgHex, borderHex, fgHex, clickable) = when (variant) {
            ButtonVariant.PRIMARY -> Quad(p.surfaceForest, p.green, p.onForest, true)
            ButtonVariant.SECONDARY -> Quad(p.greenSoft, p.green, p.green, true)
            ButtonVariant.TEXT -> Quad("#00000000", "#00000000", p.green, true)
            ButtonVariant.DESTRUCTIVE -> Quad(p.errorSoft, p.error, p.error, true)
            ButtonVariant.DISABLED -> Quad(p.surfaceSolid, p.border, p.textDim, false)
            ButtonVariant.LOADING -> Quad(p.surfaceForest, p.border, p.textSecondary, false)
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = dp(context, Tokens.MIN_TOUCH_TARGET_DP)
            setPadding(dp(context, 14f), dp(context, 10f), dp(context, 14f), dp(context, 10f))
            background = surfaceDrawable(context, bgHex, borderHex, Tokens.RADIUS_CONTROL_DP)
            isEnabled = clickable
            isClickable = clickable
            alpha = if (variant == ButtonVariant.DISABLED) 0.55f else 1f

            if (variant == ButtonVariant.LOADING) {
                addView(ProgressBar(context).apply {
                    isIndeterminate = true
                    layoutParams = LinearLayout.LayoutParams(dp(context, 18f), dp(context, 18f)).apply {
                        rightMargin = dp(context, 8f)
                    }
                })
            }

            addView(TextView(context).apply {
                text = label
                textSize = 13f
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(fgHex))
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })

            if (clickable && onClick != null) {
                Motion.applySubtlePressFeedback(this, context)
                var lastTapMs = -debounceMs
                setOnClickListener {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTapMs >= debounceMs) {
                        lastTapMs = now
                        onClick()
                    }
                }
            }
        }
    }

    fun srMetricCard(
        context: Context,
        title: String,
        value: String,
        unit: String = "",
        subtitle: String = "",
        statusLabel: String? = null,
        statusTone: StatusTone = StatusTone.NEUTRAL,
        accentGold: Boolean = false,
        onClick: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = Tokens.CARD_PADDING_DP,
            cornerDp = Tokens.RADIUS_CARD_DP,
            accentGoldBorder = accentGold,
            bottomMarginDp = 10f
        ).apply {
            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            headerRow.addView(TextView(context).apply {
                text = title.uppercase()
                textSize = 10.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(if (accentGold) p.accentGoldText else p.textSecondary))
                letterSpacing = 0.06f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (!statusLabel.isNullOrBlank()) {
                headerRow.addView(srStatusBadge(context, statusLabel, statusTone))
            }
            addView(headerRow)

            val valueRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                setPadding(0, dp(context, 6f), 0, dp(context, 4f))
            }
            valueRow.addView(TextView(context).apply {
                text = value
                textSize = 24f
                typeface = EverydayTropicalTheme.monoBold(context)
                tag = "telemetry_type"
                setTextColor(Color.parseColor(if (accentGold) p.accentGoldText else p.textPrimary))
                includeFontPadding = false
            })
            if (unit.isNotBlank()) {
                valueRow.addView(TextView(context).apply {
                    text = " $unit"
                    textSize = 12.5f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textSecondary))
                    setPadding(dp(context, 2f), 0, 0, dp(context, 2f))
                })
            }
            addView(valueRow)

            if (subtitle.isNotBlank()) {
                addView(TextView(context).apply {
                    text = subtitle
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textSecondary))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            if (onClick != null) {
                Motion.applySubtlePressFeedback(this, context)
                setOnClickListener { onClick() }
            }
        }
    }

    fun srNavigationChip(
        context: Context,
        label: String,
        selected: Boolean,
        onClick: () -> Unit
    ): TextView {
        val p = EverydayTropicalTheme.palette(context)
        return TextView(context).apply {
            text = label
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(if (selected) p.onForest else p.textPrimary))
            gravity = Gravity.CENTER
            minimumHeight = dp(context, 40f)
            setPadding(dp(context, 14f), dp(context, 8f), dp(context, 14f), dp(context, 8f))
            background = surfaceDrawable(
                context = context,
                fillHex = if (selected) p.green else p.surfaceSolid,
                strokeHex = if (selected) p.green else p.border,
                cornerDp = Tokens.RADIUS_CHIP_DP
            )
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            Motion.applySubtlePressFeedback(this, context)
            setOnClickListener { onClick() }
        }
    }

    fun srEmptyState(
        context: Context,
        title: String,
        message: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 18f,
            cornerDp = Tokens.RADIUS_CARD_DP,
            bottomMarginDp = 12f
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(TextView(context).apply {
                text = title
                textSize = 15f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                gravity = Gravity.CENTER
            })
            addView(TextView(context).apply {
                text = message
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                gravity = Gravity.CENTER
                setPadding(0, dp(context, 6f), 0, if (actionLabel != null) dp(context, 12f) else 0)
            })
            if (!actionLabel.isNullOrBlank() && onAction != null) {
                addView(srButton(context, actionLabel, ButtonVariant.SECONDARY, onClick = onAction))
            }
        }
    }

    fun srErrorState(
        context: Context,
        title: String,
        errorMessage: String,
        onRetry: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 16f,
            cornerDp = Tokens.RADIUS_CARD_DP,
            bottomMarginDp = 12f
        ).apply {
            addView(srStatusBadge(context, title.uppercase(), StatusTone.ERROR))
            addView(TextView(context).apply {
                text = errorMessage
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textPrimary))
                setPadding(0, dp(context, 8f), 0, if (onRetry != null) dp(context, 12f) else 0)
            })
            if (onRetry != null) {
                addView(srButton(context, "Retry", ButtonVariant.SECONDARY, onClick = onRetry))
            }
        }
    }

    fun srPageHeader(
        context: Context,
        title: String,
        subtitle: String? = null,
        onBack: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 4f), 0, dp(context, 12f))
            if (onBack != null) {
                addView(TextView(context).apply {
                    text = "←"
                    textSize = 18f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(p.textPrimary))
                    gravity = Gravity.CENTER
                    minimumWidth = dp(context, 44f)
                    minimumHeight = dp(context, 44f)
                    background = surfaceDrawable(context, p.surfaceAlt, p.border, Tokens.RADIUS_CONTROL_DP)
                    layoutParams = LinearLayout.LayoutParams(dp(context, 44f), dp(context, 44f)).apply {
                        rightMargin = dp(context, 10f)
                    }
                    Motion.applySubtlePressFeedback(this, context)
                    setOnClickListener { onBack() }
                })
            }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(context).apply {
                    text = title
                    textSize = 19f
                    typeface = EverydayTropicalTheme.serifBold(context)
                    setTextColor(Color.parseColor(p.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (!subtitle.isNullOrBlank()) {
                    addView(TextView(context).apply {
                        text = subtitle
                        textSize = 12f
                        typeface = EverydayTropicalTheme.sansRegular(context)
                        setTextColor(Color.parseColor(p.textSecondary))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
            })
        }
    }

    fun srSectionHeader(
        context: Context,
        title: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 6f), 0, dp(context, 8f))
            addView(TextView(context).apply {
                text = title.uppercase()
                textSize = 11f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.green))
                letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (!actionLabel.isNullOrBlank() && onAction != null) {
                addView(TextView(context).apply {
                    text = actionLabel
                    textSize = 12f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(p.accentGoldText))
                    setOnClickListener { onAction() }
                })
            }
        }
    }

    fun srProfileSummary(
        context: Context,
        displayName: String,
        accountEmail: String,
        statusLabel: String,
        statusTone: StatusTone = StatusTone.SUCCESS,
        onClick: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 15f,
            cornerDp = Tokens.RADIUS_CARD_DP,
            bottomMarginDp = 14f
        ).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(context, 8f)
                }
                addView(TextView(context).apply {
                    text = displayName.ifBlank { "StrictRecords Student" }
                    textSize = 16f
                    typeface = EverydayTropicalTheme.serifBold(context)
                    setTextColor(Color.parseColor(p.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(TextView(context).apply {
                    text = accountEmail.ifBlank { "Sign in to sync" }
                    textSize = 12f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textSecondary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            })
            addView(srStatusBadge(context, statusLabel, statusTone))
            if (onClick != null) {
                Motion.applySubtlePressFeedback(this, context)
                setOnClickListener { onClick() }
            }
        }
    }

    fun srSettingsRow(
        context: Context,
        title: String,
        description: String,
        statusLabel: String,
        statusTone: StatusTone,
        onClick: () -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(context, 60f)
            setPadding(dp(context, 14f), dp(context, 12f), dp(context, 14f), dp(context, 12f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(context, 10f)
                }
                addView(TextView(context).apply {
                    text = title
                    textSize = 14.5f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(p.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(TextView(context).apply {
                    text = description
                    textSize = 12f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textSecondary))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(context, 2f), 0, 0)
                })
            })
            addView(srStatusBadge(context, statusLabel, statusTone).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(context, 8f) }
            })
            addView(TextView(context).apply {
                text = "›"
                textSize = 18f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textDim))
            })
            Motion.applySubtlePressFeedback(this, context)
            setOnClickListener { onClick() }
        }
    }

    fun srSettingsGroup(
        context: Context,
        rows: List<LinearLayout>
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 0f,
            cornerDp = Tokens.RADIUS_CARD_DP,
            bottomMarginDp = 14f
        ).apply {
            rows.forEachIndexed { idx, row ->
                addView(row)
                if (idx < rows.lastIndex) {
                    addView(View(context).apply {
                        setBackgroundColor(Color.parseColor(p.border))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1f)).apply {
                            leftMargin = dp(context, 14f)
                            rightMargin = dp(context, 14f)
                        }
                    })
                }
            }
        }
    }

    fun srExpandableSection(
        context: Context,
        title: String,
        contentText: String,
        initiallyExpanded: Boolean = false
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        var expanded = initiallyExpanded
        val container = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 14f,
            cornerDp = Tokens.RADIUS_CARD_DP,
            bottomMarginDp = 10f
        )
        val bodyTv = TextView(context).apply {
            text = contentText
            textSize = 12f
            typeface = EverydayTropicalTheme.monoRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            visibility = if (expanded) View.VISIBLE else View.GONE
            setPadding(0, dp(context, 8f), 0, 0)
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val arrowTv = TextView(context).apply {
                text = if (expanded) "▾" else "▸"
                textSize = 14f
                setTextColor(Color.parseColor(p.textSecondary))
            }
            addView(TextView(context).apply {
                text = title
                textSize = 13.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(arrowTv)
            setOnClickListener {
                expanded = !expanded
                bodyTv.visibility = if (expanded) View.VISIBLE else View.GONE
                arrowTv.text = if (expanded) "▾" else "▸"
            }
        }
        container.addView(header)
        container.addView(bodyTv)
        return container
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
