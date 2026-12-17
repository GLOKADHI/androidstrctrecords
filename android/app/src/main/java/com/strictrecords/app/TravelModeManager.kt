@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * STRICTRECORDS — INTELLIGENT GPS-VERIFIED TRAVEL MODE
 *
 * Temporary music-access permission overlay during verified journeys away from home or
 * verified college/work locality confirmations.
 *
 * Priority order (Travel Mode NEVER bypasses higher-priority restrictions):
 * 1. Emergency / system safety restrictions
 * 2. Strict Session & exam restrictions
 * 3. Family Mode restrictions
 * 4. Other existing enforcement rules
 * 5. Travel Mode music allowance
 * 6. Normal reward-based access
 */
object TravelModeManager {
    private const val PREFS_NAME = "strict_travel_mode_v1"
    private const val KEY_CONFIG_JSON = "config_json"
    private const val KEY_SESSION_JSON = "active_session_json"
    private const val KEY_HISTORY_JSON = "session_history_json"

    val DEFAULT_MUSIC_PACKAGES = setOf(
        "com.spotify.music",
        "com.sec.android.app.music",
        "com.google.android.apps.youtube.music"
    )

    enum class ActivationSource {
        HOME_DEPARTURE,
        COLLEGE_CONFIRMATION,
        WORK_CONFIRMATION,
        APPROVED_DESTINATION
    }

    enum class DestinationArrivalPolicy {
        CONTINUE_UNTIL_EXPIRY,
        END_ON_ARRIVAL,
        TRANSITION_TO_COLLEGE_POLICY
    }

    enum class LocationConfidenceState {
        LOCATION_VALID,
        LOCATION_TEMPORARILY_UNAVAILABLE,
        LOCATION_ACCURACY_INSUFFICIENT,
        LOCATION_PERMISSION_REVOKED,
        LOCATION_SERVICES_DISABLED,
        LOCATION_STALE,
        LOCATION_RECOVERING,
        GPS_RECOVERY_GRACE
    }

    enum class SessionStatus {
        INACTIVE,
        ACTIVE,
        PAUSED_GPS_UNCERTAIN,
        PAUSED_HIGHER_PRIORITY,
        EXPIRED,
        ENDED_BY_USER,
        ENDED_ARRIVED_HOME,
        ENDED_ARRIVED_DESTINATION
    }

    data class TravelModeConfig(
        val enabled: Boolean = false,
        val homePlaceId: String = "",
        val approvedDestinationIds: Set<String> = emptySet(),
        val unlockDurationMinutes: Int = 30,
        val allowedMusicPackages: Set<String> = DEFAULT_MUSIC_PACKAGES,
        val autoHomeDepartureEnabled: Boolean = true,
        val manualCollegeConfirmEnabled: Boolean = true,
        val manualWorkConfirmEnabled: Boolean = true,
        val arrivalPolicy: DestinationArrivalPolicy = DestinationArrivalPolicy.CONTINUE_UNTIL_EXPIRY,
        val gpsGraceSeconds: Int = 90,
        val maxSessionsPerDay: Int = 3,
        val maxCumulativeMinutesPerDay: Int = 120
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("enabled", enabled)
            put("home_place_id", homePlaceId)
            put("approved_destination_ids", JSONArray(approvedDestinationIds.toList()))
            put("unlock_duration_minutes", unlockDurationMinutes.coerceIn(5, 180))
            put("allowed_music_packages", JSONArray(allowedMusicPackages.toList()))
            put("auto_home_departure", autoHomeDepartureEnabled)
            put("manual_college_confirm", manualCollegeConfirmEnabled)
            put("manual_work_confirm", manualWorkConfirmEnabled)
            put("arrival_policy", arrivalPolicy.name)
            put("gps_grace_seconds", gpsGraceSeconds.coerceIn(15, 300))
            put("max_sessions_per_day", maxSessionsPerDay.coerceIn(1, 10))
            put("max_cumulative_minutes_per_day", maxCumulativeMinutesPerDay.coerceIn(10, 240))
        }

        companion object {
            fun fromJson(obj: JSONObject?): TravelModeConfig {
                if (obj == null) return TravelModeConfig()
                val dests = mutableSetOf<String>()
                obj.optJSONArray("approved_destination_ids")?.let { arr ->
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(dests::add)
                }
                val pkgs = mutableSetOf<String>()
                obj.optJSONArray("allowed_music_packages")?.let { arr ->
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(pkgs::add)
                }
                return TravelModeConfig(
                    enabled = obj.optBoolean("enabled", false),
                    homePlaceId = obj.optString("home_place_id", ""),
                    approvedDestinationIds = dests,
                    unlockDurationMinutes = obj.optInt("unlock_duration_minutes", 30).coerceIn(5, 180),
                    allowedMusicPackages = if (pkgs.isEmpty()) {
                        DEFAULT_MUSIC_PACKAGES
                    } else {
                        pkgs.filterTo(mutableSetOf()) { it in MediaRestrictionPolicyEngine.MUSIC_PACKAGES } + DEFAULT_MUSIC_PACKAGES
                    },
                    autoHomeDepartureEnabled = obj.optBoolean("auto_home_departure", true),
                    manualCollegeConfirmEnabled = obj.optBoolean("manual_college_confirm", true),
                    manualWorkConfirmEnabled = obj.optBoolean("manual_work_confirm", true),
                    arrivalPolicy = runCatching {
                        DestinationArrivalPolicy.valueOf(obj.optString("arrival_policy"))
                    }.getOrDefault(DestinationArrivalPolicy.CONTINUE_UNTIL_EXPIRY),
                    gpsGraceSeconds = obj.optInt("gps_grace_seconds", 90).coerceIn(15, 300),
                    maxSessionsPerDay = obj.optInt("max_sessions_per_day", 3).coerceIn(1, 10),
                    maxCumulativeMinutesPerDay = obj.optInt("max_cumulative_minutes_per_day", 120).coerceIn(10, 240)
                )
            }
        }
    }

    data class TravelSession(
        val sessionId: String,
        val childUid: String,
        val dateIso: String,
        val activationSource: ActivationSource,
        val homePlaceId: String,
        val destinationPlaceId: String,
        val journeyLabel: String,
        val activatedAtMs: Long,
        val expiresAtMs: Long,
        val locationConfidence: LocationConfidenceState = LocationConfidenceState.LOCATION_VALID,
        val gpsGraceStartedAtMs: Long = 0L,
        val status: SessionStatus = SessionStatus.ACTIVE,
        val pauseReason: String = "",
        val endReason: String = "",
        val activeSinceElapsedMs: Long = 0L,
        val accumulatedPlaybackMs: Long = 0L,
        val activePlaybackPackage: String = "",
        val playbackDetectionState: CollegeMusicPassManager.PlaybackDetectionState =
            if (status == SessionStatus.ACTIVE) {
                CollegeMusicPassManager.PlaybackDetectionState.READY
            } else {
                CollegeMusicPassManager.PlaybackDetectionState.NO_ELIGIBLE_MODE
            },
        val mediaAccessStatus: MediaAccessProbe.MediaAccessStatus = MediaAccessProbe.MediaAccessStatus.AVAILABLE
    ) {
        val accumulatedElapsedMs: Long
            get() = accumulatedPlaybackMs

        val isPlaybackTimerRunning: Boolean
            get() = status == SessionStatus.ACTIVE &&
                playbackDetectionState == CollegeMusicPassManager.PlaybackDetectionState.PLAYING &&
                activeSinceElapsedMs > 0L

        fun effectiveAccumulatedPlaybackMs(
            nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
        ): Long {
            val runningDelta = if (
                status == SessionStatus.ACTIVE &&
                playbackDetectionState == CollegeMusicPassManager.PlaybackDetectionState.PLAYING &&
                activeSinceElapsedMs > 0L &&
                nowElapsedMs > activeSinceElapsedMs
            ) {
                (nowElapsedMs - activeSinceElapsedMs).coerceAtLeast(0L)
            } else {
                0L
            }
            return (accumulatedPlaybackMs + runningDelta).coerceAtLeast(0L)
        }

        fun remainingSeconds(nowMs: Long = System.currentTimeMillis()): Long =
            ((expiresAtMs - nowMs) / 1000L).coerceAtLeast(0L)

        fun isMusicCurrentlyPermitted(
            nowMs: Long = System.currentTimeMillis(),
            higherPriorityRestrictionActive: Boolean = false
        ): Boolean {
            if (higherPriorityRestrictionActive) return false
            if (status != SessionStatus.ACTIVE) return false
            if (nowMs >= expiresAtMs) return false
            return locationConfidence == LocationConfidenceState.LOCATION_VALID ||
                locationConfidence == LocationConfidenceState.GPS_RECOVERY_GRACE
        }

        fun toJson(): JSONObject = JSONObject().apply {
            put("session_id", sessionId)
            put("child_uid", childUid)
            put("date_iso", dateIso)
            put("activation_source", activationSource.name)
            put("home_place_id", homePlaceId)
            put("destination_place_id", destinationPlaceId)
            put("journey_label", journeyLabel)
            put("activated_at_ms", activatedAtMs)
            put("expires_at_ms", expiresAtMs)
            put("location_confidence", locationConfidence.name)
            put("gps_grace_started_at_ms", gpsGraceStartedAtMs)
            put("status", status.name)
            put("pause_reason", pauseReason)
            put("end_reason", endReason)
            put("active_since_elapsed_ms", activeSinceElapsedMs)
            put("accumulated_playback_ms", accumulatedPlaybackMs)
            put("active_playback_package", activePlaybackPackage)
            put("playback_detection_state", playbackDetectionState.name)
            put("media_access_status", mediaAccessStatus.name)
        }

        companion object {
            fun fromJson(obj: JSONObject?): TravelSession? {
                if (obj == null) return null
                val id = obj.optString("session_id").trim()
                if (id.isBlank()) return null
                val parsedStatus = runCatching {
                    SessionStatus.valueOf(obj.optString("status"))
                }.getOrDefault(SessionStatus.INACTIVE)
                val defaultPlayback = if (parsedStatus == SessionStatus.ACTIVE) {
                    CollegeMusicPassManager.PlaybackDetectionState.READY
                } else {
                    CollegeMusicPassManager.PlaybackDetectionState.NO_ELIGIBLE_MODE
                }
                val parsedPlaybackState = obj.optString("playback_detection_state", "")
                    .takeIf { it.isNotBlank() }
                    ?.let { raw -> runCatching { CollegeMusicPassManager.PlaybackDetectionState.valueOf(raw) }.getOrNull() }
                    ?: defaultPlayback
                val parsedAccessStatus = obj.optString("media_access_status", "")
                    .takeIf { it.isNotBlank() }
                    ?.let { raw -> runCatching { MediaAccessProbe.MediaAccessStatus.valueOf(raw) }.getOrNull() }
                    ?: if (parsedPlaybackState == CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE) {
                        MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED
                    } else {
                        MediaAccessProbe.MediaAccessStatus.AVAILABLE
                    }
                return TravelSession(
                    sessionId = id,
                    childUid = obj.optString("child_uid", ""),
                    dateIso = obj.optString("date_iso", ""),
                    activationSource = runCatching {
                        ActivationSource.valueOf(obj.optString("activation_source"))
                    }.getOrDefault(ActivationSource.HOME_DEPARTURE),
                    homePlaceId = obj.optString("home_place_id", ""),
                    destinationPlaceId = obj.optString("destination_place_id", ""),
                    journeyLabel = obj.optString("journey_label", "Verified Journey"),
                    activatedAtMs = obj.optLong("activated_at_ms", 0L),
                    expiresAtMs = obj.optLong("expires_at_ms", 0L),
                    locationConfidence = runCatching {
                        LocationConfidenceState.valueOf(obj.optString("location_confidence"))
                    }.getOrDefault(LocationConfidenceState.LOCATION_VALID),
                    gpsGraceStartedAtMs = obj.optLong("gps_grace_started_at_ms", 0L),
                    status = parsedStatus,
                    pauseReason = obj.optString("pause_reason", ""),
                    endReason = obj.optString("end_reason", ""),
                    activeSinceElapsedMs = obj.optLong("active_since_elapsed_ms", 0L).coerceAtLeast(0L),
                    accumulatedPlaybackMs = obj.optLong("accumulated_playback_ms", 0L).coerceAtLeast(0L),
                    activePlaybackPackage = obj.optString("active_playback_package", ""),
                    playbackDetectionState = parsedPlaybackState,
                    mediaAccessStatus = parsedAccessStatus
                )
            }
        }
    }

    data class ActivationResult(
        val activated: Boolean,
        val session: TravelSession? = null,
        val reason: String = ""
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun localDateIso(nowMs: Long = System.currentTimeMillis()): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        return sdf.format(Date(nowMs))
    }

    fun localDateIso(context: Context, nowMs: Long = System.currentTimeMillis()): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = CollegeMusicPassManager.resolveConfiguredTimeZone(context)
        return sdf.format(Date(nowMs))
    }

    fun getConfig(context: Context): TravelModeConfig {
        val raw = prefs(context).getString(KEY_CONFIG_JSON, null) ?: return TravelModeConfig()
        return TravelModeConfig.fromJson(runCatching { JSONObject(raw) }.getOrNull())
    }

    fun saveConfig(context: Context, config: TravelModeConfig) {
        prefs(context).edit().putString(KEY_CONFIG_JSON, config.toJson().toString()).apply()
    }

    fun getActiveSession(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): TravelSession? {
        val raw = prefs(context).getString(KEY_SESSION_JSON, null) ?: return null
        val session = TravelSession.fromJson(runCatching { JSONObject(raw) }.getOrNull()) ?: return null
        // Automatic expiry check based on absolute expiry timestamp
        if (session.status in setOf(SessionStatus.ACTIVE, SessionStatus.PAUSED_GPS_UNCERTAIN, SessionStatus.PAUSED_HIGHER_PRIORITY) &&
            nowMs >= session.expiresAtMs
        ) {
            val expired = session.copy(
                status = SessionStatus.EXPIRED,
                endReason = "Absolute unlock duration expired",
                accumulatedPlaybackMs = session.effectiveAccumulatedPlaybackMs(nowElapsedMs),
                activeSinceElapsedMs = 0L,
                activePlaybackPackage = "",
                playbackDetectionState = CollegeMusicPassManager.PlaybackDetectionState.NO_ELIGIBLE_MODE
            )
            persistSession(context, expired, archive = true)
            return expired
        }
        // Monotonic reboot guard: elapsedRealtime restarted below persisted activeSinceElapsedMs
        if (session.activeSinceElapsedMs > 0L && nowElapsedMs < session.activeSinceElapsedMs) {
            val recovered = session.copy(
                activeSinceElapsedMs = 0L,
                playbackDetectionState = if (session.status == SessionStatus.ACTIVE) {
                    CollegeMusicPassManager.PlaybackDetectionState.PAUSED
                } else {
                    CollegeMusicPassManager.PlaybackDetectionState.NO_ELIGIBLE_MODE
                }
            )
            persistSession(context, recovered, archive = true)
            return recovered
        }
        return session
    }

    fun getSessionHistory(context: Context): List<TravelSession> {
        val raw = prefs(context).getString(KEY_HISTORY_JSON, "[]").orEmpty()
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val out = mutableListOf<TravelSession>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { TravelSession.fromJson(it) }?.let(out::add)
        }
        return out
    }

    private fun persistSession(context: Context, session: TravelSession?, archive: Boolean = false) {
        val ed = prefs(context).edit()
        if (session == null) {
            ed.remove(KEY_SESSION_JSON)
        } else {
            ed.putString(KEY_SESSION_JSON, session.toJson().toString())
        }
        if (archive && session != null) {
            val history = getSessionHistory(context).filterNot { it.sessionId == session.sessionId }.toMutableList()
            history.add(session)
            val arr = JSONArray()
            history.takeLast(50).forEach { arr.put(it.toJson()) }
            ed.putString(KEY_HISTORY_JSON, arr.toString())
        }
        ed.apply()
    }

    fun activateVerifiedTravel(
        context: Context,
        source: ActivationSource,
        locationVerified: Boolean,
        higherPriorityRestrictionActive: Boolean,
        destinationPlaceId: String = "",
        journeyLabel: String = "Verified Journey",
        childUid: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): ActivationResult {
        val cfg = getConfig(context)
        if (!cfg.enabled) {
            return ActivationResult(false, reason = "Travel Mode is disabled in Settings.")
        }
        if (higherPriorityRestrictionActive) {
            return ActivationResult(false, reason = "Blocked by higher-priority restriction (Strict Session / Exam / Family Mode).")
        }
        if (!locationVerified) {
            return ActivationResult(false, reason = "Location could not be verified against a registered place.")
        }

        // Prevent duplicate activation from repeated geofence EXIT events
        val existing = getActiveSession(context, nowMs)
        if (existing != null && existing.status in setOf(SessionStatus.ACTIVE, SessionStatus.PAUSED_GPS_UNCERTAIN) && nowMs < existing.expiresAtMs) {
            return ActivationResult(true, existing, "Travel Mode already active; preserving original expiry.")
        }

        val today = localDateIso(context, nowMs)
        val todayHistory = getSessionHistory(context).filter { it.dateIso == today }
        if (todayHistory.size >= cfg.maxSessionsPerDay) {
            return ActivationResult(false, reason = "Daily Travel Mode session limit (${cfg.maxSessionsPerDay}) reached.")
        }

        val durationMs = cfg.unlockDurationMinutes.toLong() * 60_000L
        val session = TravelSession(
            sessionId = "trv_${today}_${UUID.randomUUID().toString().take(8)}",
            childUid = childUid,
            dateIso = today,
            activationSource = source,
            homePlaceId = cfg.homePlaceId,
            destinationPlaceId = destinationPlaceId,
            journeyLabel = journeyLabel,
            activatedAtMs = nowMs,
            expiresAtMs = nowMs + durationMs,
            locationConfidence = LocationConfidenceState.LOCATION_VALID,
            status = SessionStatus.ACTIVE,
            activeSinceElapsedMs = 0L,
            accumulatedPlaybackMs = 0L,
            playbackDetectionState = CollegeMusicPassManager.PlaybackDetectionState.READY
        )
        persistSession(context, session, archive = true)
        return ActivationResult(true, session, "Travel Mode activated for ${cfg.unlockDurationMinutes} minutes.")
    }

    /**
     * Handles GPS loss / uncertainty with configurable recovery grace period.
     * Preserves remaining allowance & session ID; never extends absolute expiry.
     */
    fun onLocationUncertainty(
        context: Context,
        uncertaintyState: LocationConfidenceState,
        nowMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): TravelSession? {
        val session = getActiveSession(context, nowMs, nowElapsedMs) ?: return null
        if (session.status !in setOf(SessionStatus.ACTIVE, SessionStatus.PAUSED_GPS_UNCERTAIN)) return session
        val cfg = getConfig(context)
        val graceStart = if (session.gpsGraceStartedAtMs > 0L) session.gpsGraceStartedAtMs else nowMs
        val elapsedSec = ((nowMs - graceStart) / 1000L).coerceAtLeast(0L)

        val updated = if (elapsedSec < cfg.gpsGraceSeconds) {
            session.copy(
                locationConfidence = LocationConfidenceState.GPS_RECOVERY_GRACE,
                gpsGraceStartedAtMs = graceStart
            )
        } else {
            session.copy(
                locationConfidence = uncertaintyState,
                gpsGraceStartedAtMs = graceStart,
                status = SessionStatus.PAUSED_GPS_UNCERTAIN,
                pauseReason = "Location confidence lost (${uncertaintyState.name})",
                accumulatedPlaybackMs = session.effectiveAccumulatedPlaybackMs(nowElapsedMs),
                activeSinceElapsedMs = 0L,
                playbackDetectionState = CollegeMusicPassManager.PlaybackDetectionState.LOCATION_UNVERIFIED
            )
        }
        persistSession(context, updated, archive = true)
        return updated
    }

    /**
     * Handles GPS recovery without granting extra minutes.
     */
    fun onLocationRecovered(
        context: Context,
        arrivedAtHome: Boolean = false,
        arrivedAtApprovedDestination: Boolean = false,
        higherPriorityRestrictionActive: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): TravelSession? {
        val session = getActiveSession(context, nowMs, nowElapsedMs) ?: return null
        if (session.status == SessionStatus.EXPIRED || nowMs >= session.expiresAtMs) return session
        val cfg = getConfig(context)
        val settledMs = session.effectiveAccumulatedPlaybackMs(nowElapsedMs)

        val updated = when {
            arrivedAtHome -> session.copy(
                locationConfidence = LocationConfidenceState.LOCATION_VALID,
                gpsGraceStartedAtMs = 0L,
                status = SessionStatus.ENDED_ARRIVED_HOME,
                endReason = "Verified return inside home geofence",
                accumulatedPlaybackMs = settledMs,
                activeSinceElapsedMs = 0L,
                activePlaybackPackage = "",
                playbackDetectionState = CollegeMusicPassManager.PlaybackDetectionState.NO_ELIGIBLE_MODE
            )
            arrivedAtApprovedDestination && cfg.arrivalPolicy == DestinationArrivalPolicy.END_ON_ARRIVAL -> session.copy(
                locationConfidence = LocationConfidenceState.LOCATION_VALID,
                gpsGraceStartedAtMs = 0L,
                status = SessionStatus.ENDED_ARRIVED_DESTINATION,
                endReason = "Verified arrival at approved destination",
                accumulatedPlaybackMs = settledMs,
                activeSinceElapsedMs = 0L,
                activePlaybackPackage = "",
                playbackDetectionState = CollegeMusicPassManager.PlaybackDetectionState.NO_ELIGIBLE_MODE
            )
            higherPriorityRestrictionActive -> session.copy(
                locationConfidence = LocationConfidenceState.LOCATION_VALID,
                gpsGraceStartedAtMs = 0L,
                status = SessionStatus.PAUSED_HIGHER_PRIORITY,
                pauseReason = "Higher-priority restriction active",
                accumulatedPlaybackMs = settledMs,
                activeSinceElapsedMs = 0L,
                playbackDetectionState = CollegeMusicPassManager.PlaybackDetectionState.PAUSED
            )
            else -> session.copy(
                locationConfidence = LocationConfidenceState.LOCATION_VALID,
                gpsGraceStartedAtMs = 0L,
                status = SessionStatus.ACTIVE,
                pauseReason = "",
                playbackDetectionState = if (session.isPlaybackTimerRunning) {
                    CollegeMusicPassManager.PlaybackDetectionState.PLAYING
                } else {
                    CollegeMusicPassManager.PlaybackDetectionState.READY
                }
            )
        }
        persistSession(context, updated, archive = true)
        return updated
    }

    fun onPlaybackDetectionUpdated(
        context: Context,
        detectionState: CollegeMusicPassManager.PlaybackDetectionState,
        activePackage: String? = null,
        mediaAccessStatus: MediaAccessProbe.MediaAccessStatus =
            if (detectionState == CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE) {
                MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED
            } else {
                MediaAccessProbe.MediaAccessStatus.AVAILABLE
            },
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): TravelSession? {
        val session = getActiveSession(context, nowWallMs, nowElapsedMs) ?: return null
        val cfg = getConfig(context)
        val pkg = activePackage.orEmpty().trim()
        val allowedPkg = pkg.takeIf { it in cfg.allowedMusicPackages }.orEmpty()
        val settledMs = session.effectiveAccumulatedPlaybackMs(nowElapsedMs)

        if (session.status != SessionStatus.ACTIVE || nowWallMs >= session.expiresAtMs || !cfg.enabled) {
            val nonActiveState = when {
                detectionState == CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE ->
                    CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE
                session.status == SessionStatus.PAUSED_GPS_UNCERTAIN ->
                    CollegeMusicPassManager.PlaybackDetectionState.LOCATION_UNVERIFIED
                session.status == SessionStatus.PAUSED_HIGHER_PRIORITY ->
                    CollegeMusicPassManager.PlaybackDetectionState.PAUSED
                else -> CollegeMusicPassManager.PlaybackDetectionState.NO_ELIGIBLE_MODE
            }
            if (
                session.activeSinceElapsedMs == 0L &&
                session.accumulatedPlaybackMs == settledMs &&
                session.playbackDetectionState == nonActiveState &&
                session.mediaAccessStatus == mediaAccessStatus
            ) {
                return session
            }
            val updated = session.copy(
                accumulatedPlaybackMs = settledMs,
                activeSinceElapsedMs = 0L,
                activePlaybackPackage = "",
                playbackDetectionState = nonActiveState,
                mediaAccessStatus = mediaAccessStatus
            )
            persistSession(context, updated, archive = true)
            return updated
        }

        if (detectionState == CollegeMusicPassManager.PlaybackDetectionState.PLAYING && allowedPkg.isNotEmpty()) {
            val nextAnchor = if (
                session.playbackDetectionState == CollegeMusicPassManager.PlaybackDetectionState.PLAYING &&
                session.activeSinceElapsedMs > 0L &&
                nowElapsedMs >= session.activeSinceElapsedMs
            ) {
                nowElapsedMs
            } else {
                nowElapsedMs
            }
            val updated = session.copy(
                accumulatedPlaybackMs = settledMs,
                activeSinceElapsedMs = nextAnchor,
                activePlaybackPackage = allowedPkg,
                playbackDetectionState = CollegeMusicPassManager.PlaybackDetectionState.PLAYING,
                mediaAccessStatus = MediaAccessProbe.MediaAccessStatus.AVAILABLE
            )
            persistSession(context, updated, archive = true)
            return updated
        }

        val resolvedState = if (detectionState == CollegeMusicPassManager.PlaybackDetectionState.PLAYING) {
            CollegeMusicPassManager.PlaybackDetectionState.NO_PLAYBACK
        } else {
            detectionState
        }
        val targetPackage = when (resolvedState) {
            CollegeMusicPassManager.PlaybackDetectionState.PAUSED -> allowedPkg.ifEmpty { session.activePlaybackPackage }
            CollegeMusicPassManager.PlaybackDetectionState.BUFFERING,
            CollegeMusicPassManager.PlaybackDetectionState.STOPPED,
            CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE -> allowedPkg
            else -> ""
        }
        if (
            session.activeSinceElapsedMs == 0L &&
            session.accumulatedPlaybackMs == settledMs &&
            session.playbackDetectionState == resolvedState &&
            session.activePlaybackPackage == targetPackage &&
            session.mediaAccessStatus == mediaAccessStatus
        ) {
            return session
        }
        val pausedOrIdle = session.copy(
            accumulatedPlaybackMs = settledMs,
            activeSinceElapsedMs = 0L,
            activePlaybackPackage = targetPackage,
            playbackDetectionState = resolvedState,
            mediaAccessStatus = mediaAccessStatus
        )
        persistSession(context, pausedOrIdle, archive = true)
        return pausedOrIdle
    }

    fun endSessionByUser(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): TravelSession? {
        val session = getActiveSession(context, nowMs, nowElapsedMs) ?: return null
        val ended = session.copy(
            status = SessionStatus.ENDED_BY_USER,
            endReason = "Ended by user",
            accumulatedPlaybackMs = session.effectiveAccumulatedPlaybackMs(nowElapsedMs),
            activeSinceElapsedMs = 0L,
            activePlaybackPackage = "",
            playbackDetectionState = CollegeMusicPassManager.PlaybackDetectionState.NO_ELIGIBLE_MODE
        )
        persistSession(context, ended, archive = true)
        return ended
    }

    fun isPackageUnlockedByTravelMode(
        context: Context,
        packageName: String,
        higherPriorityRestrictionActive: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val cfg = getConfig(context)
        if (!cfg.enabled || packageName !in cfg.allowedMusicPackages) return false
        val session = getActiveSession(context, nowMs) ?: return false
        return session.isMusicCurrentlyPermitted(nowMs, higherPriorityRestrictionActive)
    }

    fun buildTravelModeCard(
        context: Context,
        onConfigure: () -> Unit,
        onEndOrCheck: () -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val nowMs = System.currentTimeMillis()
        val nowElapsedMs = android.os.SystemClock.elapsedRealtime()
        val session = getActiveSession(context, nowMs, nowElapsedMs)
        val accessStatus = MediaAccessProbe.getStatus(context, getConfig(context).allowedMusicPackages)
        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 15f,
            cornerDp = 18f,
            bottomMarginDp = 12f
        )
        val accessLine = if (accessStatus != MediaAccessProbe.MediaAccessStatus.AVAILABLE) {
            "\nMedia access: ${MediaAccessProbe.statusLabel(accessStatus)}"
        } else {
            ""
        }
        val (badgeLabel, badgeTone, body, btnLabel, btnAction) = when (session?.status) {
            SessionStatus.ACTIVE -> {
                val remMin = session.remainingSeconds(nowMs) / 60L
                val remSec = session.remainingSeconds(nowMs) % 60L
                val playedSec = session.effectiveAccumulatedPlaybackMs(nowElapsedMs) / 1000L
                val playbackLabel = when {
                    accessStatus != MediaAccessProbe.MediaAccessStatus.AVAILABLE ||
                        session.playbackDetectionState == CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE ->
                        "Detection Unavailable"
                    session.playbackDetectionState == CollegeMusicPassManager.PlaybackDetectionState.PLAYING ->
                        "${CollegeMusicPassManager.displayNameForMusicPackage(session.activePlaybackPackage).ifBlank { "Music" }} · Playing"
                    session.playbackDetectionState == CollegeMusicPassManager.PlaybackDetectionState.BUFFERING ->
                        "Buffering · Playback paused"
                    session.playbackDetectionState == CollegeMusicPassManager.PlaybackDetectionState.PAUSED ->
                        "Paused"
                    else -> "Ready"
                }
                Quint(
                    "TRAVEL MODE ACTIVE",
                    StrictRecordsDesignSystem.StatusTone.SUCCESS,
                    "Verified journey: ${session.journeyLabel}\nRemaining: ${remMin}m ${remSec}s · Playback: $playbackLabel (${playedSec}s played)$accessLine",
                    "End Travel Mode",
                    onEndOrCheck
                )
            }
            SessionStatus.PAUSED_GPS_UNCERTAIN -> {
                val remMin = session.remainingSeconds(nowMs) / 60L
                Quint(
                    "TRAVEL MODE PAUSED",
                    StrictRecordsDesignSystem.StatusTone.WARNING,
                    "Location could not be verified. Music access is temporarily restricted.\nRemaining allowance: ${remMin}m$accessLine",
                    "Check Location",
                    onEndOrCheck
                )
            }
            else -> Quint(
                "TRAVEL MODE",
                StrictRecordsDesignSystem.StatusTone.NEUTRAL,
                "Music access is restricted until a verified journey begins.$accessLine",
                "Configure Travel Mode",
                onConfigure
            )
        }
        card.addView(StrictRecordsDesignSystem.srStatusBadge(context, badgeLabel, badgeTone))
        card.addView(TextView(context).apply {
            text = body
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textPrimary))
            val pad = (10 * context.resources.displayMetrics.density).toInt()
            setPadding(0, pad, 0, pad)
        })
        card.addView(
            StrictRecordsDesignSystem.srButton(
                context = context,
                label = btnLabel,
                variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
                onClick = btnAction
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        )
        return card
    }

    private data class Quint<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)

    internal fun resetForTesting(context: Context) {
        prefs(context).edit().clear().commit()
    }
}
