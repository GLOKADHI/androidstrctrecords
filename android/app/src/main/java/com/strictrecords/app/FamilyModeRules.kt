@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure domain logic for Family Mode state machine, hourly slot classification,
 * countdown calculations, and interruption handling.
 */
object FamilyModeRules {

    const val STATUS_NOT_SCHEDULED = "NOT_SCHEDULED"
    const val STATUS_SCHEDULED = "SCHEDULED"
    const val STATUS_PREPARING = "PREPARING"
    const val STATUS_MICROPHONE_PRIVACY_PENDING = "MICROPHONE_PRIVACY_PENDING"
    const val STATUS_CONNECTION_CHECK_PENDING = "CONNECTION_CHECK_PENDING"
    const val STATUS_ACTIVE = "ACTIVE"
    const val STATUS_COMPLETED = "COMPLETED"
    const val STATUS_INTERRUPTED_PC_ACTIVITY = "INTERRUPTED_PC_ACTIVITY"
    const val STATUS_INTERRUPTED_CONNECTION_LOST = "INTERRUPTED_CONNECTION_LOST"
    const val STATUS_FAMILY_TIME_UNVERIFIED = "FAMILY_TIME_UNVERIFIED"
    const val STATUS_CANCELLED = "CANCELLED"
    const val STATUS_EXPIRED = "EXPIRED"

    const val MIC_DISABLED = "MICROPHONE_PRIVACY_DISABLED"
    const val MIC_ENABLED = "MICROPHONE_PRIVACY_ENABLED"
    const val MIC_UNVERIFIED = "MICROPHONE_STATUS_UNVERIFIED"
    const val MIC_UNSUPPORTED = "MICROPHONE_TOGGLE_UNSUPPORTED"

    data class Session(
        val sessionId: String,
        val accountId: String,
        val date: String,
        val startTimeIso: String,
        val endTimeIso: String,
        val startMs: Long,
        val endMs: Long,
        val durationMinutes: Int,
        val description: String,
        val microphoneRequirement: String,
        val microphoneStatus: String,
        val pcDeviceId: String,
        val pcDeviceName: String,
        val pcMonitoringEnabled: Boolean,
        val status: String,
        val interruptionJson: String,
        val affectedSlotsJson: String,
        val policyVersion: Int
    )

    data class InterruptionEvent(
        val interruptionId: String,
        val timestamp: String,
        val processName: String,
        val windowTitle: String,
        val pid: Int,
        val idleSeconds: Double,
        val pcDeviceId: String,
        val pcDeviceName: String,
        val reason: String
    )

    data class SlotClassification(
        val slotCode: String,
        val activityId: String,
        val date: String,
        val slotStartMs: Long,
        val slotEndMs: Long,
        val classification: String // FAMILY_TIME, FAMILY_TIME_INTERRUPTED, RESTORED
    )

    fun parseSession(json: JSONObject): Session? {
        val id = json.optString("session_id").takeIf { it.isNotBlank() } ?: return null
        return Session(
            sessionId = id,
            accountId = json.optString("account_id", "user_lok"),
            date = json.optString("date"),
            startTimeIso = json.optString("start_time"),
            endTimeIso = json.optString("end_time"),
            startMs = json.optLong("start_ms", 0L),
            endMs = json.optLong("end_ms", 0L),
            durationMinutes = json.optInt("duration_minutes", 0),
            description = json.optString("description", ""),
            microphoneRequirement = json.optString("microphone_requirement", "REQUIRED"),
            microphoneStatus = json.optString("microphone_status", MIC_UNVERIFIED),
            pcDeviceId = json.optString("pc_device_id", ""),
            pcDeviceName = json.optString("pc_device_name", ""),
            pcMonitoringEnabled = json.optInt("pc_monitoring_enabled", 1) == 1,
            status = json.optString("status", STATUS_NOT_SCHEDULED),
            interruptionJson = json.optString("interruption_json", "{}"),
            affectedSlotsJson = json.optString("affected_slots_json", "[]"),
            policyVersion = json.optInt("policy_version", 1)
        )
    }

    fun parseInterruption(session: Session): InterruptionEvent? {
        if (session.status != STATUS_INTERRUPTED_PC_ACTIVITY &&
            session.status != STATUS_INTERRUPTED_CONNECTION_LOST) return null
        val obj = try { JSONObject(session.interruptionJson) } catch (e: Exception) { return null }
        return InterruptionEvent(
            interruptionId = obj.optString("interruption_id"),
            timestamp = obj.optString("timestamp"),
            processName = obj.optString("process_name"),
            windowTitle = obj.optString("window_title"),
            pid = obj.optInt("pid", 0),
            idleSeconds = obj.optDouble("idle_seconds", 0.0),
            pcDeviceId = obj.optString("pc_device_id"),
            pcDeviceName = obj.optString("pc_device_name"),
            reason = obj.optString("reason")
        )
    }

    fun parseAffectedSlots(session: Session): List<SlotClassification> {
        val array = try { JSONArray(session.affectedSlotsJson) } catch (e: Exception) { return emptyList() }
        val result = mutableListOf<SlotClassification>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            result.add(
                SlotClassification(
                    slotCode = item.optString("slot_code"),
                    activityId = item.optString("activity_id"),
                    date = item.optString("date"),
                    slotStartMs = item.optLong("slot_start_ms"),
                    slotEndMs = item.optLong("slot_end_ms"),
                    classification = item.optString("classification", "FAMILY_TIME")
                )
            )
        }
        return result
    }

    fun isActive(session: Session?, nowMs: Long): Boolean {
        if (session == null) return false
        return session.status == STATUS_ACTIVE && nowMs >= session.startMs && nowMs < session.endMs
    }

    fun remainingMs(session: Session, nowMs: Long): Long {
        if (session.status != STATUS_ACTIVE) return 0L
        return (session.endMs - nowMs).coerceAtLeast(0L)
    }

    fun progress(session: Session, nowMs: Long): Float {
        val total = (session.endMs - session.startMs).toFloat()
        if (total <= 0f) return 1f
        val elapsed = (nowMs - session.startMs).toFloat()
        return (elapsed / total).coerceIn(0f, 1f)
    }

    fun formatRemaining(remainingMs: Long): String {
        val totalSeconds = remainingMs / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
        }
    }

    fun formatDurationSubtitle(durationMinutes: Int): String {
        val hours = durationMinutes / 60
        val minutes = durationMinutes % 60
        return when {
            hours > 0 && minutes > 0 -> "of ${hours}h ${minutes}m"
            hours > 0 -> "of ${hours} hr"
            else -> "of $minutes min"
        }
    }

    fun formatClockTime(nowMs: Long, timeZone: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")): String {
        val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
        sdf.timeZone = timeZone
        return sdf.format(Date(nowMs)).uppercase(Locale.getDefault())
    }

    fun formatDate(nowMs: Long, timeZone: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")): String {
        val sdf = SimpleDateFormat("EEEE, MMM d", Locale.getDefault())
        sdf.timeZone = timeZone
        return sdf.format(Date(nowMs))
    }

    fun formatIso(nowMs: Long, timeZone: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        sdf.timeZone = timeZone
        return sdf.format(Date(nowMs))
    }

    /**
     * Reconciles affected hourly slots when an early interruption occurs at interruptMs.
     * Rule:
     * - Slots ending before or at interruptMs retain FAMILY_TIME.
     * - The currently active slot overlapping interruptMs becomes FAMILY_TIME_INTERRUPTED.
     * - Future slots starting after interruptMs become RESTORED (normal scheduling).
     */
    fun reconcileInterruptionSlots(
        slots: List<SlotClassification>,
        interruptMs: Long
    ): List<SlotClassification> {
        return slots.map { slot ->
            when {
                slot.slotEndMs <= interruptMs -> slot.copy(classification = "FAMILY_TIME")
                slot.slotStartMs <= interruptMs && interruptMs < slot.slotEndMs ->
                    slot.copy(classification = "FAMILY_TIME_INTERRUPTED")
                else -> slot.copy(classification = "RESTORED")
            }
        }
    }
}
