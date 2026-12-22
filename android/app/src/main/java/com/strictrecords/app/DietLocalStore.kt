@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Offline-first local persistence and queue for Diet & Health.
 * Ensures dish creation and photograph capture never fail merely because the backend is temporarily unreachable.
 * Supports both IMAGE_AI and MANUAL_TEXT registration methods in a unified database schema.
 */
object DietLocalStore {

    private const val TAG = "DietLocalStore"
    const val PREFS_NAME = "strictrecords_diet_local_store"
    private const val KEY_DISHES_PREFIX = "dishes_"

    const val REG_METHOD_IMAGE_AI = "IMAGE_AI"
    const val REG_METHOD_MANUAL_TEXT = "MANUAL_TEXT"

    const val STATUS_SAVED_LOCALLY = "SAVED_LOCALLY"
    const val STATUS_UPLOADING = "UPLOADING"
    const val STATUS_UPLOADED = "UPLOADED"
    const val STATUS_ANALYZING = "ANALYZING"
    const val STATUS_ANALYZED = "ANALYZED"
    const val STATUS_SAVING = "SAVING"
    const val STATUS_SAVED = "SAVED"
    const val STATUS_SYNCED = "SYNCED"
    const val STATUS_UPLOAD_FAILED = "UPLOAD_FAILED"
    const val STATUS_ANALYSIS_FAILED = "ANALYSIS_FAILED"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun normalizeMealSlot(raw: String?): String {
        val upper = raw.orEmpty().trim().uppercase(Locale.US)
        return when (upper) {
            "SNACK", "SNACKS" -> "SNACKS"
            "BREAKFAST", "LUNCH", "DINNER" -> upper
            else -> if (upper.isBlank()) "BREAKFAST" else upper
        }
    }

    fun displayMealSlotLabel(raw: String?): String {
        return when (normalizeMealSlot(raw)) {
            "BREAKFAST" -> "Breakfast"
            "LUNCH" -> "Lunch"
            "DINNER" -> "Dinner"
            "SNACKS" -> "Snacks"
            else -> raw.orEmpty().trim().lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) }
        }
    }

    private val SEARCH_STOPWORDS = setOf("and", "or", "of", "the", "a", "an", "with", "in")

    /**
     * Normalized, token-aware Food Catalogue search.
     * Prevents short/stopword queries (e.g. "an", "and") from matching irrelevant
     * substrings or category connectors like "Rice and Other Foods".
     * Ranks: 0 = exact name, 1 = name prefix, 2 = exact token(s), 3 = token prefix(es).
     */
    fun searchCatalogue(query: String): List<Pair<FoodCatalog.FoodCategory, FoodCatalog.FoodVariety>> {
        val q = query.trim().lowercase(Locale.US).replace(Regex("\\s+"), " ")
        val all = FoodCatalog.CATEGORIES.flatMap { cat ->
            cat.varieties.map { v -> Pair(cat, v) }
        }
        if (q.isBlank()) return all

        val qTokens = q.split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        if (qTokens.isEmpty()) return emptyList()

        val scored = mutableListOf<Pair<Int, Pair<FoodCatalog.FoodCategory, FoodCatalog.FoodVariety>>>()
        for (entry in all) {
            val (cat, v) = entry
            val nameNorm = v.name.trim().lowercase(Locale.US).replace(Regex("\\s+"), " ")
            val nameTokens = nameNorm.split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
            val catTokens = cat.displayName.lowercase(Locale.US)
                .split(Regex("[^a-z0-9]+"))
                .filter { it.isNotBlank() && it !in SEARCH_STOPWORDS }

            val rank = when {
                nameNorm == q -> 0
                nameNorm.startsWith(q) && (q.length > 3 || nameTokens.any { it.startsWith(q) }) -> 1
                qTokens.all { qt -> nameTokens.contains(qt) } -> 2
                qTokens.all { qt -> nameTokens.any { it.startsWith(qt) } } -> 3
                q.length >= 3 && qTokens.all { qt -> qt !in SEARCH_STOPWORDS && (nameTokens.any { it.startsWith(qt) } || catTokens.any { it.startsWith(qt) }) } -> 4
                else -> -1
            }

            if (rank >= 0) {
                scored.add(Pair(rank, entry))
            }
        }

        return scored
            .sortedWith(compareBy({ it.first }, { it.second.second.name.lowercase(Locale.US) }))
            .map { it.second }
    }

    @Synchronized
    fun getDishesForDate(context: Context, date: String): MutableList<JSONObject> {
        val p = prefs(context)
        val raw = p.getString(KEY_DISHES_PREFIX + date, "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (e: Exception) { JSONArray() }
        val list = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i)
            if (item != null) list.add(item)
        }
        return list
    }

    @Synchronized
    fun saveDishDraft(
        context: Context,
        dishId: String,
        mealSlot: String,
        dishName: String,
        category: String,
        variety: String,
        ingredients: String,
        cookingMethod: String,
        foodCategory: String,
        pieceCount: Int,
        date: String,
        registrationMethod: String = REG_METHOD_IMAGE_AI,
        quantityUnit: String = "Pieces"
    ): JSONObject {
        val dishes = getDishesForDate(context, date)
        val existingIndex = dishes.indexOfFirst { it.optString("dish_id") == dishId }

        val obj = if (existingIndex >= 0) dishes[existingIndex] else JSONObject()
        obj.put("dish_id", dishId)
        obj.put("meal_slot", normalizeMealSlot(mealSlot))
        obj.put("dish_name", dishName)
        obj.put("category", category)
        obj.put("variety", variety)
        obj.put("ingredients_text", ingredients)
        obj.put("cooking_method", cookingMethod)
        obj.put("food_category", foodCategory)
        obj.put("piece_count", pieceCount)
        obj.put("quantity_unit", quantityUnit)
        obj.put("registration_method", registrationMethod)
        obj.put("date", date)
        obj.put("created_at_epoch_ms", System.currentTimeMillis())
        if (!obj.has("sync_status")) {
            obj.put("sync_status", STATUS_SAVED_LOCALLY)
        }
        if (!obj.has("photos")) {
            obj.put("photos", JSONArray())
        }

        // Pre-calculate realistic offline nutrition estimate if not already populated
        if (!obj.has("gemini_analysis") && dishName.isNotBlank() && dishName != "Detecting with Gemma...") {
            val autoNutrition = estimateNutritionLocally(dishName, variety, pieceCount, quantityUnit, ingredients)
            obj.put("gemini_analysis", autoNutrition)
            obj.put("calories_min", autoNutrition.optJSONObject("nutrition")?.optJSONObject("calories_kcal")?.optInt("minimum") ?: 0)
            obj.put("calories_max", autoNutrition.optJSONObject("nutrition")?.optJSONObject("calories_kcal")?.optInt("maximum") ?: 0)
        }

        if (existingIndex >= 0) {
            dishes[existingIndex] = obj
        } else {
            dishes.add(obj)
        }

        val outArr = JSONArray()
        dishes.forEach { outArr.put(it) }
        prefs(context).edit().putString(KEY_DISHES_PREFIX + date, outArr.toString()).apply()

        Log.i(TAG, "Saved dish draft locally: $dishId ($dishName) via $registrationMethod")
        return obj
    }

    /**
     * Estimates nutrition locally so manual dish entries and offline records
     * show instant calories and macros without waiting for a server round-trip.
     */
    fun estimateNutritionLocally(
        dishName: String,
        variety: String,
        quantity: Int,
        quantityUnit: String,
        ingredients: String
    ): JSONObject {
        val cleanName = (if (variety.isNotBlank()) variety else dishName).lowercase(Locale.US)
        val cnt = if (quantity > 0) quantity else 1

        var calPerUnit = 150
        var protPerUnit = 4.0
        var carbPerUnit = 25.0
        var fatPerUnit = 4.0
        var fiberPerUnit = 2.0

        when {
            cleanName.contains("ghee masala") || cleanName.contains("mysore masala") -> {
                calPerUnit = 240; protPerUnit = 4.5; carbPerUnit = 30.0; fatPerUnit = 12.0; fiberPerUnit = 2.5
            }
            cleanName.contains("masala dosa") -> {
                calPerUnit = 200; protPerUnit = 4.0; carbPerUnit = 32.0; fatPerUnit = 7.0; fiberPerUnit = 2.5
            }
            cleanName.contains("ghee dosa") || cleanName.contains("ghee podi dosa") -> {
                calPerUnit = 210; protPerUnit = 3.5; carbPerUnit = 26.0; fatPerUnit = 10.0; fiberPerUnit = 1.5
            }
            cleanName.contains("dosa") -> {
                calPerUnit = 135; protPerUnit = 3.2; carbPerUnit = 24.0; fatPerUnit = 3.5; fiberPerUnit = 1.5
            }
            cleanName.contains("idli") -> {
                calPerUnit = 55; protPerUnit = 2.0; carbPerUnit = 12.0; fatPerUnit = 0.2; fiberPerUnit = 1.0
            }
            cleanName.contains("chapathi") || cleanName.contains("chapati") -> {
                calPerUnit = 85; protPerUnit = 3.0; carbPerUnit = 18.0; fatPerUnit = 0.5; fiberPerUnit = 2.5
            }
            cleanName.contains("phulka") || cleanName.contains("roti") -> {
                calPerUnit = 75; protPerUnit = 2.8; carbPerUnit = 16.0; fatPerUnit = 0.4; fiberPerUnit = 2.2
            }
            cleanName.contains("naan") -> {
                calPerUnit = 260; protPerUnit = 7.0; carbPerUnit = 42.0; fatPerUnit = 8.0; fiberPerUnit = 2.0
            }
            cleanName.contains("sandwich") -> {
                calPerUnit = 230; protPerUnit = 7.0; carbPerUnit = 32.0; fatPerUnit = 8.5; fiberPerUnit = 3.0
            }
            cleanName.contains("biryani") -> {
                calPerUnit = 450; protPerUnit = 22.0; carbPerUnit = 55.0; fatPerUnit = 16.0; fiberPerUnit = 3.5
            }
            cleanName.contains("rice") -> {
                calPerUnit = 190; protPerUnit = 4.0; carbPerUnit = 42.0; fatPerUnit = 0.6; fiberPerUnit = 1.0
            }
            cleanName.contains("oats") || cleanName.contains("kanji") || cleanName.contains("pongal") || cleanName.contains("upma") -> {
                calPerUnit = 160; protPerUnit = 5.0; carbPerUnit = 28.0; fatPerUnit = 3.2; fiberPerUnit = 3.5
            }
            cleanName.contains("poori") -> {
                calPerUnit = 120; protPerUnit = 2.5; carbPerUnit = 16.0; fatPerUnit = 6.0; fiberPerUnit = 1.5
            }
            cleanName.contains("parotta") -> {
                calPerUnit = 260; protPerUnit = 5.5; carbPerUnit = 36.0; fatPerUnit = 11.0; fiberPerUnit = 1.8
            }
            cleanName.contains("egg") -> {
                calPerUnit = 75; protPerUnit = 6.5; carbPerUnit = 0.6; fatPerUnit = 5.0; fiberPerUnit = 0.0
            }
            cleanName.contains("chicken") -> {
                calPerUnit = 190; protPerUnit = 25.0; carbPerUnit = 3.0; fatPerUnit = 8.0; fiberPerUnit = 0.5
            }
            cleanName.contains("fish") -> {
                calPerUnit = 160; protPerUnit = 22.0; carbPerUnit = 1.5; fatPerUnit = 7.0; fiberPerUnit = 0.0
            }
            cleanName.contains("dal") || cleanName.contains("sambar") -> {
                calPerUnit = 120; protPerUnit = 6.0; carbPerUnit = 18.0; fatPerUnit = 2.5; fiberPerUnit = 4.0
            }
            cleanName.contains("chutney") -> {
                calPerUnit = 50; protPerUnit = 1.0; carbPerUnit = 3.0; fatPerUnit = 4.0; fiberPerUnit = 1.0
            }
        }

        val totalCal = calPerUnit * cnt
        val totalProt = protPerUnit * cnt
        val totalCarb = carbPerUnit * cnt
        val totalFat = fatPerUnit * cnt
        val totalFiber = fiberPerUnit * cnt

        return JSONObject().apply {
            put("dish_name", if (variety.isNotBlank()) variety else dishName)
            put("confidence", "HIGH")
            put("source", "NUTRITION_DATABASE")
            put("quantity_estimation", JSONObject().apply {
                put("estimated_count", cnt)
                put("unit", quantityUnit)
                put("estimated_weight_range_g", JSONObject().apply {
                    put("minimum", cnt * 60)
                    put("maximum", cnt * 100)
                })
            })
            put("nutrition", JSONObject().apply {
                put("calories_kcal", JSONObject().apply {
                    put("minimum", (totalCal * 0.9).toInt())
                    put("maximum", (totalCal * 1.1).toInt())
                })
                put("protein_g", JSONObject().apply {
                    put("low", totalProt * 0.9)
                    put("high", totalProt * 1.1)
                })
                put("carbohydrates_g", JSONObject().apply {
                    put("low", totalCarb * 0.9)
                    put("high", totalCarb * 1.1)
                })
                put("fat_g", JSONObject().apply {
                    put("low", totalFat * 0.9)
                    put("high", totalFat * 1.1)
                })
                put("fiber_g", JSONObject().apply {
                    put("low", totalFiber * 0.9)
                    put("high", totalFiber * 1.1)
                })
            })
        }
    }

    @Synchronized
    fun getDish(context: Context, dishId: String): JSONObject? {
        val p = prefs(context)
        val all = p.all
        for ((key, value) in all) {
            if (key.startsWith(KEY_DISHES_PREFIX) && value is String) {
                val arr = try { JSONArray(value) } catch (e: Exception) { JSONArray() }
                for (i in 0 until arr.length()) {
                    val d = arr.optJSONObject(i)
                    if (d?.optString("dish_id") == dishId) {
                        return d
                    }
                }
            }
        }
        return null
    }

    @Synchronized
    fun savePhotoToDish(
        context: Context,
        dishId: String,
        viewAngle: String,
        filePath: String,
        sha256: String,
        capturedAtMs: Long
    ): JSONObject? {
        val dish = getDish(context, dishId) ?: return null
        val date = dish.optString("date")
        val dishes = getDishesForDate(context, date)
        val idx = dishes.indexOfFirst { it.optString("dish_id") == dishId }
        if (idx < 0) return null

        val targetDish = dishes[idx]
        val photos = targetDish.optJSONArray("photos") ?: JSONArray()
        val photoList = mutableListOf<JSONObject>()
        for (i in 0 until photos.length()) {
            val p = photos.optJSONObject(i)
            if (p != null && p.optString("view_angle") != viewAngle) {
                photoList.add(p)
            }
        }

        val photoObj = JSONObject().apply {
            put("photo_id", "photo_${UUID.randomUUID().toString().take(12)}")
            put("dish_id", dishId)
            put("view_angle", viewAngle)
            put("file_path", filePath)
            put("sha256", sha256)
            put("captured_at", capturedAtMs)
            put("sync_status", STATUS_SAVED_LOCALLY)
        }
        photoList.add(photoObj)

        val newPhotos = JSONArray()
        photoList.forEach { newPhotos.put(it) }
        targetDish.put("photos", newPhotos)

        dishes[idx] = targetDish
        val outArr = JSONArray()
        dishes.forEach { outArr.put(it) }
        prefs(context).edit().putString(KEY_DISHES_PREFIX + date, outArr.toString()).apply()

        Log.i(TAG, "Attached photo to dish $dishId: angle=$viewAngle path=$filePath sha256=$sha256")
        return targetDish
    }

    @Synchronized
    fun removePhotoFromDish(
        context: Context,
        dishId: String,
        viewAngle: String
    ): JSONObject? {
        val dish = getDish(context, dishId) ?: return null
        val date = dish.optString("date")
        val dishes = getDishesForDate(context, date)
        val idx = dishes.indexOfFirst { it.optString("dish_id") == dishId }
        if (idx < 0) return null

        val targetDish = dishes[idx]
        val photos = targetDish.optJSONArray("photos") ?: JSONArray()
        val newPhotos = JSONArray()
        for (i in 0 until photos.length()) {
            val p = photos.optJSONObject(i) ?: continue
            if (p.optString("view_angle") != viewAngle) {
                newPhotos.put(p)
            }
        }
        targetDish.put("photos", newPhotos)
        dishes[idx] = targetDish

        val outArr = JSONArray()
        dishes.forEach { outArr.put(it) }
        prefs(context).edit().putString(KEY_DISHES_PREFIX + date, outArr.toString()).apply()
        return targetDish
    }

    @Synchronized
    fun saveGemmaAnalysis(
        context: Context,
        dishId: String,
        analysis: JSONObject
    ): JSONObject? {
        val dish = getDish(context, dishId) ?: return null
        val date = dish.optString("date")
        val dishes = getDishesForDate(context, date)
        val idx = dishes.indexOfFirst { it.optString("dish_id") == dishId }
        if (idx < 0) return null

        val targetDish = dishes[idx]
        targetDish.put("gemini_analysis", analysis)
        if (!targetDish.has("original_ai_result")) {
            targetDish.put("original_ai_result", analysis)
        }
        val idName = analysis.optString("dish_name")
        if (idName.isNotBlank()) {
            targetDish.put("ai_identified_dish_name", idName)
            if (targetDish.optString("dish_name").isBlank() || targetDish.optString("dish_name") == "Detecting with Gemma...") {
                targetDish.put("dish_name", idName)
            }
        }
        val conf = analysis.optString("confidence")
        if (conf.isNotBlank()) targetDish.put("confidence", conf)

        dishes[idx] = targetDish

        val outArr = JSONArray()
        dishes.forEach { outArr.put(it) }
        prefs(context).edit().putString(KEY_DISHES_PREFIX + date, outArr.toString()).apply()
        return targetDish
    }

    @Synchronized
    fun saveCorrectedGemmaAnalysis(
        context: Context,
        dishId: String,
        correctedName: String,
        correctedAnalysis: JSONObject
    ): JSONObject? {
        val dish = getDish(context, dishId) ?: return null
        val date = dish.optString("date")
        val dishes = getDishesForDate(context, date)
        val idx = dishes.indexOfFirst { it.optString("dish_id") == dishId }
        if (idx < 0) return null

        val targetDish = dishes[idx]
        targetDish.put("user_corrected_dish_name", correctedName)
        targetDish.put("dish_name", correctedName)
        targetDish.put("corrected_ai_result", correctedAnalysis)
        targetDish.put("gemini_analysis", correctedAnalysis)
        dishes[idx] = targetDish

        val outArr = JSONArray()
        dishes.forEach { outArr.put(it) }
        val committed = prefs(context).edit().putString(KEY_DISHES_PREFIX + date, outArr.toString()).commit()
        return if (committed) targetDish else null
    }

    @Synchronized
    fun confirmDish(
        context: Context,
        dishId: String,
        confirmedName: String
    ): JSONObject? {
        val dish = getDish(context, dishId) ?: return null
        val date = dish.optString("date")
        val dishes = getDishesForDate(context, date)
        val idx = dishes.indexOfFirst { it.optString("dish_id") == dishId }
        if (idx < 0) return null

        val targetDish = dishes[idx]
        targetDish.put("confirmed_by_user", true)
        targetDish.put("confirmed_dish_name", confirmedName)
        targetDish.put("dish_name", confirmedName)
        targetDish.put("confirmation_status", "CONFIRMED")
        dishes[idx] = targetDish

        val outArr = JSONArray()
        dishes.forEach { outArr.put(it) }
        val committed = prefs(context).edit().putString(KEY_DISHES_PREFIX + date, outArr.toString()).commit()
        return if (committed) targetDish else null
    }

    @Synchronized
    fun updateDishStatus(
        context: Context,
        dishId: String,
        status: String,
        errorMessage: String? = null
    ): JSONObject? {
        val dish = getDish(context, dishId) ?: return null
        val date = dish.optString("date")
        val dishes = getDishesForDate(context, date)
        val idx = dishes.indexOfFirst { it.optString("dish_id") == dishId }
        if (idx < 0) return null

        val targetDish = dishes[idx]
        targetDish.put("sync_status", status)
        if (!errorMessage.isNullOrBlank()) {
            targetDish.put("last_error", errorMessage)
        } else {
            targetDish.remove("last_error")
        }
        dishes[idx] = targetDish

        val outArr = JSONArray()
        dishes.forEach { outArr.put(it) }
        prefs(context).edit().putString(KEY_DISHES_PREFIX + date, outArr.toString()).apply()
        return targetDish
    }

    @Synchronized
    fun deleteDish(context: Context, dishId: String): Boolean {
        val dish = getDish(context, dishId) ?: return false
        val date = dish.optString("date")
        val dishes = getDishesForDate(context, date)
        val removed = dishes.removeAll { it.optString("dish_id") == dishId }
        if (removed) {
            val outArr = JSONArray()
            dishes.forEach { outArr.put(it) }
            prefs(context).edit().putString(KEY_DISHES_PREFIX + date, outArr.toString()).commit()
        }
        return removed
    }

    @Synchronized
    fun removeDishesWithPrefixExcept(
        context: Context,
        date: String,
        baseDishId: String,
        keepDishIds: Set<String>
    ): Boolean {
        val dishes = getDishesForDate(context, date)
        val changed = dishes.removeAll { d ->
            val id = d.optString("dish_id")
            (id == baseDishId || id.startsWith("${baseDishId}_")) && id !in keepDishIds
        }
        if (!changed) return true
        val outArr = JSONArray()
        dishes.forEach { outArr.put(it) }
        return prefs(context).edit().putString(KEY_DISHES_PREFIX + date, outArr.toString()).commit()
    }

    @Synchronized
    fun mergeWithServerJournal(
        context: Context,
        serverJournal: JSONObject?,
        date: String
    ): JSONObject {
        val result = if (serverJournal != null && serverJournal.optBoolean("success", true)) {
            JSONObject(serverJournal.toString())
        } else {
            JSONObject().apply {
                put("success", true)
                put("date", date)
                put("meals", JSONObject())
            }
        }

        val mealsObj = result.optJSONObject("meals") ?: JSONObject().also { result.put("meals", it) }
        for (slot in listOf("BREAKFAST", "LUNCH", "DINNER", "SNACKS")) {
            if (!mealsObj.has(slot)) {
                mealsObj.put(slot, JSONObject().apply {
                    put("meal_slot", slot)
                    put("dishes", JSONArray())
                    put("completed", false)
                })
            }
        }

        // Merge local dishes for this date
        val localDishes = getDishesForDate(context, date)
        for (ld in localDishes) {
            val rawSlot = ld.optString("meal_slot", "BREAKFAST").uppercase()
            val slot = if (rawSlot == "SNACK") "SNACKS" else rawSlot
            val slotObj = mealsObj.optJSONObject(slot) ?: continue
            val dishesArr = slotObj.optJSONArray("dishes") ?: JSONArray().also { slotObj.put("dishes", it) }

            var found = false
            for (i in 0 until dishesArr.length()) {
                val d = dishesArr.optJSONObject(i)
                if (d != null && d.optString("dish_id") == ld.optString("dish_id")) {
                    // Update server dish with local photo files if server has no paths
                    val localPhotos = ld.optJSONArray("photos") ?: JSONArray()
                    val serverPhotos = d.optJSONArray("photos") ?: JSONArray()
                    if (localPhotos.length() > serverPhotos.length()) {
                        d.put("photos", localPhotos)
                    }
                    if (!d.has("category") && ld.has("category")) {
                        d.put("category", ld.optString("category"))
                    }
                    if (!d.has("variety") && ld.has("variety")) {
                        d.put("variety", ld.optString("variety"))
                    }
                    if (!d.has("piece_count") && ld.has("piece_count")) {
                        d.put("piece_count", ld.optInt("piece_count", 1))
                    }
                    if (!d.has("registration_method") && ld.has("registration_method")) {
                        d.put("registration_method", ld.optString("registration_method"))
                    }
                    if (!d.has("gemini_analysis") && ld.has("gemini_analysis")) {
                        d.put("gemini_analysis", ld.optJSONObject("gemini_analysis"))
                    }
                    found = true
                    break
                }
            }

            if (!found) {
                dishesArr.put(ld)
            }
        }

        return result
    }

    /**
     * Attempts to sync all locally saved dishes and photos to the backend.
     */
    fun syncPendingToServer(context: Context, db: StrictRecordsLocalDb) {
        val p = prefs(context)
        val all = p.all
        for ((key, value) in all) {
            if (key.startsWith(KEY_DISHES_PREFIX) && value is String) {
                val date = key.removePrefix(KEY_DISHES_PREFIX)
                val dishes = getDishesForDate(context, date)
                for (dish in dishes) {
                    val dishId = dish.optString("dish_id")
                    val syncStatus = dish.optString("sync_status")

                    if (syncStatus == STATUS_SAVED_LOCALLY || syncStatus == STATUS_UPLOAD_FAILED || syncStatus == STATUS_ANALYSIS_FAILED) {
                        val isConfirmed = dish.optBoolean("confirmed_by_user", false)
                        val isVolumeBased = dish.optString("food_category").equals("VOLUME_BASED", ignoreCase = true)
                        val confirmedName = dish.optString("confirmed_dish_name").ifBlank { dish.optString("dish_name") }
                        val analysis = dish.optJSONObject("corrected_ai_result") ?: dish.optJSONObject("gemini_analysis")
                        val cLow = analysis?.optJSONObject("nutrition")?.optJSONObject("calories_kcal")?.optDouble("minimum")
                        HealthMaintenanceClient.createDish(
                            db = db,
                            mealSlot = dish.optString("meal_slot", "BREAKFAST"),
                            dishName = confirmedName,
                            ingredients = dish.optString("ingredients_text"),
                            cookingMethod = dish.optString("cooking_method"),
                            date = date,
                            dishId = dishId
                        ) { res ->
                            if (res.optBoolean("success", false)) {
                                if (isConfirmed) {
                                    HealthMaintenanceClient.confirmOrCorrectDish(
                                        db = db,
                                        dishId = dishId,
                                        confirmedName = confirmedName,
                                        weightLow = null,
                                        weightHigh = null,
                                        calLow = if (!isVolumeBased) cLow else null,
                                        calHigh = if (!isVolumeBased) cLow else null
                                    ) { confirmRes ->
                                        if (confirmRes.optBoolean("success", false)) {
                                            dish.put("sync_status", STATUS_SYNCED)
                                            updateDish(context, dish)
                                        }
                                    }
                                } else {
                                    dish.put("sync_status", STATUS_SYNCED)
                                    updateDish(context, dish)
                                }
                            }
                        }
                    }

                    // Check photos
                    val photos = dish.optJSONArray("photos") ?: JSONArray()
                    for (i in 0 until photos.length()) {
                        val photo = photos.optJSONObject(i) ?: continue
                        if (photo.optString("sync_status") == STATUS_SAVED_LOCALLY) {
                            val filePath = photo.optString("file_path")
                            val file = File(filePath)
                            if (file.exists() && file.length() > 0) {
                                val bytes = file.readBytes()
                                HealthMaintenanceClient.uploadDishPhoto(
                                    db = db,
                                    dishId = dishId,
                                    viewAngle = photo.optString("view_angle"),
                                    photoBytes = bytes,
                                    anglePitchDeg = null,
                                    retake = true
                                ) { res ->
                                    if (res.optBoolean("success", false)) {
                                        photo.put("sync_status", STATUS_SYNCED)
                                        updateDish(context, dish)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    private fun updateDish(context: Context, updated: JSONObject) {
        val date = updated.optString("date")
        if (date.isBlank()) return
        val dishes = getDishesForDate(context, date)
        val idx = dishes.indexOfFirst { it.optString("dish_id") == updated.optString("dish_id") }
        if (idx >= 0) {
            dishes[idx] = updated
            val outArr = JSONArray()
            dishes.forEach { outArr.put(it) }
            prefs(context).edit().putString(KEY_DISHES_PREFIX + date, outArr.toString()).apply()
        }
    }
}
