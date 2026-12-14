@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Live capability evaluation and progress engine for the StrictRoutines Setup Dashboard.
 *
 * Strictly uses real Android permission, hardware, audio-route, and sync state.
 * Never fabricates a granted/connected/verified result.
 * Separates raw snapshot collection ([collectLiveSnapshot]) from pure evaluation ([evaluate])
 * so every permission scenario can be deterministically unit-tested.
 */
object StrictRoutinesSetupEvaluator {

    enum class SetupStatusTone {
        GREEN,  // Granted / Ready / Verified
        AMBER,  // Action Required / Recommended / Waiting
        RED,    // Denied / Failed / Unavailable
        GREY    // Optional / Not Configured / Not Evaluated
    }

    enum class CapabilityActionType {
        GRANT_CAMERA,
        OPEN_APP_SETTINGS,
        RETEST_CAMERA,
        GRANT_BLUETOOTH_PERMISSION,
        ENABLE_BLUETOOTH,
        CONNECT_BLUETOOTH_EARBUDS,
        CHOOSE_MONITORED_APPS,
        GRANT_NOTIFICATIONS,
        OPEN_NOTIFICATION_SETTINGS,
        GRANT_EXACT_ALARM,
        CONFIGURE_BATTERY,
        CONFIGURE_WIFI_SYNC,
        RECHECK_SYNC
    }

    data class LiveSetupSnapshot(
        val sdkInt: Int,
        // Camera
        val cameraPermissionGranted: Boolean,
        val cameraPermanentlyDenied: Boolean,
        val cameraHardwareAvailable: Boolean,
        val lastLiveCameraCheckPassed: Boolean?,
        val lastLiveCameraCheckSummary: String,
        // Bluetooth / Nearby Devices
        val bluetoothHardwareAvailable: Boolean,
        val bluetoothEnabled: Boolean,
        val nearbyDevicesPermissionGranted: Boolean,
        val nearbyDevicesPermanentlyDenied: Boolean,
        val pairedDeviceCount: Int,
        val connectedAudioDeviceNames: List<String>,
        val configuredEarbudsName: String,
        val earbudsRouteVerified: Boolean,
        val earbudsFailureReason: String,
        // Selected-App Monitoring
        val monitoringConsentGiven: Boolean,
        val selectedAppCount: Int,
        val installedSelectedCount: Int,
        val selectedAppNames: List<String>,
        val usageAccessGranted: Boolean,
        val accessibilityEnabled: Boolean,
        val accessibilityConnected: Boolean,
        val monitoringStatusText: String,
        // Notifications & Alarms
        val notificationPermissionGranted: Boolean,
        val notificationsEnabledInOs: Boolean,
        val notificationPermanentlyDenied: Boolean,
        val exactAlarmRequired: Boolean,
        val canScheduleExactAlarms: Boolean,
        // Battery / Background Operation
        val isIgnoringBatteryOptimizations: Boolean,
        val isBackgroundRestricted: Boolean,
        val isPowerSaveMode: Boolean,
        // Local Network / Wi-Fi Sync
        val wifiConnected: Boolean,
        val anyNetworkConnected: Boolean,
        val isDevicePaired: Boolean,
        val backendReachable: Boolean,
        val lastSyncTime: String,
        val lastSyncError: String,
        val localNetworkPermissionApplicable: Boolean,
        val localNetworkPermissionGranted: Boolean
    )

    data class TelemetryItem(
        val label: String,
        val value: String,
        val tone: SetupStatusTone
    )

    data class SetupCardState(
        val capability: PermissionCapability,
        val title: String,
        val isRequired: Boolean,
        val explanation: String,
        val statusBadge: String,
        val tone: SetupStatusTone,
        val telemetry: List<TelemetryItem>,
        val primaryActionLabel: String,
        val primaryActionType: CapabilityActionType,
        val secondaryActionLabel: String? = null,
        val secondaryActionType: CapabilityActionType? = null,
        val diagnosticMessage: String? = null,
        val isMandatoryPrerequisiteMet: Boolean = true
    )

    data class SetupProgressSummary(
        val requiredTotal: Int,
        val requiredGranted: Int,
        val requiredActionCount: Int,
        val optionalTotal: Int,
        val optionalConfiguredCount: Int,
        val progressPercent: Int,
        val canContinueSetup: Boolean,
        val missingMandatoryCapabilities: List<String>
    )

    data class SetupDashboardEvaluation(
        val progress: SetupProgressSummary,
        val cards: List<SetupCardState>
    )

    private const val PREF_CAMERA_CHECK_PASSED = "setup_last_camera_check_passed"
    private const val PREF_CAMERA_CHECK_SUMMARY = "setup_last_camera_check_summary"
    private const val PREF_CAMERA_CHECK_AT_MS = "setup_last_camera_check_at_ms"

    fun recordLiveCameraCheckResult(context: Context, passed: Boolean, summary: String) {
        val prefs = context.getSharedPreferences("strictrecords_permission_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putInt(PREF_CAMERA_CHECK_PASSED, if (passed) 1 else 0)
            .putString(PREF_CAMERA_CHECK_SUMMARY, summary.take(180))
            .putLong(PREF_CAMERA_CHECK_AT_MS, System.currentTimeMillis())
            .apply()
    }

    @SuppressLint("MissingPermission")
    fun collectLiveSnapshot(context: Context, db: StrictRecordsLocalDb): LiveSetupSnapshot {
        val sdkInt = Build.VERSION.SDK_INT
        val activity = context as? Activity
        val prefs = context.getSharedPreferences("strictrecords_permission_prefs", Context.MODE_PRIVATE)

        // 1. Camera
        val camPerm = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val camPermDenied = !camPerm && activity != null &&
            DisciplinePermissionManager.isPermissionPermanentlyDenied(activity, Manifest.permission.CAMERA)
        val camHw = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) &&
            HardwareDeviceVerifier.isCameraHardwareAvailable(context)
        val savedCamCheck = prefs.getInt(PREF_CAMERA_CHECK_PASSED, -1)
        val lastCamPassed: Boolean? = when (savedCamCheck) {
            1 -> true
            0 -> false
            else -> null
        }
        val lastCamSummary = prefs.getString(PREF_CAMERA_CHECK_SUMMARY, "").orEmpty()

        // 2. Bluetooth / Nearby Devices
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val btAdapter = bm?.adapter ?: runCatching { BluetoothAdapter.getDefaultAdapter() }.getOrNull()
        val btHardware = btAdapter != null || context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
        val btEnabled = runCatching { btAdapter?.isEnabled == true }.getOrDefault(false)
        val nearbyPermName = if (sdkInt >= Build.VERSION_CODES.S) {
            Manifest.permission.BLUETOOTH_CONNECT
        } else {
            Manifest.permission.BLUETOOTH
        }
        val nearbyPerm = context.checkSelfPermission(nearbyPermName) == PackageManager.PERMISSION_GRANTED
        val nearbyPermDenied = !nearbyPerm && activity != null &&
            DisciplinePermissionManager.isPermissionPermanentlyDenied(activity, nearbyPermName)

        val pairedCount = if (btHardware && btEnabled && nearbyPerm) {
            runCatching { btAdapter?.bondedDevices?.size ?: 0 }.getOrDefault(0)
        } else 0

        val configuredEarbuds = runCatching { db.getEarbudsConfig() }.getOrDefault("Any Bluetooth Earbuds")
        val configuredEarbudsAddr = runCatching { db.getConfigValue("earbuds_mac_address", "") }.getOrDefault("")
        val connectedOutputs = if (btHardware && btEnabled && nearbyPerm) {
            runCatching {
                WakeUpAudioRouteManager.getConnectedBluetoothAudioOutputs(context).map { it.name }.distinct()
            }.getOrDefault(emptyList())
        } else emptyList()

        val routeEval = if (btHardware && btEnabled && nearbyPerm) {
            runCatching {
                WakeUpAudioRouteManager.evaluateRoute(context, configuredEarbuds, configuredEarbudsAddr)
            }.getOrNull()
        } else null

        val earbudsVerified = routeEval?.isVerified == true
        val earbudsFailure = when {
            !btHardware -> "No Bluetooth adapter available on this device."
            !nearbyPerm -> if (sdkInt >= Build.VERSION_CODES.S) {
                "Nearby Devices permission (BLUETOOTH_CONNECT) is required to inspect paired and connected earbuds."
            } else {
                "Bluetooth permission is required to verify audio devices."
            }
            !btEnabled -> "Bluetooth radio is turned off."
            pairedCount == 0 && connectedOutputs.isEmpty() -> "Bluetooth is enabled, but no paired Bluetooth device was found."
            !earbudsVerified -> routeEval?.actionableMessage?.takeIf { it.isNotBlank() }
                ?: "Bluetooth is enabled, but no earbud or headphone audio route is currently connected."
            else -> ""
        }

        // 3. Selected-App Monitoring
        val consent = TargetAppMonitoringPolicy.hasUsageConsent(context)
        val installedTargets = TargetAppMonitoringPolicy.installedTargets(context, forceRefresh = true)
        val selectedTargets = installedTargets.filter { it.selected }
        val installedSelected = selectedTargets.count { it.available }
        val selectedNames = selectedTargets.map { it.target.displayName }
        val usageGranted = HardwareDeviceVerifier.hasUsageStatsPermission(context)
        val accEnabled = HardwareDeviceVerifier.isAccessibilityServiceEnabled(context, StrictAccessibilityService::class.java)
        val accConnected = StrictAccessibilityService.activeInstance != null
        val monitoringStatus = TargetAppMonitoringPolicy.monitoringStatus(context)

        // 4. Notifications & Alarms
        val notifPerm = if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val notifPermDenied = !notifPerm && sdkInt >= Build.VERSION_CODES.TIRAMISU && activity != null &&
            DisciplinePermissionManager.isPermissionPermanentlyDenied(activity, Manifest.permission.POST_NOTIFICATIONS)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val notifOsEnabled = if (sdkInt >= Build.VERSION_CODES.N) {
            runCatching { nm?.areNotificationsEnabled() != false }.getOrDefault(true)
        } else true
        val exactAlarmReq = sdkInt >= Build.VERSION_CODES.S
        val canExactAlarm = if (exactAlarmReq) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            runCatching { am?.canScheduleExactAlarms() == true }.getOrDefault(false)
        } else true

        // 5. Battery / Background Operation
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBatteryOpt = if (sdkInt >= Build.VERSION_CODES.M) {
            runCatching { pm?.isIgnoringBatteryOptimizations(context.packageName) == true }.getOrDefault(false)
        } else true
        val amgr = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val bgRestricted = if (sdkInt >= Build.VERSION_CODES.P) {
            runCatching { amgr?.isBackgroundRestricted == true }.getOrDefault(false)
        } else false
        val powerSave = runCatching { pm?.isPowerSaveMode == true }.getOrDefault(false)

        // 6. Local Network / Wi-Fi Sync
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wifiConnected = runCatching {
            if (sdkInt >= Build.VERSION_CODES.M) {
                val net = cm?.activeNetwork ?: return@runCatching false
                val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            } else {
                @Suppress("DEPRECATION")
                cm?.activeNetworkInfo?.type == ConnectivityManager.TYPE_WIFI && cm.activeNetworkInfo?.isConnected == true
            }
        }.getOrDefault(false)
        val anyNet = HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)
        val isPaired = runCatching { db.isDeviceRegistered() }.getOrDefault(false)
        val pairingStatus = runCatching { db.getConfigValue("pairing_status", "") }.getOrDefault("")
        val lastSyncTime = runCatching { db.getConfigValue("last_sync_time", "") }.getOrDefault("")
        val lastSyncError = runCatching { db.getConfigValue("last_sync_error", "") }.getOrDefault("")
        val backendReachable = isPaired &&
            pairingStatus.equals("ONLINE", ignoreCase = true) &&
            lastSyncError.isBlank() &&
            anyNet
        val nearbyWifiDeclared = if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val pi = context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
                )
                pi.requestedPermissions?.contains(Manifest.permission.NEARBY_WIFI_DEVICES) == true
            }.getOrDefault(false)
        } else false
        val nearbyWifiGranted = if (nearbyWifiDeclared && sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
        } else true

        return LiveSetupSnapshot(
            sdkInt = sdkInt,
            cameraPermissionGranted = camPerm,
            cameraPermanentlyDenied = camPermDenied,
            cameraHardwareAvailable = camHw,
            lastLiveCameraCheckPassed = lastCamPassed,
            lastLiveCameraCheckSummary = lastCamSummary,
            bluetoothHardwareAvailable = btHardware,
            bluetoothEnabled = btEnabled,
            nearbyDevicesPermissionGranted = nearbyPerm,
            nearbyDevicesPermanentlyDenied = nearbyPermDenied,
            pairedDeviceCount = pairedCount,
            connectedAudioDeviceNames = connectedOutputs,
            configuredEarbudsName = configuredEarbuds,
            earbudsRouteVerified = earbudsVerified,
            earbudsFailureReason = earbudsFailure,
            monitoringConsentGiven = consent,
            selectedAppCount = selectedTargets.size,
            installedSelectedCount = installedSelected,
            selectedAppNames = selectedNames,
            usageAccessGranted = usageGranted,
            accessibilityEnabled = accEnabled,
            accessibilityConnected = accConnected,
            monitoringStatusText = monitoringStatus,
            notificationPermissionGranted = notifPerm,
            notificationsEnabledInOs = notifOsEnabled,
            notificationPermanentlyDenied = notifPermDenied,
            exactAlarmRequired = exactAlarmReq,
            canScheduleExactAlarms = canExactAlarm,
            isIgnoringBatteryOptimizations = ignoringBatteryOpt,
            isBackgroundRestricted = bgRestricted,
            isPowerSaveMode = powerSave,
            wifiConnected = wifiConnected,
            anyNetworkConnected = anyNet,
            isDevicePaired = isPaired,
            backendReachable = backendReachable,
            lastSyncTime = lastSyncTime,
            lastSyncError = lastSyncError,
            localNetworkPermissionApplicable = nearbyWifiDeclared,
            localNetworkPermissionGranted = nearbyWifiGranted
        )
    }

    /**
     * Pure deterministic evaluator mapping real [LiveSetupSnapshot] facts to UI cards & progress.
     */
    fun evaluate(snapshot: LiveSetupSnapshot): SetupDashboardEvaluation {
        val cards = listOf(
            evaluateCamera(snapshot),
            evaluateBluetooth(snapshot),
            evaluateSelectedAppMonitoring(snapshot),
            evaluateNotificationsAndAlarms(snapshot),
            evaluateBatteryAndBackground(snapshot),
            evaluateLocalNetworkSync(snapshot)
        )

        val requiredCards = cards.filter { it.isRequired }
        val optionalCards = cards.filter { !it.isRequired }

        val requiredGranted = requiredCards.count { it.tone == SetupStatusTone.GREEN }
        val requiredActionCount = requiredCards.size - requiredGranted
        val optionalConfigured = optionalCards.count { it.tone == SetupStatusTone.GREEN }
        val progressPercent = if (requiredCards.isEmpty()) 100 else {
            ((requiredGranted * 100f) / requiredCards.size).roundToInt().coerceIn(0, 100)
        }

        val missingMandatory = requiredCards
            .filter { !it.isMandatoryPrerequisiteMet }
            .map { it.title }

        return SetupDashboardEvaluation(
            progress = SetupProgressSummary(
                requiredTotal = requiredCards.size,
                requiredGranted = requiredGranted,
                requiredActionCount = requiredActionCount,
                optionalTotal = optionalCards.size,
                optionalConfiguredCount = optionalConfigured,
                progressPercent = progressPercent,
                canContinueSetup = missingMandatory.isEmpty(),
                missingMandatoryCapabilities = missingMandatory
            ),
            cards = cards
        )
    }

    private fun evaluateCamera(s: LiveSetupSnapshot): SetupCardState {
        val permTone = if (s.cameraPermissionGranted) SetupStatusTone.GREEN else SetupStatusTone.RED
        val hwTone = if (s.cameraHardwareAvailable) SetupStatusTone.GREEN else SetupStatusTone.RED
        val liveCheckText = when (s.lastLiveCameraCheckPassed) {
            true -> "Passed"
            false -> "Failed"
            null -> "Not Tested"
        }
        val liveCheckTone = when (s.lastLiveCameraCheckPassed) {
            true -> SetupStatusTone.GREEN
            false -> SetupStatusTone.AMBER
            null -> SetupStatusTone.GREY
        }

        val ready = s.cameraPermissionGranted && s.cameraHardwareAvailable
        val tone = when {
            !s.cameraHardwareAvailable -> SetupStatusTone.RED
            !s.cameraPermissionGranted -> SetupStatusTone.RED
            s.lastLiveCameraCheckPassed == true -> SetupStatusTone.GREEN
            else -> SetupStatusTone.AMBER
        }
        val badge = when {
            !s.cameraHardwareAvailable -> "UNAVAILABLE"
            !s.cameraPermissionGranted -> if (s.cameraPermanentlyDenied) "DENIED" else "ACTION REQUIRED"
            s.lastLiveCameraCheckPassed == true -> "VERIFIED"
            s.lastLiveCameraCheckPassed == false -> "RETEST NEEDED"
            else -> "TEST PENDING"
        }
        val actionLabel = when {
            !s.cameraPermissionGranted && s.cameraPermanentlyDenied -> "Open Settings"
            !s.cameraPermissionGranted -> "Grant Permission"
            s.lastLiveCameraCheckPassed == null -> "Test Camera"
            else -> "Retest Camera"
        }
        val actionType = when {
            !s.cameraPermissionGranted && s.cameraPermanentlyDenied -> CapabilityActionType.OPEN_APP_SETTINGS
            !s.cameraPermissionGranted -> CapabilityActionType.GRANT_CAMERA
            else -> CapabilityActionType.RETEST_CAMERA
        }
        val diagnostic = when {
            !s.cameraHardwareAvailable -> "No functional camera sensor detected on this device."
            !s.cameraPermissionGranted && s.cameraPermanentlyDenied ->
                "Camera permission was permanently denied. Enable Camera in Android App Settings."
            !s.cameraPermissionGranted ->
                "Camera permission is required for wake-up, gym, and hourly proof verification."
            s.lastLiveCameraCheckPassed == false ->
                s.lastLiveCameraCheckSummary.ifBlank { "Last live camera check did not pass. Retest in better lighting." }
            s.lastLiveCameraCheckPassed == true && s.lastLiveCameraCheckSummary.isNotBlank() ->
                s.lastLiveCameraCheckSummary
            s.lastLiveCameraCheckPassed == null ->
                "Permission Granted · Hardware Available · Test Pending"
            else -> null
        }

        return SetupCardState(
            capability = PermissionCapability.CAMERA,
            title = "Camera Verification",
            isRequired = true,
            explanation = "Verifies wake-up, hourly, and gym photo proof using on-device camera hardware.",
            statusBadge = badge,
            tone = tone,
            telemetry = listOf(
                TelemetryItem("Permission", if (s.cameraPermissionGranted) "Granted" else "Denied", permTone),
                TelemetryItem("Hardware", if (s.cameraHardwareAvailable) "Available" else "Unavailable", hwTone),
                TelemetryItem("Live Check", liveCheckText, liveCheckTone)
            ),
            primaryActionLabel = actionLabel,
            primaryActionType = actionType,
            diagnosticMessage = diagnostic,
            isMandatoryPrerequisiteMet = ready
        )
    }

    private fun evaluateBluetooth(s: LiveSetupSnapshot): SetupCardState {
        val adapterText = when {
            !s.bluetoothHardwareAvailable -> "Unavailable"
            s.bluetoothEnabled -> "Enabled"
            else -> "Disabled"
        }
        val adapterTone = when {
            !s.bluetoothHardwareAvailable -> SetupStatusTone.RED
            s.bluetoothEnabled -> SetupStatusTone.GREEN
            else -> SetupStatusTone.RED
        }
        val nearbyText = if (s.nearbyDevicesPermissionGranted) "Granted" else "Denied"
        val nearbyTone = if (s.nearbyDevicesPermissionGranted) SetupStatusTone.GREEN else SetupStatusTone.RED

        val pairedText = when {
            !s.bluetoothHardwareAvailable || !s.bluetoothEnabled || !s.nearbyDevicesPermissionGranted -> "Not Evaluated"
            s.pairedDeviceCount > 0 -> "${s.pairedDeviceCount} Paired"
            else -> "None Paired"
        }
        val pairedTone = when {
            !s.bluetoothHardwareAvailable || !s.bluetoothEnabled || !s.nearbyDevicesPermissionGranted -> SetupStatusTone.GREY
            s.pairedDeviceCount > 0 -> SetupStatusTone.GREEN
            else -> SetupStatusTone.AMBER
        }

        val audioText = when {
            !s.bluetoothHardwareAvailable || !s.bluetoothEnabled || !s.nearbyDevicesPermissionGranted -> "Unavailable"
            s.earbudsRouteVerified && s.connectedAudioDeviceNames.isNotEmpty() -> s.connectedAudioDeviceNames.first()
            s.earbudsRouteVerified -> s.configuredEarbudsName
            s.connectedAudioDeviceNames.isNotEmpty() -> s.connectedAudioDeviceNames.first()
            else -> "Not Connected"
        }
        val audioTone = when {
            !s.bluetoothHardwareAvailable || !s.bluetoothEnabled || !s.nearbyDevicesPermissionGranted -> SetupStatusTone.GREY
            s.earbudsRouteVerified -> SetupStatusTone.GREEN
            else -> SetupStatusTone.AMBER
        }

        // Never classify Bluetooth as verified/connected merely because Bluetooth is enabled
        val tone = when {
            !s.bluetoothHardwareAvailable -> SetupStatusTone.RED
            !s.nearbyDevicesPermissionGranted -> SetupStatusTone.RED
            !s.bluetoothEnabled -> SetupStatusTone.RED
            s.earbudsRouteVerified -> SetupStatusTone.GREEN
            else -> SetupStatusTone.AMBER
        }
        val badge = when {
            !s.bluetoothHardwareAvailable -> "UNAVAILABLE"
            !s.nearbyDevicesPermissionGranted -> "PERMISSION DENIED"
            !s.bluetoothEnabled -> "BLUETOOTH OFF"
            s.earbudsRouteVerified -> "VERIFIED"
            s.pairedDeviceCount == 0 -> "NO PAIRED DEVICE"
            else -> "NOT CONNECTED"
        }

        val (actionLabel, actionType) = when {
            !s.nearbyDevicesPermissionGranted && s.nearbyDevicesPermanentlyDenied ->
                "Open Settings" to CapabilityActionType.OPEN_APP_SETTINGS
            !s.nearbyDevicesPermissionGranted ->
                "Grant / Connect" to CapabilityActionType.GRANT_BLUETOOTH_PERMISSION
            !s.bluetoothEnabled ->
                "Grant / Connect" to CapabilityActionType.ENABLE_BLUETOOTH
            else ->
                "Grant / Connect" to CapabilityActionType.CONNECT_BLUETOOTH_EARBUDS
        }

        val diagnostic = when {
            !s.bluetoothHardwareAvailable -> "Bluetooth hardware is not available on this device."
            !s.nearbyDevicesPermissionGranted && s.nearbyDevicesPermanentlyDenied ->
                "Nearby Devices permission was permanently denied. Enable it in Android App Settings."
            !s.nearbyDevicesPermissionGranted ->
                "Nearby Devices permission is required to inspect paired earbuds and active audio output."
            !s.bluetoothEnabled ->
                "Bluetooth is turned off. Enable Bluetooth to detect and verify your earbuds."
            !s.earbudsRouteVerified ->
                s.earbudsFailureReason.ifBlank {
                    if (s.pairedDeviceCount == 0) {
                        "Bluetooth is enabled, but no paired audio device is available. Pair your earbuds to verify."
                    } else {
                        "Bluetooth is enabled (${s.pairedDeviceCount} paired), but no earbud audio route is connected."
                    }
                }
            else -> "Active earbud audio route verified (${audioText})."
        }

        val mandatoryMet = s.bluetoothHardwareAvailable && s.nearbyDevicesPermissionGranted && s.bluetoothEnabled

        return SetupCardState(
            capability = PermissionCapability.BLUETOOTH,
            title = "Bluetooth / Nearby Devices",
            isRequired = true,
            explanation = "Confirms Nearby Devices access, Bluetooth state, and active earbud audio connection.",
            statusBadge = badge,
            tone = tone,
            telemetry = listOf(
                TelemetryItem("Bluetooth", adapterText, adapterTone),
                TelemetryItem("Nearby Perm", nearbyText, nearbyTone),
                TelemetryItem("Paired", pairedText, pairedTone),
                TelemetryItem("Audio Route", audioText, audioTone)
            ),
            primaryActionLabel = actionLabel,
            primaryActionType = actionType,
            diagnosticMessage = diagnostic,
            isMandatoryPrerequisiteMet = mandatoryMet
        )
    }

    private fun evaluateSelectedAppMonitoring(s: LiveSetupSnapshot): SetupCardState {
        val configured = s.monitoringConsentGiven && s.selectedAppCount > 0
        val permissionReady = s.usageAccessGranted || s.accessibilityConnected

        val tone = when {
            !configured -> SetupStatusTone.GREY
            s.installedSelectedCount == 0 -> SetupStatusTone.RED
            permissionReady -> SetupStatusTone.GREEN
            else -> SetupStatusTone.AMBER
        }
        val badge = when {
            !configured -> "OPTIONAL"
            s.installedSelectedCount == 0 -> "NOT INSTALLED"
            permissionReady -> "ACTIVE"
            else -> "ACCESS NEEDED"
        }
        val accessStateText = when {
            s.accessibilityConnected && s.usageAccessGranted -> "Usage + Accessibility"
            s.usageAccessGranted -> "Usage Access"
            s.accessibilityConnected -> "Accessibility Active"
            s.accessibilityEnabled -> "Accessibility Waiting"
            else -> "Not Granted"
        }
        val accessTone = when {
            permissionReady -> SetupStatusTone.GREEN
            configured -> SetupStatusTone.AMBER
            else -> SetupStatusTone.GREY
        }
        val selectedText = if (s.selectedAppCount == 0) {
            "0 Selected"
        } else {
            "${s.selectedAppCount} Selected (${s.installedSelectedCount} installed)"
        }
        val diagnostic = when {
            !configured ->
                "Optional. Android requires explicit Usage Access or Accessibility consent and only monitors apps you select."
            s.installedSelectedCount == 0 ->
                "None of your selected target apps are currently installed or visible."
            !permissionReady ->
                "Consent saved for ${s.selectedAppNames.joinToString(", ")}. Grant Usage Access or Accessibility in Android Settings to activate monitoring."
            else ->
                "Monitoring scoped strictly to: ${s.selectedAppNames.joinToString(", ")}."
        }

        return SetupCardState(
            capability = PermissionCapability.USAGE_STATS,
            title = "Selected-App Monitoring",
            isRequired = false,
            explanation = "Optional foreground tracking for explicitly chosen entertainment apps via Usage Access or Accessibility.",
            statusBadge = badge,
            tone = tone,
            telemetry = listOf(
                TelemetryItem("State", if (configured) "Configured" else "Not Configured", if (configured) SetupStatusTone.GREEN else SetupStatusTone.GREY),
                TelemetryItem("Selected Apps", selectedText, if (s.selectedAppCount > 0) SetupStatusTone.GREEN else SetupStatusTone.GREY),
                TelemetryItem("Monitoring", accessStateText, accessTone)
            ),
            primaryActionLabel = "Choose Apps",
            primaryActionType = CapabilityActionType.CHOOSE_MONITORED_APPS,
            diagnosticMessage = diagnostic,
            isMandatoryPrerequisiteMet = true
        )
    }

    private fun evaluateNotificationsAndAlarms(s: LiveSetupSnapshot): SetupCardState {
        val notifOk = s.notificationPermissionGranted && s.notificationsEnabledInOs
        val exactAlarmOk = !s.exactAlarmRequired || s.canScheduleExactAlarms

        val notifPermText = when {
            s.sdkInt < Build.VERSION_CODES.TIRAMISU -> if (s.notificationsEnabledInOs) "Enabled" else "Blocked in OS"
            s.notificationPermissionGranted && s.notificationsEnabledInOs -> "Granted"
            s.notificationPermissionGranted && !s.notificationsEnabledInOs -> "Blocked in OS"
            else -> "Denied"
        }
        val notifTone = if (notifOk) SetupStatusTone.GREEN else SetupStatusTone.RED

        val exactAlarmText = when {
            !s.exactAlarmRequired -> "Supported (OS)"
            s.canScheduleExactAlarms -> "Allowed"
            else -> "Unavailable"
        }
        val exactAlarmTone = if (exactAlarmOk) SetupStatusTone.GREEN else SetupStatusTone.AMBER

        val scheduleReadiness = when {
            notifOk && exactAlarmOk -> "Exact Ready"
            notifOk && !exactAlarmOk -> "Inexact Only"
            else -> "Blocked"
        }
        val scheduleTone = when {
            notifOk && exactAlarmOk -> SetupStatusTone.GREEN
            notifOk -> SetupStatusTone.AMBER
            else -> SetupStatusTone.RED
        }

        val tone = when {
            !notifOk -> SetupStatusTone.RED
            !exactAlarmOk -> SetupStatusTone.AMBER
            else -> SetupStatusTone.GREEN
        }
        val badge = when {
            !s.notificationPermissionGranted -> "DENIED"
            !s.notificationsEnabledInOs -> "BLOCKED"
            !exactAlarmOk -> "EXACT ALARM NEEDED"
            else -> "READY"
        }

        val (actionLabel, actionType) = when {
            !s.notificationPermissionGranted && s.notificationPermanentlyDenied ->
                "Open Settings" to CapabilityActionType.OPEN_NOTIFICATION_SETTINGS
            !s.notificationPermissionGranted ->
                "Grant Permission" to CapabilityActionType.GRANT_NOTIFICATIONS
            !s.notificationsEnabledInOs ->
                "Open Settings" to CapabilityActionType.OPEN_NOTIFICATION_SETTINGS
            !exactAlarmOk ->
                "Grant Permission" to CapabilityActionType.GRANT_EXACT_ALARM
            else ->
                "Grant Permission" to CapabilityActionType.OPEN_NOTIFICATION_SETTINGS
        }

        val secondaryLabel = if (!notifOk && !exactAlarmOk) "Exact Alarms" else null
        val secondaryType = if (!notifOk && !exactAlarmOk) CapabilityActionType.GRANT_EXACT_ALARM else null

        val diagnostic = when {
            !s.notificationPermissionGranted && s.notificationPermanentlyDenied ->
                "Notification permission was permanently denied. Enable notifications in Android Settings."
            !s.notificationPermissionGranted ->
                "Notification permission is required for wake-up prompts, hourly checks, and gym deadlines."
            !s.notificationsEnabledInOs ->
                "System notifications are disabled for StrictRecords in Android Settings."
            !exactAlarmOk ->
                "Notifications are enabled, but Exact Alarm access is unavailable. Android may delay 07:00 AM wake-up alarms."
            else -> null
        }

        return SetupCardState(
            capability = PermissionCapability.NOTIFICATIONS,
            title = "Notifications & Alarms",
            isRequired = true,
            explanation = "Delivers wake-up alerts, hourly check reminders, and exact-time routine scheduling.",
            statusBadge = badge,
            tone = tone,
            telemetry = listOf(
                TelemetryItem("Notifications", notifPermText, notifTone),
                TelemetryItem("Exact Alarms", exactAlarmText, exactAlarmTone),
                TelemetryItem("Scheduling", scheduleReadiness, scheduleTone)
            ),
            primaryActionLabel = actionLabel,
            primaryActionType = actionType,
            secondaryActionLabel = secondaryLabel,
            secondaryActionType = secondaryType,
            diagnosticMessage = diagnostic,
            isMandatoryPrerequisiteMet = notifOk
        )
    }

    private fun evaluateBatteryAndBackground(s: LiveSetupSnapshot): SetupCardState {
        val optText = if (s.isIgnoringBatteryOptimizations) "Unrestricted" else "Optimized"
        val optTone = if (s.isIgnoringBatteryOptimizations) SetupStatusTone.GREEN else SetupStatusTone.AMBER

        val bgText = when {
            s.isBackgroundRestricted -> "Restricted"
            s.isPowerSaveMode -> "Power Saver On"
            else -> "Allowed"
        }
        val bgTone = if (s.isBackgroundRestricted || s.isPowerSaveMode) SetupStatusTone.AMBER else SetupStatusTone.GREEN

        val fullyReady = s.isIgnoringBatteryOptimizations && !s.isBackgroundRestricted && !s.isPowerSaveMode
        val tone = if (fullyReady) SetupStatusTone.GREEN else SetupStatusTone.AMBER
        val badge = when {
            fullyReady -> "CONFIGURED"
            s.isBackgroundRestricted -> "RESTRICTED"
            s.isIgnoringBatteryOptimizations && s.isPowerSaveMode -> "POWER SAVER"
            else -> "RECOMMENDED"
        }
        val diagnostic = when {
            s.isBackgroundRestricted ->
                "Android background restriction is enabled for this app. OEM battery policies may still pause timers."
            !s.isIgnoringBatteryOptimizations ->
                "Battery optimization is enabled. Exempting StrictRecords helps reduce delayed checkpoints, though OEM limits can still apply."
            s.isPowerSaveMode ->
                "Battery optimization exemption is set, but system Power Saver mode is currently active."
            else ->
                "Exemption enabled. Device manufacturer sleep policies may still require checking Sleeping Apps in Samsung settings."
        }

        return SetupCardState(
            capability = PermissionCapability.BATTERY_OPTIMIZATION,
            title = "Battery / Background Operation",
            isRequired = false,
            explanation = "Reduces OS background throttling for scheduled checkpoints and routine monitors.",
            statusBadge = badge,
            tone = tone,
            telemetry = listOf(
                TelemetryItem("Optimization", optText, optTone),
                TelemetryItem("Background", bgText, bgTone),
                TelemetryItem("Readiness", if (fullyReady) "Recommended Set" else "May Throttle", tone)
            ),
            primaryActionLabel = "Configure",
            primaryActionType = CapabilityActionType.CONFIGURE_BATTERY,
            diagnosticMessage = diagnostic,
            isMandatoryPrerequisiteMet = true
        )
    }

    private fun evaluateLocalNetworkSync(s: LiveSetupSnapshot): SetupCardState {
        val wifiText = if (s.wifiConnected) "Connected" else "Disconnected"
        val wifiTone = if (s.wifiConnected) SetupStatusTone.GREEN else SetupStatusTone.RED

        val netText = when {
            s.wifiConnected -> "Local Wi-Fi"
            s.anyNetworkConnected -> "Cellular Only"
            else -> "Offline"
        }
        val netTone = when {
            s.wifiConnected -> SetupStatusTone.GREEN
            s.anyNetworkConnected -> SetupStatusTone.AMBER
            else -> SetupStatusTone.RED
        }

        val backendText = when {
            !s.isDevicePaired -> "Not Paired"
            s.backendReachable -> "Reachable"
            else -> "Unavailable"
        }
        val backendTone = when {
            !s.isDevicePaired -> SetupStatusTone.GREY
            s.backendReachable -> SetupStatusTone.GREEN
            else -> SetupStatusTone.AMBER
        }

        val localPermOk = !s.localNetworkPermissionApplicable || s.localNetworkPermissionGranted
        val fullyReady = s.wifiConnected && s.isDevicePaired && s.backendReachable && localPermOk

        val tone = when {
            fullyReady -> SetupStatusTone.GREEN
            !s.anyNetworkConnected -> SetupStatusTone.RED
            !s.wifiConnected -> SetupStatusTone.AMBER
            !localPermOk -> SetupStatusTone.RED
            !s.isDevicePaired -> SetupStatusTone.GREY
            else -> SetupStatusTone.AMBER
        }
        val badge = when {
            fullyReady -> "SYNC READY"
            !s.anyNetworkConnected -> "OFFLINE"
            !s.wifiConnected -> "WIFI OFF"
            !localPermOk -> "PERMISSION NEEDED"
            !s.isDevicePaired -> "NOT PAIRED"
            else -> "HOST UNREACHABLE"
        }

        val telemetry = mutableListOf(
            TelemetryItem("Wi-Fi", wifiText, wifiTone),
            TelemetryItem("Network", netText, netTone),
            TelemetryItem("Backend Sync", backendText, backendTone)
        )
        if (s.localNetworkPermissionApplicable) {
            telemetry.add(
                TelemetryItem(
                    "Local Perm",
                    if (s.localNetworkPermissionGranted) "Granted" else "Denied",
                    if (s.localNetworkPermissionGranted) SetupStatusTone.GREEN else SetupStatusTone.RED
                )
            )
        }

        val actionLabel = if (!s.wifiConnected || !s.isDevicePaired) "Configure" else "Recheck"
        val actionType = if (!s.wifiConnected || !s.isDevicePaired) {
            CapabilityActionType.CONFIGURE_WIFI_SYNC
        } else {
            CapabilityActionType.RECHECK_SYNC
        }

        val diagnostic = when {
            !s.anyNetworkConnected ->
                "No Wi-Fi or network connection detected. Records stay saved locally until sync returns."
            !s.wifiConnected ->
                "Internet is available over mobile data, but Wi-Fi is disconnected. Local Wi-Fi sync requires a Wi-Fi connection."
            !localPermOk ->
                "Nearby Wi-Fi devices permission is required on this Android version for local discovery."
            !s.isDevicePaired ->
                "Wi-Fi is connected, but no Windows desktop host is paired yet. Pair in Device Setup."
            !s.backendReachable ->
                s.lastSyncError.ifBlank { "Wi-Fi is connected, but the StrictRecords backend host is currently unreachable." }
            s.lastSyncTime.isNotBlank() ->
                "Sync ready · Last confirmed sync: ${s.lastSyncTime}"
            else -> "Wi-Fi connected and desktop sync ready."
        }

        return SetupCardState(
            capability = PermissionCapability.LOCAL_NETWORK_SYNC,
            title = "Local Network / Wi-Fi Sync",
            isRequired = false,
            explanation = "Checks Wi-Fi availability and desktop backend reachability for two-device synchronization.",
            statusBadge = badge,
            tone = tone,
            telemetry = telemetry,
            primaryActionLabel = actionLabel,
            primaryActionType = actionType,
            diagnosticMessage = diagnostic,
            isMandatoryPrerequisiteMet = true
        )
    }
}
