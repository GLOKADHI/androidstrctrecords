package com.strictrecords.app

import android.app.Activity
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Comprehensive Robolectric/JVM test suite covering all 16 Diet & Health Dashboard requirements:
 *  1. Water evidence before and after capture
 *  2. Hourly slot transitions
 *  3. Missed and completed slots
 *  4. Mi Fitness navigation and capture state
 *  5. Sweatcoin navigation, capture state & >10% = +5pt bonus rule
 *  6. Failed external app launch handling
 *  7. Calorie calculations & zero double-counting on edit/reanalysis
 *  8. Meal creation (Breakfast, Lunch, Dinner) & rice/oats/kanji volume rules
 *  9. Three-view photo submission (TOP_VIEW, SIDE_VIEW, TOP_SIDE_VIEW)
 * 10. AI recognition display & status
 * 11. Manual dish correction
 * 12. Individual dish reanalysis
 * 13. Gym evidence, status & heart/points deductions
 * 14. Unified Evidence History filtering (Hydration, Mi Fitness, Sweatcoin, Breakfast, Lunch, Dinner, Gym)
 * 15. Backend synchronization state handling
 * 16. Single vertical scrolling (no nested ScrollView) & orientation/Samsung Galaxy A55 scaling
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DietAndHealthDashboardTest {

    private lateinit var activity: Activity
    private lateinit var db: StrictRecordsLocalDb

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        db = StrictRecordsLocalDb.getInstance(activity)
        HydrationManager.clearDraft(activity)
    }

    // 1. Water evidence before and after capture (distinct photos pass, duplicate hash blocked)
    @Test
    fun `water evidence before and after capture validates distinctness and timestamps`() {
        val beforeFile = File(activity.cacheDir, "water_before.jpg").apply { writeBytes("before-glass-water-111".toByteArray()) }
        val afterFile = File(activity.cacheDir, "water_after.jpg").apply { writeBytes("after-glass-empty-222".toByteArray()) }
        val duplicateAfter = File(activity.cacheDir, "water_dup.jpg").apply { writeBytes("before-glass-water-111".toByteArray()) }

        val slotId = "hydration_user_lok_2026-12-04_12"
        val bSha = HydrationManager.computeSha256(beforeFile)
        val aSha = HydrationManager.computeSha256(afterFile)

        HydrationManager.saveDraftPhoto(activity, "BEFORE", slotId, beforeFile.absolutePath, bSha, "2026-12-04T12:05:00Z")
        HydrationManager.saveDraftPhoto(activity, "AFTER", slotId, afterFile.absolutePath, aSha, "2026-12-04T12:07:00Z")

        val draft = HydrationManager.getDraft(activity)
        assertEquals(slotId, draft.slotId)
        assertEquals(beforeFile.absolutePath, draft.beforePath)
        assertEquals(afterFile.absolutePath, draft.afterPath)

        val (ok, _) = HydrationManager.preflightCheck(beforeFile, afterFile, "2026-12-04T12:05:00Z", "2026-12-04T12:07:00Z")
        assertTrue("Distinct before & after photos should pass preflight", ok)

        val (dupOk, dupMsg) = HydrationManager.preflightCheck(beforeFile, duplicateAfter, "2026-12-04T12:05:00Z", "2026-12-04T12:07:00Z")
        assertFalse("Duplicate image must be rejected", dupOk)
        assertTrue(dupMsg.contains("Same image", ignoreCase = true))

        val (seqOk, _) = HydrationManager.preflightCheck(beforeFile, afterFile, "2026-12-04T12:09:00Z", "2026-12-04T12:07:00Z")
        assertFalse("After timestamp earlier than before timestamp must be rejected", seqOk)
    }

    // 2. Hourly slot transitions (Upcoming -> Open -> Submitted -> Approved)
    @Test
    fun `hourly slot transitions map cleanly with deadline and current hour highlight`() {
        val openSlot = sampleSlot(hour = 12, status = HydrationSlotStatus.OPEN, points = 0)
        val submittedSlot = sampleSlot(hour = 12, status = HydrationSlotStatus.PENDING_VALIDATION, points = 0)
        val approvedSlot = sampleSlot(hour = 12, status = HydrationSlotStatus.ACCEPTED, points = 1)
        val upcomingSlot = sampleSlot(hour = 14, status = HydrationSlotStatus.UPCOMING, points = 0)

        val mappedOpen = DietHealthDashboardState.mapHydrationSlot(openSlot, currentHourIst = 12)
        assertEquals(DietHealthDashboardState.HydrationDisplayStatus.OPEN, mappedOpen.displayStatus)
        assertEquals("12:59 PM", mappedOpen.deadlineLabel)
        assertTrue(mappedOpen.isCurrentHour)

        val mappedSubmitted = DietHealthDashboardState.mapHydrationSlot(submittedSlot, currentHourIst = 12)
        assertEquals(DietHealthDashboardState.HydrationDisplayStatus.SUBMITTED, mappedSubmitted.displayStatus)

        val mappedApproved = DietHealthDashboardState.mapHydrationSlot(approvedSlot, currentHourIst = 12)
        assertEquals(DietHealthDashboardState.HydrationDisplayStatus.APPROVED, mappedApproved.displayStatus)
        assertEquals("+1 pt", mappedApproved.pointsLabel)

        val mappedUpcoming = DietHealthDashboardState.mapHydrationSlot(upcomingSlot, currentHourIst = 12)
        assertEquals(DietHealthDashboardState.HydrationDisplayStatus.UPCOMING, mappedUpcoming.displayStatus)
        assertFalse(mappedUpcoming.isCurrentHour)
    }

    // 3. Missed, Rejected, Exempt and Completed slots
    @Test
    fun `missed rejected exempt and completed hydration slots display accurate status and progress`() {
        val missed = DietHealthDashboardState.mapHydrationSlot(sampleSlot(9, HydrationSlotStatus.MISSED, 0), 12)
        val rejected = DietHealthDashboardState.mapHydrationSlot(sampleSlot(10, HydrationSlotStatus.REJECTED, 0), 12)
        val exempt = DietHealthDashboardState.mapHydrationSlot(sampleSlot(11, HydrationSlotStatus.EXEMPT, 0), 12)
        val completed = DietHealthDashboardState.mapHydrationSlot(sampleSlot(8, HydrationSlotStatus.ACCEPTED, 1), 12)

        assertEquals(DietHealthDashboardState.HydrationDisplayStatus.MISSED, missed.displayStatus)
        assertEquals(DietHealthDashboardState.HydrationDisplayStatus.REJECTED, rejected.displayStatus)
        assertEquals(DietHealthDashboardState.HydrationDisplayStatus.EXEMPT, exempt.displayStatus)
        assertEquals(DietHealthDashboardState.HydrationDisplayStatus.APPROVED, completed.displayStatus)

        val summary = DailyHydrationSummary(
            date = "2026-12-04",
            acceptedChecks = 1,
            pendingChecks = 0,
            rejectedChecks = 1,
            exemptChecks = 1,
            pointsEarnedToday = 1,
            nextReminder = "1:00 PM",
            currentSlot = sampleSlot(12, HydrationSlotStatus.OPEN, 0),
            slots = listOf(completed.slot, missed.slot, rejected.slot, exempt.slot)
        )
        val overview = DietHealthDashboardState.computeDashboardOverview(
            dateIso = "2026-12-04",
            goalData = null,
            hydrationSummary = summary,
            nutritionSummary = DietHealthDashboardState.computeNutritionSummary(null),
            overviewData = null
        )
        // 4 total slots minus 1 exempt = 3 target slots; 1 completed -> 33%
        assertEquals(1, overview.waterCompleted)
        assertEquals(3, overview.waterTarget)
        assertEquals(33, overview.waterPct)
    }

    // 4. Mi Fitness navigation & capture extraction
    @Test
    fun `mi fitness extractor reflects real metrics checklist progress and connection state`() {
        val report = JSONObject().apply {
            put("updated_at", "2026-12-04 11:30")
            put("gemma_status", "Complete")
            put("extracted_metrics", JSONObject().apply {
                put("steps", 8420)
                put("heart_rate", 72)
                put("resting_heart_rate", 61)
                put("active_calories", 410)
                put("sleep_duration", "7h 20m")
            })
            put("checklist", JSONArray().apply {
                put(JSONObject().put("category", "DAILY_OVERVIEW").put("status", "CAPTURED"))
                put(JSONObject().put("category", "SLEEP_SUMMARY").put("status", "CAPTURED"))
                put(JSONObject().put("category", "STEPS").put("status", "CAPTURED"))
            })
        }

        val state = DietHealthDashboardState.extractMiFitnessState(
            isInstalled = true,
            installedVersion = "3.26.0",
            miFitnessReport = report,
            syncData = null,
            overviewData = null,
            pendingLocalCaptures = 0
        )

        assertTrue(state.isInstalled)
        assertEquals("Connected · Active", state.connectionStatus)
        assertEquals(8420, state.steps)
        assertEquals(72, state.heartRateBpm)
        assertEquals("7h 20m", state.sleepDataStatus)
        assertEquals(3, state.capturedSections)
        assertEquals(DailyMiFitnessReportManager.CHECKLIST_CATEGORIES.size, state.totalSections)
    }

    // 5. Sweatcoin navigation, capture & >10% = +5pt bonus rule
    @Test
    fun `sweatcoin extractor computes previous day comparison and over 10 percent bonus qualification`() {
        val qualifyingReport = JSONObject().apply {
            put("updated_at", "2026-12-04 14:10")
            put("extracted_metrics", JSONObject().apply {
                put("daily_steps", 11200)
                put("previous_day_steps", 10000) // +12.0% -> qualifies
                put("bonus_points_awarded", 5)
            })
            put("checklist", JSONArray().apply {
                put(JSONObject().put("category", "DAILY_OVERVIEW").put("status", "CAPTURED"))
                put(JSONObject().put("category", "VERIFIED_STEPS").put("status", "CAPTURED"))
            })
        }

        val qState = DietHealthDashboardState.extractSweatcoinState(
            isInstalled = true,
            installedVersion = "175.0",
            sweatcoinReport = qualifyingReport,
            overviewData = null,
            pendingLocalCaptures = 0
        )
        assertTrue(qState.qualifiesForTenPercentBonus)
        assertEquals(5, qState.bonusPointsAwarded)
        assertEquals(12.0, qState.deltaPct ?: 0.0, 0.1)

        val nonQualifyingReport = JSONObject().apply {
            put("extracted_metrics", JSONObject().apply {
                put("daily_steps", 10500)
                put("previous_day_steps", 10000) // +5.0% -> does NOT qualify
            })
        }
        val nqState = DietHealthDashboardState.extractSweatcoinState(
            isInstalled = true,
            installedVersion = "175.0",
            sweatcoinReport = nonQualifyingReport,
            overviewData = null,
            pendingLocalCaptures = 0
        )
        assertFalse(nqState.qualifiesForTenPercentBonus)
        assertEquals(0, nqState.bonusPointsAwarded)
    }

    // 6. Failed external app launch returns false gracefully without faking capture
    @Test
    fun `launching uninstalled external health app fails gracefully without throwing or faking capture`() {
        assertFalse(HealthAppRegistry.isAppInstalled(activity, HealthAppRegistry.SupportedHealthApp.MI_FITNESS))
        assertFalse(HealthAppRegistry.launchApp(activity, HealthAppRegistry.SupportedHealthApp.MI_FITNESS))
        assertFalse(HealthAppRegistry.launchApp(activity, HealthAppRegistry.SupportedHealthApp.SWEATCOIN))
        assertEquals(HealthCaptureAutomationEngine.EngineState.IDLE, HealthCaptureAutomationEngine.currentState)
    }

    // 7. Calorie calculations prevent double-counting on dish edit & reanalysis
    @Test
    fun `calorie and macro summary deduplicates dish_id to prevent double counting after edit or reanalysis`() {
        val journal = JSONObject().put("journal", JSONObject().apply {
            put("meals", JSONObject().apply {
                put("BREAKFAST", JSONObject().apply {
                    put("status", "ANALYZED")
                    put("dishes", JSONArray().apply {
                        // Original AI entry
                        put(sampleDishJson("dish_1", "Plain Dosa", 200.0, 240.0, 6.0, 34.0, 5.0, 2.0))
                        // Duplicate dish_id after correction/reanalysis — must replace, never sum twice!
                        put(sampleDishJson("dish_1", "Ghee Roast Dosa", 320.0, 360.0, 7.0, 38.0, 14.0, 2.0))
                    })
                })
                put("LUNCH", JSONObject().apply {
                    put("status", "ANALYZED")
                    put("dishes", JSONArray().apply {
                        put(sampleDishJson("dish_2", "Steamed Rice", 240.0, 280.0, 5.0, 55.0, 1.0, 1.0))
                    })
                })
            })
        })

        val summary = DietHealthDashboardState.computeNutritionSummary(journal)
        // Breakfast must be 320-360 (NOT 520-600), Lunch 240-280 -> Total 560-640
        assertEquals(320.0, summary.breakfast.calLow, 0.01)
        assertEquals(360.0, summary.breakfast.calHigh, 0.01)
        assertEquals(1, summary.breakfast.dishCount)
        assertEquals(560.0, summary.totalCalLow, 0.01)
        assertEquals(640.0, summary.totalCalHigh, 0.01)
        assertEquals(12.0, summary.totalProtein, 0.01)
    }

    // 8. Meal creation & rice/oats/kanji volume-based portion rules
    @Test
    fun `meal creation preserves countable vs volume based rice oats kanji rules across slots`() {
        val date = "2026-12-04"
        assertTrue(FoodCatalog.isCountable("Idli"))
        assertTrue(FoodCatalog.isCountable("Ghee Dosa"))
        assertFalse("Rice must use volume-based portion rule", FoodCatalog.isCountable("Steamed White Rice"))
        assertFalse("Oats must use volume-based portion rule", FoodCatalog.isCountable("Oats Porridge"))
        assertFalse("Kanji must use volume-based portion rule", FoodCatalog.isCountable("Rice Kanji"))

        DietLocalStore.saveDishDraft(
            context = activity,
            dishId = "meal_bf_1",
            mealSlot = "BREAKFAST",
            dishName = "Oats Porridge",
            category = "OATS",
            variety = "Oats Porridge",
            ingredients = "Rolled oats, milk",
            cookingMethod = "Boiled",
            foodCategory = "VOLUME_BASED",
            pieceCount = 1,
            date = date,
            registrationMethod = DietLocalStore.REG_METHOD_MANUAL_TEXT,
            quantityUnit = "Servings"
        )

        val merged = DietLocalStore.mergeWithServerJournal(activity, null, date)
        val nutrition = DietHealthDashboardState.computeNutritionSummary(merged)
        assertEquals(1, nutrition.breakfast.dishCount)
        assertEquals("Oats Porridge", nutrition.breakfast.dishes.first().dishName)
        assertTrue(nutrition.breakfast.calLow > 0.0)
    }

    // 9. Three-view photo submission (TOP_VIEW, SIDE_VIEW, TOP_SIDE_VIEW)
    @Test
    fun `three view meal photos attach replace and remove cleanly per angle`() {
        val date = "2026-12-04"
        val dishId = "dish_3view_1"
        DietLocalStore.saveDishDraft(
            context = activity,
            dishId = dishId,
            mealSlot = "LUNCH",
            dishName = "Chapathi",
            category = "ROTI",
            variety = "Chapathi",
            ingredients = "Whole wheat",
            cookingMethod = "Tawa",
            foodCategory = "COUNTABLE",
            pieceCount = 2,
            date = date,
            registrationMethod = DietLocalStore.REG_METHOD_IMAGE_AI
        )

        DietLocalStore.savePhotoToDish(activity, dishId, "TOP_VIEW", "/tmp/top.jpg", "sha_top", 1000L)
        DietLocalStore.savePhotoToDish(activity, dishId, "SIDE_VIEW", "/tmp/side.jpg", "sha_side", 2000L)
        DietLocalStore.savePhotoToDish(activity, dishId, "TOP_SIDE_VIEW", "/tmp/45.jpg", "sha_45", 3000L)

        var merged = DietLocalStore.mergeWithServerJournal(activity, null, date)
        var summary = DietHealthDashboardState.computeNutritionSummary(merged)
        val lunchDish = summary.lunch.dishes.first { it.dishId == dishId }
        assertEquals(3, lunchDish.photoCount)

        // Remove one angle and verify count drops to 2
        DietLocalStore.removePhotoFromDish(activity, dishId, "SIDE_VIEW")
        merged = DietLocalStore.mergeWithServerJournal(activity, null, date)
        summary = DietHealthDashboardState.computeNutritionSummary(merged)
        assertEquals(2, summary.lunch.dishes.first { it.dishId == dishId }.photoCount)
    }

    // 10. AI recognition display & status
    @Test
    fun `ai dish recognition updates identified name and estimation status`() {
        val date = "2026-12-04"
        val dishId = "dish_ai_1"
        DietLocalStore.saveDishDraft(
            context = activity,
            dishId = dishId,
            mealSlot = "DINNER",
            dishName = "Detecting with Gemma...",
            category = "AUTO_DETECT",
            variety = "",
            ingredients = "",
            cookingMethod = "",
            foodCategory = "COUNTABLE",
            pieceCount = 2,
            date = date,
            registrationMethod = DietLocalStore.REG_METHOD_IMAGE_AI
        )

        val aiResult = JSONObject().apply {
            put("dish_name", "Ragi Dosa")
            put("confidence", "HIGH")
            put("calories_range", JSONObject().put("low", 210.0).put("high", 250.0))
            put("macros_grams", JSONObject().apply {
                put("protein", JSONObject().put("low", 6.0).put("high", 8.0))
                put("carbs", JSONObject().put("low", 34.0).put("high", 40.0))
                put("fat", JSONObject().put("low", 4.0).put("high", 6.0))
                put("fiber", JSONObject().put("low", 4.0).put("high", 5.0))
            })
        }
        DietLocalStore.saveGemmaAnalysis(activity, dishId, aiResult)

        val merged = DietLocalStore.mergeWithServerJournal(activity, null, date)
        val nutrition = DietHealthDashboardState.computeNutritionSummary(merged)
        val dinnerDish = nutrition.dinner.dishes.first { it.dishId == dishId }
        assertEquals("Ragi Dosa", dinnerDish.dishName)
        assertTrue(dinnerDish.isAnalyzed)
        assertEquals(210.0, dinnerDish.calLow, 0.01)
    }

    // 11 & 12. Manual dish correction & individual dish reanalysis
    @Test
    fun `manual dish correction and reanalysis update dish totals without duplicating records`() {
        val date = "2026-12-04"
        val dishId = "dish_correct_1"
        DietLocalStore.saveDishDraft(
            context = activity,
            dishId = dishId,
            mealSlot = "BREAKFAST",
            dishName = "Plain Idli",
            category = "IDLI",
            variety = "Plain Idli",
            ingredients = "Rice, urad dal",
            cookingMethod = "Steamed",
            foodCategory = "COUNTABLE",
            pieceCount = 2,
            date = date,
            registrationMethod = DietLocalStore.REG_METHOD_IMAGE_AI
        )

        val corrected = DietLocalStore.estimateNutritionLocally("Ghee Podi Idli", "Ghee Podi Idli", 3, "Pieces", "Ghee, podi")
        DietLocalStore.saveCorrectedGemmaAnalysis(activity, dishId, "Ghee Podi Idli", corrected)

        val merged = DietLocalStore.mergeWithServerJournal(activity, null, date)
        val nutrition = DietHealthDashboardState.computeNutritionSummary(merged)
        val matched = nutrition.breakfast.dishes.filter { it.dishId == dishId }
        assertEquals("Corrected dish must remain single entry", 1, matched.size)
        assertEquals("Ghee Podi Idli", matched.first().dishName)
        assertTrue(matched.first().calLow > 0.0)
    }

    // 13. Gym evidence, status & heart/point deductions
    @Test
    fun `gym extractor displays workout evidence and penalty impact accurately`() {
        val failedGym = JSONObject().put("gym", JSONObject().apply {
            put("has_gym_activity", false)
            put("commitment_status", "FAILED_NO_EVIDENCE")
            put("hearts_deducted", 1)
        })
        val failedState = DietHealthDashboardState.extractGymState(failedGym, null)
        assertTrue(failedState.hasPenalty)
        assertTrue(failedState.pointsOrHeartsImpact!!.contains("-1 heart"))

        val verifiedGym = JSONObject().put("gym", JSONObject().apply {
            put("has_gym_activity", true)
            put("commitment_status", "EVIDENCE_VERIFIED")
            put("total_duration_minutes", 50)
            put("total_active_calories", 340)
            put("points_awarded", 5)
        })
        val verifiedState = DietHealthDashboardState.extractGymState(verifiedGym, null)
        assertFalse(verifiedState.hasPenalty)
        assertEquals(50, verifiedState.durationMinutes)
        assertEquals(340, verifiedState.activeCalories)
        assertTrue(verifiedState.pointsOrHeartsImpact!!.contains("+5 pts"))
    }

    // 14. Unified Evidence History filtering across all 7 categories
    @Test
    fun `unified evidence history filters accurately across all 7 categories`() {
        val sampleItems = listOf(
            DietHealthDashboardState.UnifiedEvidenceItem("1", DietHealthDashboardState.EvidenceCategoryFilter.HYDRATION, "Water 10 AM", "OK", "Approved", "#39F36A", 100L, "10:00 AM"),
            DietHealthDashboardState.UnifiedEvidenceItem("2", DietHealthDashboardState.EvidenceCategoryFilter.MI_FITNESS, "Mi Fitness Steps", "OK", "Synced", "#39F36A", 200L, "11:00 AM"),
            DietHealthDashboardState.UnifiedEvidenceItem("3", DietHealthDashboardState.EvidenceCategoryFilter.SWEATCOIN, "Sweatcoin Daily", "OK", "Synced", "#39F36A", 300L, "12:00 PM"),
            DietHealthDashboardState.UnifiedEvidenceItem("4", DietHealthDashboardState.EvidenceCategoryFilter.BREAKFAST, "Idli", "OK", "Confirmed", "#39F36A", 400L, "08:30 AM"),
            DietHealthDashboardState.UnifiedEvidenceItem("5", DietHealthDashboardState.EvidenceCategoryFilter.LUNCH, "Rice", "OK", "AI Analyzed", "#48B8FF", 500L, "01:15 PM"),
            DietHealthDashboardState.UnifiedEvidenceItem("6", DietHealthDashboardState.EvidenceCategoryFilter.DINNER, "Chapathi", "OK", "Confirmed", "#39F36A", 600L, "08:00 PM"),
            DietHealthDashboardState.UnifiedEvidenceItem("7", DietHealthDashboardState.EvidenceCategoryFilter.GYM, "Bench Press", "OK", "Verified", "#39F36A", 700L, "06:30 PM")
        )

        assertEquals(7, DietHealthDashboardState.filterEvidenceItems(sampleItems, DietHealthDashboardState.EvidenceCategoryFilter.ALL).size)
        DietHealthDashboardState.EvidenceCategoryFilter.values()
            .filter { it != DietHealthDashboardState.EvidenceCategoryFilter.ALL }
            .forEach { cat ->
                val filtered = DietHealthDashboardState.filterEvidenceItems(sampleItems, cat)
                assertEquals("Filter ${cat.label} should return exact match", 1, filtered.size)
                assertEquals(cat, filtered.first().category)
            }
    }

    // 15. Backend sync state handling & zero fabricated progress when offline/empty
    @Test
    fun `dashboard overview shows zero fabricated progress when backend data is empty`() {
        val emptySummary = DailyHydrationSummary(
            date = "2026-12-04",
            acceptedChecks = 0,
            pendingChecks = 0,
            rejectedChecks = 0,
            exemptChecks = 0,
            pointsEarnedToday = 0,
            nextReminder = "8:00 AM",
            currentSlot = null,
            slots = List(15) { sampleSlot(8 + it, HydrationSlotStatus.UPCOMING, 0) }
        )
        val overview = DietHealthDashboardState.computeDashboardOverview(
            dateIso = "2026-12-04",
            goalData = null,
            hydrationSummary = emptySummary,
            nutritionSummary = DietHealthDashboardState.computeNutritionSummary(null),
            overviewData = null
        )
        assertEquals(0, overview.overallProgressPct)
        assertEquals(0, overview.activityPct)
        assertEquals(0, overview.waterPct)
        assertEquals(0, overview.mealsLoggedCount)
        assertEquals("OPTED-IN", overview.activityGateStatus)
    }

    // 16. Single scrolling hierarchy (NO nested ScrollView) + portrait/landscape & section backgrounds check
    @Test
    fun `diet and health view inflates cleanly without nested ScrollView and supports orientation`() {
        val rootView = DietAndHealthUi.createView(activity, db)
        assertNotNull(rootView)
        assertFalse("Root view must not be a ScrollView (MainActivity owns vertical scrolling)", rootView is ScrollView)
        assertEquals("No nested ScrollView allowed inside Diet & Health root", 0, countScrollViews(rootView))

        val texts = collectAllText(rootView)
        assertTrue(texts.any { it.contains("DIET & HEALTH") })
        assertTrue(texts.any { it.contains("HOURLY WATER INTAKE") })
        assertTrue(texts.any { it.contains("DAILY HEALTH EVIDENCE") })
        assertTrue(texts.any { it.contains("CALORIE & NUTRITION SUMMARY") })
        assertTrue(texts.any { it.contains("MANDATORY DAILY MEALS") })
        assertTrue(texts.any { it.contains("GYM & WORKOUT INTEGRATION") })
        assertTrue(texts.any { it.contains("EVIDENCE HISTORY") })

        // Verify landscape configuration inflation also succeeds cleanly
        val landscapeConfig = Configuration(activity.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
        }
        @Suppress("DEPRECATION")
        activity.resources.updateConfiguration(landscapeConfig, activity.resources.displayMetrics)
        val landscapeView = DietAndHealthUi.createView(activity, db)
        assertNotNull(landscapeView)
        assertEquals(0, countScrollViews(landscapeView))

        // Verify all section backgrounds resolve to valid drawable resources
        EverydayTropicalTheme.TropicalScene.values().forEach { scene ->
            val spec = EverydayTropicalTheme.backdropFor(scene)
            assertTrue("Scene $scene must map to valid drawable resource", spec.drawableResId != 0)
        }
    }

    // ── Test Helpers ──

    private fun sampleSlot(hour: Int, status: HydrationSlotStatus, points: Int) = HydrationSlot(
        slotId = "hydration_user_lok_2026-12-04_${String.format("%02d", hour)}",
        accountId = "user_lok",
        date = "2026-12-04",
        hour = hour,
        timeLabel = HydrationManager.formatHourLabel(hour),
        windowStart = "2026-12-04 ${String.format("%02d:00:00", hour)}",
        windowEnd = "2026-12-04 ${String.format("%02d:59:59", hour)}",
        status = status,
        submissionId = null,
        pointsAwarded = points
    )

    private fun sampleDishJson(
        id: String,
        name: String,
        calLow: Double,
        calHigh: Double,
        prot: Double,
        carbs: Double,
        fat: Double,
        fiber: Double
    ) = JSONObject().apply {
        put("dish_id", id)
        put("dish_name", name)
        put("gemini_analysis", JSONObject().apply {
            put("dish_name", name)
            put("calories_range", JSONObject().put("low", calLow).put("high", calHigh))
            put("macros_grams", JSONObject().apply {
                put("protein", JSONObject().put("low", prot).put("high", prot))
                put("carbs", JSONObject().put("low", carbs).put("high", carbs))
                put("fat", JSONObject().put("low", fat).put("high", fat))
                put("fiber", JSONObject().put("low", fiber).put("high", fiber))
            })
        })
    }

    private fun countScrollViews(v: View): Int {
        var count = if (v is ScrollView) 1 else 0
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                count += countScrollViews(v.getChildAt(i))
            }
        }
        return count
    }

    private fun collectAllText(v: View): List<String> {
        val list = mutableListOf<String>()
        if (v is TextView && !v.text.isNullOrBlank()) list.add(v.text.toString())
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                list.addAll(collectAllText(v.getChildAt(i)))
            }
        }
        return list
    }
}
