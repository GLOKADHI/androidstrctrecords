package com.strictrecords.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GymModeWeeklyResetTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        GymModeWeeklyResetManager.resetForTesting(context)
    }

    @Test
    fun resetsHeartsOnMondayDec14MidnightAndPreservesPreviousWeekHistory() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        // Sunday 13 Dec 2026 23:55 IST
        val sundayNight = 1797186300000L
        // Monday 14 Dec 2026 00:05 IST
        val mondayMorning = sundayNight + 10 * 60_000L

        val w1 = GymModeWeeklyResetManager.reconcileWeeklyHearts(context, sundayNight, tz)
        assertEquals("2026-12-07", w1.weekMondayIso)
        val afterUse = GymModeWeeklyResetManager.consumeHeart(context, sundayNight)
        assertEquals(2, afterUse.remainingHearts)

        // Cross Monday 14 Dec 2026 00:00 -> fresh 3 hearts, week = 2026-12-14
        val w2 = GymModeWeeklyResetManager.reconcileWeeklyHearts(context, mondayMorning, tz)
        assertEquals("2026-12-14", w2.weekMondayIso)
        assertEquals(3, w2.remainingHearts)
        assertEquals(1, GymModeWeeklyResetManager.getHistory(context).size)

        // Repeated reconciliation on Monday does NOT duplicate or reset again
        GymModeWeeklyResetManager.consumeHeart(context, mondayMorning + 60_000L)
        val w2Again = GymModeWeeklyResetManager.reconcileWeeklyHearts(context, mondayMorning + 120_000L, tz)
        assertEquals(2, w2Again.remainingHearts)
    }

    @Test
    fun weeklyFirstConsumptionAndMondayResetPreservePurchasedHearts() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        // Sunday 13 Dec 2026 23:55 IST
        val sundayNight = 1797186300000L
        // Monday 14 Dec 2026 00:05 IST
        val mondayMorning = sundayNight + 10 * 60_000L

        GymModeWeeklyResetManager.reconcileWeeklyHearts(context, sundayNight, tz)
        val withPurchased = GymModeWeeklyResetManager.addPurchasedHearts(context, 2, sundayNight, tz)
        assertEquals(3, withPurchased.remainingWeeklyHearts)
        assertEquals(2, withPurchased.availablePurchasedHearts)
        assertEquals(5, withPurchased.totalAvailableHearts)

        // 3 weekly-first deductions + 1 purchased deduction: 5 -> 4 -> 3 -> 2 -> 1
        val (s1, src1) = GymModeWeeklyResetManager.consumeHeartWithSource(context, sundayNight + 1_000L, tz)
        assertEquals("WEEKLY_INCLUDED", src1)
        assertEquals(2, s1.remainingWeeklyHearts)
        assertEquals(2, s1.availablePurchasedHearts)
        assertEquals(4, s1.totalAvailableHearts)

        val (s2, src2) = GymModeWeeklyResetManager.consumeHeartWithSource(context, sundayNight + 2_000L, tz)
        assertEquals("WEEKLY_INCLUDED", src2)
        assertEquals(1, s2.remainingWeeklyHearts)
        assertEquals(3, s2.totalAvailableHearts)

        val (s3, src3) = GymModeWeeklyResetManager.consumeHeartWithSource(context, sundayNight + 3_000L, tz)
        assertEquals("WEEKLY_INCLUDED", src3)
        assertEquals(0, s3.remainingWeeklyHearts)
        assertEquals(2, s3.availablePurchasedHearts)
        assertEquals(2, s3.totalAvailableHearts)

        val (s4, src4) = GymModeWeeklyResetManager.consumeHeartWithSource(context, sundayNight + 4_000L, tz)
        assertEquals("PURCHASED", src4)
        assertEquals(0, s4.remainingWeeklyHearts)
        assertEquals(1, s4.availablePurchasedHearts)
        assertEquals(1, s4.totalAvailableHearts)

        // Monday 00:00 reset restores 3 weekly while preserving 1 remaining purchased heart -> 4 total
        val afterReset = GymModeWeeklyResetManager.reconcileWeeklyHearts(context, mondayMorning, tz)
        assertEquals("2026-12-14", afterReset.weekMondayIso)
        assertEquals(3, afterReset.remainingWeeklyHearts)
        assertEquals(0, afterReset.usedWeeklyHearts)
        assertEquals(1, afterReset.availablePurchasedHearts)
        assertEquals(4, afterReset.totalAvailableHearts)
    }
}
