@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Modular EverydayIsUseful-inspired Home Dashboard components for StrictRecords.
 *
 * Hierarchy:
 * 1. Tropical Entrance Hero (Date, Greeting, Large Live Clock, Routine Status, Secondary StrictBot)
 * 2. Strict Session Status (High-priority active timer OR calm inactive state)
 * 3. Daily Progress Overview (Separate Points Today & Available Coins summary panels)
 * 4. Today's Schedule (Single vertical timeline filtering out completed tasks)
 * 5. Quick Actions (Compact 2-column / 3-column grid for 6 core destinations)
 * 6. Active Restrictions & Rewards (Clean summary card with in-place expand/collapse)
 * 7. Connected Devices (Compact Windows/Android/iOS sync status, pending count, errors)
 * 8. Up Next (Single highest-priority next action at bottom of dashboard)
 */
object HomeDashboardUi {

    data class HeroWindowStatus(
        val headline: String,
        val timeRange: String = "",
        val detailLine: String = "",
        val isOpenNow: Boolean = false,
        val hasWindow: Boolean = false
    )

    data class HeroData(
        val dateDisplay: String,
        val timeDisplay: String,
        val greeting: String,
        val motivationalLine: String,
        val routineStatusLabel: String,
        val routineStatusTone: TropicalDesignComponents.BadgeTone,
        val botStateText: String,
        val isSynced: Boolean,
        val windowStatus: HeroWindowStatus? = null
    )

    data class HeroHandles(
        val view: LinearLayout,
        val liveClockTv: TextView,
        val botStatusTv: TextView?,
        val mascotView: ImageView
    )

    data class StrictSessionData(
        val isActive: Boolean,
        val sessionId: String,
        val phaseLabel: String,
        val phaseTone: TropicalDesignComponents.BadgeTone,
        val timerDisplay: String,
        val timerSubtitle: String,
        val windowsLabel: String,
        val windowsOnline: Boolean,
        val androidMonitoringLabel: String,
        val androidHealthy: Boolean,
        val iosLabel: String?,
        val latestVerificationLabel: String,
        val hasUsagePermission: Boolean
    )

    data class StrictSessionHandles(
        val view: LinearLayout,
        val timerTv: TextView?
    )

    data class DailyProgressData(
        val pointsToday: Int,
        val dailyTarget: Int,
        val verifiedPoints: Int,
        val provisionalPoints: Int,
        val progressAccentHex: String,
        val pointsSubtitle: String,
        val availableCoins: Int,
        val coinDebt: Int,
        val pointsToNextCoin: Int,
        val coinsLoaded: Boolean
    )

    data class ScheduleEntry(
        val title: String,
        val timeRange: String,
        val categoryLabel: String,
        val pointsLabel: String,
        val isOpenNow: Boolean,
        val isUrgent: Boolean,
        val actionLabel: String,
        val onClick: () -> Unit
    )

    data class ScheduleSectionHandles(
        val view: LinearLayout,
        val windowRangeTv: TextView?,
        val windowStateTv: TextView?,
        val windowCountdownTv: TextView?,
        val windowActionBtn: TextView?
    )

    data class QuickActionItem(
        val iconSymbol: String,
        val label: String,
        val subLabel: String,
        val highlightAccent: Boolean = false,
        val onClick: () -> Unit
    )

    data class AppRestrictionSummary(
        val appName: String,
        val isAllowed: Boolean,
        val detailLine: String
    )

    data class ActiveEntitlementSummary(
        val packageName: String,
        val statusDetail: String
    )

    data class RestrictionsRewardsData(
        val apps: List<AppRestrictionSummary>,
        val unlockHeadline: String,
        val allUnlocked: Boolean,
        val earlySleepBadge: String,
        val earlySleepDetail: String,
        val activeEntitlements: List<ActiveEntitlementSummary>
    )

    data class ConnectedDevicesData(
        val windowsName: String,
        val windowsStateLabel: String,
        val windowsTone: TropicalDesignComponents.BadgeTone,
        val androidStateLabel: String,
        val androidTone: TropicalDesignComponents.BadgeTone,
        val iosStateLabel: String?,
        val lastSyncLabel: String,
        val pendingSyncCount: Int,
        val errorSummary: String?,
        val isOnline: Boolean
    )

    data class UpNextData(
        val eyebrow: String,
        val title: String,
        val subtitle: String,
        val actionLabel: String,
        val tone: TropicalDesignComponents.BadgeTone,
        val onAction: () -> Unit
    )

    data class LocationVerifiedPlacesData(
        val places: List<VerifiedPlacesManager.VerifiedPlace>,
        val hasPermission: Boolean,
        val gpsStatusLabel: String,
        val gpsTone: TropicalDesignComponents.BadgeTone,
        val currentLocationSummary: String,
        val gpsAccuracyLabel: String,
        val syncStatusLabel: String,
        val syncTone: TropicalDesignComponents.BadgeTone,
        val lastVerificationLabel: String,
        val pendingSyncCount: Int
    )

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).toInt()

    private fun applyTap(view: View, onClick: () -> Unit) {
        view.isClickable = true
        view.isFocusable = true
        view.setOnClickListener { onClick() }
    }

    // ── 1. HERO SECTION — TROPICAL ENTRANCE ──────────────────────────────

    fun buildHeroSection(
        context: Context,
        data: HeroData,
        isTablet: Boolean,
        onOpenStrictBot: () -> Unit,
        onOpenSummary: () -> Unit
    ): HeroHandles {
        val p = EverydayTropicalTheme.palette(context)
        val heroBgHex = if (p.isLight) "#DCFCF8EE" else "#CC10221A"
        val heroStrokeHex = if (p.isLight) "#D4C6A6" else "#355846"

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dp(context, if (isTablet) 20f else 16f)
            val padV = dp(context, if (isTablet) 18f else 15f)
            setPadding(padH, padV, padH, dp(context, 14f))
            background = TropicalDesignComponents.cardDrawable(
                context = context,
                fillHex = heroBgHex,
                strokeHex = heroStrokeHex,
                cornerDp = 20f,
                strokeWidthDp = 1f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 14f)
            }
        }

        // Top row: Date + Routine Status badge (Left) & Compact secondary StrictBot button (Right)
        val topMetaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 10f)
            }
        }

        val dateCol = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 8f)
            }
        }
        dateCol.addView(TextView(context).apply {
            text = data.dateDisplay
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textSecondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        dateCol.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(context, 8f), dp(context, 1f))
        })
        dateCol.addView(
            TropicalDesignComponents.statusBadge(
                context = context,
                label = data.routineStatusLabel,
                tone = data.routineStatusTone
            )
        )
        topMetaRow.addView(dateCol)

        // Small, visually secondary StrictBot avatar trigger (36dp inside 44dp touch frame)
        val mascotImg = ImageView(context).apply {
            setImageResource(R.drawable.strict_bot_mascot)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "StrictBot assistant"
            layoutParams = FrameLayout.LayoutParams(dp(context, 28f), dp(context, 28f), Gravity.CENTER)
        }
        val mascotChip = FrameLayout(context).apply {
            background = TropicalDesignComponents.cardDrawable(
                context = context,
                fillHex = p.surfaceAlt,
                strokeHex = p.border,
                cornerDp = 99f
            )
            layoutParams = LinearLayout.LayoutParams(dp(context, 38f), dp(context, 38f))
            addView(mascotImg)
            applyTap(this, onOpenStrictBot)
        }
        topMetaRow.addView(mascotChip)
        card.addView(topMetaRow)

        // Greeting (Editorial Serif)
        card.addView(TextView(context).apply {
            text = data.greeting
            textSize = if (isTablet) 28f else 24f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 4f)
            }
        })

        // Large, calm, readable Live Clock
        val liveClockTv = TextView(context).apply {
            text = data.timeDisplay
            textSize = if (isTablet) 36f else 32f
            typeface = EverydayTropicalTheme.monoBold(context)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(p.accentGoldText))
            letterSpacing = -0.02f
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 6f)
            }
        }
        card.addView(liveClockTv)

        // Dynamic schedule-status banner (replaces static Wake-Up hint when provided)
        val ws = data.windowStatus
        if (ws != null) {
            val bannerFill = if (ws.isOpenNow) p.greenSoft else p.surfaceAlt
            val bannerStroke = if (ws.isOpenNow) p.green else p.border
            val banner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(context, 12f), dp(context, 9f), dp(context, 12f), dp(context, 9f))
                background = TropicalDesignComponents.cardDrawable(
                    context = context,
                    fillHex = bannerFill,
                    strokeHex = bannerStroke,
                    cornerDp = 12f,
                    strokeWidthDp = 1f
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, 12f)
                }
            }
            banner.addView(TextView(context).apply {
                text = ws.headline
                textSize = 13f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(if (ws.isOpenNow) p.green else p.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (ws.timeRange.isNotBlank()) {
                banner.addView(TextView(context).apply {
                    text = ws.timeRange
                    textSize = 12f
                    typeface = EverydayTropicalTheme.monoBold(context)
                    setTextColor(Color.parseColor(p.textSecondary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(context, 2f)
                    }
                })
            }
            if (ws.detailLine.isNotBlank()) {
                banner.addView(TextView(context).apply {
                    text = ws.detailLine
                    textSize = 12f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(if (ws.isOpenNow) p.accentGoldText else p.textSecondary))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(context, 2f)
                    }
                })
            }
            card.addView(banner)
        } else {
            // Short calm motivational / guidance line
            card.addView(TextView(context).apply {
                text = data.motivationalLine
                textSize = 13f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dp(context, 2.5f).toFloat(), 1f)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, 12f)
                }
            })
        }

        // Subtle footer links row (no bulky competing buttons)
        val footerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val botDot = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 99f).toFloat()
                setColor(Color.parseColor(if (data.isSynced) p.green else p.amber))
            }
            layoutParams = LinearLayout.LayoutParams(dp(context, 7f), dp(context, 7f)).apply {
                rightMargin = dp(context, 6f)
            }
        }
        footerRow.addView(botDot)

        val botStatusTv = TextView(context).apply {
            text = data.botStateText
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textDim))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 8f)
            }
        }
        footerRow.addView(botStatusTv)

        footerRow.addView(TextView(context).apply {
            text = "Daily Summary"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.accentGoldText))
            minimumHeight = dp(context, 36f)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 10f), dp(context, 4f), dp(context, 2f), dp(context, 4f))
            applyTap(this, onOpenSummary)
        })
        card.addView(footerRow)

        return HeroHandles(
            view = card,
            liveClockTv = liveClockTv,
            botStatusTv = botStatusTv,
            mascotView = mascotImg
        )
    }

    // ── 2. STRICT SESSION STATUS — HIGH PRIORITY ─────────────────────────

    fun buildStrictSessionPanel(
        context: Context,
        data: StrictSessionData,
        onViewStatus: () -> Unit,
        onGrantUsage: () -> Unit
    ): StrictSessionHandles {
        val p = EverydayTropicalTheme.palette(context)

        if (!data.isActive) {
            // Calm, clean inactive state (never an oversized warning)
            val card = TropicalDesignComponents.standardCard(
                context = context,
                paddingDp = 15f,
                cornerDp = 18f,
                accentGoldBorder = false,
                bottomMarginDp = 14f
            )
            applyTap(card, onViewStatus)

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 8f) }
            }
            topRow.addView(TextView(context).apply {
                text = "Strict Session"
                textSize = 16.5f
                typeface = EverydayTropicalTheme.serifBold(context)
                tag = "editorial_serif"
                setTextColor(Color.parseColor(p.textPrimary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            topRow.addView(
                TropicalDesignComponents.statusBadge(
                    context = context,
                    label = "OFF",
                    tone = TropicalDesignComponents.BadgeTone.NEUTRAL
                )
            )
            card.addView(topRow)

            card.addView(TextView(context).apply {
                text = "No active focus session right now. Monitoring engages automatically when started from Windows."
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 10f) }
            })

            val metaRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            metaRow.addView(TextView(context).apply {
                val winDot = if (data.windowsOnline) "●" else "○"
                val andDot = if (data.androidHealthy) "✓" else "!"
                text = "$winDot Windows: ${data.windowsLabel}   ·   $andDot Android: ${data.androidMonitoringLabel}"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(if (data.androidHealthy) p.textSecondary else p.amber))
                maxLines = 2
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(context, 8f)
                }
            })
            metaRow.addView(TextView(context).apply {
                text = "View Status →"
                textSize = 12f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.accentGoldText))
                minimumHeight = dp(context, 36f)
                gravity = Gravity.CENTER_VERTICAL
            })
            card.addView(metaRow)

            if (!data.hasUsagePermission) {
                card.addView(
                    TropicalDesignComponents.secondaryButton(
                        context = context,
                        label = "Grant Usage Access Permission",
                        accentGold = true,
                        onClick = onGrantUsage
                    ).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(context, 10f) }
                    }
                )
            }

            return StrictSessionHandles(card, null)
        }

        // ACTIVE STATE — Deep forest-green high-priority panel with antique-gold accent & prominent timer
        val activeFill = if (p.isLight) p.surfaceForest else "#E8132B21"
        val activePrimary = p.onForest
        val activeSecondary = "#D0DCD3"
        val activeGold = if (p.isLight) "#E7C573" else p.accentGold

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18f), dp(context, 16f), dp(context, 18f), dp(context, 16f))
            background = TropicalDesignComponents.cardDrawable(
                context = context,
                fillHex = activeFill,
                strokeHex = activeGold,
                cornerDp = 20f,
                strokeWidthDp = 1.4f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 14f)
            }
            applyTap(this, onViewStatus)
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8f) }
        }
        headerRow.addView(TextView(context).apply {
            text = "Strict Session"
            textSize = 17f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(activePrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(TextView(context).apply {
            text = "ON · ${data.phaseLabel.uppercase(Locale.US)}"
            textSize = 10f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor("#102117"))
            setPadding(dp(context, 10f), dp(context, 4f), dp(context, 10f), dp(context, 4f))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 99f).toFloat()
                setColor(Color.parseColor(activeGold))
            }
        })
        card.addView(headerRow)

        // Prominent Session Timer (Visual Priority)
        val timerTv = TextView(context).apply {
            text = data.timerDisplay
            textSize = 34f
            typeface = EverydayTropicalTheme.monoBold(context)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(activePrimary))
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 2f) }
        }
        card.addView(timerTv)

        card.addView(TextView(context).apply {
            text = data.timerSubtitle
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(activeGold))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 12f) }
        })

        // Compact real telemetry rows
        fun addActiveRow(label: String, value: String, valueHex: String = activePrimary) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 5f) }
            }
            row.addView(TextView(context).apply {
                text = label
                textSize = 12f
                typeface = EverydayTropicalTheme.sansRegular(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(activeSecondary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(context).apply {
                text = value
                textSize = 12f
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(valueHex))
            })
            card.addView(row)
        }

        addActiveRow("Windows", data.windowsLabel, if (data.windowsOnline) "#9CE2A6" else "#F2C97D")
        addActiveRow("Android Monitoring", data.androidMonitoringLabel, if (data.androidHealthy) "#9CE2A6" else "#F2C97D")
        if (!data.iosLabel.isNullOrBlank()) {
            addActiveRow("iOS Media", data.iosLabel, activePrimary)
        }
        addActiveRow("Latest Verification", data.latestVerificationLabel, activeSecondary)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 10f) }
        }
        btnRow.addView(
            TropicalDesignComponents.primaryButton(
                context = context,
                label = "View Status →",
                useGold = true,
                onClick = onViewStatus
            ).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        if (!data.hasUsagePermission) {
            btnRow.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(context, 8f), dp(context, 1f))
            })
            btnRow.addView(
                TropicalDesignComponents.secondaryButton(
                    context = context,
                    label = "Usage Access",
                    accentGold = true,
                    onClick = onGrantUsage
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )
        }
        card.addView(btnRow)

        return StrictSessionHandles(card, timerTv)
    }

    // ── 3. DAILY PROGRESS OVERVIEW (SEPARATE POINTS & COINS PANELS) ──────

    fun buildDailyProgressOverview(
        context: Context,
        data: DailyProgressData,
        onOpenPointsLedger: () -> Unit,
        onOpenMarketplace: () -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 14f)
            }
        }

        // Panel 1: POINTS TODAY
        val pointsCard = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 14f,
            cornerDp = 18f,
            accentGoldBorder = false,
            bottomMarginDp = 0f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                rightMargin = dp(context, 6f)
            }
            applyTap(this, onOpenPointsLedger)
        }

        pointsCard.addView(TextView(context).apply {
            text = "POINTS TODAY"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textSecondary))
            letterSpacing = 0.06f
        })

        val ptsNumRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, dp(context, 6f), 0, dp(context, 8f))
        }
        ptsNumRow.addView(TextView(context).apply {
            text = "${data.pointsToday}"
            textSize = 27f
            typeface = EverydayTropicalTheme.monoBold(context)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(data.progressAccentHex))
            includeFontPadding = false
        })
        ptsNumRow.addView(TextView(context).apply {
            text = " / ${data.dailyTarget} points"
            textSize = 12.5f
            typeface = EverydayTropicalTheme.monoRegular(context)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(p.textDim))
            setPadding(dp(context, 2f), 0, 0, dp(context, 3f))
        })
        pointsCard.addView(ptsNumRow)

        val frac = (data.pointsToday.toFloat() / data.dailyTarget.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        pointsCard.addView(
            TropicalDesignComponents.tropicalProgressBar(
                context = context,
                progressFraction = frac,
                useGoldFill = false
            )
        )

        val remainingTarget = (data.dailyTarget - data.pointsToday).coerceAtLeast(0)
        pointsCard.addView(TextView(context).apply {
            text = "Verified points: ${data.verifiedPoints}\nRemaining to daily target: $remainingTarget"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(context, 8f), 0, 0)
            setLineSpacing(dp(context, 2f).toFloat(), 1f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        })
        if (data.pointsSubtitle.isNotBlank()) {
            pointsCard.addView(TextView(context).apply {
                text = data.pointsSubtitle
                textSize = 10.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textDim))
                setPadding(0, dp(context, 4f), 0, 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }

        // Panel 2: AVAILABLE COINS
        val coinsCard = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 14f,
            cornerDp = 18f,
            accentGoldBorder = true,
            bottomMarginDp = 0f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                leftMargin = dp(context, 6f)
            }
            applyTap(this, onOpenMarketplace)
        }

        coinsCard.addView(TextView(context).apply {
            text = "AVAILABLE COINS"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.accentGoldText))
            letterSpacing = 0.06f
        })

        val coinsNumRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, dp(context, 6f), 0, dp(context, 6f))
        }
        coinsNumRow.addView(TextView(context).apply {
            text = "${data.availableCoins}"
            textSize = 27f
            typeface = EverydayTropicalTheme.monoBold(context)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(p.accentGoldText))
            includeFontPadding = false
        })
        coinsNumRow.addView(TextView(context).apply {
            text = if (data.availableCoins == 1) " Available Coin" else " Available Coins"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(dp(context, 3f), 0, 0, dp(context, 3f))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        coinsCard.addView(coinsNumRow)

        val coinThreshold = 150
        val effectiveRemaining = if (data.pointsToNextCoin in 1..coinThreshold) {
            data.pointsToNextCoin
        } else {
            (coinThreshold - (data.verifiedPoints.coerceAtLeast(0) % coinThreshold)).let { if (it == 0) coinThreshold else it }
        }
        val earnedTowardCoin = (coinThreshold - effectiveRemaining).coerceIn(0, coinThreshold)
        coinsCard.addView(
            TropicalDesignComponents.tropicalProgressBar(
                context = context,
                progressFraction = earnedTowardCoin.toFloat() / coinThreshold.toFloat(),
                useGoldFill = true
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(context, 6f)
                ).apply { bottomMargin = dp(context, 6f) }
            }
        )

        val coinSubText = when {
            data.coinDebt > 0 -> "Debt: ${data.coinDebt} Coin to clear"
            !data.coinsLoaded && data.availableCoins == 0 -> "$effectiveRemaining points remaining to next Coin ($earnedTowardCoin/$coinThreshold)"
            data.availableCoins == 0 -> "$effectiveRemaining points remaining to next Coin ($earnedTowardCoin/$coinThreshold)"
            else -> "Ready to spend · $effectiveRemaining pts to next Coin"
        }
        coinsCard.addView(TextView(context).apply {
            text = coinSubText
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(if (data.coinDebt > 0) p.error else p.textSecondary))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        })

        coinsCard.addView(TextView(context).apply {
            text = "Open Marketplace →"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.accentGoldText))
            setPadding(0, dp(context, 8f), 0, 0)
        })

        row.addView(pointsCard)
        row.addView(coinsCard)
        return row
    }

    // ── 4. TODAY'S SCHEDULE (ORGANIZED VERTICAL TIMELINE) ────────────────

    fun buildTodaysScheduleSection(
        context: Context,
        featuredNext: ScheduleEntry?,
        upcomingEntries: List<ScheduleEntry>,
        countdownInitialState: String,
        countdownInitialValue: String,
        onOpenFullSchedule: () -> Unit
    ): ScheduleSectionHandles {
        val p = EverydayTropicalTheme.palette(context)
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 14f) }
        }

        wrapper.addView(
            TropicalDesignComponents.sectionHeader(
                context = context,
                title = "Today's Schedule",
                actionLabel = "Full Schedule →",
                useGoldAccent = false,
                onAction = onOpenFullSchedule
            )
        )

        if (featuredNext == null && upcomingEntries.isEmpty()) {
            val emptyCard = TropicalDesignComponents.emptyState(
                context = context,
                title = "All Caught Up for Today",
                message = "Every scheduled checkpoint is complete. Open Full Schedule to review completed records or tomorrow's plan."
            )
            applyTap(emptyCard, onOpenFullSchedule)
            wrapper.addView(emptyCard)
            return ScheduleSectionHandles(wrapper, null, null, null, null)
        }

        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 15f,
            cornerDp = 18f,
            accentGoldBorder = false,
            bottomMarginDp = 0f
        )

        var rangeTv: TextView? = null
        var stateTv: TextView? = null
        var cdTv: TextView? = null
        var actionBtn: TextView? = null

        if (featuredNext != null) {
            val featuredRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(context, 12f), dp(context, 11f), dp(context, 12f), dp(context, 11f))
                background = TropicalDesignComponents.cardDrawable(
                    context = context,
                    fillHex = p.surfaceAlt,
                    strokeHex = if (featuredNext.isOpenNow) p.green else p.borderFocus,
                    cornerDp = 14f
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = if (upcomingEntries.isNotEmpty()) dp(context, 12f) else 0
                }
                applyTap(this, featuredNext.onClick)
            }

            // Left accent stem
            featuredRow.addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 99f).toFloat()
                    setColor(Color.parseColor(if (featuredNext.isOpenNow) p.green else p.accentGold))
                }
                layoutParams = LinearLayout.LayoutParams(dp(context, 3.5f), dp(context, 42f)).apply {
                    rightMargin = dp(context, 11f)
                }
            })

            // Vertical hierarchy so title, slot, submission window, countdown, and Submit Proof never clip or overlap the FAB
            val featuredCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val topMetaRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 4f) }
            }
            topMetaRow.addView(TextView(context).apply {
                text = featuredNext.categoryLabel.uppercase(Locale.US)
                textSize = 11f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(if (featuredNext.isOpenNow) p.green else p.accentGoldText))
                letterSpacing = 0.06f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            stateTv = TextView(context).apply {
                text = "Status: $countdownInitialState"
                textSize = 10.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(if (featuredNext.isOpenNow) p.green else p.accentGoldText))
                letterSpacing = 0.04f
            }
            topMetaRow.addView(stateTv)
            featuredCol.addView(topMetaRow)

            featuredCol.addView(TextView(context).apply {
                text = featuredNext.title
                textSize = 15f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(context, 2f), 0, dp(context, 4f))
            })

            rangeTv = TextView(context).apply {
                text = "Submission window: ${featuredNext.timeRange}"
                textSize = 12f
                typeface = EverydayTropicalTheme.monoRegular(context)
                tag = "telemetry_type"
                setTextColor(Color.parseColor(p.textSecondary))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            featuredCol.addView(rangeTv)

            val countdownRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 6f) }
            }
            countdownRow.addView(TextView(context).apply {
                text = if (featuredNext.isOpenNow) "Time remaining: " else "Opens in: "
                textSize = 12f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textSecondary))
            })
            cdTv = TextView(context).apply {
                text = countdownInitialValue
                textSize = 13f
                typeface = EverydayTropicalTheme.monoBold(context)
                tag = "telemetry_type"
                setTextColor(Color.parseColor(if (featuredNext.isOpenNow) p.green else p.textPrimary))
                setPadding(dp(context, 9f), dp(context, 3f), dp(context, 9f), dp(context, 3f))
                background = TropicalDesignComponents.cardDrawable(
                    context = context,
                    fillHex = if (featuredNext.isOpenNow) p.greenSoft else p.surfaceSolid,
                    strokeHex = if (featuredNext.isOpenNow) p.green else p.border,
                    cornerDp = 99f
                )
            }
            countdownRow.addView(cdTv)
            featuredCol.addView(countdownRow)

            actionBtn = TextView(context).apply {
                text = featuredNext.actionLabel
                textSize = 13f
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(p.onForest))
                gravity = Gravity.CENTER
                minimumHeight = dp(context, 48f)
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 14f).toFloat()
                    setColor(Color.parseColor(p.surfaceForest))
                    setStroke(dp(context, 1f), Color.parseColor(p.green))
                }
                setPadding(dp(context, 14f), dp(context, 10f), dp(context, 14f), dp(context, 10f))
                visibility = if (featuredNext.isOpenNow) View.VISIBLE else View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 10f) }
                applyTap(this, featuredNext.onClick)
            }
            featuredCol.addView(actionBtn)
            featuredRow.addView(featuredCol)
            card.addView(featuredRow)
        }

        // Remaining upcoming timeline items (max 3)
        upcomingEntries.forEachIndexed { idx, entry ->
            val isLast = idx == upcomingEntries.lastIndex
            val itemRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(context, 44f)
                setPadding(dp(context, 4f), dp(context, 6f), dp(context, 4f), dp(context, 6f))
                applyTap(this, entry.onClick)
            }

            // Timeline dot
            itemRow.addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 99f).toFloat()
                    setColor(Color.parseColor(if (entry.isOpenNow) p.green else p.accentGold))
                }
                layoutParams = LinearLayout.LayoutParams(dp(context, 8f), dp(context, 8f)).apply {
                    rightMargin = dp(context, 11f)
                }
            })

            val txtCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(context, 8f)
                }
            }
            txtCol.addView(TextView(context).apply {
                text = entry.title
                textSize = 13.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            txtCol.addView(TextView(context).apply {
                text = "${entry.timeRange} · ${entry.categoryLabel}"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            itemRow.addView(txtCol)

            if (entry.pointsLabel.isNotBlank()) {
                itemRow.addView(TextView(context).apply {
                    text = entry.pointsLabel
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.monoBold(context)
                    tag = "telemetry_type"
                    setTextColor(Color.parseColor(p.green))
                })
            }
            card.addView(itemRow)

            if (!isLast) {
                card.addView(View(context).apply {
                    setBackgroundColor(Color.parseColor(p.border))
                    alpha = 0.45f
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(context, 0.75f)
                    ).apply {
                        leftMargin = dp(context, 22f)
                    }
                })
            }
        }

        wrapper.addView(card)
        return ScheduleSectionHandles(wrapper, rangeTv, stateTv, cdTv, actionBtn)
    }

    // ── 5. QUICK ACTIONS (COMPACT 2-COL / 3-COL GRID) ────────────────────

    fun buildQuickActionsGrid(
        context: Context,
        items: List<QuickActionItem>,
        isTablet: Boolean
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 14f) }
        }

        wrapper.addView(
            TropicalDesignComponents.sectionHeader(
                context = context,
                title = "Quick Actions",
                useGoldAccent = true
            )
        )

        val cols = if (isTablet) 3 else 2
        val rows = items.chunked(cols)

        rows.forEachIndexed { rIdx, rowItems ->
            val rowLayout = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = if (rIdx < rows.lastIndex) dp(context, 8f) else 0
                }
            }

            rowItems.forEachIndexed { cIdx, item ->
                val tile = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(context, 60f)
                    setPadding(dp(context, 12f), dp(context, 10f), dp(context, 10f), dp(context, 10f))
                    background = TropicalDesignComponents.cardDrawable(
                        context = context,
                        fillHex = if (item.highlightAccent) p.greenSoft else p.surface,
                        strokeHex = if (item.highlightAccent) p.green else p.border,
                        cornerDp = 15f
                    )
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (cIdx > 0) leftMargin = dp(context, 4f)
                        if (cIdx < cols - 1) rightMargin = dp(context, 4f)
                    }
                    applyTap(this, item.onClick)
                }

                // Compact icon badge
                val iconTile = FrameLayout(context).apply {
                    background = TropicalDesignComponents.cardDrawable(
                        context = context,
                        fillHex = if (item.highlightAccent) p.surfaceForest else p.surfaceAlt,
                        strokeHex = if (item.highlightAccent) p.accentGold else p.border,
                        cornerDp = 10f
                    )
                    layoutParams = LinearLayout.LayoutParams(dp(context, 34f), dp(context, 34f)).apply {
                        rightMargin = dp(context, 9f)
                    }
                    addView(TextView(context).apply {
                        text = item.iconSymbol
                        textSize = 15f
                        setTextColor(Color.parseColor(if (item.highlightAccent) p.onForest else p.textPrimary))
                        gravity = Gravity.CENTER
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    })
                }
                tile.addView(iconTile)

                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                textCol.addView(TextView(context).apply {
                    text = item.label
                    textSize = 13f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(p.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                textCol.addView(TextView(context).apply {
                    text = item.subLabel
                    textSize = 11f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(if (item.highlightAccent) p.green else p.textSecondary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(context, 1.5f), 0, 0)
                })
                tile.addView(textCol)

                rowLayout.addView(tile)
            }

            // Fill remaining slots evenly if last row is short
            repeat(cols - rowItems.size) {
                rowLayout.addView(View(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(context, 4f) }
                })
            }

            wrapper.addView(rowLayout)
        }

        return wrapper
    }

    // ── 6. ACTIVE RESTRICTIONS & REWARDS (EXPANDABLE SUMMARY CARD) ───────

    fun buildRestrictionsAndRewardsSection(
        context: Context,
        data: RestrictionsRewardsData,
        initiallyExpanded: Boolean,
        onToggleExpanded: (Boolean) -> Unit,
        onOpenRewards: () -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        var expanded = initiallyExpanded

        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 14f) }
        }

        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 15f,
            cornerDp = 18f,
            accentGoldBorder = false,
            bottomMarginDp = 0f
        )

        // Header Row with Expand / Collapse toggle
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(context, 40f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10f) }
        }
        headerRow.addView(TextView(context).apply {
            text = "Restrictions & Rewards"
            textSize = 16.5f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        val toggleLabel = TextView(context).apply {
            text = if (expanded) "Hide Details ▴" else "Details ▾"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.accentGoldText))
            setPadding(dp(context, 10f), dp(context, 5f), dp(context, 4f), dp(context, 5f))
        }
        headerRow.addView(toggleLabel)
        card.addView(headerRow)

        // Summary Row: Clean readable status pills for YouTube, Instagram, Spotify (first 3)
        val pillsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10f) }
        }
        data.apps.take(3).forEachIndexed { idx, app ->
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(context, 10f), dp(context, 8f), dp(context, 10f), dp(context, 8f))
                background = TropicalDesignComponents.cardDrawable(
                    context = context,
                    fillHex = if (app.isAllowed) p.greenSoft else p.errorSoft,
                    strokeHex = if (app.isAllowed) p.green else p.error,
                    cornerDp = 12f
                )
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) leftMargin = dp(context, 4f)
                    if (idx < 2) rightMargin = dp(context, 4f)
                }
            }
            chip.addView(TextView(context).apply {
                text = app.appName
                textSize = 12f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            chip.addView(TextView(context).apply {
                text = if (app.isAllowed) "Allowed" else "Restricted"
                textSize = 11f
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(if (app.isAllowed) p.green else p.error))
                setPadding(0, dp(context, 2f), 0, 0)
            })
            pillsRow.addView(chip)
        }
        card.addView(pillsRow)

        // Single concise unlock headline + active pass highlight if any
        card.addView(TextView(context).apply {
            text = data.unlockHeadline
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(if (data.allUnlocked) p.green else p.textSecondary))
            setLineSpacing(dp(context, 2f).toFloat(), 1f)
        })

        if (data.activeEntitlements.isNotEmpty()) {
            val firstPass = data.activeEntitlements.first()
            card.addView(TextView(context).apply {
                text = "Active Pass: ${firstPass.packageName} · ${firstPass.statusDetail}"
                textSize = 12f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.accentGoldText))
                setPadding(0, dp(context, 6f), 0, 0)
            })
        }

        // Expandable Details Container
        val detailsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (expanded) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 12f) }
        }

        detailsBox.addView(View(context).apply {
            setBackgroundColor(Color.parseColor(p.border))
            alpha = 0.6f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(context, 1f)
            ).apply { bottomMargin = dp(context, 10f) }
        })

        // Detailed app enforcement list
        detailsBox.addView(TextView(context).apply {
            text = "APP ENFORCEMENT RULES"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textDim))
            letterSpacing = 0.06f
            setPadding(0, 0, 0, dp(context, 6f))
        })
        data.apps.forEach { app ->
            val r = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 6f) }
            }
            r.addView(TextView(context).apply {
                text = "${app.appName}: ${if (app.isAllowed) "Allowed" else "Restricted"}"
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(if (app.isAllowed) p.green else p.error))
            })
            r.addView(TextView(context).apply {
                text = app.detailLine
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
            })
            detailsBox.addView(r)
        }

        // Early Sleep Reward block
        val esBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 11f), dp(context, 9f), dp(context, 11f), dp(context, 9f))
            background = TropicalDesignComponents.cardDrawable(
                context = context,
                fillHex = p.surfaceAlt,
                strokeHex = p.border,
                cornerDp = 12f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(context, 6f)
                bottomMargin = dp(context, 10f)
            }
        }
        val esHead = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        esHead.addView(TextView(context).apply {
            text = "Early Sleep Reward (1 YouTube Video)"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        esHead.addView(TextView(context).apply {
            text = data.earlySleepBadge
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.accentGoldText))
        })
        esBox.addView(esHead)
        esBox.addView(TextView(context).apply {
            text = data.earlySleepDetail
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(context, 4f), 0, 0)
        })
        detailsBox.addView(esBox)

        if (data.activeEntitlements.size > 1) {
            detailsBox.addView(TextView(context).apply {
                text = "ACTIVE MARKETPLACE ENTITLEMENTS"
                textSize = 11f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.accentGoldText))
                letterSpacing = 0.06f
                setPadding(0, 0, 0, dp(context, 4f))
            })
            data.activeEntitlements.forEach { ent ->
                detailsBox.addView(TextView(context).apply {
                    text = "• ${ent.packageName} — ${ent.statusDetail}"
                    textSize = 12f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textPrimary))
                    setPadding(0, 0, 0, dp(context, 4f))
                })
            }
        }

        detailsBox.addView(
            TropicalDesignComponents.secondaryButton(
                context = context,
                label = "Open Rewards & Marketplace →",
                accentGold = true,
                onClick = onOpenRewards
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 4f) }
            }
        )

        card.addView(detailsBox)

        applyTap(headerRow) {
            expanded = !expanded
            detailsBox.visibility = if (expanded) View.VISIBLE else View.GONE
            toggleLabel.text = if (expanded) "Hide Details ▴" else "Details ▾"
            onToggleExpanded(expanded)
        }

        wrapper.addView(card)
        return wrapper
    }

    // ── 7. CONNECTED DEVICES (COMPACT SYNC PANEL) ────────────────────────

    fun buildConnectedDevicesPanel(
        context: Context,
        data: ConnectedDevicesData,
        onOpenDeviceManagement: () -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)

        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 15f,
            cornerDp = 18f,
            accentGoldBorder = false,
            bottomMarginDp = 14f
        )
        applyTap(card, onOpenDeviceManagement)

        val headRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10f) }
        }
        headRow.addView(TextView(context).apply {
            text = "Connected Devices"
            textSize = 16.5f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headRow.addView(TextView(context).apply {
            text = "Manage →"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.accentGoldText))
        })
        card.addView(headRow)

        fun addDeviceRow(name: String, stateText: String, tone: TropicalDesignComponents.BadgeTone) {
            val r = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 8f) }
            }
            r.addView(TextView(context).apply {
                text = name
                textSize = 13f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            r.addView(TropicalDesignComponents.statusBadge(context, stateText, tone))
            card.addView(r)
        }

        addDeviceRow(data.windowsName, data.windowsStateLabel, data.windowsTone)
        addDeviceRow("Android Monitoring", data.androidStateLabel, data.androidTone)
        if (!data.iosStateLabel.isNullOrBlank()) {
            addDeviceRow("iOS Companion", data.iosStateLabel, TropicalDesignComponents.BadgeTone.NEUTRAL)
        }

        // Sync footer
        val footerText = buildString {
            append("Last sync: ${data.lastSyncLabel}")
            if (data.pendingSyncCount > 0) {
                append("  ·  Pending sync: ${data.pendingSyncCount}")
            }
        }
        card.addView(TextView(context).apply {
            tag = "sr_home_pending_sync_footer"
            text = footerText
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(context, 4f), 0, 0)
        })

        if (!data.errorSummary.isNullOrBlank()) {
            card.addView(TextView(context).apply {
                text = data.errorSummary
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.error))
                setPadding(0, dp(context, 6f), 0, 0)
            })
        }

        return card
    }

    // ── 8. UP NEXT (SINGLE FOCUSED NEXT ACTION) ──────────────────────────

    fun buildUpNextCard(
        context: Context,
        data: UpNextData
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            tag = "sr_home_up_next_card"
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 16f), dp(context, 14f), dp(context, 14f), dp(context, 14f))
            background = TropicalDesignComponents.cardDrawable(
                context = context,
                fillHex = p.surface,
                strokeHex = p.borderFocus,
                cornerDp = 18f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 12f)
            }
            applyTap(this, data.onAction)
        }

        val accentColor = when (data.tone) {
            TropicalDesignComponents.BadgeTone.GOLD, TropicalDesignComponents.BadgeTone.WARNING -> p.accentGold
            TropicalDesignComponents.BadgeTone.ERROR -> p.error
            else -> p.green
        }
        card.addView(View(context).apply {
            background = TropicalDesignComponents.cardDrawable(context, accentColor, null, cornerDp = 99f)
            layoutParams = LinearLayout.LayoutParams(dp(context, 3f), dp(context, 38f)).apply {
                rightMargin = dp(context, 12f)
            }
        })

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 12f)
            }
        }
        textCol.addView(TextView(context).apply {
            text = data.eyebrow.uppercase(Locale.US)
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.accentGoldText))
            letterSpacing = 0.08f
        })
        textCol.addView(TextView(context).apply {
            text = data.title
            textSize = 15f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(context, 3f), 0, dp(context, 3f))
        })
        textCol.addView(TextView(context).apply {
            text = data.subtitle
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(context, 2f).toFloat(), 1f)
        })
        card.addView(textCol)

        card.addView(
            TropicalDesignComponents.primaryButton(
                context = context,
                label = data.actionLabel,
                useGold = data.tone == TropicalDesignComponents.BadgeTone.GOLD || data.tone == TropicalDesignComponents.BadgeTone.WARNING,
                onClick = data.onAction
            ).apply {
                maxLines = 1
                isSingleLine = true
            }
        )

        return card
    }

    // ── GLOBAL LOCATION & VERIFIED PLACES CARD ─────────────────────────

    fun buildLocationVerifiedPlacesCard(
        context: Context,
        data: LocationVerifiedPlacesData,
        onManagePlaces: () -> Unit,
        onRegisterCurrentLocation: () -> Unit,
        onRefreshGps: () -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 15f,
            cornerDp = 18f,
            bottomMarginDp = 14f
        )

        // Header row: Title + GPS badge + Sync badge
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8f) }
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 8f)
            }
        }
        titleCol.addView(TextView(context).apply {
            text = "LOCATION & VERIFIED PLACES"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.green))
            letterSpacing = 0.08f
        })
        titleCol.addView(TextView(context).apply {
            text = "${data.places.size} Registered Place${if (data.places.size == 1) "" else "s"}"
            textSize = 15f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        header.addView(titleCol)

        val badgesCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        badgesCol.addView(
            TropicalDesignComponents.statusBadge(context, data.gpsStatusLabel, data.gpsTone).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 4f) }
            }
        )
        badgesCol.addView(TropicalDesignComponents.statusBadge(context, data.syncStatusLabel, data.syncTone))
        header.addView(badgesCol)
        card.addView(header)

        // Separated status rows: A. Current Live GPS, B. Last Successful Verification, C. Cloud Sync
        val infoBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 11f), dp(context, 9f), dp(context, 11f), dp(context, 9f))
            background = TropicalDesignComponents.cardDrawable(context, p.surfaceSolid, p.border, 12f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10f) }
        }
        val permStr = if (data.hasPermission) "Permission granted" else "Permission required"
        infoBox.addView(TextView(context).apply {
            text = "Current GPS: ${data.gpsAccuracyLabel} · $permStr"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            setOnClickListener { onRefreshGps() }
        })
        infoBox.addView(TextView(context).apply {
            text = "Last verified: ${data.lastVerificationLabel}"
            textSize = 11.5f
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(context, 4f), 0, dp(context, 4f))
        })
        infoBox.addView(TextView(context).apply {
            text = "Cloud sync: ${data.syncStatusLabel.replace("✓", "").trim()}"
            textSize = 11.5f
            setTextColor(Color.parseColor(p.green))
        })
        card.addView(infoBox)

        // Compact registered places chips
        if (data.places.isNotEmpty()) {
            val chipGrid = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 10f) }
            }
            data.places.take(6).chunked(2).forEach { pair ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(context, 6f) }
                }
                pair.forEachIndexed { idx, pl ->
                    val icon = when (pl.category) {
                        VerifiedPlacesManager.PlaceCategory.COLLEGE -> "🎓"
                        VerifiedPlacesManager.PlaceCategory.OFFICE -> "🏢"
                        VerifiedPlacesManager.PlaceCategory.GYM -> "🏋️"
                        VerifiedPlacesManager.PlaceCategory.HOME -> "🏠"
                        VerifiedPlacesManager.PlaceCategory.TRAVEL -> "✈️"
                        VerifiedPlacesManager.PlaceCategory.CUSTOM -> "📍"
                    }
                    val chip = TextView(context).apply {
                        text = "$icon ${pl.placeName} (${pl.category.displayLabel})"
                        textSize = 11.5f
                        typeface = EverydayTropicalTheme.sansRegular(context)
                        setTextColor(Color.parseColor(p.textPrimary))
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(context, 10f), dp(context, 8f), dp(context, 10f), dp(context, 8f))
                        background = TropicalDesignComponents.cardDrawable(context, p.greenSoft, p.border, 10f)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx == 0 && pair.size > 1) rightMargin = dp(context, 6f)
                        }
                        setOnClickListener { onManagePlaces() }
                    }
                    row.addView(chip)
                }
                chipGrid.addView(row)
            }
            card.addView(chipGrid)
        } else {
            card.addView(TextView(context).apply {
                text = "Suggested initial College: ${VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME} (requires actual GPS confirmation in Manage Places)."
                textSize = 11.5f
                setTextColor(Color.parseColor(p.amber))
                setPadding(0, 0, 0, dp(context, 10f))
            })
        }

        // Action row: Manage Places + Register Current Location (equal height, >=48dp, uniform styling)
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        actions.addView(
            TextView(context).apply {
                text = "Manage Places"
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(p.onForest))
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                minimumHeight = dp(context, 48f)
                setPadding(dp(context, 10f), dp(context, 10f), dp(context, 10f), dp(context, 10f))
                background = TropicalDesignComponents.cardDrawable(context, p.surfaceForest, p.green, 14f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    rightMargin = dp(context, 8f)
                }
                applyTap(this, onManagePlaces)
            }
        )
        actions.addView(
            TextView(context).apply {
                text = "Register Current Location"
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(p.green))
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                minimumHeight = dp(context, 48f)
                setPadding(dp(context, 10f), dp(context, 10f), dp(context, 10f), dp(context, 10f))
                background = TropicalDesignComponents.cardDrawable(context, p.greenSoft, p.green, 14f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                applyTap(this, onRegisterCurrentLocation)
            }
        )
        card.addView(actions)

        return card
    }

    // ── COLLEGE ATTENDANCE & MUSIC PASS QUICK VERIFICATION CARD ────────

    data class CollegeQuickVerifyData(
        val collegePlace: VerifiedPlacesManager.VerifiedPlace?,
        val hasLocationPermission: Boolean,
        val isChecking: Boolean,
        val lastFix: VerifiedPlacesManager.ActivityLocationFix?,
        val musicPass: CollegeMusicPassManager.DailyCollegeMusicPass,
        val remainingSeconds: Long,
        val pendingSyncCount: Int,
        val lastVerificationSummary: org.json.JSONObject? = null,
        val isRetryingSync: Boolean = false,
        val checkpointSnapshot: CollegeCheckpointManager.CollegeSessionUiSnapshot? = null,
        val mediaAccessStatus: MediaAccessProbe.MediaAccessStatus = musicPass.mediaAccessStatus,
        val nextMidnightResetLabel: String = "",
        val playbackStateOverride: CollegeMusicPassManager.PlaybackDetectionState? = null
    )

    internal data class CollegeAttendanceCardModel(
        val badgeText: String,
        val badgeTone: StrictRecordsDesignSystem.StatusTone,
        val institutionRegistration: String,
        val lastSuccessfulVerification: String,
        val currentGps: String,
        val currentVerification: String,
        val cloudSynchronization: String,
        val musicRemainingLine: String,
        val musicAllowanceLine: String,
        val musicAuthorizedLine: String,
        val musicPlaybackStateLine: String,
        val primaryButtonLabel: String,
        val primaryButtonVariant: StrictRecordsDesignSystem.ButtonVariant,
        val primaryActionKind: String,
        val registeredPlaceName: String = "",
        val hourlyIntervalLine: String = "Inactive",
        val nextCheckpointCountdownLine: String = "--:--",
        val completedCheckpointsLine: String = "0 completed",
        val pendingEvidenceStateLine: String = "NONE",
        val showSubmitCheckpointCta: Boolean = false,
        val mediaAccessStatus: MediaAccessProbe.MediaAccessStatus = MediaAccessProbe.MediaAccessStatus.AVAILABLE,
        val nextMidnightResetLine: String = ""
    )

    internal fun formatMusicAppDisplayName(packageName: String): String {
        val pkg = packageName.trim()
        return when (pkg) {
            "com.spotify.music" -> "Spotify"
            "com.sec.android.app.music" -> "Samsung Music"
            "com.google.android.apps.youtube.music" -> "YouTube Music"
            "" -> "Music"
            else -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercase(Locale.US) }
        }
    }

    internal fun buildCollegeAttendanceCardModel(
        data: CollegeQuickVerifyData,
        nowWallMs: Long = System.currentTimeMillis()
    ): CollegeAttendanceCardModel {
        val fix = data.lastFix
        val fixStatus = fix?.status
        val isFixAgeFresh = fix != null &&
            (fix.fixTimestampMs <= 0L || (nowWallMs - fix.fixTimestampMs) in 0L..VerifiedPlacesManager.MAX_FIX_AGE_MS)
        val hasCurrentLiveGps = data.hasLocationPermission &&
            !data.isChecking &&
            fix != null &&
            fix.hasUsableGps &&
            isFixAgeFresh
        val cpSnap = data.checkpointSnapshot
        val isSessionPausedGpsSuspended = cpSnap?.statusLabel == CollegeCheckpointManager.STATUS_PAUSED_GPS_SUSPENDED ||
            cpSnap?.gpsState == CollegeCheckpointManager.GPS_SUSPENDED
        val isFreshlyVerifiedNow = hasCurrentLiveGps &&
            fix != null &&
            fix.status == VerifiedPlacesManager.GlobalLocationStatus.VERIFIED &&
            !fix.isMockLocation &&
            !isSessionPausedGpsSuspended

        val hasPriorPassToday = data.musicPass.state == CollegeMusicPassManager.PassState.MUSIC_UNLOCKED ||
            data.musicPass.state == CollegeMusicPassManager.PassState.DAILY_ALLOWANCE_EXHAUSTED

        // 1. Institution Registration
        val institutionRegistration = when {
            data.collegePlace == null -> "Not registered"
            data.collegePlace.isConfirmed() -> "Registered"
            else -> "Not registered"
        }

        // 2. Last successful verification (original timestamp + accuracy, or None)
        val lastSuccessfulVerification = run {
            if (fix != null && fix.isVerified) {
                val ts = fix.capturedAtIst.ifBlank { VerifiedPlacesManager.formatIstDisplay(fix.capturedAtUtc) }
                val acc = fix.accuracyMeters?.let { "±${it.toInt()} m" }.orEmpty()
                if (acc.isNotBlank()) "$ts · $acc" else ts
            } else {
                val summary = data.lastVerificationSummary
                val summaryStatus = summary?.optString("status", "").orEmpty()
                val summaryIst = summary?.optString("verified_at_ist", "").orEmpty().ifBlank {
                    summary?.optString("verified_at_utc", "")?.takeIf { it.isNotBlank() }?.let {
                        VerifiedPlacesManager.formatIstDisplay(it)
                    }.orEmpty()
                }
                val summaryAcc = if (summary != null && summary.has("accuracy_meters") && !summary.isNull("accuracy_meters")) {
                    "±${summary.optDouble("accuracy_meters").toInt()} m"
                } else ""
                when {
                    summary != null && summaryStatus.equals("VERIFIED", ignoreCase = true) &&
                        summaryIst.isNotBlank() && summaryIst != "Not yet recorded" -> {
                        if (summaryAcc.isNotBlank()) "$summaryIst · $summaryAcc" else summaryIst
                    }
                    data.musicPass.latestVerifiedAtMs > 0L -> {
                        val fmt = java.text.SimpleDateFormat("dd MMM, hh:mm a 'IST'", Locale.US).apply {
                            timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
                        }
                        fmt.format(java.util.Date(data.musicPass.latestVerifiedAtMs))
                    }
                    else -> "None"
                }
            }
        }

        // 3. Current GPS
        val currentGps = when {
            !data.hasLocationPermission -> "Permission required"
            data.isChecking -> "Checking..."
            hasCurrentLiveGps -> "Live"
            else -> "Unavailable"
        }

        // 4. Current verification
        val currentVerification = if (isFreshlyVerifiedNow) "Freshly verified" else "Not freshly verified"

        // 5. Cloud synchronization
        val cloudSynchronization = if (data.pendingSyncCount > 0) "Pending (${data.pendingSyncCount})" else "Synced"

        // Badge: NEVER display COLLEGE VERIFIED when current GPS is unavailable or session GPS is suspended
        val (badgeText, badgeTone, buttonLabel, buttonVariant, actionKind) = when {
            data.collegePlace == null -> Quint(
                "NOT REGISTERED",
                StrictRecordsDesignSystem.StatusTone.WARNING,
                "Register College",
                StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                "REGISTER"
            )
            !data.hasLocationPermission -> Quint(
                "PERMISSION REQUIRED",
                StrictRecordsDesignSystem.StatusTone.WARNING,
                "Grant Permission",
                StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                "PERMISSION"
            )
            data.isChecking -> Quint(
                "CHECKING",
                StrictRecordsDesignSystem.StatusTone.INFO,
                "Checking location...",
                StrictRecordsDesignSystem.ButtonVariant.LOADING,
                "NONE"
            )
            isSessionPausedGpsSuspended -> Quint(
                "PAUSED · GPS SUSPENDED",
                StrictRecordsDesignSystem.StatusTone.WARNING,
                "Re-verify GPS",
                StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                "VERIFY"
            )
            isFreshlyVerifiedNow -> Quint(
                "COLLEGE VERIFIED",
                StrictRecordsDesignSystem.StatusTone.SUCCESS,
                "Re-verify College Location",
                StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
                "VERIFY"
            )
            fixStatus == VerifiedPlacesManager.GlobalLocationStatus.OUTSIDE_REGISTERED_GEOFENCE -> Quint(
                "OUTSIDE COLLEGE",
                StrictRecordsDesignSystem.StatusTone.WARNING,
                "Retry Verification",
                StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                "VERIFY"
            )
            fixStatus == VerifiedPlacesManager.GlobalLocationStatus.NEEDS_REVIEW -> Quint(
                "ACCURACY INSUFFICIENT",
                StrictRecordsDesignSystem.StatusTone.WARNING,
                "Retry Verification",
                StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                "VERIFY"
            )
            fixStatus == VerifiedPlacesManager.GlobalLocationStatus.GPS_UNAVAILABLE -> Quint(
                "GPS UNAVAILABLE",
                StrictRecordsDesignSystem.StatusTone.WARNING,
                "Retry Verification",
                StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                "VERIFY"
            )
            hasPriorPassToday -> Quint(
                "NOT FRESHLY VERIFIED",
                StrictRecordsDesignSystem.StatusTone.INFO,
                "Re-verify College Location",
                StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                "VERIFY"
            )
            else -> Quint(
                "AWAITING VERIFICATION",
                StrictRecordsDesignSystem.StatusTone.INFO,
                "VERIFY COLLEGE LOCATION",
                StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                "VERIFY"
            )
        }

        val remFormatted = CollegeMusicPassManager.formatDurationHms(data.remainingSeconds)
        val effectivePlaybackState = data.playbackStateOverride ?: data.musicPass.playbackState
        val effectiveAccess = data.mediaAccessStatus
        val playbackLine = when {
            data.musicPass.state == CollegeMusicPassManager.PassState.DAILY_ALLOWANCE_EXHAUSTED ||
                data.remainingSeconds <= 0L -> "Allowance Exhausted · Timer Stopped"
            effectiveAccess == MediaAccessProbe.MediaAccessStatus.LISTENER_PERMISSION_MISSING ->
                "Notification Access required · Timer Paused"
            effectiveAccess == MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED ||
                effectivePlaybackState == CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE ->
                "Detection Unavailable · Timer Paused"
            data.musicPass.state == CollegeMusicPassManager.PassState.MUSIC_UNLOCKED &&
                (data.musicPass.isAudioActivelyPlaying || effectivePlaybackState == CollegeMusicPassManager.PlaybackDetectionState.PLAYING) -> {
                val appName = formatMusicAppDisplayName(data.musicPass.activePlaybackPackage)
                "$appName · Playing · Timer Running"
            }
            effectivePlaybackState == CollegeMusicPassManager.PlaybackDetectionState.BUFFERING -> {
                val appName = formatMusicAppDisplayName(data.musicPass.activePlaybackPackage)
                "$appName · Buffering · Timer Paused"
            }
            effectivePlaybackState == CollegeMusicPassManager.PlaybackDetectionState.STOPPED -> {
                val appName = formatMusicAppDisplayName(data.musicPass.activePlaybackPackage)
                "$appName · Stopped · Timer Paused"
            }
            else -> "Not Playing · Timer Paused"
        }

        val resolvedPlaceName = cpSnap?.placeName?.takeIf { it.isNotBlank() }
            ?: data.collegePlace?.placeName
            ?: "No College Registered"
        val hourlyIntervalLine = when {
            cpSnap == null -> "Inactive (verify college to start)"
            cpSnap.hasActiveSession && cpSnap.currentCheckpoint != null ->
                "Interval #${cpSnap.currentCheckpoint.checkpointIndex}" +
                    if (cpSnap.statusLabel == CollegeCheckpointManager.STATUS_PAUSED_GPS_SUSPENDED) " (Paused)" else ""
            cpSnap.session != null -> cpSnap.statusLabel.replace('_', ' ')
            else -> "Inactive (verify college to start)"
        }
        val nextCountdownLine = when {
            cpSnap != null && cpSnap.hasActiveSession && cpSnap.currentCheckpoint != null -> cpSnap.formattedCountdown
            else -> "--:--"
        }
        val completedLine = if (cpSnap != null) {
            if (cpSnap.missedCount > 0) {
                "${cpSnap.completedCount} completed · ${cpSnap.missedCount} missed"
            } else {
                "${cpSnap.completedCount} completed"
            }
        } else {
            "0 completed"
        }
        val pendingEvLine = cpSnap?.pendingEvidenceState?.takeIf { it.isNotBlank() } ?: "NONE"
        val showSubmitCp = cpSnap != null &&
            cpSnap.hasActiveSession &&
            cpSnap.currentCheckpoint != null &&
            cpSnap.statusLabel == CollegeCheckpointManager.STATUS_ACTIVE
        val resetLine = data.nextMidnightResetLabel.takeIf { it.isNotBlank() }
            ?: CollegeMusicPassManager.nextMidnightResetLabel(nowWallMs)

        return CollegeAttendanceCardModel(
            badgeText = badgeText,
            badgeTone = badgeTone,
            institutionRegistration = institutionRegistration,
            lastSuccessfulVerification = lastSuccessfulVerification,
            currentGps = currentGps,
            currentVerification = currentVerification,
            cloudSynchronization = cloudSynchronization,
            musicRemainingLine = "$remFormatted remaining",
            musicAllowanceLine = "120-minute daily allowance",
            musicAuthorizedLine = "Authorized: Spotify · Samsung Music · approved music apps",
            musicPlaybackStateLine = playbackLine,
            primaryButtonLabel = buttonLabel,
            primaryButtonVariant = buttonVariant,
            primaryActionKind = actionKind,
            registeredPlaceName = resolvedPlaceName,
            hourlyIntervalLine = hourlyIntervalLine,
            nextCheckpointCountdownLine = nextCountdownLine,
            completedCheckpointsLine = completedLine,
            pendingEvidenceStateLine = pendingEvLine,
            showSubmitCheckpointCta = showSubmitCp,
            mediaAccessStatus = effectiveAccess,
            nextMidnightResetLine = "Next reset: $resetLine"
        )
    }

    fun buildCollegeAttendanceQuickCard(
        context: Context,
        data: CollegeQuickVerifyData,
        onVerifyCollegeLocation: () -> Unit,
        onRegisterCollege: () -> Unit,
        onGrantPermission: () -> Unit,
        onManagePlaces: () -> Unit,
        onRetrySync: (() -> Unit)? = null,
        onSubmitCheckpoint: (() -> Unit)? = null,
        onGrantNotificationAccess: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val model = buildCollegeAttendanceCardModel(data)
        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 15f,
            cornerDp = 18f,
            accentGoldBorder = data.musicPass.state == CollegeMusicPassManager.PassState.MUSIC_UNLOCKED,
            bottomMarginDp = 14f
        ).apply {
            tag = "home_college_attendance_card"
        }

        // Header: COLLEGE ATTENDANCE + institution name + honest status badge
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8f) }
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 8f)
            }
        }
        titleCol.addView(TextView(context).apply {
            text = "COLLEGE ATTENDANCE"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.green))
            letterSpacing = 0.08f
        })
        titleCol.addView(TextView(context).apply {
            text = model.registeredPlaceName
            textSize = 14.5f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        headerRow.addView(titleCol)
        headerRow.addView(StrictRecordsDesignSystem.srStatusBadge(context, model.badgeText, model.badgeTone))
        card.addView(headerRow)

        // 5 clearly separated attendance status rows
        val statusBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 12f), dp(context, 9f), dp(context, 12f), dp(context, 9f))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 12f).toFloat()
                setColor(Color.parseColor(p.surfaceAlt))
                setStroke(dp(context, 1f), Color.parseColor(p.border))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10f) }
        }

        fun addStatusRow(label: String, value: String, valueColorHex: String, isLast: Boolean = false) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (!isLast) bottomMargin = dp(context, 5f) }
            }
            row.addView(TextView(context).apply {
                text = label
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(context, 8f)
                }
            })
            row.addView(TextView(context).apply {
                text = value
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(valueColorHex))
                gravity = Gravity.END
            })
            statusBox.addView(row)
        }

        addStatusRow(
            "Institution Registration",
            model.institutionRegistration,
            if (model.institutionRegistration == "Registered") p.green else p.amber
        )
        addStatusRow(
            "Last successful verification",
            model.lastSuccessfulVerification,
            if (model.lastSuccessfulVerification == "None") p.textSecondary else p.textPrimary
        )
        addStatusRow(
            "Current GPS",
            model.currentGps,
            if (model.currentGps == "Live") p.green else p.amber
        )
        addStatusRow(
            "Current verification",
            model.currentVerification,
            if (model.currentVerification == "Freshly verified") p.green else p.textSecondary
        )
        addStatusRow(
            "Cloud synchronization",
            model.cloudSynchronization,
            if (data.pendingSyncCount > 0) p.amber else p.green
        )
        addStatusRow(
            "Active hourly interval",
            model.hourlyIntervalLine,
            if (model.showSubmitCheckpointCta) p.green else p.textSecondary
        )
        addStatusRow(
            "Next checkpoint countdown",
            model.nextCheckpointCountdownLine,
            if (model.showSubmitCheckpointCta) p.accentGoldText else p.textSecondary
        )
        addStatusRow(
            "Checkpoints completed",
            model.completedCheckpointsLine,
            p.textPrimary
        )
        addStatusRow(
            "Pending evidence",
            model.pendingEvidenceStateLine,
            if (model.pendingEvidenceStateLine in setOf("DRAFT_SAVED", "UPLOAD_PENDING", "AWAITING_REVIEW")) p.amber else p.textSecondary,
            isLast = true
        )
        card.addView(statusBox)

        if (model.showSubmitCheckpointCta && onSubmitCheckpoint != null) {
            card.addView(
                StrictRecordsDesignSystem.srButton(
                    context = context,
                    label = "Submit Checkpoint",
                    variant = StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                    onClick = onSubmitCheckpoint
                ).apply {
                    tag = "home_submit_college_checkpoint_btn"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(context, 10f) }
                }
            )
        }

        // Compact action chips: [Manage Places] and [Retry Sync] (when pending > 0)
        val compactActionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 12f) }
        }
        fun buildCompactActionChip(label: String, accentHex: String, enabled: Boolean = true, onClick: () -> Unit): TextView {
            return TextView(context).apply {
                text = label
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(accentHex))
                setPadding(dp(context, 12f), dp(context, 6f), dp(context, 12f), dp(context, 6f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.parseColor(p.surfaceAlt))
                    setStroke(dp(context, 1f), Color.parseColor(accentHex))
                }
                alpha = if (enabled) 1f else 0.55f
                if (enabled) applyTap(this, onClick)
            }
        }
        compactActionsRow.addView(
            buildCompactActionChip("Manage Places", p.accentGoldText, enabled = true, onClick = onManagePlaces).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(context, 8f) }
            }
        )
        if (data.pendingSyncCount > 0) {
            val retryLabel = if (data.isRetryingSync) "Syncing..." else "Retry Sync"
            compactActionsRow.addView(
                buildCompactActionChip(
                    label = retryLabel,
                    accentHex = p.amber,
                    enabled = !data.isRetryingSync && onRetrySync != null,
                    onClick = { onRetrySync?.invoke() }
                )
            )
        }
        card.addView(compactActionsRow)

        // COLLEGE MUSIC PASS section
        val musicBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 12f), dp(context, 10f), dp(context, 12f), dp(context, 10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 12f).toFloat()
                setColor(Color.parseColor(p.surfaceAlt))
                setStroke(
                    dp(context, 1f),
                    Color.parseColor(
                        if (data.musicPass.state == CollegeMusicPassManager.PassState.MUSIC_UNLOCKED && data.musicPass.isAudioActivelyPlaying) {
                            p.green
                        } else {
                            p.border
                        }
                    )
                )
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 12f) }
        }
        musicBox.addView(TextView(context).apply {
            text = "COLLEGE MUSIC PASS"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.accentGoldText))
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 4f) }
        })
        musicBox.addView(TextView(context).apply {
            text = model.musicRemainingLine
            textSize = 15.5f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        musicBox.addView(TextView(context).apply {
            text = model.musicAllowanceLine
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 2f) }
        })
        musicBox.addView(TextView(context).apply {
            text = model.musicAuthorizedLine
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 2f) }
        })
        musicBox.addView(TextView(context).apply {
            text = model.musicPlaybackStateLine
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(
                Color.parseColor(
                    if (data.musicPass.state == CollegeMusicPassManager.PassState.MUSIC_UNLOCKED && data.musicPass.isAudioActivelyPlaying) {
                        p.green
                    } else {
                        p.amber
                    }
                )
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 6f) }
        })
        musicBox.addView(TextView(context).apply {
            text = model.nextMidnightResetLine
            textSize = 11f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textDim))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 3f) }
        })
        if (model.mediaAccessStatus == MediaAccessProbe.MediaAccessStatus.LISTENER_PERMISSION_MISSING) {
            val grantAction: () -> Unit = onGrantNotificationAccess ?: {
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                Unit
            }
            musicBox.addView(
                StrictRecordsDesignSystem.srButton(
                    context = context,
                    label = "Grant Notification Access",
                    variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
                    onClick = grantAction
                ).apply {
                    tag = "home_grant_notification_access_btn"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(context, 8f) }
                }
            )
        }
        card.addView(musicBox)

        val primaryAction: () -> Unit = when (model.primaryActionKind) {
            "REGISTER" -> onRegisterCollege
            "PERMISSION" -> onGrantPermission
            "VERIFY" -> onVerifyCollegeLocation
            else -> ({})
        }
        card.addView(
            StrictRecordsDesignSystem.srButton(
                context = context,
                label = model.primaryButtonLabel,
                variant = model.primaryButtonVariant,
                onClick = primaryAction
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        )

        return card
    }

    fun buildMusicPassCard(
        context: Context,
        uiState: CollegeMusicPassManager.CollegeMusicPassUiState,
        onGrantNotificationAccess: (() -> Unit)? = null,
        onCheckCollegeLocation: () -> Unit = {}
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 15f,
            cornerDp = 18f,
            accentGoldBorder = uiState.isTimerRunning,
            bottomMarginDp = 12f
        ).apply {
            tag = "home_music_pass_card"
        }
        val remHms = CollegeMusicPassManager.formatDurationHms(uiState.remainingSeconds)
        val remMin = uiState.remainingSeconds / 60L
        val appDisplay = uiState.activePackageDisplayName.ifBlank { "None" }
        val stateLabel = when {
            uiState.mediaAccessStatus == MediaAccessProbe.MediaAccessStatus.LISTENER_PERMISSION_MISSING -> "Notification Access required"
            uiState.mediaAccessStatus == MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED -> "Detection Unavailable"
            uiState.playbackState == CollegeMusicPassManager.PlaybackDetectionState.PLAYING -> "Playing"
            uiState.playbackState == CollegeMusicPassManager.PlaybackDetectionState.BUFFERING -> "Buffering"
            uiState.playbackState == CollegeMusicPassManager.PlaybackDetectionState.PAUSED -> "Paused"
            uiState.playbackState == CollegeMusicPassManager.PlaybackDetectionState.STOPPED -> "Stopped"
            else -> "Not Playing"
        }
        val timerLabel = if (uiState.isTimerRunning) "Timer Running" else "Timer Paused"

        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8f) }
        }
        head.addView(TextView(context).apply {
            text = "COLLEGE MUSIC PASS"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.accentGoldText))
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(
            StrictRecordsDesignSystem.srStatusBadge(
                context = context,
                label = if (uiState.isTimerRunning) "RUNNING" else stateLabel.uppercase(Locale.US),
                tone = when {
                    uiState.isTimerRunning -> StrictRecordsDesignSystem.StatusTone.SUCCESS
                    uiState.mediaAccessStatus != MediaAccessProbe.MediaAccessStatus.AVAILABLE -> StrictRecordsDesignSystem.StatusTone.WARNING
                    else -> StrictRecordsDesignSystem.StatusTone.NEUTRAL
                }
            )
        )
        card.addView(head)

        card.addView(TextView(context).apply {
            text = "$remHms remaining ($remMin min of 120m daily allowance)"
            textSize = 15f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 4f) }
        })
        card.addView(TextView(context).apply {
            text = "App: $appDisplay · State: $stateLabel · $timerLabel"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(if (uiState.isTimerRunning) p.green else p.amber))
        })
        card.addView(TextView(context).apply {
            text = "Next reset: ${uiState.nextMidnightResetLabel}"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 3f) }
        })

        if (uiState.mediaAccessStatus == MediaAccessProbe.MediaAccessStatus.LISTENER_PERMISSION_MISSING) {
            val grantAction: () -> Unit = onGrantNotificationAccess ?: {
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                Unit
            }
            card.addView(
                StrictRecordsDesignSystem.srButton(
                    context = context,
                    label = "Grant Notification Access",
                    variant = StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                    onClick = grantAction
                ).apply {
                    tag = "music_pass_grant_notification_access_btn"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(context, 8f) }
                }
            )
        } else {
            card.addView(
                StrictRecordsDesignSystem.srButton(
                    context = context,
                    label = "Check College Location",
                    variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
                    onClick = onCheckCollegeLocation
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(context, 8f) }
                }
            )
        }
        return card
    }

    private data class Quint<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
}
