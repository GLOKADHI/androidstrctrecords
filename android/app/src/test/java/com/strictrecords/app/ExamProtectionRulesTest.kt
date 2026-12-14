package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExamProtectionRulesTest {
    private fun snapshot()=JSONObject().put("authority","BACKEND")
        .put("records",JSONArray().put(JSONObject().put("booking_id","exam").put("kind","EXAM").put("status","CONFIRMED").put("version",2)))
        .put("protection_windows",JSONArray().put(JSONObject().put("start_ms",1000L).put("resume_ms",9_001_000L)
            .put("exam_ids",JSONArray().put("exam")).put("versions",JSONObject().put("exam",2))))
    @Test fun exactBoundariesAndOfflineSnapshotRemainStable() {
        val s=snapshot();assertNull(ExamProtectionRules.active(s,999))
        assertNotNull(ExamProtectionRules.active(s,1000));assertNotNull(ExamProtectionRules.active(s,9_000_999))
        assertNull(ExamProtectionRules.active(s,9_001_000))
        assertEquals(9_001_000L,ExamProtectionRules.nextBoundary(s,1000))
        assertEquals(ExamProtectionRules.windows(s),ExamProtectionRules.windows(JSONObject(s.toString())))
    }
    @Test fun UnconfirmedCancelledOrVersionMismatchCannotSuspendMonitoring() {
        val s=snapshot();s.getJSONArray("records").getJSONObject(0).put("status","CANCELLED")
        assertTrue(ExamProtectionRules.windows(s).isEmpty())
        s.getJSONArray("records").getJSONObject(0).put("status","CONFIRMED").put("version",3)
        assertTrue(ExamProtectionRules.windows(s).isEmpty())
        s.put("authority","LOCAL_DRAFT");assertTrue(ExamProtectionRules.windows(s).isEmpty())
    }
    @Test fun InvalidOrIndefiniteIntervalsAreIgnored() {
        val s=snapshot();s.getJSONArray("protection_windows").getJSONObject(0).put("resume_ms",Long.MAX_VALUE)
        assertTrue(ExamProtectionRules.windows(s).isEmpty())
    }
}
