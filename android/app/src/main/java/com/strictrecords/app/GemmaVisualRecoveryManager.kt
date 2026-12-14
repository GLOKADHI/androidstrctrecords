@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Gemma Visual Recovery Manager.
 *
 * Invoked ONLY when deterministic navigation is stuck:
 * - Expected page title is absent
 * - Expected navigation control is unavailable
 * - Navigation action has no confirmed result
 * - Layout changes after update
 * - Unexpected pop-up appears
 * - Page remains loading beyond timeout
 * - Application error screen appears (e.g. Blood Pressure crash)
 * - Scroll position did not change after scroll
 *
 * Sequence:
 * 1. Stop current navigation sequence.
 * 2. Delay briefly (200ms) for pending animations.
 * 3. Hide floating overlay.
 * 4. Capture screenshot via MediaProjection.
 * 5. Query Gemma vision endpoint with structured schema.
 * 6. Validate recommendation through HealthNavigationPolicy.
 * 7. Bounded recovery: 1st=retry, 2nd=Gemma, 3rd=ask user.
 */
object GemmaVisualRecoveryManager {

    private const val TAG = "GemmaVisualRecovery"
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    data class RecommendedAction(
        val type: String, // TAP | SCROLL | BACK | WAIT | STOP | ASK_USER
        val targetDescription: String?,
        val direction: String?
    )

    data class RecoveryDecision(
        val application: String,
        val currentPage: String,
        val expectedPage: String,
        val pageMatch: Boolean,
        val visibleSections: List<String>,
        val loadingState: String, // LOADING | STABLE | ERROR | UNKNOWN
        val recommendedAction: RecommendedAction,
        val expectedResult: String,
        val confidence: String, // LOW | MEDIUM | HIGH
        val requiresUserAction: Boolean,
        val reason: String,
        val rawJson: JSONObject
    )

    /**
     * Executes recovery analysis by capturing the current frame and querying Gemma vision.
     */
    fun performRecoveryAnalysis(
        context: Context,
        db: StrictRecordsLocalDb,
        app: HealthNavigationPolicy.RegisteredHealthApp,
        expectedStep: String,
        expectedPage: String,
        lastSuccessfulAction: String,
        visibleTexts: List<String>,
        history: List<String>,
        errorMessage: String? = null,
        callback: (RecoveryDecision?, String?) -> Unit
    ) {
        val captureService = HealthScreenCaptureService.activeInstance
        if (captureService == null) {
            callback(null, "HealthScreenCaptureService is not active.")
            return
        }

        // Hide floating toolbar so it does not appear in recovery screenshot
        FloatingHealthAssistantController.hide()

        mainHandler.postDelayed({
            captureService.captureCurrentFrame("GEMMA_RECOVERY") { file, sha256, err ->
                if (file == null || !file.exists()) {
                    FloatingHealthAssistantController.show(context, db)
                    callback(null, err ?: "Failed to capture recovery frame.")
                    return@captureCurrentFrame
                }

                executor.execute {
                    try {
                        val decision = queryGemmaVision(
                            context = context,
                            db = db,
                            imageFile = file,
                            app = app,
                            expectedStep = expectedStep,
                            expectedPage = expectedPage,
                            lastAction = lastSuccessfulAction,
                            visibleTexts = visibleTexts,
                            history = history,
                            errorMessage = errorMessage
                        )

                        mainHandler.post {
                            // Restore floating toolbar
                            FloatingHealthAssistantController.show(context, db)
                            callback(decision, null)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error in Gemma recovery analysis: ${e.message}", e)
                        mainHandler.post {
                            FloatingHealthAssistantController.show(context, db)
                            callback(null, e.message)
                        }
                    }
                }
            }
        }, 220)
    }

    private fun queryGemmaVision(
        context: Context,
        db: StrictRecordsLocalDb,
        imageFile: File,
        app: HealthNavigationPolicy.RegisteredHealthApp,
        expectedStep: String,
        expectedPage: String,
        lastAction: String,
        visibleTexts: List<String>,
        history: List<String>,
        errorMessage: String?
    ): RecoveryDecision {
        val imageBytes = imageFile.readBytes()
        val base64Image = Base64.encodeToString(imageBytes, Base64.NO_WRAP)

        // Try querying backend recovery endpoint first
        val backendResult = queryBackendRecovery(
            db = db,
            base64Image = base64Image,
            app = app.name,
            expectedStep = expectedStep,
            expectedPage = expectedPage,
            lastAction = lastAction,
            visibleTexts = visibleTexts,
            history = history,
            errorMessage = errorMessage
        )

        if (backendResult != null) {
            return backendResult
        }

        // Fallback: analyze locally using heuristic & visible accessibility texts
        return buildHeuristicDecision(
            app = app,
            expectedStep = expectedStep,
            expectedPage = expectedPage,
            visibleTexts = visibleTexts,
            errorMessage = errorMessage
        )
    }

    private fun queryBackendRecovery(
        db: StrictRecordsLocalDb,
        base64Image: String,
        app: String,
        expectedStep: String,
        expectedPage: String,
        lastAction: String,
        visibleTexts: List<String>,
        history: List<String>,
        errorMessage: String?
    ): RecoveryDecision? {
        val endpoint = db.getDeviceRegistration()?.optString("server_endpoint")?.trimEnd('/')
            ?: TaufaPcBridge.lastWorkingEndpoint?.trimEnd('/')
            ?: return null

        val payload = JSONObject().apply {
            put("application", app)
            put("expected_step", expectedStep)
            put("expected_page", expectedPage)
            put("last_action", lastAction)
            put("visible_texts", JSONArray(visibleTexts))
            put("navigation_history", JSONArray(history))
            if (errorMessage != null) put("error_message", errorMessage)
            put("image_base64", base64Image)
        }

        try {
            val url = URL("$endpoint/api/health/recovery/analyze")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
            }

            if (conn.responseCode == 200) {
                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(resp)
                if (json.optBoolean("success", true)) {
                    val data = if (json.has("decision")) json.getJSONObject("decision") else json
                    return parseDecisionJson(data)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Backend recovery endpoint unavailable: ${e.message}")
        }
        return null
    }

    fun parseDecisionJson(data: JSONObject): RecoveryDecision {
        val actionObj = data.optJSONObject("recommended_action") ?: JSONObject()
        val recAction = RecommendedAction(
            type = actionObj.optString("type", "WAIT").uppercase(),
            targetDescription = actionObj.optString("target_description").takeIf { it.isNotBlank() },
            direction = actionObj.optString("direction").takeIf { it.isNotBlank() }
        )

        val visibleSecs = mutableListOf<String>()
        val arr = data.optJSONArray("visible_sections")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                visibleSecs.add(arr.optString(i))
            }
        }

        return RecoveryDecision(
            application = data.optString("application", "MI_FITNESS"),
            currentPage = data.optString("current_page", "UNKNOWN"),
            expectedPage = data.optString("expected_page", ""),
            pageMatch = data.optBoolean("page_match", false),
            visibleSections = visibleSecs,
            loadingState = data.optString("loading_state", "STABLE").uppercase(),
            recommendedAction = recAction,
            expectedResult = data.optString("expected_result", ""),
            confidence = data.optString("confidence", "MEDIUM").uppercase(),
            requiresUserAction = data.optBoolean("requires_user_action", false),
            reason = data.optString("reason", ""),
            rawJson = data
        )
    }

    /**
     * Local fallback heuristic decision using screen texts when offline or server unreachable.
     */
    fun buildHeuristicDecision(
        app: HealthNavigationPolicy.RegisteredHealthApp,
        expectedStep: String,
        expectedPage: String,
        visibleTexts: List<String>,
        errorMessage: String?
    ): RecoveryDecision {
        val textsLower = visibleTexts.map { it.lowercase() }
        val isError = textsLower.any { it.contains("runtimeerror") || it.contains("exceptionview") || it.contains("fatal error") } ||
                      (errorMessage != null && (errorMessage.contains("runtimeerror", ignoreCase = true) || errorMessage.contains("crash", ignoreCase = true)))
        val isLoading = textsLower.any { it.contains("loading") || it.contains("minting") || it.contains("please wait") }

        val actionType: String
        val targetDesc: String?
        val reason: String
        val confidence: String

        when {
            isError -> {
                actionType = "BACK"
                targetDesc = "Back"
                reason = "Application error screen detected; navigating back once to return to dashboard."
                confidence = "HIGH"
            }
            isLoading -> {
                actionType = "WAIT"
                targetDesc = null
                reason = "Screen is in a loading or minting state. Waiting for data to settle."
                confidence = "HIGH"
            }
            app == HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS && textsLower.any { it == "health" } -> {
                actionType = "TAP"
                targetDesc = expectedPage.ifBlank { "Health" }
                reason = "Health dashboard is visible. Proceeding to target metric."
                confidence = "MEDIUM"
            }
            app == HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN && textsLower.any { it == "home" } -> {
                actionType = "TAP"
                targetDesc = "Balance"
                reason = "Sweatcoin Home is visible. Opening balance card."
                confidence = "MEDIUM"
            }
            else -> {
                actionType = "ASK_USER"
                targetDesc = null
                reason = "Unrecognized application layout. User assistance required."
                confidence = "LOW"
            }
        }

        val json = JSONObject().apply {
            put("application", app.name)
            put("current_page", if (isError) "ERROR_PAGE" else if (isLoading) "LOADING_PAGE" else "UNKNOWN")
            put("expected_page", expectedPage)
            put("page_match", false)
            put("visible_sections", JSONArray(visibleTexts.take(8)))
            put("loading_state", if (isLoading) "LOADING" else if (isError) "ERROR" else "STABLE")
            put("recommended_action", JSONObject().apply {
                put("type", actionType)
                if (targetDesc != null) put("target_description", targetDesc)
                put("direction", null)
            })
            put("expected_result", "Safe progression without data mutation")
            put("confidence", confidence)
            put("requires_user_action", actionType == "ASK_USER" || confidence == "LOW")
            put("reason", reason)
        }

        return parseDecisionJson(json)
    }

    /**
     * Validates whether a Gemma recovery recommendation conforms to the Read-Only policy.
     */
    fun validateRecommendation(
        decision: RecoveryDecision,
        foregroundPackage: String?
    ): HealthNavigationPolicy.ValidationResult {
        val rec = decision.recommendedAction
        val actionType = try {
            when (rec.type) {
                "TAP" -> HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS
                "SCROLL" -> HealthNavigationPolicy.ReadOnlyActionType.SCROLL_DOWN
                "BACK" -> HealthNavigationPolicy.ReadOnlyActionType.NAVIGATE_BACK
                "WAIT" -> HealthNavigationPolicy.ReadOnlyActionType.WAIT_FOR_LOADING
                "STOP" -> HealthNavigationPolicy.ReadOnlyActionType.STOP_AUTOMATION
                "ASK_USER" -> HealthNavigationPolicy.ReadOnlyActionType.STOP_AUTOMATION
                else -> return HealthNavigationPolicy.ValidationResult(false, "BLOCKED: Unknown action type '${rec.type}'")
            }
        } catch (_: Exception) {
            return HealthNavigationPolicy.ValidationResult(false, "BLOCKED: Invalid action '${rec.type}'")
        }

        return HealthNavigationPolicy.validateAction(
            actionType = actionType,
            foregroundPackage = foregroundPackage,
            targetText = rec.targetDescription,
            targetDescription = rec.targetDescription
        )
    }
}
