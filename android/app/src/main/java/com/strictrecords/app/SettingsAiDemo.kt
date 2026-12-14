@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Shared entry points used by Settings and the physical-device regression. */
object SettingsAiDemo {
    fun evaluate(context: Context?, category: String, description: String, images: List<ByteArray>,
        filenames: List<String> = emptyList(), taskType: String = "study", checkDuplicate: Boolean = true
    ): TaufaAiValidator.UnifiedEvaluationResult = TaufaAiValidator.evaluateSubmission(
        context = context, category = category, description = description, images = images, filenames = filenames,
        taskType = taskType, mode = "DEMO", checkDuplicate = checkDuplicate, useOnDeviceDemo = true)

    fun analyze(context: Context, bytes: ByteArray) = OnDeviceAiFallback.analyzeDemo(context, bytes)

    fun analyzeUri(context: Context, uri: Uri): JSONObject = try {
        val bytes = context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "Image unreadable" }
            ByteArrayOutputStream().use { output ->
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= TaufaAiValidator.MAX_PHOTO_BYTES) { "Image exceeds 25 MB" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        }
        analyze(context, bytes)
    } catch (error: Exception) {
        JSONObject().put("status", "FAILED").put("provider", LocalAiFallbackPolicy.PROVIDER)
            .put("model", LocalAiFallbackPolicy.MODEL).put("reason", "Image could not be read (${error.javaClass.simpleName}).")
            .put("is_demo", true).put("points_changed", false)
    }
}
