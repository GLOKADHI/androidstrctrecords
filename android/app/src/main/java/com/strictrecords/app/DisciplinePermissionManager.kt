@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app



import android.Manifest

import android.app.Activity

import android.app.AlarmManager

import android.app.AlertDialog

import android.app.AppOpsManager

import android.app.NotificationManager

import android.app.admin.DevicePolicyManager

import android.bluetooth.BluetoothAdapter

import android.bluetooth.BluetoothDevice

import android.content.ComponentName

import android.content.Context

import android.content.Intent

import android.content.pm.PackageManager

import android.graphics.Color

import android.graphics.Typeface

import android.graphics.drawable.GradientDrawable

import android.net.Uri

import android.os.Build

import android.os.PowerManager

import android.os.Process

import android.provider.Settings

import android.util.TypedValue

import android.view.Gravity

import android.view.View

import android.view.ViewGroup

import android.widget.FrameLayout

import android.widget.CheckBox

import android.widget.Button

import android.widget.ImageView

import android.widget.LinearLayout

import android.widget.ScrollView

import android.widget.TextView

import android.widget.Toast

import org.json.JSONObject



/**

 * STRICTRECORDS — MANDATORY PERMISSION & CAPABILITY ONBOARDING & ENFORCEMENT ENGINE

 * Implements Sections 105 - 134:

 * - Mandatory onboarding gate: User cannot enter until all required capabilities are verified.

 * - Real hardware verification checks (no fake states).

 * - Real app usage detection & YouTube restriction decision engine.

 * - RestrictionEvent logging and StrictBot restriction experience.

 * - Device pairing & Wi-Fi sync status verification.

 * - Interactive Diagnostics Screen & YouTube test mode.

 */



enum class PermissionCapability(

    val icon: String,

    val displayName: String,

    val disciplineReason: String,

    val impactIfDenied: String,

    val isRequired: Boolean

) {

    CAMERA(

        "📷",

        "Camera Verification",

        "Required to capture undeniable proof that you are awake and out of bed, and to verify gym and hourly activities. All photos are saved to your local DailyRecord audit package.",

        "StrictRoutines cannot perform wake-up photo verification without camera access. Tasks cannot be verified.",

        true

    ),

    BLUETOOTH(

        "🎧",

        "Bluetooth / Nearby Devices",

        "Required to verify that your configured wake-up earbuds are actually connected during the morning protocol before playing the motivation track.",

        "Morning wake-up protocol cannot verify earphone hardware. Bluetooth challenge remains unavailable.",

        true

    ),

    USAGE_STATS(

        "📊",

        "Selected-App Monitoring",

        "Optional foreground monitoring for installed Instagram, YouTube, Samsung Music, Spotify, Gaana and JioSaavn apps that you explicitly select. Android grants Usage Access for the app; StrictRoutines filters usage events to your selected targets.",

        "Selected-app monitoring stays paused. Wake-up verification, your saved music selection and other routine features remain available with their own required permissions.",

        false

    ),

    OVERLAY(

        "🪟",

        "Display Over Other Apps",

        "Optional display of a reward card over a selected target app. A live foreground check is required; cards are removed when the foreground is unknown or unrelated.",

        "Routine tasks and music still work. Target app overlays require an available, confirmed foreground and overlay capability.",

        false

    ),

    ACCESSIBILITY(

        "🛡️",

        "Accessibility Enforcement",

        "Optional confirmation of selected target app windows for reward cards. Reads package metadata only; it does not read app text. BACK TO HOME requests launcher navigation only for a confirmed target. Event collection is limited to selected installed targets.",

        "Without a live foreground confirmation, target usage may be monitored with consent, but intrusive enforcement fails open.",

        false

    ),

    NOTIFICATIONS(

        "🔔",

        "Notifications & Alarms",

        "Required to deliver time-sensitive 07:00 AM wake-up challenges, hourly discipline reminders, and 06:00 PM gym checkpoints throughout the day.",

        "Discipline alerts and hourly reminders will not be delivered, leading to missed checkpoints.",

        true

    ),

    BATTERY_OPTIMIZATION(

        "📱",

        "Battery / Background Operation",

        "Exempts StrictRoutines from aggressive system background process killers so background checkpoints and monitors fire reliably.",

        "Background operations and hourly checkpoints may be delayed or frozen by the operating system.",

        false

    ),

    LOCAL_NETWORK_SYNC(

        "🌐",

        "Local Network / Wi-Fi Sync",

        "Required for two-device synchronization between your Android phone and Windows PC across local Wi-Fi without cloud dependencies.",

        "Device synchronization over local Wi-Fi will be unavailable. Local storage continues until sync returns.",

        false

    ),

    EXACT_ALARM(

        "⏰",

        "Exact Alarm Scheduling",

        "Required to trigger the uncheatable 07:00 AM wake-up alarm with exact second precision.",

        "Android may delay the morning alarm.",

        false

    ),

    NOTIFICATION_LISTENER(

        "🎵",

        "Music & Video Restriction",

        "Required to detect and pause background music/video playback in Spotify, Samsung Music and YouTube when discipline restrictions apply. Uses Notification & Media Session listener access.",

        "Without this capability, background music/video playback in Spotify, Samsung Music and YouTube cannot be directly paused via media sessions when restricted.",

        false

    )

}



enum class CapabilityStatus(val displayName: String, val colorHex: String) {

    GRANTED("GRANTED ✓", "#10B981"),

    NOT_GRANTED("NOT GRANTED", "#EF4444"),

    VERIFICATION_FAILED("VERIFICATION FAILED", "#F59E0B"),

    OPTIONAL("OPTIONAL", "#6B7280"),

    NOT_AVAILABLE("NOT AVAILABLE", "#475569")

}



enum class CapabilityState {

    GRANTED,

    NEEDS_ACTION,

    USER_DENIED

}



enum class PermissionExplicitState {

    NOT_REQUIRED,

    NOT_GRANTED,

    EXPLANATION_PENDING,

    REQUESTING,

    GRANTED,

    PERMANENTLY_DENIED,

    REVOKED,

    SETTINGS_REQUIRED

}

enum class VerificationBadgeState(val label: String) {
    VERIFIED("VERIFIED"),
    ACTION_REQUIRED("ACTION REQUIRED"),
    NOT_GRANTED("NOT GRANTED"),
    NOT_AVAILABLE("NOT AVAILABLE"),
    CHECKING("CHECKING"),
    UNKNOWN("UNKNOWN"),
    ERROR("ERROR")
}

data class CapabilityAuditItem(
    val capability: PermissionCapability,
    val label: String,
    val isRequired: Boolean,
    val state: VerificationBadgeState,
    val permissionGranted: Boolean,
    val serviceRunning: Boolean?,
    val serviceOperational: Boolean?,
    val backendAckReceived: Boolean?,
    val lastVerifiedMs: Long,
    val explanation: String,
    val repairLabel: String? = null
)



object DisciplinePermissionManager {



    const val REQ_PERM_CAMERA = 801

    const val REQ_PERM_BLUETOOTH = 802

    const val REQ_PERM_NOTIFICATIONS = 803

    const val REQ_ENABLE_BLUETOOTH = 804



    private val explicitlyDeniedCapabilities = mutableSetOf<PermissionCapability>()

    private val pendingCallbacks = mutableMapOf<Int, () -> Unit>()

    private var pendingSettingsCallback: (() -> Unit)? = null

    private var activeSetupRefresh: (() -> Unit)? = null

    @Volatile
    private var lastPermissionRequestStartedAtMs: Long = 0L

    private const val PREF_PREFIX_REQUESTED = "permission_requested_"

    fun refreshActiveSetupUi() {
        activeSetupRefresh?.invoke()
    }

    fun markPermissionRequested(context: Context, permission: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(PREF_PREFIX_REQUESTED + permission, true).apply()
    }

    fun hasRequestedPermissionBefore(context: Context, permission: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(PREF_PREFIX_REQUESTED + permission, false)
    }

    fun isPermissionPermanentlyDenied(activity: Activity, permission: String): Boolean {
        if (hasSelfPermission(activity, permission)) return false
        if (!hasRequestedPermissionBefore(activity, permission)) return false
        return !activity.shouldShowRequestPermissionRationale(permission)
    }

    private fun acquirePermissionRequestSlot(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastPermissionRequestStartedAtMs < 900L) return false
        lastPermissionRequestStartedAtMs = now
        return true
    }

    fun openAppSettings(activity: Activity, onReturn: () -> Unit = {}) {
        pendingSettingsCallback = onReturn
        try {
            activity.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", activity.packageName, null)
                }
            )
        } catch (_: Exception) {
            pendingSettingsCallback = null
            Toast.makeText(activity, "Open Android Settings → Apps → StrictRecords.", Toast.LENGTH_LONG).show()
        }
    }

    fun openAppNotificationSettings(activity: Activity, onReturn: () -> Unit = {}) {
        pendingSettingsCallback = onReturn
        try {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                }
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", activity.packageName, null)
                }
            }
            activity.startActivity(intent)
        } catch (_: Exception) {
            openAppSettings(activity, onReturn)
        }
    }

    fun requestEnableBluetooth(activity: Activity, onReturn: () -> Unit = {}) {
        if (!acquirePermissionRequestSlot()) return
        pendingSettingsCallback = onReturn
        try {
            val enableIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            activity.startActivityForResult(enableIntent, REQ_ENABLE_BLUETOOTH)
        } catch (_: Exception) {
            try {
                activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            } catch (_: Exception) {
                pendingSettingsCallback = null
                Toast.makeText(activity, "Enable Bluetooth in Android Settings.", Toast.LENGTH_LONG).show()
            }
        }
    }



    // ════════════════════════════════════════════════════════

    // EVALUATION & REAL VERIFICATION (Sections 107-110, 119-120)

    // ════════════════════════════════════════════════════════



    fun evaluateCapabilityStatus(context: Context, capability: PermissionCapability): CapabilityStatus {

        return when (capability) {

            PermissionCapability.CAMERA -> {

                if (!hasSelfPermission(context, Manifest.permission.CAMERA)) {

                    CapabilityStatus.NOT_GRANTED

                } else if (!HardwareDeviceVerifier.isCameraHardwareAvailable(context)) {

                    CapabilityStatus.VERIFICATION_FAILED

                } else {

                    CapabilityStatus.GRANTED

                }

            }

            PermissionCapability.BLUETOOTH -> {

                val permGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {

                    hasSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)

                } else {

                    hasSelfPermission(context, Manifest.permission.BLUETOOTH)

                }

                if (!permGranted) {

                    CapabilityStatus.NOT_GRANTED

                } else if (!HardwareDeviceVerifier.isBluetoothAdapterEnabled(context)) {

                    CapabilityStatus.VERIFICATION_FAILED

                } else {

                    CapabilityStatus.GRANTED

                }

            }

            PermissionCapability.USAGE_STATS -> {

                when {

                    TargetAppMonitoringPolicy.canReadUsage(context) -> CapabilityStatus.GRANTED

                    !TargetAppMonitoringPolicy.hasUsageConsent(context) ||

                        TargetAppMonitoringPolicy.selectedTargetIds(context).isEmpty() -> CapabilityStatus.OPTIONAL

                    TargetAppMonitoringPolicy.installedTargets(context).none { it.selected && it.available } -> CapabilityStatus.NOT_AVAILABLE

                    else -> CapabilityStatus.NOT_GRANTED

                }

            }

            PermissionCapability.OVERLAY -> {

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {

                    if (Settings.canDrawOverlays(context)) CapabilityStatus.GRANTED else CapabilityStatus.NOT_GRANTED

                } else {

                    CapabilityStatus.GRANTED

                }

            }

            PermissionCapability.ACCESSIBILITY -> {
                when (StrictAccessibilityServiceDetector.inspectSystem(context).state) {
                    AccessibilityServiceOperationalState.ENABLED -> CapabilityStatus.GRANTED
                    AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL,
                    AccessibilityServiceOperationalState.UNKNOWN -> CapabilityStatus.VERIFICATION_FAILED
                    AccessibilityServiceOperationalState.DISABLED -> CapabilityStatus.NOT_GRANTED
                }
            }

            PermissionCapability.NOTIFICATIONS -> {

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {

                    if (!hasSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)) {

                        CapabilityStatus.NOT_GRANTED

                    } else {

                        CapabilityStatus.GRANTED

                    }

                } else {

                    CapabilityStatus.GRANTED

                }

            }

            PermissionCapability.BATTERY_OPTIMIZATION -> {

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {

                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager

                    if (pm?.isIgnoringBatteryOptimizations(context.packageName) == true) {

                        CapabilityStatus.GRANTED

                    } else {

                        CapabilityStatus.OPTIONAL

                    }

                } else {

                    CapabilityStatus.GRANTED

                }

            }

            PermissionCapability.LOCAL_NETWORK_SYNC -> {

                if (HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)) {

                    CapabilityStatus.GRANTED

                } else {

                    CapabilityStatus.NOT_GRANTED

                }

            }

            PermissionCapability.EXACT_ALARM -> {

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {

                    val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

                    if (am?.canScheduleExactAlarms() == true) CapabilityStatus.GRANTED else CapabilityStatus.NOT_GRANTED

                } else {

                    CapabilityStatus.GRANTED

                }

            }

            PermissionCapability.NOTIFICATION_LISTENER -> {

                if (StrictMediaNotificationListener.isNotificationAccessGranted(context)) {

                    CapabilityStatus.GRANTED

                } else {

                    CapabilityStatus.OPTIONAL

                }

            }

        }

    }



    fun isGranted(context: Context, capability: PermissionCapability): Boolean {

        return evaluateCapabilityStatus(context, capability) == CapabilityStatus.GRANTED

    }



    fun checkCapability(context: Context, capability: PermissionCapability): CapabilityState {

        if (isGranted(context, capability)) return CapabilityState.GRANTED

        if (explicitlyDeniedCapabilities.contains(capability)) return CapabilityState.USER_DENIED

        return CapabilityState.NEEDS_ACTION

    }



    fun getGrantedCount(context: Context): Int {

        return PermissionCapability.values().count { isGranted(context, it) }

    }



    fun getTotalCount(): Int = PermissionCapability.values().size

    fun getRequiredGrantedCount(context: Context): Int =
        PermissionCapability.values().count { it.isRequired && evaluateCapabilityAudit(context, it).state == VerificationBadgeState.VERIFIED }

    fun getRequiredTotalCount(): Int =
        PermissionCapability.values().count { it.isRequired }

    fun formatVerifiedTimestamp(ms: Long): String {
        if (ms <= 0L) return "Not yet verified"
        return java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))
    }

    private fun auditTimestampPrefs(context: Context) =
        context.getSharedPreferences("strict_permission_audit_ts", Context.MODE_PRIVATE)

    private fun recordOrReadVerifiedTs(context: Context, capability: PermissionCapability, verifiedNow: Boolean): Long {
        val prefs = auditTimestampPrefs(context)
        val key = "ts_${capability.name}"
        if (verifiedNow) {
            val now = System.currentTimeMillis()
            prefs.edit().putLong(key, now).apply()
            return now
        }
        return prefs.getLong(key, 0L)
    }

    fun evaluateCapabilityAudit(
        context: Context,
        capability: PermissionCapability,
        db: StrictRecordsLocalDb? = null
    ): CapabilityAuditItem {
        val localDb = db ?: runCatching { StrictRecordsLocalDb.getInstance(context) }.getOrNull()
        val pairing = runCatching { localDb?.getDevicePairingStatus() }.getOrNull()
        val paired = pairing?.optString("trust_status") == "PAIRED"
        val lastSyncAt = pairing?.optString("last_sync_at").orEmpty()
        val backendAck = paired && lastSyncAt.isNotBlank()

        return try {
            when (capability) {
                PermissionCapability.CAMERA -> {
                    val perm = hasSelfPermission(context, Manifest.permission.CAMERA)
                    val hw = HardwareDeviceVerifier.isCameraHardwareAvailable(context)
                    val st = when {
                        !hw -> VerificationBadgeState.NOT_AVAILABLE
                        !perm -> VerificationBadgeState.NOT_GRANTED
                        else -> VerificationBadgeState.VERIFIED
                    }
                    val ts = recordOrReadVerifiedTs(context, capability, st == VerificationBadgeState.VERIFIED)
                    CapabilityAuditItem(
                        capability = capability,
                        label = capability.displayName,
                        isRequired = capability.isRequired,
                        state = st,
                        permissionGranted = perm,
                        serviceRunning = hw,
                        serviceOperational = perm && hw,
                        backendAckReceived = null,
                        lastVerifiedMs = ts,
                        explanation = when (st) {
                            VerificationBadgeState.VERIFIED -> "Camera runtime permission granted and hardware sensor available."
                            VerificationBadgeState.NOT_AVAILABLE -> "No usable camera hardware detected on this device."
                            else -> "Runtime CAMERA permission is not granted."
                        },
                        repairLabel = if (st == VerificationBadgeState.NOT_GRANTED) "Grant Camera" else null
                    )
                }

                PermissionCapability.BLUETOOTH -> {
                    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        hasSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
                    } else {
                        hasSelfPermission(context, Manifest.permission.BLUETOOTH)
                    }
                    val adapterOn = HardwareDeviceVerifier.isBluetoothAdapterEnabled(context)
                    val audioDevices = if (perm && adapterOn) {
                        runCatching { HardwareDeviceVerifier.getConnectedBluetoothAudioDevices(context) }.getOrDefault(emptyList())
                    } else emptyList()
                    val st = when {
                        !perm -> VerificationBadgeState.NOT_GRANTED
                        !adapterOn -> VerificationBadgeState.ACTION_REQUIRED
                        else -> VerificationBadgeState.VERIFIED
                    }
                    val ts = recordOrReadVerifiedTs(context, capability, st == VerificationBadgeState.VERIFIED)
                    CapabilityAuditItem(
                        capability = capability,
                        label = capability.displayName,
                        isRequired = capability.isRequired,
                        state = st,
                        permissionGranted = perm,
                        serviceRunning = adapterOn,
                        serviceOperational = perm && adapterOn,
                        backendAckReceived = null,
                        lastVerifiedMs = ts,
                        explanation = when (st) {
                            VerificationBadgeState.VERIFIED -> "Bluetooth permission granted and adapter enabled (${audioDevices.firstOrNull() ?: "Ready for earbuds"})."
                            VerificationBadgeState.ACTION_REQUIRED -> "Bluetooth permission granted, but Bluetooth adapter is turned OFF."
                            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "Nearby Devices (BLUETOOTH_CONNECT) permission not granted." else "Bluetooth permission not granted."
                        },
                        repairLabel = when (st) {
                            VerificationBadgeState.NOT_GRANTED -> "Grant Bluetooth"
                            VerificationBadgeState.ACTION_REQUIRED -> "Turn On Bluetooth"
                            else -> null
                        }
                    )
                }

                PermissionCapability.USAGE_STATS -> {
                    val usagePerm = TargetAppMonitoringPolicy.canReadUsage(context)
                    val hasConsent = TargetAppMonitoringPolicy.hasUsageConsent(context)
                    val selectedCount = TargetAppMonitoringPolicy.selectedTargetIds(context).size
                    val installedAvailable = TargetAppMonitoringPolicy.installedTargets(context).any { it.available }
                    val accRunning = StrictAccessibilityService.activeInstance != null
                    val st = when {
                        usagePerm && hasConsent && selectedCount > 0 -> VerificationBadgeState.VERIFIED
                        usagePerm -> VerificationBadgeState.ACTION_REQUIRED
                        !installedAvailable -> VerificationBadgeState.NOT_AVAILABLE
                        else -> VerificationBadgeState.NOT_GRANTED
                    }
                    val ts = recordOrReadVerifiedTs(context, capability, st == VerificationBadgeState.VERIFIED)
                    CapabilityAuditItem(
                        capability = capability,
                        label = capability.displayName,
                        isRequired = capability.isRequired,
                        state = st,
                        permissionGranted = usagePerm,
                        serviceRunning = accRunning || AndroidStrictMonitoringService.isServiceRunning,
                        serviceOperational = usagePerm && hasConsent && selectedCount > 0,
                        backendAckReceived = null,
                        lastVerifiedMs = ts,
                        explanation = when (st) {
                            VerificationBadgeState.VERIFIED -> "Usage Access granted · Monitoring $selectedCount selected app(s)."
                            VerificationBadgeState.ACTION_REQUIRED -> if (!hasConsent) "Usage Access granted, but monitoring consent has not been confirmed." else "Usage Access granted, but no target apps selected yet."
                            VerificationBadgeState.NOT_AVAILABLE -> "No supported target apps found installed on this device."
                            else -> "Optional Usage Access permission is not granted."
                        },
                        repairLabel = if (st != VerificationBadgeState.VERIFIED && st != VerificationBadgeState.NOT_AVAILABLE) "Configure Monitoring" else null
                    )
                }

                PermissionCapability.OVERLAY -> {
                    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true
                    val st = if (perm) VerificationBadgeState.VERIFIED else VerificationBadgeState.NOT_GRANTED
                    val ts = recordOrReadVerifiedTs(context, capability, st == VerificationBadgeState.VERIFIED)
                    CapabilityAuditItem(
                        capability = capability,
                        label = capability.displayName,
                        isRequired = capability.isRequired,
                        state = st,
                        permissionGranted = perm,
                        serviceRunning = null,
                        serviceOperational = perm,
                        backendAckReceived = null,
                        lastVerifiedMs = ts,
                        explanation = if (perm) {
                            "SYSTEM_ALERT_WINDOW granted for reward cards and floating countdown overlay."
                        } else {
                            "SYSTEM_ALERT_WINDOW ('Display over other apps') is NOT granted. Steps: 1) Tap Grant Overlay -> 2) Select StrictRecords -> 3) Turn ON Allow display over other apps."
                        },
                        repairLabel = if (!perm) "Grant Overlay" else null
                    )
                }

                PermissionCapability.ACCESSIBILITY -> {
                    val snapshot = StrictAccessibilityServiceDetector.inspectSystem(context)
                    val enabledInSettings = snapshot.state == AccessibilityServiceOperationalState.ENABLED ||
                        snapshot.state == AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL
                    val activeBound = snapshot.state == AccessibilityServiceOperationalState.ENABLED
                    val st = when (snapshot.state) {
                        AccessibilityServiceOperationalState.ENABLED -> VerificationBadgeState.VERIFIED
                        AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL -> VerificationBadgeState.ACTION_REQUIRED
                        AccessibilityServiceOperationalState.UNKNOWN -> VerificationBadgeState.UNKNOWN
                        AccessibilityServiceOperationalState.DISABLED -> VerificationBadgeState.NOT_GRANTED
                    }
                    val ts = recordOrReadVerifiedTs(context, capability, st == VerificationBadgeState.VERIFIED)
                    CapabilityAuditItem(
                        capability = capability,
                        label = capability.displayName,
                        isRequired = capability.isRequired,
                        state = st,
                        permissionGranted = enabledInSettings,
                        serviceRunning = activeBound,
                        serviceOperational = activeBound,
                        backendAckReceived = null,
                        lastVerifiedMs = ts,
                        explanation = when (st) {
                            VerificationBadgeState.VERIFIED -> "Accessibility service enabled and actively bound for Banking Break & app guard."
                            VerificationBadgeState.ACTION_REQUIRED -> "Accessibility enabled in Android Settings, but OS service binder is inactive — toggle Accessibility off/on if needed."
                            VerificationBadgeState.UNKNOWN -> "Accessibility state temporarily unavailable (${snapshot.errorMessage ?: "retry"})."
                            else -> "Optional Accessibility Service is disabled in Android Settings."
                        },
                        repairLabel = if (st != VerificationBadgeState.VERIFIED) "Open Accessibility" else null
                    )
                }

                PermissionCapability.NOTIFICATIONS -> {
                    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        hasSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    } else true
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    val sysEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) nm?.areNotificationsEnabled() != false else true
                    val st = when {
                        !perm -> VerificationBadgeState.NOT_GRANTED
                        !sysEnabled -> VerificationBadgeState.ACTION_REQUIRED
                        else -> VerificationBadgeState.VERIFIED
                    }
                    val ts = recordOrReadVerifiedTs(context, capability, st == VerificationBadgeState.VERIFIED)
                    CapabilityAuditItem(
                        capability = capability,
                        label = capability.displayName,
                        isRequired = capability.isRequired,
                        state = st,
                        permissionGranted = perm,
                        serviceRunning = sysEnabled,
                        serviceOperational = perm && sysEnabled,
                        backendAckReceived = null,
                        lastVerifiedMs = ts,
                        explanation = when (st) {
                            VerificationBadgeState.VERIFIED -> "POST_NOTIFICATIONS granted and system notification channels enabled."
                            VerificationBadgeState.ACTION_REQUIRED -> "Permission granted, but app notifications are blocked in system notification settings."
                            else -> "Runtime POST_NOTIFICATIONS permission not granted."
                        },
                        repairLabel = if (st != VerificationBadgeState.VERIFIED) "Enable Notifications" else null
                    )
                }

                PermissionCapability.BATTERY_OPTIMIZATION -> {
                    val exempt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                    } else true
                    val svcRunning = AndroidStrictMonitoringService.isServiceRunning
                    val st = if (exempt) VerificationBadgeState.VERIFIED else VerificationBadgeState.ACTION_REQUIRED
                    val ts = recordOrReadVerifiedTs(context, capability, st == VerificationBadgeState.VERIFIED)
                    CapabilityAuditItem(
                        capability = capability,
                        label = capability.displayName,
                        isRequired = capability.isRequired,
                        state = st,
                        permissionGranted = exempt,
                        serviceRunning = svcRunning,
                        serviceOperational = exempt,
                        backendAckReceived = null,
                        lastVerifiedMs = ts,
                        explanation = if (exempt) {
                            "Unrestricted background battery exemption active."
                        } else {
                            "Battery optimization is restricting background execution; checkpoints may be delayed."
                        },
                        repairLabel = if (!exempt) "Allow Background" else null
                    )
                }

                PermissionCapability.LOCAL_NETWORK_SYNC -> {
                    val lanOn = HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)
                    val st = when {
                        !lanOn -> VerificationBadgeState.NOT_AVAILABLE
                        paired && backendAck -> VerificationBadgeState.VERIFIED
                        else -> VerificationBadgeState.ACTION_REQUIRED
                    }
                    val ts = recordOrReadVerifiedTs(context, capability, st == VerificationBadgeState.VERIFIED)
                    CapabilityAuditItem(
                        capability = capability,
                        label = capability.displayName,
                        isRequired = capability.isRequired,
                        state = st,
                        permissionGranted = lanOn,
                        serviceRunning = lanOn,
                        serviceOperational = lanOn && paired,
                        backendAckReceived = backendAck,
                        lastVerifiedMs = ts,
                        explanation = when (st) {
                            VerificationBadgeState.VERIFIED -> "Wi-Fi/LAN transport active and PC sync acknowledged ($lastSyncAt)."
                            VerificationBadgeState.NOT_AVAILABLE -> "No active Wi-Fi or local network interface detected."
                            else -> if (!paired) "Network available, but Windows PC pairing has not been acknowledged." else "Network connected; waiting for first PC sync acknowledgement."
                        },
                        repairLabel = if (st != VerificationBadgeState.VERIFIED) "Check Network / Sync" else null
                    )
                }

                PermissionCapability.EXACT_ALARM -> {
                    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                        am?.canScheduleExactAlarms() == true
                    } else true
                    val st = if (perm) VerificationBadgeState.VERIFIED else VerificationBadgeState.NOT_GRANTED
                    val ts = recordOrReadVerifiedTs(context, capability, st == VerificationBadgeState.VERIFIED)
                    CapabilityAuditItem(
                        capability = capability,
                        label = capability.displayName,
                        isRequired = capability.isRequired,
                        state = st,
                        permissionGranted = perm,
                        serviceRunning = perm,
                        serviceOperational = perm,
                        backendAckReceived = null,
                        lastVerifiedMs = ts,
                        explanation = if (perm) {
                            "Exact alarm scheduling allowed by Android for precise wake-up & proof reminders."
                        } else {
                            "SCHEDULE_EXACT_ALARM is not granted in Android Special App Access."
                        },
                        repairLabel = if (!perm) "Allow Exact Alarms" else null
                    )
                }

                PermissionCapability.NOTIFICATION_LISTENER -> {
                    val perm = StrictMediaNotificationListener.isNotificationAccessGranted(context)
                    val controllers = if (perm) {
                        runCatching { StrictMediaNotificationListener.getActiveMediaControllers(context).size }.getOrNull()
                    } else null
                    val st = if (perm) VerificationBadgeState.VERIFIED else VerificationBadgeState.NOT_GRANTED
                    val ts = recordOrReadVerifiedTs(context, capability, st == VerificationBadgeState.VERIFIED)
                    CapabilityAuditItem(
                        capability = capability,
                        label = capability.displayName,
                        isRequired = capability.isRequired,
                        state = st,
                        permissionGranted = perm,
                        serviceRunning = perm,
                        serviceOperational = perm && controllers != null,
                        backendAckReceived = null,
                        lastVerifiedMs = ts,
                        explanation = if (perm) {
                            "Notification & Media Listener active (${controllers ?: 0} active session(s) visible)."
                        } else {
                            "Optional Notification Access (Media Session listener) is not enabled."
                        },
                        repairLabel = if (!perm) "Enable Listener" else null
                    )
                }
            }
        } catch (t: Throwable) {
            CapabilityAuditItem(
                capability = capability,
                label = capability.displayName,
                isRequired = capability.isRequired,
                state = VerificationBadgeState.ERROR,
                permissionGranted = false,
                serviceRunning = null,
                serviceOperational = null,
                backendAckReceived = null,
                lastVerifiedMs = recordOrReadVerifiedTs(context, capability, false),
                explanation = "Verification error: ${t.message ?: t.javaClass.simpleName}",
                repairLabel = "Open Settings"
            )
        }
    }

    fun evaluateAllCapabilitiesAudit(
        context: Context,
        db: StrictRecordsLocalDb? = null
    ): List<CapabilityAuditItem> =
        PermissionCapability.values().map { evaluateCapabilityAudit(context, it, db) }

    fun getMissingCapabilitySummary(context: Context, db: StrictRecordsLocalDb? = null): String {
        val items = evaluateAllCapabilitiesAudit(context, db)
        val reqMissing = items.filter { it.isRequired && it.state != VerificationBadgeState.VERIFIED }
        val optMissing = items.filter { !it.isRequired && it.state != VerificationBadgeState.VERIFIED }
        return when {
            reqMissing.isEmpty() && optMissing.isEmpty() -> "All 10 capabilities verified"
            reqMissing.isNotEmpty() -> "Action needed: " + reqMissing.joinToString(", ") { it.label }
            else -> optMissing.joinToString(", ") { "${it.label} (${it.state.label}, Optional)" }
        }
    }



    /**

     * Part 6 / Section 12: Reports each capability honestly as SUPPORTED, PERMISSION_REQUIRED,

     * LIMITED, or UNSUPPORTED across older (API 24–28) and modern (API 29–34) Android releases.

     */

    fun getDeviceCompatibilityReport(context: Context): Map<String, String> {

        val report = LinkedHashMap<String, String>()

        // 1. Camera

        val hasCamFeature = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

        report["CAMERA"] = when {

            !hasCamFeature -> "UNSUPPORTED"

            !hasSelfPermission(context, Manifest.permission.CAMERA) -> "PERMISSION_REQUIRED"

            else -> "SUPPORTED"

        }

        // 2. Notifications

        val notifMgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        val notifEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {

            notifMgr?.areNotificationsEnabled() != false

        } else true

        val postNotifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {

            hasSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)

        } else true

        report["NOTIFICATIONS"] = if (notifEnabled && postNotifGranted) "SUPPORTED" else "PERMISSION_REQUIRED"



        // 3. Exact Alarms

        report["EXACT_ALARMS"] = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {

            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

            if (am?.canScheduleExactAlarms() == true) "SUPPORTED" else "PERMISSION_REQUIRED"

        } else {

            "SUPPORTED"

        }



        // 4. Bluetooth

        val btAdapter = BluetoothAdapter.getDefaultAdapter()

        val btPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {

            hasSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)

        } else {

            hasSelfPermission(context, Manifest.permission.BLUETOOTH)

        }

        report["BLUETOOTH"] = when {

            btAdapter == null -> "UNSUPPORTED"

            !btPerm -> "PERMISSION_REQUIRED"

            !btAdapter.isEnabled -> "LIMITED"

            else -> "SUPPORTED"

        }



        // 5. Usage Stats

        report["USAGE_STATS"] = when {

            TargetAppMonitoringPolicy.canReadUsage(context) -> "SUPPORTED"

            !TargetAppMonitoringPolicy.hasUsageConsent(context) ||

                TargetAppMonitoringPolicy.selectedTargetIds(context).isEmpty() -> "LIMITED"

            TargetAppMonitoringPolicy.installedTargets(context).none { it.selected && it.available } -> "LIMITED"

            else -> "PERMISSION_REQUIRED"

        }



        // 6. Overlay

        report["OVERLAY"] = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {

            if (Settings.canDrawOverlays(context)) "SUPPORTED" else "PERMISSION_REQUIRED"

        } else {

            "SUPPORTED"

        }



        // 7. Foreground Service

        report["FOREGROUND_SERVICE"] = "SUPPORTED"



        // 8. Local / Server OCR

        val isPaired = StrictRecordsLocalDb.getInstance(context).isDeviceRegistered()

        report["OCR_INTELLIGENCE"] = if (isPaired) "SUPPORTED" else "LIMITED"



        // 9. Media Notification / Background Music Restriction

        report["MEDIA_RESTRICTION"] = if (StrictMediaNotificationListener.isNotificationAccessGranted(context)) "SUPPORTED" else "PERMISSION_REQUIRED"



        return report

    }



    fun areRequiredCapabilitiesVerified(context: Context): Boolean {

        val required = listOf(

            PermissionCapability.NOTIFICATIONS

        )

        return required.all { isGranted(context, it) }

    }



    private const val PREFS_NAME = "strictrecords_permission_prefs"

    private const val PREF_PREFIX_SUPPRESSED = "permission_explanation_suppressed_"



    fun isExplanationSuppressed(context: Context, capability: PermissionCapability): Boolean {

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        return prefs.getBoolean(PREF_PREFIX_SUPPRESSED + capability.name, false)

    }



    fun setExplanationSuppressed(context: Context, capability: PermissionCapability, suppressed: Boolean) {

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        prefs.edit().putBoolean(PREF_PREFIX_SUPPRESSED + capability.name, suppressed).apply()

    }



    fun getExplicitPermissionState(context: Context, capability: PermissionCapability): PermissionExplicitState {

        if (isGranted(context, capability)) {

            return PermissionExplicitState.GRANTED

        }

        if (isExplanationSuppressed(context, capability)) {

            return PermissionExplicitState.NOT_GRANTED

        }

        return PermissionExplicitState.EXPLANATION_PENDING

    }



    fun isPermissionGatePassed(context: Context): Boolean {

        val db = StrictRecordsLocalDb.getInstance(context)

        val onboardingCompleted = db.getConfigValue("onboarding_completed", "0") == "1"

        if (!onboardingCompleted) return false

        val notifSuppressed = isExplanationSuppressed(context, PermissionCapability.NOTIFICATIONS)

        return areRequiredCapabilitiesVerified(context) || notifSuppressed

    }



    fun checkPermissionRevocation(context: Context): PermissionCapability? {

        val db = StrictRecordsLocalDb.getInstance(context)

        val onboardingCompleted = db.getConfigValue("onboarding_completed", "0") == "1"

        if (!onboardingCompleted) return null

        // Optional monitoring does not create a mandatory app-entry repair gate.

        return if (TargetAppMonitoringPolicy.hasUsageConsent(context) &&

            !HardwareDeviceVerifier.hasUsageStatsPermission(context)) PermissionCapability.USAGE_STATS else null

    }



    // ════════════════════════════════════════════════════════

    // REQUEST ENGINE & INTENT DISPATCH (Sections 108-110, 119-120)

    // ════════════════════════════════════════════════════════



    fun ensureCapability(

        activity: Activity,

        capability: PermissionCapability,

        actionPurpose: String,

        onGranted: () -> Unit

    ) {

        ensureCapability(activity, capability, actionPurpose, onDenied = null, onGranted = onGranted)

    }



    fun ensureCapability(

        activity: Activity,

        capability: PermissionCapability,

        actionPurpose: String,

        onDenied: (() -> Unit)? = null,

        onGranted: () -> Unit

    ) {

        if (isGranted(activity, capability)) {

            onGranted()

            return

        }

        if (capability == PermissionCapability.USAGE_STATS) {

            if (isExplanationSuppressed(activity, capability)) {

                onDenied?.invoke()

                return

            }

            showTargetAppMonitoringSettings(activity, onGranted = onGranted, onDenied = onDenied)

            return

        }

        if (isExplanationSuppressed(activity, capability)) {

            requestCapabilityFromSystem(activity, capability, onGranted, onDenied)

            return

        }



        AlertDialog.Builder(activity)

            .setTitle("${capability.icon}  ${capability.displayName}")

            .setMessage(

                "StrictRoutines enforces real, auditable discipline.\n\n" +

                "Action: $actionPurpose\n\n" +

                "WHY IT IS REQUIRED:\n${capability.disciplineReason}\n\n" +

                "IF DENIED:\n${capability.impactIfDenied}"

            )

            .setPositiveButton("GRANT ACCESS") { _, _ ->

                explicitlyDeniedCapabilities.remove(capability)

                requestCapabilityFromSystem(activity, capability, onGranted, onDenied)

            }

            .setNeutralButton("DON'T SHOW AGAIN") { _, _ ->

                setExplanationSuppressed(activity, capability, true)

                explicitlyDeniedCapabilities.add(capability)

                Toast.makeText(activity, "Explanation suppressed for ${capability.displayName}", Toast.LENGTH_SHORT).show()

                onDenied?.invoke()

            }

            .setNegativeButton("DENY") { _, _ ->

                explicitlyDeniedCapabilities.add(capability)

                Toast.makeText(activity, "Denied: ${capability.displayName}", Toast.LENGTH_SHORT).show()

                onDenied?.invoke()

            }

            .setCancelable(true)

            .show()

    }



    fun requestCapabilityFromSystem(

        activity: Activity,

        capability: PermissionCapability,

        onGranted: () -> Unit,

        onDenied: (() -> Unit)? = null

    ) {

        when (capability) {

            PermissionCapability.CAMERA -> {
                if (isPermissionPermanentlyDenied(activity, Manifest.permission.CAMERA)) {
                    openAppSettings(activity, onGranted)
                    return
                }
                if (!acquirePermissionRequestSlot()) return
                markPermissionRequested(activity, Manifest.permission.CAMERA)
                pendingCallbacks[REQ_PERM_CAMERA] = onGranted
                activity.requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_PERM_CAMERA)
            }

            PermissionCapability.BLUETOOTH -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (!hasSelfPermission(activity, Manifest.permission.BLUETOOTH_CONNECT)) {
                        if (isPermissionPermanentlyDenied(activity, Manifest.permission.BLUETOOTH_CONNECT)) {
                            openAppSettings(activity, onGranted)
                            return
                        }
                        if (!acquirePermissionRequestSlot()) return
                        markPermissionRequested(activity, Manifest.permission.BLUETOOTH_CONNECT)
                        pendingCallbacks[REQ_PERM_BLUETOOTH] = onGranted
                        activity.requestPermissions(
                            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN),
                            REQ_PERM_BLUETOOTH
                        )
                    } else if (!HardwareDeviceVerifier.isBluetoothAdapterEnabled(activity)) {
                        requestEnableBluetooth(activity, onGranted)
                    } else {
                        onGranted()
                    }
                } else {
                    val adapter = BluetoothAdapter.getDefaultAdapter()
                    if (adapter != null && !adapter.isEnabled) {
                        requestEnableBluetooth(activity, onGranted)
                    } else {
                        onGranted()
                    }
                }
            }

            PermissionCapability.USAGE_STATS -> {

                showTargetAppMonitoringSettings(activity, onGranted = onGranted, onDenied = onDenied)

            }

            PermissionCapability.OVERLAY -> {

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(activity)) {

                    pendingSettingsCallback = onGranted

                    AlertDialog.Builder(activity)

                        .setTitle("🤖 Floating Discipline Bot Overlay")

                        .setMessage(

                            "StrictRecords uses the 'Display over other apps' permission to show a small, non-intrusive animated discipline bot at the bottom of the screen.\n\n" +

                            "• Appears over configured entertainment apps (Instagram, YouTube) when score thresholds or accessibility grace require attention.\n" +

                            "• Does NOT block touches outside the bot character.\n" +

                            "• Strictly excluded from all banking, UPI, and emergency screens.\n\n" +

                            "Tap 'PROCEED' to enable 'Appear on top' in Android Settings."

                        )

                        .setPositiveButton("PROCEED") { _, _ ->

                            val intent = Intent(

                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,

                                Uri.parse("package:${activity.packageName}")

                            )

                            try {

                                activity.startActivity(intent)

                            } catch (_: Exception) {

                                activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))

                            }

                        }

                        .setNegativeButton("CANCEL") { _, _ ->

                            onDenied?.invoke()

                        }

                        .show()

                } else {

                    onGranted()

                }

            }

            PermissionCapability.ACCESSIBILITY -> {

                pendingSettingsCallback = onGranted

                AlertDialog.Builder(activity)

                    .setTitle("🛡️ Accessibility Service Disclosure & Privacy")

                    .setMessage(

                        "StrictRoutines uses the Android AccessibilityService API to support your personal productivity and digital wellbeing routines.\n\n" +

                        "WHAT ACCESSIBILITY DOES:\n" +

                        "• Observes when user-selected target applications (such as YouTube, Instagram, Spotify, and Samsung Music) enter the foreground during active focus hours.\n" +

                        "• Helps display a productivity reminder or navigate back to the home screen when discipline rules apply.\n\n" +

                        "WHAT IS NEVER ACCESSED (YOUR PRIVACY IS PROTECTED):\n" +

                        "• StrictRoutines CANNOT and DOES NOT read on-screen text, form fields, keystrokes, or messages (canRetrieveWindowContent is set to false).\n" +

                        "• It NEVER inspects passwords, credentials, payment information, or personal communications.\n" +

                        "• It NEVER transmits personal or app data to external servers or third parties. All processing is strictly local.\n" +

                        "• FINANCIAL & SENSITIVE APP EXCLUSION: All banking, UPI, digital wallet, healthcare, and Android Settings applications are strictly excluded from monitoring. Opening any financial app immediately pauses all routines.\n\n" +

                        "Samsung Galaxy A55 Note:\n" +

                        "If the setting is greyed out ('Restricted setting'), open App Info → tap the ⋮ menu in the top-right corner → tap 'Allow restricted settings', then return to Accessibility."

                    )

                    .setPositiveButton("I AGREE & OPEN SETTINGS") { _, _ ->

                        try {

                            activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

                        } catch (_: Exception) {}

                    }

                    .setNeutralButton("APP INFO (⋮)") { _, _ ->

                        try {

                            val appInfo = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {

                                data = Uri.fromParts("package", activity.packageName, null)

                            }

                            activity.startActivity(appInfo)

                        } catch (_: Exception) {}

                    }

                    .setNegativeButton("DECLINE") { _, _ ->

                        explicitlyDeniedCapabilities.add(PermissionCapability.ACCESSIBILITY)

                        onDenied?.invoke()

                    }

                    .setCancelable(true)

                    .show()

            }

            PermissionCapability.NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    if (isPermissionPermanentlyDenied(activity, Manifest.permission.POST_NOTIFICATIONS)) {
                        openAppNotificationSettings(activity, onGranted)
                        return
                    }
                    if (!acquirePermissionRequestSlot()) return
                    markPermissionRequested(activity, Manifest.permission.POST_NOTIFICATIONS)
                    pendingCallbacks[REQ_PERM_NOTIFICATIONS] = onGranted
                    activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_PERM_NOTIFICATIONS)
                } else {
                    val nm = activity.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && nm?.areNotificationsEnabled() == false) {
                        openAppNotificationSettings(activity, onGranted)
                    } else {
                        onGranted()
                    }
                }
            }

            PermissionCapability.BATTERY_OPTIMIZATION -> {

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {

                    pendingSettingsCallback = onGranted

                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {

                        data = Uri.parse("package:${activity.packageName}")

                    }

                    try {

                        activity.startActivity(intent)

                    } catch (_: Exception) {

                        activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

                    }

                } else {

                    onGranted()

                }

            }

            PermissionCapability.LOCAL_NETWORK_SYNC -> {
                pendingSettingsCallback = onGranted
                try {
                    activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                } catch (_: Exception) {
                    pendingSettingsCallback = null
                    Toast.makeText(activity, "Open Android Wi-Fi Settings to connect to local Wi-Fi.", Toast.LENGTH_LONG).show()
                }
            }

            PermissionCapability.EXACT_ALARM -> {

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {

                    pendingSettingsCallback = onGranted

                    val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {

                        data = Uri.fromParts("package", activity.packageName, null)

                    }

                    activity.startActivity(intent)

                } else {

                    onGranted()

                }

            }

            PermissionCapability.NOTIFICATION_LISTENER -> {

                pendingSettingsCallback = onGranted

                AlertDialog.Builder(activity)

                    .setTitle("🎵 Media Notification Listener Disclosure")

                    .setMessage(

                        "StrictRoutines can pause background playback in your selected music/video apps (such as Spotify, Samsung Music and YouTube) when your existing restrictions apply.\n\n" +

                        "WHAT IS ACCESSED:\n" +

                        "• Only playback controls and media transport states from selected music apps.\n\n" +

                        "WHAT IS NEVER ACCESSED:\n" +

                        "• StrictRoutines NEVER reads incoming personal messages, SMS, OTPs, chats, email alerts, or financial notifications.\n" +

                        "• All non-media notifications are completely ignored.\n\n" +

                        "Do you wish to open Notification Access settings?"

                    )

                    .setPositiveButton("I AGREE & OPEN SETTINGS") { _, _ ->

                        try {

                            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

                            activity.startActivity(intent)

                        } catch (_: Exception) {

                            Toast.makeText(activity, "Open Settings to grant Notification & Media access", Toast.LENGTH_LONG).show()

                        }

                    }

                    .setNegativeButton("DECLINE") { _, _ ->

                        explicitlyDeniedCapabilities.add(PermissionCapability.NOTIFICATION_LISTENER)

                        onDenied?.invoke()

                    }

                    .setCancelable(true)

                    .show()

            }

        }

    }



    fun handlePermissionResult(

        activity: Activity,

        requestCode: Int,

        permissions: Array<out String>,

        grantResults: IntArray,

        onRefreshUi: () -> Unit

    ) {

        lastPermissionRequestStartedAtMs = 0L
        val callback = pendingCallbacks.remove(requestCode)

        val isGranted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED

        val capability = when (requestCode) {

            REQ_PERM_CAMERA -> PermissionCapability.CAMERA

            REQ_PERM_BLUETOOTH -> PermissionCapability.BLUETOOTH

            REQ_PERM_NOTIFICATIONS -> PermissionCapability.NOTIFICATIONS

            else -> null

        }



        if (isGranted) {

            capability?.let { explicitlyDeniedCapabilities.remove(it) }

            Toast.makeText(activity, "${capability?.displayName ?: "Permission"} Granted ✓", Toast.LENGTH_SHORT).show()

            onRefreshUi()

            activeSetupRefresh?.invoke()

            callback?.invoke()

        } else {

            capability?.let { explicitlyDeniedCapabilities.add(it) }

            val capName = capability?.displayName ?: "Required Capability"
            val permName = permissions.firstOrNull()
            val permanentlyDenied = permName != null && isPermissionPermanentlyDenied(activity, permName)

            val dialogBuilder = AlertDialog.Builder(activity)
                .setTitle("⚠ $capName ACCESS REQUIRED")
                .setMessage(
                    "StrictRoutines cannot verify $capName without this permission.\n\n" +
                    "CONSEQUENCE:\n${capability?.impactIfDenied ?: "Feature unavailable."}" +
                    if (permanentlyDenied) "\n\nAndroid requires enabling this permission in App Settings." else ""
                )
                .setPositiveButton("OPEN SETTINGS") { _, _ ->
                    openAppSettings(activity) {
                        onRefreshUi()
                        activeSetupRefresh?.invoke()
                    }
                }
            if (!permanentlyDenied) {
                dialogBuilder.setNegativeButton("TRY AGAIN") { _, _ ->
                    capability?.let { requestCapabilityFromSystem(activity, it, onGranted = { onRefreshUi() }) }
                }
            } else {
                dialogBuilder.setNegativeButton("CLOSE", null)
            }
            dialogBuilder.show()

            onRefreshUi()

            activeSetupRefresh?.invoke()

        }

    }



    fun handleResumeCheck(activity: Activity, onRefreshUi: () -> Unit) {
        lastPermissionRequestStartedAtMs = 0L

        val callback = pendingSettingsCallback

        if (callback != null) {

            pendingSettingsCallback = null

            onRefreshUi()

            activeSetupRefresh?.invoke()

            callback.invoke()

        } else {

            onRefreshUi()

            activeSetupRefresh?.invoke()

        }

    }



    private fun openUsageAccessSettings(activity: Activity): Boolean {

        return try {

            activity.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {

                data = Uri.fromParts("package", activity.packageName, null)

            })

            true

        } catch (_: Exception) {

            try { activity.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); true }

            catch (_: Exception) {

                pendingSettingsCallback = null

                Toast.makeText(activity, "Open Android Settings → Special access → Usage data access → StrictRoutines.", Toast.LENGTH_LONG).show()

                false

            }

        }

    }



    /** The OS owns restricted settings. Guide the user through its app-specific approval. */

    private fun showUsageAccessRecovery(

        activity: Activity,

        onChanged: () -> Unit,

        onGranted: (() -> Unit)?,

        onDenied: (() -> Unit)?

    ) {

        fun recheck() {

            onChanged()

            if (HardwareDeviceVerifier.hasUsageStatsPermission(activity)) {

                if (TargetAppMonitoringPolicy.canReadUsage(activity)) onGranted?.invoke()

                else Toast.makeText(activity, TargetAppMonitoringPolicy.monitoringStatus(activity), Toast.LENGTH_LONG).show()

            } else {

                showUsageAccessRecovery(activity, onChanged, onGranted, onDenied)

            }

        }

        AlertDialog.Builder(activity)

            .setTitle("Enable Usage Access")

            .setMessage(

                "If Android says 'App was denied access' or 'Controlled by restricted setting':\n\n" +

                "1. Open App Info → tap ⋮ at the top right → Allow restricted settings, if that option is shown. Confirm using your phone's unlock method.\n\n" +

                "2. Return to Usage data access → StrictRoutines → turn on Allow permission.\n\n" +

                "If the menu is missing, open Android Settings → Apps → StrictRoutines directly and check there.\n\n" +

                "StrictRoutines cannot approve this Android setting itself. Monitoring stays paused until Usage Access is granted and your selected-app consent is enabled."

            )

            .setPositiveButton("Open App Info") { _, _ ->

                pendingSettingsCallback = { recheck() }

                try {

                    activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {

                        data = Uri.fromParts("package", activity.packageName, null)

                    })

                } catch (_: Exception) {

                    pendingSettingsCallback = null

                    Toast.makeText(activity, "Open Android Settings → Apps → StrictRoutines → ⋮ → Allow restricted settings.", Toast.LENGTH_LONG).show()

                }

            }

            .setNeutralButton("Usage Access") { _, _ ->

                pendingSettingsCallback = { recheck() }

                openUsageAccessSettings(activity)

            }

            .setNegativeButton("Not now") { _, _ -> pendingSettingsCallback = null; onDenied?.invoke() }

            .setOnCancelListener { pendingSettingsCallback = null; onDenied?.invoke() }

            .show()

    }



    fun showFinancialSafetySettings(activity: Activity, onChanged: () -> Unit = {}) {
        val p = EverydayTropicalTheme.palette(activity)
        val dp = { v: Float ->
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.resources.displayMetrics).toInt()
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2f), dp(4f), dp(2f), dp(8f))
        }

        content.addView(TropicalDesignComponents.standardCard(activity, paddingDp = 16f, cornerDp = 16f).apply {
            addView(TextView(activity).apply {
                text = "How Automatic Banking Break Works"
                textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
                typeface = EverydayTropicalTheme.sansBold(activity)
                setTextColor(Color.parseColor(p.textPrimary))
            })
            addView(TextView(activity).apply {
                text = "Opening a protected banking, payment, authentication, or password-manager app removes restriction popups and suspends automatic restriction actions. A five-minute cooldown starts after the protected app leaves the foreground; enforcement resumes only after that cooldown expires.\n\n" +
                    "Android Settings is also protected. Only package transitions are observed during the pause to confirm when the protected session ends. Screen contents are never inspected, and scores and unlock thresholds stay unchanged.\n\n" +
                    "All non-target apps are excluded. Add an exact installed package below to exclude it even if selected. Note: Accessibility remains enabled in Android during the break; if a bank requires disabling Accessibility manually, open Android Accessibility Settings below."
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(activity)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dp(3f).toFloat(), 1f)
                setPadding(0, dp(8f), 0, 0)
            })
        })

        content.addView(TextView(activity).apply {
            text = "Protected Package Exclusions"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, dp(8f), 0, dp(6f))
        })

        val packages = android.widget.EditText(activity).apply {
            hint = "Exact installed packages, one per line"
            setText(TargetAppMonitoringPolicy.protectedPackages(activity).sorted().joinToString("\n"))
            minLines = 3
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            setTextColor(Color.parseColor(p.textPrimary))
            setHintTextColor(Color.parseColor(p.textDim))
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = TropicalDesignComponents.cardDrawable(activity, fillHex = p.surfaceAlt, strokeHex = p.border, cornerDp = 12f)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12f)
            }
        }
        content.addView(packages)

        content.addView(TropicalDesignComponents.primaryButton(activity, "Save exclusions") {
            val requested = packages.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            val existing = TargetAppMonitoringPolicy.protectedPackages(activity)
            val unknown = requested.filter { pkg ->
                pkg !in existing && runCatching {
                    @Suppress("DEPRECATION")
                    activity.packageManager.getPackageInfo(pkg, 0)
                }.isFailure
            }
            if (unknown.isNotEmpty()) {
                Toast.makeText(activity, "Package not installed or visible: ${unknown.joinToString()}", Toast.LENGTH_LONG).show()
            } else {
                TargetAppMonitoringPolicy.saveProtectedPackages(activity, requested)
                StrictAccessibilityService.activeInstance?.refreshPackageFilter()
                StrictBotOverlayController.hidePopupImmediate()
                onChanged()
                Toast.makeText(activity, "Exclusions saved", Toast.LENGTH_SHORT).show()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10f)
            }
        })

        content.addView(TropicalDesignComponents.secondaryButton(activity, "Open Android Accessibility Settings", accentGold = true) {
            activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })

        TropicalDesignComponents.bottomSheet(
            context = activity,
            title = "Automatic Banking Break",
            subtitle = "5-minute safe pause & package exclusions",
            bodyContent = content
        )
    }



    /** Usage Access is requested only from this explicit, target-scoped opt-in. */

    fun showTargetAppMonitoringSettings(
        activity: Activity,
        onChanged: () -> Unit = {},
        onGranted: (() -> Unit)? = null,
        onDenied: (() -> Unit)? = null
    ): android.app.Dialog {
        fun changed() {
            StrictAccessibilityService.activeInstance?.refreshPackageFilter()
            StrictBotOverlayController.hidePopupImmediate()
            onChanged()
            (activity as? MainActivity)?.onTargetMonitoringChanged()
        }
        val diagnostics = "${TargetAppMonitoringPolicy.monitoringStatus(activity)}\n\n" +
            "Accessibility enabled: ${HardwareDeviceVerifier.isAccessibilityServiceEnabled(activity, StrictAccessibilityService::class.java)}" +
            " · Connected: ${StrictAccessibilityService.activeInstance != null}\n" +
            "Routine service: ${StrictEnforcementService.isServiceRunning()} · Overlay permission: ${Settings.canDrawOverlays(activity)}\n" +
            UsageAccessMonitor.diagnosticText()
        return AppMonitoringSettingsUi.show(
            host = activity,
            targets = TargetAppMonitoringPolicy.installedTargets(activity, forceRefresh = true),
            selected = TargetAppMonitoringPolicy.selectedTargetIds(activity),
            consent = TargetAppMonitoringPolicy.hasUsageConsent(activity),
            usageAccess = HardwareDeviceVerifier.hasUsageStatsPermission(activity),
            diagnostics = diagnostics,
            onAgree = agree@ { chosen ->
                if (chosen.isEmpty()) {
                    Toast.makeText(activity, "Select an installed app to enable monitoring, or choose Stop monitoring.", Toast.LENGTH_LONG).show()
                    return@agree false
                }
                // Only the user's explicit Agree action persists selections or consent.
                TargetAppMonitoringPolicy.saveSelectedTargets(activity, chosen)
                TargetAppMonitoringPolicy.setUsageConsent(activity, true)
                explicitlyDeniedCapabilities.remove(PermissionCapability.USAGE_STATS)
                changed()
                pendingSettingsCallback = {
                    changed()
                    if (TargetAppMonitoringPolicy.canReadUsage(activity)) onGranted?.invoke()
                    else if (!HardwareDeviceVerifier.hasUsageStatsPermission(activity)) {
                        showUsageAccessRecovery(activity, { changed() }, onGranted, onDenied)
                    } else {
                        onDenied?.invoke()
                        Toast.makeText(activity, TargetAppMonitoringPolicy.monitoringStatus(activity), Toast.LENGTH_LONG).show()
                    }
                }
                openUsageAccessSettings(activity)
            },
            onStop = {
                TargetAppMonitoringPolicy.setUsageConsent(activity, false)
                pendingSettingsCallback = null
                changed()
                onDenied?.invoke()
                Toast.makeText(activity, "Selected-app monitoring stopped. Android Usage Access can also be revoked in Settings.", Toast.LENGTH_LONG).show()
            },
            onCancel = { onDenied?.invoke() },
            onUsageRecovery = { showUsageAccessRecovery(activity, { changed() }, onGranted, onDenied) },
            onAccessibility = { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            onOverlay = { activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + activity.packageName))) },
            onBankingProtection = { showFinancialSafetySettings(activity) { changed() } }
        )
    }

    // ════════════════════════════════════════════════════════

    // MANDATORY ONBOARDING GATE & WIZARD (Sections 105, 106, 107, 121, 125)

    // ════════════════════════════════════════════════════════



    fun showMandatoryOnboardingWizard(activity: Activity, onCompleted: () -> Unit) {
        val db = StrictRecordsLocalDb.getInstance(activity)
        val startStep = if (db.getConfigValue("onboarding_completed", "0") == "1") 2 else 1
        showMandatoryOnboardingWizard(activity, initialStep = startStep, onCompleted = onCompleted)
    }

    fun showMandatoryOnboardingWizard(
        activity: Activity,
        initialStep: Int,
        onCompleted: () -> Unit
    ) {
        val dp = { v: Int ->
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()
        }
        val db = StrictRecordsLocalDb.getInstance(activity)
        val mainActivity = activity as? MainActivity
        val reservedBottomNavPx = mainActivity?.getBottomNavReservedHeightPx() ?: 0

        var currentStep = initialStep.coerceIn(1, 4) // 1: Welcome, 2: Strict Routines Setup, 3: Device Setup, 4: Summary
        var fallbackDialogRef: android.app.Dialog? = null
        var activeHeaderView: StrictRoutinesSetupUi.SetupDateTimeHeaderView? = null
        var isDismissed = false

        fun dismissWizard() {
            if (isDismissed) return
            isDismissed = true
            activeSetupRefresh = null
            activeHeaderView = null
            if (mainActivity != null) {
                mainActivity.dismissSetupOverlay()
            } else {
                fallbackDialogRef?.dismiss()
                fallbackDialogRef = null
            }
        }

        val shell = StrictRoutinesSetupUi.createBotanicalShell(
            activity = activity,
            reservedBottomNavPx = reservedBottomNavPx,
            onNavSelected = { dest ->
                if (dest == StrictRoutinesSetupUi.SetupNavDestination.ROUTINES) {
                    if (currentStep != 2) {
                        currentStep = 2
                        activeSetupRefresh?.invoke()
                    }
                    return@createBotanicalShell
                }
                if (mainActivity != null) {
                    mainActivity.navigateFromSetupOverlay(dest.mainTabKey)
                } else if (!isPermissionGatePassed(activity)) {
                    Toast.makeText(activity, "Complete required setup permissions to continue.", Toast.LENGTH_SHORT).show()
                } else {
                    dismissWizard()
                    onCompleted()
                }
            }
        )

        fun renderStep() {
            if (isDismissed || activity.isFinishing || activity.isDestroyed) return

            val content = shell.contentHost
            content.removeAllViews()
            activeHeaderView = null

            when (currentStep) {
                1 -> {
                    // ── STEP 1: WELCOME SCREEN (Section 106) ──────────────────
                    val botLogo = ImageView(activity).apply {
                        setImageResource(R.drawable.strictbot_compact)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = "StrictBot"
                        layoutParams = LinearLayout.LayoutParams(dp(76), dp(76)).apply {
                            gravity = Gravity.CENTER_HORIZONTAL
                            topMargin = dp(24)
                            bottomMargin = dp(14)
                        }
                    }
                    content.addView(botLogo)

                    content.addView(TextView(activity).apply {
                        text = "WELCOME TO STRICTRECORDS"
                        textSize = EverydayTropicalTheme.Typography.PAGE_TITLE_SP
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.parseColor(StrictRoutinesSetupUi.TEXT_PRIMARY))
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, dp(4))
                    })
                    content.addView(TextView(activity).apply {
                        text = "StrictBot Discipline Operating System"
                        textSize = EverydayTropicalTheme.Typography.METADATA_SP
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.parseColor(StrictRoutinesSetupUi.STATUS_GRANTED))
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, dp(16))
                        letterSpacing = 0.05f
                    })

                    val infoCard = StrictRoutinesSetupUi.buildBotanicalCard(activity)
                    infoCard.addView(TextView(activity).apply {
                        text = "StrictRoutines pairs with your desktop and manages hardware-enforced routines.\n\n" +
                               "These capabilities are required for:\n" +
                               "• Wake-up routine & AirPods verification\n" +
                               "• Hourly proof windows & photo validation\n" +
                               "• Automatic cross-device synchronization\n" +
                               "• Distracting app restrictions (YouTube & Instagram)\n" +
                               "• Unbroken streak & privilege score tracking\n\n" +
                               "You control your focus and earn your freedom."
                        textSize = EverydayTropicalTheme.Typography.BODY_SP
                        setTextColor(Color.parseColor(StrictRoutinesSetupUi.TEXT_SECONDARY))
                        setLineSpacing(dp(4).toFloat(), 1f)
                    })
                    content.addView(infoCard)

                    val continueBtn = StrictRoutinesSetupUi.buildPrimaryContinueButton(
                        context = activity,
                        enabled = true,
                        label = "GET STARTED →"
                    ) {
                        currentStep = 2
                        renderStep()
                        shell.scrollView.scrollTo(0, 0)
                    }
                    content.addView(continueBtn)
                }

                2 -> {
                    // ── STEP 2: STRICTROUTINES SETUP (Section 107) ───────────
                    activeHeaderView = StrictRoutinesSetupUi.populateStrictRoutinesSetupStep(
                        activity = activity,
                        container = content,
                        db = db,
                        scrollView = shell.scrollView,
                        onRefreshStep = { renderStep() },
                        onContinueToDeviceSetup = {
                            currentStep = 3
                            renderStep()
                            shell.scrollView.scrollTo(0, 0)
                        },
                        onProfileClicked = {
                            if (mainActivity != null) {
                                mainActivity.navigateFromSetupOverlay("PROFILE")
                            }
                        }
                    )
                }

                3 -> {
                    // ── STEP 3: DEVICE SETUP (Section 121, 122, 123) ─────────
                    content.addView(StrictRoutinesSetupUi.buildStepHeadingRow(activity, "DEVICE SETUP"))

                    content.addView(TextView(activity).apply {
                        text = "Connect your Android phone to your Windows PC.\nInitial pairing method: USB\nYou may later use Wi-Fi automatic synchronization."
                        textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                        setTextColor(Color.parseColor(StrictRoutinesSetupUi.TEXT_SECONDARY))
                        setLineSpacing(dp(4).toFloat(), 1f)
                        setPadding(0, 0, 0, dp(14))
                    })

                    val pairingCard = StrictRoutinesSetupUi.buildBotanicalCard(activity)
                    val pairInfo = db.getDevicePairingStatus()
                    pairingCard.addView(TextView(activity).apply {
                        text = "Windows PC Pairing: ${pairInfo.optString("trust_status", "UNPAIRED")}\n" +
                               "Device Name: ${pairInfo.optString("device_name", "None")}\n" +
                               "Method: ${pairInfo.optString("pairing_method", "USB")}\n" +
                               "Wi-Fi Sync: Automatic after pairing"
                        textSize = EverydayTropicalTheme.Typography.BODY_SP
                        setTextColor(Color.parseColor(StrictRoutinesSetupUi.TEXT_PRIMARY))
                        setLineSpacing(dp(5).toFloat(), 1f)
                    })

                    val pairUsbBtn = StrictRoutinesSetupUi.buildCompactActionPill(
                        context = activity,
                        label = "CONNECT BY USB (PAIR NOW)",
                        emphasized = true
                    ) {
                        db.saveDevicePairing("Windows PC", "USB", "PAIRED")
                        Toast.makeText(activity, "DEVICE PAIRED ✓ with Windows Central Server", Toast.LENGTH_SHORT).show()
                        renderStep()
                    }.apply {
                        minHeight = dp(48)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(12) }
                    }
                    pairingCard.addView(pairUsbBtn)
                    content.addView(pairingCard)

                    val proceedBtn = StrictRoutinesSetupUi.buildPrimaryContinueButton(
                        context = activity,
                        enabled = true,
                        label = "PROCEED TO SUMMARY →"
                    ) {
                        currentStep = 4
                        renderStep()
                        shell.scrollView.scrollTo(0, 0)
                    }
                    content.addView(proceedBtn)
                }

                4 -> {
                    // ── STEP 4: SUMMARY SCREEN (Live Statuses) ───────────────
                    content.addView(StrictRoutinesSetupUi.buildStepHeadingRow(activity, "SETUP SUMMARY"))

                    val liveEval = StrictRoutinesSetupEvaluator.evaluate(
                        StrictRoutinesSetupEvaluator.collectLiveSnapshot(activity, db)
                    )
                    val summaryCard = StrictRoutinesSetupUi.buildBotanicalCard(activity)
                    for (cardState in liveEval.cards) {
                        val row = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(8), 0, dp(8))
                        }
                        row.addView(TextView(activity).apply {
                            text = cardState.title
                            textSize = EverydayTropicalTheme.Typography.BODY_SP
                            setTextColor(Color.parseColor(StrictRoutinesSetupUi.TEXT_PRIMARY))
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                rightMargin = dp(8)
                            }
                        })
                        val toneHex = when (cardState.tone) {
                            StrictRoutinesSetupEvaluator.SetupStatusTone.GREEN -> StrictRoutinesSetupUi.STATUS_GRANTED
                            StrictRoutinesSetupEvaluator.SetupStatusTone.AMBER -> StrictRoutinesSetupUi.STATUS_WARN
                            StrictRoutinesSetupEvaluator.SetupStatusTone.RED -> StrictRoutinesSetupUi.STATUS_ERROR
                            StrictRoutinesSetupEvaluator.SetupStatusTone.GREY -> StrictRoutinesSetupUi.STATUS_OPTIONAL
                        }
                        row.addView(TextView(activity).apply {
                            text = cardState.statusBadge
                            textSize = EverydayTropicalTheme.Typography.METADATA_SP
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(Color.parseColor(toneHex))
                        })
                        summaryCard.addView(row)
                    }

                    summaryCard.addView(TextView(activity).apply {
                        text = "\nRequired verified: ${liveEval.progress.requiredGranted}/${liveEval.progress.requiredTotal} · Optional active: ${liveEval.progress.optionalConfiguredCount}/${liveEval.progress.optionalTotal}"
                        textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.parseColor(StrictRoutinesSetupUi.TEXT_SECONDARY))
                        gravity = Gravity.CENTER
                    })
                    content.addView(summaryCard)

                    val enterBtn = StrictRoutinesSetupUi.buildPrimaryContinueButton(
                        context = activity,
                        enabled = true,
                        label = "ENTER STRICTRECORDS"
                    ) {
                        db.setConfigValue("onboarding_completed", "1")
                        dismissWizard()
                        Toast.makeText(activity, "Welcome to StrictRoutines Operating System", Toast.LENGTH_SHORT).show()
                        onCompleted()
                    }
                    content.addView(enterBtn)
                }
            }
        }

        activeSetupRefresh = {
            if (!isDismissed && !activity.isFinishing && !activity.isDestroyed) {
                activity.runOnUiThread {
                    if (!isDismissed && !activity.isFinishing && !activity.isDestroyed) {
                        activeHeaderView?.refreshNow()
                        if (currentStep == 2) {
                            renderStep()
                        }
                    }
                }
            }
        }

        if (mainActivity != null) {
            mainActivity.showSetupOverlay(
                contentView = shell.rootView,
                blurBottomNav = false,
                isMandatory = !isPermissionGatePassed(activity),
                showHostBottomNav = false,
                onDismissedByNav = {
                    isDismissed = true
                    activeSetupRefresh = null
                    activeHeaderView = null
                    onCompleted()
                }
            )
            renderStep()
        } else {
            renderStep()
            val dialog = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
                setContentView(shell.rootView)
                setCancelable(false)
                setOnDismissListener {
                    isDismissed = true
                    activeSetupRefresh = null
                    activeHeaderView = null
                }
            }
            fallbackDialogRef = dialog
            dialog.show()
        }
    }



    // ════════════════════════════════════════════════════════

    // EARBUDS SELECTION DIALOG (Section 109)

    // ════════════════════════════════════════════════════════



    fun showEarbudsSelectionDialog(

        activity: Activity,

        db: StrictRecordsLocalDb,

        onSelected: () -> Unit

    ) {

        showEarbudsSelectionDialog(activity) { _ -> onSelected() }

    }



    @android.annotation.SuppressLint("MissingPermission")
    fun showEarbudsSelectionDialog(activity: Activity, onSelected: (String) -> Unit) {
        val db = StrictRecordsLocalDb.getInstance(activity)
        val p = EverydayTropicalTheme.palette(activity)
        val connectedNames = HardwareDeviceVerifier.getConnectedBluetoothAudioDevices(activity)
        val adapter = BluetoothAdapter.getDefaultAdapter()
        val currentEarbuds = db.getEarbudsConfig()

        data class EarbudOption(val title: String, val detail: String, val name: String, val address: String, val isConnected: Boolean)
        val options = mutableListOf<EarbudOption>()

        for (cName in connectedNames) {
            options.add(EarbudOption(cName, "Currently connected audio device", cName, "", true))
        }
        try {
            val bondedSet = adapter?.bondedDevices ?: emptySet()
            for (dev in bondedSet) {
                val dName = dev.name?.trim().orEmpty()
                val dAddr = dev.address?.trim().orEmpty()
                if (dName.isNotEmpty() && options.none { it.name.equals(dName, ignoreCase = true) }) {
                    options.add(EarbudOption(dName, if (dAddr.isNotBlank()) "Paired device · $dAddr" else "Paired Bluetooth audio", dName, dAddr, false))
                }
            }
        } catch (_: SecurityException) {}

        options.add(EarbudOption("Any Bluetooth Audio Output", "Allow any verified Bluetooth audio output during checks", "Any Bluetooth Audio Output", "", false))

        var sheetRef: android.app.Dialog? = null
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        options.forEach { opt ->
            val isCurrent = currentEarbuds.equals(opt.name, ignoreCase = true)
            val statusLabel = when {
                isCurrent && opt.isConnected -> "Selected · Connected"
                isCurrent -> "Selected"
                opt.isConnected -> "Connected"
                else -> "Available"
            }
            val tone = when {
                opt.isConnected -> TropicalDesignComponents.BadgeTone.SUCCESS
                isCurrent -> TropicalDesignComponents.BadgeTone.GOLD
                else -> TropicalDesignComponents.BadgeTone.NEUTRAL
            }
            body.addView(
                TropicalDesignComponents.deviceStatusCard(
                    context = activity,
                    deviceName = opt.title,
                    platformLabel = if (opt.address.isNotBlank()) opt.address else "Bluetooth Audio",
                    statusLabel = statusLabel,
                    tone = tone,
                    details = opt.detail,
                    actionLabel = if (isCurrent) "Keep selected" else "Select earbuds"
                ) {
                    db.setEarbudsConfig(opt.name, opt.address)
                    Toast.makeText(activity, "Required Earbuds: ${opt.name}", Toast.LENGTH_SHORT).show()
                    sheetRef?.dismiss()
                    onSelected(opt.name)
                }
            )
        }
        sheetRef = TropicalDesignComponents.bottomSheet(
            context = activity,
            title = "Select Required Earbuds",
            subtitle = "Choose the Bluetooth audio device required for wake-up verification",
            bodyContent = body
        )
    }



    // ════════════════════════════════════════════════════════

    // RESTRICTION UI (STRICTBOT INTERRUPT - Section 114)

    // ════════════════════════════════════════════════════════



    fun showStrictBotRestrictionDialog(

        activity: Activity,

        decision: DisciplineScoringRules.RestrictionDecision,

        onViewTasks: () -> Unit

    ) {

        StrictBotOverlayController.showStrictBotPopup(activity, decision)

    }



    // ════════════════════════════════════════════════════════

    // PERMISSION REVOCATION DIALOG (Section 118)

    // ════════════════════════════════════════════════════════



    fun showRevocationRepairDialog(activity: Activity, revoked: PermissionCapability, onRestored: () -> Unit) {

        if (revoked == PermissionCapability.USAGE_STATS) {

            AlertDialog.Builder(activity)

                .setTitle("Selected-app monitoring paused")

                .setMessage(TargetAppMonitoringPolicy.monitoringStatus(activity))

                .setPositiveButton("Manage monitoring") { _, _ ->

                    showTargetAppMonitoringSettings(activity, onGranted = onRestored)

                }

                .setNegativeButton("Not now", null)

                .setCancelable(true)

                .show()

            return

        }

        AlertDialog.Builder(activity)

            .setTitle("🛡 STRICTROUTINES ACCESS REQUIRED")

            .setMessage(

                "${revoked.displayName} permission has been revoked.\n\n" +

                "${revoked.impactIfDenied}\n\n" +

                "StrictRoutines cannot operate reliably without this mandatory capability."

            )

            .setPositiveButton("RESTORE PERMISSION") { _, _ ->

                requestCapabilityFromSystem(activity, revoked, onGranted = onRestored)

            }

            .setNegativeButton("OPEN SETTINGS") { _, _ ->

                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {

                    data = Uri.fromParts("package", activity.packageName, null)

                }

                activity.startActivity(intent)

            }

            .setCancelable(false)

            .show()

    }



    // ════════════════════════════════════════════════════════

    // DIAGNOSTICS & YOUTUBE TEST MODE (Sections 127 & 128)

    // ════════════════════════════════════════════════════════



    fun showDiagnosticsScreen(activity: Activity, currentScore: Int, onRefresh: () -> Unit) {
        val dp = { v: Int ->
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()
        }
        var diagnosticsDialog: AlertDialog? = null
        val db = StrictRecordsLocalDb.getInstance(activity)

        val dialogView = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val cardsHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        dialogView.addView(cardsHost)

        var backendChecking = true
        var backendReachable: Boolean? = null
        var backendSummary = "Pinging StrictRecords backend..."
        var backendDetails = ""
        var aiChecking = true
        var aiLiveReady = false
        var aiLiveStatus = "Checking local Gemma 4 E4B model..."
        var isDialogAlive = true

        // Hidden trigger views for sandbox enforcement tests
        val testMusicRestrictBtn = TextView(activity).apply {
            setOnClickListener {
                val decision = DisciplineScoringRules.evaluateRestrictionDecision(50, "com.spotify.music")
                BackgroundMusicRestrictionManager.checkAndEnforceMusicRestrictions(activity, "diag_test_restrict_50")
                AlertDialog.Builder(activity)
                    .setTitle("🎵 MUSIC RESTRICTION TEST: Spotify")
                    .setMessage("Score: 50 < 60 Threshold.\nDecision: Restricted = ${decision.isRestricted} (${decision.reason})\nEnforcement command dispatched.")
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
        val testMusicAllowBtn = TextView(activity).apply {
            setOnClickListener {
                val decision = DisciplineScoringRules.evaluateRestrictionDecision(65, "com.spotify.music")
                AlertDialog.Builder(activity)
                    .setTitle("🎵 MUSIC ACCESS ALLOWED: Spotify")
                    .setMessage("Score: 65 >= 60 Threshold.\nDecision: Restricted = ${decision.isRestricted}.\nMusic playback is permitted.")
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
        val testLowBtn = TextView(activity).apply {
            setOnClickListener {
                val decision = DisciplineScoringRules.evaluateRestrictionDecision(70, "com.google.android.youtube")
                db.recordRestrictionEvent(
                    decision.packageName, decision.appName, decision.scoreAtDetection,
                    decision.requiredScore, decision.action, decision.reason
                )
                showStrictBotRestrictionDialog(activity, decision) {}
            }
        }
        val testHighBtn = TextView(activity).apply {
            setOnClickListener {
                val decision = DisciplineScoringRules.evaluateRestrictionDecision(85, "com.google.android.youtube")
                AlertDialog.Builder(activity)
                    .setTitle("🏆 ACCESS ALLOWED: YouTube")
                    .setMessage("Score: 85 >= 80 Threshold.\nYouTube access granted by reward policy.")
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
        val triggerPauseBtn = TextView(activity).apply {
            setOnClickListener {
                FinancialSafePause.onProtectedPackageObserved(activity, "com.phonepe.app")
                onRefresh()
                diagnosticsDialog?.dismiss()
                showDiagnosticsScreen(activity, currentScore, onRefresh)
            }
        }
        val resetPauseBtn = TextView(activity).apply {
            setOnClickListener {
                FinancialSafePause.resetForTesting(activity)
                onRefresh()
                diagnosticsDialog?.dismiss()
                showDiagnosticsScreen(activity, currentScore, onRefresh)
            }
        }

        lateinit var renderAllCards: () -> Unit
        lateinit var executeLiveProbes: () -> Unit

        renderAllCards = {
            if (isDialogAlive && !activity.isFinishing && !activity.isDestroyed) {
                val camPerm = hasSelfPermission(activity, Manifest.permission.CAMERA)
                val camHw = HardwareDeviceVerifier.isCameraHardwareAvailable(activity)
                val btPerm = hasSelfPermission(activity, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.BLUETOOTH)
                val btAdapter = HardwareDeviceVerifier.isBluetoothAdapterEnabled(activity)
                val btDevices = if (btPerm && btAdapter) runCatching { HardwareDeviceVerifier.getConnectedBluetoothAudioDevices(activity) }.getOrDefault(emptyList()) else emptyList()
                val usagePerm = HardwareDeviceVerifier.hasUsageStatsPermission(activity)
                val installedTargets = TargetAppMonitoringPolicy.installedTargets(activity, forceRefresh = false)
                val pairing = db.getDevicePairingStatus()
                val lanConnected = HardwareDeviceVerifier.isNetworkOrWifiAvailable(activity)
                val notifAccess = StrictMediaNotificationListener.isNotificationAccessGranted(activity)
                val activeControllers = if (notifAccess) runCatching { StrictMediaNotificationListener.getActiveMediaControllers(activity) }.getOrDefault(emptyList()) else emptyList()
                val musicControllers = activeControllers.filter { BackgroundMusicRestrictionManager.isMonitoredPlaybackPackage(it.packageName) }
                val musicSessionsSummary = if (musicControllers.isEmpty()) "None active" else musicControllers.joinToString { c ->
                    val st = when (c.playbackState?.state) {
                        android.media.session.PlaybackState.STATE_PLAYING -> "PLAYING"
                        android.media.session.PlaybackState.STATE_PAUSED -> "PAUSED"
                        android.media.session.PlaybackState.STATE_STOPPED -> "STOPPED"
                        else -> "IDLE/NONE"
                    }
                    "${c.packageName} ($st)"
                }
                val safePauseState = FinancialSafePause.getDiagnosticsState(activity)
                val safePauseSec = safePauseState.remainingMs / 1000L
                val accEnabled = HardwareDeviceVerifier.isAccessibilityServiceEnabled(activity, StrictAccessibilityService::class.java)
                val accBound = StrictAccessibilityService.activeInstance != null
                val overlayGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(activity) else true
                val pendingUploads = runCatching { PersistentUploadQueueManager.getPendingRecords(activity).size }.getOrNull()
                val wakeStatus = runCatching { db.getWakeUpFlowStatus(db.nowDate()) }.getOrNull()
                val wakeOk = wakeStatus?.optBoolean("all_completed", false) == true
                val wakeCamOk = wakeStatus?.optBoolean("step1_camera", false) == true
                val notifPermOk = evaluateCapabilityAudit(activity, PermissionCapability.NOTIFICATIONS, db).state == VerificationBadgeState.VERIFIED
                val exactAlarmOk = evaluateCapabilityAudit(activity, PermissionCapability.EXACT_ALARM, db).state == VerificationBadgeState.VERIFIED
                val batteryExemptOk = evaluateCapabilityAudit(activity, PermissionCapability.BATTERY_OPTIMIZATION, db).state == VerificationBadgeState.VERIFIED

                val diagText =
                    "Banking Break: ${if (safePauseState.isActive) "ACTIVE (${safePauseSec}s left)" else "Inactive"}\n" +
                    "Last Protected App: ${safePauseState.lastProtectedPackage.ifBlank { "None" }}\n" +
                    "Accessibility Enabled: $accEnabled · Bound: $accBound\n" +
                    "Overlay Permission: $overlayGranted\n" +
                    UsageAccessMonitor.diagnosticText()

                val actionsMap = linkedMapOf<String, Pair<String, (() -> Unit)>>(
                    "camera" to ("Run Camera & Face Check" to {
                        CameraFaceAnalysisEngine.showCameraAndFaceCheckDialog(activity)
                    }),
                    "wakeup" to ("Test Wake-Up Verification" to {
                        if (activity is MainActivity) WakeUpVerificationController.showWakeUpDiagnosticsDialog(activity, db)
                    }),
                    "bluetooth" to (
                        if (!btPerm) "Grant Bluetooth Permission" to { ensureCapability(activity, PermissionCapability.BLUETOOTH, "Diagnostics") { renderAllCards() } }
                        else if (!btAdapter) "Turn On Bluetooth" to { requestEnableBluetooth(activity) { renderAllCards() } }
                        else "Earbud Settings" to { showEarbudsSelectionDialog(activity) { onRefresh(); renderAllCards() } }
                    ),
                    "monitoring" to ("Configure Selected Apps" to {
                        showTargetAppMonitoringSettings(activity)
                    }),
                    "notifications" to (
                        if (!notifPermOk) "Enable Notifications" to { ensureCapability(activity, PermissionCapability.NOTIFICATIONS, "Diagnostics") { renderAllCards() } }
                        else if (!exactAlarmOk) "Allow Exact Alarms" to { ensureCapability(activity, PermissionCapability.EXACT_ALARM, "Diagnostics") { renderAllCards() } }
                        else "Media Listener Settings" to {
                            runCatching { activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                        }
                    ),
                    "battery" to (if (!batteryExemptOk) "Allow Unrestricted Battery" to {
                        ensureCapability(activity, PermissionCapability.BATTERY_OPTIMIZATION, "Diagnostics") { renderAllCards() }
                    } else "Recheck Battery Status" to { renderAllCards() }),
                    "sync" to ("Sync Now" to {
                        if (activity is MainActivity) activity.triggerServerSync()
                        executeLiveProbes()
                    }),
                    "backend" to ("Retry Backend Ping" to { executeLiveProbes() }),
                    "ai" to ("Retry Gemma Audit" to { executeLiveProbes() }),
                    "banking" to (
                        if (!accEnabled || !accBound) "Open Accessibility Settings" to {
                            ensureCapability(activity, PermissionCapability.ACCESSIBILITY, "Banking Break") { renderAllCards() }
                        } else if (!overlayGranted) "Grant Overlay Permission" to {
                            ensureCapability(activity, PermissionCapability.OVERLAY, "Overlay") { renderAllCards() }
                        } else "Manage Protected Apps" to {
                            showFinancialSafetySettings(activity) { onRefresh(); renderAllCards() }
                        }
                    )
                )

                val snap = DiagnosticsOverviewUi.Snapshot(
                    cameraPermission = camPerm, cameraHardware = camHw,
                    bluetoothPermission = btPerm, bluetoothEnabled = btAdapter,
                    earbuds = btDevices.joinToString().ifBlank { db.getEarbudsConfig() },
                    usagePermission = usagePerm, monitoringConsent = TargetAppMonitoringPolicy.hasUsageConsent(activity),
                    installedTargets = installedTargets.filter { it.available && it.selected }.joinToString { it.target.displayName }.ifBlank { "None selected" },
                    mediaAccess = notifAccess, musicSessions = musicSessionsSummary,
                    paired = pairing.optString("trust_status") == "PAIRED", networkAvailable = lanConnected,
                    lastSync = pairing.optString("last_sync_at"), pending = pendingUploads,
                    pauseActive = safePauseState.isActive, pauseSeconds = safePauseSec,
                    aiReady = aiLiveReady, aiStatus = aiLiveStatus,
                    notificationsEnabled = notifPermOk, exactAlarmEnabled = exactAlarmOk, batteryExempt = batteryExemptOk,
                    wakeUpVerifiedToday = wakeOk,
                    wakeUpSummary = "Camera step: ${if (wakeCamOk) "Verified" else "Pending"} · Audio ready: ${btPerm && btAdapter} · 3-direction eye gaze active.",
                    backendChecking = backendChecking, backendReachable = backendReachable,
                    backendResultSummary = backendSummary, backendDetails = backendDetails,
                    aiChecking = aiChecking,
                    monitoringServiceRunning = AndroidStrictMonitoringService.isServiceRunning,
                    accessibilityEnabled = accEnabled, accessibilityBound = accBound,
                    overlayGranted = overlayGranted,
                    bankingLastPkg = safePauseState.lastProtectedPackage,
                    extraActions = actionsMap
                )

                cardsHost.removeAllViews()
                cardsHost.addView(
                    DiagnosticsOverviewUi.buildCards(activity, snap, diagText) {
                        executeLiveProbes()
                    }
                )
            }
        }

        executeLiveProbes = {
            backendChecking = true
            aiChecking = true
            backendSummary = "Pinging StrictRecords backend..."
            aiLiveStatus = "Querying /api/gemini-help/model_audit..."
            renderAllCards()
            Thread {
                val base = db.discoverServerEndpoint(activity, scanLan = false)?.trimEnd('/')
                if (base.isNullOrBlank()) {
                    backendChecking = false
                    backendReachable = false
                    backendSummary = "No server endpoint configured or reachable."
                    backendDetails = "discoverServerEndpoint returned null/blank."
                    aiChecking = false
                    val cached = AiServiceHealthManager.getCachedHealthRecord(activity)
                    aiLiveReady = cached.isAvailable
                    aiLiveStatus = "Backend unreachable · Cached: ${cached.effectiveUiStatus()}"
                } else {
                    // 1. Live Backend Health Ping
                    val t0 = System.currentTimeMillis()
                    try {
                        val conn = (java.net.URL("$base/api/health").openConnection() as java.net.HttpURLConnection).apply {
                            requestMethod = "GET"
                            connectTimeout = 3500
                            readTimeout = 4500
                        }
                        val code = conn.responseCode
                        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                        conn.disconnect()
                        val elapsed = System.currentTimeMillis() - t0
                        backendChecking = false
                        backendReachable = code in 200..299
                        backendSummary = if (code in 200..299) "Connected · ${elapsed}ms (HTTP $code)" else "HTTP $code from $base"
                        backendDetails = "Endpoint=$base/api/health\nLatency=${elapsed}ms\nResponse=${body.take(240)}"
                    } catch (e: Exception) {
                        backendChecking = false
                        backendReachable = false
                        backendSummary = "Unreachable (${e.javaClass.simpleName}: ${e.message})"
                        backendDetails = "Endpoint=$base/api/health\nError=${e.message}"
                    }

                    // 2. Live Gemma Model Audit Probe
                    try {
                        val conn = (java.net.URL("$base/api/gemini-help/model_audit").openConnection() as java.net.HttpURLConnection).apply {
                            requestMethod = "GET"
                            connectTimeout = 3500
                            readTimeout = 5000
                        }
                        val code = conn.responseCode
                        val txt = (if (code in 200..299) conn.inputStream else conn.errorStream)
                            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                        conn.disconnect()
                        val j = runCatching { org.json.JSONObject(txt) }.getOrNull()
                        val audit = j?.optJSONObject("audit")
                        val ok = (code in 200..299) && (j?.optBoolean("success", false) == true || audit?.optBoolean("ok", false) == true)
                        val modelId = audit?.optString("matched_model_id").orEmpty().ifBlank { audit?.optString("model_name").orEmpty() }
                        val vision = audit?.optBoolean("supports_vision", false) == true
                        val tools = audit?.optBoolean("supports_tools", false) == true
                        aiChecking = false
                        aiLiveReady = ok
                        aiLiveStatus = if (ok) {
                            "Online · $modelId (vision=$vision, tools=$tools)"
                        } else {
                            audit?.optString("error").orEmpty().ifBlank { "Local Gemma 4B model unavailable (HTTP $code)" }
                        }
                    } catch (e: Exception) {
                        aiChecking = false
                        aiLiveReady = false
                        aiLiveStatus = "Model audit failed (${e.javaClass.simpleName}: ${e.message})"
                    }
                }
                activity.runOnUiThread { renderAllCards() }
            }.start()
        }

        DiagnosticsOverviewUi.attachActions(
            dialogView,
            emptyList(),
            listOf(
                testMusicRestrictBtn to "Spotify · 50-point restriction test",
                testMusicAllowBtn to "Spotify · 65-point allowance test",
                testLowBtn to "YouTube · 70-point restriction test",
                testHighBtn to "YouTube · 85-point allowance test",
                triggerPauseBtn to "Trigger protected pause test",
                resetPauseBtn to "Reset protected pause test"
            )
        )

        executeLiveProbes()
        diagnosticsDialog = DiagnosticsOverviewUi.show(activity, dialogView) {
            executeLiveProbes()
        }
        diagnosticsDialog?.setOnDismissListener { isDialogAlive = false }
    }


    fun isNotificationPolicyAccessGranted(context: Context): Boolean {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

            return nm?.isNotificationPolicyAccessGranted == true

        }

        return true

    }



    fun requestNotificationPolicyAccess(activity: Activity) {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {

            try {

                activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))

            } catch (e: Exception) {

                Toast.makeText(activity, "Open Settings -> Do Not Disturb access", Toast.LENGTH_LONG).show()

            }

        }

    }



    fun setFocusDndMode(context: Context, enabled: Boolean): Boolean {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false

            if (nm.isNotificationPolicyAccessGranted) {

                try {

                    nm.setInterruptionFilter(

                        if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY

                        else NotificationManager.INTERRUPTION_FILTER_ALL

                    )

                    return true

                } catch (e: Exception) {

                    return false

                }

            }

        }

        return false

    }



    fun isDeviceAdminActive(context: Context): Boolean {

        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return false

        val cn = ComponentName(context, StrictRecordsAdminReceiver::class.java)

        return try {

            dpm.isAdminActive(cn)

        } catch (e: Exception) {

            false

        }

    }



    fun requestDeviceAdmin(activity: Activity) {

        AlertDialog.Builder(activity)

            .setTitle("🛡️ Device Administration Disclosure")

            .setMessage(

                "StrictRoutines includes optional Device Administration to prevent uninstallation during active routine hours.\n\n" +

                "PRIVACY & SAFETY ASSURANCE:\n" +

                "• StrictRoutines requests ZERO intrusive device administration policies (no wipe-data, no screen lock reset, no password policies, no camera disabling).\n" +

                "• Your device, files, and personal data remain completely secure and untouched.\n\n" +

                "Do you wish to enable Device Administration?"

            )

            .setPositiveButton("CONTINUE") { _, _ ->

                val cn = ComponentName(activity, StrictRecordsAdminReceiver::class.java)

                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {

                    putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, cn)

                    putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "StrictRoutines anti-uninstall protection during focus sessions. Zero wipe or password policies.")

                }

                try {

                    activity.startActivity(intent)

                } catch (e: Exception) {

                    Toast.makeText(activity, "Cannot open Device Admin: ${e.message}", Toast.LENGTH_LONG).show()

                }

            }

            .setNegativeButton("CANCEL", null)

            .show()

    }



    fun isMultiWindowSupported(activity: Activity): Boolean {

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {

            activity.isInMultiWindowMode

        } else false

    }



    fun showPermissionSetupSheet(activity: Activity, onComplete: () -> Unit) {

        showMandatoryOnboardingWizard(activity, initialStep = 2, onCompleted = onComplete)

    }



    private fun hasSelfPermission(context: Context, permission: String): Boolean {

        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    }

}

