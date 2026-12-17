@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.widget.LinearLayout

/**
 * Clean 7-category Settings Landing Page using [StrictRecordsDesignSystem].
 * Replaces scattered overlapping panels with grouped, scannable rows and 1 status badge per category.
 */
object OrganizedSettingsHubUi {

    data class SettingsHubState(
        val displayName: String,
        val accountEmail: String,
        val accountSignedIn: Boolean,
        val accessibilityActive: Boolean,
        val windowsConnected: Boolean,
        val notificationsGranted: Boolean,
        val monitoringActive: Boolean,
        val healthSyncedToday: Boolean,
        val faceEnrollmentState: FaceTemplateStore.EnrollmentState = FaceTemplateStore.EnrollmentState.NOT_ENROLLED,
        val mediaAccessEnabled: Boolean = false
    )

    data class SettingsHubCallbacks(
        val onAccountProfile: () -> Unit,
        val onPermissionsSecurity: () -> Unit,
        val onDeviceConnectivity: () -> Unit,
        val onWakeUpFaceRegistration: () -> Unit = {},
        val onNotificationsAlarms: () -> Unit,
        val onMonitoringEnforcement: () -> Unit,
        val onMediaAccessSettings: () -> Unit = {},
        val onHealthIntegrations: () -> Unit,
        val onAdvancedDiagnostics: () -> Unit
    )

    fun buildSettingsLandingPage(
        context: Context,
        state: SettingsHubState,
        callbacks: SettingsHubCallbacks
    ): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        root.addView(
            StrictRecordsDesignSystem.srProfileSummary(
                context = context,
                displayName = state.displayName,
                accountEmail = state.accountEmail,
                statusLabel = if (state.accountSignedIn) "SYNCED" else "SIGN IN",
                statusTone = if (state.accountSignedIn) {
                    StrictRecordsDesignSystem.StatusTone.SUCCESS
                } else {
                    StrictRecordsDesignSystem.StatusTone.WARNING
                },
                onClick = callbacks.onAccountProfile
            )
        )

        root.addView(StrictRecordsDesignSystem.srSectionHeader(context, "Account & System"))
        root.addView(
            StrictRecordsDesignSystem.srSettingsGroup(
                context = context,
                rows = listOf(
                    StrictRecordsDesignSystem.srSettingsRow(
                        context = context,
                        title = "Account & Profile",
                        description = "Firebase identity, parent-child consent, and owner portal",
                        statusLabel = if (state.accountSignedIn) "Active" else "Sign In",
                        statusTone = if (state.accountSignedIn) StrictRecordsDesignSystem.StatusTone.SUCCESS else StrictRecordsDesignSystem.StatusTone.WARNING,
                        onClick = callbacks.onAccountProfile
                    ),
                    StrictRecordsDesignSystem.srSettingsRow(
                        context = context,
                        title = "Permissions & Security",
                        description = "Accessibility service, location, overlay, and usage access",
                        statusLabel = if (state.accessibilityActive) "Active" else "Action Needed",
                        statusTone = if (state.accessibilityActive) StrictRecordsDesignSystem.StatusTone.SUCCESS else StrictRecordsDesignSystem.StatusTone.WARNING,
                        onClick = callbacks.onPermissionsSecurity
                    ),
                    StrictRecordsDesignSystem.srSettingsRow(
                        context = context,
                        title = "Device & Connectivity",
                        description = "Windows PC pairing, Bluetooth audio, and cloud sync",
                        statusLabel = if (state.windowsConnected) "Connected" else "Standalone",
                        statusTone = if (state.windowsConnected) StrictRecordsDesignSystem.StatusTone.SUCCESS else StrictRecordsDesignSystem.StatusTone.INFO,
                        onClick = callbacks.onDeviceConnectivity
                    )
                )
            )
        )

        val (faceBadge, faceTone) = when (state.faceEnrollmentState) {
            FaceTemplateStore.EnrollmentState.ENROLLED -> "Enrolled" to StrictRecordsDesignSystem.StatusTone.SUCCESS
            FaceTemplateStore.EnrollmentState.SYNC_PENDING -> "Sync Pending" to StrictRecordsDesignSystem.StatusTone.WARNING
            FaceTemplateStore.EnrollmentState.ENROLLMENT_PENDING -> "Pending" to StrictRecordsDesignSystem.StatusTone.INFO
            FaceTemplateStore.EnrollmentState.REVOKED -> "Revoked" to StrictRecordsDesignSystem.StatusTone.ERROR
            FaceTemplateStore.EnrollmentState.ENROLLMENT_ERROR -> "Unavailable" to StrictRecordsDesignSystem.StatusTone.ERROR
            FaceTemplateStore.EnrollmentState.NOT_ENROLLED -> "Not Enrolled" to StrictRecordsDesignSystem.StatusTone.WARNING
        }

        root.addView(StrictRecordsDesignSystem.srSectionHeader(context, "Wake-Up & Verification"))
        root.addView(
            StrictRecordsDesignSystem.srSettingsGroup(
                context = context,
                rows = listOf(
                    StrictRecordsDesignSystem.srSettingsRow(
                        context = context,
                        title = "Face Registration",
                        description = "Enrollment status, verification settings, and face profile management",
                        statusLabel = faceBadge,
                        statusTone = faceTone,
                        onClick = callbacks.onWakeUpFaceRegistration
                    )
                )
            )
        )

        root.addView(StrictRecordsDesignSystem.srSectionHeader(context, "Routines & Integrations"))
        root.addView(
            StrictRecordsDesignSystem.srSettingsGroup(
                context = context,
                rows = listOf(
                    StrictRecordsDesignSystem.srSettingsRow(
                        context = context,
                        title = "Notifications & Alarms",
                        description = "Wake-up alarms, lock-screen collection, and reminders",
                        statusLabel = if (state.notificationsGranted) "Enabled" else "Disabled",
                        statusTone = if (state.notificationsGranted) StrictRecordsDesignSystem.StatusTone.SUCCESS else StrictRecordsDesignSystem.StatusTone.WARNING,
                        onClick = callbacks.onNotificationsAlarms
                    ),
                    StrictRecordsDesignSystem.srSettingsRow(
                        context = context,
                        title = "Monitoring & Enforcement",
                        description = "Strict Session, Travel Mode, College Music Pass, and app rules",
                        statusLabel = if (state.monitoringActive) "Active" else "Paused",
                        statusTone = if (state.monitoringActive) StrictRecordsDesignSystem.StatusTone.SUCCESS else StrictRecordsDesignSystem.StatusTone.NEUTRAL,
                        onClick = callbacks.onMonitoringEnforcement
                    ),
                    StrictRecordsDesignSystem.srSettingsRow(
                        context = context,
                        title = "Media Access (Notification Listener)",
                        description = "Playback detection for College Music Pass and Travel Mode",
                        statusLabel = if (state.mediaAccessEnabled) "Granted" else "Required",
                        statusTone = if (state.mediaAccessEnabled) StrictRecordsDesignSystem.StatusTone.SUCCESS else StrictRecordsDesignSystem.StatusTone.WARNING,
                        onClick = callbacks.onMediaAccessSettings
                    )
                )
            )
        )

        root.addView(StrictRecordsDesignSystem.srSectionHeader(context, "Diagnostics"))
        root.addView(
            StrictRecordsDesignSystem.srSettingsGroup(
                context = context,
                rows = listOf(
                    StrictRecordsDesignSystem.srSettingsRow(
                        context = context,
                        title = "Advanced Diagnostics & Tools",
                        description = "Battery execution mode, AI providers, evidence pipeline, and logs",
                        statusLabel = "Inspect",
                        statusTone = StrictRecordsDesignSystem.StatusTone.NEUTRAL,
                        onClick = callbacks.onAdvancedDiagnostics
                    )
                )
            )
        )

        return root
    }
}
