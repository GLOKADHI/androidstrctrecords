@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Robust Central Upload Manager for Health Screenshots captured via Floating Eye or Notification.
 *
 * Solves:
 * 1. Automatic upload upon capture button click and manual batch upload ("Upload Evidence").
 * 2. Deadlock-free batch upload and synchronization of all pending captures stored in health_captures/.
 * 3. Canonical category mapping between saved screenshots and daily report categories (Mi Fitness & Sweatcoin).
 * 4. Explicit backend receipt acknowledgement, real byte/file progress, and strict 4-stage lifecycle:
 *    CAPTURED -> UPLOADED -> ANALYZED -> SYNCHRONIZED.
 */
object HealthCaptureUploadManager {

    private const val TAG = "HealthCaptureUpload"
    private val mainHandler = Handler(Looper.getMainLooper())

    enum class EvidenceLifecycleState {
        CAPTURED,
        UPLOADED,
        ANALYZED,
        SYNCHRONIZED
    }

    data class UploadOutcome(
        val success: Boolean,
        val error: String? = null,
        val syncedViaCloud: Boolean = false,
        val receiptId: String = "",
        val acknowledged: Boolean = false,
        val bytesTransferred: Long = 0L
    )

    data class UploadProgressSnapshot(
        val isUploading: Boolean = false,
        val currentFileIndex: Int = 0,
        val totalFiles: Int = 0,
        val currentFileName: String = "",
        val bytesUploaded: Long = 0L,
        val totalBytes: Long = 0L,
        val lastReceiptId: String = "",
        val lastError: String? = null
    )

    @Volatile
    var currentProgressSnapshot: UploadProgressSnapshot = UploadProgressSnapshot()
        private set

    private val progressListeners = CopyOnWriteArrayList<(UploadProgressSnapshot) -> Unit>()

    fun addProgressListener(listener: (UploadProgressSnapshot) -> Unit) {
        if (!progressListeners.contains(listener)) progressListeners.add(listener)
    }

    fun removeProgressListener(listener: (UploadProgressSnapshot) -> Unit) {
        progressListeners.remove(listener)
    }

    private fun publishProgress(snapshot: UploadProgressSnapshot) {
        currentProgressSnapshot = snapshot
        mainHandler.post {
            progressListeners.forEach { it(snapshot) }
        }
    }

    fun getEvidenceStorageDirectory(context: Context): File =
        File(context.filesDir, "health_captures")

    fun resolveLifecycleState(meta: JSONObject): EvidenceLifecycleState {
        val uploaded = meta.optBoolean("uploaded", false)
        val acked = meta.optBoolean("backend_ack_received", false) ||
            meta.optString("backend_capture_id").isNotBlank() ||
            meta.optString("receipt_id").isNotBlank() ||
            meta.optBoolean("cloud_synced", false)
        val analyzed = meta.optBoolean("analyzed", false)
        val synchronized = meta.optBoolean("synchronized", false)
        val rawState = meta.optString("lifecycle_state", "").uppercase(Locale.US)

        return when {
            (synchronized || rawState == "SYNCHRONIZED") && uploaded && acked && analyzed ->
                EvidenceLifecycleState.SYNCHRONIZED
            (analyzed || rawState == "ANALYZED") && uploaded && acked ->
                EvidenceLifecycleState.ANALYZED
            (uploaded && acked) || rawState == "UPLOADED" && acked ->
                EvidenceLifecycleState.UPLOADED
            else -> EvidenceLifecycleState.CAPTURED
        }
    }

    fun normalizeBackendCategory(targetApp: String, rawCategory: String?): String {
        val clean = rawCategory.orEmpty().trim().uppercase(Locale.US)
        if (targetApp.equals("SWEATCOIN", ignoreCase = true)) {
            return when (clean) {
                "DAILY_OVERVIEW", "SWEATCOIN_HOME", "HOME", "MY_STATS" -> "DAILY_OVERVIEW"
                "VERIFIED_STEPS", "SWEATCOIN_STEPS", "STEPS", "DAILY_GOAL", "VISIBLE_ACTIVITY" -> "VERIFIED_STEPS"
                "DAILY_EARNINGS", "SWEATCOIN_BALANCE", "BALANCE", "WAIT_FOR_MINTING", "SPEND_AND_BONUSES" -> "DAILY_EARNINGS"
                "ACTIVITY_HISTORY", "SWEATCOIN_TRANSACTIONS", "SWEATCOIN_ALL_TRANSACTIONS", "TRANSACTIONS" -> "ACTIVITY_HISTORY"
                else -> "DAILY_OVERVIEW"
            }
        }
        return when (clean) {
            "DAILY_OVERVIEW", "HEALTH_OVERVIEW", "BLOOD_PRESSURE", "STRESS", "VITALITY_SCORE" -> "DAILY_OVERVIEW"
            "SLEEP_SUMMARY", "SLEEP" -> "SLEEP_SUMMARY"
            "STEPS" -> "STEPS"
            "ACTIVE_CALORIES", "CALORIES_BREAKDOWN" -> "ACTIVE_CALORIES"
            "TOTAL_CALORIES", "LOWER_METRICS" -> "TOTAL_CALORIES"
            "HEART_RATE", "HEART_RATE_SUMMARY" -> "HEART_RATE"
            "RESTING_HEART_RATE" -> "RESTING_HEART_RATE"
            "EXERCISE_HISTORY", "WORKOUT_HISTORY", "WORKOUTS" -> "EXERCISE_HISTORY"
            else -> "DAILY_OVERVIEW"
        }
    }

    data class CaptureItem(
        val file: File,
        val jsonFile: File?,
        val meta: JSONObject,
        val sourceApp: String, // "MI_FITNESS", "SWEATCOIN", "OTHER"
        val category: String?,
        val timestamp: Long,
        val isUploaded: Boolean,
        val sha256: String,
        val foregroundPackage: String,
        val lifecycleState: EvidenceLifecycleState = EvidenceLifecycleState.CAPTURED,
        val backendAckReceived: Boolean = false,
        val backendReceiptId: String = "",
        val fileSizeBytes: Long = file.length(),
        val captureDateIso: String? = HealthEyeCycleManager.resolveCaptureDateIso(null, timestamp)
    ) {
        val isDateReconciliationRequired: Boolean get() = captureDateIso.isNullOrBlank()
        val captureDateDisplay: String get() = captureDateIso ?: HealthEyeCycleManager.DATE_RECONCILIATION_REQUIRED
        fun isCapturedOnDate(dateIso: String): Boolean = !captureDateIso.isNullOrBlank() && captureDateIso == dateIso
        val displayDate: String
            get() = if (timestamp > 946684800000L) {
                SimpleDateFormat("dd MMM, hh:mm:ss a", Locale.US).format(Date(timestamp))
            } else {
                HealthEyeCycleManager.DATE_RECONCILIATION_REQUIRED
            }
        val sizeKb: Long get() = fileSizeBytes / 1024
    }

    /**
     * Retrieves all saved health capture screenshots from local app storage.
     */
    fun getAllCaptures(context: Context): List<CaptureItem> {
        val dir = getEvidenceStorageDirectory(context)
        if (!dir.exists() || !dir.isDirectory) return emptyList()

        val pngFiles = dir.listFiles { f ->
            f.isFile && f.extension.lowercase(Locale.US) in setOf("png", "webp", "jpg", "jpeg")
        }
            .orEmpty()
            .sortedBy { it.lastModified() } // chronological order

        return pngFiles.map { file ->
            val jsonFile = File(dir, "${file.nameWithoutExtension}.json").takeIf { it.exists() }
            val meta = if (jsonFile != null) {
                try { JSONObject(jsonFile.readText()) } catch (_: Exception) { JSONObject() }
            } else JSONObject()

            val src = meta.optString("source_app", "")
            val fg = meta.optString("foreground_package", "")
            val trigger = meta.optString("trigger", "")
            val ignoredReason = meta.optString("ignored_reason", "")
            val isSelfPkg = fg == context.packageName || fg == "com.strictrecords.app"
            val sourceApp = when {
                src.contains("SWEATCOIN", ignoreCase = true) || fg == "in.sweatco.app" -> "SWEATCOIN"
                src.contains("MI_FITNESS", ignoreCase = true) || fg.contains("xiaomi") -> "MI_FITNESS"
                src.contains("OTHER", ignoreCase = true) || isSelfPkg -> "OTHER"
                else -> "OTHER"
            }

            val lifecycle = resolveLifecycleState(meta)
            val receiptId = meta.optString("receipt_id").ifBlank { meta.optString("backend_capture_id") }
            val acked = meta.optBoolean("backend_ack_received", false) || receiptId.isNotBlank() || meta.optBoolean("cloud_synced", false)
            val isUploaded = (meta.optBoolean("uploaded", false) && acked) || ignoredReason.isNotBlank()
            val cat = meta.optString("category").takeIf { it.isNotBlank() }
                ?: meta.optString("section_category").takeIf { it.isNotBlank() }
                ?: meta.optString("uploaded_category").takeIf { it.isNotBlank() }
                ?: inferCategoryFromTrigger(sourceApp, trigger)

            val sha = meta.optString("sha256").ifBlank {
                try {
                    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
                } catch (_: Exception) { "" }
            }

            val rawDateIso = meta.optString("capture_date_iso").takeIf { it.isNotBlank() }
                ?: meta.optString("collection_date_iso").takeIf { it.isNotBlank() }
                ?: meta.optString("date").takeIf { it.isNotBlank() }
            val ts = meta.optLong("captured_at_epoch_ms", file.lastModified())
            val resolvedCaptureDateIso = HealthEyeCycleManager.resolveCaptureDateIso(rawDateIso, ts)

            CaptureItem(
                file = file,
                jsonFile = jsonFile,
                meta = meta,
                sourceApp = sourceApp,
                category = cat,
                timestamp = ts,
                isUploaded = isUploaded,
                sha256 = sha,
                foregroundPackage = fg,
                lifecycleState = if (isUploaded && lifecycle == EvidenceLifecycleState.CAPTURED) EvidenceLifecycleState.UPLOADED else lifecycle,
                backendAckReceived = acked,
                backendReceiptId = receiptId,
                fileSizeBytes = file.length(),
                captureDateIso = resolvedCaptureDateIso
            )
        }
    }

    fun inferCategoryFromTrigger(sourceApp: String, trigger: String?): String? {
        val clean = trigger.orEmpty().trim().uppercase(Locale.US)
        if (clean.isBlank() || clean == "FLOATING_TOOLBAR" || clean == "GEMMA_RECOVERY" || clean == "MANUAL") {
            return null
        }
        val stripped = clean
            .removePrefix("AUTO_NAV_")
            .removePrefix("AUTO_ENGINE_")
            .trim()
        if (stripped.isBlank() || stripped == clean && !clean.contains("_")) {
            return null
        }
        return normalizeBackendCategory(sourceApp, stripped)
    }

    private fun markCaptureIgnored(item: CaptureItem, reason: String) {
        try {
            val dir = item.file.parentFile ?: return
            val jsonFile = File(dir, "${item.file.nameWithoutExtension}.json")
            val meta = item.meta
            meta.put("ignored_reason", reason)
            meta.put("uploaded", true)
            jsonFile.writeText(meta.toString(2))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to mark capture ignored: ${e.message}")
        }
    }

    private data class LocalOcrClassification(
        val detectedApp: String?,
        val detectedCategory: String?,
        val isSelfOrBlank: Boolean,
        val rawText: String,
        val steps: Int? = null,
        val activeCalories: Int? = null,
        val totalCalories: Int? = null,
        val sleepMinutes: Int? = null,
        val heartRateBpm: Int? = null
    )

    private fun inspectCaptureWithMlKit(context: Context, item: CaptureItem): LocalOcrClassification? {
        return try {
            if (!item.file.exists() || item.file.length() < 64L) return null
            val ocrText = ResourceAwareTaskCoordinator.runWithCpuHeavyPermit(
                priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED,
                timeoutMs = 15_000L
            ) {
                val bmp = ImageDecodeOptimizer.decodeSampledForInferenceBlocking(item.file, maxDim = 1024)
                    ?: return@runWithCpuHeavyPermit null
                try {
                    val recognizer = com.google.mlkit.vision.text.TextRecognition.getClient(
                        com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS
                    )
                    val img = com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0)
                    com.google.android.gms.tasks.Tasks.await(
                        recognizer.process(img),
                        3500L,
                        TimeUnit.MILLISECONDS
                    )?.text.orEmpty()
                } finally {
                    runCatching { bmp.recycle() }
                }
            } ?: return null

            val low = ocrText.lowercase(Locale.US)
            val isSelf = listOf(
                "daily health evidence",
                "diet & health",
                "capture checklist (",
                "strict active",
                "strictrecords"
            ).count { low.contains(it) } >= 2
            val isSpinnerOnly = ocrText.trim().length < 14
            if (isSelf || isSpinnerOnly) {
                return LocalOcrClassification(
                    detectedApp = "OTHER",
                    detectedCategory = null,
                    isSelfOrBlank = true,
                    rawText = ocrText
                )
            }

            val isSweatcoin = item.sourceApp == "SWEATCOIN" ||
                listOf("goal achieved", "my stats", "daily rewards", "sweatco", "invite and earn").any { low.contains(it) }

            if (isSweatcoin) {
                val cat = when {
                    low.contains("transactions") || low.contains("activity history") -> "ACTIVITY_HISTORY"
                    low.contains("balance") || low.contains("daily rewards") && !low.contains("my stats") -> "DAILY_EARNINGS"
                    else -> "DAILY_OVERVIEW"
                }
                val stepsVal = Regex("""My\s*Stats[^\d\n$]{0,20}\b(\d{1,3}(?:,\d{3})+|\d{3,6})\b""", RegexOption.IGNORE_CASE)
                    .find(ocrText)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()?.takeIf { it in 50..200000 }
                    ?: Regex("""(?<!\$)\b(\d{1,3}(?:,\d{3})+|\d{3,6})\b(?=\s*goal achieved)""", RegexOption.IGNORE_CASE)
                        .find(ocrText)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()?.takeIf { it in 50..200000 }
                return LocalOcrClassification(
                    detectedApp = "SWEATCOIN",
                    detectedCategory = cat,
                    isSelfOrBlank = false,
                    rawText = ocrText,
                    steps = stepsVal
                )
            }

            val isMiFitness = item.sourceApp == "MI_FITNESS" ||
                listOf("xiaomi", "/6000 steps", "/400 kcal", "breaks (", "about calories", "heart rate", "96 bpm", "7 hrs").any { low.contains(it) }
            val detectedCat = when {
                low.contains("about calories") || (low.contains("calories") && low.contains("total")) -> "TOTAL_CALORIES"
                low.contains("active calories") -> "ACTIVE_CALORIES"
                (low.contains("daily summary") && low.contains("distance")) || (low.contains("steps") && low.contains("daily summary")) -> "STEPS"
                low.contains("deep sleep") || low.contains("light sleep") || (low.contains("sleep") && low.contains("hrs") && !low.contains("breaks")) -> "SLEEP_SUMMARY"
                low.contains("resting heart rate") -> "RESTING_HEART_RATE"
                low.contains("bpm") && low.contains("heart rate") && !low.contains("breaks") -> "HEART_RATE"
                low.contains("breaks (") || (low.contains("steps") && low.contains("kcal")) -> "DAILY_OVERVIEW"
                else -> null
            }

            val stepsVal = Regex("""(?<![/\d])\b(\d{1,3}(?:,\d{3})+|\d{3,6})\s*steps\b""", RegexOption.IGNORE_CASE)
                .find(ocrText)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
                ?: Regex("""\b(\d{2,5})\s+(\d{2,6})\s+(?:\D{0,12})?\d+\s*/\s*\d+\s*kcal\s*/\s*\d+\s*steps""", RegexOption.IGNORE_CASE)
                    .find(ocrText)?.groupValues?.get(2)?.toIntOrNull()
            val calsVal = Regex("""(?<![/\d])\b(\d{2,5})\s*kcal\b(?:\s*Total|\s*Daily summary)?""", RegexOption.IGNORE_CASE)
                .findAll(ocrText)
                .firstOrNull { m ->
                    val prefix = ocrText.substring((m.range.first - 6).coerceAtLeast(0), m.range.first)
                    !prefix.contains("/") && (detectedCat == "TOTAL_CALORIES" || m.groupValues[1] != "1400")
                }?.groupValues?.get(1)?.toIntOrNull()
            val sleepVal = Regex("""\b(\d{1,2})\s*hrs?\s*(\d{1,2})\s*mins?\b""", RegexOption.IGNORE_CASE)
                .find(ocrText)?.let { m ->
                    val h = m.groupValues[1].toIntOrNull() ?: 0
                    val min = m.groupValues[2].toIntOrNull() ?: 0
                    (h * 60 + min).takeIf { it in 1..1440 }
                }
            val hrVal = Regex("""(?<![/\d])\b(\d{2,3})\s*bpm\b""", RegexOption.IGNORE_CASE)
                .find(ocrText)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 35..240 }

            LocalOcrClassification(
                detectedApp = if (isMiFitness) "MI_FITNESS" else item.sourceApp,
                detectedCategory = detectedCat,
                isSelfOrBlank = false,
                rawText = ocrText,
                steps = stepsVal,
                activeCalories = if (detectedCat == "TOTAL_CALORIES") null else calsVal,
                totalCalories = if (detectedCat == "TOTAL_CALORIES") calsVal else null,
                sleepMinutes = sleepVal,
                heartRateBpm = hrVal
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun mergeLocalOcrMetricsCache(db: StrictRecordsLocalDb, date: String, cls: LocalOcrClassification) {
        try {
            val isSweat = cls.detectedApp == "SWEATCOIN"
            val cfgKey = if (isSweat) "cached_sweatcoin_ocr_$date" else "cached_mifitness_ocr_$date"
            val existing = runCatching { JSONObject(db.getConfigValue(cfgKey, "{}")) }.getOrDefault(JSONObject())
            if (isSweat) {
                cls.steps?.let { existing.put("daily_steps", it); existing.put("verified_steps", it) }
            } else {
                cls.steps?.let { existing.put("steps", it) }
                cls.activeCalories?.let { existing.put("active_calories", it) }
                cls.totalCalories?.let { existing.put("total_calories", it) }
                cls.sleepMinutes?.let { existing.put("sleep_duration_minutes", it) }
                cls.heartRateBpm?.let { existing.put("heart_rate_avg_bpm", it) }
            }
            existing.put("updated_at", db.nowIso())
            db.setConfigValue(cfgKey, existing.toString(), syncToCloud = false)
        } catch (_: Exception) {}
    }

    fun getUnsyncedCaptures(context: Context): List<CaptureItem> {
        return getAllCaptures(context).filter { !it.isUploaded && it.sourceApp != "OTHER" }
    }

    fun getTodayCaptures(
        context: Context,
        todayIso: String = HealthEyeCycleManager.localDateIso()
    ): List<CaptureItem> {
        return getAllCaptures(context).filter {
            it.sourceApp != "OTHER" && it.isCapturedOnDate(todayIso)
        }
    }

    fun getUnsyncedCapturesForDate(
        context: Context,
        dateIso: String = HealthEyeCycleManager.localDateIso()
    ): List<CaptureItem> {
        return getUnsyncedCaptures(context).filter { it.isCapturedOnDate(dateIso) }
    }

    fun getUnsyncedCapturesFromPreviousDays(
        context: Context,
        todayIso: String = HealthEyeCycleManager.localDateIso()
    ): List<CaptureItem> {
        return getUnsyncedCaptures(context).filter { !it.isCapturedOnDate(todayIso) }
    }

    fun getPendingCount(context: Context): Int {
        return getUnsyncedCaptures(context).size
    }

    fun getPendingCountForToday(
        context: Context,
        todayIso: String = HealthEyeCycleManager.localDateIso()
    ): Int = getUnsyncedCapturesForDate(context, todayIso).size

    fun getPendingCountFromPreviousDays(
        context: Context,
        todayIso: String = HealthEyeCycleManager.localDateIso()
    ): Int = getUnsyncedCapturesFromPreviousDays(context, todayIso).size

    /**
     * Marks a local capture sidecar file as uploaded after explicit backend acknowledgement.
     * Strictly transitions lifecycle to UPLOADED (never conflated with ANALYZED or SYNCHRONIZED).
     */
    fun markCaptureUploaded(
        item: CaptureItem,
        category: String,
        backendResponse: JSONObject? = null,
        viaCloud: Boolean = false
    ) {
        try {
            val dir = item.file.parentFile ?: return
            val jsonFile = File(dir, "${item.file.nameWithoutExtension}.json")
            val meta = item.meta
            val receiptId = backendResponse?.optString("receipt_id").orEmpty()
                .ifBlank { backendResponse?.optString("capture_id").orEmpty() }
            val acked = viaCloud || (backendResponse?.optBoolean("success", false) == true &&
                (backendResponse.optBoolean("acknowledged", false) || receiptId.isNotBlank()))
            meta.put("uploaded", acked)
            meta.put("backend_ack_received", acked)
            meta.put("category", category)
            meta.put("section_category", category)
            meta.put("uploaded_category", category)
            meta.put("uploaded_at_epoch_ms", System.currentTimeMillis())
            if (!item.captureDateIso.isNullOrBlank() && meta.optString("capture_date_iso").isBlank()) {
                meta.put("capture_date_iso", item.captureDateIso)
            }
            meta.put("cloud_synced", viaCloud || meta.optBoolean("cloud_synced", false))
            meta.put("lan_sync_pending", viaCloud && backendResponse?.optBoolean("success", false) != true)
            if (receiptId.isNotBlank()) {
                meta.put("backend_capture_id", receiptId)
                meta.put("receipt_id", receiptId)
            }
            if (!meta.optBoolean("analyzed", false)) {
                meta.put("lifecycle_state", if (acked) EvidenceLifecycleState.UPLOADED.name else EvidenceLifecycleState.CAPTURED.name)
            }
            jsonFile.writeText(meta.toString(2))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update capture sidecar: ${e.message}")
        }
    }

    /**
     * Marks a capture's sidecar as ANALYZED once Gemma/OCR analysis finishes.
     */
    fun markCaptureAnalyzed(item: CaptureItem, reportId: String = "") {
        try {
            val dir = item.file.parentFile ?: return
            val jsonFile = File(dir, "${item.file.nameWithoutExtension}.json")
            val meta = item.meta
            if (!meta.optBoolean("uploaded", false)) return
            meta.put("analyzed", true)
            meta.put("analyzed_at_epoch_ms", System.currentTimeMillis())
            if (reportId.isNotBlank()) meta.put("report_id", reportId)
            if (!meta.optBoolean("synchronized", false)) {
                meta.put("lifecycle_state", EvidenceLifecycleState.ANALYZED.name)
            }
            jsonFile.writeText(meta.toString(2))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to mark capture analyzed: ${e.message}")
        }
    }

    /**
     * Transitions uploaded captures for [targetApp] to ANALYZED (and SYNCHRONIZED when report sync is confirmed).
     */
    fun markAppCapturesFromReportResponse(
        context: Context,
        targetApp: String,
        reportResponse: JSONObject,
        captureDateIso: String? = null
    ) {
        val gemmaStatus = reportResponse.optString("gemma_status", "")
        val analyzed = reportResponse.optBoolean("analyzed", false) ||
            gemmaStatus.equals("COMPLETED", ignoreCase = true) ||
            gemmaStatus.equals("Complete", ignoreCase = true)
        val synchronized = reportResponse.optBoolean("synchronized", false) ||
            (reportResponse.optBoolean("success", false) && analyzed &&
                reportResponse.optString("status").equals("SUBMITTED", ignoreCase = true))
        val reportId = reportResponse.optString("report_id", "")

        if (!analyzed && !synchronized) return

        val captures = getAllCaptures(context).filter {
            it.sourceApp.equals(targetApp, ignoreCase = true) &&
                it.isUploaded &&
                it.backendAckReceived &&
                (captureDateIso.isNullOrBlank() || it.isCapturedOnDate(captureDateIso))
        }
        for (cap in captures) {
            try {
                val dir = cap.file.parentFile ?: continue
                val jsonFile = File(dir, "${cap.file.nameWithoutExtension}.json")
                val meta = cap.meta
                if (analyzed) {
                    meta.put("analyzed", true)
                    meta.put("analyzed_at_epoch_ms", System.currentTimeMillis())
                }
                if (synchronized) {
                    meta.put("synchronized", true)
                    meta.put("synchronized_at_epoch_ms", System.currentTimeMillis())
                }
                if (reportId.isNotBlank()) meta.put("report_id", reportId)
                meta.put(
                    "lifecycle_state",
                    if (synchronized) EvidenceLifecycleState.SYNCHRONIZED.name else EvidenceLifecycleState.ANALYZED.name
                )
                jsonFile.writeText(meta.toString(2))
            } catch (e: Exception) {
                Log.w(TAG, "Failed to transition capture lifecycle: ${e.message}")
            }
        }
    }

    fun uploadQueuedRecord(context: Context, record: PersistentUploadQueueManager.QueuedUploadRecord): UploadOutcome {
        val file = File(record.evidenceFileReference)
        if (!file.exists()) return UploadOutcome(false, "Screenshot file not found.")
        val catUpper = record.category.uppercase(Locale.US)
        val isSweat = catUpper.startsWith("SWEATCOIN")
        val targetApp = if (isSweat) "SWEATCOIN" else "MI_FITNESS"
        val rawCat = catUpper
            .removePrefix("SWEATCOIN_")
            .removePrefix("MI_FITNESS_")
            .ifBlank { "DAILY_OVERVIEW" }
        val jsonFile = File(file.parentFile, "${file.nameWithoutExtension}.json").takeIf { it.exists() }
        val meta = if (jsonFile != null) {
            runCatching { JSONObject(jsonFile.readText()) }.getOrDefault(JSONObject())
        } else JSONObject()
        val item = CaptureItem(
            file = file,
            jsonFile = jsonFile,
            meta = meta,
            sourceApp = targetApp,
            category = rawCat,
            timestamp = file.lastModified(),
            isUploaded = false,
            sha256 = record.sha256Checksum,
            foregroundPackage = if (isSweat) "in.sweatco.app" else "com.xiaomi.wearable"
        )
        return uploadSingleCaptureSync(
            context = context,
            db = StrictRecordsLocalDb.getInstance(context.applicationContext),
            item = item,
            targetApp = targetApp,
            category = rawCat,
            enqueueOnFailure = false
        )
    }

    /**
     * Synchronously uploads a single capture to the LAN backend, mirroring or falling back
     * to Firebase Cloud Storage/Firestore if configured, and enqueueing durable local retry if offline.
     * Safe to invoke from inside [uploadAllPendingCaptures] without executor deadlock.
     */
    fun uploadSingleCaptureSync(
        context: Context,
        db: StrictRecordsLocalDb,
        item: CaptureItem,
        targetApp: String,
        category: String,
        enqueueOnFailure: Boolean = true,
        onByteProgress: ((bytesUploaded: Long, totalBytes: Long) -> Unit)? = null
    ): UploadOutcome {
        return try {
            if (!item.file.exists()) {
                return UploadOutcome(false, "Screenshot file not found.")
            }
            val appNorm = if (targetApp.equals("SWEATCOIN", ignoreCase = true)) "SWEATCOIN" else "MI_FITNESS"
            val normCat = normalizeBackendCategory(appNorm, category)
            val photoBytes = item.file.readBytes()
            val shaHex = item.sha256.ifBlank {
                MessageDigest.getInstance("SHA-256").digest(photoBytes).joinToString("") { "%02x".format(it) }
            }
            // Preserve the capture's original local calendar date; never re-date previous-day files to today.
            val date = item.captureDateIso?.takeIf { it.isNotBlank() } ?: db.nowDate()
            val subId = "${appNorm.lowercase(Locale.US)}_${date.replace("-", "")}_${normCat.lowercase(Locale.US)}_${shaHex.take(8).ifBlank { item.timestamp.toString() }}"

            // Ensure persistent pipeline visibility across all 6 screens
            runCatching {
                PersistentUploadQueueManager.enqueueSubmission(
                    context = context,
                    db = db,
                    submissionId = subId,
                    activityId = "${appNorm.lowercase(Locale.US)}_${normCat.lowercase(Locale.US)}",
                    taskType = "HEALTH",
                    date = date,
                    category = "${appNorm}_$normCat",
                    description = "$appNorm $normCat screenshot evidence",
                    fileBytes = photoBytes,
                    fileName = item.file.name,
                    existingFilePath = item.file.absolutePath,
                    evidenceId = subId,
                    allowDerivativePreview = true,
                    scheduleNow = false
                )
            }

            if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)) {
                return UploadOutcome(
                    success = false,
                    error = "Offline: network unavailable.",
                    acknowledged = false
                )
            }

            val progressForward: (Long, Long) -> Unit = { uploaded, total ->
                onByteProgress?.invoke(uploaded, total)
            }
            val response = if (appNorm == "SWEATCOIN") {
                HealthMaintenanceClient.saveSweatcoinScreenshotBlocking(
                    db = db,
                    date = date,
                    screenCategory = normCat,
                    photoBytes = photoBytes,
                    sha256 = shaHex,
                    onProgress = progressForward
                )
            } else {
                HealthMaintenanceClient.saveMiFitnessScreenshotBlocking(
                    db = db,
                    date = date,
                    screenCategory = normCat,
                    photoBytes = photoBytes,
                    sha256 = shaHex,
                    onProgress = progressForward
                )
            }

            val lanOk = response.optBoolean("success", false)
            val receiptId = response.optString("receipt_id").ifBlank { response.optString("capture_id") }
            val explicitAck = lanOk && (response.optBoolean("acknowledged", false) || receiptId.isNotBlank())
            if (lanOk && !explicitAck) {
                return UploadOutcome(
                    success = false,
                    error = "Backend response missing explicit receipt acknowledgement (capture_id/acknowledged).",
                    acknowledged = false
                )
            }

            if (explicitAck) {
                markCaptureUploaded(item, normCat, response, viaCloud = false)
                runCatching {
                    val ackId = receiptId.ifBlank { subId }
                    PersistentUploadQueueManager.markHealthRecordUploadedByHashOrId(
                        context = context,
                        submissionId = subId,
                        sha256 = shaHex,
                        serverAck = ackId
                    )
                    EvidencePipelineRepository.recordServerAcknowledgement(
                        context = context,
                        submissionId = subId,
                        ackString = ackId,
                        ackIso = db.nowIso(),
                        ackMs = System.currentTimeMillis()
                    )
                    EvidencePipelineRepository.completePipelineAfterAi(
                        context = context,
                        submissionId = subId,
                        finalQueueState = PersistentUploadQueueManager.States.COMPLETED,
                        pointsAwarded = 0,
                        pointsTxStatus = "ZERO_POINTS_COMMITTED",
                        aiProvider = "HEALTH_CAPTURE",
                        aiScore = null,
                        aiReason = "$appNorm $normCat uploaded",
                        resultRef = ackId
                    )
                }
                // Best-effort Firebase mirror for cross-device / Windows EXE visibility
                runCatching {
                    if (FirebaseConfig.isConfigured(context) && FirebaseAuthManager.isSignedIn(context)) {
                        FirebaseFirestoreSyncEngine.uploadProofAndSync(
                            context = context,
                            submissionId = subId,
                            evidenceId = receiptId.ifBlank { subId },
                            date = date,
                            taskCode = "HEALTH",
                            validationStatus = "UPLOADED",
                            category = "${appNorm}_$normCat",
                            description = "$appNorm $normCat screenshot",
                            localFiles = listOf(item.file)
                        )
                    }
                }
                return UploadOutcome(
                    success = true,
                    error = null,
                    syncedViaCloud = false,
                    receiptId = receiptId.ifBlank { subId },
                    acknowledged = true,
                    bytesTransferred = photoBytes.size.toLong()
                )
            }

            // LAN failed/offline -> queue durable local retry (unless already running from queue) AND attempt Firebase cloud sync
            if (enqueueOnFailure) {
                runCatching {
                    EvidenceProcessingManager.enqueueWorkManagerJob(context, subId, replaceExisting = false)
                }
            }

            if (enqueueOnFailure &&
                response.optBoolean("offline", false) &&
                FirebaseConfig.isConfigured(context) &&
                FirebaseAuthManager.isSignedIn(context)
            ) {
                val ocr = runCatching { inspectCaptureWithMlKit(context, item) }.getOrNull()
                val extractedCat = ocr?.detectedCategory ?: normCat
                val cloudSynced = runCatching {
                    val uploadOk = PersistentUploadQueueManager.processSubmissionLocked(context, subId)
                    if (ocr != null) {
                        val healthPayload = JSONObject().apply {
                            put("record_key", "${appNorm.lowercase(Locale.US)}_$date")
                            put("domain", appNorm.lowercase(Locale.US))
                            put("date", date)
                            put("registration_method", "ON_DEVICE_MLKIT_CLOUD")
                            ocr.steps?.let { put("steps", it) }
                            ocr.sleepMinutes?.let { put("sleep_minutes", it) }
                            put("notes", "Extracted via on-device ML Kit; awaiting PC/cloud audit")
                        }
                        SupabaseOutboxStore.enqueueChange(
                            db = db,
                            entityTable = "health_domain_records",
                            entityKey = "${appNorm.lowercase(Locale.US)}_$date",
                            action = "UPSERT",
                            payload = healthPayload
                        )
                        FirebaseFirestoreSyncEngine.syncNowBlocking(context, "health_capture_fallback")
                    }
                    uploadOk
                }.getOrDefault(false)
                if (cloudSynced) {
                    val hasOcr = ocr != null && (ocr.steps != null || ocr.activeCalories != null || ocr.sleepMinutes != null || ocr.heartRateBpm != null)
                    item.meta.put("cloud_synced_pending_extraction", !hasOcr)
                    item.meta.put("analyzed", hasOcr)
                    markCaptureUploaded(item, extractedCat, null, viaCloud = true)
                    EvidencePipelineRepository.completePipelineAfterAi(
                        context = context,
                        submissionId = subId,
                        finalQueueState = PersistentUploadQueueManager.States.COMPLETED,
                        pointsAwarded = 0,
                        pointsTxStatus = "ZERO_POINTS_COMMITTED",
                        aiProvider = if (hasOcr) "ON_DEVICE_MLKIT" else "CLOUD_SYNC",
                        aiScore = null,
                        aiReason = "$appNorm $extractedCat synced via Firebase",
                        resultRef = subId
                    )
                    return UploadOutcome(
                        success = true,
                        error = null,
                        syncedViaCloud = true,
                        receiptId = subId,
                        acknowledged = true,
                        bytesTransferred = photoBytes.size.toLong()
                    )
                }
            }

            UploadOutcome(
                success = false,
                error = response.optString("error", "$appNorm upload failed").ifBlank { "$appNorm upload failed" },
                acknowledged = false
            )
        } catch (e: Exception) {
            Log.e(TAG, "Upload exception: ${e.message}", e)
            UploadOutcome(false, e.message ?: "Upload exception", acknowledged = false)
        }
    }

    /**
     * Reconciles all un-uploaded CAPTURED items in `files/health_captures/` into `persistent_upload_queue`
     * (with `allowDerivativePreview = true`) and mirrors already-completed queue items back into `.json` sidecars.
     */
    fun reconcilePendingCapturesIntoQueue(context: Context): Int {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val unsynced = getAllCaptures(app).filter { !it.isUploaded && it.file.isFile && it.file.length() > 0L }
        if (unsynced.isEmpty()) return 0

        var reconciled = 0
        for (item in unsynced) {
            if (item.sourceApp == "OTHER") {
                val ocr = runCatching { inspectCaptureWithMlKit(app, item) }.getOrNull()
                if (ocr?.isSelfOrBlank == true || ocr == null) {
                    markCaptureIgnored(item, if (ocr?.isSelfOrBlank == true) "self_or_blank" else "other_app")
                    continue
                }
                if (ocr.detectedApp == "MI_FITNESS" || ocr.detectedApp == "SWEATCOIN") {
                    item.meta.put("source_app", ocr.detectedApp)
                    ocr.detectedCategory?.let { item.meta.put("category", it) }
                    runCatching { item.jsonFile?.writeText(item.meta.toString(2)) }
                }
            }

            val resolvedSourceApp = item.meta.optString("source_app", item.sourceApp)
            val appNorm = if (resolvedSourceApp.equals("SWEATCOIN", ignoreCase = true)) "SWEATCOIN" else "MI_FITNESS"
            val normCat = normalizeBackendCategory(appNorm, item.category)
            val date = item.captureDateIso?.takeIf { it.isNotBlank() } ?: db.nowDate()
            val shaHex = item.sha256.ifBlank {
                runCatching {
                    MessageDigest.getInstance("SHA-256").digest(item.file.readBytes()).joinToString("") { "%02x".format(it) }
                }.getOrDefault("")
            }
            val subId = "${appNorm.lowercase(Locale.US)}_${date.replace("-", "")}_${normCat.lowercase(Locale.US)}_${shaHex.take(8).ifBlank { item.timestamp.toString() }}"
            val existing = PersistentUploadQueueManager.getSubmissionRecord(app, subId)
            if (existing != null && PersistentUploadQueueManager.isUploadConfirmed(existing)) {
                markCaptureUploaded(
                    item = item,
                    category = normCat,
                    backendResponse = null,
                    viaCloud = existing.uploadProvider == UploadProvider.FIRESTORE_INLINE.name ||
                        existing.uploadProvider == UploadProvider.CLOUD_STORAGE.name
                )
                reconciled++
                continue
            }

            PersistentUploadQueueManager.enqueueSubmission(
                context = app,
                db = db,
                submissionId = subId,
                activityId = "${appNorm.lowercase(Locale.US)}_${normCat.lowercase(Locale.US)}",
                taskType = "HEALTH",
                date = date,
                category = "${appNorm}_$normCat",
                description = "$appNorm $normCat screenshot evidence",
                fileBytes = ByteArray(0),
                fileName = item.file.name,
                existingFilePath = item.file.absolutePath,
                evidenceId = subId,
                allowDerivativePreview = true,
                scheduleNow = false
            )
            reconciled++
        }
        return reconciled
    }

    internal fun markHealthSidecarSyncedFromQueue(
        context: Context,
        record: PersistentUploadQueueManager.QueuedUploadRecord,
        ackStr: String
    ) {
        val app = context.applicationContext
        val sha = record.originalSha256.ifBlank { record.sha256Checksum }
        val match = getAllCaptures(app).firstOrNull { item ->
            (sha.isNotBlank() && item.sha256.equals(sha, ignoreCase = true)) ||
                item.file.name == record.fileName ||
                item.file.absolutePath == record.evidenceFileReference
        } ?: return
        val catUpper = record.category.uppercase(Locale.US)
        val appNorm = if (catUpper.startsWith("SWEATCOIN")) "SWEATCOIN" else "MI_FITNESS"
        val normCat = normalizeBackendCategory(
            appNorm,
            catUpper.removePrefix("SWEATCOIN_").removePrefix("MI_FITNESS_").ifBlank { match.category }
        )
        runCatching {
            val ocr = inspectCaptureWithMlKit(app, match)
            if (ocr != null) {
                val db = StrictRecordsLocalDb.getInstance(app)
                val date = match.captureDateIso?.takeIf { it.isNotBlank() } ?: record.date.ifBlank { db.nowDate() }
                mergeLocalOcrMetricsCache(db, date, ocr)
                val hasOcr = ocr.steps != null || ocr.activeCalories != null || ocr.sleepMinutes != null || ocr.heartRateBpm != null
                match.meta.put("analyzed", hasOcr)
                if (hasOcr) {
                    val healthPayload = JSONObject().apply {
                        put("record_key", "${appNorm.lowercase(Locale.US)}_$date")
                        put("domain", appNorm.lowercase(Locale.US))
                        put("date", date)
                        put("registration_method", "ON_DEVICE_MLKIT_CLOUD")
                        ocr.steps?.let { put("steps", it) }
                        ocr.sleepMinutes?.let { put("sleep_minutes", it) }
                        put("notes", "Extracted via on-device ML Kit; awaiting PC/cloud audit")
                    }
                    FirebaseFirestoreSyncEngine.enqueueHealthDomainRecord(
                        context = app,
                        recordKey = "${appNorm.lowercase(Locale.US)}_$date",
                        domainPayload = healthPayload
                    )
                }
            }
        }
        match.meta.put("receipt_id", ackStr)
        markCaptureUploaded(match, normCat, null, viaCloud = true)
    }

    /**
     * Uploads a single screenshot asynchronously for a specific category.
     */
    fun uploadSingleCapture(
        context: Context,
        db: StrictRecordsLocalDb,
        item: CaptureItem,
        targetApp: String, // "MI_FITNESS" or "SWEATCOIN"
        category: String,
        callback: (Boolean, String?) -> Unit
    ) {
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            taskKey = "health_single_${item.file.name}",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
        ) {
            val outcome = uploadSingleCaptureSync(context, db, item, targetApp, category)
            callback(outcome.success, outcome.error)
        }
    }

    /**
     * Batch uploads all unsynced screenshots in chronological order, automatically
     * mapping them to the pending checklist categories of Mi Fitness and Sweatcoin.
     * Reports real per-file and per-byte upload progress and waits for explicit backend acknowledgement.
     */
    fun uploadAllPendingCaptures(
        activity: Activity,
        db: StrictRecordsLocalDb,
        onProgress: (current: Int, total: Int, label: String) -> Unit,
        onComplete: (successCount: Int, failCount: Int, summary: String) -> Unit
    ) {
        val rawUnsynced = getAllCaptures(activity).filter { !it.isUploaded }
        if (rawUnsynced.isEmpty()) {
            onComplete(0, 0, "No unsynced screenshots found.")
            return
        }

        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            taskKey = "health_upload_all_pending",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
        ) {
            val date = db.nowDate()

            // First classify with on-device ML Kit OCR so self-captures / blank spinners are excluded
            // and ambiguous captures land on their true Mi Fitness / Sweatcoin category.
            data class ClassifiedUpload(
                val item: CaptureItem,
                val targetApp: String,
                val resolvedCategory: String?
            )

            val classifiedList = mutableListOf<ClassifiedUpload>()
            for (item in rawUnsynced) {
                val ocrCls = inspectCaptureWithMlKit(activity, item)
                if (ocrCls?.isSelfOrBlank == true || (item.sourceApp == "OTHER" && ocrCls == null)) {
                    markCaptureIgnored(item, if (ocrCls?.isSelfOrBlank == true) "self_or_blank" else "other_app")
                    continue
                }
                if (ocrCls != null) {
                    mergeLocalOcrMetricsCache(db, date, ocrCls)
                }
                val resolvedApp = when {
                    ocrCls?.detectedApp == "SWEATCOIN" || item.sourceApp == "SWEATCOIN" -> "SWEATCOIN"
                    else -> "MI_FITNESS"
                }
                val resolvedCat = item.category?.let { normalizeBackendCategory(resolvedApp, it) }
                    ?: ocrCls?.detectedCategory?.let { normalizeBackendCategory(resolvedApp, it) }
                classifiedList.add(ClassifiedUpload(item, resolvedApp, resolvedCat))
            }

            if (classifiedList.isEmpty()) {
                publishProgress(UploadProgressSnapshot(isUploading = false))
                mainHandler.post {
                    onComplete(0, 0, "Filtered non-health / blank captures; nothing left to upload.")
                }
                return@executeNetworkOrUpload
            }

            val total = classifiedList.size
            val totalRawBytes = classifiedList.sumOf { it.item.file.length().coerceAtLeast(1L) }
            var completedRawBytes = 0L
            var successCount = 0
            var failCount = 0
            val miUploadedDates = linkedSetOf<String>()
            val sweatUploadedDates = linkedSetOf<String>()
            var lastReceiptId = ""
            var lastErr: String? = null

            val miCategories = DailyMiFitnessReportManager.CHECKLIST_CATEGORIES.map {
                normalizeBackendCategory("MI_FITNESS", it.first)
            }.distinct()
            val sweatCategories = listOf("DAILY_OVERVIEW", "VERIFIED_STEPS", "DAILY_EARNINGS", "ACTIVITY_HISTORY")

            val miPending = mutableListOf<String>()
            val sweatPending = mutableListOf<String>()

            val hasMiItems = classifiedList.any { it.targetApp == "MI_FITNESS" }
            val hasSweatItems = classifiedList.any { it.targetApp == "SWEATCOIN" }

            if (hasMiItems) {
                val r = HealthMaintenanceClient.getMiFitnessDailyReportBlocking(db, date)
                val checklist = r.optJSONArray("checklist")
                val done = (0 until (checklist?.length() ?: 0)).mapNotNull { checklist?.optJSONObject(it) }
                    .filter { it.optString("status") == "CAPTURED" }
                    .map { normalizeBackendCategory("MI_FITNESS", it.optString("category")) }
                    .toSet()
                miCategories.filterTo(miPending) { !done.contains(it) }
            }

            if (hasSweatItems) {
                val r = HealthMaintenanceClient.getSweatcoinDailyReportBlocking(db, date)
                val checklist = r.optJSONArray("checklist")
                val done = (0 until (checklist?.length() ?: 0)).mapNotNull { checklist?.optJSONObject(it) }
                    .filter { it.optString("status") == "CAPTURED" }
                    .map { normalizeBackendCategory("SWEATCOIN", it.optString("category")) }
                    .toSet()
                sweatCategories.filterTo(sweatPending) { !done.contains(it) }
            }

            if (miPending.isEmpty()) miPending.addAll(miCategories)
            if (sweatPending.isEmpty()) sweatPending.addAll(sweatCategories)

            var miIdx = 0
            var sweatIdx = 0

            for ((index, entry) in classifiedList.withIndex()) {
                val currentStep = index + 1
                val targetApp = entry.targetApp
                val isSweat = targetApp == "SWEATCOIN"
                val targetCat = entry.resolvedCategory ?: if (isSweat) {
                    if (sweatIdx < sweatPending.size) sweatPending[sweatIdx++] else "DAILY_OVERVIEW"
                } else {
                    if (miIdx < miPending.size) miPending[miIdx++] else "DAILY_OVERVIEW"
                }

                val itemRawSize = entry.item.file.length().coerceAtLeast(1L)
                publishProgress(
                    UploadProgressSnapshot(
                        isUploading = true,
                        currentFileIndex = currentStep,
                        totalFiles = total,
                        currentFileName = entry.item.file.name,
                        bytesUploaded = completedRawBytes,
                        totalBytes = totalRawBytes,
                        lastReceiptId = lastReceiptId,
                        lastError = lastErr
                    )
                )
                mainHandler.post {
                    onProgress(currentStep, total, "Uploading $currentStep/$total: $targetApp ($targetCat)...")
                }

                // Direct synchronous call on background worker — avoids single-thread executor deadlock
                val outcome = uploadSingleCaptureSync(
                    context = activity,
                    db = db,
                    item = entry.item,
                    targetApp = targetApp,
                    category = targetCat,
                    enqueueOnFailure = true,
                    onByteProgress = { sentPayload, totalPayload ->
                        val frac = if (totalPayload > 0L) sentPayload.toDouble() / totalPayload.toDouble() else 0.0
                        val itemBytes = (itemRawSize * frac).toLong().coerceIn(0L, itemRawSize)
                        val snap = UploadProgressSnapshot(
                            isUploading = true,
                            currentFileIndex = currentStep,
                            totalFiles = total,
                            currentFileName = entry.item.file.name,
                            bytesUploaded = (completedRawBytes + itemBytes).coerceAtMost(totalRawBytes),
                            totalBytes = totalRawBytes,
                            lastReceiptId = lastReceiptId,
                            lastError = lastErr
                        )
                        publishProgress(snap)
                    }
                )
                if (outcome.success) {
                    successCount++
                    completedRawBytes += itemRawSize
                    if (outcome.receiptId.isNotBlank()) lastReceiptId = outcome.receiptId
                    val itemDate = entry.item.captureDateIso?.takeIf { it.isNotBlank() } ?: date
                    if (isSweat) sweatUploadedDates.add(itemDate) else miUploadedDates.add(itemDate)
                } else {
                    failCount++
                    lastErr = outcome.error
                    Log.w(TAG, "Item ${entry.item.file.name} failed: ${outcome.error}")
                }
            }

            // Trigger report submission & Gemma / OCR extraction per original capture date (never re-dating to today)
            var processedReports = 0
            for (miDate in miUploadedDates) {
                val res = HealthMaintenanceClient.submitMiFitnessDailyReportBlocking(db, miDate)
                if (res.optBoolean("success", false)) {
                    markAppCapturesFromReportResponse(activity, "MI_FITNESS", res, captureDateIso = miDate)
                    if (res.optBoolean("analyzed", false) || res.optString("gemma_status").equals("COMPLETED", ignoreCase = true)) {
                        processedReports++
                    }
                }
                Log.i(TAG, "Mi Fitness daily report ($miDate) submitted after batch upload: ${res.optBoolean("success")}")
            }
            for (swDate in sweatUploadedDates) {
                val res = HealthMaintenanceClient.submitSweatcoinDailyReportBlocking(db, swDate)
                if (res.optBoolean("success", false)) {
                    markAppCapturesFromReportResponse(activity, "SWEATCOIN", res, captureDateIso = swDate)
                    if (res.optBoolean("analyzed", false) || res.optString("gemma_status").equals("COMPLETED", ignoreCase = true)) {
                        processedReports++
                    }
                }
                Log.i(TAG, "Sweatcoin daily report ($swDate) submitted after batch upload: ${res.optBoolean("success")}")
            }

            publishProgress(
                UploadProgressSnapshot(
                    isUploading = false,
                    currentFileIndex = total,
                    totalFiles = total,
                    currentFileName = "",
                    bytesUploaded = completedRawBytes,
                    totalBytes = totalRawBytes,
                    lastReceiptId = lastReceiptId,
                    lastError = lastErr
                )
            )

            val summary = buildString {
                append("Uploaded $successCount of $total captures ($failCount failed).")
                if (lastReceiptId.isNotBlank()) append(" Receipt: $lastReceiptId.")
                if (processedReports > 0) append(" Analyzed & synchronized.")
            }
            mainHandler.post {
                onComplete(successCount, failCount, summary)
            }
        }
    }

    /**
     * Automatically uploads a screenshot taken via the floating toolbar's manual "CAPTURE" button.
     */
    fun autoUploadCapture(context: Context, file: File, sha256: String, onDone: ((Boolean, String?) -> Unit)? = null) {
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            taskKey = "health_auto_${file.name}",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
        ) {
            try {
                val db = StrictRecordsLocalDb.getInstance(context)
                val fg = FloatingHealthAssistantController.getForegroundAppPackage(context)
                val sidecarPre = File(file.parentFile, "${file.nameWithoutExtension}.json").takeIf { it.exists() }
                val metaPre = if (sidecarPre != null) {
                    try { JSONObject(sidecarPre.readText()) } catch (_: Exception) { JSONObject() }
                } else JSONObject()
                val preItem = CaptureItem(
                    file = file,
                    jsonFile = sidecarPre,
                    meta = metaPre,
                    sourceApp = if (fg == "in.sweatco.app") "SWEATCOIN" else if (fg.contains("xiaomi")) "MI_FITNESS" else "OTHER",
                    category = null,
                    timestamp = metaPre.optLong("captured_at_epoch_ms", file.lastModified()),
                    isUploaded = false,
                    sha256 = sha256,
                    foregroundPackage = fg
                )
                val ocrCls = inspectCaptureWithMlKit(context, preItem)
                if (ocrCls?.isSelfOrBlank == true || (fg == context.packageName && ocrCls?.detectedApp == null)) {
                    markCaptureIgnored(preItem, "self_or_blank")
                    mainHandler.post {
                        Toast.makeText(context, "Open Mi Fitness or Sweatcoin first before capturing.", Toast.LENGTH_SHORT).show()
                    }
                    onDone?.invoke(false, "Ignored StrictRecords self-capture.")
                    return@executeNetworkOrUpload
                }
                val isSweat = ocrCls?.detectedApp == "SWEATCOIN" || fg == "in.sweatco.app"
                val targetApp = if (isSweat) "SWEATCOIN" else "MI_FITNESS"
                val date = db.nowDate()
                if (ocrCls != null) {
                    mergeLocalOcrMetricsCache(db, date, ocrCls)
                }

                var nextCat = ocrCls?.detectedCategory ?: "DAILY_OVERVIEW"

                if (ocrCls?.detectedCategory == null) {
                    if (targetApp == "SWEATCOIN") {
                        val r = HealthMaintenanceClient.getSweatcoinDailyReportBlocking(db, date)
                        val checklist = r.optJSONArray("checklist")
                        val done = (0 until (checklist?.length() ?: 0)).mapNotNull { checklist?.optJSONObject(it) }
                            .filter { it.optString("status") == "CAPTURED" }
                            .map { normalizeBackendCategory("SWEATCOIN", it.optString("category")) }
                            .toSet()
                        nextCat = listOf("DAILY_OVERVIEW", "VERIFIED_STEPS", "DAILY_EARNINGS", "ACTIVITY_HISTORY")
                            .firstOrNull { !done.contains(it) } ?: "DAILY_OVERVIEW"
                    } else {
                        val r = HealthMaintenanceClient.getMiFitnessDailyReportBlocking(db, date)
                        val checklist = r.optJSONArray("checklist")
                        val done = (0 until (checklist?.length() ?: 0)).mapNotNull { checklist?.optJSONObject(it) }
                            .filter { it.optString("status") == "CAPTURED" }
                            .map { normalizeBackendCategory("MI_FITNESS", it.optString("category")) }
                            .toSet()
                        nextCat = DailyMiFitnessReportManager.CHECKLIST_CATEGORIES
                            .map { normalizeBackendCategory("MI_FITNESS", it.first) }
                            .firstOrNull { !done.contains(it) }
                            ?: "DAILY_OVERVIEW"
                    }
                }

                val item = preItem.copy(sourceApp = targetApp, category = nextCat)
                val rawLen = file.length().coerceAtLeast(1L)
                publishProgress(
                    UploadProgressSnapshot(
                        isUploading = true,
                        currentFileIndex = 1,
                        totalFiles = 1,
                        currentFileName = file.name,
                        bytesUploaded = 0L,
                        totalBytes = rawLen
                    )
                )

                val outcome = uploadSingleCaptureSync(
                    context = context,
                    db = db,
                    item = item,
                    targetApp = targetApp,
                    category = nextCat,
                    enqueueOnFailure = true,
                    onByteProgress = { sent, totalPayload ->
                        val frac = if (totalPayload > 0L) sent.toDouble() / totalPayload.toDouble() else 0.0
                        publishProgress(
                            UploadProgressSnapshot(
                                isUploading = true,
                                currentFileIndex = 1,
                                totalFiles = 1,
                                currentFileName = file.name,
                                bytesUploaded = (rawLen * frac).toLong().coerceIn(0L, rawLen),
                                totalBytes = rawLen
                            )
                        )
                    }
                )
                if (outcome.success) {
                    if (targetApp == "SWEATCOIN") {
                        val res = HealthMaintenanceClient.submitSweatcoinDailyReportBlocking(db, date)
                        if (res.optBoolean("success", false)) {
                            markAppCapturesFromReportResponse(context, "SWEATCOIN", res)
                        }
                    } else {
                        val res = HealthMaintenanceClient.submitMiFitnessDailyReportBlocking(db, date)
                        if (res.optBoolean("success", false)) {
                            markAppCapturesFromReportResponse(context, "MI_FITNESS", res)
                        }
                    }
                    publishProgress(
                        UploadProgressSnapshot(
                            isUploading = false,
                            currentFileIndex = 1,
                            totalFiles = 1,
                            currentFileName = file.name,
                            bytesUploaded = rawLen,
                            totalBytes = rawLen,
                            lastReceiptId = outcome.receiptId
                        )
                    )
                    mainHandler.post {
                        Toast.makeText(context, "✓ Uploaded $targetApp: $nextCat (receipt ${outcome.receiptId})", Toast.LENGTH_SHORT).show()
                    }
                    onDone?.invoke(true, null)
                } else {
                    publishProgress(
                        UploadProgressSnapshot(
                            isUploading = false,
                            currentFileIndex = 1,
                            totalFiles = 1,
                            currentFileName = file.name,
                            bytesUploaded = 0L,
                            totalBytes = rawLen,
                            lastError = outcome.error
                        )
                    )
                    Log.w(TAG, "Auto-upload failed for $nextCat: ${outcome.error}")
                    onDone?.invoke(false, outcome.error)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Auto-upload exception: ${e.message}", e)
                onDone?.invoke(false, e.message)
            }
        }
    }

    /**
     * Direct Gallery Multi-Select Upload for Mi Fitness & Sweatcoin screenshots:
     * Saves copies into health_captures/, auto-classifies each screen via ML Kit OCR,
     * uploads to LAN PC or Firebase Cloud, and triggers report extraction automatically.
     */
    fun importAndUploadGalleryScreenshots(
        context: Context,
        db: StrictRecordsLocalDb,
        targetApp: String,
        uris: List<android.net.Uri>,
        onProgress: ((Int, Int, String) -> Unit)? = null,
        onComplete: ((Int, Int, String) -> Unit)? = null
    ) {
        if (uris.isEmpty()) {
            onComplete?.invoke(0, 0, "No screenshots selected.")
            return
        }
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            taskKey = "health_gallery_import_${System.currentTimeMillis() / 1000L}",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
        ) {
            val appNorm = if (targetApp.equals("SWEATCOIN", ignoreCase = true)) "SWEATCOIN" else "MI_FITNESS"
            val dir = getEvidenceStorageDirectory(context)
            if (!dir.exists()) dir.mkdirs()
            val itemsToUpload = mutableListOf<CaptureItem>()
            for ((idx, uri) in uris.withIndex()) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching
                    if (bytes.isEmpty()) return@runCatching
                    val ts = System.currentTimeMillis() + idx
                    val fileName = "gallery_${appNorm.lowercase(Locale.US)}_$ts.jpg"
                    val imgFile = File(dir, fileName)
                    imgFile.writeBytes(bytes)
                    val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                    val metaFile = File(dir, "${imgFile.nameWithoutExtension}.json")
                    val meta = JSONObject().apply {
                        put("source_app", appNorm)
                        put("trigger", "MANUAL_GALLERY_PICKER")
                        put("captured_at_epoch_ms", ts)
                        put("sha256", sha)
                        put("uploaded", false)
                    }
                    metaFile.writeText(meta.toString(2))
                    itemsToUpload.add(
                        CaptureItem(
                            file = imgFile,
                            jsonFile = metaFile,
                            meta = meta,
                            sourceApp = appNorm,
                            category = null,
                            timestamp = ts,
                            isUploaded = false,
                            sha256 = sha,
                            foregroundPackage = ""
                        )
                    )
                }
            }

            if (itemsToUpload.isEmpty()) {
                mainHandler.post { onComplete?.invoke(0, uris.size, "Could not read selected image files.") }
                return@executeNetworkOrUpload
            }

            var successCount = 0
            val defaultCat = "DAILY_OVERVIEW"
            itemsToUpload.forEachIndexed { index, item ->
                mainHandler.post { onProgress?.invoke(index + 1, itemsToUpload.size, item.file.name) }
                val ocr = runCatching { inspectCaptureWithMlKit(context, item) }.getOrNull()
                val category = normalizeBackendCategory(appNorm, ocr?.detectedCategory ?: defaultCat)
                val outcome = uploadSingleCaptureSync(context, db, item, appNorm, category)
                if (outcome.success) successCount++
            }

            val date = db.nowDate()
            if (successCount > 0) {
                if (appNorm == "SWEATCOIN") {
                    val res = HealthMaintenanceClient.submitSweatcoinDailyReportBlocking(db, date)
                    if (res.optBoolean("success", false)) {
                        markAppCapturesFromReportResponse(context, "SWEATCOIN", res)
                    }
                } else {
                    val res = HealthMaintenanceClient.submitMiFitnessDailyReportBlocking(db, date)
                    if (res.optBoolean("success", false)) {
                        markAppCapturesFromReportResponse(context, "MI_FITNESS", res)
                    }
                }
            }

            val msg = if (successCount > 0) {
                "Uploaded $successCount/${itemsToUpload.size} $appNorm screenshot(s) ✓"
            } else {
                "Screenshots saved locally; upload will retry when PC or Cloud is online."
            }
            mainHandler.post { onComplete?.invoke(successCount, itemsToUpload.size, msg) }
        }
    }
}
