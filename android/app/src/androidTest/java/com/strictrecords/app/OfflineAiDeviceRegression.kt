package com.strictrecords.app

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.security.MessageDigest

/** Real native decoder/inference check; never calls proof submission or ledger APIs. */
object OfflineAiDeviceRegression {
    fun runSettingsDemo(instrumentation: Instrumentation) {
        val context = instrumentation.targetContext
        val report = JSONObject().put("test", "settings_native_gemma_demos")
        try {
            val before = ledgerSnapshot(context.getDatabasePath("strictrecords_android.db"))
            val bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(Color.RED)
            val bytes = ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray()
            }
            bitmap.recycle()
            val evaluation = SettingsAiDemo.evaluate(context, "STUDY",
                "Completed timestamped handwritten calculus integration exercises during the hour.",
                listOf(bytes), listOf("settings-demo-red.png"), checkDuplicate = false)
            report.put("proof_demo", evaluation.toJsonObject())
            check(evaluation.isDemo && evaluation.mode == "DEMO" && evaluation.realPointsAwarded == 0)
            check(evaluation.modelVersion == LocalAiFallbackPolicy.MODEL)
            check(evaluation.reasonCodes.contains("ON_DEVICE_GEMMA_DEMO"))
            check(evaluation.status in setOf("INVALID", "INSUFFICIENT_EVIDENCE") && evaluation.score == 0 && evaluation.recommendedAction == "reject") {
                "Native demo must reject unrelated red proof: ${evaluation.status}; ${evaluation.reasoningSummary}"
            }
            val analysis = SettingsAiDemo.analyze(context, bytes)
            check(analysis.optString("status") == "COMPLETED") { analysis.toString() }
            check(analysis.optString("provider") == LocalAiFallbackPolicy.PROVIDER)
            check(analysis.optString("summary").contains("red", true)) { "Native analysis did not describe red image" }
            check(!analysis.has("score") && !analysis.optBoolean("points_changed", true))
            report.put("image_analysis_demo", analysis)
            val after = ledgerSnapshot(context.getDatabasePath("strictrecords_android.db"))
            check(before.toString() == after.toString()) { "Demo changed points history" }
            report.put("ledger_unchanged", true).put("ledger_before", before).put("ledger_after", after)
                .put("passed", true)
            File(context.filesDir, "settings-ai-demo-verification.json").writeText(report.toString(2))
            instrumentation.finish(Activity.RESULT_OK, Bundle().apply { putString("report", report.toString()) })
        } catch (error: Throwable) {
            report.put("passed", false).put("error_type", error.javaClass.simpleName).put("error", error.message)
            File(context.filesDir, "settings-ai-demo-verification.json").writeText(report.toString(2))
            instrumentation.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("report", report.toString()) })
        }
    }

    /** UI-only regression: no native inference or score mutations are necessary. */
    fun runCard(instrumentation: Instrumentation) {
        val context = instrumentation.targetContext
        val report = JSONObject().put("test", "ai_card_without_openai_profiles")
        try {
            val before = ledgerSnapshot(context.getDatabasePath("strictrecords_android.db"))
            var renderedText = ""
            instrumentation.runOnMainSync {
                fun texts(view: android.view.View): String = when (view) {
                    is android.widget.TextView -> view.text.toString()
                    is android.view.ViewGroup -> (0 until view.childCount).joinToString("\n") { texts(view.getChildAt(it)) }
                    else -> ""
                }
                renderedText = texts(AiHealthSettingsCard.create(context) {})
            }
            check(!renderedText.contains("OPENAI FALLBACK PROFILES"))
            check(!Regex("OpenAI API [1-5]").containsMatchIn(renderedText))
            check(renderedText.contains("PRIMARY PROVIDER: Taufa AI"))
            check(renderedText.contains("Gemma 4 E2B"))
            check(renderedText.contains("READY · OFFLINE GEMMA"))
            var proofText = ""
            instrumentation.runOnMainSync {
                val view = android.widget.TextView(context)
                ProofAiReadiness.render(view, AiServiceHealthManager.getCachedHealthRecord(context))
                proofText = view.text.toString()
            }
            check(proofText.contains("Offline Gemma ready"))
            val after = ledgerSnapshot(context.getDatabasePath("strictrecords_android.db"))
            check(before.toString() == after.toString())
            report.put("profile_rows_removed", true).put("taufa_retained", true)
                .put("offline_gemma_ready", true).put("actual_proof_badge", proofText)
                .put("ledger_unchanged", true).put("passed", true)
            File(context.filesDir, "ai-card-verification.json").writeText(report.toString(2))
            instrumentation.finish(Activity.RESULT_OK, Bundle().apply { putString("report", report.toString()) })
        } catch (error: Throwable) {
            report.put("passed", false).put("error", error.message)
            instrumentation.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("report", report.toString()) })
        }
    }

    fun run(instrumentation: Instrumentation) {
        val context = instrumentation.targetContext
        val report = JSONObject().put("test", "offline_gemma_image_fallback")
            .put("pc_bridge_called", false).put("network_inference_used", false).put("ledger_write_requested", false)
        try {
            val ledgerBefore = ledgerSnapshot(context.getDatabasePath("strictrecords_android.db"))
            val verified = CountDownLatch(1)
            var verification = ""
            OnDeviceModelStore.verifyAsync(context) { verification = it; verified.countDown() }
            check(verified.await(150, TimeUnit.SECONDS)) { "Model verification timed out" }
            report.put("model_verification", verification)
            check(OnDeviceModelStore.isReady(context)) { verification }
            report.put("vision_probe", OnDeviceAiFallback.test(context))
            val bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(Color.WHITE)
            val bytes = ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray()
            }
            bitmap.recycle()
            val failure = TaufaAiValidator.TaufaValidationResult(submissionId = "offline_diagnostic_no_ledger",
                validatorStatus = "FAILED_RETRYABLE", reason = "Diagnostic simulates PC/cloud unavailable")
            val result = OnDeviceAiFallback.fallback(context, failure, "STUDY",
                "Completed timestamped handwritten calculus integration exercises during the hour.",
                listOf(bytes), listOf("blank-diagnostic.png"), "Diagnostic only · no production activity")
            report.put("provider", result.validationProvider).put("score", result.score)
                .put("qualifies_for_points", result.qualifiesForPoints).put("reason", result.reason)
            check(result.validationProvider == LocalAiFallbackPolicy.PROVIDER && result.score == 0 && !result.qualifiesForPoints) {
                "Blank evidence must be rejected by the real on-device model"
            }
            check(OnDeviceAiFallback.verifiedAt(context) > 0L) { "Real inference did not persist runtime verification" }
            val originalHealth = AiServiceHealthManager.getCachedHealthRecord(context)
            try {
                AiServiceHealthManager.saveHealthRecord(context, AiServiceHealthManager.HealthRecord(
                    activeProvider = "UNAVAILABLE", taufaStatus = "UNAVAILABLE", openaiStatus = "UNAVAILABLE",
                    lastHealthCheckMs = System.currentTimeMillis(), responseLatencyMs = 15045))
                val effective = AiServiceHealthManager.getCachedHealthRecord(context)
                check(effective.activeProvider == LocalAiFallbackPolicy.PROVIDER && effective.isAvailable)
                check(effective.taufaStatus == "UNAVAILABLE") { "Offline success must not pretend Taufa is connected" }
                check(TaufaPcBridge.checkStatus(context).ready) { "Bridge ignored verified offline fallback" }
                report.put("remote_unavailable_does_not_override_native", true)
                    .put("effective_ui_status", effective.effectiveUiStatus())
                val rendered = CountDownLatch(1)
                var renderedText = ""
                instrumentation.runOnMainSync {
                    fun texts(view: android.view.View): String = when (view) {
                        is android.widget.TextView -> view.text.toString()
                        is android.view.ViewGroup -> (0 until view.childCount).joinToString("\n") { texts(view.getChildAt(it)) }
                        else -> ""
                    }
                    renderedText = texts(AiHealthSettingsCard.create(context) {})
                    rendered.countDown()
                }
                check(rendered.await(10, TimeUnit.SECONDS))
                check(renderedText.contains("READY · OFFLINE GEMMA")) { "Actual AI card did not show offline readiness" }
                var proofBadge = ""
                instrumentation.runOnMainSync {
                    val view = android.widget.TextView(context)
                    ProofAiReadiness.render(view, effective)
                    proofBadge = view.text.toString()
                }
                check(proofBadge.contains("Offline Gemma ready")) { "Actual proof badge ignored Gemma readiness" }
                report.put("actual_proof_badge", proofBadge)
                check(!renderedText.contains("run Test Model to verify")) { "Old installed-only status remained" }
                report.put("actual_ai_card_ready", true)
            } finally { AiServiceHealthManager.saveHealthRecord(context, originalHealth) }
            val removed = runCatching {
                context.packageManager.getActivityInfo(android.content.ComponentName(context, "com.strictrecords.app.OnDeviceAiSettingsActivity"), 0)
            }.isFailure
            check(removed) { "Standalone model settings page still registered" }
            report.put("standalone_setup_page_removed", true)
            val ledgerAfter = ledgerSnapshot(context.getDatabasePath("strictrecords_android.db"))
            report.put("ledger_before", ledgerBefore).put("ledger_after", ledgerAfter)
                .put("ledger_unchanged", ledgerBefore.toString() == ledgerAfter.toString())
            check(ledgerBefore.toString() == ledgerAfter.toString()) { "Ledger changed during the read-only AI test" }
            report.put("passed", true)
            File(context.filesDir, "offline-ai-device-verification.json").writeText(report.toString(2))
            instrumentation.finish(Activity.RESULT_OK, Bundle().apply { putString("report", report.toString()) })
        } catch (error: Throwable) {
            report.put("passed", false).put("error_type", error.javaClass.simpleName).put("error", error.message)
            File(context.filesDir, "offline-ai-device-verification.json").writeText(report.toString(2))
            instrumentation.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("report", report.toString()) })
        }
    }

    private fun ledgerSnapshot(file: File): JSONObject {
        val snapshot = JSONObject()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            for (table in listOf("score_events", "points_transactions", "points_history", "farm_ledger_events")) {
                val exists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { it.moveToFirst() }
                if (!exists) continue
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0
                db.rawQuery("SELECT * FROM $table ORDER BY rowid", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        for (column in 0 until cursor.columnCount) {
                            val value = when (cursor.getType(column)) {
                                android.database.Cursor.FIELD_TYPE_NULL -> byteArrayOf()
                                android.database.Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(column)
                                else -> cursor.getString(column).toByteArray(Charsets.UTF_8)
                            }
                            digest.update(cursor.getType(column).toByte())
                            digest.update(java.nio.ByteBuffer.allocate(4).putInt(value.size).array())
                            digest.update(value)
                        }
                        count++
                    }
                }
                snapshot.put(table, JSONObject().put("rows", count).put("sha256", digest.digest().joinToString("") { "%02x".format(it) }))
            }
        }
        return snapshot
    }
}
