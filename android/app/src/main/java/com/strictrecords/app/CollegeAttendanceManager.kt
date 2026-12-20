@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors

object CollegeAttendanceManager {

    private val io = Executors.newSingleThreadExecutor()
    private const val DEADLINE_HOUR = 18 // 6:00 PM Asia/Kolkata
    private const val TZ_KOLKATA = "Asia/Kolkata"

    data class DeadlineInfo(
        val date: String,
        val isExpired: Boolean,
        val secondsRemaining: Long,
        val formattedRemaining: String
    )

    data class SlotCalculation(
        val slots: List<String>,
        val slotCount: Int,
        val points: Int
    )

    fun calculateSlots(startHhmm: String, endHhmm: String): SlotCalculation {
        return try {
            if (!startHhmm.matches(Regex("^(?:[01]\\d|2[0-3]):[0-5]\\d$")) ||
                !endHhmm.matches(Regex("^(?:[01]\\d|2[0-3]):[0-5]\\d$"))) {
                return SlotCalculation(emptyList(), 0, 0)
            }
            val sParts = startHhmm.split(":").map { it.toInt() }
            val eParts = endHhmm.split(":").map { it.toInt() }

            val startMin = sParts[0] * 60 + sParts[1]
            val endMin = eParts[0] * 60 + eParts[1]

            if (endMin <= startMin) return SlotCalculation(emptyList(), 0, 0)

            val firstHour = sParts[0]
            val lastHour = if (eParts[1] > 0) eParts[0] else eParts[0] - 1

            val eligible = mutableListOf<String>()
            for (h in firstHour..lastHour) {
                val slotStart = h * 60
                val slotEnd = (h + 1) * 60

                val overlapStart = maxOf(startMin, slotStart)
                val overlapEnd = minOf(endMin, slotEnd)
                val overlap = maxOf(0, overlapEnd - overlapStart)

                if (overlap >= 15) { // at least 15 min covered
                    eligible.add(String.format(Locale.US, "%02d:00-%02d:00", h, h + 1))
                }
            }
            SlotCalculation(eligible, eligible.size, eligible.size * 8)
        } catch (_: Exception) {
            SlotCalculation(emptyList(), 0, 0)
        }
    }

    fun getDeadlineInfo(dateStr: String): DeadlineInfo {
        val tz = TimeZone.getTimeZone(TZ_KOLKATA)
        val now = Calendar.getInstance(tz)
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }
        val attDate = runCatching { sdf.parse(dateStr) }.getOrNull() ?: Date()

        val deadline = Calendar.getInstance(tz).apply {
            time = attDate
            set(Calendar.HOUR_OF_DAY, DEADLINE_HOUR)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
        }

        val diffMs = deadline.timeInMillis - now.timeInMillis
        val sec = maxOf(0L, diffMs / 1000L)
        val expired = diffMs <= 0

        val h = sec / 3600
        val m = (sec % 3600) / 60
        val fmt = if (expired) "DEADLINE EXPIRED" else String.format(Locale.US, "%dh %dm remaining", h, m)

        return DeadlineInfo(dateStr, expired, sec, fmt)
    }

    fun compressImage(context: Context, uri: Uri): ByteArray? {
        return try {
            val stream: InputStream? = context.contentResolver.openInputStream(uri)
            val raw = stream?.readBytes() ?: return null
            stream.close()

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)

            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) { sample *= 2 }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, decodeOpts) ?: return raw

            val out = ByteArrayOutputStream()
            var quality = 85
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
            while (out.size() > 350 * 1024 && quality > 40) {
                out.reset()
                quality -= 15
                bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
            }
            bmp.recycle()
            out.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    fun submitClaim(
        context: Context,
        attendanceDate: String,
        attendanceMode: String,
        startTimeHhmm: String,
        endTimeHhmm: String,
        p1Bytes: ByteArray,
        p2Bytes: ByteArray,
        annBytes: ByteArray?,
        announcementText: String = "",
        bookingId: String? = null,
        isRetrospective: Boolean = false,
        retrospectiveReason: String? = null,
        placeId: String = "",
        placeName: String = "",
        placeCategory: String = "COLLEGE",
        evidenceCaptureMode: String = if (isRetrospective) "RETROSPECTIVE_SUBMITTED" else "LIVE_CAPTURED",
        capturePhotoMetadata: List<JSONObject> = emptyList(),
        onComplete: (Boolean, String, JSONObject?) -> Unit
    ) {
        io.execute {
            try {
                val p1B64 = Base64.encodeToString(p1Bytes, Base64.NO_WRAP)
                val p2B64 = Base64.encodeToString(p2Bytes, Base64.NO_WRAP)
                val annB64 = annBytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

                val devId = StrictRecordsLocalDb.getInstance(context.applicationContext).getDeviceId()
                fun gpsForPhoto(index: Int): JSONObject? {
                    val fix = capturePhotoMetadata.getOrNull(index)?.optJSONObject("fix")
                    if (fix == null || fix.isNull("latitude") || fix.isNull("longitude")) return null
                    return JSONObject().apply {
                        put("latitude", fix.optDouble("latitude"))
                        put("longitude", fix.optDouble("longitude"))
                        if (!fix.isNull("accuracy_meters")) put("accuracy_meters", fix.optDouble("accuracy_meters"))
                        put("provider", fix.optString("provider", "android"))
                        put("captured_at_utc", fix.optString("captured_at_utc", ""))
                        if (fix.has("captured_at_ms")) put("fix_timestamp_ms", fix.optLong("captured_at_ms"))
                    }
                }

                fun captureTimestamp(index: Int): String {
                    val capturedAtMs = capturePhotoMetadata.getOrNull(index)?.optLong("captured_at_ms", 0L) ?: 0L
                    if (capturedAtMs <= 0L || evidenceCaptureMode != "LIVE_CAPTURED") return ""
                    val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
                        timeZone = TimeZone.getTimeZone(TZ_KOLKATA)
                    }
                    return formatter.format(Date(capturedAtMs))
                }

                val payload = JSONObject().apply {
                    put("attendance_date", attendanceDate)
                    put("attendance_mode", attendanceMode)
                    put("claimed_start", "${attendanceDate}T${startTimeHhmm}:00+05:30")
                    put("claimed_end", "${attendanceDate}T${endTimeHhmm}:00+05:30")
                    if (!bookingId.isNullOrBlank()) put("booking_id", bookingId)
                    put("is_retrospective", isRetrospective)
                    if (!retrospectiveReason.isNullOrBlank()) put("retrospective_reason", retrospectiveReason)
                    if (placeId.isNotBlank()) put("place_id", placeId)
                    if (placeName.isNotBlank()) put("place_name", placeName)
                    put("place_category", placeCategory)
                    put("evidence_capture_mode", evidenceCaptureMode)
                    put("require_registered_place", true)
                    put("gps_available", gpsForPhoto(0) != null && gpsForPhoto(1) != null)

                    put("photo_1", JSONObject().apply {
                        put("filename", "location_photo_1.jpg")
                        put("data_base64", p1B64)
                        put("capture_timestamp", captureTimestamp(0))
                        put("device_id", devId)
                        capturePhotoMetadata.getOrNull(0)?.optString("sha256")?.takeIf { it.isNotBlank() }?.let { put("client_sha256", it) }
                        val photoGps = gpsForPhoto(0)
                        if (photoGps != null) {
                            put("gps", photoGps)
                        } else {
                            put("gps_available", false)
                        }
                    })

                    put("photo_2", JSONObject().apply {
                        put("filename", "location_photo_2.jpg")
                        put("data_base64", p2B64)
                        put("capture_timestamp", captureTimestamp(1))
                        put("device_id", devId)
                        capturePhotoMetadata.getOrNull(1)?.optString("sha256")?.takeIf { it.isNotBlank() }?.let { put("client_sha256", it) }
                        val photoGps = gpsForPhoto(1)
                        if (photoGps != null) {
                            put("gps", photoGps)
                        } else {
                            put("gps_available", false)
                        }
                    })

                    if (!annB64.isNullOrBlank()) {
                        put("announcement", JSONObject().apply {
                            put("filename", "announcement_email.png")
                            put("data_base64", annB64)
                            if (announcementText.isNotBlank()) put("text", announcementText.take(20_000))
                        })
                    }
                }

                try {
                    val res = PrebookingClient.request(context.applicationContext, "/api/prebooking/college/claim", payload)
                    val success = res.optBoolean("success", true)
                    val decision = res.optString("gemma_decision", "AWAITING_GEMMA_VALIDATION")
                    val points = res.optInt("points_awarded", 0)

                    val msg = if (success) {
                        val note = if (decision == "LOCATION_REQUIRED") " · Location required before awarding points" else ""
                        "Claim submitted! Decision: $decision · Points: +$points$note"
                    } else {
                        res.optString("error", "Claim failed")
                    }
                    onComplete(success, msg, res)
                } catch (e: IllegalArgumentException) {
                    // Explicit 4xx server validation rejection — do not mask as offline save
                    onComplete(false, e.message ?: "Attendance claim rejected by server", null)
                } catch (_: Exception) {
                    // Offline-first persistence: preserve images & real location metadata cleanly for auto-sync
                    val app = context.applicationContext
                    val dir = java.io.File(app.filesDir, "college_claims").apply { mkdirs() }
                    val offId = "col_off_${UUID.randomUUID().toString().replace("-", "").take(14)}"
                    val outFile = java.io.File(dir, "$offId.json")
                    outFile.writeText(payload.toString(), Charsets.UTF_8)
                    val db = StrictRecordsLocalDb.getInstance(app)
                    db.enqueueSyncEvent(
                        "COLLEGE_ATTENDANCE_CLAIM_PENDING",
                        JSONObject().apply {
                            put("claim_offline_id", offId)
                            put("attendance_date", attendanceDate)
                            put("attendance_mode", attendanceMode)
                            put("place_id", placeId)
                            put("place_name", placeName)
                            put("place_category", placeCategory)
                            put("evidence_capture_mode", evidenceCaptureMode)
                            put("gps_available", gpsForPhoto(0) != null && gpsForPhoto(1) != null)
                            put("payload_path", outFile.absolutePath)
                        },
                        app,
                        idempotencyKey = "evt_col_off_$offId"
                    )
                    val offlineRes = JSONObject().apply {
                        put("success", true)
                        put("claim_id", offId)
                        put("gemma_decision", "SAVED_OFFLINE")
                        put("upload_status", "AWAITING_SYNC")
                        put("points_awarded", 0)
                        put("place_id", placeId)
                        put("place_name", placeName)
                        put("evidence_capture_mode", evidenceCaptureMode)
                    }
                    onComplete(
                        true,
                        "SAVED OFFLINE — AWAITING SYNC ($placeName). Evidence preserved with 0 points until backend evaluation.",
                        offlineRes
                    )
                }
            } catch (e: Exception) {
                onComplete(false, e.message ?: "Failed to prepare attendance claim", null)
            }
        }
    }

    fun fetchClaims(context: Context, onComplete: (List<JSONObject>) -> Unit) {
        io.execute {
            try {
                val res = PrebookingClient.request(context.applicationContext, "/api/prebooking/college/claims")
                val arr = res.optJSONArray("claims") ?: JSONArray()
                val list = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                onComplete(list)
            } catch (_: Exception) {
                onComplete(emptyList())
            }
        }
    }

    fun startCollegeSessionRemote(
        context: Context,
        session: CollegeAttendanceSession,
        checkpoint: CollegeAttendanceCheckpoint,
        onComplete: ((Boolean, JSONObject?) -> Unit)? = null
    ) {
        val app = context.applicationContext
        io.execute {
            val payload = JSONObject().apply {
                put("session_id", session.sessionId)
                put("attendance_date", session.attendanceDate)
                put("place_id", session.placeId)
                put("place_name", session.placeName)
                put("started_at_ms", session.startedAtMs)
                put("status", session.status)
                put("gps_state", session.gpsState)
                put("timezone_id", session.timezoneId)
                put("checkpoint_id", checkpoint.checkpointId)
                put("checkpoint_index", checkpoint.checkpointIndex)
                put("window_start_ms", checkpoint.windowStartMs)
                put("due_at_ms", checkpoint.dueAtMs)
            }
            try {
                val res = PrebookingClient.request(app, "/api/prebooking/college/session/start", payload)
                val syncedAt = System.currentTimeMillis()
                StrictRecordsLocalDb.getInstance(app).markCollegeSessionAndCheckpointsSynced(
                    sessionId = session.sessionId,
                    checkpointIds = listOf(checkpoint.checkpointId),
                    syncedAtMs = syncedAt
                )
                onComplete?.invoke(res.optBoolean("success", true), res)
            } catch (_: Exception) {
                runCatching {
                    StrictRecordsLocalDb.getInstance(app).enqueueSyncEvent(
                        "COLLEGE_SESSION_START_PENDING",
                        payload,
                        app,
                        idempotencyKey = "col_ses_start_${session.sessionId}"
                    )
                }
                onComplete?.invoke(false, null)
            }
        }
    }

    fun updateCollegeSessionGpsStateRemote(
        context: Context,
        session: CollegeAttendanceSession,
        reason: String = "",
        onComplete: ((Boolean, JSONObject?) -> Unit)? = null
    ) {
        val app = context.applicationContext
        io.execute {
            val payload = JSONObject().apply {
                put("session_id", session.sessionId)
                put("attendance_date", session.attendanceDate)
                put("status", session.status)
                put("gps_state", session.gpsState)
                put("pause_started_at_ms", session.pauseStartedAtMs ?: JSONObject.NULL)
                put("total_paused_ms", session.totalPausedMs)
                put("next_checkpoint_due_ms", session.nextCheckpointDueMs)
                if (reason.isNotBlank()) put("reason", reason)
                put("updated_at_ms", session.updatedAtMs)
            }
            try {
                val res = PrebookingClient.request(app, "/api/prebooking/college/session/gps-state", payload)
                StrictRecordsLocalDb.getInstance(app).markCollegeSessionAndCheckpointsSynced(
                    sessionId = session.sessionId,
                    syncedAtMs = System.currentTimeMillis()
                )
                onComplete?.invoke(res.optBoolean("success", true), res)
            } catch (_: Exception) {
                runCatching {
                    StrictRecordsLocalDb.getInstance(app).enqueueSyncEvent(
                        "COLLEGE_SESSION_GPS_STATE_PENDING",
                        payload,
                        app,
                        idempotencyKey = "col_ses_gps_${session.sessionId}_${session.updatedAtMs}"
                    )
                }
                onComplete?.invoke(false, null)
            }
        }
    }

    fun completeCollegeCheckpointRemote(
        context: Context,
        session: CollegeAttendanceSession,
        completedCheckpoint: CollegeAttendanceCheckpoint,
        nextCheckpoint: CollegeAttendanceCheckpoint? = null,
        onComplete: ((Boolean, JSONObject?) -> Unit)? = null
    ) {
        val app = context.applicationContext
        io.execute {
            val payload = JSONObject().apply {
                put("session_id", session.sessionId)
                put("checkpoint_id", completedCheckpoint.checkpointId)
                put("checkpoint_index", completedCheckpoint.checkpointIndex)
                put("status", completedCheckpoint.status)
                put("evidence_id", completedCheckpoint.evidenceId)
                put("submitted_at_ms", completedCheckpoint.submittedAtMs ?: System.currentTimeMillis())
                put("closed_at_ms", completedCheckpoint.closedAtMs ?: System.currentTimeMillis())
                put("points_awarded", maxOf(0, completedCheckpoint.pointsAwarded))
                if (nextCheckpoint != null) {
                    put("next_checkpoint_id", nextCheckpoint.checkpointId)
                    put("next_checkpoint_index", nextCheckpoint.checkpointIndex)
                    put("next_window_start_ms", nextCheckpoint.windowStartMs)
                    put("next_due_at_ms", nextCheckpoint.dueAtMs)
                }
            }
            try {
                val res = PrebookingClient.request(app, "/api/prebooking/college/checkpoint/complete", payload)
                val syncedIds = listOfNotNull(completedCheckpoint.checkpointId, nextCheckpoint?.checkpointId)
                StrictRecordsLocalDb.getInstance(app).markCollegeSessionAndCheckpointsSynced(
                    sessionId = session.sessionId,
                    checkpointIds = syncedIds,
                    syncedAtMs = System.currentTimeMillis()
                )
                onComplete?.invoke(res.optBoolean("success", true), res)
            } catch (_: Exception) {
                runCatching {
                    StrictRecordsLocalDb.getInstance(app).enqueueSyncEvent(
                        "COLLEGE_CHECKPOINT_COMPLETE_PENDING",
                        payload,
                        app,
                        idempotencyKey = "col_chk_${completedCheckpoint.checkpointId}"
                    )
                }
                onComplete?.invoke(false, null)
            }
        }
    }

    fun endCollegeSessionRemote(
        context: Context,
        session: CollegeAttendanceSession,
        onComplete: ((Boolean, JSONObject?) -> Unit)? = null
    ) {
        val app = context.applicationContext
        io.execute {
            val payload = JSONObject().apply {
                put("session_id", session.sessionId)
                put("attendance_date", session.attendanceDate)
                put("status", session.status)
                put("ended_at_ms", session.endedAtMs ?: System.currentTimeMillis())
            }
            try {
                val res = PrebookingClient.request(app, "/api/prebooking/college/session/end", payload)
                StrictRecordsLocalDb.getInstance(app).markCollegeSessionAndCheckpointsSynced(
                    sessionId = session.sessionId,
                    syncedAtMs = System.currentTimeMillis()
                )
                onComplete?.invoke(res.optBoolean("success", true), res)
            } catch (_: Exception) {
                runCatching {
                    StrictRecordsLocalDb.getInstance(app).enqueueSyncEvent(
                        "COLLEGE_SESSION_END_PENDING",
                        payload,
                        app,
                        idempotencyKey = "col_ses_end_${session.sessionId}"
                    )
                }
                onComplete?.invoke(false, null)
            }
        }
    }

    fun fetchCollegeSessionStatusRemote(
        context: Context,
        attendanceDate: String = "",
        onComplete: ((Boolean, JSONObject?) -> Unit)? = null
    ) {
        val app = context.applicationContext
        io.execute {
            try {
                val query = if (attendanceDate.isNotBlank()) {
                    "?attendance_date=${java.net.URLEncoder.encode(attendanceDate, "UTF-8")}"
                } else {
                    ""
                }
                val res = PrebookingClient.request(app, "/api/prebooking/college/session/status$query", null)
                val remoteSession = res.optJSONObject("session")
                if (remoteSession != null) {
                    val sid = remoteSession.optString("session_id", "").trim()
                    if (sid.isNotBlank()) {
                        val db = StrictRecordsLocalDb.getInstance(app)
                        val syncedAt = System.currentTimeMillis()
                        val syncedCpIds = mutableListOf<String>()
                        val cps = res.optJSONArray("checkpoints") ?: JSONArray()
                        for (i in 0 until cps.length()) {
                            val c = cps.optJSONObject(i) ?: continue
                            val cpId = c.optString("checkpoint_id", "").trim()
                            if (cpId.isBlank()) continue
                            syncedCpIds.add(cpId)
                            val localCp = db.getCollegeCheckpointById(cpId)
                            val remoteStatus = c.optString("status", "")
                            if (localCp != null && remoteStatus in setOf("APPROVED", "REJECTED")) {
                                val pts = if (remoteStatus == "APPROVED") maxOf(0, c.optInt("points_awarded", 0)) else 0
                                db.upsertCollegeAttendanceCheckpoint(
                                    localCp.copy(
                                        status = remoteStatus,
                                        pointsAwarded = pts,
                                        lastSyncedAtMs = syncedAt,
                                        updatedAtMs = syncedAt
                                    )
                                )
                            }
                        }
                        db.markCollegeSessionAndCheckpointsSynced(sid, syncedCpIds, syncedAt)
                    }
                }
                onComplete?.invoke(res.optBoolean("success", true), res)
            } catch (_: Exception) {
                onComplete?.invoke(false, null)
            }
        }
    }

    private fun resolveDeviceGps(context: Context): JSONObject? {
        return try {
            val hasFine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val hasCoarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (!hasFine && !hasCoarse) return null

            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val providers = listOfNotNull(
                if (hasFine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER else null,
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) LocationManager.NETWORK_PROVIDER else null
            )
            val nowMs = System.currentTimeMillis()
            var best: Location? = null
            for (prov in providers) {
                val loc = runCatching { lm.getLastKnownLocation(prov) }.getOrNull() ?: continue
                val ageMs = nowMs - loc.time
                if (ageMs < 0L || ageMs > VerifiedPlacesManager.MAX_FIX_AGE_MS || !loc.hasAccuracy()) continue
                if (best == null || loc.accuracy < best.accuracy) {
                    best = loc
                }
            }
            best?.let { loc ->
                JSONObject().apply {
                    put("latitude", loc.latitude)
                    put("longitude", loc.longitude)
                    put("accuracy", loc.accuracy.toDouble())
                    put("provider", loc.provider ?: "location_manager")
                    put("captured_at_ms", loc.time)
                    put("captured_at_utc", VerifiedPlacesManager.formatUtcNowIso())
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
