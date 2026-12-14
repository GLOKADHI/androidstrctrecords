package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirebaseSyncArchitectureTest {

    @Test
    fun `firebase config validators enforce valid project, app id, api key, and workspace`() {
        assertTrue(FirebaseConfig.isValidProjectId("strictrecords-prod-1"))
        assertFalse(FirebaseConfig.isValidProjectId("ab"))
        assertFalse(FirebaseConfig.isValidProjectId("Invalid_Caps"))

        assertTrue(FirebaseConfig.isValidApplicationId("1:123456789012:android:abcdef123456"))
        assertFalse(FirebaseConfig.isValidApplicationId("invalid-app-id"))

        assertTrue(FirebaseConfig.isValidApiKey("AIzaSyDummyFirebaseWebApiKey123456"))
        assertFalse(FirebaseConfig.isValidApiKey("short"))
        assertFalse(FirebaseConfig.isValidApiKey("-----BEGIN PRIVATE KEY-----abc"))

        assertEquals("user_lok_01", FirebaseConfig.sanitizeWorkspaceId(" user/lok 01 "))
        assertEquals("user_lok", FirebaseConfig.sanitizeWorkspaceId("   "))
    }

    @Test
    fun `evidence storage path is workspace-scoped and sanitized`() {
        val path = FirebaseStorageClient.buildEvidencePath(
            workspaceOrUserId = "user/lok 1",
            date = "2026-12-08",
            submissionId = "sub:123/abc",
            fileName = "proof.webp"
        )
        assertEquals("evidence/user_lok_1/2026-12-08/sub_123_abc.webp", path)
    }

    @Test
    fun `firestore document id sanitization rejects traversal and slash characters`() {
        assertEquals("sched_2026-12-08", FirebaseFirestoreSyncEngine.sanitizeDocumentId("sched/2026-12-08"))
        assertEquals("doc_1", FirebaseFirestoreSyncEngine.sanitizeDocumentId("."))
        assertEquals("doc_2", FirebaseFirestoreSyncEngine.sanitizeDocumentId(".."))
    }

    @Test
    fun `json to firestore map and back preserves nested structures`() {
        val original = JSONObject().apply {
            put("schedule_id", "sched_1")
            put("points", 25)
            put("is_locked", true)
            put("meta", JSONObject().put("source", "android").put("version", 3))
            put("tags", JSONArray().put("gym").put("bath"))
        }

        val firestoreMap = FirebaseFirestoreSyncEngine.jsonToMap(original)
        val restored = FirebaseFirestoreSyncEngine.mapToJson(firestoreMap)

        assertEquals("sched_1", restored.getString("schedule_id"))
        assertEquals(25L, restored.getLong("points"))
        assertTrue(restored.getBoolean("is_locked"))
        assertEquals("android", restored.getJSONObject("meta").getString("source"))
        assertEquals("gym", restored.getJSONArray("tags").getString(0))
        assertEquals("bath", restored.getJSONArray("tags").getString(1))
    }

    @Test
    fun `public backend firebase config validation rejects missing or invalid keys`() {
        assertTrue(FirebaseConfig.isValidProjectId("strictrecords-auto"))
        assertTrue(FirebaseConfig.isValidApiKey("AIzaSyDummyFirebaseWebApiKey123456"))
        assertFalse(FirebaseConfig.isValidProjectId(""))
    }
}
