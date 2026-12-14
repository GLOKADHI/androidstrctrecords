@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Client for StrictRecords Authoritative Health & Maintenance API (/api/health endpoints).
 * Communicates with the local or paired Windows backend.
 */
object HealthMaintenanceClient {

    private const val TAG = "HealthMaintenanceClient"
    private const val ENDPOINT_COOLDOWN_MS = 30_000L
    // The Diet & Health dashboard asks independent sources in parallel. Keep enough
    // workers for those requests so one slow source cannot serialize the whole refresh.
    private val executor = Executors.newFixedThreadPool(8)
    private val endpointCooldownUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    internal fun resetEndpointCacheForTesting() {
        endpointCooldownUntil.clear()
        TaufaPcBridge.lastWorkingEndpoint = null
    }

    private fun account(db: StrictRecordsLocalDb): String {
        return db.getDeviceRegistration()?.optString("account_id").orEmpty().ifBlank {
            db.getConfigValue("account_id", "user_lok")
        }
    }

    private fun getEndpoint(db: StrictRecordsLocalDb): String? {
        val lastWorking = TaufaPcBridge.lastWorkingEndpoint
        if (!lastWorking.isNullOrBlank()) return lastWorking
        val reg = db.getDeviceRegistration()
        val ep = reg?.optString("server_endpoint")?.trimEnd('/')
        if (!ep.isNullOrBlank()) return ep
        return null
    }

    private fun request(
        db: StrictRecordsLocalDb,
        method: String,
        path: String,
        body: JSONObject? = null,
        timeoutMs: Int = 15000,
        onProgress: ((bytesUploaded: Long, totalBytes: Long) -> Unit)? = null
    ): JSONObject {
        val reg = db.getDeviceRegistration()
        val deviceId = reg?.optString("device_id").orEmpty().ifBlank { "android_635e3367ac2b5981" }
        val deviceToken = reg?.optString("device_token").orEmpty().ifBlank { "c82d5bb6ec184e8c6722a5ca17c45801c6df122ffc9c717206eb9d8f95ff6adc" }

        val rawEndpoints = TaufaPcBridge.getCandidateEndpoints(db.appContextForRewards())
        if (rawEndpoints.isEmpty()) {
            return JSONObject().put("success", false).put("error", "PC not registered or paired.")
        }

        val nowMs = System.currentTimeMillis()
        // If registered server_endpoint is an explicit loopback/test server, keep local loopback prioritized and avoid
        // probing unreachable physical LAN IPs unless needed.
        val configuredEp = reg?.optString("server_endpoint")?.trim()?.trimEnd('/').orEmpty()
        val isExplicitLoopback = configuredEp.startsWith("http://127.0.0.1") || configuredEp.startsWith("http://localhost")
        val isCustomMockTestPort = isExplicitLoopback && !configuredEp.endsWith(":8765")
        val filteredEndpoints = if (isCustomMockTestPort) {
            listOf(configuredEp)
        } else {
            val active = rawEndpoints.filter { (endpointCooldownUntil[it] ?: 0L) <= nowMs }
            if (active.isNotEmpty()) active else rawEndpoints.take(3)
        }

        var lastError = "Connection failed."
        for ((idx, endpoint) in filteredEndpoints.withIndex()) {
            val fullUrl = "$endpoint$path"
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    val probeTimeout = if (idx == 0) timeoutMs.coerceAtMost(2200) else timeoutMs.coerceAtMost(1400)
                    connectTimeout = probeTimeout
                    readTimeout = timeoutMs
                    setRequestProperty("Content-Type", "application/json")
                    if (deviceId.isNotBlank()) setRequestProperty("X-Device-Id", deviceId)
                    if (deviceToken.isNotBlank()) {
                        setRequestProperty("X-Device-Token", deviceToken)
                        setRequestProperty("Authorization", "Bearer $deviceToken")
                    }
                }

                if (body != null && method in listOf("POST", "PUT")) {
                    if (!body.has("account_id")) body.put("account_id", account(db))
                    conn.doOutput = true
                    val payload = body.toString().toByteArray(Charsets.UTF_8)
                    conn.setFixedLengthStreamingMode(payload.size)
                    conn.outputStream.use { out ->
                        var written = 0
                        val chunkSize = 8192
                        while (written < payload.size) {
                            val len = (payload.size - written).coerceAtMost(chunkSize)
                            out.write(payload, written, len)
                            written += len
                            onProgress?.invoke(written.toLong(), payload.size.toLong())
                        }
                        out.flush()
                    }
                }

                val code = conn.responseCode
                endpointCooldownUntil.remove(endpoint)
                TaufaPcBridge.lastWorkingEndpoint = endpoint
                val isStream = (code in 200..299)
                val stream = if (isStream) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "{}"

                return runCatching { JSONObject(text) }.getOrElse {
                    JSONObject().put("success", false).put("error", "Invalid server response: $text")
                }
            } catch (e: Exception) {
                lastError = e.message ?: "Connection error to $endpoint"
                endpointCooldownUntil[endpoint] = System.currentTimeMillis() + ENDPOINT_COOLDOWN_MS
                Log.w(TAG, "Request $method $path to $endpoint failed: ${e.message}")
            } finally {
                conn?.disconnect()
            }
        }
        val isOffline = lastError.contains("failed to connect", ignoreCase = true) ||
            lastError.contains("ConnectException", ignoreCase = true) ||
            lastError.contains("SocketTimeout", ignoreCase = true) ||
            lastError.contains("timed out", ignoreCase = true) ||
            lastError.contains("timeout", ignoreCase = true) ||
            lastError.contains("refused", ignoreCase = true) ||
            lastError.contains("ECONNREFUSED", ignoreCase = true) ||
            lastError.contains("ENETUNREACH", ignoreCase = true) ||
            lastError.contains("NoRouteToHost", ignoreCase = true) ||
            lastError.contains("UnknownHost", ignoreCase = true) ||
            lastError.contains("unreachable", ignoreCase = true)

        return JSONObject().put("success", false)
            .put("offline", isOffline)
            .put("error", if (isOffline) "Server unreachable. Saved locally for automatic synchronization." else lastError)
    }

    // ── 1. Daily Overview & Journal ──

    fun submitBathReschedule(db: StrictRecordsLocalDb, payload: JSONObject, callback: (JSONObject) -> Unit) {
        executor.execute {
            callback(request(db, "POST", "/api/bath/reschedule/request", JSONObject(payload.toString()), timeoutMs = 35000))
        }
    }

    fun getBathReschedule(db: StrictRecordsLocalDb, requestId: String, callback: (JSONObject) -> Unit) {
        executor.execute {
            val id = java.net.URLEncoder.encode(requestId, "UTF-8")
            callback(request(db, "GET", "/api/bath/reschedule/request?request_id=$id", timeoutMs = 10000))
        }
    }

    fun getOverview(db: StrictRecordsLocalDb, date: String, callback: (JSONObject) -> Unit) {
        executor.execute {
            val res = request(db, "GET", "/api/health/overview?date=$date&account_id=${account(db)}")
            callback(res)
        }
    }

    fun getDailySummary(db: StrictRecordsLocalDb, date: String, callback: (JSONObject) -> Unit) {
        executor.execute {
            val res = request(db, "GET", "/api/health/daily_summary?date=$date&account_id=${account(db)}")
            callback(res)
        }
    }

    fun getJournal(db: StrictRecordsLocalDb, date: String, callback: (JSONObject) -> Unit) {
        executor.execute {
            val res = request(db, "GET", "/api/health/journal?date=$date&account_id=${account(db)}")
            callback(res)
        }
    }

    // ── 2. Dish Management ──

    fun createDish(
        db: StrictRecordsLocalDb,
        mealSlot: String,
        dishName: String,
        ingredients: String,
        cookingMethod: String,
        date: String,
        dishId: String? = null,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("meal_slot", mealSlot.uppercase())
                put("dish_name", dishName)
                put("ingredients_text", ingredients)
                put("cooking_method", cookingMethod)
                put("date", date)
                put("account_id", account(db))
                if (!dishId.isNullOrBlank()) {
                    put("dish_id", dishId)
                }
            }
            val res = request(db, "POST", "/api/health/dish/create", body)
            callback(res)
        }
    }

    fun uploadDishPhoto(
        db: StrictRecordsLocalDb,
        dishId: String,
        viewAngle: String,
        photoBytes: ByteArray,
        anglePitchDeg: Float?,
        retake: Boolean = true,
        mealSlot: String? = null,
        dishName: String? = null,
        date: String? = null,
        onProgress: ((bytesUploaded: Long, totalBytes: Long) -> Unit)? = null,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val base64 = Base64.encodeToString(photoBytes, Base64.NO_WRAP)
            val body = JSONObject().apply {
                put("dish_id", dishId)
                put("view_angle", viewAngle)
                put("image_base64", base64)
                if (anglePitchDeg != null) put("angle_pitch_deg", anglePitchDeg.toDouble())
                put("camera_source", "ANDROID_CAMERA")
                put("retake", retake)
                if (!mealSlot.isNullOrBlank()) put("meal_slot", mealSlot)
                if (!dishName.isNullOrBlank()) put("dish_name", dishName)
                if (!date.isNullOrBlank()) put("date", date)
            }
            val res = request(db, "POST", "/api/health/dish/photo", body, timeoutMs = 45000, onProgress = onProgress)
            callback(res)
        }
    }

    fun submitDishForAnalysis(
        db: StrictRecordsLocalDb,
        dishId: String,
        mealSlot: String? = null,
        dishName: String? = null,
        date: String? = null,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("dish_id", dishId)
                if (!mealSlot.isNullOrBlank()) put("meal_slot", mealSlot)
                if (!dishName.isNullOrBlank()) put("dish_name", dishName)
                if (!date.isNullOrBlank()) put("date", date)
            }
            val res = request(db, "POST", "/api/health/dish/submit", body, timeoutMs = 60000)
            callback(res)
        }
    }

    fun confirmOrCorrectDish(
        db: StrictRecordsLocalDb,
        dishId: String,
        confirmedName: String?,
        weightLow: Double?,
        weightHigh: Double?,
        calLow: Double?,
        calHigh: Double?,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("dish_id", dishId)
                if (confirmedName != null) put("confirmed_dish_name", confirmedName)
                if (weightLow != null) put("corrected_weight_grams_low", weightLow)
                if (weightHigh != null) put("corrected_weight_grams_high", weightHigh)
                if (calLow != null) put("corrected_calories_low", calLow)
                if (calHigh != null) put("corrected_calories_high", calHigh)
            }
            val res = request(db, "POST", "/api/health/dish/confirm", body)
            callback(res)
        }
    }

    fun recalculateDish(
        db: StrictRecordsLocalDb,
        dishId: String,
        correctedDishName: String,
        pieceCount: Int,
        ingredientsText: String,
        cookingMethod: String,
        callback: (JSONObject) -> Unit
    ) {
        recalculateDishNutrition(
            db = db,
            dishId = dishId,
            correctedDishName = correctedDishName,
            pieceCount = pieceCount,
            ingredientsText = ingredientsText,
            cookingMethod = cookingMethod,
            calibrationOverride = null,
            callback = callback
        )
    }

    fun recalculateDishNutrition(
        db: StrictRecordsLocalDb,
        dishId: String,
        correctedDishName: String?,
        pieceCount: Int?,
        ingredientsText: String?,
        cookingMethod: String?,
        calibrationOverride: JSONObject?,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("dish_id", dishId)
                if (correctedDishName != null) put("corrected_dish_name", correctedDishName)
                if (pieceCount != null) put("piece_count", pieceCount)
                if (ingredientsText != null) put("ingredients_text", ingredientsText)
                if (cookingMethod != null) put("cooking_method", cookingMethod)
                if (calibrationOverride != null) put("calibration_override", calibrationOverride)
            }
            val res = request(db, "POST", "/api/health/dish/recalculate", body, timeoutMs = 45000)
            callback(res)
        }
    }

    fun deleteDish(
        db: StrictRecordsLocalDb,
        dishId: String,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("dish_id", dishId)
                put("account_id", account(db))
            }
            val res = request(db, "POST", "/api/health/dish/delete", body)
            callback(res)
        }
    }

    fun skipDinner(
        db: StrictRecordsLocalDb,
        date: String,
        reason: String,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("date", date)
                put("reason", reason)
                put("account_id", account(db))
            }
            val res = request(db, "POST", "/api/health/dinner/skip", body)
            callback(res)
        }
    }

    // ── 3. Gym & Workouts ──

    fun getGymSummary(db: StrictRecordsLocalDb, date: String, callback: (JSONObject) -> Unit) {
        executor.execute {
            val res = request(db, "GET", "/api/health/gym?date=$date&account_id=${account(db)}")
            callback(res)
        }
    }

    fun recordWorkout(
        db: StrictRecordsLocalDb,
        date: String,
        exerciseName: String,
        sets: Int,
        reps: Int,
        weightKg: Double?,
        durationMins: Int,
        activeCalories: Double?,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("date", date)
                put("account_id", account(db))
                put("exercise_name", exerciseName)
                put("exercise_category", "STRENGTH")
                put("sets", sets)
                put("repetitions", reps)
                if (weightKg != null) put("weight_kg", weightKg)
                put("duration_minutes", durationMins)
                if (activeCalories != null) put("active_calories_burned", activeCalories)
                put("source_type", "MANUAL_LOG")
            }
            val res = request(db, "POST", "/api/health/workout", body)
            callback(res)
        }
    }

    // ── 4. Health Connect & Sync ──

    fun getSyncStatus(db: StrictRecordsLocalDb, date: String, callback: (JSONObject) -> Unit) {
        executor.execute {
            val res = request(db, "GET", "/api/health/sync_status?date=$date&account_id=${account(db)}")
            callback(res)
        }
    }

    fun ingestHealthRecords(
        db: StrictRecordsLocalDb,
        date: String,
        records: JSONArray,
        isHealthConnectConnected: Boolean,
        isGoogleFitInstalled: Boolean,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("date", date)
                put("account_id", account(db))
                put("records", records)
                put("health_connect_connected", isHealthConnectConnected)
                put("google_fit_installed", isGoogleFitInstalled)
            }
            val res = request(db, "POST", "/api/health/sync/ingest", body)
            callback(res)
        }
    }

    // ── 5. Daily Health Report & YouTube Eligibility (70%) ──

    fun getDailyHealthReport(db: StrictRecordsLocalDb, date: String, callback: (JSONObject) -> Unit) {
        executor.execute {
            val res = request(db, "GET", "/api/health/report?date=$date&account_id=${account(db)}")
            callback(res)
        }
    }

    fun evaluateEligibility(db: StrictRecordsLocalDb, date: String, callback: (JSONObject) -> Unit) {
        executor.execute {
            val res = request(db, "GET", "/api/health/eligibility?date=$date&account_id=${account(db)}")
            callback(res)
        }
    }

    fun evaluateActivityGoal(db: StrictRecordsLocalDb, date: String, callback: (JSONObject) -> Unit) {
        executor.execute {
            val res = request(db, "GET", "/api/health/goal?date=$date&account_id=${account(db)}")
            callback(res)
        }
    }

    // ── 6. Guided Health Assistant ──

    fun startGuidedAssistant(
        db: StrictRecordsLocalDb,
        date: String,
        consentGranted: Boolean,
        screenCaptureGranted: Boolean,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("date", date)
                put("account_id", account(db))
                put("consent_granted", consentGranted)
                put("screen_capture_permission_granted", screenCaptureGranted)
                put("send_screenshots_to_gemini", false)
            }
            val res = request(db, "POST", "/api/health/assistant/start", body)
            callback(res)
        }
    }

    fun captureGuidedAssistantStep(
        db: StrictRecordsLocalDb,
        sessionId: String,
        stepId: String?,
        ocrText: String,
        screenshotBytes: ByteArray?,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("session_id", sessionId)
                if (stepId != null) put("step_id", stepId)
                put("ocr_text", ocrText)
                if (screenshotBytes != null) {
                    put("image_base64", Base64.encodeToString(screenshotBytes, Base64.NO_WRAP))
                }
            }
            val res = request(db, "POST", "/api/health/assistant/capture", body)
            callback(res)
        }
    }

    fun confirmGuidedAssistant(
        db: StrictRecordsLocalDb,
        sessionId: String,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("session_id", sessionId)
            }
            val res = request(db, "POST", "/api/health/assistant/confirm", body)
            callback(res)
        }
    }

    fun stopGuidedAssistant(
        db: StrictRecordsLocalDb,
        sessionId: String,
        reason: String = "USER_DISMISSED",
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("session_id", sessionId)
                put("account_id", account(db))
                put("reason", reason)
            }
            val res = request(db, "POST", "/api/health/assistant/stop", body)
            callback(res)
        }
    }

    // ── 7. Mi Fitness Daily Report & Screenshots ──

    fun getMiFitnessDailyReport(
        db: StrictRecordsLocalDb,
        date: String,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val res = request(db, "GET", "/api/health/mifitness/report?date=$date&account_id=${account(db)}")
            callback(res)
        }
    }

    fun saveMiFitnessScreenshot(
        db: StrictRecordsLocalDb,
        date: String,
        screenCategory: String,
        photoBytes: ByteArray,
        extractedOcrText: String = "",
        screenTimestamp: String? = null,
        sha256: String? = null,
        onProgress: ((bytesUploaded: Long, totalBytes: Long) -> Unit)? = null,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val base64 = Base64.encodeToString(photoBytes, Base64.NO_WRAP)
            val body = JSONObject().apply {
                put("date", date)
                put("account_id", account(db))
                put("screen_category", screenCategory)
                put("image_base64", base64)
                put("extracted_ocr_text", extractedOcrText)
                if (!sha256.isNullOrBlank()) put("sha256", sha256)
                if (screenTimestamp != null) {
                    put("screen_timestamp", screenTimestamp)
                    put("captured_at", screenTimestamp)
                }
            }
            val res = request(db, "POST", "/api/health/mifitness/capture", body, timeoutMs = 30000, onProgress = onProgress)
            callback(res)
        }
    }

    fun markMiFitnessScreenUnavailable(
        db: StrictRecordsLocalDb,
        date: String,
        screenCategory: String,
        reason: String,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("date", date)
                put("account_id", account(db))
                put("screen_category", screenCategory)
                put("reason", reason)
            }
            val res = request(db, "POST", "/api/health/mifitness/unavailable", body)
            callback(res)
        }
    }

    fun submitMiFitnessDailyReport(
        db: StrictRecordsLocalDb,
        date: String,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("date", date)
                put("account_id", account(db))
            }
            val res = request(db, "POST", "/api/health/mifitness/submit", body, timeoutMs = 60000)
            callback(res)
        }
    }

    // ── 8. Sweatcoin Daily Report & Screenshots ──

    fun getSweatcoinDailyReport(
        db: StrictRecordsLocalDb,
        date: String,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val res = request(db, "GET", "/api/health/sweatcoin/report?date=$date&account_id=${account(db)}")
            callback(res)
        }
    }

    fun saveSweatcoinScreenshot(
        db: StrictRecordsLocalDb,
        date: String,
        screenCategory: String,
        photoBytes: ByteArray,
        extractedOcrText: String = "",
        screenTimestamp: String? = null,
        sha256: String? = null,
        onProgress: ((bytesUploaded: Long, totalBytes: Long) -> Unit)? = null,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val base64 = Base64.encodeToString(photoBytes, Base64.NO_WRAP)
            val body = JSONObject().apply {
                put("date", date)
                put("account_id", account(db))
                put("screen_category", screenCategory)
                put("image_base64", base64)
                put("extracted_ocr_text", extractedOcrText)
                if (!sha256.isNullOrBlank()) put("sha256", sha256)
                if (screenTimestamp != null) {
                    put("screen_timestamp", screenTimestamp)
                    put("captured_at", screenTimestamp)
                }
            }
            val res = request(db, "POST", "/api/health/sweatcoin/capture", body, timeoutMs = 30000, onProgress = onProgress)
            callback(res)
        }
    }

    fun markSweatcoinScreenUnavailable(
        db: StrictRecordsLocalDb,
        date: String,
        screenCategory: String,
        reason: String,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("date", date)
                put("account_id", account(db))
                put("screen_category", screenCategory)
                put("reason", reason)
            }
            val res = request(db, "POST", "/api/health/sweatcoin/unavailable", body)
            callback(res)
        }
    }

    fun submitSweatcoinDailyReport(
        db: StrictRecordsLocalDb,
        date: String,
        callback: (JSONObject) -> Unit
    ) {
        executor.execute {
            val body = JSONObject().apply {
                put("date", date)
                put("account_id", account(db))
            }
            val res = request(db, "POST", "/api/health/sweatcoin/submit", body, timeoutMs = 60000)
            callback(res)
        }
    }
}
