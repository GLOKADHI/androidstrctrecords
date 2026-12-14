package com.strictrecords.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WakeUpGemmaValidationTest {

    @Test
    fun `extractFirstJsonObject handles markdown code fences and surrounding prose`() {
        val wrapped = """
            Here is the vision analysis:
            ```json
            {"challenge_direction":"LEFT","face_detected":true,"both_eyes_visible":true,"image_quality":"HIGH","eye_region_visibility":"CLEAR","directional_visual_consistency":true,"duplicate_frame":false,"verdict":"APPROVED","confidence":0.92,"explanation":"Eyes shifted left"}
            ```
        """.trimIndent()
        val obj = OnDeviceAiFallback.extractFirstJsonObject(wrapped)
        assertEquals("LEFT", obj.getString("challenge_direction"))
        assertEquals("APPROVED", obj.getString("verdict"))
        assertEquals(0.92, obj.getDouble("confidence"), 0.001)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `extractFirstJsonObject rejects non-json output cleanly`() {
        OnDeviceAiFallback.extractFirstJsonObject("Model unavailable or empty output")
    }

    @Test
    fun `parseResponse rejects spoofed duplicate frames even if raw verdict claims approved`() {
        val spoofed = JSONObject().apply {
            put("challenge_direction", "RIGHT")
            put("face_detected", true)
            put("both_eyes_visible", true)
            put("image_quality", "HIGH")
            put("eye_region_visibility", "CLEAR")
            put("directional_visual_consistency", true)
            put("duplicate_frame", true)
            put("verdict", "APPROVED")
            put("confidence", 0.99)
            put("explanation", "Identical frame")
        }
        val parsed = WakeUpGeminiVisionClient.parseResponse(spoofed, "on_device_gemma/s/ch.jpg", uploaded = true)
        assertEquals(WakeUpGeminiVisionClient.Verdict.REJECTED, parsed.verdict)
        assertTrue(parsed.duplicateFrame)
        assertTrue(parsed.uploaded)
    }

    @Test
    fun `analyzeUploadedChallenge refuses to run before evidence upload acknowledgement`() {
        val req = WakeUpGeminiVisionClient.ChallengeAnalysisRequest(
            verificationSessionId = "sess_test",
            challengeId = "ch_A_left",
            requestedDirection = WakeUpEyeScanAnalyzer.Direction.LEFT,
            captureTimestampIso = "2026-12-09T09:30:00Z",
            frameId = 1L,
            imageChecksum = "abc",
            localHeadPoseResult = JSONObject(),
            challengeFile = File("nonexistent_ch.jpg"),
            referenceFile = File("nonexistent_ref.jpg"),
            referenceChecksum = "def",
            date = "2026-12-09"
        )
        val unacknowledged = WakeUpGeminiVisionClient.EvidenceUploadResult(
            uploaded = false,
            error = "Evidence retained in durable local queue"
        )
        val contextProxy = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getPackageName(): String = "com.strictrecords.app"
        }
        val res = WakeUpGeminiVisionClient.analyzeUploadedChallenge(
            contextProxy,
            req,
            unacknowledged
        )
        assertEquals(WakeUpGeminiVisionClient.Verdict.PENDING_OFFLINE, res.verdict)
        assertFalse(res.uploaded)
    }
}
