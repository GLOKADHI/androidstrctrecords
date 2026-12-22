@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Gemini Vision food scanner backend client & nutrition model for [DietLiveFoodScannerActivity].
 *
 * Provider policy (Gate 4):
 * 1. Prefer reachable paired local backend ([HealthMaintenanceClient] on Windows PC / LAN).
 *    Note: `127.0.0.1` / `localhost` on Android resolves to the phone itself, not the Windows PC
 *    (unless explicitly forwarded via ADB reverse for testing).
 * 2. Fallback to authorized cloud Supabase Edge Function (`/functions/v1/food-scan-analyze`)
 *    when cloud sync is enabled and the user holds a valid access token.
 * 3. If both are unreachable/unavailable, preserve the captured job locally without spam retries
 *    or fake "Retry Queued" active status.
 *
 * Security & honesty guarantees:
 * - Zero embedded API keys in the APK; uses paired StrictRecords HealthMaintenance backend
 *   or authenticated Supabase Edge Function (`/functions/v1/food-scan-analyze`).
 * - Never fabricates Gemini detections or fake nutrition values when offline or unavailable.
 * - Requires explicit user confirmation before persisting any meal record to [DietLocalStore]
 *   and backend storage.
 */
object LiveFoodGeminiClient {

    private val reqSeq = AtomicLong(0L)

    enum class CaptureAngle(
        val key: String,
        val title: String,
        val shortLabel: String,
        val guidance: String,
        val pitchDeg: Float
    ) {
        TOP_VIEW(
            key = "TOP_VIEW",
            title = "Top View (90°)",
            shortLabel = "Top 90°",
            guidance = "Hold directly overhead looking straight down at the plate",
            pitchDeg = 90f
        ),
        SIDE_VIEW(
            key = "SIDE_VIEW",
            title = "Side View (0–15°)",
            shortLabel = "Side 0–15°",
            guidance = "Hold level with the plate rim to show thickness and height",
            pitchDeg = 10f
        ),
        TOP_SIDE_VIEW(
            key = "TOP_SIDE_VIEW",
            title = "Top-Side View (45°)",
            shortLabel = "Top-Side 45°",
            guidance = "Tilt at 45° to capture dish depth and portion volume",
            pitchDeg = 45f
        )
    }

    data class CapturedFrame(
        val angle: CaptureAngle,
        val filePath: String,
        val sha256: String,
        val capturedAtMs: Long,
        val byteSize: Long
    )

    data class FoodMacros(
        val caloriesKcal: Int?,
        val proteinGrams: Double?,
        val carbsGrams: Double?,
        val fatGrams: Double?,
        val fibreGrams: Double?
    )

    enum class NutritionOrigin(val badgeLabel: String) {
        GEMINI_VISION("Gemini Vision"),
        CATALOG_BASELINE("Catalogue Estimate"),
        USER_EDITED("User Edited"),
        UNSPECIFIED("Nutrition Unset")
    }

    data class IdentifiedFoodItem(
        val id: String,
        val name: String,
        val categoryId: String,
        val variety: String,
        val isCountable: Boolean,
        val quantity: Int,
        val unit: String,
        val estimatedGrams: Int?,
        val confidenceLabel: String?,
        val macros: FoodMacros,
        val nutritionOrigin: NutritionOrigin
    )

    data class AggregatedMealNutrition(
        val totalCalories: Int,
        val totalProteinGrams: Double,
        val totalCarbsGrams: Double,
        val totalFatGrams: Double,
        val totalFibreGrams: Double,
        val itemsWithNutritionCount: Int
    )

    sealed class LiveAnalysisResult {
        data class Success(
            val items: List<IdentifiedFoodItem>,
            val providerLabel: String,
            val rawJson: JSONObject,
            val warnings: List<String> = emptyList()
        ) : LiveAnalysisResult()

        data class BackendError(
            val title: String,
            val message: String,
            val isOffline: Boolean = false
        ) : LiveAnalysisResult()
    }

    sealed class SaveMealOutcome {
        data class Saved(
            val savedDishIds: List<String>,
            val syncedToBackend: Boolean,
            val message: String
        ) : SaveMealOutcome()

        data class Error(val message: String) : SaveMealOutcome()
    }

    @Volatile
    internal var analysisTransportOverride: ((
        context: Context,
        dishId: String,
        mealSlot: String,
        date: String,
        frames: List<CapturedFrame>,
        hints: String
    ) -> LiveAnalysisResult)? = null

    fun aggregateMacros(items: List<IdentifiedFoodItem>): AggregatedMealNutrition {
        var cal = 0
        var prot = 0.0
        var carbs = 0.0
        var fat = 0.0
        var fibre = 0.0
        var knownCount = 0

        for (item in items) {
            val m = item.macros
            if (m.caloriesKcal != null || m.proteinGrams != null || m.carbsGrams != null ||
                m.fatGrams != null || m.fibreGrams != null
            ) {
                knownCount++
                cal += m.caloriesKcal ?: 0
                prot += m.proteinGrams ?: 0.0
                carbs += m.carbsGrams ?: 0.0
                fat += m.fatGrams ?: 0.0
                fibre += m.fibreGrams ?: 0.0
            }
        }
        return AggregatedMealNutrition(
            totalCalories = cal,
            totalProteinGrams = ((prot * 10.0).roundToInt()) / 10.0,
            totalCarbsGrams = ((carbs * 10.0).roundToInt()) / 10.0,
            totalFatGrams = ((fat * 10.0).roundToInt()) / 10.0,
            totalFibreGrams = ((fibre * 10.0).roundToInt()) / 10.0,
            itemsWithNutritionCount = knownCount
        )
    }

    fun analyzeCapturedFrames(
        context: Context,
        db: StrictRecordsLocalDb,
        dishId: String,
        mealSlot: String,
        date: String,
        frames: List<CapturedFrame>,
        hints: String = "",
        callback: (LiveAnalysisResult) -> Unit
    ) {
        val app = context.applicationContext
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "live_food_analyze_${dishId}_${reqSeq.incrementAndGet()}",
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            val override = analysisTransportOverride
            if (override != null) {
                callback(override.invoke(app, dishId, mealSlot, date, frames, hints))
                return@executeNetworkOrUpload
            }

            if (frames.isEmpty()) {
                callback(
                    LiveAnalysisResult.BackendError(
                        title = "No Frames Captured",
                        message = "Capture at least one live camera photo before running Gemini Vision analysis."
                    )
                )
                return@executeNetworkOrUpload
            }

            val existingFrames = frames.filter {
                val f = File(it.filePath)
                f.exists() && f.length() > 0
            }
            if (existingFrames.isEmpty()) {
                callback(
                    LiveAnalysisResult.BackendError(
                        title = "Image File Missing",
                        message = "Captured image files could not be read on disk. Please retake photos."
                    )
                )
                return@executeNetworkOrUpload
            }

            // Provider policy:
            // 1. Prefer reachable paired local backend (Windows PC / LAN via HealthMaintenanceClient).
            //    Note: 127.0.0.1 on Android refers to the phone itself, not the Windows PC.
            val localBackendResult = analyzeViaHealthMaintenanceBackend(
                db = db,
                dishId = dishId,
                mealSlot = mealSlot,
                date = date,
                frames = existingFrames,
                hints = hints
            )
            if (localBackendResult is LiveAnalysisResult.Success) {
                callback(localBackendResult)
                return@executeNetworkOrUpload
            }

            // 2. Fallback to authorized cloud Supabase Edge Function (`food-scan-analyze`)
            //    when cloud sync is enabled and the user is signed in.
            if (SupabaseConfig.isCloudSyncEnabled(app) && SupabaseAuthManager.isSignedIn(app)) {
                val token = SupabaseAuthManager.ensureValidAccessToken(app)
                if (!token.isNullOrBlank()) {
                    val photosJson = JSONArray()
                    for (frame in existingFrames) {
                        val bytes = runCatching { File(frame.filePath).readBytes() }.getOrNull() ?: continue
                        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        photosJson.put(
                            JSONObject().apply {
                                put("angle", frame.angle.key)
                                put("view_angle", frame.angle.key)
                                put("captured_at_ms", frame.capturedAtMs)
                                put("sha256", frame.sha256)
                                put("mimeType", "image/jpeg")
                                put("imageDataUrl", "data:image/jpeg;base64,$b64")
                            }
                        )
                    }
                    val reqBody = JSONObject().apply {
                        put("dish_id", dishId)
                        put("mealCategory", mealSlot.uppercase(Locale.US))
                        put("meal_slot", mealSlot.uppercase(Locale.US))
                        put("date", date)
                        put("hints", hints)
                        put("photos", photosJson)
                    }
                    val edgeResp = SupabaseSyncEngine.postJson(
                        context = app,
                        path = "/functions/v1/food-scan-analyze",
                        accessToken = token,
                        body = reqBody
                    )
                    if (edgeResp != null) {
                        val parsed = parseGeminiResponse(edgeResp, dishId, "Gemini Vision · Cloud Edge")
                        if (parsed != null) {
                            callback(parsed)
                            return@executeNetworkOrUpload
                        }
                    }
                }
            }

            // 3. Preserve job locally without spam retries or fake "Retry Queued" active status.
            callback(localBackendResult)
        }
    }

    private fun analyzeViaHealthMaintenanceBackend(
        db: StrictRecordsLocalDb,
        dishId: String,
        mealSlot: String,
        date: String,
        frames: List<CapturedFrame>,
        hints: String
    ): LiveAnalysisResult {
        // Ensure dish record exists on backend before uploading photos (inline on worker thread)
        val createRes = HealthMaintenanceClient.createDishBlocking(
            db = db,
            mealSlot = mealSlot,
            dishName = hints.ifBlank { "Live Food Scan" },
            ingredients = hints,
            cookingMethod = "",
            date = date,
            dishId = dishId
        )

        if (createRes.optBoolean("offline", false)) {
            return LiveAnalysisResult.BackendError(
                title = "Gemini Vision Backend Offline",
                message = createRes.optString(
                    "error",
                    "Backend server is unreachable. Check your connection or add dishes manually from the catalogue."
                ),
                isOffline = true
            )
        }

        // Upload every captured angle
        for (frame in frames) {
            val file = File(frame.filePath)
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
            val uploadRes = HealthMaintenanceClient.uploadDishPhotoBlocking(
                db = db,
                dishId = dishId,
                viewAngle = frame.angle.key,
                photoBytes = bytes,
                anglePitchDeg = frame.angle.pitchDeg,
                retake = true,
                mealSlot = mealSlot,
                dishName = hints.ifBlank { "Live Food Scan" },
                date = date
            )
            if (!uploadRes.optBoolean("success", false)) {
                return LiveAnalysisResult.BackendError(
                    title = "Photo Upload Failed",
                    message = uploadRes.optString(
                        "error",
                        "Could not upload ${frame.angle.shortLabel} photo to Gemini Vision backend."
                    ),
                    isOffline = uploadRes.optBoolean("offline", false)
                )
            }
        }

        val submitRes = HealthMaintenanceClient.submitDishForAnalysisBlocking(
            db = db,
            dishId = dishId,
            mealSlot = mealSlot,
            dishName = hints.ifBlank { "Live Food Scan" },
            date = date
        )

        if (!submitRes.optBoolean("success", false)) {
            val statusCode = submitRes.optString("status", "")
            val isDeferredLocally = statusCode == "QUEUED_FOR_GEMINI" || statusCode == "TIMEOUT" || submitRes.optBoolean("queued_for_retry", false)
            return LiveAnalysisResult.BackendError(
                title = if (isDeferredLocally) "Saved Locally — Analysis Pending" else "Vision Analysis Unavailable",
                message = submitRes.optString(
                    "error",
                    if (isDeferredLocally) {
                        "Your captured photos are preserved locally. No active background retry is running; retry when your paired PC or cloud is reachable, or confirm manually from the Food Catalogue."
                    } else {
                        "No reachable local or authorized cloud vision provider returned an analysis."
                    }
                ),
                isOffline = submitRes.optBoolean("offline", false) || isDeferredLocally
            )
        }

        if (submitRes.optBoolean("no_food_detected", false) ||
            submitRes.optJSONObject("analysis")?.optBoolean("no_food_detected", false) == true
        ) {
            return LiveAnalysisResult.BackendError(
                title = "No Food Detected",
                message = "Gemini did not detect recognizable food in these frames. Reposition the plate in clear lighting and retake, or select from the Food Catalogue."
            )
        }

        val parsed = parseGeminiResponse(submitRes, dishId, "Gemini Vision · StrictRecords Backend")
        return parsed ?: LiveAnalysisResult.BackendError(
            title = "Empty Analysis Response",
            message = "Backend succeeded without returning identified dishes or nutrition data."
        )
    }

    /**
     * Parses both multi-item responses (`items: [...]`) and single-dish backend payloads
     * (`analysis` / `gemini_analysis`) into typed [IdentifiedFoodItem] records.
     */
    fun parseGeminiResponse(
        json: JSONObject,
        dishIdPrefix: String,
        providerLabel: String
    ): LiveAnalysisResult.Success? {
        if (json.optBoolean("no_food_detected", false)) return null

        val nestedAnalysis = json.optJSONObject("analysis") ?: json.optJSONObject("gemini_analysis")
        val itemsArr = json.optJSONArray("items") ?: nestedAnalysis?.optJSONArray("items")
        if (itemsArr != null && itemsArr.length() > 0) {
            val parsedItems = mutableListOf<IdentifiedFoodItem>()
            for (i in 0 until itemsArr.length()) {
                val obj = itemsArr.optJSONObject(i) ?: continue
                parsedItems.add(parseSingleItemObject(obj, "${dishIdPrefix}_$i"))
            }
            if (parsedItems.isNotEmpty()) {
                val warnings = mutableListOf<String>()
                val warnArr = json.optJSONArray("warnings")
                if (warnArr != null) {
                    for (i in 0 until warnArr.length()) {
                        warnArr.optString(i).takeIf { it.isNotBlank() }?.let { warnings.add(it) }
                    }
                }
                return LiveAnalysisResult.Success(
                    items = parsedItems,
                    providerLabel = json.optString("providerLabel", providerLabel).ifBlank { providerLabel },
                    rawJson = json,
                    warnings = warnings
                )
            }
        }

        val analysis = nestedAnalysis
            ?: json.takeIf { it.has("dish_name") || it.has("nutrition") }
            ?: return null

        if (analysis.optBoolean("no_food_detected", false)) return null
        val dishName = analysis.optString("dish_name", "").trim()
        if (dishName.isBlank() || dishName.equals("Live Food Scan", ignoreCase = true)) return null

        val item = parseSingleAnalysisObject(analysis, dishIdPrefix)
        return LiveAnalysisResult.Success(
            items = listOf(item),
            providerLabel = analysis.optString("analysis_provider", providerLabel).ifBlank { providerLabel },
            rawJson = analysis
        )
    }

    private fun parseSingleItemObject(obj: JSONObject, id: String): IdentifiedFoodItem {
        val name = obj.optString("variety", obj.optString("name", obj.optString("dish_name", "Identified Dish"))).trim()
        val catalogMatch = FoodCatalog.findVariety(name)
        val macrosObj = obj.optJSONObject("macros") ?: obj.optJSONObject("nutrition")

        val calories = optNullableInt(macrosObj, "calories", "calories_kcal")
            ?: optNullableInt(obj, "calories", "calories_kcal")
        val protein = optNullableDouble(macrosObj, "proteinGrams", "protein_g")
            ?: optNullableDouble(obj, "proteinGrams", "protein_g")
        val carbs = optNullableDouble(macrosObj, "carbsGrams", "carbohydrates_g", "carbs_g")
            ?: optNullableDouble(obj, "carbsGrams", "carbohydrates_g", "carbs_g")
        val fat = optNullableDouble(macrosObj, "fatGrams", "fat_g")
            ?: optNullableDouble(obj, "fatGrams", "fat_g")
        val fibre = optNullableDouble(macrosObj, "fibreGrams", "fiberGrams", "fibre_g", "fiber_g")
            ?: optNullableDouble(obj, "fibreGrams", "fiberGrams", "fibre_g", "fiber_g")

        val qty = obj.optDouble("quantity", 1.0).roundToInt().coerceAtLeast(1)
        val unit = obj.optString("unit", catalogMatch?.second?.defaultUnit ?: "Pieces").ifBlank { "Pieces" }
        val grams = optNullableInt(obj, "estimatedGrams", "estimated_grams")

        val conf = if (obj.has("confidence") && !obj.isNull("confidence")) {
            val rawDouble = obj.optDouble("confidence", Double.NaN)
            if (!rawDouble.isNaN()) {
                "${(rawDouble * 100).roundToInt()}%"
            } else {
                obj.optString("confidence").takeIf { it.isNotBlank() }
            }
        } else {
            null
        }

        val hasAnyMacro = calories != null || protein != null || carbs != null || fat != null || fibre != null
        return IdentifiedFoodItem(
            id = obj.optString("id", id).ifBlank { id },
            name = name,
            categoryId = obj.optString("categoryId", catalogMatch?.first?.id ?: "CUSTOM"),
            variety = name,
            isCountable = catalogMatch?.first?.classification == FoodCatalog.Classification.COUNTABLE ||
                FoodCatalog.isCountable(name),
            quantity = qty,
            unit = unit,
            estimatedGrams = grams,
            confidenceLabel = conf,
            macros = FoodMacros(
                caloriesKcal = calories,
                proteinGrams = protein,
                carbsGrams = carbs,
                fatGrams = fat,
                fibreGrams = fibre
            ),
            nutritionOrigin = if (hasAnyMacro) NutritionOrigin.GEMINI_VISION else NutritionOrigin.UNSPECIFIED
        )
    }

    private fun parseSingleAnalysisObject(analysis: JSONObject, id: String): IdentifiedFoodItem {
        val dishName = analysis.optString("dish_name", "Identified Dish").trim()
        val catalogMatch = FoodCatalog.findVariety(dishName)
        val qe = analysis.optJSONObject("quantity_estimation")
        val qty = qe?.optInt("estimated_count", 1)?.coerceAtLeast(1) ?: 1
        val unit = qe?.optString("unit", catalogMatch?.second?.defaultUnit ?: "Pieces")
            ?.ifBlank { "Pieces" } ?: "Pieces"
        val weightObj = qe?.optJSONObject("estimated_weight_range_g")
        val grams = if (weightObj != null) {
            val minG = weightObj.optInt("minimum", 0)
            val maxG = weightObj.optInt("maximum", minG)
            if (minG > 0 || maxG > 0) ((minG + maxG) / 2.0).roundToInt() else null
        } else {
            null
        }

        val nut = analysis.optJSONObject("nutrition")
        val macros = analysis.optJSONObject("macros_grams")
        val calMid = extractRangeMidInt(nut?.optJSONObject("calories_kcal") ?: analysis.optJSONObject("calories_range"))
        val protMid = extractRangeMidDouble(macros?.optJSONObject("protein") ?: nut?.optJSONObject("protein_g"))
        val carbsMid = extractRangeMidDouble(macros?.optJSONObject("carbs") ?: nut?.optJSONObject("carbohydrates_g"))
        val fatMid = extractRangeMidDouble(macros?.optJSONObject("fat") ?: nut?.optJSONObject("fat_g"))
        val fibreMid = extractRangeMidDouble(
            macros?.optJSONObject("fibre")
                ?: macros?.optJSONObject("fiber")
                ?: nut?.optJSONObject("fibre_g")
                ?: nut?.optJSONObject("fiber_g")
        )

        val confidence = analysis.optString("confidence", "").takeIf { it.isNotBlank() }

        return IdentifiedFoodItem(
            id = id,
            name = dishName,
            categoryId = catalogMatch?.first?.id ?: "CUSTOM",
            variety = dishName,
            isCountable = FoodCatalog.isCountable(dishName),
            quantity = qty,
            unit = unit,
            estimatedGrams = grams,
            confidenceLabel = confidence,
            macros = FoodMacros(
                caloriesKcal = calMid,
                proteinGrams = protMid,
                carbsGrams = carbsMid,
                fatGrams = fatMid,
                fibreGrams = fibreMid
            ),
            nutritionOrigin = if (calMid != null || protMid != null || carbsMid != null || fatMid != null || fibreMid != null) {
                NutritionOrigin.GEMINI_VISION
            } else {
                NutritionOrigin.UNSPECIFIED
            }
        )
    }

    private fun extractRangeMidInt(obj: JSONObject?): Int? {
        if (obj == null) return null
        val low = obj.optDouble("minimum", obj.optDouble("low", Double.NaN))
        val high = obj.optDouble("maximum", obj.optDouble("high", low))
        if (low.isNaN() && high.isNaN()) return null
        val l = if (low.isNaN()) high else low
        val h = if (high.isNaN()) low else high
        return ((l + h) / 2.0).roundToInt()
    }

    private fun extractRangeMidDouble(obj: JSONObject?): Double? {
        if (obj == null) return null
        val low = obj.optDouble("low", obj.optDouble("minimum", Double.NaN))
        val high = obj.optDouble("high", obj.optDouble("maximum", low))
        if (low.isNaN() && high.isNaN()) return null
        val l = if (low.isNaN()) high else low
        val h = if (high.isNaN()) low else high
        val mid = (l + h) / 2.0
        return ((mid * 10.0).roundToInt()) / 10.0
    }

    private fun optNullableInt(obj: JSONObject?, vararg keys: String): Int? {
        if (obj == null) return null
        for (k in keys) {
            if (obj.has(k) && !obj.isNull(k)) {
                val raw = obj.optDouble(k, Double.NaN)
                if (!raw.isNaN()) return raw.roundToInt()
            }
        }
        return null
    }

    private fun optNullableDouble(obj: JSONObject?, vararg keys: String): Double? {
        if (obj == null) return null
        for (k in keys) {
            if (obj.has(k) && !obj.isNull(k)) {
                val raw = obj.optDouble(k, Double.NaN)
                if (!raw.isNaN()) return ((raw * 10.0).roundToInt()) / 10.0
            }
        }
        return null
    }

    /**
     * Builds catalog baseline macros ONLY when user explicitly selects a catalog variety
     * or creates a manual catalogue dish.
     */
    fun catalogBaselineItem(
        id: String,
        category: FoodCatalog.FoodCategory,
        variety: FoodCatalog.FoodVariety,
        quantity: Int = variety.defaultQuantityOrOne()
    ): IdentifiedFoodItem {
        val est = DietLocalStore.estimateNutritionLocally(
            dishName = variety.name,
            variety = variety.name,
            quantity = quantity,
            quantityUnit = variety.defaultUnit,
            ingredients = variety.defaultIngredients
        )
        val parsed = parseSingleAnalysisObject(est, id)
        return parsed.copy(
            categoryId = category.id,
            isCountable = category.classification == FoodCatalog.Classification.COUNTABLE,
            quantity = quantity,
            unit = variety.defaultUnit,
            confidenceLabel = null,
            nutritionOrigin = NutritionOrigin.CATALOG_BASELINE
        )
    }

    private fun FoodCatalog.FoodVariety.defaultQuantityOrOne(): Int =
        if (defaultPieceCount > 0) defaultPieceCount else 1

    private val inFlightConfirmIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Persists user-confirmed meal items & photos to [DietLocalStore] and backend sync.
     * Must ONLY be called after the user explicitly taps Confirm & Save.
     */
    fun confirmAndSaveMeal(
        context: Context,
        db: StrictRecordsLocalDb,
        mealSlot: String,
        date: String,
        baseDishId: String,
        frames: List<CapturedFrame>,
        confirmedItems: List<IdentifiedFoodItem>,
        callback: (SaveMealOutcome) -> Unit
    ) {
        val app = context.applicationContext
        if (confirmedItems.isEmpty()) {
            callback(SaveMealOutcome.Error("Add at least one food item before saving."))
            return
        }
        if (!inFlightConfirmIds.add(baseDishId)) {
            callback(SaveMealOutcome.Error("Save already in progress for this meal."))
            return
        }

        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "live_food_save_${baseDishId}",
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            try {
                val savedIds = mutableListOf<String>()
                var allBackendSynced = true
                val normalizedSlot = mealSlot.uppercase(Locale.US).let { if (it == "SNACK") "SNACKS" else it }

                confirmedItems.forEachIndexed { index, item ->
                    val itemDishId = if (index == 0) baseDishId else "${baseDishId}_${index + 1}"
                    val cleanVariety = item.variety.trim().ifBlank { item.name.trim().ifBlank { "Meal Item ${index + 1}" } }
                    val catalogMatch = FoodCatalog.findVariety(cleanVariety)
                    val ingredientsText = catalogMatch?.second?.defaultIngredients.orEmpty()
                    val cookingMethod = catalogMatch?.second?.defaultCookingMethod.orEmpty()

                    DietLocalStore.saveDishDraft(
                        context = app,
                        dishId = itemDishId,
                        mealSlot = normalizedSlot,
                        dishName = cleanVariety,
                        category = item.categoryId,
                        variety = cleanVariety,
                        ingredients = ingredientsText,
                        cookingMethod = cookingMethod,
                        foodCategory = if (item.isCountable) "COUNTABLE" else "VOLUME_BASED",
                        pieceCount = item.quantity,
                        date = date,
                        registrationMethod = DietLocalStore.REG_METHOD_IMAGE_AI,
                        quantityUnit = item.unit
                    )

                    if (index == 0) {
                        for (frame in frames) {
                            DietLocalStore.savePhotoToDish(
                                context = app,
                                dishId = itemDishId,
                                viewAngle = frame.angle.key,
                                filePath = frame.filePath,
                                sha256 = frame.sha256,
                                capturedAtMs = frame.capturedAtMs
                            )
                        }
                    }

                    val cal = item.macros.caloriesKcal ?: 0
                    val prot = item.macros.proteinGrams ?: 0.0
                    val carbs = item.macros.carbsGrams ?: 0.0
                    val fat = item.macros.fatGrams ?: 0.0
                    val fibre = item.macros.fibreGrams ?: 0.0

                    val analysisPayload = JSONObject().apply {
                        put("dish_name", cleanVariety)
                        put("source", item.nutritionOrigin.name)
                        if (!item.confidenceLabel.isNullOrBlank()) {
                            put("confidence", item.confidenceLabel)
                        }
                        put(
                            "quantity_estimation",
                            JSONObject().apply {
                                put("estimated_count", item.quantity)
                                put("unit", item.unit)
                                if (item.estimatedGrams != null) {
                                    put(
                                        "estimated_weight_range_g",
                                        JSONObject().apply {
                                            put("minimum", item.estimatedGrams)
                                            put("maximum", item.estimatedGrams)
                                        }
                                    )
                                }
                            }
                        )
                        put(
                            "nutrition",
                            JSONObject().apply {
                                put("calories_kcal", JSONObject().put("minimum", cal).put("maximum", cal))
                                put("protein_g", JSONObject().put("low", prot).put("high", prot))
                                put("carbohydrates_g", JSONObject().put("low", carbs).put("high", carbs))
                                put("fat_g", JSONObject().put("low", fat).put("high", fat))
                                put("fiber_g", JSONObject().put("low", fibre).put("high", fibre))
                                put("fibre_g", JSONObject().put("low", fibre).put("high", fibre))
                            }
                        )
                    }

                    val analysisSaved = DietLocalStore.saveCorrectedGemmaAnalysis(app, itemDishId, cleanVariety, analysisPayload)
                    val confirmedSaved = DietLocalStore.confirmDish(app, itemDishId, cleanVariety)
                    if (analysisSaved == null || confirmedSaved == null) {
                        callback(SaveMealOutcome.Error("Database save failed — meal was not committed locally. Please retry."))
                        return@executeNetworkOrUpload
                    }
                    savedIds.add(itemDishId)
                }

                // Prevent duplicate extra items if user edited and re-confirmed the same scan
                DietLocalStore.removeDishesWithPrefixExcept(app, date, baseDishId, savedIds.toSet())

                confirmedItems.forEachIndexed { index, item ->
                    val itemDishId = savedIds[index]
                    val cleanVariety = item.variety.trim().ifBlank { item.name.trim().ifBlank { "Meal Item ${index + 1}" } }
                    val catalogMatch = FoodCatalog.findVariety(cleanVariety)
                    val ingredientsText = catalogMatch?.second?.defaultIngredients.orEmpty()
                    val cookingMethod = catalogMatch?.second?.defaultCookingMethod.orEmpty()
                    val isVolumeBased = !item.isCountable
                    val allowMacroOverride = !isVolumeBased || item.nutritionOrigin == NutritionOrigin.USER_EDITED

                    HealthMaintenanceClient.createDishBlocking(
                        db = db,
                        mealSlot = normalizedSlot,
                        dishName = cleanVariety,
                        ingredients = ingredientsText,
                        cookingMethod = cookingMethod,
                        date = date,
                        dishId = itemDishId
                    )

                    val confirmRes = HealthMaintenanceClient.confirmOrCorrectDishBlocking(
                        db = db,
                        dishId = itemDishId,
                        confirmedName = cleanVariety,
                        weightLow = if (!isVolumeBased) item.estimatedGrams?.toDouble() else null,
                        weightHigh = if (!isVolumeBased) item.estimatedGrams?.toDouble() else null,
                        calLow = if (allowMacroOverride && !isVolumeBased) item.macros.caloriesKcal?.toDouble() else null,
                        calHigh = if (allowMacroOverride && !isVolumeBased) item.macros.caloriesKcal?.toDouble() else null
                    )
                    val syncedThis = confirmRes.optBoolean("success", false)

                    if (syncedThis) {
                        DietLocalStore.updateDishStatus(app, itemDishId, DietLocalStore.STATUS_SYNCED)
                    } else {
                        allBackendSynced = false
                        DietLocalStore.updateDishStatus(app, itemDishId, DietLocalStore.STATUS_SAVED_LOCALLY, "Sync pending")
                    }
                }

                // Queue health domain snapshot for cross-device Android <-> Windows EXE <-> Web Firebase cloud sync
                runCatching {
                    val agg = aggregateMacros(confirmedItems)
                    FirebaseFirestoreSyncEngine.enqueueHealthDomainRecord(
                        context = app,
                        recordKey = "meal_${date}_${baseDishId}",
                        domainPayload = JSONObject().apply {
                            put("dish_id", baseDishId)
                            put("meal_slot", normalizedSlot)
                            put("date", date)
                            put("registration_method", "LIVE_FOOD_SCAN")
                            put("total_calories_kcal", agg.totalCalories)
                            put("total_protein_g", agg.totalProteinGrams)
                            put("total_carbs_g", agg.totalCarbsGrams)
                            put("total_fat_g", agg.totalFatGrams)
                            put("total_fibre_g", agg.totalFibreGrams)
                            put("items_count", confirmedItems.size)
                        }
                    )
                }

                val msg = if (allBackendSynced) {
                    "Meal saved & synchronized to $normalizedSlot"
                } else {
                    "Meal saved locally to $normalizedSlot (sync pending until backend is reachable)"
                }
                callback(
                    SaveMealOutcome.Saved(
                        savedDishIds = savedIds,
                        syncedToBackend = allBackendSynced,
                        message = msg
                    )
                )
            } catch (t: Throwable) {
                callback(SaveMealOutcome.Error("Database save failed: ${t.message ?: "unexpected error"}"))
            } finally {
                inFlightConfirmIds.remove(baseDishId)
            }
        }
    }
}
