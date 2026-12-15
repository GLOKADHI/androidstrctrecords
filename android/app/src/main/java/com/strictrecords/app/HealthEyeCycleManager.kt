@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Persistent Health Eye Daily Collection Cycle & Auto-Upload Queue Manager.
 *
 * Separates:
 * 1. Daily Collection Cycles (keyed by local calendar date YYYY-MM-DD)
 * 2. Persistent Evidence Upload Queue (survives app death, reboot, and midnight rollover)
 * 3. Strict Read-Only Navigation Guardrails (Mi Fitness & Sweatcoin only)
 */
object HealthEyeCycleManager {
    private const val PREFS_NAME = "health_eye_cycle_manager_v1"
    private const val KEY_CYCLES_JSON = "cycles_json"
    private const val KEY_QUEUE_JSON = "evidence_queue_json"
    private const val KEY_RESET_AUDIT_EVENTS_JSON = "navigation_reset_audit_events_json"
    const val DATE_RECONCILIATION_REQUIRED = "Date reconciliation required"
    private val ISO_DATE_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")

    enum class SourceApp(val packageName: String, val displayName: String) {
        MI_FITNESS("com.xiaomi.wearable", "Mi Fitness"),
        SWEATCOIN("in.sweatco.app", "Sweatcoin")
    }

    enum class SectionStatus {
        PENDING,
        NAVIGATING,
        WAITING_FOR_DATA,
        CAPTURING,
        QUEUED,
        UPLOADING,
        UPLOADED,
        ANALYZING,
        COMPLETED,
        FAILED,
        UNAVAILABLE
    }

    enum class UploadStatus {
        CAPTURED,
        QUEUED,
        UPLOADING,
        UPLOAD_FAILED,
        UPLOADED,
        BACKEND_ACKNOWLEDGED,
        ANALYZED,
        SYNCED
    }

    val MI_FITNESS_SECTIONS = listOf(
        "HEALTH_DASHBOARD",
        "SLEEP",
        "SLEEP_DETAILS",
        "HEART_RATE",
        "BLOOD_PRESSURE",
        "STRESS"
    )

    val SWEATCOIN_SECTIONS = listOf(
        "HOME",
        "DAILY_ACTIVITY",
        "BALANCE",
        "TRANSACTIONS"
    )

    data class DailyCollectionCycle(
        val collectionDateIso: String,
        val createdAtMs: Long,
        val miFitnessSections: Map<String, SectionStatus>,
        val sweatcoinSections: Map<String, SectionStatus>
    ) {
        fun capturedCount(app: SourceApp): Int {
            val map = if (app == SourceApp.MI_FITNESS) miFitnessSections else sweatcoinSections
            return map.values.count {
                it in setOf(
                    SectionStatus.QUEUED,
                    SectionStatus.UPLOADING,
                    SectionStatus.UPLOADED,
                    SectionStatus.ANALYZING,
                    SectionStatus.COMPLETED
                )
            }
        }

        fun toJson(): JSONObject = JSONObject().apply {
            put("collection_date_iso", collectionDateIso)
            put("created_at_ms", createdAtMs)
            put("mi_fitness", JSONObject().apply {
                miFitnessSections.forEach { (k, v) -> put(k, v.name) }
            })
            put("sweatcoin", JSONObject().apply {
                sweatcoinSections.forEach { (k, v) -> put(k, v.name) }
            })
        }

        companion object {
            fun createFresh(dateIso: String, nowMs: Long): DailyCollectionCycle = DailyCollectionCycle(
                collectionDateIso = dateIso,
                createdAtMs = nowMs,
                miFitnessSections = MI_FITNESS_SECTIONS.associateWith { SectionStatus.PENDING },
                sweatcoinSections = SWEATCOIN_SECTIONS.associateWith { SectionStatus.PENDING }
            )

            fun fromJson(obj: JSONObject): DailyCollectionCycle? {
                val dateIso = obj.optString("collection_date_iso").trim()
                if (dateIso.isBlank()) return null
                val miObj = obj.optJSONObject("mi_fitness") ?: JSONObject()
                val swObj = obj.optJSONObject("sweatcoin") ?: JSONObject()
                val miMap = MI_FITNESS_SECTIONS.associateWith { sec ->
                    runCatching { SectionStatus.valueOf(miObj.optString(sec, "PENDING")) }
                        .getOrDefault(SectionStatus.PENDING)
                }
                val swMap = SWEATCOIN_SECTIONS.associateWith { sec ->
                    runCatching { SectionStatus.valueOf(swObj.optString(sec, "PENDING")) }
                        .getOrDefault(SectionStatus.PENDING)
                }
                return DailyCollectionCycle(
                    collectionDateIso = dateIso,
                    createdAtMs = obj.optLong("created_at_ms", 0L),
                    miFitnessSections = miMap,
                    sweatcoinSections = swMap
                )
            }
        }
    }

    data class QueuedHealthEvidence(
        val evidenceId: String,
        val collectionDateIso: String,
        val childUid: String,
        val sourceApp: SourceApp,
        val section: String,
        val capturedAtMs: Long,
        val localFilePath: String,
        val sha256Checksum: String,
        val uploadStatus: UploadStatus = UploadStatus.QUEUED,
        val storageReference: String = "",
        val backendRecordRef: String = "",
        val retryCount: Int = 0,
        val lastFailureReason: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("evidence_id", evidenceId)
            put("collection_date_iso", collectionDateIso)
            put("child_uid", childUid)
            put("source_app", sourceApp.name)
            put("section", section)
            put("captured_at_ms", capturedAtMs)
            put("local_file_path", localFilePath)
            put("sha256_checksum", sha256Checksum)
            put("upload_status", uploadStatus.name)
            put("storage_reference", storageReference)
            put("backend_record_ref", backendRecordRef)
            put("retry_count", retryCount)
            put("last_failure_reason", lastFailureReason)
        }

        companion object {
            fun fromJson(obj: JSONObject): QueuedHealthEvidence? {
                val id = obj.optString("evidence_id").trim()
                val dateIso = obj.optString("collection_date_iso").trim()
                if (id.isBlank() || dateIso.isBlank()) return null
                val app = runCatching { SourceApp.valueOf(obj.optString("source_app")) }.getOrNull() ?: return null
                val st = runCatching { UploadStatus.valueOf(obj.optString("upload_status")) }
                    .getOrDefault(UploadStatus.QUEUED)
                return QueuedHealthEvidence(
                    evidenceId = id,
                    collectionDateIso = dateIso,
                    childUid = obj.optString("child_uid", ""),
                    sourceApp = app,
                    section = obj.optString("section", ""),
                    capturedAtMs = obj.optLong("captured_at_ms", 0L),
                    localFilePath = obj.optString("local_file_path", ""),
                    sha256Checksum = obj.optString("sha256_checksum", ""),
                    uploadStatus = st,
                    storageReference = obj.optString("storage_reference", ""),
                    backendRecordRef = obj.optString("backend_record_ref", ""),
                    retryCount = obj.optInt("retry_count", 0),
                    lastFailureReason = obj.optString("last_failure_reason", "")
                )
            }
        }
    }

    private val FORBIDDEN_MUTATION_KEYWORDS = listOf(
        "delete", "remove", "edit", "settings", "account", "logout", "sign out",
        "purchase", "buy", "redeem", "spend", "transfer", "permission", "reset", "clear"
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun localDateIso(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = timeZone
        return sdf.format(Date(nowMs))
    }

    fun validatedDeviceTimeZone(): TimeZone = TimeZone.getDefault()

    /**
     * Resolves an evidence item's original local capture date (YYYY-MM-DD).
     * Never substitutes today's date when an item is undatable; returns null so callers
     * can display [DATE_RECONCILIATION_REQUIRED].
     */
    fun resolveCaptureDateIso(
        rawDateIso: String?,
        capturedAtMs: Long,
        timeZone: TimeZone = validatedDeviceTimeZone()
    ): String? {
        val cleaned = rawDateIso?.trim().orEmpty()
        if (ISO_DATE_REGEX.matches(cleaned)) return cleaned
        if (capturedAtMs > 946684800000L) { // after 2000-01-01T00:00:00Z
            return localDateIso(capturedAtMs, timeZone)
        }
        return null
    }

    fun getPendingUploadsFromToday(
        context: Context,
        todayIso: String = localDateIso()
    ): List<QueuedHealthEvidence> =
        getPendingUploads(context).filter { it.collectionDateIso == todayIso }

    fun getPendingUploadsFromPreviousDays(
        context: Context,
        todayIso: String = localDateIso()
    ): List<QueuedHealthEvidence> =
        getPendingUploads(context).filter { it.collectionDateIso != todayIso }

    data class DailyCounters(
        val collectionDateIso: String,
        val timezoneId: String,
        val captured: Int,
        val pendingUploads: Int,
        val uploaded: Int,
        val analyzed: Int,
        val synchronized: Int
    )

    fun getDailyCounters(
        context: Context,
        dateIso: String = localDateIso(),
        timezoneId: String = validatedDeviceTimeZone().id
    ): DailyCounters {
        val itemsForDay = getAllQueuedEvidence(context).filter { it.collectionDateIso == dateIso }
        val captured = itemsForDay.size
        val pending = itemsForDay.count {
            it.uploadStatus in setOf(UploadStatus.CAPTURED, UploadStatus.QUEUED, UploadStatus.UPLOAD_FAILED, UploadStatus.UPLOADING)
        }
        val uploaded = itemsForDay.count {
            it.uploadStatus in setOf(UploadStatus.UPLOADED, UploadStatus.BACKEND_ACKNOWLEDGED, UploadStatus.ANALYZED, UploadStatus.SYNCED)
        }
        val analyzed = itemsForDay.count {
            it.uploadStatus in setOf(UploadStatus.ANALYZED, UploadStatus.SYNCED)
        }
        val synced = itemsForDay.count { it.uploadStatus == UploadStatus.SYNCED }
        return DailyCounters(
            collectionDateIso = dateIso,
            timezoneId = timezoneId,
            captured = captured,
            pendingUploads = pending,
            uploaded = uploaded,
            analyzed = analyzed,
            synchronized = synced
        )
    }

    fun getHealthEvidenceHistory(
        context: Context,
        todayIso: String = localDateIso()
    ): List<DailyCounters> {
        val allDates = getAllQueuedEvidence(context)
            .map { it.collectionDateIso }
            .filter { it.isNotBlank() && it != todayIso }
            .distinct()
            .sortedDescending()
        return allDates.map { d -> getDailyCounters(context, d) }
    }

    fun isSupportedSourcePackage(packageName: String): Boolean =
        SourceApp.values().any { it.packageName.equals(packageName.trim(), ignoreCase = true) }

    /**
     * Strict Read-Only Navigation Guardrail for Gemma recovery actions.
     * Rejects any action that edits records, changes settings/accounts, deletes data, or makes purchases.
     */
    fun isAllowedReadOnlyNavigationAction(targetLabelOrAction: String): Boolean {
        val lower = targetLabelOrAction.trim().lowercase(Locale.US)
        if (lower.isBlank()) return false
        return FORBIDDEN_MUTATION_KEYWORDS.none { lower.contains(it) }
    }

    fun getAllCycles(context: Context): List<DailyCollectionCycle> {
        val raw = prefs(context).getString(KEY_CYCLES_JSON, "[]").orEmpty()
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val out = mutableListOf<DailyCollectionCycle>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { DailyCollectionCycle.fromJson(it) }?.let(out::add)
        }
        return out
    }

    private fun saveCycles(context: Context, cycles: List<DailyCollectionCycle>) {
        val arr = JSONArray()
        cycles.sortedBy { it.collectionDateIso }.takeLast(30).forEach { arr.put(it.toJson()) }
        prefs(context).edit().putString(KEY_CYCLES_JSON, arr.toString()).apply()
    }

    /**
     * Midnight-safe daily cycle initializer:
     * Creates a fresh cycle for the new local calendar date while preserving all previous-day
     * cycles and all pending/failed upload queue items untouched.
     */
    fun ensureActiveCycle(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): DailyCollectionCycle {
        val dateIso = localDateIso(nowMs)
        val all = getAllCycles(context)
        all.firstOrNull { it.collectionDateIso == dateIso }?.let { return it }
        val fresh = DailyCollectionCycle.createFresh(dateIso, nowMs)
        saveCycles(context, all + fresh)
        return fresh
    }

    fun updateSectionStatus(
        context: Context,
        dateIso: String,
        sourceApp: SourceApp,
        section: String,
        status: SectionStatus
    ): DailyCollectionCycle {
        val all = getAllCycles(context).toMutableList()
        val idx = all.indexOfFirst { it.collectionDateIso == dateIso }
        val base = if (idx >= 0) all[idx] else DailyCollectionCycle.createFresh(dateIso, System.currentTimeMillis())
        val updated = if (sourceApp == SourceApp.MI_FITNESS) {
            base.copy(miFitnessSections = base.miFitnessSections.toMutableMap().apply { put(section, status) })
        } else {
            base.copy(sweatcoinSections = base.sweatcoinSections.toMutableMap().apply { put(section, status) })
        }
        if (idx >= 0) all[idx] = updated else all.add(updated)
        saveCycles(context, all)
        return updated
    }

    fun getPendingSections(context: Context, dateIso: String, sourceApp: SourceApp): List<String> {
        val cycle = getAllCycles(context).firstOrNull { it.collectionDateIso == dateIso }
            ?: return if (sourceApp == SourceApp.MI_FITNESS) MI_FITNESS_SECTIONS else SWEATCOIN_SECTIONS
        val map = if (sourceApp == SourceApp.MI_FITNESS) cycle.miFitnessSections else cycle.sweatcoinSections
        return map.filterValues { it == SectionStatus.PENDING || it == SectionStatus.FAILED }.keys.toList()
    }

    fun getAllQueuedEvidence(context: Context): List<QueuedHealthEvidence> {
        val raw = prefs(context).getString(KEY_QUEUE_JSON, "[]").orEmpty()
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val out = mutableListOf<QueuedHealthEvidence>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { QueuedHealthEvidence.fromJson(it) }?.let(out::add)
        }
        return out
    }

    private fun saveQueue(context: Context, items: List<QueuedHealthEvidence>) {
        val arr = JSONArray()
        items.takeLast(200).forEach { arr.put(it.toJson()) }
        prefs(context).edit().putString(KEY_QUEUE_JSON, arr.toString()).apply()
    }

    /**
     * Immediately enqueues a captured screenshot into the persistent auto-upload queue.
     * Prevents duplicates by (collectionDateIso, sourceApp, section, sha256Checksum) and
     * always preserves the original capture date even if uploaded after midnight.
     */
    fun enqueueCapturedEvidence(context: Context, item: QueuedHealthEvidence): QueuedHealthEvidence {
        val existing = getAllQueuedEvidence(context)
        val duplicate = existing.firstOrNull {
            it.evidenceId == item.evidenceId ||
                (it.collectionDateIso == item.collectionDateIso &&
                    it.sourceApp == item.sourceApp &&
                    it.section == item.section &&
                    it.sha256Checksum.isNotBlank() &&
                    it.sha256Checksum == item.sha256Checksum)
        }
        if (duplicate != null) return duplicate

        val queued = item.copy(uploadStatus = UploadStatus.QUEUED)
        saveQueue(context, existing + queued)
        updateSectionStatus(context, item.collectionDateIso, item.sourceApp, item.section, SectionStatus.QUEUED)
        return queued
    }

    fun markUploadAcknowledged(
        context: Context,
        evidenceId: String,
        storageReference: String,
        backendRecordRef: String
    ): QueuedHealthEvidence? {
        val all = getAllQueuedEvidence(context).toMutableList()
        val idx = all.indexOfFirst { it.evidenceId == evidenceId }
        if (idx < 0) return null
        val updated = all[idx].copy(
            uploadStatus = UploadStatus.BACKEND_ACKNOWLEDGED,
            storageReference = storageReference,
            backendRecordRef = backendRecordRef,
            lastFailureReason = ""
        )
        all[idx] = updated
        saveQueue(context, all)
        updateSectionStatus(context, updated.collectionDateIso, updated.sourceApp, updated.section, SectionStatus.UPLOADED)
        return updated
    }

    fun getPendingUploads(context: Context): List<QueuedHealthEvidence> =
        getAllQueuedEvidence(context).filter {
            it.uploadStatus in setOf(UploadStatus.CAPTURED, UploadStatus.QUEUED, UploadStatus.UPLOAD_FAILED)
        }

    data class NavigationResetAuditEvent(
        val eventId: String,
        val userId: String,
        val collectionId: String,
        val collectionDateIso: String,
        val timestampMs: Long,
        val inProgressUploadProtected: Boolean,
        val resetSectionsCount: Int
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("event_id", eventId)
            put("user_id", userId)
            put("collection_id", collectionId)
            put("collection_date_iso", collectionDateIso)
            put("timestamp_ms", timestampMs)
            put("in_progress_upload_protected", inProgressUploadProtected)
            put("reset_sections_count", resetSectionsCount)
        }

        companion object {
            fun fromJson(obj: JSONObject): NavigationResetAuditEvent? {
                val eventId = obj.optString("event_id").trim()
                if (eventId.isBlank()) return null
                return NavigationResetAuditEvent(
                    eventId = eventId,
                    userId = obj.optString("user_id", ""),
                    collectionId = obj.optString("collection_id", ""),
                    collectionDateIso = obj.optString("collection_date_iso", ""),
                    timestampMs = obj.optLong("timestamp_ms", 0L),
                    inProgressUploadProtected = obj.optBoolean("in_progress_upload_protected", false),
                    resetSectionsCount = obj.optInt("reset_sections_count", 0)
                )
            }
        }
    }

    data class NavigationResetResult(
        val cycle: DailyCollectionCycle,
        val auditEvent: NavigationResetAuditEvent,
        val inProgressUploadProtected: Boolean,
        val resetSectionsCount: Int
    )

    private val PRESERVED_CAPTURED_SECTION_STATUSES = setOf(
        SectionStatus.QUEUED,
        SectionStatus.UPLOADING,
        SectionStatus.UPLOADED,
        SectionStatus.ANALYZING,
        SectionStatus.COMPLETED
    )

    fun getNavigationResetAuditEvents(context: Context): List<NavigationResetAuditEvent> {
        val raw = prefs(context).getString(KEY_RESET_AUDIT_EVENTS_JSON, "[]").orEmpty()
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val out = mutableListOf<NavigationResetAuditEvent>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { NavigationResetAuditEvent.fromJson(it) }?.let(out::add)
        }
        return out
    }

    private fun appendNavigationResetAuditEvent(context: Context, event: NavigationResetAuditEvent) {
        val existing = getNavigationResetAuditEvents(context)
        val arr = JSONArray()
        (existing + event).takeLast(100).forEach { arr.put(it.toJson()) }
        prefs(context).edit().putString(KEY_RESET_AUDIT_EVENTS_JSON, arr.toString()).apply()
    }

    /**
     * Resets ONLY today's navigation automation cursor, incomplete section steps, and in-memory
     * navigation state while recording an immutable reset audit event.
     *
     * Guarantees:
     * - Protects any in-progress upload (never cancels or clears active uploads).
     * - NEVER deletes captured screenshots, SHA-256 checksums, upload records, or previous-day pending uploads.
     * - NEVER falsifies today's capture/upload counts to zero (preserves QUEUED/UPLOADING/UPLOADED/ANALYZED/COMPLETED).
     */
    fun resetTodayNavigationSession(
        context: Context,
        userId: String = "",
        nowMs: Long = System.currentTimeMillis(),
        todayIso: String = localDateIso(nowMs)
    ): NavigationResetResult {
        val uploadInProgress = runCatching {
            HealthCaptureUploadManager.currentProgressSnapshot.isUploading
        }.getOrDefault(false) || getAllQueuedEvidence(context).any { it.uploadStatus == UploadStatus.UPLOADING }

        val allCycles = getAllCycles(context).toMutableList()
        val idx = allCycles.indexOfFirst { it.collectionDateIso == todayIso }
        val baseCycle = if (idx >= 0) allCycles[idx] else DailyCollectionCycle.createFresh(todayIso, nowMs)

        var resetCount = 0
        val resetMi = baseCycle.miFitnessSections.mapValues { (_, status) ->
            if (status in PRESERVED_CAPTURED_SECTION_STATUSES || status == SectionStatus.PENDING) {
                status
            } else {
                resetCount++
                SectionStatus.PENDING
            }
        }
        val resetSw = baseCycle.sweatcoinSections.mapValues { (_, status) ->
            if (status in PRESERVED_CAPTURED_SECTION_STATUSES || status == SectionStatus.PENDING) {
                status
            } else {
                resetCount++
                SectionStatus.PENDING
            }
        }
        val updatedCycle = baseCycle.copy(
            miFitnessSections = resetMi,
            sweatcoinSections = resetSw
        )
        if (idx >= 0) allCycles[idx] = updatedCycle else allCycles.add(updatedCycle)
        saveCycles(context, allCycles)

        // Reset ONLY in-memory navigation cursor & incomplete step state (never uploads or captured evidence)
        runCatching {
            HealthCaptureAutomationEngine.resetNavigationSession()
        }

        val resolvedUserId = userId.trim().ifBlank { "local_user" }
        val auditEvent = NavigationResetAuditEvent(
            eventId = "nav_reset_${todayIso.replace("-", "")}_${nowMs}_${UUID.randomUUID().toString().take(8)}",
            userId = resolvedUserId,
            collectionId = "health_collection_$todayIso",
            collectionDateIso = todayIso,
            timestampMs = nowMs,
            inProgressUploadProtected = uploadInProgress,
            resetSectionsCount = resetCount
        )
        appendNavigationResetAuditEvent(context, auditEvent)

        return NavigationResetResult(
            cycle = updatedCycle,
            auditEvent = auditEvent,
            inProgressUploadProtected = uploadInProgress,
            resetSectionsCount = resetCount
        )
    }

    internal fun resetForTesting(context: Context) {
        prefs(context).edit().clear().commit()
    }
}
