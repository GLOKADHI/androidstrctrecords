package com.strictrecords.app

import org.junit.Assert.*
import org.junit.Test

class OfflineAiHealthTest {
    private val unavailable = AiServiceHealthManager.HealthRecord(
        activeProvider = "UNAVAILABLE", taufaStatus = "UNAVAILABLE", openaiStatus = "UNAVAILABLE",
        lastHealthCheckMs = 1500L, responseLatencyMs = 15045)

    @Test fun verifiedNativeRuntimeSurvivesRemoteUnavailableAndConfigRefresh() {
        val effective = unavailable.withOnDeviceRuntime("VERIFIED", 2000L)
        assertEquals(LocalAiFallbackPolicy.PROVIDER, effective.activeProvider)
        assertTrue(effective.isAvailable)
        assertEquals("UNAVAILABLE", effective.taufaStatus)
        assertEquals(AiServiceHealthManager.UI_STATUS_READY_OFFLINE, effective.effectiveUiStatus(2500L))
        val synced = effective.copy(activeProvider = "UNAVAILABLE", isChecking = true)
            .withOnDeviceRuntime("VERIFIED", 2000L)
        assertEquals(AiServiceHealthManager.UI_STATUS_READY_OFFLINE, synced.effectiveUiStatus(2500L))
    }

    @Test fun installedUnverifiedAndFailedModelsNeverAppearReady() {
        for (state in listOf("UNVERIFIED", "FAILED", "DISABLED", "NOT_INSTALLED")) {
            val record = unavailable.copy(activeProvider = LocalAiFallbackPolicy.PROVIDER)
                .withOnDeviceRuntime(state, 2000L)
            assertFalse(state, record.isAvailable)
            assertEquals("UNAVAILABLE", record.activeProvider)
            assertEquals(0L, record.onDeviceVerifiedAtMs)
        }
        assertFalse(unavailable.withOnDeviceRuntime("VERIFIED", 0L).isAvailable)
    }

    @Test fun successfulRemotePrimaryStillKeepsPriority() {
        val effective = unavailable.copy(activeProvider = "TAUFA_AI", taufaStatus = "CONNECTED")
            .withOnDeviceRuntime("VERIFIED", 2000L)
        assertEquals("TAUFA_AI", effective.activeProvider)
        assertEquals(AiServiceHealthManager.UI_STATUS_CONNECTED_TAUFA, effective.effectiveUiStatus(2500L))
    }

    @Test fun configuredPrimaryNameWithoutSuccessfulHealthCannotOverrideGemma() {
        val configuredButOffline = unavailable.copy(activeProvider = "TAUFA_AI")
        assertFalse(configuredButOffline.isAvailable)
        val normalized = configuredButOffline.withOnDeviceRuntime("VERIFIED", 2000L)
        assertEquals(LocalAiFallbackPolicy.PROVIDER, normalized.activeProvider)
        assertEquals(AiServiceHealthManager.UI_STATUS_READY_OFFLINE, normalized.effectiveUiStatus(2500L))
        assertEquals("UNAVAILABLE", configuredButOffline.withOnDeviceRuntime("FAILED", 0L).activeProvider)
    }

    @Test fun nativeReadinessDoesNotClaimPcAuthenticationOrConnectivity() {
        val effective = unavailable.withOnDeviceRuntime("VERIFIED", 2000L)
        val bridge = TaufaPcBridge.statusFromHealthRecord(effective)
        assertTrue(bridge.ready)
        assertFalse(bridge.authenticated)
        assertFalse(bridge.reachable)
        assertEquals(AiServiceHealthManager.UI_STATUS_READY_OFFLINE, bridge.uiStatus)
    }

    @Test fun nativeReadinessDoesNotRequirePriorRemoteHealthCheck() {
        val effective = AiServiceHealthManager.HealthRecord().withOnDeviceRuntime("VERIFIED", 2000L)
        assertEquals(AiServiceHealthManager.UI_STATUS_READY_OFFLINE, effective.effectiveUiStatus(2500L))
    }

    @Test fun localHealthFieldsSurviveSerialization() {
        val record = unavailable.withOnDeviceRuntime("VERIFIED", 2000L)
        val restored = AiServiceHealthManager.HealthRecord.fromJson(record.toJson())
        assertEquals("VERIFIED", restored.onDeviceStatus)
        assertEquals(2000L, restored.onDeviceVerifiedAtMs)
        assertEquals(AiServiceHealthManager.UI_STATUS_READY_OFFLINE, restored.effectiveUiStatus(2500L))
    }
}
