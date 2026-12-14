package com.strictrecords.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HealthCaptureUploadTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testCaptureItemMetadataParsing() {
        val root = tempFolder.newFolder("health_captures")
        val imgFile = File(root, "health_mi_fitness_1001.png").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        }
        val meta = JSONObject().apply {
            put("capture_id", "cap_1001")
            put("source_app", "EXTERNAL_DISPLAY_MI_FITNESS")
            put("foreground_package", "com.xiaomi.wearable")
            put("captured_at_epoch_ms", 1732250000000L)
            put("sha256", "abc123def456")
            put("uploaded", false)
        }
        File(root, "health_mi_fitness_1001.json").writeText(meta.toString(2))

        val item = HealthCaptureUploadManager.CaptureItem(
            file = imgFile,
            jsonFile = File(root, "health_mi_fitness_1001.json"),
            meta = meta,
            sourceApp = "MI_FITNESS",
            category = null,
            timestamp = 1732250000000L,
            isUploaded = false,
            sha256 = "abc123def456",
            foregroundPackage = "com.xiaomi.wearable"
        )

        assertEquals("MI_FITNESS", item.sourceApp)
        assertFalse(item.isUploaded)
        assertEquals("abc123def456", item.sha256)
        assertEquals("com.xiaomi.wearable", item.foregroundPackage)
    }

    @Test
    fun testMarkCaptureUploaded() {
        val root = tempFolder.newFolder("health_captures_2")
        val imgFile = File(root, "health_mi_1002.png").apply {
            writeBytes(byteArrayOf(9, 8, 7))
        }
        val jsonFile = File(root, "health_mi_1002.json")
        val meta = JSONObject().apply {
            put("capture_id", "cap_1002")
            put("uploaded", false)
        }
        jsonFile.writeText(meta.toString(2))

        val item = HealthCaptureUploadManager.CaptureItem(
            file = imgFile,
            jsonFile = jsonFile,
            meta = meta,
            sourceApp = "MI_FITNESS",
            category = null,
            timestamp = System.currentTimeMillis(),
            isUploaded = false,
            sha256 = "test_sha",
            foregroundPackage = "com.xiaomi.wearable"
        )

        val backendResp = JSONObject().apply {
            put("success", true)
            put("capture_id", "sc_rep_sleep_123")
        }

        HealthCaptureUploadManager.markCaptureUploaded(item, "SLEEP_SUMMARY", backendResp)

        val updatedMeta = JSONObject(jsonFile.readText())
        assertTrue("Capture must be marked uploaded", updatedMeta.optBoolean("uploaded"))
        assertEquals("SLEEP_SUMMARY", updatedMeta.optString("uploaded_category"))
        assertEquals("sc_rep_sleep_123", updatedMeta.optString("backend_capture_id"))
    }

    @Test
    fun testMiFitnessCategoriesCount() {
        val categories = DailyMiFitnessReportManager.CHECKLIST_CATEGORIES
        assertEquals("Must contain 8 checklist categories", 8, categories.size)
        val keys = categories.map { it.first }
        assertTrue(keys.contains("DAILY_OVERVIEW"))
        assertTrue(keys.contains("SLEEP_SUMMARY"))
        assertTrue(keys.contains("STEPS"))
        assertTrue(keys.contains("ACTIVE_CALORIES"))
        assertTrue(keys.contains("TOTAL_CALORIES"))
        assertTrue(keys.contains("HEART_RATE"))
        assertTrue(keys.contains("RESTING_HEART_RATE"))
        assertTrue(keys.contains("EXERCISE_HISTORY"))
    }

    @Test
    fun testInferCategoryFromTriggerMappings() {
        assertEquals(
            "DAILY_OVERVIEW",
            HealthCaptureUploadManager.inferCategoryFromTrigger("MI_FITNESS", "AUTO_NAV_DAILY_OVERVIEW")
        )
        assertEquals(
            "TOTAL_CALORIES",
            HealthCaptureUploadManager.inferCategoryFromTrigger("MI_FITNESS", "AUTO_NAV_LOWER_METRICS")
        )
        assertEquals(
            "ACTIVE_CALORIES",
            HealthCaptureUploadManager.inferCategoryFromTrigger("MI_FITNESS", "AUTO_NAV_CALORIES_BREAKDOWN")
        )
        assertEquals(
            "STEPS",
            HealthCaptureUploadManager.inferCategoryFromTrigger("MI_FITNESS", "AUTO_NAV_STEPS")
        )
        assertEquals(
            "DAILY_OVERVIEW",
            HealthCaptureUploadManager.inferCategoryFromTrigger("SWEATCOIN", "AUTO_ENGINE_DAILY_OVERVIEW")
        )
        assertEquals(
            null,
            HealthCaptureUploadManager.inferCategoryFromTrigger("MI_FITNESS", "FLOATING_TOOLBAR")
        )
        assertEquals(
            null,
            HealthCaptureUploadManager.inferCategoryFromTrigger("MI_FITNESS", "GEMMA_RECOVERY")
        )
    }

    @Test
    fun testDashboardStateParsesGemmaAnalysisAndCompletedStatus() {
        assertTrue(DietHealthDashboardState.isGemmaCompleted("COMPLETED"))
        assertTrue(DietHealthDashboardState.isGemmaCompleted("Complete"))
        assertFalse(DietHealthDashboardState.isGemmaCompleted("PENDING"))

        val miReport = JSONObject("""
            {
              "success": true,
              "gemma_status": "COMPLETED",
              "checklist": [
                {"category": "DAILY_OVERVIEW", "status": "CAPTURED"},
                {"category": "STEPS", "status": "CAPTURED"}
              ],
              "gemma_analysis": {
                "success": true,
                "steps": 6676,
                "active_calories": 1243,
                "heart_rate_avg_bpm": 96,
                "sleep_duration_minutes": 462
              }
            }
        """.trimIndent())

        val miState = DietHealthDashboardState.extractMiFitnessState(
            isInstalled = true,
            installedVersion = "3.0",
            miFitnessReport = miReport,
            syncData = null,
            overviewData = null,
            pendingLocalCaptures = 0
        )
        assertEquals(6676, miState.steps)
        assertEquals(96, miState.heartRateBpm)
        assertEquals(1243, miState.activeCalories)
        assertEquals("7h 42m", miState.sleepDurationText)
        assertEquals("7h 42m", miState.sleepDataStatus)
        assertEquals("Processed (2/8)", miState.evidenceStatus)

        val swReport = JSONObject("""
            {
              "success": true,
              "gemma_status": "COMPLETED",
              "checklist": [
                {"category": "DAILY_OVERVIEW", "status": "CAPTURED"}
              ],
              "gemma_analysis": {
                "success": true,
                "daily_steps": 7747,
                "verified_steps": 7747,
                "total_balance": 861
              }
            }
        """.trimIndent())

        val swState = DietHealthDashboardState.extractSweatcoinState(
            isInstalled = true,
            installedVersion = "2.0",
            sweatcoinReport = swReport,
            overviewData = null,
            pendingLocalCaptures = 0
        )
        assertEquals(7747, swState.dailySteps)
        assertEquals("Processed (1/4)", swState.evidenceStatus)
    }
}
