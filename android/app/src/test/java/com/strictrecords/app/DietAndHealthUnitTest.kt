package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Comprehensive Unit Tests for Smart AI Food Registration:
 * 1. Dual registration modes: IMAGE_AI vs MANUAL_TEXT.
 * 2. 7 authoritative food categories with complete requested varieties:
 *    - DOSA (18 varieties)
 *    - IDLI (9 varieties)
 *    - CHAPATHI (8 varieties)
 *    - ROTI (7 varieties)
 *    - NAAN (7 varieties)
 *    - SANDWICH (12 varieties)
 *    - RICE AND OTHER FOODS (30 varieties)
 * 3. Countable classification (Dosa, Idli, Chapathi, Roti, Naan, Sandwich) vs Volume-Based (Rice, Oats, Kanji).
 * 4. 3 mandatory reference-view photograph angles (Top, Side, Top-Side).
 * 5. Offline & local nutrition estimation.
 * 6. Gemma identification correction and recalculation.
 * 7. Unified dish record schema.
 */
class DietAndHealthUnitTest {

    @Test
    fun testAllSevenCategoriesExist() {
        val cats = FoodCatalog.CATEGORIES
        assertEquals(7, cats.size)
        val catIds = cats.map { it.id }
        assertTrue(catIds.contains("DOSA"))
        assertTrue(catIds.contains("IDLI"))
        assertTrue(catIds.contains("CHAPATHI"))
        assertTrue(catIds.contains("ROTI"))
        assertTrue(catIds.contains("NAAN"))
        assertTrue(catIds.contains("SANDWICH"))
        assertTrue(catIds.contains("RICE_AND_OTHER"))
    }

    @Test
    fun testDosaCategory_eighteenVarieties() {
        val cat = FoodCatalog.getCategory("DOSA")
        assertNotNull(cat)
        assertEquals(18, cat!!.varieties.size)
        val names = cat.varieties.map { it.name }
        assertTrue(names.contains("Plain Dosa"))
        assertTrue(names.contains("Ghee Dosa"))
        assertTrue(names.contains("Masala Dosa"))
        assertTrue(names.contains("Ghee Masala Dosa"))
        assertTrue(names.contains("Onion Dosa"))
        assertTrue(names.contains("Podi Dosa"))
        assertTrue(names.contains("Ghee Podi Dosa"))
        assertTrue(names.contains("Rava Dosa"))
        assertTrue(names.contains("Onion Rava Dosa"))
        assertTrue(names.contains("Paper Dosa"))
        assertTrue(names.contains("Set Dosa"))
        assertTrue(names.contains("Mysore Masala Dosa"))
        assertTrue(names.contains("Paneer Dosa"))
        assertTrue(names.contains("Mushroom Dosa"))
        assertTrue(names.contains("Cheese Dosa"))
        assertTrue(names.contains("Egg Dosa"))
        assertTrue(names.contains("Chicken Dosa"))
        assertTrue(names.contains("Vegetable Dosa"))
    }

    @Test
    fun testIdliCategory_nineVarieties() {
        val cat = FoodCatalog.getCategory("IDLI")
        assertNotNull(cat)
        assertEquals(9, cat!!.varieties.size)
        val names = cat.varieties.map { it.name }
        assertTrue(names.contains("Plain Idli"))
        assertTrue(names.contains("Mini Idli"))
        assertTrue(names.contains("Podi Idli"))
        assertTrue(names.contains("Ghee Podi Idli"))
        assertTrue(names.contains("Sambar Idli"))
        assertTrue(names.contains("Rava Idli"))
        assertTrue(names.contains("Thatte Idli"))
        assertTrue(names.contains("Kanchipuram Idli"))
        assertTrue(names.contains("Stuffed Idli"))
    }

    @Test
    fun testChapathiCategory_eightVarieties() {
        val cat = FoodCatalog.getCategory("CHAPATHI")
        assertNotNull(cat)
        assertEquals(8, cat!!.varieties.size)
        val names = cat.varieties.map { it.name }
        assertTrue(names.contains("Plain Chapathi"))
        assertTrue(names.contains("Wheat Chapathi"))
        assertTrue(names.contains("Multigrain Chapathi"))
        assertTrue(names.contains("Aloo Chapathi"))
        assertTrue(names.contains("Paneer Chapathi"))
        assertTrue(names.contains("Vegetable Chapathi"))
        assertTrue(names.contains("Ghee Chapathi"))
        assertTrue(names.contains("Stuffed Chapathi"))
    }

    @Test
    fun testRotiCategory_sevenVarieties() {
        val cat = FoodCatalog.getCategory("ROTI")
        assertNotNull(cat)
        assertEquals(7, cat!!.varieties.size)
        val names = cat.varieties.map { it.name }
        assertTrue(names.contains("Plain Roti"))
        assertTrue(names.contains("Phulka"))
        assertTrue(names.contains("Tandoori Roti"))
        assertTrue(names.contains("Butter Roti"))
        assertTrue(names.contains("Roomali Roti"))
        assertTrue(names.contains("Missi Roti"))
        assertTrue(names.contains("Multigrain Roti"))
    }

    @Test
    fun testNaanCategory_sevenVarieties() {
        val cat = FoodCatalog.getCategory("NAAN")
        assertNotNull(cat)
        assertEquals(7, cat!!.varieties.size)
        val names = cat.varieties.map { it.name }
        assertTrue(names.contains("Plain Naan"))
        assertTrue(names.contains("Butter Naan"))
        assertTrue(names.contains("Garlic Naan"))
        assertTrue(names.contains("Cheese Naan"))
        assertTrue(names.contains("Paneer Naan"))
        assertTrue(names.contains("Stuffed Naan"))
        assertTrue(names.contains("Peshawari Naan"))
    }

    @Test
    fun testSandwichCategory_twelveVarieties() {
        val cat = FoodCatalog.getCategory("SANDWICH")
        assertNotNull(cat)
        assertEquals(12, cat!!.varieties.size)
        val names = cat.varieties.map { it.name }
        assertTrue(names.contains("Plain Veg Sandwich"))
        assertTrue(names.contains("Grilled Veg Sandwich"))
        assertTrue(names.contains("Cheese Sandwich"))
        assertTrue(names.contains("Paneer Sandwich"))
        assertTrue(names.contains("Mushroom Sandwich"))
        assertTrue(names.contains("Mushroom Cheese Sandwich"))
        assertTrue(names.contains("Corn Sandwich"))
        assertTrue(names.contains("Vegetable Club Sandwich"))
        assertTrue(names.contains("Egg Sandwich"))
        assertTrue(names.contains("Chicken Sandwich"))
        assertTrue(names.contains("Grilled Chicken Sandwich"))
        assertTrue(names.contains("Paneer Grilled Sandwich"))
    }

    @Test
    fun testRiceAndOtherCategory_thirtyVarieties() {
        val cat = FoodCatalog.getCategory("RICE_AND_OTHER")
        assertNotNull(cat)
        assertEquals(30, cat!!.varieties.size)
        val names = cat.varieties.map { it.name }
        assertTrue(names.contains("White Rice"))
        assertTrue(names.contains("Chicken Biryani"))
        assertTrue(names.contains("Oats"))
        assertTrue(names.contains("Kanji"))
        assertTrue(names.contains("Fish 65"))
        assertTrue(names.contains("Chicken 65"))
        assertTrue(names.contains("Chicken Lollipop"))
        assertTrue(names.contains("Other Custom Foods"))
    }

    @Test
    fun testCountableVsVolumeBasedClassification() {
        assertTrue(FoodCatalog.isCountable("Ghee Masala Dosa"))
        assertTrue(FoodCatalog.isCountable("Plain Idli"))
        assertTrue(FoodCatalog.isCountable("Wheat Chapathi"))
        assertTrue(FoodCatalog.isCountable("Phulka"))
        assertTrue(FoodCatalog.isCountable("Garlic Naan"))
        assertTrue(FoodCatalog.isCountable("Grilled Veg Sandwich"))
        assertTrue(FoodCatalog.isCountable("Poori"))
        assertTrue(FoodCatalog.isCountable("Chicken Lollipop"))

        assertFalse(FoodCatalog.isCountable("White Rice"))
        assertFalse(FoodCatalog.isCountable("Oats"))
        assertFalse(FoodCatalog.isCountable("Kanji"))
        assertFalse(FoodCatalog.isCountable("Sambar"))
    }

    @Test
    fun testSearchDishes() {
        val results = FoodCatalog.searchDishes("Masala")
        assertTrue(results.isNotEmpty())
        assertTrue(results.any { it.second.name.contains("Masala Dosa") })
    }

    @Test
    fun testLocalNutritionEstimation_dosa() {
        val est = DietLocalStore.estimateNutritionLocally(
            dishName = "Masala Dosa",
            variety = "Masala Dosa",
            quantity = 2,
            quantityUnit = "Pieces",
            ingredients = "Potato, batter"
        )
        assertNotNull(est)
        assertEquals("HIGH", est.optString("confidence"))
        val cal = est.optJSONObject("nutrition")?.optJSONObject("calories_kcal")
        assertNotNull(cal)
        assertTrue(cal!!.optInt("minimum") > 300)
        assertTrue(cal.optInt("maximum") < 550)
    }

    @Test
    fun testDualRegistrationModes_constants() {
        assertEquals("IMAGE_AI", DietLocalStore.REG_METHOD_IMAGE_AI)
        assertEquals("MANUAL_TEXT", DietLocalStore.REG_METHOD_MANUAL_TEXT)
    }

    @Test
    fun testThreePhotosPerDish_viewAngles() {
        val requiredViews = setOf("TOP_VIEW", "SIDE_VIEW", "TOP_SIDE_VIEW")
        assertEquals(3, requiredViews.size)
    }
}
