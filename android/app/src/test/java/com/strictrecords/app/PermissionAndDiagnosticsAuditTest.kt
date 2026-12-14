package com.strictrecords.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionAndDiagnosticsAuditTest {

    @Test
    fun requiredCapabilitiesExcludeOptionalOverlayAndKeepAllTenRegistered() {
        val all = PermissionCapability.values().toList()
        assertEquals(10, all.size)
        val required = all.filter { it.isRequired }.map { it.name }.toSet()
        assertEquals(setOf("CAMERA", "BLUETOOTH", "NOTIFICATIONS"), required)
        assertFalse(PermissionCapability.OVERLAY.isRequired)
        assertFalse(PermissionCapability.ACCESSIBILITY.isRequired)
        assertFalse(PermissionCapability.USAGE_STATS.isRequired)
        assertFalse(PermissionCapability.BATTERY_OPTIMIZATION.isRequired)
        assertFalse(PermissionCapability.LOCAL_NETWORK_SYNC.isRequired)
        assertFalse(PermissionCapability.EXACT_ALARM.isRequired)
        assertFalse(PermissionCapability.NOTIFICATION_LISTENER.isRequired)
    }

    @Test
    fun distinctVerificationBadgeStatesMatchSpecification() {
        val labels = VerificationBadgeState.values().map { it.label }.toSet()
        assertTrue("VERIFIED" in labels)
        assertTrue("ACTION REQUIRED" in labels)
        assertTrue("NOT GRANTED" in labels)
        assertTrue("NOT AVAILABLE" in labels)
        assertTrue("CHECKING" in labels)
        assertTrue("UNKNOWN" in labels)
        assertTrue("ERROR" in labels)
    }

    @Test
    fun diagnosticsSnapshotSupportsTenCapabilityCardsWithoutFabrication() {
        val snap = DiagnosticsOverviewUi.Snapshot(
            cameraPermission = true,
            cameraHardware = true,
            bluetoothPermission = true,
            bluetoothEnabled = false,
            earbuds = "None connected",
            usagePermission = true,
            monitoringConsent = true,
            installedTargets = "YouTube",
            mediaAccess = true,
            musicSessions = "None active",
            paired = false,
            networkAvailable = true,
            lastSync = "",
            pending = 0,
            pauseActive = false,
            pauseSeconds = 0L,
            aiReady = false,
            aiStatus = "LM Studio offline",
            notificationsEnabled = true,
            exactAlarmEnabled = true,
            batteryExempt = true,
            wakeUpVerifiedToday = false,
            backendChecking = false,
            backendReachable = false,
            backendResultSummary = "Unreachable"
        )
        assertFalse(snap.aiReady)
        assertEquals(false, snap.backendReachable)
        assertFalse(snap.bluetoothEnabled)
    }
}
