package com.strictrecords.app
import org.junit.Assert.*
import org.junit.Test

class WindowStateRulesTest {
    @Test fun boundariesDoNotInventApproval() {
        assertEquals("UPCOMING", WindowStateRules.state("BLOCKED_WAKEUP", 99, 100, 200, false))
        assertEquals("OPEN", WindowStateRules.state("BLOCKED_WAKEUP", 100, 100, 200, false))
        assertEquals("EXPIRED", WindowStateRules.state("BLOCKED_WAKEUP", 200, 100, 200, false))
        assertEquals("MISSED", WindowStateRules.state("UPCOMING", 200, 100, 200))
    }
    @Test fun recordedStatesSurviveDeadline() {
        for (saved in listOf("SUBMITTED", "PENDING_SYNC", "VERIFIED", "REJECTED", "EXCUSED"))
            assertEquals(saved, WindowStateRules.state(saved, 1000, 100, 200, false))
    }
    @Test fun cutoffIs0900HolidayAnd1100College() {
        assertFalse(WindowStateRules.wakeUpWindowOpen(419, isCollegeDay = false))
        assertTrue(WindowStateRules.wakeUpWindowOpen(420, isCollegeDay = false))
        assertTrue(WindowStateRules.wakeUpWindowOpen(539, isCollegeDay = false))
        assertFalse(WindowStateRules.wakeUpWindowOpen(540, isCollegeDay = false))

        assertTrue(WindowStateRules.wakeUpWindowOpen(540, isCollegeDay = true))
        assertTrue(WindowStateRules.wakeUpWindowOpen(659, isCollegeDay = true))
        assertFalse(WindowStateRules.wakeUpWindowOpen(660, isCollegeDay = true))
        assertEquals("07:00 AM – 09:00 AM", WindowStateRules.wakeUpWindowLabel12h(false))
        assertEquals("07:00 AM – 11:00 AM", WindowStateRules.wakeUpWindowLabel12h(true))
    }
}
