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
}
