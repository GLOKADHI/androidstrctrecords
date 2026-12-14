package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DietLiveFoodScannerTest {

    private lateinit var activity: Activity
    private lateinit var db: StrictRecordsLocalDb

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        db = StrictRecordsLocalDb.getInstance(activity)
        LiveFoodGeminiClient.analysisTransportOverride = null
    }

    @After
    fun tearDown() {
        LiveFoodGeminiClient.analysisTransportOverride = null
    }

    @Test
    fun `add meal dialog includes scrollable three options with Live Food Scan as third non-default option`() {
        val dialog = DietAndHealthUi.buildAddDishSelectionDialogForTesting(activity, db, "BREAKFAST")
        dialog.show()

        val decorView = dialog.window?.decorView ?: error("Dialog decorView missing")
        val scroll = findViewByTag(decorView, "add_meal_dialog_scroll") as? ScrollView
        assertNotNull("Dialog options must be wrapped in a ScrollView for small screens", scroll)

        val opt1 = findViewByTag(decorView, "add_meal_option_3_view")
        val opt2 = findViewByTag(decorView, "add_meal_option_manual_catalogue")
        val opt3 = findViewByTag(decorView, "add_meal_option_live_food_scan")

        assertNotNull("Option 1 (3-View AI Photo Capture) missing", opt1)
        assertNotNull("Option 2 (Food Catalogue / Manual) missing", opt2)
        assertNotNull("Option 3 (Live Food Scan) missing", opt3)

        // Ensure strict visual consistency (same parent container & MATCH_PARENT width, vertical order)
        val optionsParent = opt3!!.parent as ViewGroup
        assertEquals(opt1!!.parent, optionsParent)
        assertEquals(opt2!!.parent, optionsParent)
        val idx1 = optionsParent.indexOfChild(opt1)
        val idx2 = optionsParent.indexOfChild(opt2)
        val idx3 = optionsParent.indexOfChild(opt3)
        assertTrue("Options must appear in order 1 -> 2 -> 3", idx1 < idx2 && idx2 < idx3)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, opt1.layoutParams.width)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, opt2.layoutParams.width)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, opt3.layoutParams.width)

        // Live Food Scan must NOT be pre-selected by default
        assertFalse("Live Food Scan must not be selected by default", opt3.isSelected)

        // Check exact title, description, and camera/scan icon
        val opt3Texts = collectTextStrings(opt3)
        assertTrue(opt3Texts.any { it == "3. Live Food Scan (Gemini AI)" })
        assertTrue(
            opt3Texts.any {
                it == "Scan your meal using the live camera. Gemini analyses food items, varieties and estimated portions in real time. Review nutrition details before saving."
            }
        )

        val scanIcon = findViewByTag(opt3, "live_food_scan_option_icon") as? ImageView
        assertNotNull("Live Food Scan option must render camera/scan icon", scanIcon)
        assertNotNull(scanIcon!!.drawable)

        // Cancel button remains visible & accessible outside scroll content
        val cancelBtn = dialog.getButton(DialogInterface.BUTTON_NEGATIVE)
        assertNotNull("Cancel button must be present", cancelBtn)
        assertEquals("Cancel", cancelBtn.text.toString())
        assertEquals(View.VISIBLE, cancelBtn.visibility)

        dialog.dismiss()
    }

    @Test
    fun `tapping Live Food Scan option launches DietLiveFoodScannerActivity and Option 1 remains unchanged`() {
        // Verify Option 3 launches DietLiveFoodScannerActivity
        val dialogForOpt3 = DietAndHealthUi.buildAddDishSelectionDialogForTesting(activity, db, "BREAKFAST")
        dialogForOpt3.show()
        val opt3 = findViewByTag(dialogForOpt3.window!!.decorView, "add_meal_option_live_food_scan")!!
        opt3.performClick()

        val launchedOpt3 = shadowOf(activity).nextStartedActivity
        assertNotNull("Tapping Option 3 must launch DietLiveFoodScannerActivity", launchedOpt3)
        assertEquals(DietLiveFoodScannerActivity::class.java.name, launchedOpt3.component?.className)
        assertEquals("BREAKFAST", launchedOpt3.getStringExtra(DietLiveFoodScannerActivity.EXTRA_MEAL_SLOT))
        assertFalse(launchedOpt3.getStringExtra(DietLiveFoodScannerActivity.EXTRA_DISH_ID).isNullOrBlank())

        // Verify Option 1 still launches DietDishDetailCaptureActivity unchanged
        val dialogForOpt1 = DietAndHealthUi.buildAddDishSelectionDialogForTesting(activity, db, "BREAKFAST")
        dialogForOpt1.show()
        val opt1 = findViewByTag(dialogForOpt1.window!!.decorView, "add_meal_option_3_view")!!
        opt1.performClick()

        val launchedOpt1 = shadowOf(activity).nextStartedActivity
        assertNotNull("Tapping Option 1 must still launch DietDishDetailCaptureActivity", launchedOpt1)
        assertEquals(DietDishDetailCaptureActivity::class.java.name, launchedOpt1.component?.className)
        assertEquals("BREAKFAST", launchedOpt1.getStringExtra(DietDishDetailCaptureActivity.EXTRA_MEAL_SLOT))
    }

    @Test
    fun `Gemini multi-item payload parses all nutrition macros including fibre and aggregates cleanly`() {
        val payload = JSONObject().apply {
            put("providerLabel", "Gemini Vision · Cloud Edge")
            put(
                "items",
                JSONArray().apply {
                    put(
                        JSONObject().apply {
                            put("name", "Masala Dosa")
                            put("variety", "Masala Dosa")
                            put("category", "dosa")
                            put("quantity", 2)
                            put("unit", "pieces")
                            put("estimated_grams", 280)
                            put("confidence", "High")
                            put("calories_kcal", 460)
                            put("protein_g", 11.2)
                            put("carbohydrates_g", 72.5)
                            put("fat_g", 14.0)
                            put("fibre_g", 6.4)
                        }
                    )
                    put(
                        JSONObject().apply {
                            put("name", "Sambar & Chutney")
                            put("variety", "Sambar Bowl")
                            put("category", "dal")
                            put("quantity", 1)
                            put("unit", "cup")
                            put("estimated_grams", 160)
                            put("calories_kcal", 140)
                            put("protein_g", 5.8)
                            put("carbohydrates_g", 19.0)
                            put("fat_g", 3.5)
                            put("fiber_g", 4.1)
                        }
                    )
                }
            )
        }

        val parsed = LiveFoodGeminiClient.parseGeminiResponse(
            json = payload,
            dishIdPrefix = "dish_live_1",
            providerLabel = "Gemini Vision"
        )
        assertNotNull(parsed)
        assertEquals(2, parsed!!.items.size)
        assertEquals("Masala Dosa", parsed.items[0].variety)
        assertEquals(2, parsed.items[0].quantity)
        assertEquals(460, parsed.items[0].macros.caloriesKcal)
        assertEquals(6.4, parsed.items[0].macros.fibreGrams!!, 0.01)
        assertEquals(4.1, parsed.items[1].macros.fibreGrams!!, 0.01)

        val agg = LiveFoodGeminiClient.aggregateMacros(parsed.items)
        assertEquals(600, agg.totalCalories)
        assertEquals(17.0, agg.totalProteinGrams, 0.01)
        assertEquals(91.5, agg.totalCarbsGrams, 0.01)
        assertEquals(17.5, agg.totalFatGrams, 0.01)
        assertEquals(10.5, agg.totalFibreGrams, 0.01)
    }

    @Test
    fun `missing frames never fabricate Gemini results and only explicit confirmation saves meal`() {
        val date = "2026-12-06"
        val errorLatch = CountDownLatch(1)
        var result: LiveFoodGeminiClient.LiveAnalysisResult? = null
        LiveFoodGeminiClient.analyzeCapturedFrames(
            context = activity,
            db = db,
            dishId = "dish_empty_test",
            mealSlot = "BREAKFAST",
            date = date,
            frames = emptyList(),
            hints = ""
        ) {
            result = it
            errorLatch.countDown()
        }
        assertTrue(errorLatch.await(5, TimeUnit.SECONDS))
        assertTrue(
            "No frames must return honest BackendError instead of fake detections",
            result is LiveFoodGeminiClient.LiveAnalysisResult.BackendError
        )

        // Verify nothing was saved before explicit confirmation
        val preConfirmJournal = DietLocalStore.mergeWithServerJournal(activity, null, date)
        val preConfirmSummary = DietHealthDashboardState.computeNutritionSummary(preConfirmJournal)
        assertEquals(0, preConfirmSummary.breakfast.dishCount)

        // Now capture dummy local file frames & explicitly confirm meal save
        val topPhoto = File(activity.cacheDir, "top_scan.jpg").apply { writeBytes("top-jpeg".toByteArray()) }
        val sidePhoto = File(activity.cacheDir, "side_scan.jpg").apply { writeBytes("side-jpeg".toByteArray()) }
        val topSidePhoto = File(activity.cacheDir, "top_side_scan.jpg").apply { writeBytes("topside-jpeg".toByteArray()) }

        val frames = listOf(
            LiveFoodGeminiClient.CapturedFrame(
                angle = LiveFoodGeminiClient.CaptureAngle.TOP_VIEW,
                filePath = topPhoto.absolutePath,
                sha256 = "sha-top",
                capturedAtMs = 1000L,
                byteSize = topPhoto.length()
            ),
            LiveFoodGeminiClient.CapturedFrame(
                angle = LiveFoodGeminiClient.CaptureAngle.SIDE_VIEW,
                filePath = sidePhoto.absolutePath,
                sha256 = "sha-side",
                capturedAtMs = 2000L,
                byteSize = sidePhoto.length()
            ),
            LiveFoodGeminiClient.CapturedFrame(
                angle = LiveFoodGeminiClient.CaptureAngle.TOP_SIDE_VIEW,
                filePath = topSidePhoto.absolutePath,
                sha256 = "sha-topside",
                capturedAtMs = 3000L,
                byteSize = topSidePhoto.length()
            )
        )

        val confirmedItems = listOf(
            LiveFoodGeminiClient.IdentifiedFoodItem(
                id = "item_1",
                name = "Idli",
                categoryId = "idli",
                variety = "Rava Idli",
                isCountable = true,
                quantity = 3,
                unit = "pieces",
                estimatedGrams = 195,
                confidenceLabel = "High",
                macros = LiveFoodGeminiClient.FoodMacros(
                    caloriesKcal = 310,
                    proteinGrams = 9.5,
                    carbsGrams = 54.0,
                    fatGrams = 6.2,
                    fibreGrams = 3.8
                ),
                nutritionOrigin = LiveFoodGeminiClient.NutritionOrigin.GEMINI_VISION
            )
        )

        val saveLatch = CountDownLatch(1)
        var outcome: LiveFoodGeminiClient.SaveMealOutcome? = null
        LiveFoodGeminiClient.confirmAndSaveMeal(
            context = activity,
            db = db,
            mealSlot = "BREAKFAST",
            date = date,
            baseDishId = "dish_live_confirmed_1",
            frames = frames,
            confirmedItems = confirmedItems
        ) {
            outcome = it
            saveLatch.countDown()
        }
        assertTrue(saveLatch.await(30, TimeUnit.SECONDS))
        assertTrue(outcome is LiveFoodGeminiClient.SaveMealOutcome.Saved)

        val postConfirmJournal = DietLocalStore.mergeWithServerJournal(activity, null, date)
        val summary = DietHealthDashboardState.computeNutritionSummary(postConfirmJournal)
        assertEquals(1, summary.breakfast.dishCount)
        val savedDish = summary.breakfast.dishes.first()
        assertEquals("Rava Idli", savedDish.dishName)
        assertEquals(310.0, savedDish.calLow, 0.5)
        assertEquals(9.5, savedDish.proteinMid, 0.2)
        assertEquals(54.0, savedDish.carbsMid, 0.2)
        assertEquals(6.2, savedDish.fatMid, 0.2)
        assertEquals(3.8, savedDish.fiberMid, 0.2)
        assertTrue(savedDish.isConfirmed)
    }

    private fun findViewByTag(root: View, tagValue: String): View? {
        if (root.tag == tagValue) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findViewByTag(root.getChildAt(i), tagValue)
                if (found != null) return found
            }
        }
        return null
    }

    private fun collectTextStrings(root: View): List<String> {
        val result = mutableListOf<String>()
        if (root is TextView) {
            result.add(root.text.toString())
        } else if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                result.addAll(collectTextStrings(root.getChildAt(i)))
            }
        }
        return result
    }
}
