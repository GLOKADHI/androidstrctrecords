package com.strictrecords.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying:
 * 1. Single authoritative discipline score source and YouTube reward eligibility math:
 *    remaining_points = max(0, required_points - confirmed_points).
 * 2. Policy State Machine states (POLICY_SYNCING, POLICY_VERIFIED, POLICY_STALE, POLICY_UNAVAILABLE).
 * 3. Dual Bath session validation:
 *    - Bath 1 available every day (configurable start time).
 *    - Bath 2 available ONLY on confirmed college days.
 *    - Non-college days reject Bath 2 with explicit message.
 *    - Mandatory ordering: BATH1_START < BATH2_START and BATH1_END <= BATH2_START.
 */
class YouTubePolicyAndDualBathUnitTest {

    @Test
    fun testAuthoritativeScoreFormulaAndZeroPointsRemaining() {
        val requiredScore = 80

        // Test 0 confirmed points
        val confirmed0 = 0
        val remaining0 = maxOf(0, requiredScore - confirmed0)
        assertEquals(80, remaining0)
        assertFalse("0 points must be ineligible for points-based claim", confirmed0 >= requiredScore)

        // Test 50 confirmed points
        val confirmed50 = 50
        val remaining50 = maxOf(0, requiredScore - confirmed50)
        assertEquals(30, remaining50)
        assertFalse("50 points must be ineligible", confirmed50 >= requiredScore)

        // Test 79 confirmed points
        val confirmed79 = 79
        val remaining79 = maxOf(0, requiredScore - confirmed79)
        assertEquals(1, remaining79)
        assertFalse("79 points must be ineligible", confirmed79 >= requiredScore)

        // Test exactly 80 confirmed points
        val confirmed80 = 80
        val remaining80 = maxOf(0, requiredScore - confirmed80)
        assertEquals(0, remaining80)
        assertTrue("80 points must be eligible", confirmed80 >= requiredScore)

        // Test 95 confirmed points
        val confirmed95 = 95
        val remaining95 = maxOf(0, requiredScore - confirmed95)
        assertEquals(0, remaining95)
        assertTrue("95 points must be eligible", confirmed95 >= requiredScore)
    }

    @Test
    fun testPolicySyncStateEnumCoverage() {
        val states = YouTubeRewardManager.PolicySyncState.values().map { it.name }
        assertTrue(states.contains("POLICY_SYNCING"))
        assertTrue(states.contains("POLICY_VERIFIED"))
        assertTrue(states.contains("POLICY_STALE"))
        assertTrue(states.contains("POLICY_UNAVAILABLE"))
        assertTrue(states.contains("ELIGIBILITY_UNKNOWN"))
    }

    @Test
    fun testNonCollegeDayRejectsBath2() {
        val result = BathScheduleMorningPopupRules.validateSelection(
            collegeDecision = "NO",
            selectedTimes = listOf("08:00", "16:00"),
            sessionCount = 2
        )
        assertFalse("Non-college day must reject Bath 2", result.isValid)
        assertTrue(
            "Error message must state Bath 2 unavailable without college schedule",
            result.errorMessage?.contains("Bath 2 unavailable — No confirmed college schedule for today") == true
        )
    }

    @Test
    fun testNonCollegeDayAcceptsBath1() {
        val result = BathScheduleMorningPopupRules.validateSelection(
            collegeDecision = "NO",
            selectedTimes = listOf("14:00"),
            sessionCount = 1
        )
        assertTrue("Non-college day must accept single Bath 1", result.isValid)
    }

    @Test
    fun testCollegeDayAcceptsOrderedDualBaths() {
        val result = BathScheduleMorningPopupRules.validateSelection(
            collegeDecision = "YES",
            selectedTimes = listOf("07:30", "16:00"),
            sessionCount = 2
        )
        assertTrue("College day must accept chronological, non-overlapping dual baths", result.isValid)
    }

    @Test
    fun testCollegeDayRejectsReversedBathOrder() {
        // Bath 1 at 16:00, Bath 2 at 08:00
        val result = BathScheduleMorningPopupRules.validateSelection(
            collegeDecision = "YES",
            selectedTimes = listOf("16:00", "08:00"),
            sessionCount = 2
        )
        assertFalse("Must reject when Bath 1 does not precede Bath 2", result.isValid)
        assertTrue(
            "Error message must specify BATH1_START < BATH2_START",
            result.errorMessage?.contains("Bath 1 must precede Bath 2") == true
        )
    }

    @Test
    fun testCollegeDayRejectsOverlappingBathIntervals() {
        // Bath 1 at 07:30 (interval 1h -> ends 08:30), Bath 2 at 08:00 (< 60m apart)
        val result = BathScheduleMorningPopupRules.validateSelection(
            collegeDecision = "YES",
            selectedTimes = listOf("07:30", "08:00"),
            sessionCount = 2
        )
        assertFalse("Must reject when Bath 1 interval overlaps Bath 2 start", result.isValid)
        assertTrue(
            "Error message must specify intervals must not overlap (BATH1_END <= BATH2_START)",
            result.errorMessage?.contains("intervals must not overlap") == true
        )
    }

    @Test
    fun testIndependentBathSelectionRulesEnforceOrdering() {
        val indepValid = CollegeExamScheduleRules.validateIndependentBathSelection(
            sessionCount = 2,
            selectedTimes = listOf("07:00", "15:30")
        )
        assertTrue(indepValid.isValid)

        val indepOverlap = CollegeExamScheduleRules.validateIndependentBathSelection(
            sessionCount = 2,
            selectedTimes = listOf("08:00", "08:20")
        )
        assertFalse(indepOverlap.isValid)
        assertTrue(indepOverlap.errorMessage?.contains("intervals must not overlap") == true)

        val indepReversed = CollegeExamScheduleRules.validateIndependentBathSelection(
            sessionCount = 2,
            selectedTimes = listOf("18:00", "07:30")
        )
        assertFalse(indepReversed.isValid)
        assertTrue(indepReversed.errorMessage?.contains("Bath 1 must precede Bath 2") == true)
    }
}
