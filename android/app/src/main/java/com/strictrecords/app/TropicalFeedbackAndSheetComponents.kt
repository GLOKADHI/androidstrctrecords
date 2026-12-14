@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * Extended shared components (DiagnosticRow, PermissionRow, DeviceStatusCard, TimelineEntry,
 * ExpandableDetails, ConnectionStatusIndicator, BottomSheet, ConfirmationDialog, Offline/Permission states)
 * exposed via [TropicalDesignComponents] to keep source files modular and concise.
 */
internal object TropicalFeedbackAndSheetComponents {

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).toInt()

    private fun shouldStack(context: Context): Boolean =
        context.resources.configuration.screenWidthDp in 1..360 ||
            context.resources.configuration.fontScale >= 1.15f

    fun appHeader(
        context: Context,
        title: String,
        subtitle: String? = null,
        badgeLabel: String? = null,
        badgeTone: TropicalDesignComponents.BadgeTone = TropicalDesignComponents.BadgeTone.NEUTRAL,
        onBack: (() -> Unit)? = null,
        trailingActionLabel: String? = null,
        onTrailingAction: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 4f), dp(context, 4f), dp(context, 4f), dp(context, 10f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )

            if (onBack != null) {
                addView(TextView(context).apply {
                    text = "←"
                    textSize = 18f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(p.textPrimary))
                    gravity = Gravity.CENTER
                    contentDescription = "Navigate back"
                    minWidth = dp(context, 48f)
                    minHeight = dp(context, 48f)
                    background = TropicalDesignComponents.cardDrawable(
                        context,
                        fillHex = p.surfaceAlt,
                        strokeHex = p.border,
                        cornerDp = 12f
                    )
                    layoutParams = LinearLayout.LayoutParams(dp(context, 48f), dp(context, 48f)).apply {
                        rightMargin = dp(context, 10f)
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onBack() }
                })
            }

            val titleCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(TextView(context).apply {
                text = title
                textSize = EverydayTropicalTheme.Typography.PAGE_TITLE_SP
                typeface = EverydayTropicalTheme.serifBold(context)
                tag = "editorial_serif"
                setTextColor(Color.parseColor(p.textPrimary))
                includeFontPadding = false
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
            })
            if (!subtitle.isNullOrBlank()) {
                titleCol.addView(TextView(context).apply {
                    text = subtitle
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textSecondary))
                    setPadding(0, dp(context, 3f), 0, 0)
                    setLineSpacing(dp(context, 2f).toFloat(), 1f)
                })
            }
            addView(titleCol)

            if (!badgeLabel.isNullOrBlank()) {
                addView(TropicalDesignComponents.statusIndicator(context, badgeLabel, badgeTone).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { leftMargin = dp(context, 8f) }
                })
            }
            if (!trailingActionLabel.isNullOrBlank() && onTrailingAction != null) {
                addView(TropicalDesignComponents.secondaryButton(context, trailingActionLabel, onClick = onTrailingAction).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { leftMargin = dp(context, 8f) }
                })
            }
        }
    }

    fun pageTitle(
        context: Context,
        title: String,
        subtitle: String? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 12f)
            }
            addView(TextView(context).apply {
                text = title
                textSize = EverydayTropicalTheme.Typography.PAGE_TITLE_SP
                typeface = EverydayTropicalTheme.serifBold(context)
                tag = "editorial_serif"
                setTextColor(Color.parseColor(p.textPrimary))
                includeFontPadding = false
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
            })
            if (!subtitle.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = subtitle
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textSecondary))
                    setPadding(0, dp(context, 4f), 0, 0)
                    setLineSpacing(dp(context, 2f).toFloat(), 1f)
                })
            }
        }
    }

    fun destructiveButton(
        context: Context,
        label: String,
        enabled: Boolean = true,
        onClick: () -> Unit
    ): TextView {
        val p = EverydayTropicalTheme.palette(context)
        val normalBg = GradientDrawable().apply {
            cornerRadius = dp(context, EverydayTropicalTheme.Spacing.CORNER_CONTROL_DP).toFloat()
            setColor(Color.parseColor(p.errorSoft))
            setStroke(dp(context, 1f), Color.parseColor(p.error))
        }
        val pressedBg = GradientDrawable().apply {
            cornerRadius = dp(context, EverydayTropicalTheme.Spacing.CORNER_CONTROL_DP).toFloat()
            setColor(Color.parseColor(p.errorSoft))
            setStroke(dp(context, 1.5f), Color.parseColor(p.error))
        }
        val disabledBg = GradientDrawable().apply {
            cornerRadius = dp(context, EverydayTropicalTheme.Spacing.CORNER_CONTROL_DP).toFloat()
            setColor(Color.parseColor(p.elevated))
            setStroke(dp(context, 1f), Color.parseColor(p.border))
        }
        val states = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), disabledBg)
            addState(intArrayOf(android.R.attr.state_pressed), pressedBg)
            addState(intArrayOf(), normalBg)
        }
        return TextView(context).apply {
            text = label
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(if (enabled) p.error else p.textDim))
            gravity = Gravity.CENTER
            includeFontPadding = false
            minimumHeight = dp(context, EverydayTropicalTheme.Spacing.MIN_TOUCH_TARGET_DP)
            setPadding(dp(context, 16f), dp(context, 12f), dp(context, 16f), dp(context, 12f))
            background = states
            contentDescription = label
            isEnabled = enabled
            isClickable = enabled
            isFocusable = enabled
            if (enabled) setOnClickListener { onClick() }
        }
    }

    fun permissionRow(
        context: Context,
        title: String,
        statusLabel: String,
        tone: TropicalDesignComponents.BadgeTone,
        explanation: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return TropicalDesignComponents.standardCard(context, paddingDp = 16f, cornerDp = 16f, bottomMarginDp = 10f).apply {
            val top = LinearLayout(context).apply {
                orientation = if (shouldStack(context)) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = if (shouldStack(context)) Gravity.START else Gravity.CENTER_VERTICAL
            }
            top.addView(TextView(context).apply {
                text = title
                textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                layoutParams = if (shouldStack(context)) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(context, 6f)
                    }
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(context, 10f)
                    }
                }
            })
            top.addView(TropicalDesignComponents.statusIndicator(context, statusLabel, tone))
            addView(top)

            addView(TextView(context).apply {
                text = explanation
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
                setPadding(0, dp(context, 8f), 0, 0)
            })

            if (!actionLabel.isNullOrBlank() && onAction != null) {
                addView(TropicalDesignComponents.secondaryButton(context, actionLabel, accentGold = tone != TropicalDesignComponents.BadgeTone.SUCCESS, onClick = onAction).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(context, 12f) }
                })
            }
        }
    }

    fun deviceStatusCard(
        context: Context,
        deviceName: String,
        platformLabel: String,
        statusLabel: String,
        tone: TropicalDesignComponents.BadgeTone,
        details: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return TropicalDesignComponents.standardCard(context, paddingDp = 16f, cornerDp = 16f, bottomMarginDp = 10f).apply {
            val header = LinearLayout(context).apply {
                orientation = if (shouldStack(context)) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = if (shouldStack(context)) Gravity.START else Gravity.CENTER_VERTICAL
            }
            val titleCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = if (shouldStack(context)) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(context, 6f)
                    }
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(context, 8f)
                    }
                }
            }
            titleCol.addView(TextView(context).apply {
                text = deviceName
                textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
            })
            titleCol.addView(TextView(context).apply {
                text = platformLabel
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textDim))
                setPadding(0, dp(context, 2f), 0, 0)
            })
            header.addView(titleCol)
            header.addView(TropicalDesignComponents.connectionStatusIndicator(context, statusLabel, tone))
            addView(header)

            addView(TextView(context).apply {
                text = details
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
                setPadding(0, dp(context, 8f), 0, 0)
            })

            if (!actionLabel.isNullOrBlank() && onAction != null) {
                addView(TropicalDesignComponents.secondaryButton(context, actionLabel, onClick = onAction).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(context, 12f) }
                })
            }
        }
    }

    fun diagnosticRow(
        context: Context,
        categoryName: String,
        statusLabel: String,
        tone: TropicalDesignComponents.BadgeTone,
        explanation: String,
        lastCheckedLabel: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        technicalDetails: String? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return TropicalDesignComponents.standardCard(context, paddingDp = 16f, cornerDp = 16f, bottomMarginDp = 10f).apply {
            val header = LinearLayout(context).apply {
                orientation = if (shouldStack(context)) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = if (shouldStack(context)) Gravity.START else Gravity.CENTER_VERTICAL
            }
            header.addView(TextView(context).apply {
                text = categoryName
                textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                layoutParams = if (shouldStack(context)) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(context, 6f)
                    }
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(context, 8f)
                    }
                }
            })
            header.addView(TropicalDesignComponents.statusIndicator(context, statusLabel, tone))
            addView(header)

            addView(TextView(context).apply {
                text = explanation
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
                setPadding(0, dp(context, 8f), 0, 0)
            })
            addView(TextView(context).apply {
                text = "Last checked: $lastCheckedLabel"
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.monoRegular(context)
                tag = "telemetry_type"
                setTextColor(Color.parseColor(p.textDim))
                setPadding(0, dp(context, 6f), 0, 0)
            })

            if (!actionLabel.isNullOrBlank() && onAction != null) {
                addView(TropicalDesignComponents.secondaryButton(context, actionLabel, accentGold = tone != TropicalDesignComponents.BadgeTone.SUCCESS, onClick = onAction).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(context, 10f) }
                })
            }

            if (!technicalDetails.isNullOrBlank()) {
                val detailTv = TextView(context).apply {
                    text = technicalDetails
                    textSize = EverydayTropicalTheme.Typography.METADATA_SP
                    typeface = EverydayTropicalTheme.monoRegular(context)
                    tag = "telemetry_type"
                    setTextColor(Color.parseColor(p.textSecondary))
                    setTextIsSelectable(true)
                    setLineSpacing(dp(context, 2f).toFloat(), 1f)
                }
                addView(expandableDetails(context, "Technical details", detailTv).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(context, 6f) }
                })
            }
        }
    }

    fun progressIndicator(
        context: Context,
        label: String,
        valueText: String,
        progressFraction: Float,
        useGoldFill: Boolean = false
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 6f) }
            }
            row.addView(TextView(context).apply {
                text = label
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(context).apply {
                text = valueText
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.monoBold(context)
                tag = "telemetry_type"
                setTextColor(Color.parseColor(if (useGoldFill) p.accentGoldText else p.green))
            })
            addView(row)
            addView(TropicalDesignComponents.tropicalProgressBar(context, progressFraction, useGoldFill))
        }
    }

    fun timelineEntry(
        context: Context,
        timeLabel: String,
        title: String,
        description: String,
        statusLabel: String,
        tone: TropicalDesignComponents.BadgeTone,
        isHighlighted: Boolean = false,
        onClick: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return TropicalDesignComponents.standardCard(
            context,
            paddingDp = 16f,
            cornerDp = 16f,
            accentGoldBorder = isHighlighted,
            bottomMarginDp = 10f
        ).apply {
            val top = LinearLayout(context).apply {
                orientation = if (shouldStack(context)) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = if (shouldStack(context)) Gravity.START else Gravity.CENTER_VERTICAL
            }
            top.addView(TextView(context).apply {
                text = timeLabel
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.monoBold(context)
                tag = "telemetry_type"
                setTextColor(Color.parseColor(p.accentGoldText))
                layoutParams = if (shouldStack(context)) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(context, 4f)
                    }
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            })
            top.addView(TropicalDesignComponents.statusIndicator(context, statusLabel, tone))
            addView(top)

            addView(TextView(context).apply {
                text = title
                textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                setPadding(0, dp(context, 6f), 0, 0)
            })
            if (description.isNotBlank()) {
                addView(TextView(context).apply {
                    text = description
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textSecondary))
                    setLineSpacing(dp(context, 2f).toFloat(), 1f)
                    setPadding(0, dp(context, 4f), 0, 0)
                })
            }
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
        }
    }

    fun expandableDetails(
        context: Context,
        title: String,
        body: View,
        initiallyExpanded: Boolean = false
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = TropicalDesignComponents.cardDrawable(
                context = context,
                fillHex = p.surfaceAlt,
                strokeHex = p.border,
                cornerDp = 12f
            )
            setPadding(dp(context, 14f), dp(context, 4f), dp(context, 14f), dp(context, 6f))
            body.visibility = if (initiallyExpanded) View.VISIBLE else View.GONE

            val toggle = TextView(context).apply {
                text = "$title  ${if (initiallyExpanded) "▴" else "▾"}"
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                minHeight = dp(context, 48f)
                gravity = Gravity.CENTER_VERTICAL
                contentDescription = "$title, ${if (initiallyExpanded) "expanded" else "collapsed"}"
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val expand = body.visibility != View.VISIBLE
                    body.visibility = if (expand) View.VISIBLE else View.GONE
                    text = "$title  ${if (expand) "▴" else "▾"}"
                    contentDescription = "$title, ${if (expand) "expanded" else "collapsed"}"
                }
            }
            addView(toggle)
            addView(body)
        }
    }

    fun connectionStatusIndicator(
        context: Context,
        label: String,
        tone: TropicalDesignComponents.BadgeTone
    ): TextView {
        val prefix = when (tone) {
            TropicalDesignComponents.BadgeTone.SUCCESS -> "● Connected"
            TropicalDesignComponents.BadgeTone.GOLD -> "◐ Active"
            TropicalDesignComponents.BadgeTone.WARNING -> "▲ Attention"
            TropicalDesignComponents.BadgeTone.ERROR -> "✕ Disconnected"
            TropicalDesignComponents.BadgeTone.NEUTRAL -> "○ Offline"
        }
        val textValue = if (label.isNotBlank()) label else prefix
        return TropicalDesignComponents.statusIndicator(context, textValue, tone)
    }

    fun offlineState(
        context: Context,
        title: String = "Offline",
        message: String = "No active network connection. Cached data stays preserved until reconnection.",
        onRetry: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return TropicalDesignComponents.standardCard(context, paddingDp = 18f, cornerDp = 16f).apply {
            background = TropicalDesignComponents.cardDrawable(context, fillHex = p.amberSoft, strokeHex = p.amber, cornerDp = 16f)
            addView(TextView(context).apply {
                text = "▲ $title"
                textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(p.amber))
            })
            addView(TextView(context).apply {
                text = message
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textPrimary))
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
                setPadding(0, dp(context, 6f), 0, 0)
            })
            if (onRetry != null) {
                addView(TropicalDesignComponents.secondaryButton(context, "Retry connection", accentGold = true, onClick = onRetry).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(context, 12f) }
                })
            }
        }
    }

    fun permissionDeniedState(
        context: Context,
        permissionTitle: String,
        explanation: String,
        actionLabel: String = "Open Settings",
        onGrant: () -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18f), dp(context, 16f), dp(context, 18f), dp(context, 16f))
            background = TropicalDesignComponents.cardDrawable(context, fillHex = p.errorSoft, strokeHex = p.error, cornerDp = 16f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10f) }

            addView(TextView(context).apply {
                text = "✕ Permission required: $permissionTitle"
                textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(p.error))
            })
            addView(TextView(context).apply {
                text = explanation
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textPrimary))
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
                setPadding(0, dp(context, 6f), 0, 0)
            })
            addView(TropicalDesignComponents.primaryButton(context, actionLabel, useGold = true, onClick = onGrant).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 12f) }
            })
        }
    }

    fun bottomSheet(
        context: Context,
        title: String,
        subtitle: String? = null,
        bodyContent: View,
        footerContent: View? = null,
        onDismiss: (() -> Unit)? = null
    ): Dialog {
        val p = EverydayTropicalTheme.palette(context)
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val shell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = TropicalDesignComponents.cardDrawable(
                context = context,
                fillHex = p.modal,
                strokeHex = p.borderFocus,
                cornerDp = 22f
            )
            setPadding(dp(context, 18f), dp(context, 18f), dp(context, 18f), dp(context, 16f))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10f) }
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = title
            textSize = EverydayTropicalTheme.Typography.SECTION_HEADING_SP
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
            includeFontPadding = false
        })
        if (!subtitle.isNullOrBlank()) {
            titleCol.addView(TextView(context).apply {
                text = subtitle
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(context, 3f), 0, 0)
            })
        }
        headerRow.addView(titleCol)
        headerRow.addView(TextView(context).apply {
            text = "Close"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            gravity = Gravity.CENTER
            contentDescription = "Close sheet"
            minWidth = dp(context, 60f)
            minHeight = dp(context, 48f)
            setPadding(dp(context, 12f), dp(context, 8f), dp(context, 12f), dp(context, 8f))
            background = TropicalDesignComponents.cardDrawable(context, fillHex = p.surfaceAlt, strokeHex = p.borderInput, cornerDp = 12f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dialog.dismiss()
            }
        })
        shell.addView(headerRow)

        val scroll = ScrollView(context).apply {
            isFillViewport = false
            addView(bodyContent)
        }
        shell.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        if (footerContent != null) {
            shell.addView(footerContent, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 10f) })
        }

        dialog.setContentView(shell)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { onDismiss?.invoke() }
        EverydayTropicalTheme.applyThemeTypographyAndContrast(context, shell)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            val dm = context.resources.displayMetrics
            setLayout(
                (dm.widthPixels - dp(context, 24f)).coerceAtMost(dp(context, 600f)),
                (dm.heightPixels * 0.88f).toInt()
            )
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                decorView.setOnApplyWindowInsetsListener { v, insets ->
                    val ime = insets.getInsets(android.view.WindowInsets.Type.ime() or android.view.WindowInsets.Type.navigationBars())
                    v.setPadding(0, 0, 0, ime.bottom)
                    insets
                }
            }
        }
        return dialog
    }
}
