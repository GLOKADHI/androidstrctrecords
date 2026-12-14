package com.strictrecords.app

import org.junit.Assert.*
import org.junit.Test

class ProofAiReadinessTest {
    private val offline = AiServiceHealthManager.HealthRecord(taufaStatus = "UNAVAILABLE", openaiStatus = "UNAVAILABLE")
        .withOnDeviceRuntime("VERIFIED", 2000L)

    @Test fun gemmaReadyIsRecognizedWithoutRemoteProviders() {
        val badge = ProofAiReadiness.resolve(offline)
        assertEquals(ProofAiReadiness.Tone.READY, badge.tone)
        assertTrue(badge.text.contains("Offline Gemma ready"))
        assertFalse(badge.text.contains("UNAVAILABLE"))
    }

    @Test fun noInstallationOrFailedTestCanClaimReadiness() {
        for (state in listOf("UNVERIFIED", "FAILED", "DISABLED", "NOT_INSTALLED")) {
            val health = offline.withOnDeviceRuntime(state, 0L)
            assertEquals(ProofAiReadiness.Tone.WARNING, ProofAiReadiness.resolve(health).tone)
        }
    }

    @Test fun evaluatingDoesNotFalselyClaimTaufaIsConnected() {
        val badge = ProofAiReadiness.resolve(offline, evaluating = true)
        assertEquals(ProofAiReadiness.Tone.WORKING, badge.tone)
        assertFalse(badge.text.contains("Taufa"))
        assertFalse(badge.text.contains("connected"))
    }

    @Test fun pastAttemptFailureDoesNotHideAvailableFallback() {
        val badge = ProofAiReadiness.resolve(offline, previousFailure = true)
        assertEquals(ProofAiReadiness.Tone.WARNING, badge.tone)
        assertTrue(badge.text.contains("Offline Gemma ready for retry"))
    }

    @Test fun allExistingVerifiedProvidersAreSupported() {
        for (provider in listOf("TAUFA_AI", "OPENAI_FALLBACK", "LM_STUDIO_FALLBACK", "OLLAMA_FALLBACK")) {
            val health = AiServiceHealthManager.HealthRecord(activeProvider = provider,
                taufaStatus = "CONNECTED", openaiStatus = "CONNECTED", lastHealthCheckMs = 2000L)
            assertEquals(provider, ProofAiReadiness.Tone.READY, ProofAiReadiness.resolve(health).tone)
        }
    }
}
