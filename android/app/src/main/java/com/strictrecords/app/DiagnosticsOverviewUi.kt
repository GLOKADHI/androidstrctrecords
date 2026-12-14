@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

/**
 * Unified botanical Device Diagnostics overview covering all 10 hardware, service, network,
 * backend, AI model, and banking-break protection checks with real execution & honest states.
 */
object DiagnosticsOverviewUi {
    data class CapabilityCardSpec(
        val key: String,
        val title: String,
        val statusLabel: String,
        val tone: TropicalDesignComponents.BadgeTone,
        val resultSummary: String,
        val repairInstruction: String = "",
        val lastCheckedLabel: String,
        val technicalDetails: String,
        val isRunning: Boolean = false,
        val actionLabel: String? = null,
        val onAction: (() -> Unit)? = null
    )

    data class Snapshot(
        val cameraPermission: Boolean,
        val cameraHardware: Boolean,
        val bluetoothPermission: Boolean,
        val bluetoothEnabled: Boolean,
        val earbuds: String,
        val usagePermission: Boolean,
        val monitoringConsent: Boolean,
        val installedTargets: String,
        val mediaAccess: Boolean,
        val musicSessions: String,
        val paired: Boolean,
        val networkAvailable: Boolean,
        val lastSync: String,
        val pending: Int?,
        val pauseActive: Boolean,
        val pauseSeconds: Long,
        val aiReady: Boolean,
        val aiStatus: String,
        val notificationsEnabled: Boolean? = null,
        val exactAlarmEnabled: Boolean? = null,
        val batteryExempt: Boolean? = null,
        val lastCheckedLabel: String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()),
        val wakeUpVerifiedToday: Boolean = false,
        val wakeUpSummary: String = "Wake-up camera & eye-gaze checks inspected.",
        val backendChecking: Boolean = false,
        val backendReachable: Boolean? = null,
        val backendResultSummary: String = "Backend check pending",
        val backendDetails: String = "",
        val aiChecking: Boolean = false,
        val monitoringServiceRunning: Boolean = false,
        val accessibilityEnabled: Boolean = false,
        val accessibilityBound: Boolean = false,
        val overlayGranted: Boolean = false,
        val bankingLastPkg: String = "",
        val extraActions: Map<String, Pair<String, (() -> Unit)>> = emptyMap(),
        val budgetElapsedMs: Long = 0L,
        val budgetTimedOut: Boolean = false,
        val budgetPhaseLabel: String = "",
        val budgetDiagnosticDetails: String = "",
        val onRetryTimedOut: (() -> Unit)? = null,
        val cameraLiveCheckPassed: Boolean? = null
    )

    private fun dp(c: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, c.resources.displayMetrics).toInt()

    fun buildCards(
        c: Context,
        s: Snapshot,
        technicalDetails: String,
        onRunAll: () -> Unit
    ): View {
        val p = EverydayTropicalTheme.palette(c)
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val specs = buildSpecs(c, s, technicalDetails)
        val healthyCount = specs.count { !it.isRunning && it.tone == TropicalDesignComponents.BadgeTone.SUCCESS }
        val checkingCount = specs.count { it.isRunning }
        val issueCount = specs.size - healthyCount - checkingCount
        val budgetTimedOutActive = s.budgetTimedOut && checkingCount > 0

        // Overall Device Health Summary Card
        val summaryCard = TropicalDesignComponents.standardCard(
            c,
            paddingDp = 16f,
            cornerDp = 16f,
            accentGoldBorder = issueCount > 0 || checkingCount > 0 || budgetTimedOutActive,
            bottomMarginDp = 12f
        )
        val topRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(c).apply {
            text = "Overall Device Health"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.serifBold(c)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
        })
        titleCol.addView(TextView(c).apply {
            text = when {
                budgetTimedOutActive -> s.budgetPhaseLabel.ifBlank {
                    "STILL_LOADING_IN_BACKGROUND · Probe exceeded 15s; background checks remain active"
                }
                checkingCount > 0 -> "Running $checkingCount live check(s)… · $healthyCount/${specs.size} healthy"
                issueCount == 0 -> "All ${specs.size} capability checks passed · Verified ${s.lastCheckedLabel}"
                else -> "$healthyCount/${specs.size} healthy · $issueCount check(s) need attention"
            }
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(c)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(c, 3f), 0, 0)
        })
        topRow.addView(titleCol)
        if (checkingCount > 0 && !budgetTimedOutActive) {
            topRow.addView(ProgressBar(c, null, android.R.attr.progressBarStyleSmall).apply {
                isIndeterminate = true
                layoutParams = LinearLayout.LayoutParams(dp(c, 22f), dp(c, 22f)).apply { leftMargin = dp(c, 8f) }
            })
        } else {
            topRow.addView(
                TropicalDesignComponents.statusIndicator(
                    c,
                    when {
                        budgetTimedOutActive -> "Slow Probe · Retry"
                        issueCount == 0 -> "$healthyCount/${specs.size} Healthy"
                        else -> "$issueCount Attention"
                    },
                    when {
                        budgetTimedOutActive -> TropicalDesignComponents.BadgeTone.WARNING
                        issueCount == 0 -> TropicalDesignComponents.BadgeTone.SUCCESS
                        else -> TropicalDesignComponents.BadgeTone.WARNING
                    }
                )
            )
        }
        summaryCard.addView(topRow)
        if (budgetTimedOutActive && s.budgetDiagnosticDetails.isNotBlank()) {
            summaryCard.addView(TextView(c).apply {
                text = s.budgetDiagnosticDetails
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.monoRegular(c)
                setTextColor(Color.parseColor(p.amber))
                setPadding(0, dp(c, 6f), 0, 0)
            })
        }
        val canRunNow = checkingCount == 0 || budgetTimedOutActive
        summaryCard.addView(
            TropicalDesignComponents.secondaryButton(
                c,
                when {
                    budgetTimedOutActive -> "Retry Live Checks"
                    checkingCount > 0 -> "Checking…"
                    else -> "Run Live Checks"
                },
                accentGold = true
            ) {
                if (budgetTimedOutActive) {
                    (s.onRetryTimedOut ?: onRunAll).invoke()
                } else if (checkingCount == 0) {
                    onRunAll()
                }
            }.apply {
                isEnabled = canRunNow
                alpha = if (canRunNow) 1f else 0.65f
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(c, 10f)
                }
            }
        )
        root.addView(summaryCard)

        // 10 Individual Capability Health Cards
        specs.forEach { spec ->
            root.addView(renderCapabilityCard(c, spec))
        }
        return root
    }

    private fun renderCapabilityCard(c: Context, spec: CapabilityCardSpec): View {
        val p = EverydayTropicalTheme.palette(c)
        val explanation = buildString {
            append(spec.resultSummary)
            if (spec.repairInstruction.isNotBlank()) {
                append("\nRepair: ").append(spec.repairInstruction)
            }
        }
        val card = TropicalDesignComponents.diagnosticRow(
            context = c,
            categoryName = spec.title,
            statusLabel = if (spec.isRunning) "Checking…" else spec.statusLabel,
            tone = if (spec.isRunning) TropicalDesignComponents.BadgeTone.GOLD else spec.tone,
            explanation = explanation,
            lastCheckedLabel = spec.lastCheckedLabel,
            actionLabel = if (spec.isRunning) null else spec.actionLabel,
            onAction = if (spec.isRunning) null else spec.onAction,
            technicalDetails = spec.technicalDetails
        )
        if (spec.isRunning) {
            card.addView(
                LinearLayout(c).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(c, 8f), 0, 0)
                    addView(ProgressBar(c, null, android.R.attr.progressBarStyleSmall).apply {
                        isIndeterminate = true
                    })
                    addView(TextView(c).apply {
                        text = "Executing live check…"
                        textSize = EverydayTropicalTheme.Typography.METADATA_SP
                        typeface = EverydayTropicalTheme.monoRegular(c)
                        setTextColor(Color.parseColor(p.accentGold))
                        setPadding(dp(c, 8f), 0, 0, 0)
                    })
                },
                1
            )
        }
        return card
    }

    private fun buildSpecs(c: Context, s: Snapshot, technicalDetails: String): List<CapabilityCardSpec> {
        val act = s.extraActions
        val liveCameraCheckPassed: Boolean? = s.cameraLiveCheckPassed ?: run {
            val prefs = c.getSharedPreferences("strictrecords_permission_prefs", Context.MODE_PRIVATE)
            when (prefs.getInt("setup_last_camera_check_passed", -1)) {
                1 -> true
                0 -> false
                else -> null
            }
        }
        val (camStatus, camTone) = when {
            !s.cameraHardware -> "Unavailable" to TropicalDesignComponents.BadgeTone.ERROR
            !s.cameraPermission -> "Not granted" to TropicalDesignComponents.BadgeTone.WARNING
            liveCameraCheckPassed == true -> "Healthy" to TropicalDesignComponents.BadgeTone.SUCCESS
            liveCameraCheckPassed == false -> "Retest needed" to TropicalDesignComponents.BadgeTone.WARNING
            else -> "Test Pending" to TropicalDesignComponents.BadgeTone.WARNING
        }
        val (btStatus, btTone) = when {
            !s.bluetoothPermission -> "Not granted" to TropicalDesignComponents.BadgeTone.WARNING
            !s.bluetoothEnabled -> "Adapter OFF" to TropicalDesignComponents.BadgeTone.WARNING
            else -> "Healthy" to TropicalDesignComponents.BadgeTone.SUCCESS
        }
        val (monStatus, monTone) = when {
            !s.usagePermission -> "Not granted" to TropicalDesignComponents.BadgeTone.WARNING
            !s.monitoringConsent -> "Setup needed" to TropicalDesignComponents.BadgeTone.GOLD
            else -> "Healthy" to TropicalDesignComponents.BadgeTone.SUCCESS
        }
        val (notifStatus, notifTone) = when {
            s.notificationsEnabled == null && s.exactAlarmEnabled == null -> "Unknown" to TropicalDesignComponents.BadgeTone.NEUTRAL
            s.notificationsEnabled == false || s.exactAlarmEnabled == false -> "Action required" to TropicalDesignComponents.BadgeTone.WARNING
            else -> "Healthy" to TropicalDesignComponents.BadgeTone.SUCCESS
        }
        val bgProtected = s.batteryExempt ?: false
        val (bgStatus, bgTone) = if (bgProtected) {
            "Healthy" to TropicalDesignComponents.BadgeTone.SUCCESS
        } else {
            "Restricted" to TropicalDesignComponents.BadgeTone.WARNING
        }
        val (netStatus, netTone) = when {
            !s.networkAvailable -> "Offline" to TropicalDesignComponents.BadgeTone.ERROR
            !s.paired -> "Not paired" to TropicalDesignComponents.BadgeTone.GOLD
            else -> "Healthy" to TropicalDesignComponents.BadgeTone.SUCCESS
        }
        val (beStatus, beTone) = when {
            s.backendChecking -> "Checking…" to TropicalDesignComponents.BadgeTone.GOLD
            s.backendReachable == true -> "Healthy" to TropicalDesignComponents.BadgeTone.SUCCESS
            s.backendReachable == false -> "Unreachable" to TropicalDesignComponents.BadgeTone.ERROR
            else -> "Unknown" to TropicalDesignComponents.BadgeTone.NEUTRAL
        }
        val (aiStatusLbl, aiTone) = when {
            s.aiChecking -> "Checking…" to TropicalDesignComponents.BadgeTone.GOLD
            s.aiReady -> "Healthy" to TropicalDesignComponents.BadgeTone.SUCCESS
            else -> "Unavailable" to TropicalDesignComponents.BadgeTone.WARNING
        }
        val (bankStatus, bankTone) = when {
            s.pauseActive -> "Safe Pause Active" to TropicalDesignComponents.BadgeTone.GOLD
            !s.accessibilityBound && !s.accessibilityEnabled -> "Action required" to TropicalDesignComponents.BadgeTone.WARNING
            !s.accessibilityBound -> "Rebind needed" to TropicalDesignComponents.BadgeTone.GOLD
            else -> "Healthy" to TropicalDesignComponents.BadgeTone.SUCCESS
        }

        return listOf(
            CapabilityCardSpec(
                key = "camera_face",
                title = "1. Camera & Face Verification",
                statusLabel = camStatus,
                tone = camTone,
                resultSummary = when {
                    !s.cameraHardware || !s.cameraPermission ->
                        "Permission: ${if (s.cameraPermission) "Granted" else "Denied"} · Front hardware: ${if (s.cameraHardware) "Ready" else "Missing"}."
                    liveCameraCheckPassed == true ->
                        "Permission: Granted · Front hardware: Ready · Live check: Passed."
                    liveCameraCheckPassed == false ->
                        "Permission: Granted · Hardware: Available · Live check: Failed."
                    else ->
                        "Permission Granted · Hardware Available · Test Pending"
                },
                repairInstruction = when {
                    !s.cameraPermission -> "Grant runtime CAMERA permission to run live face & eye-gaze capture."
                    liveCameraCheckPassed != true -> "Tap Test Camera to run a live camera verification check."
                    else -> ""
                },
                lastCheckedLabel = s.lastCheckedLabel,
                technicalDetails = "Permission=CAMERA(${s.cameraPermission})\nHardware=${s.cameraHardware}\nLiveCheck=${when (liveCameraCheckPassed) { true -> "Passed"; false -> "Failed"; null -> "Not Tested" }}",
                actionLabel = act["camera"]?.first,
                onAction = act["camera"]?.second
            ),
            CapabilityCardSpec(
                key = "wakeup",
                title = "2. Wake-Up Verification",
                statusLabel = if (s.wakeUpVerifiedToday) "Verified" else "Ready to test",
                tone = if (s.wakeUpVerifiedToday) TropicalDesignComponents.BadgeTone.SUCCESS else TropicalDesignComponents.BadgeTone.GOLD,
                resultSummary = s.wakeUpSummary,
                repairInstruction = if (!s.cameraPermission || !s.bluetoothPermission) "Camera + Bluetooth permissions are required for morning wake-up." else "",
                lastCheckedLabel = s.lastCheckedLabel,
                technicalDetails = "WakeUpCompletedToday=${s.wakeUpVerifiedToday}\nDirections=LEFT,RIGHT,UP\nMediaListener=${s.mediaAccess}",
                actionLabel = act["wakeup"]?.first,
                onAction = act["wakeup"]?.second
            ),
            CapabilityCardSpec(
                key = "bluetooth",
                title = "3. Bluetooth & Nearby Devices",
                statusLabel = btStatus,
                tone = btTone,
                resultSummary = "Permission: ${if (s.bluetoothPermission) "Granted" else "Denied"} · Adapter: ${if (s.bluetoothEnabled) "ON" else "OFF"} · Audio: ${s.earbuds}.",
                repairInstruction = when {
                    !s.bluetoothPermission -> "Grant Nearby Devices / Bluetooth permission."
                    !s.bluetoothEnabled -> "Turn on Bluetooth and connect wake-up earbuds."
                    else -> ""
                },
                lastCheckedLabel = s.lastCheckedLabel,
                technicalDetails = "Permission=${s.bluetoothPermission}\nAdapterEnabled=${s.bluetoothEnabled}\nConnectedDevices=${s.earbuds}",
                actionLabel = act["bluetooth"]?.first,
                onAction = act["bluetooth"]?.second
            ),
            CapabilityCardSpec(
                key = "monitoring",
                title = "4. Selected-App Monitoring",
                statusLabel = monStatus,
                tone = monTone,
                resultSummary = "Usage Access: ${if (s.usagePermission) "Granted" else "Denied"} · Consent: ${if (s.monitoringConsent) "Confirmed" else "Pending"} · Targets: ${s.installedTargets}.",
                repairInstruction = if (!s.usagePermission || !s.monitoringConsent) "Enable Usage Access and confirm selected target apps." else "",
                lastCheckedLabel = s.lastCheckedLabel,
                technicalDetails = "UsageStats=$monStatus\nMediaListener=${s.mediaAccess}\nMusicSessions=${s.musicSessions}\n${UsageAccessMonitor.diagnosticText()}",
                actionLabel = act["monitoring"]?.first,
                onAction = act["monitoring"]?.second
            ),
            CapabilityCardSpec(
                key = "notifications",
                title = "5. Notifications & Alarms",
                statusLabel = notifStatus,
                tone = notifTone,
                resultSummary = "Notifications: ${labelBool(s.notificationsEnabled)} · Exact alarms: ${labelBool(s.exactAlarmEnabled)}.",
                repairInstruction = if (s.notificationsEnabled == false || s.exactAlarmEnabled == false) "Allow notifications and Exact Alarm access in Android Settings." else "",
                lastCheckedLabel = s.lastCheckedLabel,
                technicalDetails = "NotificationsEnabled=${s.notificationsEnabled}\nExactAlarm=${s.exactAlarmEnabled}",
                actionLabel = act["notifications"]?.first,
                onAction = act["notifications"]?.second
            ),
            CapabilityCardSpec(
                key = "battery",
                title = "6. Battery & Background Operation",
                statusLabel = bgStatus,
                tone = bgTone,
                resultSummary = "Battery exemption: ${if (bgProtected) "Unrestricted" else "Optimized (restricted)"} · Monitor service: ${if (s.monitoringServiceRunning) "Running" else "Idle"}.",
                repairInstruction = if (!bgProtected) "Allow StrictRecords to ignore battery optimizations so checkpoints run on time." else "",
                lastCheckedLabel = s.lastCheckedLabel,
                technicalDetails = "IgnoringBatteryOptimizations=$bgProtected\nForegroundServiceRunning=${s.monitoringServiceRunning}",
                actionLabel = act["battery"]?.first,
                onAction = act["battery"]?.second
            ),
            CapabilityCardSpec(
                key = "network_sync",
                title = "7. Local Network & Synchronization",
                statusLabel = netStatus,
                tone = netTone,
                resultSummary = "Network: ${if (s.networkAvailable) "Online" else "Offline"} · Pairing: ${if (s.paired) "Paired" else "Not paired"} · Pending queue: ${s.pending ?: 0}.",
                repairInstruction = if (!s.networkAvailable) "Reconnect Wi-Fi/hotspot to resume PC & cloud sync." else if (!s.paired) "Pair Windows PC in Devices tab." else "",
                lastCheckedLabel = s.lastCheckedLabel,
                technicalDetails = "LastSync=${s.lastSync.ifBlank { "Never" }}\nPendingUploads=${s.pending ?: "Unknown"}\nPaired=${s.paired}",
                actionLabel = act["sync"]?.first,
                onAction = act["sync"]?.second
            ),
            CapabilityCardSpec(
                key = "backend",
                title = "8. Backend Connectivity",
                statusLabel = beStatus,
                tone = beTone,
                resultSummary = s.backendResultSummary,
                repairInstruction = if (s.backendReachable == false) "Verify PC server is running on port 8765 or Cloudflare tunnel is active, then tap Retry." else "",
                lastCheckedLabel = s.lastCheckedLabel,
                technicalDetails = s.backendDetails.ifBlank { technicalDetails },
                isRunning = s.backendChecking,
                actionLabel = act["backend"]?.first,
                onAction = act["backend"]?.second
            ),
            CapabilityCardSpec(
                key = "ai_model",
                title = "9. AI Model Availability",
                statusLabel = aiStatusLbl,
                tone = aiTone,
                resultSummary = s.aiStatus.removePrefix("AI STATUS: ").ifBlank { "Local Gemma 4 E4B model status checked." },
                repairInstruction = if (!s.aiReady && !s.aiChecking) "Open LM Studio on your PC (port 1234), load google/gemma-4-e4b, and tap Retry." else "",
                lastCheckedLabel = s.lastCheckedLabel,
                technicalDetails = "AiReady=${s.aiReady}\nChecking=${s.aiChecking}\nStatus=${s.aiStatus}",
                isRunning = s.aiChecking,
                actionLabel = act["ai"]?.first,
                onAction = act["ai"]?.second
            ),
            CapabilityCardSpec(
                key = "banking",
                title = "10. Banking Break & Sensitive Protection",
                statusLabel = bankStatus,
                tone = bankTone,
                resultSummary = if (s.pauseActive) {
                    "Banking Safe Pause ACTIVE (${s.pauseSeconds / 60}m ${s.pauseSeconds % 60}s left for ${s.bankingLastPkg})."
                } else {
                    "Accessibility bound: ${s.accessibilityBound} · Enabled: ${s.accessibilityEnabled} · Overlay: ${s.overlayGranted}."
                },
                repairInstruction = when {
                    !s.accessibilityEnabled -> "Enable Accessibility Service so financial apps trigger automatic 5-minute Safe Pause."
                    !s.accessibilityBound -> "Accessibility is enabled in Settings but not bound yet; toggle Accessibility or reboot."
                    !s.overlayGranted -> "Optional: grant Display Over Other Apps (SYSTEM_ALERT_WINDOW) in Settings."
                    else -> ""
                },
                lastCheckedLabel = s.lastCheckedLabel,
                technicalDetails = technicalDetails,
                actionLabel = act["banking"]?.first,
                onAction = act["banking"]?.second
            )
        )
    }

    fun overview(c: Context, s: Snapshot, technicalDetails: String): View =
        buildCards(c, s, technicalDetails) {}

    private fun labelBool(value: Boolean?): String = when (value) {
        true -> "Granted"
        false -> "Denied"
        null -> "Unknown"
    }

    fun attachActions(
        root: LinearLayout,
        primary: List<Pair<TextView, String>>,
        advanced: List<Pair<TextView, String>>
    ) {
        val c = root.context
        val p = EverydayTropicalTheme.palette(c)
        if (advanced.isEmpty()) return

        fun attach(parent: LinearLayout, action: Pair<TextView, String>) {
            val (view, title) = action
            (view.parent as? ViewGroup)?.removeView(view)
            val themed = TropicalDesignComponents.secondaryButton(c, title, accentGold = false) {
                view.performClick()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(c, 8f) }
            }
            parent.addView(themed)
        }

        val tests = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(c, 4f), 0, dp(c, 6f))
        }
        tests.addView(TextView(c).apply {
            text = "Sandbox enforcement tests validate restriction popups or banking-break pause behavior without altering real points."
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(c)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dp(c, 2f).toFloat(), 1f)
            setPadding(0, 0, 0, dp(c, 10f))
        })
        advanced.forEach { attach(tests, it) }
        root.addView(TropicalDesignComponents.expandableDetails(c, "Sandbox Enforcement Tests", tests))
    }

    fun show(activity: Activity, content: LinearLayout, refresh: () -> Unit): AlertDialog {
        val p = EverydayTropicalTheme.palette(activity)
        val bgHex = "#07180E"
        val shell = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor(bgHex))
        }

        val dialog = AlertDialog.Builder(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
            .setView(shell)
            .create()

        // Compact Back + "Device Diagnostics" header
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(bgHex))
            setPadding(dp(activity, 12f), dp(activity, 10f), dp(activity, 16f), dp(activity, 10f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(
                TropicalDesignComponents.secondaryButton(activity, "← Back", accentGold = false) {
                    dialog.dismiss()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(activity, 12f) }
                }
            )
            addView(
                TextView(activity).apply {
                    text = "Device Diagnostics"
                    textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
                    typeface = EverydayTropicalTheme.serifBold(activity)
                    setTextColor(Color.parseColor(p.textPrimary))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )
        }
        shell.addView(header)

        val scrollView = ScrollView(activity).apply {
            isFillViewport = false
            clipToPadding = false
            setPadding(dp(activity, 16f), dp(activity, 6f), dp(activity, 16f), dp(activity, 12f))
            addView(content)
        }
        shell.addView(
            scrollView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        ScreenStateCacheManager.shared.getScreenState("DIAGNOSTICS_OVERVIEW")?.let { saved ->
            scrollView.post { scrollView.scrollTo(0, saved.scrollY) }
        }

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor(bgHex))
            setPadding(dp(activity, 16f), dp(activity, 10f), dp(activity, 16f), dp(activity, 14f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        dialog.setOnDismissListener {
            ScreenStateCacheManager.shared.saveScreenState("DIAGNOSTICS_OVERVIEW", scrollY = scrollView.scrollY)
            ScreenStateCacheManager.shared.disposeUiCallbacksForDestination("DIAGNOSTICS_OVERVIEW")
            NavigationLoadBudgetController.shared.onNavigateAway("DIAGNOSTICS_OVERVIEW")
        }
        footer.addView(
            TropicalDesignComponents.secondaryButton(activity, "Refresh status", accentGold = true) {
                dialog.dismiss()
                refresh()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(activity, 6f)
                }
            }
        )
        footer.addView(
            TropicalDesignComponents.primaryButton(activity, "Close", useGold = false) {
                dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = dp(activity, 6f)
                }
            }
        )
        shell.addView(footer)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.parseColor(bgHex)))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                decorView.setOnApplyWindowInsetsListener { v, insets ->
                    val sysBars = insets.getInsets(
                        android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout()
                    )
                    val bottomBars = insets.getInsets(
                        android.view.WindowInsets.Type.ime() or android.view.WindowInsets.Type.navigationBars()
                    )
                    v.setPadding(0, sysBars.top, 0, bottomBars.bottom)
                    insets
                }
            }
        }
        return dialog
    }
}
