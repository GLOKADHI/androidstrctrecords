@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap

/**
 * StrictRecords — Authoritative Hydration Tracker Manager
 * Handles hourly slot generation, two-photo proof validation, Gemma Vision pipeline,
 * and +1 point ledger transactions.
 */
object HydrationManager {

    private const val TAG = "HydrationManager"
    const val DEFAULT_START_HOUR = 8   // 8:00 AM
    const val DEFAULT_END_HOUR = 22    // 10:00 PM
    private const val ANALYSIS_TIMEOUT_MS = 45_000L
    private val IST_TIMEZONE = TimeZone.getTimeZone("Asia/Kolkata")

    data class WaterAnalysisJob(
        val slotId: String,
        val submissionId: String,
        val state: WaterAnalysisState,
        val statusText: String,
        val errorMessage: String? = null,
        val decision: GemmaHydrationDecision? = null,
        val beforePath: String? = null,
        val afterPath: String? = null,
        val beforeCapturedAt: String? = null,
        val afterCapturedAt: String? = null,
        val startedAtMs: Long = System.currentTimeMillis(),
        val updatedAtMs: Long = System.currentTimeMillis()
    )

    private val analysisJobs = ConcurrentHashMap<String, WaterAnalysisJob>()

    fun getAnalysisJob(slotId: String): WaterAnalysisJob? = analysisJobs[slotId]

    fun getOrHydrateAnalysisJob(context: Context, slotId: String): WaterAnalysisJob? {
        analysisJobs[slotId]?.let { existing ->
            // If stuck in PROCESSING past timeout, transition to FAILED so user can retry or confirm manually
            if (existing.state == WaterAnalysisState.PROCESSING &&
                System.currentTimeMillis() - existing.startedAtMs > ANALYSIS_TIMEOUT_MS + 5_000L
            ) {
                val timedOut = existing.copy(
                    state = WaterAnalysisState.FAILED,
                    statusText = "Water intake could not be confidently estimated.",
                    errorMessage = "Analysis timed out. You can retry analysis or confirm quantity manually.",
                    updatedAtMs = System.currentTimeMillis()
                )
                analysisJobs[slotId] = timedOut
                return timedOut
            }
            return existing
        }
        return runCatching {
            val db = StrictRecordsLocalDb.getInstance(context)
            val sdb = db.readableDatabase
            val cursor = sdb.rawQuery(
                "SELECT submission_id, before_photo_path, after_photo_path, before_captured_at, after_captured_at, status, gemma_response_json, upload_status " +
                    "FROM hydration_submissions WHERE slot_id = ? ORDER BY created_at DESC LIMIT 1",
                arrayOf(slotId)
            )
            cursor.use { c ->
                if (!c.moveToFirst()) return@runCatching null
                val subId = c.getString(0) ?: ""
                val beforePath = c.getString(1) ?: ""
                val afterPath = c.getString(2) ?: ""
                val beforeTime = c.getString(3) ?: ""
                val afterTime = c.getString(4) ?: ""
                val statusStr = c.getString(5) ?: "NEEDS_REVIEW"
                val gemmaJsonStr = c.getString(6) ?: ""
                val uploadStatus = c.getString(7) ?: ""

                val decision = if (gemmaJsonStr.isNotBlank()) {
                    runCatching { GemmaHydrationDecision.fromJsonObject(JSONObject(gemmaJsonStr)) }.getOrNull()
                } else null

                val state = when {
                    statusStr.equals("APPROVED", ignoreCase = true) -> WaterAnalysisState.CONFIRMED
                    decision != null -> decision.analysisState
                    else -> WaterAnalysisState.UNCLEAR_NEEDS_MANUAL
                }
                val errMsg = decision?.errorMessage ?: when {
                    uploadStatus.equals("SAVED_OFFLINE", ignoreCase = true) ->
                        "Backend offline & on-device AI result unavailable. Retry analysis or confirm quantity manually."
                    decision == null ->
                        "Previous analysis did not finish. Retry analysis or confirm quantity manually."
                    else -> null
                }
                val job = WaterAnalysisJob(
                    slotId = slotId,
                    submissionId = subId,
                    state = state,
                    statusText = if (state == WaterAnalysisState.AWAITING_CONFIRMATION) {
                        "AI estimate ready — confirm to save."
                    } else {
                        "Water intake could not be confidently estimated."
                    },
                    errorMessage = errMsg,
                    decision = decision,
                    beforePath = beforePath.ifBlank { null },
                    afterPath = afterPath.ifBlank { null },
                    beforeCapturedAt = beforeTime.ifBlank { null },
                    afterCapturedAt = afterTime.ifBlank { null }
                )
                analysisJobs[slotId] = job
                job
            }
        }.getOrNull()
    }

    fun getTodayDate(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = IST_TIMEZONE
        return sdf.format(Date())
    }

    fun getCurrentHourIst(): Int {
        val cal = Calendar.getInstance(IST_TIMEZONE)
        return cal.get(Calendar.HOUR_OF_DAY)
    }

    fun formatHourLabel(hour: Int): String {
        val period = if (hour < 12) "AM" else "PM"
        var displayHour = hour % 12
        if (displayHour == 0) displayHour = 12
        return "$displayHour:00 $period"
    }

    fun computeSha256(file: File): String {
        if (!file.exists() || file.length() == 0L) return ""
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (stream.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Checks if a given hour falls under an authorized schedule exemption:
     *   - Exam Protection
     *   - Family Mode
     *   - Bath intervals
     */
    fun isHourExempt(context: Context, hour: Int): Boolean {
        try {
            if (ExamProtectionManager.isSuspended(context)) return true
            if (FamilyModeManager.isFamilyModeActive(context)) return true
        } catch (e: Exception) {
            Log.d(TAG, "Exemption check notice: ${e.message}")
        }
        return false
    }

    /**
     * Generates or fetches daily slots for today (8:00 AM to 10:00 PM IST).
     */
    fun getTodaySlots(context: Context): List<HydrationSlot> {
        val date = getTodayDate()
        val currentHour = getCurrentHourIst()
        val db = StrictRecordsLocalDb.getInstance(context)
        val slots = mutableListOf<HydrationSlot>()

        val sdb = db.writableDatabase
        for (hour in DEFAULT_START_HOUR..DEFAULT_END_HOUR) {
            val slotId = "hydration_user_lok_${date}_${String.format(Locale.US, "%02d", hour)}"
            val timeLabel = formatHourLabel(hour)
            val windowStart = "$date ${String.format(Locale.US, "%02d:00:00", hour)}"
            val windowEnd = "$date ${String.format(Locale.US, "%02d:59:59", hour)}"

            var slot: HydrationSlot? = null
            sdb.rawQuery(
                "SELECT * FROM hydration_hourly_slots WHERE slot_id = ?",
                arrayOf(slotId)
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    val rawStatus = cursor.getString(cursor.getColumnIndexOrThrow("status"))
                    val points = cursor.getInt(cursor.getColumnIndexOrThrow("points_awarded"))
                    val subId = cursor.getString(cursor.getColumnIndexOrThrow("submission_id"))

                    var status = HydrationSlotStatus.fromString(rawStatus)
                    // Keep unsubmitted/unresolved slots aligned with current IST hour & exemptions
                    val isSubmittedOrResolved =
                        !subId.isNullOrBlank() ||
                        points > 0 ||
                        status == HydrationSlotStatus.ACCEPTED ||
                        status == HydrationSlotStatus.PENDING_VALIDATION ||
                        status == HydrationSlotStatus.REJECTED ||
                        status == HydrationSlotStatus.EXEMPT
                    if (!isSubmittedOrResolved) {
                        val expectedStatus = when {
                            isHourExempt(context, hour) -> HydrationSlotStatus.EXEMPT
                            hour == currentHour -> HydrationSlotStatus.OPEN
                            hour < currentHour -> HydrationSlotStatus.MISSED
                            else -> HydrationSlotStatus.UPCOMING
                        }
                        if (expectedStatus != status) {
                            status = expectedStatus
                            sdb.execSQL(
                                "UPDATE hydration_hourly_slots SET status = ? WHERE slot_id = ?",
                                arrayOf(status.name, slotId)
                            )
                        }
                    }

                    slot = HydrationSlot(
                        slotId = slotId,
                        accountId = "user_lok",
                        date = date,
                        hour = hour,
                        timeLabel = timeLabel,
                        windowStart = windowStart,
                        windowEnd = windowEnd,
                        status = status,
                        submissionId = subId,
                        pointsAwarded = points
                    )
                }
            }

            if (slot == null) {
                val initialStatus = when {
                    isHourExempt(context, hour) -> HydrationSlotStatus.EXEMPT
                    hour == currentHour -> HydrationSlotStatus.OPEN
                    hour < currentHour -> HydrationSlotStatus.MISSED
                    else -> HydrationSlotStatus.UPCOMING
                }

                val cv = ContentValues().apply {
                    put("slot_id", slotId)
                    put("account_id", "user_lok")
                    put("date", date)
                    put("hour", hour)
                    put("time_label", timeLabel)
                    put("window_start", windowStart)
                    put("window_end", windowEnd)
                    put("status", initialStatus.name)
                    put("submission_id", null as String?)
                    put("points_awarded", 0)
                    put("created_at", System.currentTimeMillis().toString())
                    put("updated_at", System.currentTimeMillis().toString())
                }
                sdb.insertWithOnConflict("hydration_hourly_slots", null, cv, SQLiteDatabase.CONFLICT_IGNORE)

                slot = HydrationSlot(
                    slotId = slotId,
                    accountId = "user_lok",
                    date = date,
                    hour = hour,
                    timeLabel = timeLabel,
                    windowStart = windowStart,
                    windowEnd = windowEnd,
                    status = initialStatus,
                    submissionId = null,
                    pointsAwarded = 0
                )
            }
            slots.add(slot!!)
        }
        return slots
    }

    /**
     * Builds summary metrics for the Home Card and Hydration Tracker dashboard.
     */
    fun getDailySummary(context: Context): DailyHydrationSummary {
        val date = getTodayDate()
        val slots = getTodaySlots(context)
        val currentHour = getCurrentHourIst()

        val accepted = slots.count { it.status == HydrationSlotStatus.ACCEPTED || it.pointsAwarded > 0 }
        val pending = slots.count { it.status == HydrationSlotStatus.PENDING_VALIDATION }
        val rejected = slots.count { it.status == HydrationSlotStatus.REJECTED }
        val exempt = slots.count { it.status == HydrationSlotStatus.EXEMPT }
        val points = slots.sumOf { it.pointsAwarded }

        val currentSlot = slots.firstOrNull { it.hour == currentHour }
        val nextReminder = resolveNextReminderLabel(slots, currentHour)

        return DailyHydrationSummary(
            date = date,
            acceptedChecks = accepted,
            pendingChecks = pending,
            rejectedChecks = rejected,
            exemptChecks = exempt,
            pointsEarnedToday = points,
            nextReminder = nextReminder,
            currentSlot = currentSlot,
            slots = slots
        )
    }

    /**
     * Pure slot classification helpers:
     * - A slot is missed ONLY when its window has expired (`hour < currentHour`, i.e. `end <= now`)
     *   and it has not been submitted, accepted, rejected, or exempted.
     * - The next reminder slot MUST be strictly in the future (`hour > currentHour`, i.e. `start > now`)
     *   so the currently active (`NOW`) slot is never simultaneously shown as `Next`.
     */
    fun isSlotMissed(slot: HydrationSlot, currentHour: Int): Boolean {
        if (slot.hour >= currentHour) return false
        if (slot.pointsAwarded > 0) return false
        if (!slot.submissionId.isNullOrBlank()) return false
        return slot.status !in setOf(
            HydrationSlotStatus.ACCEPTED,
            HydrationSlotStatus.PENDING_VALIDATION,
            HydrationSlotStatus.EXEMPT,
            HydrationSlotStatus.REJECTED
        )
    }

    fun findNextUpcomingSlot(slots: List<HydrationSlot>, currentHour: Int): HydrationSlot? {
        return slots.firstOrNull {
            it.hour > currentHour &&
                (it.status == HydrationSlotStatus.UPCOMING || it.status == HydrationSlotStatus.OPEN)
        }
    }

    fun resolveNextReminderLabel(slots: List<HydrationSlot>, currentHour: Int): String {
        return findNextUpcomingSlot(slots, currentHour)?.timeLabel ?: "Tomorrow 8:00 AM"
    }

    /**
     * Validates two photos before attempting upload:
     *   1. Both files must exist on disk and be non-empty.
     *   2. After photo timestamp >= Before photo timestamp.
     *   3. SHA-256 hashes must not be identical (reject same image twice).
     */
    fun preflightCheck(
        beforeFile: File,
        afterFile: File,
        beforeIsoTime: String,
        afterIsoTime: String
    ): Pair<Boolean, String> {
        if (!beforeFile.exists() || beforeFile.length() == 0L) {
            return false to "Water-filled glass photograph (Photo 1) is missing or empty."
        }
        if (!afterFile.exists() || afterFile.length() == 0L) {
            return false to "Empty glass photograph (Photo 2) is missing or empty."
        }

        // Compare timestamps
        if (afterIsoTime < beforeIsoTime) {
            return false to "Sequence invalid: Empty glass photograph was captured before the water-filled glass."
        }

        // Checksum identity test
        val bHash = computeSha256(beforeFile)
        val aHash = computeSha256(afterFile)
        if (bHash.isNotBlank() && bHash == aHash) {
            return false to "Same image used twice. Two distinct photographs required (water-filled then emptied)."
        }

        return true to "Preflight checks passed."
    }

    data class LocationCheckSnapshot(
        val permissionDenied: Boolean,
        val latitude: Double?,
        val longitude: Double?,
        val accuracyMeters: Float?,
        val detectedLabel: String
    ) {
        fun toJson(confirmed: Boolean, confirmedPlace: String): JSONObject = JSONObject().apply {
            put("permission_denied", permissionDenied)
            if (latitude != null) put("latitude", latitude)
            if (longitude != null) put("longitude", longitude)
            if (accuracyMeters != null) put("accuracy_meters", accuracyMeters.toDouble())
            put("detected_location_label", detectedLabel)
            put("location_confirmed", confirmed)
            put("confirmed_location", confirmedPlace)
        }
    }

    fun captureOneShotLocation(context: Context): LocationCheckSnapshot {
        val fineGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarseGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!fineGranted && !coarseGranted) {
            return LocationCheckSnapshot(
                permissionDenied = true,
                latitude = null,
                longitude = null,
                accuracyMeters = null,
                detectedLabel = "Location permission denied — location could not be verified"
            )
        }
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            @Suppress("MissingPermission")
            val gpsLoc = if (fineGranted) lm?.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER) else null
            @Suppress("MissingPermission")
            val netLoc = lm?.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
            val best = listOfNotNull(gpsLoc, netLoc).maxByOrNull { it.time }
            if (best == null) {
                LocationCheckSnapshot(
                    permissionDenied = false,
                    latitude = null,
                    longitude = null,
                    accuracyMeters = null,
                    detectedLabel = "Location signal unavailable — could not be verified"
                )
            } else {
                val acc = if (best.hasAccuracy()) best.accuracy else null
                val accStr = acc?.let { "±${it.toInt()}m" } ?: "accuracy unknown"
                LocationCheckSnapshot(
                    permissionDenied = false,
                    latitude = best.latitude,
                    longitude = best.longitude,
                    accuracyMeters = acc,
                    detectedLabel = String.format(Locale.US, "GPS %.4f, %.4f (%s)", best.latitude, best.longitude, accStr)
                )
            }
        } catch (e: Exception) {
            LocationCheckSnapshot(
                permissionDenied = false,
                latitude = null,
                longitude = null,
                accuracyMeters = null,
                detectedLabel = "Location could not be verified (${e.message})"
            )
        }
    }

    suspend fun registerCollegeHydration(
        context: Context,
        slotId: String,
        locationContext: JSONObject,
        onProgress: (String) -> Unit
    ): Result<GemmaHydrationDecision> = withContext(Dispatchers.IO) {
        try {
            val date = getTodayDate()
            val hour = getCurrentHourIst()
            val db = StrictRecordsLocalDb.getInstance(context)
            val alreadyAccepted = db.readableDatabase.rawQuery(
                "SELECT points_awarded FROM hydration_hourly_slots WHERE slot_id = ? LIMIT 1",
                arrayOf(slotId)
            ).use { c -> c.moveToFirst() && c.getInt(0) > 0 }
            if (alreadyAccepted) {
                return@withContext Result.failure(IllegalStateException("This hourly hydration slot already received +1 point."))
            }

            val reg = db.getDeviceRegistration()
            val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
            val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
            val devToken = reg?.optString("device_token", "").orEmpty()

            onProgress("Registering college hydration without photo check...")
            var resp: JSONObject? = null
            var clientRejectedErr: String? = null
            if (endpoint.isNotBlank()) {
                runCatching {
                    val url = URL("$endpoint/api/hydration/register_college")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 5000
                        readTimeout = 8000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("X-Device-Id", devId)
                        if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                    }
                    val body = JSONObject().apply {
                        put("slot_id", slotId)
                        put("account_id", "user_lok")
                        put("date", date)
                        put("hour", hour)
                        put("source", "COLLEGE_PRESENCE")
                        put("location_context", locationContext)
                    }.toString()
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val txt = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    conn.disconnect()
                    val parsed = runCatching { JSONObject(txt) }.getOrNull()
                    if (code in 200..299 && parsed?.optBoolean("success", false) == true) {
                        resp = parsed
                    } else if (code in 400..499) {
                        clientRejectedErr = parsed?.optString("error")?.ifBlank { null } ?: "College registration rejected ($code)"
                    }
                }
            }
            if (clientRejectedErr != null) {
                return@withContext Result.failure(IllegalStateException(clientRejectedErr))
            }

            val syncedOnline = resp != null
            val subId = resp?.optString("submission_id")?.ifBlank { null } ?: "hy_college_${date}_${hour}"
            val txId = resp?.optString("points_transaction_id")?.ifBlank { null } ?: "tx_hydration_$slotId"
            val auditJsonObj = (resp ?: JSONObject()).apply {
                put("evidence_id", subId)
                put("slot_id", slotId)
                put("transaction_id", txId)
                put("event_id", txId)
                put("date", date)
                put("hour", hour)
                put("originating_device", "ANDROID_PHONE")
                put("source", if (syncedOnline) "COLLEGE_PRESENCE" else "COLLEGE_PRESENCE_OFFLINE")
                put("location_context", locationContext)
            }

            if ((resp?.optInt("new_points_credited", 1) ?: 1) > 0) {
                db.addScoreEvent(
                    date = date,
                    isDevMode = false,
                    eventType = "HOURLY_WATER_INTAKE",
                    description = "College Hydration Registered ($slotId)",
                    points = 1,
                    audit = auditJsonObj
                )
            }
            db.writableDatabase.execSQL(
                "UPDATE hydration_hourly_slots SET status = 'ACCEPTED', points_awarded = 1, submission_id = ?, updated_at = ? WHERE slot_id = ?",
                arrayOf(subId, System.currentTimeMillis().toString(), slotId)
            )
            if (!syncedOnline) {
                runCatching {
                    db.enqueueSyncEvent(
                        "HYDRATION_COLLEGE_REGISTER",
                        JSONObject().apply {
                            put("submission_id", subId)
                            put("slot_id", slotId)
                            put("date", date)
                            put("hour", hour)
                            put("source", "COLLEGE_PRESENCE")
                            put("location_context", locationContext)
                        },
                        context,
                        idempotencyKey = txId
                    )
                }
            }
            val msg = if (syncedOnline) {
                resp?.optString("message", "College hydration registered (+1 point).") ?: "College hydration registered (+1 point)."
            } else {
                "College hydration registered offline (+1 point). Queued for backend sync."
            }
            ProofNotificationHelper.notifyApproved(context, db, subId, date, slotId, subId, 1)
            runCatching {
                FirebaseFirestoreSyncEngine.uploadProofAndSync(
                    context = context,
                    submissionId = subId,
                    evidenceId = subId,
                    date = date,
                    taskCode = "HYDRATION",
                    validationStatus = "APPROVED",
                    pointsAwarded = 1,
                    category = "HYDRATION",
                    description = "College Hydration Registered ($slotId)",
                    reviewedBy = "COLLEGE_PRESENCE",
                    reasonNote = "College location-aware hydration registration",
                    extraFields = JSONObject().put("slot_id", slotId).put("hour", hour)
                )
            }
            Result.success(
                GemmaHydrationDecision(
                    submissionId = subId,
                    hourlySlotId = slotId,
                    validationStatus = HydrationValidationStatus.APPROVED,
                    waterVisible = true,
                    glassEmpty = true,
                    sameGlassConsistency = "EXEMPT_COLLEGE",
                    sequenceConsistency = "VALID",
                    confidence = "1.0",
                    explanation = msg,
                    pointsAwarded = 1
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Submits two photos through the authoritative pipeline, updates live progress,
     * calls Gemma Vision validation, and awards exactly +1 point upon APPROVED verdict.
     */
    suspend fun submitAndValidate(
        context: Context,
        slotId: String,
        beforeFile: File,
        afterFile: File,
        beforeIsoTime: String,
        afterIsoTime: String,
        locationContext: JSONObject? = null,
        onProgress: (String) -> Unit
    ): Result<GemmaHydrationDecision> = withContext(Dispatchers.IO) {
        var trackedSubmissionId = ""
        try {
            // 1. Preflight check
            onProgress("Verifying before and after photo distinctness...")
            val (valid, errMsg) = preflightCheck(beforeFile, afterFile, beforeIsoTime, afterIsoTime)
            if (!valid) {
                return@withContext Result.failure(IllegalArgumentException(errMsg))
            }

            val bHash = computeSha256(beforeFile)
            val aHash = computeSha256(afterFile)
            val submissionId = "hyd_sub_" + UUID.randomUUID().toString().substring(0, 12)
            trackedSubmissionId = submissionId
            val date = getTodayDate()
            val hour = getCurrentHourIst()

            analysisJobs[slotId] = WaterAnalysisJob(
                slotId = slotId,
                submissionId = submissionId,
                state = WaterAnalysisState.PROCESSING,
                statusText = "Analyzing water photos...",
                beforePath = beforeFile.absolutePath,
                afterPath = afterFile.absolutePath,
                beforeCapturedAt = beforeIsoTime,
                afterCapturedAt = afterIsoTime
            )

            onProgress("Before photo captured (${beforeFile.length() / 1024} KB).")
            onProgress("After photo captured (${afterFile.length() / 1024} KB).")

            val db = StrictRecordsLocalDb.getInstance(context)
            val sdb = db.writableDatabase

            // Persist local submission as PENDING_VALIDATION and mirror to EvidencePipelineRepository
            val nowMs = System.currentTimeMillis().toString()
            runCatching {
                PersistentUploadQueueManager.enqueueSubmission(
                    context = context,
                    db = db,
                    submissionId = submissionId,
                    activityId = slotId,
                    taskType = "HYDRATION",
                    date = date,
                    category = "HYDRATION",
                    description = "Hourly hydration check ($slotId)",
                    fileBytes = afterFile.readBytes(),
                    fileName = afterFile.name,
                    existingFilePath = afterFile.absolutePath,
                    evidenceId = "ev_$submissionId",
                    allowDerivativePreview = true,
                    scheduleNow = false
                )
            }
            val cvSub = ContentValues().apply {
                put("submission_id", submissionId)
                put("account_id", "user_lok")
                put("slot_id", slotId)
                put("date", date)
                put("hour", hour)
                put("before_photo_path", beforeFile.absolutePath)
                put("before_photo_sha256", bHash)
                put("before_captured_at", beforeIsoTime)
                put("after_photo_path", afterFile.absolutePath)
                put("after_photo_sha256", aHash)
                put("after_captured_at", afterIsoTime)
                put("status", HydrationValidationStatus.NEEDS_REVIEW.name)
                put("gemma_response_json", "")
                put("points_awarded", 0)
                put("upload_status", "UPLOADING")
                put("created_at", nowMs)
                put("updated_at", nowMs)
            }
            sdb.insertWithOnConflict("hydration_submissions", null, cvSub, SQLiteDatabase.CONFLICT_REPLACE)

            // Update slot to PENDING_VALIDATION (confirmed hydration is saved only after user confirmation)
            sdb.execSQL(
                "UPDATE hydration_hourly_slots SET status = 'PENDING_VALIDATION', submission_id = ?, updated_at = ? WHERE slot_id = ?",
                arrayOf(submissionId, nowMs, slotId)
            )

            val locMissing = locationContext != null &&
                (locationContext.optBoolean("gps_unavailable", false) ||
                    locationContext.optString("location_status").equals("UNAVAILABLE", ignoreCase = true) ||
                    locationContext.optString("location_status").equals("GPS_UNAVAILABLE", ignoreCase = true)) &&
                !locationContext.optBoolean("location_confirmed", false)

            if (locMissing) {
                runCatching {
                    db.enqueueSyncEvent(
                        "HYDRATION_PHOTOS_LOCATION_REQUIRED",
                        JSONObject().apply {
                            put("submission_id", submissionId)
                            put("slot_id", slotId)
                            put("date", date)
                            put("hour", hour)
                            put("before_photo_path", beforeFile.absolutePath)
                            put("after_photo_path", afterFile.absolutePath)
                            put("before_captured_at", beforeIsoTime)
                            put("after_captured_at", afterIsoTime)
                            put("location_context", locationContext)
                        },
                        context,
                        idempotencyKey = "evt_hyd_locreq_$submissionId"
                    )
                }
                val locDecision = GemmaHydrationDecision(
                    submissionId = submissionId,
                    hourlySlotId = slotId,
                    validationStatus = HydrationValidationStatus.NEEDS_REVIEW,
                    waterVisible = false,
                    glassEmpty = false,
                    sameGlassConsistency = "PENDING",
                    sequenceConsistency = "PENDING",
                    confidence = "LOW",
                    explanation = "LOCATION_REQUIRED: GPS Unavailable — original hydration evidence is preserved without awarding points until location is verified.",
                    pointsAwarded = 0,
                    analysisState = WaterAnalysisState.FAILED,
                    errorMessage = "Location unavailable — verify GPS and retry."
                )
                sdb.execSQL(
                    "UPDATE hydration_submissions SET status = 'LOCATION_REQUIRED', location_status = 'UNAVAILABLE', upload_status = 'SAVED_OFFLINE', points_awarded = 0, updated_at = ? WHERE submission_id = ?",
                    arrayOf(System.currentTimeMillis().toString(), submissionId)
                )
                analysisJobs[slotId] = WaterAnalysisJob(
                    slotId = slotId,
                    submissionId = submissionId,
                    state = WaterAnalysisState.FAILED,
                    statusText = "Location verification required.",
                    errorMessage = locDecision.errorMessage,
                    decision = locDecision,
                    beforePath = beforeFile.absolutePath,
                    afterPath = afterFile.absolutePath,
                    beforeCapturedAt = beforeIsoTime,
                    afterCapturedAt = afterIsoTime
                )
                onProgress("LOCATION_REQUIRED: Real GPS unavailable — evidence preserved without awarding points.")
                return@withContext Result.success(locDecision)
            }

            // Run backend + on-device Gemma analysis under a strict overall timeout so it can never hang indefinitely
            var submitSuccess = false
            var backendError: String? = null
            var decisionJson: JSONObject? = null

            val timedResult: JSONObject? = withTimeoutOrNull(ANALYSIS_TIMEOUT_MS) {
                val beforeBytes = beforeFile.readBytes()
                val afterBytes = afterFile.readBytes()
                val totalBytes = beforeBytes.size + afterBytes.size
                val totalMbStr = String.format(Locale.US, "%.2f MB", totalBytes / (1024.0 * 1024.0))

                onProgress("Uploading image 1/2 (${beforeBytes.size / 1024} KB)... Total: $totalMbStr")
                val beforeB64 = Base64.encodeToString(beforeBytes, Base64.NO_WRAP)
                onProgress("Uploading image 2/2 (${afterBytes.size / 1024} KB)... Total: $totalMbStr")
                val afterB64 = Base64.encodeToString(afterBytes, Base64.NO_WRAP)

                val reg = db.getDeviceRegistration()
                val endpoint = reg?.optString("server_endpoint", "http://127.0.0.1:8765")?.trimEnd('/')
                    ?: "http://127.0.0.1:8765"
                val devId = reg?.optString("device_id", "android_phone") ?: "android_phone"
                val devToken = reg?.optString("device_token", "") ?: ""

                onProgress("Transmitting evidence to backend...")
                val submitPayload = JSONObject().apply {
                    put("submission_id", submissionId)
                    put("slot_id", slotId)
                    put("account_id", "user_lok")
                    put("date", date)
                    put("hour", hour)
                    put("before_photo_base64", beforeB64)
                    put("after_photo_base64", afterB64)
                    put("before_captured_at", beforeIsoTime)
                    put("after_captured_at", afterIsoTime)
                    put("before_sha256", bHash)
                    put("after_sha256", aHash)
                    if (locationContext != null) {
                        put("location_context", locationContext)
                        put("enforce_after_4pm_location", true)
                    } else {
                        put("enforce_after_4pm_location", false)
                    }
                }

                try {
                    val url = URL("$endpoint/api/hydration/submit")
                    val conn = url.openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 8000
                    conn.readTimeout = 12000
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setRequestProperty("X-Device-Id", devId)
                    if (devToken.isNotBlank()) {
                        conn.setRequestProperty("Authorization", "Bearer $devToken")
                    }
                    conn.outputStream.use { os ->
                        os.write(submitPayload.toString().toByteArray(Charsets.UTF_8))
                    }
                    val code = conn.responseCode
                    if (code in 200..299) {
                        submitSuccess = true
                        ProofNotificationHelper.notifyUploaded(context, submissionId, "Gemma")
                        onProgress("Backend receipt verified. Running Gemma analysis...")
                    } else {
                        backendError = "Backend upload returned HTTP $code"
                    }
                } catch (netEx: Exception) {
                    backendError = "Backend unreachable (${netEx.message ?: netEx.javaClass.simpleName})"
                    Log.w(TAG, "Backend submit notice: ${netEx.message}")
                }

                if (submitSuccess) {
                    try {
                        val validateUrl = URL("$endpoint/api/hydration/validate")
                        val vConn = validateUrl.openConnection() as HttpURLConnection
                        vConn.requestMethod = "POST"
                        vConn.connectTimeout = 10000
                        vConn.readTimeout = 15000
                        vConn.doOutput = true
                        vConn.setRequestProperty("Content-Type", "application/json")
                        vConn.setRequestProperty("X-Device-Id", devId)
                        if (devToken.isNotBlank()) {
                            vConn.setRequestProperty("Authorization", "Bearer $devToken")
                        }
                        val vPayload = JSONObject().apply {
                            put("submission_id", submissionId)
                            put("account_id", "user_lok")
                        }
                        vConn.outputStream.use { os ->
                            os.write(vPayload.toString().toByteArray(Charsets.UTF_8))
                        }
                        val vCode = vConn.responseCode
                        val vRespStream: InputStream = if (vCode in 200..299) vConn.inputStream else vConn.errorStream
                        val vRespText = vRespStream.bufferedReader().use { it.readText() }
                        val parsed = runCatching { JSONObject(vRespText) }.getOrNull()
                        if (parsed != null && parsed.has("validation_status")) {
                            parsed.put("provider", "BACKEND_GEMMA")
                            decisionJson = parsed
                        } else {
                            backendError = "Backend Gemma returned incomplete response (HTTP $vCode)"
                        }
                    } catch (vEx: Exception) {
                        backendError = "Backend Gemma validation error (${vEx.message ?: vEx.javaClass.simpleName})"
                        Log.w(TAG, "Gemma validation HTTP error: ${vEx.message}")
                    }
                }

                // Fallback to on-device Gemma Vision whenever backend upload or validation did not yield a structured decision
                if (decisionJson == null) {
                    onProgress("Backend unavailable — running on-device Gemma Vision...")
                    val offlineJson = OnDeviceAiFallback.validateHydrationPhotosOffline(
                        context = context,
                        submissionId = submissionId,
                        slotId = slotId,
                        beforeFile = beforeFile,
                        afterFile = afterFile
                    )
                    if (offlineJson != null) {
                        decisionJson = offlineJson
                        onProgress("On-device Gemma analysis complete.")
                    }
                }
                decisionJson
            }

            val timedOut = timedResult == null && decisionJson == null
            if (!submitSuccess) {
                runCatching {
                    db.enqueueSyncEvent(
                        "HYDRATION_PHOTOS_PENDING",
                        JSONObject().apply {
                            put("submission_id", submissionId)
                            put("slot_id", slotId)
                            put("date", date)
                            put("hour", hour)
                            put("before_photo_path", beforeFile.absolutePath)
                            put("after_photo_path", afterFile.absolutePath)
                            put("before_sha256", bHash)
                            put("after_sha256", aHash)
                            put("before_captured_at", beforeIsoTime)
                            put("after_captured_at", afterIsoTime)
                            if (locationContext != null) put("location_context", locationContext)
                        },
                        context,
                        idempotencyKey = "evt_hyd_pending_$submissionId"
                    )
                }
            }

            val resolvedDecisionJson: JSONObject = decisionJson ?: JSONObject().apply {
                put("submission_id", submissionId)
                put("hourly_slot_id", slotId)
                put("validation_status", "NEEDS_REVIEW")
                put("is_drinking_water", false)
                put("container_type", "UNKNOWN")
                put("estimated_ml", 250)
                put("estimated_glasses", 1)
                put("before_image", JSONObject().apply {
                    put("water_visible", false)
                    put("image_quality", "UNVERIFIED")
                })
                put("after_image", JSONObject().apply {
                    put("glass_empty_or_substantially_empty", false)
                    put("image_quality", "UNVERIFIED")
                })
                put("same_glass_consistency", "UNCERTAIN")
                put("sequence_consistency", "UNCERTAIN")
                put("confidence", "LOW")
                put("provider", "MANUAL_FALLBACK")
                put("analysis_state", if (timedOut) WaterAnalysisState.FAILED.name else WaterAnalysisState.UNCLEAR_NEEDS_MANUAL.name)
                put(
                    "error_message",
                    when {
                        timedOut -> "Analysis timed out after ${ANALYSIS_TIMEOUT_MS / 1000}s. Retry analysis or confirm quantity manually."
                        !backendError.isNullOrBlank() -> "$backendError. On-device Gemma unavailable."
                        else -> "AI could not confidently estimate water intake."
                    }
                )
                put("explanation", "Water intake could not be confidently estimated.")
                put("points_awarded", 0)
            }

            val decision = GemmaHydrationDecision.fromJsonObject(resolvedDecisionJson)
            onProgress(
                if (decision.analysisState == WaterAnalysisState.AWAITING_CONFIRMATION) {
                    "AI estimate ready: ${decision.estimatedGlasses} glass (${decision.estimatedMl} ml) · ${decision.confidence} confidence. Confirm to save."
                } else {
                    "Water intake could not be confidently estimated. Confirm quantity manually or retry."
                }
            )

            // Save analysis result without auto-crediting; confirmed hydration is saved only after user confirmation
            sdb.execSQL(
                "UPDATE hydration_submissions SET status = 'NEEDS_REVIEW', gemma_response_json = ?, points_awarded = 0, upload_status = ?, updated_at = ? WHERE submission_id = ?",
                arrayOf(
                    resolvedDecisionJson.toString(),
                    if (submitSuccess) "ANALYZED" else "SAVED_OFFLINE",
                    System.currentTimeMillis().toString(),
                    submissionId
                )
            )
            runCatching {
                if (submitSuccess) {
                    EvidencePipelineRepository.recordServerAcknowledgement(
                        context = context,
                        submissionId = submissionId,
                        ackString = "hydration_backend:$submissionId",
                        ackIso = db.nowIso(),
                        ackMs = System.currentTimeMillis()
                    )
                    EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(context, submissionId, decision.provider.ifBlank { "BACKEND_GEMMA" })
                    EvidencePipelineRepository.completePipelineAfterAi(
                        context = context,
                        submissionId = submissionId,
                        finalQueueState = PersistentUploadQueueManager.States.MANUAL_REVIEW,
                        pointsAwarded = 0,
                        pointsTxStatus = "PENDING",
                        aiProvider = decision.provider,
                        aiScore = null,
                        aiReason = decision.explanation,
                        resultRef = "hydration:$submissionId"
                    )
                } else {
                    EvidenceProcessingManager.enqueueWorkManagerJob(context, submissionId, replaceExisting = false)
                }
            }

            analysisJobs[slotId] = WaterAnalysisJob(
                slotId = slotId,
                submissionId = submissionId,
                state = decision.analysisState,
                statusText = if (decision.analysisState == WaterAnalysisState.AWAITING_CONFIRMATION) {
                    "AI estimate ready — confirm to log hydration."
                } else {
                    "Water intake could not be confidently estimated."
                },
                errorMessage = decision.errorMessage,
                decision = decision,
                beforePath = beforeFile.absolutePath,
                afterPath = afterFile.absolutePath,
                beforeCapturedAt = beforeIsoTime,
                afterCapturedAt = afterIsoTime
            )

            return@withContext Result.success(decision)
        } catch (e: Exception) {
            Log.e(TAG, "submitAndValidate error: ${e.message}", e)
            val errDecision = GemmaHydrationDecision(
                submissionId = trackedSubmissionId,
                hourlySlotId = slotId,
                validationStatus = HydrationValidationStatus.NEEDS_REVIEW,
                waterVisible = false,
                glassEmpty = false,
                sameGlassConsistency = "UNCERTAIN",
                sequenceConsistency = "UNCERTAIN",
                confidence = "LOW",
                explanation = "Water intake could not be confidently estimated.",
                pointsAwarded = 0,
                analysisState = WaterAnalysisState.FAILED,
                provider = "ERROR",
                errorMessage = e.message ?: "Water analysis failed."
            )
            analysisJobs[slotId] = WaterAnalysisJob(
                slotId = slotId,
                submissionId = trackedSubmissionId,
                state = WaterAnalysisState.FAILED,
                statusText = "Water intake could not be confidently estimated.",
                errorMessage = errDecision.errorMessage,
                decision = errDecision,
                beforePath = beforeFile.absolutePath,
                afterPath = afterFile.absolutePath,
                beforeCapturedAt = beforeIsoTime,
                afterCapturedAt = afterIsoTime
            )
            if (trackedSubmissionId.isNotBlank()) {
                runCatching { ProofNotificationHelper.notifyRetryableFailure(context, trackedSubmissionId) }
            }
            onProgress("Error during analysis: ${e.message}")
            return@withContext Result.failure(e)
        }
    }

    /**
     * Retries AI analysis for an existing submitted slot without requiring the user to re-capture photos.
     */
    suspend fun retryHydrationAnalysis(
        context: Context,
        slotId: String,
        locationContext: JSONObject? = null,
        onProgress: (String) -> Unit
    ): Result<GemmaHydrationDecision> {
        val job = getOrHydrateAnalysisJob(context, slotId)
        val draft = getDraft(context)
        val beforePath = job?.beforePath ?: draft.beforePath
        val afterPath = job?.afterPath ?: draft.afterPath
        if (beforePath.isNullOrBlank() || afterPath.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Saved water photos not found for retry. Please capture new photos."))
        }
        val beforeFile = File(beforePath)
        val afterFile = File(afterPath)
        val beforeIso = job?.beforeCapturedAt ?: draft.beforeCapturedAt ?: DietHealthDashboardState.formatIsoUtcNow()
        val afterIso = job?.afterCapturedAt ?: draft.afterCapturedAt ?: DietHealthDashboardState.formatIsoUtcNow()
        return submitAndValidate(
            context = context,
            slotId = slotId,
            beforeFile = beforeFile,
            afterFile = afterFile,
            beforeIsoTime = beforeIso,
            afterIsoTime = afterIso,
            locationContext = locationContext,
            onProgress = onProgress
        )
    }

    /**
     * Saves confirmed hydration ONLY after explicit user confirmation (Confirm Result / Edit Quantity).
     * Duplicate-safe: never double-credits an already ACCEPTED slot.
     * Updates today's 0/15 glasses indicator consistently.
     */
    suspend fun confirmHydrationSubmission(
        context: Context,
        slotId: String,
        submissionId: String?,
        confirmedGlasses: Int,
        confirmedMl: Int,
        containerType: String = "GLASS",
        manualOverride: Boolean = false
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val safeGlasses = confirmedGlasses.coerceIn(1, 4)
            val safeMl = confirmedMl.coerceIn(50, 2000)
            val db = StrictRecordsLocalDb.getInstance(context)
            val sdb = db.writableDatabase
            val date = getTodayDate()
            val nowMs = System.currentTimeMillis().toString()

            // Duplicate guard: check if this slot is already ACCEPTED
            val alreadyAccepted = sdb.rawQuery(
                "SELECT status, submission_id FROM hydration_hourly_slots WHERE slot_id = ?",
                arrayOf(slotId)
            ).use { c ->
                c.moveToFirst() && c.getString(0).equals("ACCEPTED", ignoreCase = true)
            }
            if (alreadyAccepted) {
                analysisJobs[slotId]?.let { existing ->
                    analysisJobs[slotId] = existing.copy(state = WaterAnalysisState.CONFIRMED, updatedAtMs = System.currentTimeMillis())
                }
                return@withContext Result.success(0)
            }

            val resolvedSubId = submissionId?.takeIf { it.isNotBlank() }
                ?: analysisJobs[slotId]?.submissionId?.takeIf { it.isNotBlank() }
                ?: "hyd_confirm_" + UUID.randomUUID().toString().substring(0, 10)

            val txId = "tx_hydration_$resolvedSubId"
            val audit = JSONObject().apply {
                put("evidence_id", resolvedSubId)
                put("slot_id", slotId)
                put("transaction_id", txId)
                put("event_id", txId)
                put("originating_device", "ANDROID_PHONE")
                put("source", if (manualOverride) "HYDRATION_USER_CONFIRMED_MANUAL" else "HYDRATION_AI_CONFIRMED")
                put("confirmed_glasses", safeGlasses)
                put("confirmed_ml", safeMl)
                put("container_type", containerType)
            }

            // Positive-only point credit (+1 pt)
            db.addScoreEvent(
                date = date,
                isDevMode = false,
                eventType = "HOURLY_WATER_INTAKE",
                description = "Water intake confirmed ($safeGlasses glass · $safeMl ml · $slotId)",
                points = 1,
                audit = audit
            )

            // Update submission row
            val existingJson = runCatching {
                sdb.rawQuery(
                    "SELECT gemma_response_json FROM hydration_submissions WHERE submission_id = ?",
                    arrayOf(resolvedSubId)
                ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
            val mergedJson = runCatching {
                if (!existingJson.isNullOrBlank()) JSONObject(existingJson) else JSONObject()
            }.getOrElse { JSONObject() }.apply {
                put("validation_status", "APPROVED")
                put("user_confirmed", true)
                put("manual_override", manualOverride)
                put("confirmed_glasses", safeGlasses)
                put("confirmed_ml", safeMl)
                put("container_type", containerType)
                put("analysis_state", WaterAnalysisState.CONFIRMED.name)
            }

            sdb.execSQL(
                "UPDATE hydration_submissions SET status = 'APPROVED', gemma_response_json = ?, points_awarded = 1, points_transaction_id = ?, upload_status = 'COMPLETED', updated_at = ? WHERE submission_id = ?",
                arrayOf(mergedJson.toString(), txId, nowMs, resolvedSubId)
            )

            // Mark primary slot ACCEPTED
            sdb.execSQL(
                "UPDATE hydration_hourly_slots SET status = 'ACCEPTED', points_awarded = 1, submission_id = ?, updated_at = ? WHERE slot_id = ?",
                arrayOf(resolvedSubId, nowMs, slotId)
            )

            // If user confirmed > 1 glass, mark up to (safeGlasses - 1) additional unfilled slots for today as ACCEPTED so today's X/15 glasses indicator stays accurate without duplicating points
            var glassesLogged = 1
            if (safeGlasses > 1) {
                val extraNeeded = safeGlasses - 1
                val extraSlotIds = mutableListOf<String>()
                sdb.rawQuery(
                    "SELECT slot_id FROM hydration_hourly_slots WHERE date = ? AND slot_id != ? AND status IN ('OPEN', 'UPCOMING', 'MISSED') ORDER BY hour ASC LIMIT ?",
                    arrayOf(date, slotId, extraNeeded.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        extraSlotIds.add(c.getString(0))
                    }
                }
                for (extraId in extraSlotIds) {
                    sdb.execSQL(
                        "UPDATE hydration_hourly_slots SET status = 'ACCEPTED', points_awarded = 0, submission_id = ?, updated_at = ? WHERE slot_id = ?",
                        arrayOf(resolvedSubId, nowMs, extraId)
                    )
                    glassesLogged++
                }
            }

            ProofNotificationHelper.notifyApproved(context, db, resolvedSubId, date, slotId, resolvedSubId, 1)
            clearDraft(context)
            runCatching {
                EvidencePipelineRepository.completePipelineAfterAi(
                    context = context,
                    submissionId = resolvedSubId,
                    finalQueueState = PersistentUploadQueueManager.States.COMPLETED,
                    pointsAwarded = 1,
                    pointsTxStatus = "CREDITED",
                    aiProvider = if (manualOverride) "User_Confirmed" else "Gemma_Vision_Confirmed",
                    aiScore = 1,
                    aiReason = "Confirmed $safeGlasses glass ($safeMl ml, $containerType)",
                    resultRef = txId
                )
            }

            val job = analysisJobs[slotId]
            if (job != null) {
                analysisJobs[slotId] = job.copy(
                    state = WaterAnalysisState.CONFIRMED,
                    statusText = "Confirmed: $safeGlasses glass ($safeMl ml) saved.",
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis()
                )
            }

            // Best-effort Firestore sync
            runCatching {
                val localFiles = listOfNotNull(
                    job?.beforePath?.let { File(it) }?.takeIf { it.exists() },
                    job?.afterPath?.let { File(it) }?.takeIf { it.exists() }
                )
                FirebaseFirestoreSyncEngine.uploadProofAndSync(
                    context = context,
                    submissionId = resolvedSubId,
                    evidenceId = resolvedSubId,
                    date = date,
                    taskCode = "HYDRATION",
                    validationStatus = "APPROVED",
                    pointsAwarded = 1,
                    category = "HYDRATION",
                    description = "Confirmed Hydration ($safeGlasses glass · $safeMl ml · $slotId)",
                    reviewedBy = if (manualOverride) "User_Confirmed" else "Gemma_Vision_Confirmed",
                    reasonNote = "Confirmed $safeGlasses glass ($safeMl ml, $containerType)",
                    localFiles = localFiles,
                    extraFields = JSONObject()
                        .put("slot_id", slotId)
                        .put("confirmed_glasses", safeGlasses)
                        .put("confirmed_ml", safeMl)
                        .put("container_type", containerType)
                )
            }

            Result.success(glassesLogged)
        } catch (e: Exception) {
            Log.e(TAG, "confirmHydrationSubmission error: ${e.message}", e)
            Result.failure(e)
        }
    }

    private const val PREFS_DRAFT = "strictrecords_hydration_draft"
    private const val KEY_DRAFT_SLOT_ID = "draft_slot_id"
    private const val KEY_DRAFT_BEFORE_PATH = "draft_before_path"
    private const val KEY_DRAFT_BEFORE_SHA256 = "draft_before_sha256"
    private const val KEY_DRAFT_BEFORE_TIME = "draft_before_time"
    private const val KEY_DRAFT_AFTER_PATH = "draft_after_path"
    private const val KEY_DRAFT_AFTER_SHA256 = "draft_after_sha256"
    private const val KEY_DRAFT_AFTER_TIME = "draft_after_time"

    fun saveDraftPhoto(
        context: Context,
        step: String,
        slotId: String,
        path: String,
        sha256: String,
        capturedAt: String
    ) {
        val prefs = context.getSharedPreferences(PREFS_DRAFT, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        val curSlotId = prefs.getString(KEY_DRAFT_SLOT_ID, null)
        if (curSlotId != null && curSlotId != slotId) {
            // New slot started, reset previous draft files and keys
            val oldBefore = prefs.getString(KEY_DRAFT_BEFORE_PATH, null)
            val oldAfter = prefs.getString(KEY_DRAFT_AFTER_PATH, null)
            if (oldBefore != null) try { File(oldBefore).delete() } catch (_: Exception) {}
            if (oldAfter != null) try { File(oldAfter).delete() } catch (_: Exception) {}
            edit.clear()
        }
        edit.putString(KEY_DRAFT_SLOT_ID, slotId)
        if (step.equals("BEFORE", ignoreCase = true)) {
            edit.putString(KEY_DRAFT_BEFORE_PATH, path)
            edit.putString(KEY_DRAFT_BEFORE_SHA256, sha256)
            edit.putString(KEY_DRAFT_BEFORE_TIME, capturedAt)
        } else {
            edit.putString(KEY_DRAFT_AFTER_PATH, path)
            edit.putString(KEY_DRAFT_AFTER_SHA256, sha256)
            edit.putString(KEY_DRAFT_AFTER_TIME, capturedAt)
        }
        edit.apply()
    }

    fun getDraft(context: Context): HydrationDraft {
        val prefs = context.getSharedPreferences(PREFS_DRAFT, Context.MODE_PRIVATE)
        val slotId = prefs.getString(KEY_DRAFT_SLOT_ID, null)
        val beforePath = prefs.getString(KEY_DRAFT_BEFORE_PATH, null)?.takeIf { File(it).exists() && File(it).length() > 0L }
        val beforeSha = prefs.getString(KEY_DRAFT_BEFORE_SHA256, null)
        val beforeTime = prefs.getString(KEY_DRAFT_BEFORE_TIME, null)
        val afterPath = prefs.getString(KEY_DRAFT_AFTER_PATH, null)?.takeIf { File(it).exists() && File(it).length() > 0L }
        val afterSha = prefs.getString(KEY_DRAFT_AFTER_SHA256, null)
        val afterTime = prefs.getString(KEY_DRAFT_AFTER_TIME, null)

        return HydrationDraft(
            slotId = slotId,
            beforePath = beforePath,
            beforeSha256 = beforeSha,
            beforeCapturedAt = beforeTime,
            afterPath = afterPath,
            afterSha256 = afterSha,
            afterCapturedAt = afterTime
        )
    }

    fun deleteDraftPhoto(context: Context, step: String) {
        val prefs = context.getSharedPreferences(PREFS_DRAFT, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        if (step.equals("BEFORE", ignoreCase = true)) {
            val path = prefs.getString(KEY_DRAFT_BEFORE_PATH, null)
            if (path != null) try { File(path).delete() } catch (_: Exception) {}
            edit.remove(KEY_DRAFT_BEFORE_PATH)
            edit.remove(KEY_DRAFT_BEFORE_SHA256)
            edit.remove(KEY_DRAFT_BEFORE_TIME)
        } else {
            val path = prefs.getString(KEY_DRAFT_AFTER_PATH, null)
            if (path != null) try { File(path).delete() } catch (_: Exception) {}
            edit.remove(KEY_DRAFT_AFTER_PATH)
            edit.remove(KEY_DRAFT_AFTER_SHA256)
            edit.remove(KEY_DRAFT_AFTER_TIME)
        }
        edit.apply()
    }

    fun clearDraft(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_DRAFT, Context.MODE_PRIVATE)
        val oldBefore = prefs.getString(KEY_DRAFT_BEFORE_PATH, null)
        val oldAfter = prefs.getString(KEY_DRAFT_AFTER_PATH, null)
        if (oldBefore != null) try { File(oldBefore).delete() } catch (_: Exception) {}
        if (oldAfter != null) try { File(oldAfter).delete() } catch (_: Exception) {}
        prefs.edit().clear().apply()
    }

    /**
     * Submits a short sampled Live Drinking Capture sequence (3-6 frames) for opaque bottles,
     * glasses, or 9 AM-3 PM verified places.
     * - Prevents duplicate submissions on the same hourly slot.
     * - Never assumes location alone = hydration.
     * - Never fabricates millilitres or calories.
     * - Retains offline queue entry on network failure and dispatches deduplicated notifications.
     */
    suspend fun submitLiveDrinkingAndValidate(
        context: Context,
        slotId: String,
        containerType: String,
        frameFiles: List<File>,
        frameHashes: List<String>,
        capturedAtIso: String,
        personDetected: Boolean,
        motionDetected: Boolean,
        locationContext: JSONObject? = null,
        onProgress: (String) -> Unit
    ): Result<GemmaHydrationDecision> = withContext(Dispatchers.IO) {
        var trackedSubmissionId = ""
        try {
            val validFiles = frameFiles.filter { it.exists() && it.length() > 0L }
            if (validFiles.size < 3) {
                return@withContext Result.failure(IllegalArgumentException("At least 3 distinct live capture frames are required."))
            }
            val computedHashes = validFiles.mapIndexed { idx, f ->
                frameHashes.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: computeSha256(f)
            }
            if (computedHashes.toSet().size < computedHashes.size) {
                return@withContext Result.failure(IllegalArgumentException("Duplicate sequence frames detected. Retake live drinking clip."))
            }

            val db = StrictRecordsLocalDb.getInstance(context)
            val sdb = db.writableDatabase
            val alreadyAccepted = sdb.rawQuery(
                "SELECT points_awarded FROM hydration_hourly_slots WHERE slot_id = ? LIMIT 1",
                arrayOf(slotId)
            ).use { c -> c.moveToFirst() && c.getInt(0) > 0 }
            if (alreadyAccepted) {
                return@withContext Result.failure(IllegalStateException("This hourly slot has already been completed and awarded a point."))
            }

            val submissionId = "hyd_live_" + UUID.randomUUID().toString().substring(0, 12)
            trackedSubmissionId = submissionId
            val date = getTodayDate()
            val hour = getCurrentHourIst()
            val nowMs = System.currentTimeMillis().toString()

            sdb.insertWithOnConflict(
                "hydration_submissions",
                null,
                ContentValues().apply {
                    put("submission_id", submissionId)
                    put("account_id", "user_lok")
                    put("slot_id", slotId)
                    put("date", date)
                    put("hour", hour)
                    put("before_photo_path", validFiles.first().absolutePath)
                    put("before_photo_sha256", computedHashes.first())
                    put("before_captured_at", capturedAtIso)
                    put("after_photo_path", validFiles.last().absolutePath)
                    put("after_photo_sha256", computedHashes.last())
                    put("after_captured_at", capturedAtIso)
                    put("status", HydrationValidationStatus.NEEDS_REVIEW.name)
                    put("gemma_response_json", "")
                    put("points_awarded", 0)
                    put("upload_status", "UPLOADING")
                    put("created_at", nowMs)
                    put("updated_at", nowMs)
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
            sdb.execSQL(
                "UPDATE hydration_hourly_slots SET status = 'PENDING_VALIDATION', submission_id = ?, updated_at = ? WHERE slot_id = ?",
                arrayOf(submissionId, nowMs, slotId)
            )
            runCatching {
                PersistentUploadQueueManager.enqueueSubmission(
                    context = context,
                    db = db,
                    submissionId = submissionId,
                    activityId = slotId,
                    taskType = "HYDRATION",
                    date = date,
                    category = "HYDRATION",
                    description = "Live Drinking Capture ($containerType, $slotId)",
                    fileBytes = validFiles.first().readBytes(),
                    fileName = validFiles.first().name,
                    existingFilePath = validFiles.first().absolutePath,
                    evidenceId = "ev_$submissionId",
                    allowDerivativePreview = true,
                    scheduleNow = false
                )
            }

            onProgress("Saved locally — ${validFiles.size} frames persisted ($submissionId).")
            val b64Arr = org.json.JSONArray()
            validFiles.take(5).forEach { f ->
                b64Arr.put(Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
            }
            val hashArr = org.json.JSONArray()
            computedHashes.take(5).forEach { hashArr.put(it) }

            val reg = db.getDeviceRegistration()
            val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
            val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
            val devToken = reg?.optString("device_token", "").orEmpty()

            val payload = JSONObject().apply {
                put("submission_id", submissionId)
                put("slot_id", slotId)
                put("account_id", "user_lok")
                put("date", date)
                put("hour", hour)
                put("container_type", containerType)
                put("clip_frames_base64", b64Arr)
                put("clip_frame_hashes", hashArr)
                put("captured_at", capturedAtIso)
                put("client_signals", JSONObject().apply {
                    put("person_detected", personDetected)
                    put("motion_toward_mouth", motionDetected)
                    put("frame_count", validFiles.size)
                })
                if (locationContext != null) {
                    put("location_context", locationContext)
                    put("enforce_after_4pm_location", true)
                } else {
                    put("enforce_after_4pm_location", false)
                }
            }

            var respJson: JSONObject? = null
            var uploadedOk = false
            var serverUnreachableReason: String? = null
            if (endpoint.isNotBlank()) {
                onProgress("Uploading — sending live drinking sequence to PC server…")
                try {
                    val conn = (URL("$endpoint/api/hydration/submit_live_drinking").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 15000
                        readTimeout = 35000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("X-Device-Id", devId)
                        if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                    }
                    conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val txt = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    conn.disconnect()
                    if (code in 200..299 && txt.isNotBlank()) {
                        uploadedOk = true
                        ProofNotificationHelper.notifyUploaded(context, submissionId, "Gemma")
                        onProgress("Server acknowledged — running AI analysis…")
                        respJson = JSONObject(txt)
                    } else if (txt.isNotBlank()) {
                        serverUnreachableReason = "PC server returned HTTP $code"
                        respJson = runCatching { JSONObject(txt) }.getOrNull()
                    } else {
                        serverUnreachableReason = "PC server returned HTTP $code with empty body"
                    }
                } catch (netEx: Exception) {
                    serverUnreachableReason = netEx.message ?: netEx.javaClass.simpleName
                    Log.w(TAG, "Live drinking upload/validation error: ${netEx.message}")
                }
            } else {
                serverUnreachableReason = "PC server endpoint not configured"
            }

            val liveLocMissing = locationContext != null &&
                (locationContext.optBoolean("gps_unavailable", false) ||
                    locationContext.optString("location_status").equals("UNAVAILABLE", ignoreCase = true) ||
                    locationContext.optString("location_status").equals("GPS_UNAVAILABLE", ignoreCase = true)) &&
                !locationContext.optBoolean("location_confirmed", false)

            if (liveLocMissing) {
                runCatching {
                    db.enqueueSyncEvent(
                        "HYDRATION_LIVE_DRINKING_LOCATION_REQUIRED",
                        JSONObject().apply {
                            put("submission_id", submissionId)
                            put("slot_id", slotId)
                            put("container_type", containerType)
                            put("captured_at", capturedAtIso)
                            put("frame_paths", org.json.JSONArray(validFiles.map { it.absolutePath }))
                            put("frame_hashes", hashArr)
                            put("location_context", locationContext)
                        },
                        context,
                        idempotencyKey = "evt_live_locreq_$submissionId"
                    )
                }
                sdb.execSQL(
                    "UPDATE hydration_submissions SET status = 'LOCATION_REQUIRED', location_status = 'UNAVAILABLE', upload_status = ?, points_awarded = 0, updated_at = ? WHERE submission_id = ?",
                    arrayOf(if (uploadedOk) "COMPLETED" else "SAVED_OFFLINE", System.currentTimeMillis().toString(), submissionId)
                )
                if (!uploadedOk) {
                    runCatching {
                        EvidenceProcessingManager.enqueueWorkManagerJob(context, submissionId, replaceExisting = false)
                    }
                }
                onProgress("Database saved — LOCATION_REQUIRED (GPS unavailable). Points processed — 0 pts.")
                return@withContext Result.success(
                    GemmaHydrationDecision(
                        submissionId = submissionId,
                        hourlySlotId = slotId,
                        validationStatus = HydrationValidationStatus.NEEDS_REVIEW,
                        waterVisible = personDetected,
                        glassEmpty = false,
                        sameGlassConsistency = "PENDING",
                        sequenceConsistency = "PENDING",
                        confidence = "LOW",
                        explanation = "LOCATION_REQUIRED: GPS Unavailable — live capture preserved without awarding points until location verification completes.",
                        pointsAwarded = 0,
                        estimatedMl = 0,
                        estimatedGlasses = 0
                    )
                )
            }

            if (respJson == null || !respJson.has("validation_status")) {
                if (respJson?.optBoolean("requires_location_confirmation", false) == true) {
                    val errTxt = respJson.optString("error", "Location confirmation required after 4:00 PM IST.")
                    return@withContext Result.failure(IllegalStateException(errTxt))
                }
                // Enqueue for durable offline sync — NEVER pretend PC server received it
                runCatching {
                    db.enqueueSyncEvent(
                        "HYDRATION_LIVE_DRINKING_PENDING",
                        JSONObject().apply {
                            put("submission_id", submissionId)
                            put("slot_id", slotId)
                            put("date", date)
                            put("hour", hour)
                            put("container_type", containerType)
                            put("captured_at", capturedAtIso)
                            put("frame_paths", org.json.JSONArray(validFiles.map { it.absolutePath }))
                            put("frame_hashes", hashArr)
                            if (locationContext != null) put("location_context", locationContext)
                        },
                        context,
                        idempotencyKey = "evt_live_pending_$submissionId"
                    )
                }
                onProgress("Waiting for PC server — ${serverUnreachableReason ?: "unreachable"}. Running on-device Gemma AI analysis…")
                runCatching {
                    EvidenceProcessingManager.enqueueWorkManagerJob(context, submissionId, replaceExisting = false)
                }
                val offlineJson = runCatching {
                    OnDeviceAiFallback.validateHydrationPhotosOffline(
                        context = context,
                        submissionId = submissionId,
                        slotId = slotId,
                        beforeFile = validFiles.first(),
                        afterFile = validFiles.last()
                    )
                }.getOrNull()

                val fallbackDecision = if (offlineJson != null) {
                    val parsed = GemmaHydrationDecision.fromJsonObject(offlineJson)
                    onProgress("AI analysis — on-device Gemma complete. Confirm water quantity to save.")
                    parsed.copy(
                        submissionId = submissionId,
                        hourlySlotId = slotId,
                        validationStatus = HydrationValidationStatus.NEEDS_REVIEW,
                        pointsAwarded = 0,
                        containerType = parsed.containerType.ifBlank { containerType },
                        analysisState = WaterAnalysisState.AWAITING_CONFIRMATION,
                        provider = "ON_DEVICE_GEMMA"
                    )
                } else {
                    onProgress("AI analysis — on-device Gemma unavailable; user quantity confirmation required.")
                    GemmaHydrationDecision(
                        submissionId = submissionId,
                        hourlySlotId = slotId,
                        validationStatus = HydrationValidationStatus.NEEDS_REVIEW,
                        waterVisible = personDetected,
                        glassEmpty = false,
                        sameGlassConsistency = "PENDING",
                        sequenceConsistency = "PENDING",
                        confidence = "LOW",
                        explanation = "Waiting for PC server (${serverUnreachableReason ?: "unreachable"}). Saved locally — confirm water quantity manually without inventing volume.",
                        pointsAwarded = 0,
                        isDrinkingWater = personDetected,
                        containerType = containerType,
                        estimatedMl = 0,
                        estimatedGlasses = 0,
                        analysisState = WaterAnalysisState.UNCLEAR_NEEDS_MANUAL,
                        provider = "ON_DEVICE_FALLBACK",
                        errorMessage = "PC server unreachable; confirm water quantity manually."
                    )
                }

                sdb.execSQL(
                    "UPDATE hydration_submissions SET status = 'NEEDS_REVIEW', gemma_response_json = ?, upload_status = 'SAVED_OFFLINE', points_awarded = 0, updated_at = ? WHERE submission_id = ?",
                    arrayOf(offlineJson?.toString().orEmpty(), System.currentTimeMillis().toString(), submissionId)
                )
                onProgress("Database saved — queued for PC server sync ($submissionId).")
                onProgress("Points processed — 0 pts (awaiting quantity confirmation).")
                ProofNotificationHelper.notifyRetryableFailure(context, submissionId)
                analysisJobs[slotId] = WaterAnalysisJob(
                    slotId = slotId,
                    submissionId = submissionId,
                    state = fallbackDecision.analysisState,
                    statusText = fallbackDecision.explanation,
                    decision = fallbackDecision,
                    updatedAtMs = System.currentTimeMillis(),
                    errorMessage = fallbackDecision.errorMessage
                )
                return@withContext Result.success(fallbackDecision)
            }

            onProgress("AI analysis — verdict received.")
            val rawStatus = respJson.optString("validation_status", "NEEDS_RETRY").uppercase(Locale.US)
            val mappedStatus = when (rawStatus) {
                "APPROVED" -> HydrationValidationStatus.APPROVED
                "REJECTED" -> HydrationValidationStatus.REJECTED
                else -> HydrationValidationStatus.NEEDS_REVIEW
            }
            val explanation = respJson.optString("explanation", "Live drinking sequence analyzed.")
            val newPts = respJson.optInt("new_points_credited", 0)

            if (mappedStatus == HydrationValidationStatus.APPROVED) {
                val txId = respJson.optString("points_transaction_id", "tx_hydration_$submissionId")
                if (newPts > 0) {
                    db.addScoreEvent(
                        date = date,
                        isDevMode = false,
                        eventType = "HOURLY_WATER_INTAKE",
                        description = "Live Drinking Capture verified by Gemma ($containerType, $slotId)",
                        points = 1,
                        audit = JSONObject().apply {
                            put("evidence_id", submissionId)
                            put("slot_id", slotId)
                            put("transaction_id", txId)
                            put("event_id", txId)
                            put("container_type", containerType)
                            put("source", "LIVE_DRINKING_CAPTURE")
                        }
                    )
                }
                sdb.execSQL(
                    "UPDATE hydration_submissions SET status = 'APPROVED', gemma_response_json = ?, points_awarded = 1, points_transaction_id = ?, upload_status = 'COMPLETED', updated_at = ? WHERE submission_id = ?",
                    arrayOf(respJson.toString(), txId, System.currentTimeMillis().toString(), submissionId)
                )
                sdb.execSQL(
                    "UPDATE hydration_hourly_slots SET status = 'ACCEPTED', points_awarded = 1, submission_id = ?, updated_at = ? WHERE slot_id = ?",
                    arrayOf(submissionId, System.currentTimeMillis().toString(), slotId)
                )
                onProgress("Database saved — live hydration approved ($submissionId).")
                ProofNotificationHelper.notifyApproved(context, db, submissionId, date, slotId, submissionId, 1)
                onProgress("Points processed — +1 point credited to verified score.")
            } else if (mappedStatus == HydrationValidationStatus.REJECTED) {
                sdb.execSQL(
                    "UPDATE hydration_submissions SET status = 'REJECTED', gemma_response_json = ?, points_awarded = 0, upload_status = 'COMPLETED', updated_at = ? WHERE submission_id = ?",
                    arrayOf(respJson.toString(), System.currentTimeMillis().toString(), submissionId)
                )
                sdb.execSQL(
                    "UPDATE hydration_hourly_slots SET status = 'REJECTED', points_awarded = 0, updated_at = ? WHERE slot_id = ?",
                    arrayOf(System.currentTimeMillis().toString(), slotId)
                )
                onProgress("Database saved — rejected ($submissionId).")
                ProofNotificationHelper.notifyRejected(context, submissionId, explanation)
                onProgress("Points processed — 0 pts (Rejected: $explanation).")
            } else {
                sdb.execSQL(
                    "UPDATE hydration_submissions SET status = 'NEEDS_REVIEW', gemma_response_json = ?, points_awarded = 0, upload_status = 'COMPLETED', updated_at = ? WHERE submission_id = ?",
                    arrayOf(respJson.toString(), System.currentTimeMillis().toString(), submissionId)
                )
                onProgress("Database saved — needs review ($submissionId).")
                ProofNotificationHelper.notifyManualReview(context, submissionId, explanation)
                onProgress("Points processed — 0 pts (Retry or review needed: $explanation).")
            }

            runCatching {
                FirebaseFirestoreSyncEngine.uploadProofAndSync(
                    context = context,
                    submissionId = submissionId,
                    evidenceId = submissionId,
                    date = date,
                    taskCode = "HYDRATION_LIVE",
                    validationStatus = mappedStatus.name,
                    pointsAwarded = if (mappedStatus == HydrationValidationStatus.APPROVED) 1 else 0,
                    category = "HYDRATION",
                    description = "Live Drinking Capture ($containerType, $slotId)",
                    reviewedBy = "Gemma_Vision",
                    reasonNote = explanation,
                    localFiles = validFiles.take(3),
                    extraFields = JSONObject().put("slot_id", slotId).put("container_type", containerType)
                )
            }

            val liveDecision = GemmaHydrationDecision(
                submissionId = submissionId,
                hourlySlotId = slotId,
                validationStatus = mappedStatus,
                waterVisible = respJson.optBoolean("person_visible", personDetected),
                glassEmpty = respJson.optBoolean("bottle_or_glass_brought_to_mouth", false),
                sameGlassConsistency = if (mappedStatus == HydrationValidationStatus.APPROVED) "HIGH" else "UNCERTAIN",
                sequenceConsistency = if (respJson.optBoolean("sequence_consistent", false)) "VALID" else "UNCERTAIN",
                confidence = respJson.optString("confidence", "MEDIUM"),
                explanation = explanation,
                pointsAwarded = if (mappedStatus == HydrationValidationStatus.APPROVED) 1 else 0,
                isDrinkingWater = respJson.optBoolean("person_visible", personDetected),
                containerType = containerType,
                estimatedGlasses = if (mappedStatus == HydrationValidationStatus.APPROVED) 1 else 0,
                analysisState = when (mappedStatus) {
                    HydrationValidationStatus.APPROVED -> WaterAnalysisState.CONFIRMED
                    HydrationValidationStatus.REJECTED -> WaterAnalysisState.FAILED
                    else -> WaterAnalysisState.AWAITING_CONFIRMATION
                },
                provider = "Gemma_Vision",
                errorMessage = if (mappedStatus == HydrationValidationStatus.NEEDS_REVIEW) explanation else ""
            )
            analysisJobs[slotId] = WaterAnalysisJob(
                slotId = slotId,
                submissionId = submissionId,
                state = liveDecision.analysisState,
                statusText = explanation.ifBlank { "Live drinking analysis complete." },
                decision = liveDecision,
                updatedAtMs = System.currentTimeMillis(),
                errorMessage = liveDecision.errorMessage
            )
            runCatching {
                if (uploadedOk) {
                    EvidencePipelineRepository.recordServerAcknowledgement(
                        context = context,
                        submissionId = submissionId,
                        ackString = "hydration_live:$submissionId",
                        ackIso = db.nowIso(),
                        ackMs = System.currentTimeMillis()
                    )
                    EvidencePipelineRepository.queueAiAnalysisIfAcknowledged(context, submissionId, "Gemma_Vision")
                }
                val finalQueueState = when (mappedStatus) {
                    HydrationValidationStatus.APPROVED -> PersistentUploadQueueManager.States.COMPLETED
                    HydrationValidationStatus.REJECTED -> PersistentUploadQueueManager.States.REJECTED
                    else -> PersistentUploadQueueManager.States.MANUAL_REVIEW
                }
                EvidencePipelineRepository.completePipelineAfterAi(
                    context = context,
                    submissionId = submissionId,
                    finalQueueState = finalQueueState,
                    pointsAwarded = if (mappedStatus == HydrationValidationStatus.APPROVED) 1 else 0,
                    pointsTxStatus = if (mappedStatus == HydrationValidationStatus.APPROVED) "CREDITED" else "ZERO_POINTS_COMMITTED",
                    aiProvider = "Gemma_Vision",
                    aiScore = null,
                    aiReason = explanation,
                    resultRef = "hydration_live:$submissionId"
                )
            }
            return@withContext Result.success(liveDecision)
        } catch (e: Exception) {
            Log.e(TAG, "submitLiveDrinkingAndValidate error: ${e.message}", e)
            if (trackedSubmissionId.isNotBlank()) {
                runCatching { ProofNotificationHelper.notifyRetryableFailure(context, trackedSubmissionId) }
            }
            return@withContext Result.failure(e)
        }
    }

    /**
     * Background worker dispatch for Stage 5-7 of an acknowledged Hydration submission.
     */
    internal fun reconcileQueuedSubmission(
        context: Context,
        record: PersistentUploadQueueManager.QueuedUploadRecord,
        job: AiAnalysisJobRecord
    ) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val existingRow = runCatching {
            db.readableDatabase.rawQuery(
                "SELECT status, points_awarded, gemma_response_json FROM hydration_submissions WHERE submission_id = ? LIMIT 1",
                arrayOf(record.submissionId)
            ).use { c ->
                if (c.moveToFirst()) Triple(c.getString(0).orEmpty(), c.getInt(1), c.getString(2).orEmpty()) else null
            }
        }.getOrNull()
        val finalState = when (existingRow?.first?.uppercase(Locale.US)) {
            "APPROVED" -> PersistentUploadQueueManager.States.COMPLETED
            "REJECTED" -> PersistentUploadQueueManager.States.REJECTED
            else -> PersistentUploadQueueManager.States.MANUAL_REVIEW
        }
        EvidencePipelineRepository.completePipelineAfterAi(
            context = app,
            submissionId = record.submissionId,
            finalQueueState = finalState,
            pointsAwarded = existingRow?.second ?: 0,
            pointsTxStatus = if ((existingRow?.second ?: 0) > 0) "CREDITED" else "PENDING",
            aiProvider = job.modelProvider,
            aiScore = null,
            aiReason = "Hydration evidence synchronized",
            resultRef = "hydration:${record.submissionId}"
        )
    }
}
