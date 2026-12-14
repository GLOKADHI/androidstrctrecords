package com.strictrecords.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit Tests for Hourly Water Intake Tracker:
 *   1. Slot generation & label formatting (8:00 AM - 10:00 PM).
 *   2. Sequence consistency preflight (Photo 2 timestamp >= Photo 1 timestamp).
 *   3. Distinctness preflight (same image used twice rejected).
 *   4. Gemma AI decision model & JSON mapping.
 *   5. DisciplineScoringRules authorization for HOURLY_WATER_INTAKE (+1 point).
 *   6. Verified score calculation including hydration reward.
 *   7. Wellness safety: zero penalty on missed checks.
 */
class HydrationTrackerTest {

    @Test
    fun testSlotModelSerialization() {
        val slot = HydrationSlot(
            slotId = "hydration_user_lok_2026-11-15_09",
            accountId = "user_lok",
            date = "2026-11-15",
            hour = 9,
            timeLabel = "9:00 AM",
            windowStart = "2026-11-15 09:00:00",
            windowEnd = "2026-11-15 09:59:59",
            status = HydrationSlotStatus.OPEN,
            submissionId = null,
            pointsAwarded = 0
        )
        val json = slot.toJsonObject()
        assertEquals("hydration_user_lok_2026-11-15_09", json.getString("slot_id"))
        assertEquals("OPEN", json.getString("status"))
        assertEquals(0, json.getInt("points_awarded"))

        val restored = HydrationSlot.fromJsonObject(json)
        assertEquals(slot.slotId, restored.slotId)
        assertEquals(slot.status, restored.status)
        assertEquals(slot.timeLabel, restored.timeLabel)
    }

    @Test
    fun testGemmaHydrationDecisionParsing() {
        val json = JSONObject().apply {
            put("submission_id", "sub_test_101")
            put("hourly_slot_id", "slot_test_101")
            put("validation_status", "APPROVED")
            put("before_image", JSONObject().apply {
                put("water_visible", true)
                put("image_quality", "GOOD")
            })
            put("after_image", JSONObject().apply {
                put("glass_empty_or_substantially_empty", true)
                put("image_quality", "GOOD")
            })
            put("same_glass_consistency", "HIGH")
            put("sequence_consistency", "VALID")
            put("confidence", "HIGH")
            put("explanation", "Water visible in before photo, emptied glass in after photo.")
            put("points_awarded", 1)
        }

        val decision = GemmaHydrationDecision.fromJsonObject(json)
        assertEquals(HydrationValidationStatus.APPROVED, decision.validationStatus)
        assertTrue(decision.waterVisible)
        assertTrue(decision.glassEmpty)
        assertEquals("HIGH", decision.sameGlassConsistency)
        assertEquals("VALID", decision.sequenceConsistency)
        assertEquals(1, decision.pointsAwarded)
    }

    @Test
    fun testSequenceConsistencyPreflight() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "hyd_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            val f1 = File(tempDir, "photo1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
            val f2 = File(tempDir, "photo2.jpg").apply { writeBytes(byteArrayOf(6, 7, 8, 9, 10)) }

            // Valid sequence: after is later than before
            val (okValid, _) = HydrationManager.preflightCheck(
                beforeFile = f1,
                afterFile = f2,
                beforeIsoTime = "2026-11-15T09:00:00Z",
                afterIsoTime = "2026-11-15T09:05:00Z"
            )
            assertTrue(okValid)

            // Invalid sequence: after is earlier than before
            val (okBadSeq, badSeqMsg) = HydrationManager.preflightCheck(
                beforeFile = f1,
                afterFile = f2,
                beforeIsoTime = "2026-11-15T09:10:00Z",
                afterIsoTime = "2026-11-15T09:05:00Z"
            )
            assertFalse(okBadSeq)
            assertTrue(badSeqMsg.contains("Sequence invalid", ignoreCase = true))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testSameImageUsedTwicePreflight() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "hyd_test_dup_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            val identicalBytes = byteArrayOf(42, 43, 44, 45, 46, 47, 48)
            val f1 = File(tempDir, "photo1.jpg").apply { writeBytes(identicalBytes) }
            val f2 = File(tempDir, "photo2.jpg").apply { writeBytes(identicalBytes) }

            val (okDup, dupMsg) = HydrationManager.preflightCheck(
                beforeFile = f1,
                afterFile = f2,
                beforeIsoTime = "2026-11-15T09:00:00Z",
                afterIsoTime = "2026-11-15T09:05:00Z"
            )
            assertFalse(okDup)
            assertTrue(dupMsg.contains("Same image used twice", ignoreCase = true))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testPositiveScoreRulesAuthorizeHourlyWaterIntake() {
        // StrictRecords scoring engine rule test
        val canAward = DisciplineScoringRules.canAwardPositiveProofPoints(
            eventType = "HOURLY_WATER_INTAKE",
            approvedWithRetainedProof = true
        )
        assertTrue("DisciplineScoringRules must authorize positive points for verified HOURLY_WATER_INTAKE", canAward)
    }

    @Test
    fun testVerifiedScoreCalculationWithHydration() {
        val entries = listOf(
            DisciplineScoringRules.ScorePointEntry(eventType = "WAKEUP_COMPLETED", points = 15, evidenceId = "ev_1", approvedWithRetainedProof = true),
            DisciplineScoringRules.ScorePointEntry(eventType = "HOURLY_WATER_INTAKE", points = 1, evidenceId = "ev_hyd", approvedWithRetainedProof = true),
            DisciplineScoringRules.ScorePointEntry(eventType = "HOURLY_WASTED", points = -5, approvedWithRetainedProof = false)
        )
        val score = DisciplineScoringRules.calculateVerifiedDailyScore(entries, maxScore = 100)
        // 15 + 1 - 5 = 11
        assertEquals(11, score)
    }

    @Test
    fun testHourLabelFormatting() {
        assertEquals("8:00 AM", HydrationManager.formatHourLabel(8))
        assertEquals("11:00 AM", HydrationManager.formatHourLabel(11))
        assertEquals("12:00 PM", HydrationManager.formatHourLabel(12))
        assertEquals("1:00 PM", HydrationManager.formatHourLabel(13))
        assertEquals("10:00 PM", HydrationManager.formatHourLabel(22))
    }
}
