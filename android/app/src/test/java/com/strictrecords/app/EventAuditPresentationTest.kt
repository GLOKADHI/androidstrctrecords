package com.strictrecords.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EventAuditPresentationTest {
    @Test fun readableResetRetainsActualBalancesWithoutExposingTechnicalKeys() {
        val event = JSONObject("""{"event_type":"DAILY_RESET","description":"Automatic daily reset","date":"2026-11-10","points":0,"audit":{"previous_balance":-16,"new_balance":0,"idempotency_key":"internal-key","timezone":"Asia/Kolkata"}}""")
        val original = event.toString()
        val text = EventAuditPresentation.details(event)
        assertTrue(text.contains("Previous balance: -16"))
        assertTrue(text.contains("New balance: 0"))
        assertTrue(text.contains("Points change: 0"))
        assertFalse(text.contains("internal-key"))
        assertFalse(text.contains("idempotency_key"))
        assertEquals(original, event.toString())
    }

    @Test fun missingAuditFieldsDoNotInventBalances() {
        val text = EventAuditPresentation.details(JSONObject().put("event_type", "HOURLY_MISSED").put("points", -8))
        assertTrue(text.contains("Points change: -8"))
        assertFalse(text.contains("Previous balance"))
        assertFalse(text.contains("New balance"))
    }
}
