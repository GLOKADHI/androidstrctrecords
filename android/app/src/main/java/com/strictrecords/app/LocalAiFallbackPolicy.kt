@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONObject

/** Pure policy: a rejection is never a reason to try a more lenient model. */
object LocalAiFallbackPolicy {
    const val PROVIDER = "ON_DEVICE_GEMMA"
    const val MODEL = "Gemma 4 E2B"
    fun shouldFallback(status: String, score: Int?): Boolean = score == null && status.uppercase() in
        setOf("UNCONFIGURED", "DISABLED", "FAILED_RETRYABLE", "PROCESSING_ERROR")

    fun validateResponse(submissionId: String, raw: String): JSONObject {
        var text = raw.trim()
        if (text.startsWith("```")) text = text.substringAfter('\n').substringBeforeLast("```").trim()
        val json = JSONObject(text)
        require(json.optString("submission_id") == submissionId) { "Model submission identity mismatch" }
        val score = json.get("score")
        require(score is Number && score.toDouble().isFinite() && score.toDouble() % 1.0 == 0.0 && score.toInt() in 0..8) {
            "Model must return an integer score from 0 to 8"
        }
        for (field in listOf("category_match", "description_match", "evidence_match")) {
            require(json.get(field) is Boolean) { "Invalid model evidence flags" }
        }
        require(json.getString("evidence_quality").uppercase() in setOf("HIGH", "MEDIUM", "LOW", "INSUFFICIENT")) {
            "Invalid model evidence quality"
        }
        require(json.getString("reason").isNotBlank()) { "Model explanation missing" }
        require(!json.optBoolean("is_demo") && !json.optBoolean("is_mock")) { "Mock output rejected" }
        return json
    }
}
