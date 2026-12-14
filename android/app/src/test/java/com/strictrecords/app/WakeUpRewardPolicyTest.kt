package com.strictrecords.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WakeUpRewardPolicyTest {

    @Test
    fun enforcesExactWakeUpBoundaryTiersUpTo11Am() {
        val d = "2026-12-14"

        // 8:59 AM -> 15 points
        val r859 = WakeUpRewardPolicy.evaluateForLocalTime(d, 8, 59, "child_1")
        assertEquals(15, r859.pointsAwarded)
        assertTrue(r859.windowOpen)

        // 9:00 AM -> 15 points
        val r900 = WakeUpRewardPolicy.evaluateForLocalTime(d, 9, 0, "child_1")
        assertEquals(15, r900.pointsAwarded)
        assertTrue(r900.windowOpen)

        // 9:01 AM -> 10 points
        val r901 = WakeUpRewardPolicy.evaluateForLocalTime(d, 9, 1, "child_1")
        assertEquals(10, r901.pointsAwarded)
        assertTrue(r901.windowOpen)

        // 10:00 AM -> 10 points
        val r1000 = WakeUpRewardPolicy.evaluateForLocalTime(d, 10, 0, "child_1")
        assertEquals(10, r1000.pointsAwarded)
        assertTrue(r1000.windowOpen)

        // 10:01 AM -> 5 points
        val r1001 = WakeUpRewardPolicy.evaluateForLocalTime(d, 10, 1, "child_1")
        assertEquals(5, r1001.pointsAwarded)
        assertTrue(r1001.windowOpen)

        // 11:00 AM -> 5 points
        val r1100 = WakeUpRewardPolicy.evaluateForLocalTime(d, 11, 0, "child_1")
        assertEquals(5, r1100.pointsAwarded)
        assertTrue(r1100.windowOpen)

        // 11:01 AM -> 0 points ("Wake-Up Reward Window Closed"), never negative
        val r1101 = WakeUpRewardPolicy.evaluateForLocalTime(d, 11, 1, "child_1")
        assertEquals(0, r1101.pointsAwarded)
        assertFalse(r1101.windowOpen)
        assertEquals(WakeUpRewardPolicy.WINDOW_CLOSED_LABEL, r1101.statusLabel)

        // Idempotency key is stable per calendar day + account
        assertEquals("wakeup_award_child_1_2026-12-14", r859.idempotencyKey)
        assertEquals(r859.idempotencyKey, r1001.idempotencyKey)
    }
}
