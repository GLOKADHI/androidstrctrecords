@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.widget.LinearLayout

/**
 * Organized 7-category Settings Hub UI preserving all existing MainActivity.kt bindings.
 */
object SettingsHubUi {

    data class CapabilityStatusItem(
        val label: String,
        val status: String,
        val isOk: Boolean,
        val isRequired: Boolean = false,
        val stateLabel: String = "",
        val badgeTone: TropicalDesignComponents.BadgeTone = TropicalDesignComponents.BadgeTone.NEUTRAL,
        val operationalDetails: String = "",
        val lastVerifiedLabel: String = "",
        val actionLabel: String? = null,
        val onAction: () -> Unit = {}
    )

    data class Snapshot(
        val displayName: String,
        val levelTitle: String,
        val score: Int,
        val hoursCompleted: Int,
        val isAdminMode: Boolean,
        val isDeviceRegistered: Boolean,
        val configuredEarbuds: String,
        val permissionsGranted: Int,
        val permissionsTotal: Int,
        val monitoringStatus: String,
        val nextDateStr: String,
        val isNextDayLocked: Boolean,
        val isBathPlanConfirmed: Boolean,
        val committedBathTimes: String,
        val wakeUpMusicTitle: String,
        val wakeUpMusicLockNote: String,
        val auditExportName: String,
        val capabilityStatuses: List<CapabilityStatusItem>,
        val lastTestedTimestamps: Map<String, String> = emptyMap(),
        val isDemoIsolationActive: Boolean = false,
        val requiredPermissionsGranted: Int = 0,
        val requiredPermissionsTotal: Int = 0,
        val missingCapabilitiesSummary: String = ""
    )

    data class Callbacks(
        val onThemeChanged: (EverydayTropicalTheme.ThemeMode) -> Unit,
        val onRefreshUi: () -> Unit,
        val onOpenWidgets: () -> Unit,
        val onOpenAdminLogin: () -> Unit,
        val onOpenAdminDashboard: () -> Unit,
        val onManageFaceRegistration: () -> Unit = {},
        val onOpenPermissionCenter: () -> Unit,
        val onOpenSelectedAppMonitoring: () -> Unit,
        val onOpenBankingBreak: () -> Unit,
        val onOpenDeviceCenter: () -> Unit,
        val onSyncMesh: () -> Unit,
        val onConfigureEarbuds: () -> Unit,
        val onOpenSchedulerDiagnostics: () -> Unit,
        val onOpenWakeUpMusic: () -> Unit,
        val onOpenFamilyMode: () -> Unit,
        val onOpenStrictSession: () -> Unit,
        val onOpenSchedulePlanner: () -> Unit,
        val onOpenBathPlan: (Boolean) -> Unit,
        val onOpenDietHealth: () -> Unit,
        val onOpenWakeUpDemo: () -> Unit,
        val onOpenSleepDemo: () -> Unit,
        val onOpenGymSandbox: () -> Unit,
        val onOpenAiDemo: () -> Unit,
        val onOpenInternalDiagnostics: () -> Unit,
        val onReportBug: () -> Unit,
        val getCurrentScore: () -> Int,
        val onOpenParentConsent: () -> Unit = {}
    )

    fun buildView(context: Context, snapshot: Snapshot, callbacks: Callbacks): LinearLayout {
        val email = FirebaseAuthManager.currentUserEmail(context)
        val signedIn = FirebaseAuthManager.isSignedIn(context)
        val accActive = AccessibilityPermissionReminderManager.getCurrentDecision(context).state ==
            AccessibilityServiceOperationalState.ENABLED
        val faceState = FaceTemplateStore.resolveAuthoritativeState(context)
        val mediaAccessOk = MediaAccessProbe.isNotificationListenerEnabled(context)

        return OrganizedSettingsHubUi.buildSettingsLandingPage(
            context = context,
            state = OrganizedSettingsHubUi.SettingsHubState(
                displayName = snapshot.displayName,
                accountEmail = email,
                accountSignedIn = signedIn,
                accessibilityActive = accActive,
                windowsConnected = snapshot.isDeviceRegistered,
                notificationsGranted = snapshot.requiredPermissionsGranted >= snapshot.requiredPermissionsTotal,
                monitoringActive = snapshot.monitoringStatus.contains("ACTIVE", ignoreCase = true),
                healthSyncedToday = false,
                faceEnrollmentState = faceState,
                mediaAccessEnabled = mediaAccessOk
            ),
            callbacks = OrganizedSettingsHubUi.SettingsHubCallbacks(
                onAccountProfile = {
                    if (snapshot.isAdminMode) callbacks.onOpenAdminDashboard() else callbacks.onOpenParentConsent()
                },
                onPermissionsSecurity = callbacks.onOpenPermissionCenter,
                onDeviceConnectivity = callbacks.onOpenDeviceCenter,
                onWakeUpFaceRegistration = {
                    context.startActivity(
                        android.content.Intent(context, WakeUpFaceSettingsActivity::class.java)
                    )
                },
                onNotificationsAlarms = callbacks.onOpenWakeUpMusic,
                onMonitoringEnforcement = callbacks.onOpenSelectedAppMonitoring,
                onMediaAccessSettings = {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                onHealthIntegrations = callbacks.onOpenDietHealth,
                onAdvancedDiagnostics = callbacks.onOpenInternalDiagnostics
            )
        )
    }
}
