package com.strictrecords.app

import org.junit.Assert.*
import org.junit.Test

class SettingsAiDemoTest {
    @Test fun demoUsesNativeRouteWithoutRequiringTaufaConfiguration() {
        val result = SettingsAiDemo.evaluate(null, "STUDY", "Completed handwritten integration exercises for calculus.",
            listOf("test image bytes".toByteArray()), checkDuplicate = false)
        assertTrue(result.isDemo)
        assertEquals("DEMO", result.mode)
        assertEquals("PROCESSING_ERROR", result.status)
        assertEquals(LocalAiFallbackPolicy.MODEL, result.modelVersion)
        assertEquals("", result.conversationId)
        assertTrue(result.reasonCodes.contains("ON_DEVICE_DEMO_UNAVAILABLE"))
        assertFalse(result.reasonCodes.contains("TAUFA_AI_UNCONFIGURED"))
        assertEquals(0, result.realPointsAwarded)
    }

    @Test fun nativeDemoKeepsAttachmentAndDescriptionGuards() {
        val result = SettingsAiDemo.evaluate(null, "STUDY", "Completed handwritten calculus integration exercises.", emptyList())
        assertTrue(result.reasonCodes.contains("NO_ATTACHMENTS"))
        assertEquals(0, result.realPointsAwarded)
        val short = SettingsAiDemo.evaluate(null, "STUDY", "done", listOf(byteArrayOf(1)))
        assertTrue(short.reasonCodes.contains("INVALID_DESCRIPTION"))
    }

    @Test fun nativeDemoFlagCannotRedirectProduction() {
        val result = TaufaAiValidator.evaluateSubmission(context = null, category = "STUDY",
            description = "Completed handwritten integration exercises for calculus.", images = listOf(byteArrayOf(1, 2)),
            mode = "PRODUCTION", checkDuplicate = false, useOnDeviceDemo = true)
        assertFalse(result.isDemo)
        assertEquals("PRODUCTION", result.mode)
        assertTrue(result.reasonCodes.contains("TAUFA_AI_UNCONFIGURED"))
        assertEquals(0, result.realPointsAwarded)
    }

    @Test fun advisoryAnalysisNeverImportsModelScoreOrApprovalFields() {
        val raw = """{"summary":"A red field.","observations":["Red surface"],"visible_text":[],"uncertainty":[],"score":8,"approved":true}"""
        val parsed = OnDeviceAiFallback.parseDemoAnalysis(raw)
        assertEquals("A red field.", parsed.getString("summary"))
        assertFalse(parsed.has("score"))
        assertFalse(parsed.has("approved"))
    }

    @Test fun malformedAnalysisIsNotPromotedToSuccess() {
        for (raw in listOf("{}", "not JSON", """{"summary":"","observations":[],"visible_text":[],"uncertainty":[]}""")) {
            assertTrue(runCatching { OnDeviceAiFallback.parseDemoAnalysis(raw) }.isFailure)
        }
    }
}
