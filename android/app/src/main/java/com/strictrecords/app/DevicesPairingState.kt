@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure state models, input validators, and deterministic evaluators for the redesigned
 * StrictRecords Devices & Windows Pairing screen.
 *
 * Strictly preserves real backend/device state, never fabricates connected devices or fake QR
 * tokens, and never exposes private device tokens or credentials in user-facing copy.
 */
object DevicesPairingState {

    enum class StatusTone { SUCCESS, GOLD, WARNING, ERROR, NEUTRAL }

    enum class WindowsConnectionStatus(val label: String, val tone: StatusTone) {
        CONNECTED("Connected", StatusTone.SUCCESS),
        PAIRING_REQUIRED("Pairing required", StatusTone.GOLD),
        OFFLINE("Offline", StatusTone.NEUTRAL),
        SYNC_PENDING("Sync pending", StatusTone.WARNING),
        CONNECTION_LOST("Connection lost", StatusTone.ERROR)
    }

    enum class PairingStage(val stepIndex: Int, val label: String) {
        REQUEST_CREATED(1, "Pairing request created"),
        DEVICE_DETECTED(2, "Windows device detected"),
        SECURE_AUTH(3, "Secure authentication"),
        DEVICE_REGISTERED(4, "Device registration"),
        INITIAL_SYNC(5, "Initial synchronization");

        companion object {
            fun fromKey(key: String): PairingStage? = when (key.uppercase(Locale.US)) {
                "REQUEST_CREATED" -> REQUEST_CREATED
                "DEVICE_DETECTED" -> DEVICE_DETECTED
                "SECURE_AUTH" -> SECURE_AUTH
                "DEVICE_REGISTERED" -> DEVICE_REGISTERED
                "INITIAL_SYNC" -> INITIAL_SYNC
                else -> null
            }
        }
    }

    enum class PairingPhase {
        UNPAIRED,
        PAIRING,
        PAIRED,
        FAILED
    }

    /**
     * Represents a backend-issued short-lived QR pairing token/URL.
     * Never constructed from permanent device tokens or decorative placeholders.
     */
    data class QrPairingSession(
        val qrPayload: String,
        val createdAtMs: Long,
        val expiresAtMs: Long,
        val isGenerating: Boolean = false,
        val errorMessage: String? = null
    ) {
        fun isValidToken(): Boolean {
            val trimmed = qrPayload.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.contains("device_token", ignoreCase = true)) return false
            return true
        }

        fun remainingSeconds(nowMs: Long): Int =
            ((expiresAtMs - nowMs).coerceAtLeast(0L) / 1000L).toInt()

        fun isExpired(nowMs: Long): Boolean =
            expiresAtMs > 0L && nowMs >= expiresAtMs
    }

    data class ManualCodeValidation(
        val isValid: Boolean,
        val normalizedCode: String,
        val errorMessage: String? = null
    )

    data class WindowsOverviewState(
        val isPaired: Boolean,
        val windowsDeviceName: String,
        val registrationStatusLabel: String,
        val connectionStatus: WindowsConnectionStatus,
        val lastSeenLabel: String,
        val lastSyncLabel: String,
        val shortenedDeviceId: String,
        val pairedAtLabel: String,
        val emptyTitle: String,
        val emptySubtitle: String
    )

    data class PairingProgressState(
        val phase: PairingPhase,
        val completedStages: Set<PairingStage>,
        val activeStage: PairingStage?,
        val startedAtMs: Long,
        val failureReason: String?,
        val canRetry: Boolean,
        val canCancel: Boolean
    )

    data class PairingStatusPanelState(
        val phase: PairingPhase,
        val badgeLabel: String,
        val badgeTone: StatusTone,
        val title: String,
        val description: String,
        val metadataLine: String?,
        val showOpenDetailsAction: Boolean,
        val showRetryAction: Boolean,
        val showTroubleshootingLink: Boolean
    )

    data class TelemetryItem(
        val label: String,
        val value: String,
        val tone: StatusTone
    )

    data class ConnectionHealthState(
        val summaryBadge: String,
        val summaryTone: StatusTone,
        val backendStatus: TelemetryItem,
        val windowsStatus: TelemetryItem,
        val localNetworkStatus: TelemetryItem,
        val syncStatus: TelemetryItem,
        val lastHeartbeatStatus: TelemetryItem,
        val diagnosticLines: List<Pair<String, String>>,
        val strictSessionActive: Boolean,
        val strictSessionId: String
    )

    enum class DevicePlatform { ANDROID, WINDOWS }

    data class ConnectedDeviceRow(
        val deviceId: String,
        val shortenedId: String,
        val name: String,
        val platform: DevicePlatform,
        val platformLabel: String,
        val statusLabel: String,
        val statusTone: StatusTone,
        val lastSeenLabel: String,
        val isCurrentDevice: Boolean
    )

    // ── Validators & Sanitizers ───────────────────────────────────────────

    /**
     * Validates manual pairing codes using the exact StrictRecords protocol format:
     * - 6-digit numeric PIN (e.g., 482910)
     * - SR-XXXX-XXXX session key (or 8-char alphanumeric / SR + 8-char alphanumeric)
     */
    fun validateManualPairingCode(rawInput: String): ManualCodeValidation {
        val cleaned = rawInput.trim().uppercase(Locale.US).replace(Regex("\\s+"), "")
        if (cleaned.isEmpty()) {
            return ManualCodeValidation(
                isValid = false,
                normalizedCode = "",
                errorMessage = "Enter the 6-digit PIN or pairing code (SR-XXXX-XXXX) shown on Windows."
            )
        }
        val alphaNum = cleaned.replace("-", "")
        if (!alphaNum.all { it.isLetterOrDigit() }) {
            return ManualCodeValidation(
                isValid = false,
                normalizedCode = "",
                errorMessage = "Pairing codes contain only letters, numbers, and hyphens."
            )
        }
        if (alphaNum.length == 6 && alphaNum.all { it.isDigit() }) {
            return ManualCodeValidation(isValid = true, normalizedCode = alphaNum)
        }
        if (alphaNum.length == 8 && !cleaned.startsWith("SR-")) {
            return ManualCodeValidation(
                isValid = true,
                normalizedCode = "SR-${alphaNum.substring(0, 4)}-${alphaNum.substring(4, 8)}"
            )
        }
        if (alphaNum.length == 10 && alphaNum.startsWith("SR")) {
            return ManualCodeValidation(
                isValid = true,
                normalizedCode = "SR-${alphaNum.substring(2, 6)}-${alphaNum.substring(6, 10)}"
            )
        }
        return ManualCodeValidation(
            isValid = false,
            normalizedCode = "",
            errorMessage = "Invalid format. Enter a 6-digit PIN or SR-XXXX-XXXX code from Windows Device Center."
        )
    }

    /** Shortens long device identifiers into a readable form without exposing tokens. */
    fun shortenDeviceId(rawId: String?): String {
        val clean = rawId?.trim().orEmpty()
        if (clean.isEmpty()) return "Not assigned"
        if (clean.length <= 14) return clean
        return "${clean.take(8)}…${clean.takeLast(4)}"
    }

    /** Strips sensitive tokens, raw stack traces, or verbose URLs from pairing error messages. */
    fun sanitizePairingError(raw: String?): String {
        val msg = raw?.trim().orEmpty()
        if (msg.isEmpty()) {
            return "Could not complete pairing. Verify both devices are on the same network and try again."
        }
        val lower = msg.lowercase(Locale.US)
        return when {
            lower.contains("timed out") || lower.contains("timeout") ->
                "Pairing request timed out. Confirm StrictRecords is open on your Windows PC and on the same Wi-Fi."
            lower.contains("refused") || lower.contains("unreachable") || lower.contains("not found") ->
                "Windows PC is currently unreachable. Open StrictRecords on Windows and check your network."
            lower.contains("expired") ->
                "This pairing code has expired. Generate a fresh code on your Windows PC."
            lower.contains("invalid") || lower.contains("rejected") || lower.contains("401") || lower.contains("403") ->
                "The pairing code was not accepted. Double-check the code shown in Windows Device Center."
            lower.contains("token") || lower.contains("bearer") || lower.contains("exception") ->
                "Secure handshake could not be verified. Please generate a new pairing code and retry."
            else -> msg.take(160)
        }
    }

    // ── Evaluators ────────────────────────────────────────────────────────

    fun resolveWindowsConnectionStatus(
        isRegistered: Boolean,
        rawPairingStatus: String,
        isNetworkAvailable: Boolean,
        pendingSyncCount: Int,
        lastSyncError: String?
    ): WindowsConnectionStatus {
        val st = rawPairingStatus.trim().uppercase(Locale.US)
        if (!isRegistered || st == "NOT_REGISTERED" || st == "REVOKED") {
            return WindowsConnectionStatus.PAIRING_REQUIRED
        }
        if (st == "ONLINE") {
            return if (pendingSyncCount > 0) WindowsConnectionStatus.SYNC_PENDING else WindowsConnectionStatus.CONNECTED
        }
        if (!isNetworkAvailable) {
            return WindowsConnectionStatus.OFFLINE
        }
        if (!lastSyncError.isNullOrBlank() || st == "OFFLINE") {
            return WindowsConnectionStatus.CONNECTION_LOST
        }
        return if (pendingSyncCount > 0) WindowsConnectionStatus.SYNC_PENDING else WindowsConnectionStatus.OFFLINE
    }

    fun buildWindowsOverviewState(
        isRegistered: Boolean,
        registration: JSONObject?,
        rawPairingStatus: String,
        isNetworkAvailable: Boolean,
        pendingSyncCount: Int,
        lastSyncLabel: String,
        lastSyncError: String?
    ): WindowsOverviewState {
        val status = resolveWindowsConnectionStatus(
            isRegistered = isRegistered,
            rawPairingStatus = rawPairingStatus,
            isNetworkAvailable = isNetworkAvailable,
            pendingSyncCount = pendingSyncCount,
            lastSyncError = lastSyncError
        )
        val pcName = registration?.optString("paired_pc_name")?.trim().orEmpty()
            .ifBlank { "Windows PC" }
        val devId = registration?.optString("device_id").orEmpty()
        val registeredAt = formatFriendlyTimestamp(registration?.optString("registered_at").orEmpty())
        val regStatus = when {
            rawPairingStatus.equals("REVOKED", ignoreCase = true) -> "Revoked"
            isRegistered -> "Registered"
            else -> "Not paired"
        }
        val cleanSync = lastSyncLabel.trim().ifBlank { "Never" }
        val lastSeen = when (status) {
            WindowsConnectionStatus.CONNECTED -> if (cleanSync == "Never") "Active now" else cleanSync
            WindowsConnectionStatus.PAIRING_REQUIRED -> "Never"
            else -> cleanSync
        }

        return WindowsOverviewState(
            isPaired = isRegistered && !rawPairingStatus.equals("REVOKED", ignoreCase = true),
            windowsDeviceName = pcName,
            registrationStatusLabel = regStatus,
            connectionStatus = status,
            lastSeenLabel = lastSeen,
            lastSyncLabel = cleanSync,
            shortenedDeviceId = shortenDeviceId(devId),
            pairedAtLabel = registeredAt.ifBlank { "Recorded" },
            emptyTitle = "Connect your Windows PC",
            emptySubtitle = "Pair your PC to synchronize StrictRecords activity across devices."
        )
    }

    fun buildPairingStatusPanelState(
        overview: WindowsOverviewState,
        progress: PairingProgressState,
        nowMs: Long
    ): PairingStatusPanelState {
        return when (progress.phase) {
            PairingPhase.PAIRING -> {
                val stageText = progress.activeStage?.label ?: "Establishing secure handshake"
                val elapsedSec = if (progress.startedAtMs > 0L) ((nowMs - progress.startedAtMs).coerceAtLeast(0L) / 1000L).toInt() else 0
                PairingStatusPanelState(
                    phase = PairingPhase.PAIRING,
                    badgeLabel = "PAIRING",
                    badgeTone = StatusTone.GOLD,
                    title = stageText,
                    description = "Keep StrictRecords open on your Windows PC while authentication completes.",
                    metadataLine = if (elapsedSec > 0) "Elapsed: ${elapsedSec}s" else "Connecting…",
                    showOpenDetailsAction = false,
                    showRetryAction = false,
                    showTroubleshootingLink = false
                )
            }
            PairingPhase.FAILED -> {
                PairingStatusPanelState(
                    phase = PairingPhase.FAILED,
                    badgeLabel = "PAIRING FAILED",
                    badgeTone = StatusTone.ERROR,
                    title = "Could not pair Windows PC",
                    description = sanitizePairingError(progress.failureReason),
                    metadataLine = null,
                    showOpenDetailsAction = false,
                    showRetryAction = true,
                    showTroubleshootingLink = true
                )
            }
            PairingPhase.PAIRED -> {
                PairingStatusPanelState(
                    phase = PairingPhase.PAIRED,
                    badgeLabel = overview.connectionStatus.label.uppercase(Locale.US),
                    badgeTone = overview.connectionStatus.tone,
                    title = overview.windowsDeviceName,
                    description = "Paired ${overview.pairedAtLabel} · Last sync: ${overview.lastSyncLabel}",
                    metadataLine = "Device ID: ${overview.shortenedDeviceId}",
                    showOpenDetailsAction = true,
                    showRetryAction = false,
                    showTroubleshootingLink = false
                )
            }
            PairingPhase.UNPAIRED -> {
                PairingStatusPanelState(
                    phase = PairingPhase.UNPAIRED,
                    badgeLabel = "WAITING",
                    badgeTone = StatusTone.NEUTRAL,
                    title = "Waiting for a Windows device",
                    description = "Scan the QR code or enter the manual pairing code from Windows Device Center.",
                    metadataLine = null,
                    showOpenDetailsAction = false,
                    showRetryAction = false,
                    showTroubleshootingLink = false
                )
            }
        }
    }

    fun buildConnectionHealthState(
        overview: WindowsOverviewState,
        isNetworkAvailable: Boolean,
        cloudSyncEnabled: Boolean,
        cloudSignedIn: Boolean,
        backendReachable: Boolean,
        pendingSyncCount: Int,
        lastSyncLabel: String,
        lastSyncError: String?,
        lastHeartbeatMs: Long,
        strictSessionActive: Boolean,
        strictSessionId: String,
        hasUsageAccess: Boolean,
        phoneLockStatus: String,
        bluetoothAutoStatus: String
    ): ConnectionHealthState {
        // 1. Backend connection (Cloud / Host API reachability, never conflated with LAN)
        val backendItem = when {
            !isNetworkAvailable -> TelemetryItem("Backend connection", "Unavailable (no network)", StatusTone.ERROR)
            backendReachable -> TelemetryItem("Backend connection", "Connected", StatusTone.SUCCESS)
            cloudSyncEnabled && cloudSignedIn && lastSyncError.isNullOrBlank() ->
                TelemetryItem("Backend connection", "Cloud ready", StatusTone.SUCCESS)
            !lastSyncError.isNullOrBlank() ->
                TelemetryItem("Backend connection", "Unreachable", StatusTone.ERROR)
            else -> TelemetryItem("Backend connection", "Not connected", StatusTone.NEUTRAL)
        }

        // 2. Windows connection
        val windowsItem = TelemetryItem(
            label = "Windows connection",
            value = if (overview.isPaired) {
                "${overview.connectionStatus.label} (${overview.windowsDeviceName})"
            } else {
                "Not paired"
            },
            tone = overview.connectionStatus.tone
        )

        // 3. Local network status
        val localNetItem = if (isNetworkAvailable) {
            TelemetryItem("Local network", "Connected", StatusTone.SUCCESS)
        } else {
            TelemetryItem("Local network", "Offline", StatusTone.ERROR)
        }

        // 4. Synchronization status
        val syncItem = when {
            !overview.isPaired && !(cloudSyncEnabled && cloudSignedIn) ->
                TelemetryItem("Synchronization", "Waiting for pairing", StatusTone.NEUTRAL)
            pendingSyncCount > 0 ->
                TelemetryItem("Synchronization", "Pending ($pendingSyncCount queued)", StatusTone.WARNING)
            !lastSyncError.isNullOrBlank() ->
                TelemetryItem("Synchronization", "Retry needed", StatusTone.WARNING)
            lastSyncLabel.isNotBlank() && !lastSyncLabel.equals("Never", ignoreCase = true) ->
                TelemetryItem("Synchronization", "Up to date", StatusTone.SUCCESS)
            else -> TelemetryItem("Synchronization", "Not synced yet", StatusTone.NEUTRAL)
        }

        // 5. Last heartbeat
        val heartbeatDisplay = when {
            lastHeartbeatMs > 0L -> SimpleDateFormat("h:mm a", Locale.US).format(Date(lastHeartbeatMs))
            lastSyncLabel.isNotBlank() && !lastSyncLabel.equals("Never", ignoreCase = true) -> lastSyncLabel
            else -> "No heartbeat yet"
        }
        val heartbeatTone = if (heartbeatDisplay == "No heartbeat yet") StatusTone.NEUTRAL else StatusTone.SUCCESS
        val heartbeatItem = TelemetryItem("Last heartbeat", heartbeatDisplay, heartbeatTone)

        val (summaryBadge, summaryTone) = when {
            !isNetworkAvailable -> "OFFLINE" to StatusTone.ERROR
            overview.connectionStatus == WindowsConnectionStatus.CONNECTED && pendingSyncCount == 0 ->
                "HEALTHY" to StatusTone.SUCCESS
            overview.connectionStatus == WindowsConnectionStatus.CONNECTION_LOST ->
                "DISCONNECTED" to StatusTone.ERROR
            pendingSyncCount > 0 -> "SYNC PENDING" to StatusTone.WARNING
            !overview.isPaired -> "UNPAIRED" to StatusTone.NEUTRAL
            else -> "DEGRADED" to StatusTone.WARNING
        }

        val diagnostics = buildList {
            add("Strict Session" to if (strictSessionActive) "Active (${strictSessionId.ifBlank { "Running" }})" else "Idle")
            add("Usage Access" to if (hasUsageAccess) "Granted" else "Missing permission")
            add("Device Lock" to phoneLockStatus.ifBlank { "Unknown" })
            add("Bluetooth Auto-Sync" to bluetoothAutoStatus.ifBlank { "Off" })
            if (!lastSyncError.isNullOrBlank()) {
                add("Last Notice" to sanitizePairingError(lastSyncError))
            }
        }

        return ConnectionHealthState(
            summaryBadge = summaryBadge,
            summaryTone = summaryTone,
            backendStatus = backendItem,
            windowsStatus = windowsItem,
            localNetworkStatus = localNetItem,
            syncStatus = syncItem,
            lastHeartbeatStatus = heartbeatItem,
            diagnosticLines = diagnostics,
            strictSessionActive = strictSessionActive,
            strictSessionId = strictSessionId
        )
    }

    fun buildConnectedDevicesList(
        currentAndroidName: String,
        currentAndroidId: String,
        overview: WindowsOverviewState,
        extraPairedRecords: List<ConnectedDeviceRow> = emptyList()
    ): List<ConnectedDeviceRow> {
        val list = mutableListOf<ConnectedDeviceRow>()
        val seenKeys = mutableSetOf<String>()

        // 1. Current Android phone
        val androidIdClean = currentAndroidId.ifBlank { "this_android" }
        seenKeys.add("ANDROID:${currentAndroidName.lowercase(Locale.US)}")
        list.add(
            ConnectedDeviceRow(
                deviceId = androidIdClean,
                shortenedId = shortenDeviceId(androidIdClean),
                name = currentAndroidName.ifBlank { "This Android Device" },
                platform = DevicePlatform.ANDROID,
                platformLabel = "Android · This device",
                statusLabel = "Active",
                statusTone = StatusTone.SUCCESS,
                lastSeenLabel = "Now",
                isCurrentDevice = true
            )
        )

        // 2. Paired Windows PC (only when actually registered)
        if (overview.isPaired) {
            seenKeys.add("WINDOWS:${overview.windowsDeviceName.lowercase(Locale.US)}")
            list.add(
                ConnectedDeviceRow(
                    deviceId = overview.shortenedDeviceId,
                    shortenedId = overview.shortenedDeviceId,
                    name = overview.windowsDeviceName,
                    platform = DevicePlatform.WINDOWS,
                    platformLabel = "Windows PC",
                    statusLabel = overview.connectionStatus.label,
                    statusTone = overview.connectionStatus.tone,
                    lastSeenLabel = overview.lastSeenLabel,
                    isCurrentDevice = false
                )
            )
        }

        // 3. Any additional real stored devices (deduplicated, never fabricated)
        extraPairedRecords.forEach { extra ->
            val key = "${extra.platform.name}:${extra.name.lowercase(Locale.US)}"
            if (extra.name.isNotBlank() && seenKeys.add(key)) {
                list.add(extra)
            }
        }
        return list
    }

    fun formatFriendlyTimestamp(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty() || clean.equals("Never", ignoreCase = true)) return ""
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm"
        )
        val trimmed = clean.substringBefore(".").substringBefore("Z").substringBefore("+")
        for (p in patterns) {
            try {
                val parsed = SimpleDateFormat(p, Locale.US).apply {
                    timeZone = TimeZone.getDefault()
                }.parse(trimmed)
                if (parsed != null) {
                    return SimpleDateFormat("MMM d, h:mm a", Locale.US).format(parsed)
                }
            } catch (_: Exception) {
            }
        }
        return clean.take(16)
    }

    fun formatCountdown(seconds: Int): String {
        val safe = seconds.coerceAtLeast(0)
        val m = safe / 60
        val s = safe % 60
        return String.format(Locale.US, "%d:%02d", m, s)
    }
}
