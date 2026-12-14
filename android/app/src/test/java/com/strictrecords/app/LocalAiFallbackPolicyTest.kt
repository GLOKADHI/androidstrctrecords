package com.strictrecords.app

import org.junit.Assert.*
import org.junit.Test

class LocalAiFallbackPolicyTest {
    @Test fun onlyTechnicalFailureTriggersFallback() {
        assertTrue(LocalAiFallbackPolicy.shouldFallback("FAILED_RETRYABLE", null))
        assertTrue(LocalAiFallbackPolicy.shouldFallback("UNCONFIGURED", null))
        for (status in listOf("SUCCESS", "REJECTED", "REVIEW_REQUIRED", "FAILED_FINAL", "AWAITING_APPROVAL")) {
            assertFalse(LocalAiFallbackPolicy.shouldFallback(status, null))
            assertFalse(LocalAiFallbackPolicy.shouldFallback(status, 0))
        }
        assertFalse(LocalAiFallbackPolicy.shouldFallback("FAILED_RETRYABLE", 5))
    }
    private fun response(score: String = "6", id: String = "sub-1", flag: String = "true") =
        """{"submission_id":"$id","score":$score,"category_match":$flag,"description_match":true,"evidence_match":true,"evidence_quality":"HIGH","reason":"Timestamped matching work","warnings":[]}"""
    @Test fun parsesActualScoreWithoutInventingConfidencePoints() {
        assertEquals(6, LocalAiFallbackPolicy.validateResponse("sub-1", response()).getInt("score"))
        assertEquals(0, LocalAiFallbackPolicy.validateResponse("sub-1", response("0")).getInt("score"))
    }
    @Test fun invalidOrMismatchedModelResponsesFailClosed() {
        for (raw in listOf(response("9"), response("-1"), response("true"), response("6.5"),
            response("\"6\""), response(id="another-submission"), response(flag="\"true\""), "{}")) {
            assertTrue(runCatching { LocalAiFallbackPolicy.validateResponse("sub-1", raw) }.isFailure)
        }
    }
}
