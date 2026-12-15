@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/**
 * Redesigned StrictRecords Devices & Windows Pairing Dashboard UI.
 *
 * Follows the EverydayIsUseful-inspired tropical visual design language across both
 * Dark Mode (Tropical Monsoon) and Light Mode (Summer Day), organized into eight clear,
 * functional sections (A–H) without nested ScrollViews or duplicate polling loops.
 */
object DevicesPairingUi {

    data class Snapshot(
        val overview: DevicesPairingState.WindowsOverviewState,
        val pairingProgress: DevicesPairingState.PairingProgressState,
        val qrSession: DevicesPairingState.QrPairingSession? = null,
        val connectionHealth: DevicesPairingState.ConnectionHealthState,
        val connectedDevices: List<DevicesPairingState.ConnectedDeviceRow>,
        val serverEndpoint: String = "",
        val supportsQrGeneration: Boolean = false
    )

    data class Callbacks(
        val onBack: () -> Unit = {},
        val onScanQrCode: () -> Unit = {},
        val onGenerateQrCode: (((DevicesPairingState.QrPairingSession) -> Unit) -> Unit)? = null,
        val onSubmitManualPairing: (
            code: String,
            onStage: (DevicesPairingState.PairingStage) -> Unit,
            onComplete: (Boolean, String) -> Unit
        ) -> Unit = { _, _, _ -> },
        val onCancelPairing: () -> Unit = {},
        val onSyncNow: () -> Unit = {},
        val onUpdatePcAddress: (String) -> Unit = {},
        val onUnpairDevice: () -> Unit = {},
        val onOpenStrictSessionDetails: (String) -> Unit = {},
        val onRequestRefresh: () -> Unit = {},
        val nowMsProvider: () -> Long = { System.currentTimeMillis() },
        val enableLiveTickers: Boolean = true
    )

    /**
     * Captures a pure [Snapshot] from real local database, registration, network, and
     * Strict Session telemetry without introducing any duplicate network polling.
     */
    fun captureSnapshot(
        context: Context,
        db: StrictRecordsLocalDb,
        st: JSONObject,
        initialProgress: DevicesPairingState.PairingProgressState? = null,
        qrSession: DevicesPairingState.QrPairingSession? = null
    ): Snapshot {
        val isRegistered = db.isDeviceRegistered()
        val reg = db.getDeviceRegistration()
        val isNetworkAvailable = HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)
        val rawPairingStatus = db.getConfigValue("pairing_status", if (isRegistered) "REGISTERED" else "NOT_REGISTERED")
        val lastSync = db.getConfigValue("last_sync_time", "Never")
        val lastSyncError = db.getConfigValue("last_sync_error", "").trim().takeIf { it.isNotBlank() }
        val pendingProofs = runCatching { db.getPendingProofs().size }.getOrDefault(0)
        val pendingSync = st.optInt("pending_sync_events", 0).coerceAtLeast(0) + pendingProofs

        val overview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = isRegistered,
            registration = reg,
            rawPairingStatus = rawPairingStatus,
            isNetworkAvailable = isNetworkAvailable,
            pendingSyncCount = pendingSync,
            lastSyncLabel = lastSync,
            lastSyncError = lastSyncError
        )

        val progress = initialProgress ?: DevicesPairingState.PairingProgressState(
            phase = if (overview.isPaired) DevicesPairingState.PairingPhase.PAIRED else DevicesPairingState.PairingPhase.UNPAIRED,
            completedStages = if (overview.isPaired) DevicesPairingState.PairingStage.entries.toSet() else emptySet(),
            activeStage = null,
            startedAtMs = 0L,
            failureReason = null,
            canRetry = false,
            canCancel = false
        )

        val cloudEnabled = runCatching {
            FirebaseConfig.isCloudSyncEnabled(context) || SupabaseConfig.isCloudSyncEnabled(context)
        }.getOrDefault(false)
        val cloudSignedIn = runCatching {
            FirebaseAuthManager.isSignedIn(context) || SupabaseAuthManager.isSignedIn(context)
        }.getOrDefault(false)
        val heartbeatSnap = runCatching { IndependentHeartbeatManager.captureSnapshot(context) }.getOrNull()
        val isMonitoring = AndroidStrictMonitoringService.isServiceRunning
        val sessionId = AndroidStrictMonitoringService.currentSessionId
        val hasUsage = StrictSessionUsageMonitor.hasUsagePermission(context)
        val phoneLock = StrictSessionUsageMonitor.phoneLockStatus
        val btAutoStatus = if (db.getConfigValue("bluetooth_auto_enabled", "false") == "true") {
            db.getConfigValue("bluetooth_auto_status", "Enabled")
        } else {
            "Off"
        }

        val health = DevicesPairingState.buildConnectionHealthState(
            overview = overview,
            isNetworkAvailable = isNetworkAvailable,
            cloudSyncEnabled = cloudEnabled,
            cloudSignedIn = cloudSignedIn,
            backendReachable = overview.connectionStatus == DevicesPairingState.WindowsConnectionStatus.CONNECTED,
            pendingSyncCount = pendingSync,
            lastSyncLabel = lastSync,
            lastSyncError = lastSyncError,
            lastHeartbeatMs = heartbeatSnap?.lastSuccessfulHeartbeatAtMs ?: 0L,
            strictSessionActive = isMonitoring,
            strictSessionId = sessionId,
            hasUsageAccess = hasUsage,
            phoneLockStatus = phoneLock,
            bluetoothAutoStatus = btAutoStatus
        )

        val manufacturer = android.os.Build.MANUFACTURER.trim()
        val model = android.os.Build.MODEL.trim()
        val defaultPhoneName = if (manufacturer.isNotEmpty() && model.startsWith(manufacturer, ignoreCase = true)) {
            model
        } else {
            listOf(manufacturer, model).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "This Android Device" }
        }
        val androidName = reg?.optString("device_name")?.trim()?.takeIf { it.isNotBlank() } ?: defaultPhoneName
        val androidId = reg?.optString("device_id")?.takeIf { it.isNotBlank() } ?: db.getStableDeviceId(context)

        val connectedDevices = DevicesPairingState.buildConnectedDevicesList(
            currentAndroidName = androidName,
            currentAndroidId = androidId,
            overview = overview
        )

        return Snapshot(
            overview = overview,
            pairingProgress = progress,
            qrSession = qrSession,
            connectionHealth = health,
            connectedDevices = connectedDevices,
            serverEndpoint = reg?.optString("server_endpoint").orEmpty(),
            supportsQrGeneration = false
        )
    }

    /**
     * Renders the complete 8-section Devices & Windows Pairing interface.
     * Safe for direct invocation in Robolectric tests across themes and screen sizes.
     */
    fun createView(
        context: Context,
        initialSnapshot: Snapshot,
        callbacks: Callbacks = Callbacks(),
        showPageHeader: Boolean = true
    ): View {
        val pal = EverydayTropicalTheme.palette(context)
        val compact = context.resources.configuration.screenWidthDp in 1..360
        val uiHandler = Handler(Looper.getMainLooper())

        var snapshot = initialSnapshot
        var diagnosticsExpanded = false
        var manualInputText = ""
        var manualValidationError: String? = null
        var isPairingCancelled = false
        var activeTicker: Runnable? = null

        val root = object : LinearLayout(context) {
            override fun onDetachedFromWindow() {
                super.onDetachedFromWindow()
                activeTicker?.let { uiHandler.removeCallbacks(it) }
                activeTicker = null
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            tag = "devices_pairing_root"
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Dynamic hosts so interactive progress/QR/diagnostics update smoothly in place
        val qrMethodHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val progressHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val statusHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val healthHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        var qrCountdownTv: TextView? = null
        var pairingElapsedTv: TextView? = null
        var manualFeedbackTv: TextView? = null
        var manualEditText: EditText? = null

        var renderQrOption: () -> Unit = {}
        var renderProgressAndStatus: () -> Unit = {}
        var startManualPairingFlow: (String) -> Unit = {}

        fun stopTicker() {
            activeTicker?.let { uiHandler.removeCallbacks(it) }
            activeTicker = null
        }

        fun ensureTickerIfNeeded() {
            if (!callbacks.enableLiveTickers) return
            val qr = snapshot.qrSession
            val needsQrTick = qr != null && qr.isValidToken() && !qr.isExpired(callbacks.nowMsProvider())
            val needsPairingTick = snapshot.pairingProgress.phase == DevicesPairingState.PairingPhase.PAIRING
            if (!needsQrTick && !needsPairingTick) {
                stopTicker()
                return
            }
            if (activeTicker != null) return
            val runnable = object : Runnable {
                override fun run() {
                    if (!root.isAttachedToWindow) {
                        stopTicker()
                        return
                    }
                    val now = callbacks.nowMsProvider()
                    var keepGoing = false
                    val currentQr = snapshot.qrSession
                    if (currentQr != null && currentQr.isValidToken()) {
                        if (currentQr.isExpired(now)) {
                            qrCountdownTv?.text = "QR code expired"
                            qrMethodHost.post { renderQrOption() }
                        } else {
                            keepGoing = true
                            qrCountdownTv?.text = "Expires in ${DevicesPairingState.formatCountdown(currentQr.remainingSeconds(now))}"
                        }
                    }
                    if (snapshot.pairingProgress.phase == DevicesPairingState.PairingPhase.PAIRING) {
                        keepGoing = true
                        val elapsed = ((now - snapshot.pairingProgress.startedAtMs).coerceAtLeast(0L) / 1000L).toInt()
                        pairingElapsedTv?.text = if (elapsed > 0) "Elapsed: ${elapsed}s" else "Connecting…"
                    }
                    if (keepGoing) {
                        uiHandler.postDelayed(this, 1000L)
                    } else {
                        stopTicker()
                    }
                }
            }
            activeTicker = runnable
            uiHandler.postDelayed(runnable, 1000L)
        }

        renderProgressAndStatus = {
            progressHost.removeAllViews()
            statusHost.removeAllViews()
            pairingElapsedTv = null

            val prog = snapshot.pairingProgress
            if (prog.phase == DevicesPairingState.PairingPhase.PAIRING ||
                prog.phase == DevicesPairingState.PairingPhase.FAILED ||
                (prog.phase == DevicesPairingState.PairingPhase.PAIRED && prog.startedAtMs > 0L)
            ) {
                progressHost.addView(
                    buildPairingProgressSection(
                        context = context,
                        pal = pal,
                        progress = prog,
                        onRetry = {
                            val codeToRetry = manualInputText.trim()
                            if (codeToRetry.isNotEmpty() && DevicesPairingState.validateManualPairingCode(codeToRetry).isValid) {
                                startManualPairingFlow(codeToRetry)
                            } else {
                                callbacks.onScanQrCode()
                            }
                        },
                        onCancel = {
                            isPairingCancelled = true
                            callbacks.onCancelPairing()
                            snapshot = snapshot.copy(
                                pairingProgress = DevicesPairingState.PairingProgressState(
                                    phase = if (snapshot.overview.isPaired) DevicesPairingState.PairingPhase.PAIRED else DevicesPairingState.PairingPhase.UNPAIRED,
                                    completedStages = emptySet(),
                                    activeStage = null,
                                    startedAtMs = 0L,
                                    failureReason = null,
                                    canRetry = false,
                                    canCancel = false
                                )
                            )
                            renderProgressAndStatus()
                        }
                    )
                )
            }

            val statusState = DevicesPairingState.buildPairingStatusPanelState(
                overview = snapshot.overview,
                progress = prog,
                nowMs = callbacks.nowMsProvider()
            )
            statusHost.addView(
                buildPairingStatusSection(
                    context = context,
                    pal = pal,
                    statusState = statusState,
                    onBindElapsedTv = { tv -> pairingElapsedTv = tv },
                    onOpenDetails = {
                        val winDevice = snapshot.connectedDevices.firstOrNull { !it.isCurrentDevice }
                            ?: snapshot.connectedDevices.firstOrNull()
                        if (winDevice != null) {
                            DevicesPairingComponents.showDeviceDetailsModal(
                                context = context,
                                device = winDevice,
                                overview = snapshot.overview,
                                serverHostDisplay = formatHostOnly(snapshot.serverEndpoint),
                                onSyncNow = callbacks.onSyncNow,
                                onEditAddress = {
                                    DevicesPairingComponents.showEditPcAddressModal(context, snapshot.serverEndpoint, callbacks.onUpdatePcAddress)
                                },
                                onUnpair = {
                                    DevicesPairingComponents.showUnpairConfirmationModal(context, snapshot.overview.windowsDeviceName, callbacks.onUnpairDevice)
                                }
                            )
                        }
                    },
                    onRetry = {
                        val clean = manualInputText.trim()
                        if (clean.isNotEmpty() && DevicesPairingState.validateManualPairingCode(clean).isValid) {
                            startManualPairingFlow(clean)
                        } else {
                            callbacks.onScanQrCode()
                        }
                    },
                    onTroubleshoot = {
                        DevicesPairingComponents.showTroubleshootingModal(context) {
                            DevicesPairingComponents.showEditPcAddressModal(context, snapshot.serverEndpoint, callbacks.onUpdatePcAddress)
                        }
                    }
                )
            )
            ensureTickerIfNeeded()
        }

        startManualPairingFlow = { rawCode ->
            val validation = DevicesPairingState.validateManualPairingCode(rawCode)
            if (!validation.isValid) {
                manualValidationError = validation.errorMessage
                manualFeedbackTv?.apply {
                    visibility = View.VISIBLE
                    setTextColor(Color.parseColor(pal.amber))
                    text = validation.errorMessage
                }
            } else {
                manualValidationError = null
                manualInputText = validation.normalizedCode
                manualFeedbackTv?.apply {
                    visibility = View.VISIBLE
                    setTextColor(Color.parseColor(pal.accentGoldText))
                    text = "Starting secure handshake with Windows PC…"
                }
                isPairingCancelled = false
                val startedMs = callbacks.nowMsProvider()
                snapshot = snapshot.copy(
                    pairingProgress = DevicesPairingState.PairingProgressState(
                        phase = DevicesPairingState.PairingPhase.PAIRING,
                        completedStages = setOf(DevicesPairingState.PairingStage.REQUEST_CREATED),
                        activeStage = DevicesPairingState.PairingStage.DEVICE_DETECTED,
                        startedAtMs = startedMs,
                        failureReason = null,
                        canRetry = false,
                        canCancel = true
                    )
                )
                renderProgressAndStatus()

                callbacks.onSubmitManualPairing(
                    validation.normalizedCode,
                    { ackStage ->
                        uiHandler.post {
                            if (isPairingCancelled || !root.isAttachedToWindow) return@post
                            val completed = DevicesPairingState.PairingStage.entries
                                .filter { it.stepIndex <= ackStage.stepIndex }
                                .toSet()
                            val nextActive = DevicesPairingState.PairingStage.entries
                                .firstOrNull { it.stepIndex == ackStage.stepIndex + 1 }
                            snapshot = snapshot.copy(
                                pairingProgress = snapshot.pairingProgress.copy(
                                    completedStages = completed,
                                    activeStage = nextActive
                                )
                            )
                            renderProgressAndStatus()
                        }
                    },
                    { ok, msg ->
                        uiHandler.post {
                            if (isPairingCancelled) return@post
                            if (ok) {
                                snapshot = snapshot.copy(
                                    pairingProgress = DevicesPairingState.PairingProgressState(
                                        phase = DevicesPairingState.PairingPhase.PAIRED,
                                        completedStages = DevicesPairingState.PairingStage.entries.toSet(),
                                        activeStage = null,
                                        startedAtMs = startedMs,
                                        failureReason = null,
                                        canRetry = false,
                                        canCancel = false
                                    )
                                )
                                manualFeedbackTv?.apply {
                                    visibility = View.VISIBLE
                                    setTextColor(Color.parseColor(pal.green))
                                    text = msg.ifBlank { "Paired with Windows PC." }
                                }
                                renderProgressAndStatus()
                                callbacks.onRequestRefresh()
                            } else {
                                val cleanErr = DevicesPairingState.sanitizePairingError(msg)
                                snapshot = snapshot.copy(
                                    pairingProgress = snapshot.pairingProgress.copy(
                                        phase = DevicesPairingState.PairingPhase.FAILED,
                                        activeStage = null,
                                        failureReason = cleanErr,
                                        canRetry = true,
                                        canCancel = false
                                    )
                                )
                                manualFeedbackTv?.apply {
                                    visibility = View.VISIBLE
                                    setTextColor(Color.parseColor(pal.error))
                                    text = cleanErr
                                }
                                renderProgressAndStatus()
                            }
                        }
                    }
                )
            }
        }

        renderQrOption = {
            qrMethodHost.removeAllViews()
            qrCountdownTv = null
            qrMethodHost.addView(
                buildQrPairingCard(
                    context = context,
                    pal = pal,
                    compact = compact,
                    qrSession = snapshot.qrSession,
                    supportsQrGeneration = snapshot.supportsQrGeneration || callbacks.onGenerateQrCode != null,
                    nowMs = callbacks.nowMsProvider(),
                    onScanQr = callbacks.onScanQrCode,
                    onGenerateQr = {
                        val gen = callbacks.onGenerateQrCode ?: return@buildQrPairingCard
                        snapshot = snapshot.copy(
                            qrSession = DevicesPairingState.QrPairingSession(
                                qrPayload = "",
                                createdAtMs = callbacks.nowMsProvider(),
                                expiresAtMs = 0L,
                                isGenerating = true
                            )
                        )
                        renderQrOption()
                        gen { nextSession ->
                            uiHandler.post {
                                snapshot = snapshot.copy(qrSession = nextSession)
                                renderQrOption()
                                ensureTickerIfNeeded()
                            }
                        }
                    },
                    onBindCountdownTv = { tv -> qrCountdownTv = tv }
                )
            )
        }

        fun renderHealthSection() {
            healthHost.removeAllViews()
            healthHost.addView(
                buildConnectionHealthSection(
                    context = context,
                    pal = pal,
                    health = snapshot.connectionHealth,
                    diagnosticsExpanded = diagnosticsExpanded,
                    onToggleDiagnostics = {
                        diagnosticsExpanded = !diagnosticsExpanded
                        renderHealthSection()
                    },
                    onOpenStrictSession = {
                        callbacks.onOpenStrictSessionDetails(snapshot.connectionHealth.strictSessionId)
                    }
                )
            )
        }

        // ── Assemble exact ordered sections A through H ──────────────────

        // A. Page Header
        if (showPageHeader) {
            root.addView(buildPageHeader(context, pal, compact, snapshot.overview, callbacks))
        }

        // B. Windows Device Overview
        root.addView(buildWindowsOverviewCard(context, pal, compact, snapshot.overview))

        // C. Pair Windows Device — Main Action (Option 1: QR + Option 2: Manual)
        root.addView(buildPairHeader(context, pal))
        root.addView(qrMethodHost)
        root.addView(
            buildManualPairingCard(
                context = context,
                pal = pal,
                compact = compact,
                onBindViews = { input, feedback ->
                    manualEditText = input
                    manualFeedbackTv = feedback
                },
                onPairClick = { code -> startManualPairingFlow(code) }
            )
        )

        // D. Pairing Progress (visible when pairing starts / fails / just completed)
        root.addView(progressHost)

        // E. Pairing Status
        root.addView(statusHost)

        // F. Connection Health (clean divider-separated telemetry + expandable Connection Details)
        root.addView(DevicesPairingComponents.hairlineDivider(context, 16f, 12f))
        root.addView(FirebaseCloudSettingsUi.buildStatusSummaryCard(context) { callbacks.onRequestRefresh() })
        root.addView(healthHost)

        // G. Connected Devices (compact list of real devices)
        root.addView(DevicesPairingComponents.hairlineDivider(context, 16f, 12f))
        root.addView(buildConnectedDevicesSection(context, pal, snapshot, callbacks))

        // H. Device Management (only when a Windows device is actually paired)
        if (snapshot.overview.isPaired) {
            root.addView(DevicesPairingComponents.hairlineDivider(context, 16f, 12f))
            root.addView(buildDeviceManagementSection(context, pal, compact, snapshot, callbacks))
        }

        // Initial render of dynamic sections
        renderQrOption()
        renderProgressAndStatus()
        renderHealthSection()

        return root
    }

    // ── Section A: Page Header ────────────────────────────────────────────

    private fun buildPageHeader(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        overview: DevicesPairingState.WindowsOverviewState,
        callbacks: Callbacks
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "devices_section_header"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = DevicesPairingComponents.dp(context, 4f)
                bottomMargin = DevicesPairingComponents.dp(context, 14f)
            }
        }

        // Back button
        val backBtn = FrameLayout(context).apply {
            contentDescription = "Back to dashboard"
            tag = "devices_header_back"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(DevicesPairingComponents.withAlpha(pal.surfaceAlt, if (pal.isLight) 235 else 210))
                setStroke(DevicesPairingComponents.dp(context, 1f), DevicesPairingComponents.withAlpha(pal.border, 165))
            }
            layoutParams = LinearLayout.LayoutParams(
                DevicesPairingComponents.dp(context, 38f),
                DevicesPairingComponents.dp(context, 38f)
            ).apply { rightMargin = DevicesPairingComponents.dp(context, 10f) }
            addView(DevicesPairingComponents.BackArrowIconView(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    DevicesPairingComponents.dp(context, 20f),
                    DevicesPairingComponents.dp(context, 20f),
                    Gravity.CENTER
                )
            })
            setOnClickListener { callbacks.onBack() }
        }
        row.addView(backBtn)

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "Devices"
            textSize = if (compact) 22f else 25f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            includeFontPadding = false
        })
        titleCol.addView(TextView(context).apply {
            text = "Manage your connected devices"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(titleCol)

        // Small connection indicator dot
        val (dotHex, _) = DevicesPairingComponents.toneColors(pal, overview.connectionStatus.tone)
        row.addView(View(context).apply {
            contentDescription = "Windows device status: ${overview.connectionStatus.label}"
            tag = "devices_header_connection_dot"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(dotHex))
            }
            layoutParams = LinearLayout.LayoutParams(
                DevicesPairingComponents.dp(context, 9f),
                DevicesPairingComponents.dp(context, 9f)
            ).apply { rightMargin = DevicesPairingComponents.dp(context, 10f) }
        })

        // Help action
        row.addView(TextView(context).apply {
            text = "?"
            textSize = 14f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "devices_header_help"
            contentDescription = "Pairing help"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(pal.accentGoldText))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(pal.accentGoldSoft))
                setStroke(DevicesPairingComponents.dp(context, 1f), DevicesPairingComponents.withAlpha(pal.accentGoldText, 165))
            }
            layoutParams = LinearLayout.LayoutParams(
                DevicesPairingComponents.dp(context, 36f),
                DevicesPairingComponents.dp(context, 36f)
            )
            setOnClickListener { DevicesPairingComponents.showPairingHelpModal(context) }
        })

        return row
    }

    // ── Section B: Windows Device Overview ────────────────────────────────

    private fun buildWindowsOverviewCard(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        overview: DevicesPairingState.WindowsOverviewState
    ): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "devices_section_overview"
            val pad = DevicesPairingComponents.dp(context, if (compact) 14f else 18f)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = DevicesPairingComponents.dpF(context, 18f)
                setColor(Color.parseColor(pal.surface))
                setStroke(
                    DevicesPairingComponents.dp(context, 1.1f),
                    DevicesPairingComponents.withAlpha(
                        if (overview.isPaired) pal.borderFocus else pal.border,
                        if (pal.isLight) 165 else 170
                    )
                )
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 18f) }
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iconSize = DevicesPairingComponents.dp(context, 44f)
        topRow.addView(DevicesPairingComponents.DesktopComputerIconView(context, overview.connectionStatus.tone).apply {
            contentDescription = "Windows computer"
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                rightMargin = DevicesPairingComponents.dp(context, 12f)
            }
        })

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(context).apply {
            text = if (overview.isPaired) overview.windowsDeviceName else overview.emptyTitle
            textSize = 16.5f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        textCol.addView(TextView(context).apply {
            text = if (overview.isPaired) {
                "${overview.registrationStatusLabel} · ID ${overview.shortenedDeviceId}"
            } else {
                overview.emptySubtitle
            }
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setPadding(0, DevicesPairingComponents.dp(context, 2f), 0, 0)
        })
        topRow.addView(textCol)

        topRow.addView(
            DevicesPairingComponents.statusBadge(context, overview.connectionStatus.label, overview.connectionStatus.tone).apply {
                tag = "devices_overview_status_badge"
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = DevicesPairingComponents.dp(context, 8f) }
            }
        )
        card.addView(topRow)

        if (overview.isPaired) {
            card.addView(DevicesPairingComponents.hairlineDivider(context, 12f, 10f))
            val metaRow = LinearLayout(context).apply {
                orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            }
            val seenCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = if (compact) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = DevicesPairingComponents.dp(context, 6f)
                    }
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            }
            seenCol.addView(TextView(context).apply {
                text = "Last seen"
                textSize = 11f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textDim))
            })
            seenCol.addView(TextView(context).apply {
                text = overview.lastSeenLabel
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(pal.textPrimary))
            })
            metaRow.addView(seenCol)

            val syncCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = if (compact) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            }
            syncCol.addView(TextView(context).apply {
                text = "Last synchronization"
                textSize = 11f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textDim))
            })
            syncCol.addView(TextView(context).apply {
                text = overview.lastSyncLabel
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(pal.textPrimary))
            })
            metaRow.addView(syncCol)
            card.addView(metaRow)
        }

        return card
    }

    // ── Section C: Pair Windows Device (Option 1 QR + Option 2 Manual) ────

    private fun buildPairHeader(context: Context, pal: EverydayTropicalTheme.TropicalPalette): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "devices_section_pair_header"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 10f) }

            addView(TextView(context).apply {
                text = "Pair a Windows Device"
                textSize = 19f
                typeface = EverydayTropicalTheme.serifBold(context)
                tag = "editorial_serif"
                setTextColor(Color.parseColor(pal.textPrimary))
            })
            addView(TextView(context).apply {
                text = "Connect your PC securely to your StrictRecords account."
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textSecondary))
                setPadding(0, DevicesPairingComponents.dp(context, 3f), 0, 0)
            })
        }
    }

    private fun buildQrPairingCard(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        qrSession: DevicesPairingState.QrPairingSession?,
        supportsQrGeneration: Boolean,
        nowMs: Long,
        onScanQr: () -> Unit,
        onGenerateQr: () -> Unit,
        onBindCountdownTv: (TextView) -> Unit
    ): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "devices_option_qr_card"
            val pad = DevicesPairingComponents.dp(context, if (compact) 14f else 16f)
            setPadding(pad, pad, pad, pad)
            background = TropicalDesignComponents.cardDrawable(context, pal.surface, pal.borderFocus, 16f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 10f) }
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iconSz = DevicesPairingComponents.dp(context, 42f)
        topRow.addView(DevicesPairingComponents.QrCodeIconView(context).apply {
            contentDescription = "QR code pairing"
            layoutParams = LinearLayout.LayoutParams(iconSz, iconSz).apply {
                rightMargin = DevicesPairingComponents.dp(context, 12f)
            }
        })

        val headCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headCol.addView(TextView(context).apply {
            text = "Scan QR Code"
            textSize = 15.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        headCol.addView(TextView(context).apply {
            text = "Open Device Center on Windows and scan the short-lived pairing QR code."
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
        })
        topRow.addView(headCol)
        topRow.addView(
            DevicesPairingComponents.statusBadge(context, "Recommended", DevicesPairingState.StatusTone.GOLD).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = DevicesPairingComponents.dp(context, 8f) }
            }
        )
        card.addView(topRow)

        // Real backend-issued QR session view (rendered ONLY when an actual short-lived token exists)
        if (qrSession != null) {
            card.addView(DevicesPairingComponents.hairlineDivider(context, 12f, 12f))
            val expired = qrSession.isExpired(nowMs)
            when {
                qrSession.isGenerating -> {
                    card.addView(TextView(context).apply {
                        text = "Requesting short-lived pairing QR from server…"
                        textSize = 12.5f
                        gravity = Gravity.CENTER
                        typeface = EverydayTropicalTheme.sansRegular(context)
                        setTextColor(Color.parseColor(pal.textSecondary))
                        setPadding(0, DevicesPairingComponents.dp(context, 8f), 0, DevicesPairingComponents.dp(context, 8f))
                    })
                }
                !qrSession.errorMessage.isNullOrBlank() -> {
                    card.addView(TextView(context).apply {
                        text = DevicesPairingState.sanitizePairingError(qrSession.errorMessage)
                        textSize = 12f
                        tag = "devices_qr_error_text"
                        setTextColor(Color.parseColor(pal.error))
                        setPadding(0, 0, 0, DevicesPairingComponents.dp(context, 8f))
                    })
                }
                qrSession.isValidToken() && !expired -> {
                    val qrSizePx = DevicesPairingComponents.dp(context, if (compact) 168f else 196f)
                    val bitmap = DevicesPairingComponents.renderRealQrBitmap(qrSession, qrSizePx)
                    if (bitmap != null) {
                        val qrFrame = FrameLayout(context).apply {
                            val padPx = DevicesPairingComponents.dp(context, 10f)
                            setPadding(padPx, padPx, padPx, padPx)
                            background = GradientDrawable().apply {
                                cornerRadius = DevicesPairingComponents.dpF(context, 14f)
                                setColor(Color.parseColor("#FCF9F2"))
                            }
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply {
                                gravity = Gravity.CENTER_HORIZONTAL
                                bottomMargin = DevicesPairingComponents.dp(context, 8f)
                            }
                            addView(ImageView(context).apply {
                                tag = "devices_generated_qr_image"
                                contentDescription = "Backend-generated short-lived pairing QR code"
                                setImageBitmap(bitmap)
                                layoutParams = FrameLayout.LayoutParams(qrSizePx, qrSizePx)
                            })
                        }
                        card.addView(qrFrame)
                    }
                    val cdTv = TextView(context).apply {
                        text = "Expires in ${DevicesPairingState.formatCountdown(qrSession.remainingSeconds(nowMs))}"
                        textSize = 12f
                        typeface = EverydayTropicalTheme.monoBold(context)
                        tag = "devices_qr_countdown"
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor(pal.accentGoldText))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = DevicesPairingComponents.dp(context, 8f) }
                    }
                    onBindCountdownTv(cdTv)
                    card.addView(cdTv)
                }
                expired -> {
                    card.addView(TextView(context).apply {
                        text = "Pairing QR code expired. Regenerate a fresh code to continue."
                        textSize = 12f
                        tag = "devices_qr_expired_notice"
                        typeface = EverydayTropicalTheme.sansBold(context)
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor(pal.amber))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = DevicesPairingComponents.dp(context, 8f) }
                    })
                }
            }
        }

        // Primary QR actions
        val btnRow = LinearLayout(context).apply {
            orientation = if (compact && supportsQrGeneration) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = DevicesPairingComponents.dp(context, 12f) }
        }

        btnRow.addView(
            DevicesPairingComponents.actionButton(
                context = context,
                label = "Scan QR Code",
                primary = true,
                accentHex = pal.accentGold
            ) { onScanQr() }.apply {
                tag = "devices_scan_qr_btn"
                layoutParams = if (btnRow.orientation == LinearLayout.HORIZONTAL) {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (supportsQrGeneration) rightMargin = DevicesPairingComponents.dp(context, 8f)
                    }
                } else {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (supportsQrGeneration) bottomMargin = DevicesPairingComponents.dp(context, 8f)
                    }
                }
            }
        )

        if (supportsQrGeneration) {
            val genLabel = if (qrSession != null && qrSession.isExpired(nowMs)) "Regenerate QR Code" else "Generate QR Code"
            btnRow.addView(
                DevicesPairingComponents.actionButton(
                    context = context,
                    label = genLabel,
                    primary = false,
                    enabled = qrSession?.isGenerating != true
                ) { onGenerateQr() }.apply {
                    tag = "devices_generate_qr_btn"
                    layoutParams = if (btnRow.orientation == LinearLayout.HORIZONTAL) {
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    } else {
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    }
                }
            )
        }
        card.addView(btnRow)

        return card
    }

    private fun buildManualPairingCard(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        onBindViews: (EditText, TextView) -> Unit,
        onPairClick: (String) -> Unit
    ): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "devices_option_manual_card"
            val pad = DevicesPairingComponents.dp(context, if (compact) 14f else 16f)
            setPadding(pad, pad, pad, pad)
            background = TropicalDesignComponents.cardDrawable(context, pal.surface, pal.border, 16f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 14f) }
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 4f) }
        }
        topRow.addView(TextView(context).apply {
            text = "Enter Pairing Code"
            textSize = 15.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        val pasteBtn = TextView(context).apply {
            text = "Paste"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "devices_manual_paste_btn"
            setTextColor(Color.parseColor(pal.accentGoldText))
            setPadding(
                DevicesPairingComponents.dp(context, 10f),
                DevicesPairingComponents.dp(context, 6f),
                DevicesPairingComponents.dp(context, 2f),
                DevicesPairingComponents.dp(context, 6f)
            )
        }
        topRow.addView(pasteBtn)
        card.addView(topRow)

        card.addView(TextView(context).apply {
            text = "Enter the 6-digit PIN or SR-XXXX-XXXX code displayed in Windows Device Center."
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 10f) }
        })

        val codeInput = EditText(context).apply {
            hint = "6-digit PIN or SR-XXXX-XXXX"
            tag = "devices_manual_code_input"
            textSize = 16f
            typeface = EverydayTropicalTheme.monoBold(context)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(pal.textPrimary))
            setHintTextColor(Color.parseColor(pal.textDim))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(16))
            minHeight = DevicesPairingComponents.dp(context, 48f)
            setPadding(
                DevicesPairingComponents.dp(context, 14f),
                DevicesPairingComponents.dp(context, 12f),
                DevicesPairingComponents.dp(context, 14f),
                DevicesPairingComponents.dp(context, 12f)
            )
            background = TropicalDesignComponents.cardDrawable(context, pal.surfaceAlt, pal.borderInput, 12f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 8f) }
        }
        card.addView(codeInput)

        val feedbackTv = TextView(context).apply {
            tag = "devices_manual_validation_feedback"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.amber))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 8f) }
        }
        card.addView(feedbackTv)

        pasteBtn.setOnClickListener {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
            if (clipText.isNotEmpty()) {
                codeInput.setText(clipText.take(16))
                codeInput.setSelection(codeInput.text.length)
                val check = DevicesPairingState.validateManualPairingCode(clipText)
                feedbackTv.visibility = View.VISIBLE
                if (check.isValid) {
                    feedbackTv.setTextColor(Color.parseColor(pal.green))
                    feedbackTv.text = "Code formatted: ${check.normalizedCode}"
                } else {
                    feedbackTv.setTextColor(Color.parseColor(pal.amber))
                    feedbackTv.text = check.errorMessage
                }
            } else {
                Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        }

        codeInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                onPairClick(codeInput.text.toString())
                true
            } else false
        }

        card.addView(
            DevicesPairingComponents.actionButton(
                context = context,
                label = "Pair Device",
                primary = true,
                accentHex = pal.green
            ) { onPairClick(codeInput.text.toString()) }.apply {
                tag = "devices_manual_pair_btn"
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        )

        onBindViews(codeInput, feedbackTv)
        return card
    }

    // ── Section D: Pairing Progress ───────────────────────────────────────

    private fun buildPairingProgressSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        progress: DevicesPairingState.PairingProgressState,
        onRetry: () -> Unit,
        onCancel: () -> Unit
    ): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "devices_section_pairing_progress"
            val pad = DevicesPairingComponents.dp(context, 14f)
            setPadding(pad, pad, pad, pad)
            background = TropicalDesignComponents.cardDrawable(context, pal.surface, pal.border, 16f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 12f) }
        }

        card.addView(TextView(context).apply {
            text = "Pairing Progress"
            textSize = 15f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 10f) }
        })

        DevicesPairingState.PairingStage.entries.forEach { stage ->
            val isDone = stage in progress.completedStages
            val isActive = stage == progress.activeStage && progress.phase == DevicesPairingState.PairingPhase.PAIRING
            val isFailedAt = progress.phase == DevicesPairingState.PairingPhase.FAILED && !isDone &&
                (stage.stepIndex == progress.completedStages.size + 1)

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                tag = "devices_stage_${stage.name.lowercase()}"
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DevicesPairingComponents.dp(context, 7f) }
            }

            val markerColor = when {
                isDone -> pal.green
                isActive -> pal.accentGold
                isFailedAt -> pal.error
                else -> pal.textDim
            }
            val markerText = when {
                isDone -> "✓"
                isActive -> "●"
                isFailedAt -> "!"
                else -> "${stage.stepIndex}"
            }
            row.addView(TextView(context).apply {
                text = markerText
                textSize = 11f
                typeface = EverydayTropicalTheme.monoBold(context)
                gravity = Gravity.CENTER
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(markerColor))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(DevicesPairingComponents.withAlpha(markerColor, 38))
                    setStroke(DevicesPairingComponents.dp(context, 1f), DevicesPairingComponents.withAlpha(markerColor, 150))
                }
                layoutParams = LinearLayout.LayoutParams(
                    DevicesPairingComponents.dp(context, 22f),
                    DevicesPairingComponents.dp(context, 22f)
                ).apply { rightMargin = DevicesPairingComponents.dp(context, 10f) }
            })

            row.addView(TextView(context).apply {
                text = stage.label
                textSize = 12.5f
                typeface = if (isDone || isActive) EverydayTropicalTheme.sansBold(context) else EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(if (isDone || isActive) pal.textPrimary else pal.textSecondary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            card.addView(row)
        }

        if (progress.canCancel || progress.canRetry) {
            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = DevicesPairingComponents.dp(context, 6f) }
            }
            if (progress.canCancel) {
                btnRow.addView(
                    DevicesPairingComponents.actionButton(context, "Cancel", primary = false) { onCancel() }.apply {
                        tag = "devices_pairing_cancel_btn"
                    }
                )
            }
            if (progress.canRetry) {
                btnRow.addView(
                    DevicesPairingComponents.actionButton(context, "Retry", primary = true, accentHex = pal.accentGold) { onRetry() }.apply {
                        tag = "devices_pairing_retry_btn"
                    }
                )
            }
            card.addView(btnRow)
        }

        return card
    }

    // ── Section E: Pairing Status ─────────────────────────────────────────

    private fun buildPairingStatusSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        statusState: DevicesPairingState.PairingStatusPanelState,
        onBindElapsedTv: (TextView) -> Unit,
        onOpenDetails: () -> Unit,
        onRetry: () -> Unit,
        onTroubleshoot: () -> Unit
    ): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "devices_section_pairing_status"
            val pad = DevicesPairingComponents.dp(context, 14f)
            setPadding(pad, pad, pad, pad)
            background = TropicalDesignComponents.cardDrawable(context, pal.surface, pal.border, 15f)
        }

        val headRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 6f) }
        }
        headRow.addView(TextView(context).apply {
            text = "Pairing Status"
            textSize = 14f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headRow.addView(DevicesPairingComponents.statusBadge(context, statusState.badgeLabel, statusState.badgeTone))
        card.addView(headRow)

        card.addView(TextView(context).apply {
            text = statusState.title
            textSize = 15f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        card.addView(TextView(context).apply {
            text = statusState.description
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setPadding(0, DevicesPairingComponents.dp(context, 3f), 0, 0)
        })

        if (!statusState.metadataLine.isNullOrBlank()) {
            val metaTv = TextView(context).apply {
                text = statusState.metadataLine
                textSize = 11.5f
                typeface = EverydayTropicalTheme.monoBold(context)
                tag = "telemetry_type"
                setTextColor(Color.parseColor(pal.textDim))
                setPadding(0, DevicesPairingComponents.dp(context, 6f), 0, 0)
            }
            if (statusState.phase == DevicesPairingState.PairingPhase.PAIRING) {
                onBindElapsedTv(metaTv)
            }
            card.addView(metaTv)
        }

        if (statusState.showOpenDetailsAction || statusState.showRetryAction || statusState.showTroubleshootingLink) {
            val actions = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = DevicesPairingComponents.dp(context, 10f) }
            }
            if (statusState.showOpenDetailsAction) {
                actions.addView(
                    DevicesPairingComponents.actionButton(context, "Open Device Details", primary = false) { onOpenDetails() }.apply {
                        tag = "devices_status_open_details_btn"
                    }
                )
            }
            if (statusState.showRetryAction) {
                actions.addView(
                    DevicesPairingComponents.actionButton(context, "Retry Pairing", primary = true, accentHex = pal.accentGold) { onRetry() }.apply {
                        tag = "devices_status_retry_btn"
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { rightMargin = DevicesPairingComponents.dp(context, 10f) }
                    }
                )
            }
            if (statusState.showTroubleshootingLink) {
                actions.addView(TextView(context).apply {
                    text = "Troubleshooting →"
                    textSize = 12f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    tag = "devices_status_troubleshooting_link"
                    setTextColor(Color.parseColor(pal.accentGoldText))
                    setPadding(DevicesPairingComponents.dp(context, 6f), DevicesPairingComponents.dp(context, 8f), DevicesPairingComponents.dp(context, 6f), DevicesPairingComponents.dp(context, 8f))
                    setOnClickListener { onTroubleshoot() }
                })
            }
            card.addView(actions)
        }

        return card
    }

    // ── Section F: Connection Health (Divider-Organized + Expandable) ─────

    private fun buildConnectionHealthSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        health: DevicesPairingState.ConnectionHealthState,
        diagnosticsExpanded: Boolean,
        onToggleDiagnostics: () -> Unit,
        onOpenStrictSession: () -> Unit
    ): View {
        val section = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "devices_section_connection_health"
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 10f) }
        }
        headerRow.addView(TextView(context).apply {
            text = "Connection Health"
            textSize = 18f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(DevicesPairingComponents.statusBadge(context, health.summaryBadge, health.summaryTone))
        section.addView(headerRow)

        val items = listOf(
            health.backendStatus,
            health.windowsStatus,
            health.localNetworkStatus,
            health.syncStatus,
            health.lastHeartbeatStatus
        )
        items.forEachIndexed { idx, item ->
            if (idx > 0) section.addView(DevicesPairingComponents.hairlineDivider(context, 7f, 7f))
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(context).apply {
                text = item.label
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textSecondary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val (fgHex, _) = DevicesPairingComponents.toneColors(pal, item.tone)
            row.addView(TextView(context).apply {
                text = item.value
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(fgHex))
                gravity = Gravity.END
            })
            section.addView(row)
        }

        // Expandable Connection Details (Strict Session + Diagnostics)
        section.addView(TextView(context).apply {
            text = if (diagnosticsExpanded) "Hide Connection Details ▲" else "Connection Details ▼"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "devices_connection_details_toggle"
            setTextColor(Color.parseColor(pal.accentGoldText))
            setPadding(0, DevicesPairingComponents.dp(context, 12f), 0, DevicesPairingComponents.dp(context, 4f))
            setOnClickListener { onToggleDiagnostics() }
        })

        if (diagnosticsExpanded) {
            val diagBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                tag = "devices_connection_details_panel"
                val pad = DevicesPairingComponents.dp(context, 12f)
                setPadding(pad, pad, pad, pad)
                background = TropicalDesignComponents.cardDrawable(context, pal.surface, pal.border, 12f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = DevicesPairingComponents.dp(context, 6f) }
            }
            health.diagnosticLines.forEachIndexed { idx, (k, v) ->
                if (idx > 0) diagBox.addView(DevicesPairingComponents.hairlineDivider(context, 5f, 5f))
                val r = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                r.addView(TextView(context).apply {
                    text = k
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(pal.textSecondary))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                r.addView(TextView(context).apply {
                    text = v
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.monoBold(context)
                    setTextColor(Color.parseColor(pal.textPrimary))
                })
                diagBox.addView(r)
            }
            diagBox.addView(
                DevicesPairingComponents.actionButton(context, "Open Strict Session Details", primary = false) {
                    onOpenStrictSession()
                }.apply {
                    tag = "devices_open_strict_session_btn"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = DevicesPairingComponents.dp(context, 10f) }
                }
            )
            section.addView(diagBox)
        }

        return section
    }

    // ── Section G: Connected Devices ──────────────────────────────────────

    private fun buildConnectedDevicesSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        snapshot: Snapshot,
        callbacks: Callbacks
    ): View {
        val section = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "devices_section_connected_list"
        }

        section.addView(TextView(context).apply {
            text = "Connected Devices"
            textSize = 18f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 10f) }
        })

        snapshot.connectedDevices.forEachIndexed { idx, device ->
            if (idx > 0) section.addView(DevicesPairingComponents.hairlineDivider(context, 8f, 8f))
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = DevicesPairingComponents.dp(context, 48f)
                tag = "devices_connected_row_${idx}"
                setOnClickListener {
                    DevicesPairingComponents.showDeviceDetailsModal(
                        context = context,
                        device = device,
                        overview = snapshot.overview,
                        serverHostDisplay = formatHostOnly(snapshot.serverEndpoint),
                        onSyncNow = callbacks.onSyncNow,
                        onEditAddress = {
                            DevicesPairingComponents.showEditPcAddressModal(context, snapshot.serverEndpoint, callbacks.onUpdatePcAddress)
                        },
                        onUnpair = {
                            DevicesPairingComponents.showUnpairConfirmationModal(context, snapshot.overview.windowsDeviceName, callbacks.onUnpairDevice)
                        }
                    )
                }
            }
            val iconSz = DevicesPairingComponents.dp(context, 36f)
            row.addView(DevicesPairingComponents.DevicePlatformIconView(context, device.platform).apply {
                contentDescription = device.platformLabel
                layoutParams = LinearLayout.LayoutParams(iconSz, iconSz).apply {
                    rightMargin = DevicesPairingComponents.dp(context, 10f)
                }
            })

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(context).apply {
                text = device.name
                textSize = 14f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(pal.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            col.addView(TextView(context).apply {
                text = "${device.platformLabel} · Last seen: ${device.lastSeenLabel}"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textSecondary))
            })
            row.addView(col)

            row.addView(DevicesPairingComponents.statusBadge(context, device.statusLabel, device.statusTone))
            row.addView(TextView(context).apply {
                text = "›"
                textSize = 18f
                setTextColor(Color.parseColor(pal.textDim))
                setPadding(DevicesPairingComponents.dp(context, 8f), 0, 0, 0)
            })
            section.addView(row)
        }

        return section
    }

    // ── Section H: Device Management (Paired Windows Device) ──────────────

    private fun buildDeviceManagementSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        snapshot: Snapshot,
        callbacks: Callbacks
    ): View {
        val section = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "devices_section_management"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 12f) }
        }

        section.addView(TextView(context).apply {
            text = "Device Management"
            textSize = 18f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 10f) }
        })

        val primaryRow = LinearLayout(context).apply {
            orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DevicesPairingComponents.dp(context, 8f) }
        }
        primaryRow.addView(
            DevicesPairingComponents.actionButton(context, "Synchronize Now", primary = true, accentHex = pal.green) {
                callbacks.onSyncNow()
            }.apply {
                tag = "devices_mgmt_sync_btn"
                layoutParams = if (compact) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = DevicesPairingComponents.dp(context, 8f)
                    }
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = DevicesPairingComponents.dp(context, 8f)
                    }
                }
            }
        )
        primaryRow.addView(
            DevicesPairingComponents.actionButton(context, "Device Details", primary = false) {
                val winDevice = snapshot.connectedDevices.firstOrNull { !it.isCurrentDevice }
                    ?: snapshot.connectedDevices.first()
                DevicesPairingComponents.showDeviceDetailsModal(
                    context = context,
                    device = winDevice,
                    overview = snapshot.overview,
                    serverHostDisplay = formatHostOnly(snapshot.serverEndpoint),
                    onSyncNow = callbacks.onSyncNow,
                    onEditAddress = {
                        DevicesPairingComponents.showEditPcAddressModal(context, snapshot.serverEndpoint, callbacks.onUpdatePcAddress)
                    },
                    onUnpair = {
                        DevicesPairingComponents.showUnpairConfirmationModal(context, snapshot.overview.windowsDeviceName, callbacks.onUnpairDevice)
                    }
                )
            }.apply {
                tag = "devices_mgmt_details_btn"
                layoutParams = if (compact) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            }
        )
        section.addView(primaryRow)

        val secondaryRow = LinearLayout(context).apply {
            orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        secondaryRow.addView(
            DevicesPairingComponents.actionButton(context, "Update PC Address", primary = false) {
                DevicesPairingComponents.showEditPcAddressModal(context, snapshot.serverEndpoint, callbacks.onUpdatePcAddress)
            }.apply {
                tag = "devices_mgmt_address_btn"
                layoutParams = if (compact) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = DevicesPairingComponents.dp(context, 8f)
                    }
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = DevicesPairingComponents.dp(context, 8f)
                    }
                }
            }
        )
        secondaryRow.addView(
            DevicesPairingComponents.actionButton(context, "Unpair Device", primary = false, accentHex = pal.error) {
                DevicesPairingComponents.showUnpairConfirmationModal(context, snapshot.overview.windowsDeviceName, callbacks.onUnpairDevice)
            }.apply {
                tag = "devices_mgmt_unpair_btn"
                layoutParams = if (compact) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            }
        )
        section.addView(secondaryRow)

        return section
    }

    private fun formatHostOnly(endpoint: String): String {
        val clean = endpoint.trim()
        if (clean.isEmpty()) return ""
        return try {
            val u = java.net.URL(clean)
            if (u.port > 0) "${u.host}:${u.port}" else u.host
        } catch (_: Exception) {
            clean.removePrefix("http://").removePrefix("https://").substringBefore("/")
        }
    }
}
