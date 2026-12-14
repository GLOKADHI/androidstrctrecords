package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FamilyModeRulesTest {

    private fun sampleSessionJson(
        status: String = FamilyModeRules.STATUS_ACTIVE,
        startMs: Long = 1_000_000L,
        endMs: Long = 1_000_000L + (90 * 60 * 1000L) // 90 min session
    ): JSONObject {
        return JSONObject().apply {
            put("session_id", "fms-test123456")
            put("account_id", "user_lok")
            put("date", "2026-11-13")
            put("start_time", "2026-11-13T13:10:00+05:30")
            put("end_time", "2026-11-13T14:40:00+05:30")
            put("start_ms", startMs)
            put("end_ms", endMs)
            put("duration_minutes", 90)
            put("description", "Family Lunch & Time")
            put("microphone_requirement", "REQUIRED")
            put("microphone_status", FamilyModeRules.MIC_ENABLED)
            put("pc_device_id", "windows_lok_pc")
            put("pc_device_name", "Lok PC")
            put("pc_monitoring_enabled", 1)
            put("status", status)
            put("interruption_json", "{}")
            put("affected_slots_json", JSONArray().apply {
                put(JSONObject().apply {
                    put("slot_code", "13:00-14:00")
                    put("activity_id", "ACT-20261113-1400-HOURLY")
                    put("date", "2026-11-13")
                    put("slot_start_ms", startMs - (10 * 60 * 1000L))
                    put("slot_end_ms", startMs + (50 * 60 * 1000L))
                    put("classification", "FAMILY_TIME")
                })
                put(JSONObject().apply {
                    put("slot_code", "14:00-15:00")
                    put("activity_id", "ACT-20261113-1500-HOURLY")
                    put("date", "2026-11-13")
                    put("slot_start_ms", startMs + (50 * 60 * 1000L))
                    put("slot_end_ms", startMs + (110 * 60 * 1000L))
                    put("classification", "FAMILY_TIME")
                })
            }.toString())
            put("policy_version", 1)
        }
    }

    @Test
    fun testSessionParsingAndActiveInterval() {
        val start = 10_000_000L
        val end = start + (90 * 60 * 1000L)
        val json = sampleSessionJson(FamilyModeRules.STATUS_ACTIVE, start, end)
        val session = FamilyModeRules.parseSession(json)
        assertNotNull(session)
        assertEquals("fms-test123456", session?.sessionId)
        assertEquals(90, session?.durationMinutes)
        assertEquals(FamilyModeRules.MIC_ENABLED, session?.microphoneStatus)

        // Boundary checks
        assertFalse(FamilyModeRules.isActive(session, start - 1))
        assertTrue(FamilyModeRules.isActive(session, start))
        assertTrue(FamilyModeRules.isActive(session, start + 1000))
        assertTrue(FamilyModeRules.isActive(session, end - 1))
        assertFalse(FamilyModeRules.isActive(session, end))
        assertFalse(FamilyModeRules.isActive(session, end + 1000))
    }

    @Test
    fun testRemainingAndProgressMath() {
        val start = 1_000_000L
        val durationMs = 60 * 60 * 1000L // 60 min
        val end = start + durationMs
        val json = sampleSessionJson(FamilyModeRules.STATUS_ACTIVE, start, end)
        val session = FamilyModeRules.parseSession(json)!!

        assertEquals(durationMs, FamilyModeRules.remainingMs(session, start))
        assertEquals(durationMs / 2, FamilyModeRules.remainingMs(session, start + durationMs / 2))
        assertEquals(0L, FamilyModeRules.remainingMs(session, end))
        assertEquals(0L, FamilyModeRules.remainingMs(session, end + 5000))

        assertEquals(0.0f, FamilyModeRules.progress(session, start), 0.001f)
        assertEquals(0.5f, FamilyModeRules.progress(session, start + durationMs / 2), 0.001f)
        assertEquals(1.0f, FamilyModeRules.progress(session, end), 0.001f)
    }

    @Test
    fun testFormattingHelpers() {
        assertEquals("00:04", FamilyModeRules.formatRemaining(4 * 1000L))
        assertEquals("05:30", FamilyModeRules.formatRemaining((5 * 60 + 30) * 1000L))
        assertEquals("01:25:30", FamilyModeRules.formatRemaining((1 * 3600 + 25 * 60 + 30) * 1000L))

        assertEquals("of 10 min", FamilyModeRules.formatDurationSubtitle(10))
        assertEquals("of 1 hr", FamilyModeRules.formatDurationSubtitle(60))
        assertEquals("of 1h 30m", FamilyModeRules.formatDurationSubtitle(90))
    }

    @Test
    fun testInterruptionParsing() {
        val json = sampleSessionJson(FamilyModeRules.STATUS_INTERRUPTED_PC_ACTIVITY)
        val interruptJson = JSONObject().apply {
            put("interruption_id", "fmi-998877")
            put("timestamp", "2026-11-13T14:10:00+05:30")
            put("process_name", "chrome.exe")
            put("window_title", "YouTube - Google Chrome")
            put("pid", 5432)
            put("idle_seconds", 0.5)
            put("pc_device_id", "windows_lok_pc")
            put("pc_device_name", "Lok PC")
            put("reason", "Interactive PC activity detected")
        }
        json.put("interruption_json", interruptJson.toString())

        val session = FamilyModeRules.parseSession(json)!!
        val interruption = FamilyModeRules.parseInterruption(session)

        assertNotNull(interruption)
        assertEquals("fmi-998877", interruption?.interruptionId)
        assertEquals("chrome.exe", interruption?.processName)
        assertEquals("YouTube - Google Chrome", interruption?.windowTitle)
        assertEquals(5432, interruption?.pid)
        assertEquals("windows_lok_pc", interruption?.pcDeviceId)
    }

    @Test
    fun testInterruptionSlotClassificationReconciliation() {
        // Family Mode from 13:10 to 14:40
        // Slot 1: 13:00 - 14:00 (ends at 14:00)
        // Slot 2: 14:00 - 15:00 (ends at 15:00)
        // Slot 3: 15:00 - 16:00 (future slot)
        val t1300 = 13 * 3600 * 1000L
        val t1400 = 14 * 3600 * 1000L
        val t1500 = 15 * 3600 * 1000L
        val t1600 = 16 * 3600 * 1000L

        val slots = listOf(
            FamilyModeRules.SlotClassification("13:00-14:00", "ACT-1", "2026-11-13", t1300, t1400, "FAMILY_TIME"),
            FamilyModeRules.SlotClassification("14:00-15:00", "ACT-2", "2026-11-13", t1400, t1500, "FAMILY_TIME"),
            FamilyModeRules.SlotClassification("15:00-16:00", "ACT-3", "2026-11-13", t1500, t1600, "FAMILY_TIME")
        )

        // Interruption occurs at 14:10:00 (14.167 hrs)
        val interruptMs = (14 * 3600 + 10 * 60) * 1000L

        val reconciled = FamilyModeRules.reconcileInterruptionSlots(slots, interruptMs)
        assertEquals(3, reconciled.size)

        // Slot 1 (13:00-14:00) ended before 14:10 -> remains FAMILY_TIME
        assertEquals("FAMILY_TIME", reconciled[0].classification)

        // Slot 2 (14:00-15:00) was active when interruption occurred -> FAMILY_TIME_INTERRUPTED
        assertEquals("FAMILY_TIME_INTERRUPTED", reconciled[1].classification)

        // Slot 3 (15:00-16:00) is in the future -> RESTORED
        assertEquals("RESTORED", reconciled[2].classification)
    }
}
