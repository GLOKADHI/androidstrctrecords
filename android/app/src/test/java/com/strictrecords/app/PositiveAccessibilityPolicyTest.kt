package com.strictrecords.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PositiveAccessibilityPolicyTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun localDbLedgerWriterNeverDeductsPointsForAccessibilityDisabled() {
        val writer = AccessibilityGraceManager.LocalDbLedgerWriter()
        val beforeScore = writer.getScore(context, "2026-12-14")
        val recorded = writer.recordPenalty(
            context = context,
            date = "2026-12-14",
            episodeId = "ep_positive_policy_test",
            minuteIndex = 1,
            packageName = "com.instagram.android",
            intervalStartMs = 1000L,
            intervalEndMs = 61000L,
            confirmedDurationMs = 60000L,
            points = -5
        )
        assertFalse(recorded)
        val afterScore = writer.getScore(context, "2026-12-14")
        assertEquals(beforeScore, afterScore)
    }

    @Test
    fun liveFoodAnalysisThrottlesFramesAndComputesEstimates() {
        val session = LiveFoodAnalysisEngine.LiveFoodSession(
            state = LiveFoodAnalysisEngine.ScanState.LIVE_SCANNING,
            lastFrameAnalyzedElapsedMs = 1000L,
            items = listOf(
                LiveFoodAnalysisEngine.DetectedFoodItem("Idli", "3 pieces", 180, 6f, 36f, 1.5f, 0.88f),
                LiveFoodAnalysisEngine.DetectedFoodItem("Sambar", "1 bowl", 120, 5f, 18f, 3f, 0.84f)
            )
        )
        org.junit.Assert.assertFalse(session.shouldSampleFrame(2000L))
        org.junit.Assert.assertTrue(session.shouldSampleFrame(4000L))
        assertEquals(300, session.totalCalories())
    }

    @Test
    fun positivePointsPolicyEnforcesNonNegativeAndIdempotentLegacyReversal() {
        PositivePointsLedgerPolicy.resetForTesting(context)
        assertEquals(0, PositivePointsLedgerPolicy.enforceNonNegativeDelta(-3))
        assertEquals(15, PositivePointsLedgerPolicy.enforceNonNegativeDelta(15))
        assertEquals("Missed — No Points Awarded", PositivePointsLedgerPolicy.formatPositiveEventLabel(0))

        val legacy = listOf(
            PositivePointsLedgerPolicy.LegacyTransaction("tx_pen_1", -3, "RESTRICTED_APP", "Restricted app detected", true),
            PositivePointsLedgerPolicy.LegacyTransaction("tx_rew_1", 6, "HOURLY_CHECK", "Proof approved", false)
        )
        val firstRun = PositivePointsLedgerPolicy.computeIdempotentReversals(context, legacy)
        assertEquals(1, firstRun.size)
        assertEquals(3, firstRun.first().pointsDelta)
        assertEquals("tx_pen_1", firstRun.first().originalTransactionId)

        // Second run must NOT duplicate the reversal
        val secondRun = PositivePointsLedgerPolicy.computeIdempotentReversals(context, legacy)
        assertEquals(0, secondRun.size)
    }
}
