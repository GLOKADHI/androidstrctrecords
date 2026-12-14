package com.strictrecords.app

import org.junit.Assert.*
import org.junit.Test

class StrictHourlyWidgetTest {

    @Test
    fun testUpcomingStateProperties() {
        val now = 10_000_000L
        val wStart = now + 600_000L
        val wEnd = wStart + 600_000L

        val data = StrictHourlyWidgetData(
            state = HourlyWidgetState.UPCOMING,
            activityId = "ACT-1200",
            title = "Hourly Discipline Check",
            slotDisplay = "12:00 PM – 1:00 PM",
            windowOpenMs = wStart,
            windowCloseMs = wEnd,
            countdownTargetMs = wStart,
            countdownPrefix = "OPENS IN",
            proofStatusText = "Proof window opens at 12:50 PM",
            badgeText = "NEXT HOURLY CHECK",
            badgeColor = "#38BDF8",
            nextActivityText = "Next: 1:00 PM – 2:00 PM Focus Check",
            deadlineText = "Deadline: 1:00 PM",
            progressPercent = 50,
            isPendingSync = false,
            hasActiveWindow = false
        )

        assertEquals(HourlyWidgetState.UPCOMING, data.state)
        assertEquals("OPENS IN", data.countdownPrefix)
        assertEquals(wStart, data.countdownTargetMs)
        assertFalse(data.hasActiveWindow)
        assertTrue(data.countdownTargetMs > now)
    }

    @Test
    fun testOpenNowStateProperties() {
        val now = 10_000_000L
        val wStart = now - 100_000L
        val wEnd = now + 500_000L

        val data = StrictHourlyWidgetData(
            state = HourlyWidgetState.OPEN_NOW,
            activityId = "ACT-1200",
            title = "Hourly Discipline Check",
            slotDisplay = "12:00 PM – 1:00 PM",
            windowOpenMs = wStart,
            windowCloseMs = wEnd,
            countdownTargetMs = wEnd,
            countdownPrefix = "CLOSES IN",
            proofStatusText = "Proof window open now · Closes at 1:00 PM",
            badgeText = "PROOF WINDOW OPEN",
            badgeColor = "#00E5FF",
            nextActivityText = "Next: 1:00 PM – 2:00 PM Focus Check",
            deadlineText = "Deadline: 1:00 PM",
            progressPercent = 85,
            isPendingSync = false,
            hasActiveWindow = true
        )

        assertEquals(HourlyWidgetState.OPEN_NOW, data.state)
        assertEquals("CLOSES IN", data.countdownPrefix)
        assertEquals(wEnd, data.countdownTargetMs)
        assertTrue(data.hasActiveWindow)
        assertTrue(data.countdownTargetMs > now)
    }

    @Test
    fun testVerifiedStateProperties() {
        val data = StrictHourlyWidgetData(
            state = HourlyWidgetState.VERIFIED,
            activityId = "ACT-1200",
            title = "Hourly Discipline Check",
            slotDisplay = "12:00 PM – 1:00 PM",
            windowOpenMs = 10_000_000L,
            windowCloseMs = 10_600_000L,
            countdownTargetMs = 0L,
            countdownPrefix = "",
            proofStatusText = "Check completed & verified (+8 pts)",
            badgeText = "✓ VERIFIED",
            badgeColor = "#22C55E",
            nextActivityText = "Next: 1:00 PM – 2:00 PM Focus Check",
            deadlineText = "Completed at 1:00 PM",
            progressPercent = 100,
            isPendingSync = false,
            hasActiveWindow = false
        )

        assertEquals(HourlyWidgetState.VERIFIED, data.state)
        assertEquals(0L, data.countdownTargetMs)
        assertEquals("✓ VERIFIED", data.badgeText)
        assertFalse(data.hasActiveWindow)
    }

    @Test
    fun testMissedStateProperties() {
        val data = StrictHourlyWidgetData(
            state = HourlyWidgetState.MISSED,
            activityId = "ACT-1200",
            title = "Hourly Discipline Check",
            slotDisplay = "12:00 PM – 1:00 PM",
            windowOpenMs = 10_000_000L,
            windowCloseMs = 10_600_000L,
            countdownTargetMs = 0L,
            countdownPrefix = "",
            proofStatusText = "Window closed at 1:00 PM · Missed",
            badgeText = "CHECK MISSED",
            badgeColor = "#EF4444",
            nextActivityText = "Next: 1:00 PM – 2:00 PM Focus Check",
            deadlineText = "Closed at 1:00 PM",
            progressPercent = 100,
            isPendingSync = false,
            hasActiveWindow = false
        )

        assertEquals(HourlyWidgetState.MISSED, data.state)
        assertEquals(0L, data.countdownTargetMs)
        assertEquals("CHECK MISSED", data.badgeText)
        assertEquals("#EF4444", data.badgeColor)
    }

    @Test
    fun testAllClosedStateProperties() {
        val data = StrictHourlyWidgetData(
            state = HourlyWidgetState.ALL_CLOSED,
            activityId = null,
            title = "Hourly Discipline Check",
            slotDisplay = "Completed for today",
            windowOpenMs = 0L,
            windowCloseMs = 0L,
            countdownTargetMs = 0L,
            countdownPrefix = "",
            proofStatusText = "No further hourly checks today",
            badgeText = "DAY COMPLETE",
            badgeColor = "#38BDF8",
            nextActivityText = "All routines completed",
            deadlineText = "All windows closed",
            progressPercent = 100,
            isPendingSync = false,
            hasActiveWindow = false
        )

        assertEquals(HourlyWidgetState.ALL_CLOSED, data.state)
        assertEquals(0L, data.countdownTargetMs)
        assertNull(data.activityId)
    }

    @Test
    fun testPendingSyncIndicator() {
        val data = StrictHourlyWidgetData(
            state = HourlyWidgetState.UPCOMING,
            activityId = "ACT-1200",
            title = "Hourly Discipline Check",
            slotDisplay = "12:00 PM – 1:00 PM",
            windowOpenMs = 10_000_000L,
            windowCloseMs = 10_600_000L,
            countdownTargetMs = 10_000_000L,
            countdownPrefix = "OPENS IN",
            proofStatusText = "Proof window opens at 12:50 PM",
            badgeText = "NEXT HOURLY CHECK",
            badgeColor = "#38BDF8",
            nextActivityText = null,
            deadlineText = "Deadline: 1:00 PM",
            progressPercent = 40,
            isPendingSync = true,
            hasActiveWindow = false
        )

        assertTrue(data.isPendingSync)
    }
}
