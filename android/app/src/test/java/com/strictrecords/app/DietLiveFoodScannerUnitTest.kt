package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DietLiveFoodScannerUnitTest {

    @Test
    fun `parses multi-item Gemini payload including fibre and computes aggregated totals`() {
        val payload = JSONObject().apply {
            put("providerLabel", "Gemini Vision · StrictRecords")
            put("items", JSONArray().apply {
                put(JSONObject().apply {
                    put("name", "Chicken Biryani")
                    put("variety", "Chicken Biryani")
                    put("categoryId", "rice")
                    put("quantity", 1)
                    put("unit", "plate")
                    put("estimated_grams", 360)
                    put("confidence", "High")
                    put("calories_kcal", 580)
                    put("protein_g", 28.5)
                    put("carbohydrates_g", 62.0)
                    put("fat_g", 22.0)
                    put("fibre_g", 4.2)
                })
                put(JSONObject().apply {
                    put("name", "Chicken Fry")
                    put("variety", "Chicken Pepper Fry")
                    put("categoryId", "chicken")
                    put("quantity", 1)
                    put("unit", "serving")
                    put("estimated_grams", 140)
                    put("calories_kcal", 260)
                    put("protein_g", 24.0)
                    put("carbohydrates_g", 6.5)
                    put("fat_g", 15.0)
                    put("fibre_g", 1.1)
                })
            })
        }

        val parsed = LiveFoodGeminiClient.parseGeminiResponse(payload, "dish_lunch_1", "Gemini Vision")
        assertNotNull(parsed)
        assertEquals(2, parsed!!.items.size)
        assertEquals(LiveFoodGeminiClient.NutritionOrigin.GEMINI_VISION, parsed.items[0].nutritionOrigin)

        val agg = LiveFoodGeminiClient.aggregateMacros(parsed.items)
        assertEquals(840, agg.totalCalories)
        assertEquals(52.5, agg.totalProteinGrams, 0.01)
        assertEquals(68.5, agg.totalCarbsGrams, 0.01)
        assertEquals(37.0, agg.totalFatGrams, 0.01)
        assertEquals(5.3, agg.totalFibreGrams, 0.01)
    }

    @Test
    fun `rejects no_food_detected or placeholder live scan dish name cleanly`() {
        val noFood = JSONObject().apply {
            put("no_food_detected", true)
            put("items", JSONArray())
        }
        assertNull(LiveFoodGeminiClient.parseGeminiResponse(noFood, "dish_x", "Gemini Vision"))

        val placeholderOnly = JSONObject().apply {
            put("analysis", JSONObject().apply {
                put("dish_name", "Live Food Scan")
            })
        }
        assertNull(LiveFoodGeminiClient.parseGeminiResponse(placeholderOnly, "dish_y", "Gemini Vision"))
    }

    @Test
    fun `computeNutritionSummary includes breakfast lunch dinner and optional snacks while keeping 3 mandatory meals`() {
        val journal = JSONObject().apply {
            put("meals", JSONObject().apply {
                put("BREAKFAST", JSONObject().put("status", "COMPLETED").put("dishes", JSONArray().apply {
                    put(JSONObject().put("dish_id", "b1").put("dish_name", "Idli").put("confirmed_by_user", true)
                        .put("gemini_analysis", JSONObject().put("nutrition", JSONObject()
                            .put("calories_kcal", JSONObject().put("minimum", 220).put("maximum", 220))
                            .put("protein_g", 7.0).put("carbohydrates_g", 40.0).put("fat_g", 2.0).put("fiber_g", 3.0))))
                }))
                put("SNACKS", JSONObject().put("status", "LOGGED").put("dishes", JSONArray().apply {
                    put(JSONObject().put("dish_id", "s1").put("dish_name", "Roasted Almonds").put("confirmed_by_user", true)
                        .put("gemini_analysis", JSONObject().put("nutrition", JSONObject()
                            .put("calories_kcal", JSONObject().put("minimum", 160).put("maximum", 160))
                            .put("protein_g", 6.0).put("carbohydrates_g", 5.0).put("fat_g", 14.0).put("fiber_g", 3.5))))
                }))
            })
        }

        val summary = DietHealthDashboardState.computeNutritionSummary(journal)
        assertEquals(2, summary.totalDishes)
        assertEquals(1, summary.snacks.dishCount)
        assertEquals(380, summary.averageCalories)
        assertEquals(6.5, summary.totalFiber, 0.01)

        val overview = DietHealthDashboardState.computeDashboardOverview("2026-12-06", null, null, summary, null)
        assertEquals(3, overview.mealsTotalMandatory)
        assertEquals(1, overview.mealsLoggedCount)
        assertTrue(overview.overallProgressPct in 0..100)
    }
}
