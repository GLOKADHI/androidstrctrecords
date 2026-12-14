@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.TimeZone

/**
 * Redesigned StrictRecords Power Manager card built with EverydayTropicalTheme & TropicalDesignComponents.
 * Organized into 3 clear areas:
 * 1. Power Profile (active profile, status badge, explanation, refresh)
 * 2. Resource Monitoring (Camera, Microphone, GPS, Background Polling, Nonurgent Sync, Critical Tasks)
 * 3. Service Health (distinct Enabled vs Running vs Healthy vs Verified states)
 */
object StrictRecordsPowerSettingsCard {

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

    fun create(context: Context, onRefresh: () -> Unit = {}): View {
        val p = EverydayTropicalTheme.palette(context)
        val profile = StrictRecordsPowerManager.getCurrentProfile(context)
        val isSuspended = StrictRecordsPowerManager.isSuspended(context)
        val cfg = StrictRecordsPowerManager.getCurrentConfig(context)
        val heartbeat = runCatching { IndependentHeartbeatManager.captureSnapshot(context) }.getOrNull()
        val aiHealth = runCatching { AiServiceHealthManager.getCachedHealthRecord(context) }.getOrNull()

        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = EverydayTropicalTheme.Spacing.CARD_PADDING_DP,
            cornerDp = 18f,
            accentGoldBorder = !isSuspended,
            bottomMarginDp = 14f
        )

        // ── 1. POWER PROFILE ─────────────────────────────────────────────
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
            text = "StrictRecords Power Manager"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
        })
        titleCol.addView(TextView(context).apply {
            text = "Schedule-aware battery & background service policy"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(context, 2f), 0, 0)
        })
        headerRow.addView(titleCol)

        val (profileLabel, profileTone) = when (profile) {
            StrictRecordsPowerManager.PowerProfile.NIGHT_QUIET_MODE ->
                "Night Quiet" to TropicalDesignComponents.BadgeTone.NEUTRAL
            StrictRecordsPowerManager.PowerProfile.STRICT_SESSION_LOW_POWER ->
                "Strict Low Power" to TropicalDesignComponents.BadgeTone.GOLD
            StrictRecordsPowerManager.PowerProfile.TRAVEL_LOW_POWER ->
                "Travel Low Power" to TropicalDesignComponents.BadgeTone.GOLD
            StrictRecordsPowerManager.PowerProfile.MOVIE_LOW_POWER ->
                "Movie Low Power" to TropicalDesignComponents.BadgeTone.GOLD
            StrictRecordsPowerManager.PowerProfile.BATH_LOW_POWER ->
                "Bath Low Power" to TropicalDesignComponents.BadgeTone.WARNING
            StrictRecordsPowerManager.PowerProfile.CUSTOM_ACTIVITY_LOW_POWER ->
                "Activity Low Power" to TropicalDesignComponents.BadgeTone.SUCCESS
            StrictRecordsPowerManager.PowerProfile.RESUMING_NORMAL_MODE ->
                "Resuming Normal" to TropicalDesignComponents.BadgeTone.GOLD
            StrictRecordsPowerManager.PowerProfile.NORMAL_MODE ->
                "Normal Active" to TropicalDesignComponents.BadgeTone.SUCCESS
        }
        headerRow.addView(TropicalDesignComponents.statusIndicator(context, profileLabel, profileTone))
        card.addView(headerRow)

        val profileExplanation = when {
            isSuspended -> "Suspended (screen off/locked): non-essential background work is deferred while critical alarms remain protected."
            profile == StrictRecordsPowerManager.PowerProfile.NIGHT_QUIET_MODE ->
                "Active during 01:00–07:00 IST night quiet window. Only wake-up readiness checks stay armed."
            else ->
                "Foreground interactive profile active. Non-urgent tasks obey schedule-first safety rules."
        }
        card.addView(TextView(context).apply {
            text = profileExplanation
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dp(context, 2f).toFloat(), 1f)
            setPadding(0, 0, 0, dp(context, 12f))
        })

        // ── 2. RESOURCE MONITORING ───────────────────────────────────────
        card.addView(TextView(context).apply {
            text = "Resource Monitoring"
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, 0, dp(context, 6f))
        })

        val resBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = TropicalDesignComponents.cardDrawable(context, fillHex = p.surfaceAlt, strokeHex = p.border, cornerDp = 12f)
            setPadding(dp(context, 14f), dp(context, 10f), dp(context, 14f), dp(context, 6f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 12f) }
        }

        fun addMetricRow(label: String, value: String, toneHex: String) {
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
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(context).apply {
                text = value
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.monoBold(context)
                tag = "telemetry_type"
                setTextColor(Color.parseColor(toneHex))
            })
            resBox.addView(row)
        }

        addMetricRow("Camera", if (cfg.cameraAllowed) "Allowed on demand" else "Suspended", if (cfg.cameraAllowed) p.green else p.amber)
        addMetricRow("Microphone", "Not used in background", p.textSecondary)
        addMetricRow("GPS / Location", if (cfg.gpsMode == "OFF") "Off" else cfg.gpsMode, if (cfg.gpsMode == "OFF") p.textSecondary else p.green)
        addMetricRow("Background polling", if (cfg.backgroundPollingAllowed) "Normal" else "Suspended", if (cfg.backgroundPollingAllowed) p.green else p.amber)
        addMetricRow("Non-urgent sync", if (cfg.nonurgentSyncDeferred) "Deferred (batched)" else "Active", if (cfg.nonurgentSyncDeferred) p.amber else p.green)
        addMetricRow("Critical tasks", "Preserved", p.green)
        card.addView(resBox)

        // ── 3. SERVICE HEALTH (Enabled vs Running vs Healthy vs Verified) ─
        card.addView(TextView(context).apply {
            text = "Service Health"
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, 0, dp(context, 6f))
        })

        val svcBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = TropicalDesignComponents.cardDrawable(context, fillHex = p.surfaceAlt, strokeHex = p.border, cornerDp = 12f)
            setPadding(dp(context, 14f), dp(context, 10f), dp(context, 14f), dp(context, 6f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10f) }
        }

        val monitoringRunning = AndroidStrictMonitoringService.isServiceRunning
        val usageGranted = StrictSessionUsageMonitor.hasUsagePermission(context)
        val accEnabled = HardwareDeviceVerifier.isAccessibilityServiceEnabled(context, StrictAccessibilityService::class.java)
        val monitoringStateText = when {
            monitoringRunning && usageGranted -> "Running · Verified"
            monitoringRunning -> "Running · Needs access"
            accEnabled -> "Enabled · Standby"
            else -> "Standby"
        }
        val monitoringHex = when {
            monitoringRunning && usageGranted -> p.green
            monitoringRunning || accEnabled -> p.amber
            else -> p.textSecondary
        }

        val camPipelineState = if (heartbeat?.cameraEnabled == true) "Running (${heartbeat.activeCaptureState})" else "Idle (on-demand)"
        val syncHealthy = (heartbeat?.lastSuccessfulHeartbeatAtMs ?: 0L) > 0L
        val bgServiceState = if (isSuspended) "Paused (screen locked)" else if (syncHealthy) "Healthy" else "Enabled · Awaiting sync"
        val aiState = when {
            aiHealth?.isAvailable == true -> "Healthy (${aiHealth.activeProvider})"
            aiHealth?.isChecking == true -> "Checking…"
            else -> "Attention required"
        }

        fun addSvcRow(name: String, state: String, hex: String) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 6f) }
            }
            row.addView(TextView(context).apply {
                text = name
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(context).apply {
                text = state
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(hex))
            })
            svcBox.addView(row)
        }

        addSvcRow("Monitoring service", monitoringStateText, monitoringHex)
        addSvcRow("Camera pipeline", camPipelineState, if (heartbeat?.cameraEnabled == true) p.green else p.textSecondary)
        addSvcRow("Background scheduler", bgServiceState, if (syncHealthy && !isSuspended) p.green else p.amber)
        addSvcRow("AI validation provider", aiState, if (aiHealth?.isAvailable == true) p.green else p.amber)
        card.addView(svcBox)

        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata"))
        val curH = cal.get(Calendar.HOUR_OF_DAY)
        val nextBoundary = if (curH in 1..6) "07:00 AM IST (Exit Night Quiet Mode)" else "01:00 AM IST (Enter Night Quiet Mode)"
        val checkedAt = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())

        card.addView(TextView(context).apply {
            text = "Next boundary: $nextBoundary · Checked $checkedAt"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textDim))
            setLineSpacing(dp(context, 2f).toFloat(), 1f)
            setPadding(0, 0, 0, dp(context, 10f))
        })

        card.addView(
            TropicalDesignComponents.secondaryButton(context, "Refresh Power & Service Health", accentGold = false) {
                onRefresh()
            }
        )

        return card
    }
}
