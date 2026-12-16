@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure location policy rules + foreground-only My Verified Places manager.
 * - Never runs continuous background GPS tracking.
 * - Never silently assumes coordinates for suggested places (e.g. Sathyabama).
 */
object VerifiedPlacesManager {

    private const val PREFS_NAME = "strictrecords_verified_places_v1"
    private const val KEY_PLACES_JSON = "saved_places_json"
    private const val KEY_SELECTED_PLACE_ID = "selected_place_id"
    private const val KEY_PENDING_UPSERT_IDS = "pending_upsert_ids"
    private const val KEY_PENDING_DELETE_IDS = "pending_delete_ids"
    private const val KEY_PENDING_SYNC_OPS_JSON = "pending_place_sync_ops_json"
    private const val KEY_LAST_VERIFIED_JSON = "last_verified_summary_json"
    private const val KEY_LOCATION_EVIDENCE_JSON = "location_evidence_submissions_json"
    private const val KEY_DEFAULT_RADIUS_M = "default_geofence_radius_meters"
    const val DEFAULT_GEOFENCE_RADIUS_METERS = 150.0
    const val DEFAULT_MAX_GPS_ACCURACY_METERS = GpsConfidencePolicy.DEFAULT_MAX_ACCURACY_METERS
    const val MAX_USABLE_GPS_ACCURACY_METERS = DEFAULT_MAX_GPS_ACCURACY_METERS
    const val MAX_FIX_AGE_MS = 120_000L
    const val SUGGESTED_COLLEGE_NAME = "Sathyabama Institute of Science and Technology"
    const val SUGGESTED_COLLEGE_ADDRESS = "Semmencheri, Rajiv Gandhi Salai (OMR), Chennai, Tamil Nadu"

    enum class PlaceValidationState(val label: String) {
        PLACE_NAME_RESOLVED("Place Name Resolved"),
        GPS_FIX_RECEIVED("GPS Fix Received"),
        LOCATION_MATCHED("Location Matched"),
        LOCATION_OUTSIDE_GEOFENCE("Location Outside Geofence"),
        GEOFENCE_UNCERTAIN("Geofence Boundary Uncertain"),
        GPS_ACCURACY_INSUFFICIENT("GPS Accuracy Insufficient"),
        GPS_UNAVAILABLE("GPS Unavailable"),
        SAVED_OFFLINE("Saved Offline"),
        AWAITING_GEMMA_ANALYSIS("Awaiting Gemma Analysis"),
        VALIDATION_COMPLETE("Validation Complete")
    }

    data class PlaceSearchCandidate(
        val placeName: String,
        val address: String,
        val latitude: Double,
        val longitude: Double,
        val source: String,
        val placeId: String = "",
        val externalPlaceId: String = "",
        val category: PlaceCategory = PlaceCategory.COLLEGE,
        val isReferenceOnly: Boolean = true
    )

    data class ForegroundGpsFixResult(
        val permissionDenied: Boolean,
        val latitude: Double?,
        val longitude: Double?,
        val accuracyMeters: Double?,
        val provider: String,
        val capturedAtMs: Long,
        val capturedAtUtc: String,
        val validationState: PlaceValidationState,
        val statusMessage: String,
        val isMockLocation: Boolean = false
    )

    enum class PlaceCategory(val displayLabel: String) {
        COLLEGE("College"),
        OFFICE("Office"),
        GYM("Gym"),
        HOME("Home"),
        TRAVEL("Travel Destination"),
        CUSTOM("Custom Location");

        companion object {
            fun parse(raw: String?): PlaceCategory {
                val up = raw.orEmpty().trim().uppercase(Locale.US)
                return when (up) {
                    "COLLEGE" -> COLLEGE
                    "OFFICE" -> OFFICE
                    "GYM" -> GYM
                    "HOME" -> HOME
                    "TRAVEL", "TRAVEL_DESTINATION", "TRAVEL DESTINATION" -> TRAVEL
                    "OTHER", "CUSTOM", "CUSTOM_LOCATION", "CUSTOM LOCATION" -> CUSTOM
                    else -> runCatching { valueOf(up) }.getOrDefault(CUSTOM)
                }
            }
        }
    }

    enum class GlobalLocationStatus(val badgeText: String) {
        VERIFIED("VERIFIED"),
        LOCATION_REQUIRED("LOCATION REQUIRED"),
        SAVED_OFFLINE("SAVED OFFLINE"),
        AWAITING_SYNC("AWAITING SYNC"),
        GPS_UNAVAILABLE("GPS UNAVAILABLE"),
        OUTSIDE_REGISTERED_GEOFENCE("OUTSIDE REGISTERED GEOFENCE"),
        NEEDS_REVIEW("NEEDS REVIEW")
    }

    enum class LocationState(val label: String) {
        LOCATION_VERIFIED("Location Verified"),
        OUTSIDE_CONFIRMED_PLACE("Outside Confirmed Place"),
        PERMISSION_DENIED("Permission Denied"),
        GPS_INACCURATE("GPS Inaccurate"),
        LOCATION_UNAVAILABLE("Location Unavailable")
    }

    data class VerifiedPlace(
        val placeId: String,
        val accountId: String = "user_lok",
        val placeName: String,
        val category: PlaceCategory,
        val latitude: Double,
        val longitude: Double,
        val geofenceRadiusMeters: Double = 350.0,
        val gpsAccuracyMeters: Double? = null,
        val confirmedAt: String,
        val lastVerifiedAt: String = "",
        val userId: String = "user_lok",
        val deviceId: String = "android_phone",
        val address: String = "",
        val notes: String = "",
        val confirmationStatus: String = "CONFIRMED",
        val confirmedAtUtc: String = "",
        val lastVerifiedAtUtc: String = "",
        val validationState: String = "",
        val gpsProvider: String = "",
        val locationSource: String = "UNAVAILABLE",
        val capturedAtMs: Long = 0L,
        val resolvedFromQuery: String = "",
        val version: Int = 1,
        val externalPlaceId: String = ""
    ) {
        fun hasValidCoordinates(): Boolean =
            !latitude.isNaN() &&
                !longitude.isNaN() &&
                latitude in -90.0..90.0 &&
                longitude in -180.0..180.0 &&
                !(latitude == 0.0 && longitude == 0.0)

        fun isConfirmed(): Boolean =
            (confirmationStatus.equals("CONFIRMED", ignoreCase = true) ||
                confirmationStatus.equals("SAVED_OFFLINE", ignoreCase = true)) &&
                hasValidCoordinates()

        fun toJson(): JSONObject = JSONObject().apply {
            put("place_id", placeId)
            put("account_id", accountId)
            put("place_name", placeName)
            put("category", category.name)
            put("latitude", latitude)
            put("longitude", longitude)
            put("geofence_radius_meters", geofenceRadiusMeters)
            if (gpsAccuracyMeters != null) put("gps_accuracy_meters", gpsAccuracyMeters)
            put("confirmed_at", confirmedAt)
            put("last_verified_at", lastVerifiedAt)
            put("user_id", userId)
            put("device_id", deviceId)
            put("address", address)
            put("notes", notes)
            put("confirmation_status", confirmationStatus)
            if (confirmedAtUtc.isNotBlank()) put("confirmed_at_utc", confirmedAtUtc)
            if (lastVerifiedAtUtc.isNotBlank()) put("last_verified_at_utc", lastVerifiedAtUtc)
            if (validationState.isNotBlank()) put("validation_state", validationState)
            if (gpsProvider.isNotBlank()) put("gps_provider", gpsProvider)
            put("location_source", locationSource.ifBlank { "UNAVAILABLE" })
            if (capturedAtMs > 0L) put("captured_at_ms", capturedAtMs)
            if (resolvedFromQuery.isNotBlank()) put("resolved_from_query", resolvedFromQuery)
            put("version", version.coerceAtLeast(1))
            if (externalPlaceId.isNotBlank()) put("external_place_id", externalPlaceId)
        }

        companion object {
            fun fromJson(obj: JSONObject): VerifiedPlace? {
                val id = obj.optString("place_id").ifBlank { return null }
                val name = obj.optString("place_name").ifBlank { return null }
                val cat = PlaceCategory.parse(obj.optString("category", "CUSTOM"))
                if (!obj.has("latitude") || !obj.has("longitude")) return null
                val ver = when {
                    obj.has("version") -> obj.optInt("version", 1)
                    obj.has("sync_version") -> obj.optInt("sync_version", 1)
                    else -> 1
                }.coerceAtLeast(1)
                return VerifiedPlace(
                    placeId = id,
                    accountId = obj.optString("account_id", "user_lok"),
                    placeName = name,
                    category = cat,
                    latitude = obj.optDouble("latitude"),
                    longitude = obj.optDouble("longitude"),
                    geofenceRadiusMeters = obj.optDouble("geofence_radius_meters", DEFAULT_GEOFENCE_RADIUS_METERS).coerceIn(50.0, 5000.0),
                    gpsAccuracyMeters = if (obj.has("gps_accuracy_meters") && !obj.isNull("gps_accuracy_meters")) obj.optDouble("gps_accuracy_meters") else null,
                    confirmedAt = obj.optString("confirmed_at", ""),
                    lastVerifiedAt = obj.optString("last_verified_at", ""),
                    userId = obj.optString("user_id", "user_lok"),
                    deviceId = obj.optString("device_id", "android_phone"),
                    address = obj.optString("address", ""),
                    notes = obj.optString("notes", ""),
                    confirmationStatus = obj.optString("confirmation_status", "CONFIRMED").ifBlank { "CONFIRMED" },
                    confirmedAtUtc = obj.optString("confirmed_at_utc", ""),
                    lastVerifiedAtUtc = obj.optString("last_verified_at_utc", ""),
                    validationState = obj.optString("validation_state", ""),
                    gpsProvider = obj.optString("gps_provider", ""),
                    locationSource = obj.optString("location_source", "UNAVAILABLE").ifBlank { "UNAVAILABLE" },
                    capturedAtMs = obj.optLong("captured_at_ms", obj.optLong("registration_captured_at_ms", 0L)),
                    resolvedFromQuery = obj.optString("resolved_from_query", ""),
                    version = ver,
                    externalPlaceId = obj.optString("external_place_id", "")
                )
            }
        }
    }

    data class LocationEvaluation(
        val state: LocationState,
        val matchedPlace: VerifiedPlace?,
        val distanceMeters: Double?,
        val accuracyMeters: Double?,
        val latitude: Double?,
        val longitude: Double?,
        val in9AmTo3PmWindow: Boolean,
        val after3PmIst: Boolean,
        val after4PmIst: Boolean,
        val allowLiveDrinkingWithoutTransparentBottle: Boolean,
        val requiresLocationConfirmationAfter4Pm: Boolean,
        val statusMessage: String
    ) {
        fun toLocationContextJson(confirmedByUser: Boolean): JSONObject = JSONObject().apply {
            put("permission_denied", state == LocationState.PERMISSION_DENIED)
            put("location_state", state.name)
            if (latitude != null) put("latitude", latitude)
            if (longitude != null) put("longitude", longitude)
            if (accuracyMeters != null) put("accuracy_meters", accuracyMeters)
            put("location_confirmed", confirmedByUser)
            put("confirmed_location", matchedPlace?.category?.name ?: "")
            put("verified_place_id", matchedPlace?.placeId ?: "")
            put("verified_place_name", matchedPlace?.placeName ?: "")
            put("detected_location_label", statusMessage)
        }
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dPhi = Math.toRadians(lat2 - lat1)
        val dLam = Math.toRadians(lon2 - lon1)
        val a = sin(dPhi / 2.0).pow(2.0) + cos(phi1) * cos(phi2) * sin(dLam / 2.0).pow(2.0)
        val c = 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
        return r * c
    }

    /** Evaluates current Asia/Kolkata policy & confirmed geofences without inventing coordinates. */
    fun evaluateLocation(
        places: List<VerifiedPlace>,
        latitude: Double?,
        longitude: Double?,
        accuracyMeters: Double?,
        permissionDenied: Boolean,
        istHour: Int,
        confirmedByUser: Boolean = false,
        maxGpsAccuracyMeters: Double = DEFAULT_MAX_GPS_ACCURACY_METERS
    ): LocationEvaluation {
        val in9To3 = istHour in 9 until 15
        val after3 = istHour >= 15
        val after4 = istHour >= 16

        if (permissionDenied) {
            return LocationEvaluation(
                state = LocationState.PERMISSION_DENIED,
                matchedPlace = null,
                distanceMeters = null,
                accuracyMeters = null,
                latitude = null,
                longitude = null,
                in9AmTo3PmWindow = in9To3,
                after3PmIst = after3,
                after4PmIst = after4,
                allowLiveDrinkingWithoutTransparentBottle = false,
                requiresLocationConfirmationAfter4Pm = after4,
                statusMessage = "Location permission denied — location could not be verified."
            )
        }

        if (latitude == null || longitude == null) {
            return LocationEvaluation(
                state = LocationState.LOCATION_UNAVAILABLE,
                matchedPlace = null,
                distanceMeters = null,
                accuracyMeters = accuracyMeters,
                latitude = null,
                longitude = null,
                in9AmTo3PmWindow = in9To3,
                after3PmIst = after3,
                after4PmIst = after4,
                allowLiveDrinkingWithoutTransparentBottle = false,
                requiresLocationConfirmationAfter4Pm = after4,
                statusMessage = if (places.isEmpty()) "No verified places saved yet — tap My Verified Places." else "GPS signal unavailable."
            )
        }

        if (accuracyMeters == null || accuracyMeters < 0.0 || accuracyMeters > maxGpsAccuracyMeters) {
            val accLabel = accuracyMeters?.let { String.format(Locale.US, "±%.0fm > %.0fm limit", it, maxGpsAccuracyMeters) } ?: "missing accuracy"
            return LocationEvaluation(
                state = LocationState.GPS_INACCURATE,
                matchedPlace = null,
                distanceMeters = null,
                accuracyMeters = accuracyMeters,
                latitude = latitude,
                longitude = longitude,
                in9AmTo3PmWindow = in9To3,
                after3PmIst = after3,
                after4PmIst = after4,
                allowLiveDrinkingWithoutTransparentBottle = false,
                requiresLocationConfirmationAfter4Pm = after4,
                statusMessage = "GPS_ACCURACY_INSUFFICIENT ($accLabel)."
            )
        }

        var matched: VerifiedPlace? = null
        var matchedDist = Double.MAX_VALUE
        var nearestDist = Double.MAX_VALUE
        var uncertainPlace: VerifiedPlace? = null
        var uncertainDist = Double.MAX_VALUE
        for (p in places.filter { it.isConfirmed() }) {
            val d = haversineMeters(latitude, longitude, p.latitude, p.longitude)
            if (d < nearestDist) nearestDist = d
            when (GpsConfidencePolicy.classify(d, accuracyMeters, p.geofenceRadiusMeters)) {
                GpsConfidencePolicy.GeofenceConfidence.INSIDE -> if (d < matchedDist) {
                    matched = p
                    matchedDist = d
                }
                GpsConfidencePolicy.GeofenceConfidence.UNCERTAIN -> if (d < uncertainDist) {
                    uncertainPlace = p
                    uncertainDist = d
                }
                GpsConfidencePolicy.GeofenceConfidence.OUTSIDE -> Unit
            }
        }

        return if (matched != null) {
            val accTxt = accuracyMeters?.let { String.format(Locale.US, "±%.0fm", it) } ?: "±?m"
            val isWorkSite = matched.category in setOf(PlaceCategory.COLLEGE, PlaceCategory.OFFICE, PlaceCategory.TRAVEL)
            LocationEvaluation(
                state = LocationState.LOCATION_VERIFIED,
                matchedPlace = matched,
                distanceMeters = matchedDist,
                accuracyMeters = accuracyMeters,
                latitude = latitude,
                longitude = longitude,
                in9AmTo3PmWindow = in9To3,
                after3PmIst = after3,
                after4PmIst = after4,
                allowLiveDrinkingWithoutTransparentBottle = in9To3 && isWorkSite,
                requiresLocationConfirmationAfter4Pm = after4 && !confirmedByUser,
                statusMessage = "${matched.placeName} (${matched.category.name}) · Verified ($accTxt)"
            )
        } else if (uncertainPlace != null) {
            val boundary = uncertainPlace!!
            LocationEvaluation(
                state = LocationState.GPS_INACCURATE,
                matchedPlace = null,
                distanceMeters = uncertainDist,
                accuracyMeters = accuracyMeters,
                latitude = latitude,
                longitude = longitude,
                in9AmTo3PmWindow = in9To3,
                after3PmIst = after3,
                after4PmIst = after4,
                allowLiveDrinkingWithoutTransparentBottle = false,
                requiresLocationConfirmationAfter4Pm = after4,
                statusMessage = "Geofence boundary uncertain at ${boundary.placeName}: distance ${uncertainDist.toInt()}m ± ${accuracyMeters.toInt()}m; no location-based credit until a clearer fix."
            )
        } else {
            val distText = if (nearestDist < Double.MAX_VALUE) String.format(Locale.US, "~%.0fm from nearest place", nearestDist) else "No confirmed places"
            LocationEvaluation(
                state = LocationState.OUTSIDE_CONFIRMED_PLACE,
                matchedPlace = null,
                distanceMeters = if (nearestDist < Double.MAX_VALUE) nearestDist else null,
                accuracyMeters = accuracyMeters,
                latitude = latitude,
                longitude = longitude,
                in9AmTo3PmWindow = in9To3,
                after3PmIst = after3,
                after4PmIst = after4,
                allowLiveDrinkingWithoutTransparentBottle = false,
                requiresLocationConfirmationAfter4Pm = after4 && !confirmedByUser,
                statusMessage = "Outside confirmed places ($distText)"
            )
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun configuredMaxGpsAccuracyMeters(context: Context): Double {
        val configured = runCatching {
            StrictRecordsLocalDb.getInstance(context.applicationContext)
                .getConfigValue("max_usable_gps_accuracy_meters", DEFAULT_MAX_GPS_ACCURACY_METERS.toString())
                .toDouble()
        }.getOrNull()
        return configured?.takeIf { it.isFinite() && it in 1.0..5000.0 } ?: DEFAULT_MAX_GPS_ACCURACY_METERS
    }

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun getSavedPlaces(context: Context): List<VerifiedPlace> {
        val raw = prefs(context).getString(KEY_PLACES_JSON, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val fromPrefs = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { VerifiedPlace.fromJson(it) }
        }
        if (fromPrefs.isNotEmpty()) return fromPrefs
        // Cold-restart fallback from SQLite system_config mirror if prefs cleared
        val mirrorRaw = runCatching {
            StrictRecordsLocalDb.getInstance(context.applicationContext).getConfigValue("global_verified_places_json", "")
        }.getOrNull().orEmpty()
        if (mirrorRaw.isNotBlank()) {
            val mArr = runCatching { JSONArray(mirrorRaw) }.getOrDefault(JSONArray())
            val fromDb = (0 until mArr.length()).mapNotNull { i -> mArr.optJSONObject(i)?.let { VerifiedPlace.fromJson(it) } }
            if (fromDb.isNotEmpty()) {
                prefs(context).edit().putString(KEY_PLACES_JSON, mArr.toString()).apply()
                return fromDb
            }
        }
        return emptyList()
    }

    fun getPlacesByCategory(context: Context, vararg categories: PlaceCategory): List<VerifiedPlace> {
        val allowed = categories.toSet()
        return getSavedPlaces(context).filter { it.category in allowed }
    }

    fun hasConfirmedCollege(context: Context): Boolean =
        getSavedPlaces(context).any { it.category == PlaceCategory.COLLEGE && it.isConfirmed() }

    data class PendingPlaceSyncOp(
        val operationId: String,
        val placeId: String,
        val action: String, // "UPSERT" or "DELETE"
        val uid: String = "",
        val originalConfirmedAtUtc: String = "",
        val originalCapturedAtMs: Long = 0L,
        val originalAccuracyMeters: Double? = null,
        val createdAtMs: Long = System.currentTimeMillis(),
        val lastAttemptAtMs: Long = 0L,
        val lastError: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("operation_id", operationId)
            put("place_id", placeId)
            put("action", action)
            if (uid.isNotBlank()) put("uid", uid)
            if (originalConfirmedAtUtc.isNotBlank()) put("original_confirmed_at_utc", originalConfirmedAtUtc)
            if (originalCapturedAtMs > 0L) put("original_captured_at_ms", originalCapturedAtMs)
            if (originalAccuracyMeters != null) put("original_accuracy_meters", originalAccuracyMeters)
            put("created_at_ms", createdAtMs)
            if (lastAttemptAtMs > 0L) put("last_attempt_at_ms", lastAttemptAtMs)
            if (lastError.isNotBlank()) put("last_error", lastError)
        }

        companion object {
            fun fromJson(obj: JSONObject?): PendingPlaceSyncOp? {
                if (obj == null) return null
                val placeId = obj.optString("place_id").trim()
                if (placeId.isBlank()) return null
                val action = obj.optString("action", "UPSERT").trim().uppercase(Locale.US)
                    .takeIf { it == "UPSERT" || it == "DELETE" } ?: "UPSERT"
                val origUtc = obj.optString("original_confirmed_at_utc", "")
                val opId = obj.optString("operation_id").trim().ifBlank {
                    buildStableOperationId(action, placeId, origUtc, 1)
                }
                return PendingPlaceSyncOp(
                    operationId = opId,
                    placeId = placeId,
                    action = action,
                    uid = obj.optString("uid", "").trim(),
                    originalConfirmedAtUtc = origUtc,
                    originalCapturedAtMs = obj.optLong("original_captured_at_ms", 0L),
                    originalAccuracyMeters = if (obj.has("original_accuracy_meters") && !obj.isNull("original_accuracy_meters")) {
                        obj.optDouble("original_accuracy_meters")
                    } else null,
                    createdAtMs = obj.optLong("created_at_ms", System.currentTimeMillis()),
                    lastAttemptAtMs = obj.optLong("last_attempt_at_ms", 0L),
                    lastError = obj.optString("last_error", "")
                )
            }
        }
    }

    data class PendingSyncRetryResult(
        val success: Boolean,
        val syncedCount: Int,
        val remainingPendingCount: Int,
        val statusMessage: String,
        val errorMessage: String = ""
    )

    fun buildStableOperationId(
        action: String,
        placeId: String,
        originalConfirmedAtUtc: String = "",
        version: Int = 1
    ): String {
        val normalizedAction = action.trim().uppercase(Locale.US).ifBlank { "UPSERT" }
        val cleanPlaceId = placeId.trim().replace(Regex("[^A-Za-z0-9_-]"), "_")
        val anchor = originalConfirmedAtUtc.trim().replace(Regex("[^0-9TZ]"), "").ifBlank { "v${version.coerceAtLeast(1)}" }
        return "place_op_${normalizedAction.lowercase(Locale.US)}_${cleanPlaceId}_${anchor}_v${version.coerceAtLeast(1)}"
    }

    fun formatEpochMsToUtcIso(epochMs: Long): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return fmt.format(java.util.Date(epochMs))
    }

    fun pendingSyncCount(context: Context): Int = getPendingSyncOps(context).size

    fun getPendingSyncOps(context: Context): List<PendingPlaceSyncOp> {
        val raw = prefs(context).getString(KEY_PENDING_SYNC_OPS_JSON, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val opsByKey = LinkedHashMap<String, PendingPlaceSyncOp>()
        for (i in 0 until arr.length()) {
            val op = PendingPlaceSyncOp.fromJson(arr.optJSONObject(i)) ?: continue
            opsByKey[op.placeId] = op
        }

        // Adopt any legacy raw ID sets so pre-existing stuck "Cloud sync pending (1)" entries
        // are promoted into structured idempotent operations without losing original timestamps.
        val legacyUpserts = getStringSetCopy(context, KEY_PENDING_UPSERT_IDS)
        val legacyDeletes = getStringSetCopy(context, KEY_PENDING_DELETE_IDS)
        var migrated = false
        if (legacyUpserts.isNotEmpty() || legacyDeletes.isNotEmpty()) {
            val savedById = getSavedPlaces(context).associateBy { it.placeId }
            val currentUid = runCatching { FirebaseAuthManager.currentUserId(context).trim() }.getOrDefault("")
            legacyUpserts.forEach { pid ->
                if (!opsByKey.containsKey(pid)) {
                    val place = savedById[pid]
                    if (place != null) {
                        val origUtc = place.confirmedAtUtc.ifBlank {
                            if (place.capturedAtMs > 0L) formatEpochMsToUtcIso(place.capturedAtMs) else ""
                        }
                        opsByKey[pid] = PendingPlaceSyncOp(
                            operationId = buildStableOperationId("UPSERT", pid, origUtc, place.version),
                            placeId = pid,
                            action = "UPSERT",
                            uid = currentUid,
                            originalConfirmedAtUtc = origUtc,
                            originalCapturedAtMs = place.capturedAtMs,
                            originalAccuracyMeters = place.gpsAccuracyMeters
                        )
                        migrated = true
                    } else {
                        migrated = true
                    }
                }
            }
            legacyDeletes.forEach { pid ->
                if (!opsByKey.containsKey(pid)) {
                    opsByKey[pid] = PendingPlaceSyncOp(
                        operationId = buildStableOperationId("DELETE", pid, "", 1),
                        placeId = pid,
                        action = "DELETE",
                        uid = currentUid
                    )
                    migrated = true
                }
            }
        }
        val list = opsByKey.values.toList()
        if (migrated) {
            savePendingSyncOps(context, list)
        }
        return list
    }

    private fun savePendingSyncOps(context: Context, ops: List<PendingPlaceSyncOp>) {
        val arr = JSONArray()
        val upserts = mutableSetOf<String>()
        val deletes = mutableSetOf<String>()
        ops.forEach { op ->
            arr.put(op.toJson())
            if (op.action == "DELETE") deletes.add(op.placeId) else upserts.add(op.placeId)
        }
        prefs(context).edit()
            .putString(KEY_PENDING_SYNC_OPS_JSON, arr.toString())
            .putStringSet(KEY_PENDING_UPSERT_IDS, upserts)
            .putStringSet(KEY_PENDING_DELETE_IDS, deletes)
            .apply()
    }

    private fun upsertPendingSyncOp(context: Context, op: PendingPlaceSyncOp) {
        val existing = getPendingSyncOps(context).filterNot { it.placeId == op.placeId }.toMutableList()
        existing.add(op)
        savePendingSyncOps(context, existing)
    }

    private fun removePendingSyncOp(context: Context, placeId: String) {
        val remaining = getPendingSyncOps(context).filterNot { it.placeId == placeId }
        savePendingSyncOps(context, remaining)
    }

    /**
     * Marks a verified place sync operation as synchronized ONLY after confirmed backend or
     * Firestore server acknowledgement. Preserves original GPS coordinates, timestamp, and accuracy.
     */
    fun onCloudPlaceSyncAcknowledged(
        context: Context,
        placeId: String,
        isDelete: Boolean = false,
        operationId: String = ""
    ) {
        if (placeId.isBlank()) return
        val app = context.applicationContext
        val existingOps = getPendingSyncOps(app)
        val matching = existingOps.firstOrNull { it.placeId == placeId }
        if (matching != null) {
            // If an explicit operationId was supplied and does not match a newer queued mutation,
            // only clear if it matches or if the legacy queue had no conflicting newer op.
            if (operationId.isBlank() || matching.operationId == operationId || !operationId.startsWith("place_op_")) {
                removePendingSyncOp(app, placeId)
            }
        } else {
            // Ensure legacy sets are also clean
            markPendingUpsert(app, placeId, pending = false)
            markPendingDelete(app, placeId, pending = false)
        }
        if (!isDelete) {
            val currentList = getSavedPlaces(app).toMutableList()
            val idx = currentList.indexOfFirst { it.placeId == placeId }
            if (idx >= 0) {
                val p = currentList[idx]
                if (p.hasValidCoordinates() && p.confirmationStatus.equals("SAVED_OFFLINE", ignoreCase = true)) {
                    currentList[idx] = p.copy(
                        confirmationStatus = "CONFIRMED",
                        validationState = PlaceValidationState.VALIDATION_COMPLETE.name
                    )
                    savePlacesLocal(app, currentList)
                }
            }
        }
    }

    fun savePlacesLocal(context: Context, places: List<VerifiedPlace>) {
        val arr = JSONArray()
        places.forEach { arr.put(it.toJson()) }
        val encoded = arr.toString()
        prefs(context).edit().putString(KEY_PLACES_JSON, encoded).apply()
        runCatching {
            StrictRecordsLocalDb.getInstance(context.applicationContext).setConfigValue("global_verified_places_json", encoded)
        }
    }

    fun formatUtcNowIso(): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return fmt.format(java.util.Date())
    }

    fun formatIstDisplay(utcOrIso: String?): String {
        val raw = utcOrIso.orEmpty().trim()
        if (raw.isBlank()) return "Not yet recorded"
        val istZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        val outFmt = java.text.SimpleDateFormat("dd MMM, hh:mm a 'IST'", Locale.US).apply { timeZone = istZone }
        val parsers = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (pat in parsers) {
            val parsed = runCatching {
                val df = java.text.SimpleDateFormat(pat, Locale.US)
                if (pat.endsWith("'Z'")) df.timeZone = java.util.TimeZone.getTimeZone("UTC")
                else df.timeZone = istZone
                df.parse(raw)
            }.getOrNull()
            if (parsed != null) return outFmt.format(parsed)
        }
        return raw
    }

    fun recordLastVerificationSummary(
        context: Context,
        placeName: String,
        placeId: String,
        status: GlobalLocationStatus,
        accuracyMeters: Double?,
        timestampUtc: String = formatUtcNowIso()
    ) {
        val obj = JSONObject().apply {
            put("place_name", placeName)
            put("place_id", placeId)
            put("status", status.name)
            if (accuracyMeters != null) put("accuracy_meters", accuracyMeters)
            put("verified_at_utc", timestampUtc)
            put("verified_at_ist", formatIstDisplay(timestampUtc))
        }
        prefs(context).edit().putString(KEY_LAST_VERIFIED_JSON, obj.toString()).apply()
    }

    fun getLastVerificationSummary(context: Context): JSONObject? {
        val raw = prefs(context).getString(KEY_LAST_VERIFIED_JSON, "") ?: ""
        val summary = raw.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        // Older builds wrote a verification summary at the same moment a place was
        // registered. That is registration history, not a fresh live GPS check.
        val registered = getSavedPlaces(context).firstOrNull { it.placeId == summary.optString("place_id") }
        val verifiedMs = parseUtcEpoch(summary.optString("verified_at_utc"))
        val confirmedMs = parseUtcEpoch(registered?.confirmedAtUtc.orEmpty())
        if (registered != null && verifiedMs > 0L && confirmedMs > 0L && kotlin.math.abs(verifiedMs - confirmedMs) <= 5_000L) {
            prefs(context).edit().remove(KEY_LAST_VERIFIED_JSON).apply()
            return null
        }
        return summary
    }

    private fun parseUtcEpoch(raw: String): Long = runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
            isLenient = false
        }.parse(raw)?.time ?: 0L
    }.getOrDefault(0L)

    fun getSelectedPlaceId(context: Context): String =
        prefs(context).getString(KEY_SELECTED_PLACE_ID, "").orEmpty()

    fun setSelectedPlaceId(context: Context, placeId: String) {
        prefs(context).edit().putString(KEY_SELECTED_PLACE_ID, placeId).apply()
    }

    private fun getStringSetCopy(context: Context, key: String): MutableSet<String> =
        (prefs(context).getStringSet(key, emptySet()) ?: emptySet()).toMutableSet()

    private fun markPendingUpsert(context: Context, placeId: String, pending: Boolean) {
        if (!pending) {
            removePendingSyncOp(context, placeId)
            return
        }
        val place = getSavedPlaces(context).firstOrNull { it.placeId == placeId }
        val origUtc = place?.confirmedAtUtc.orEmpty().ifBlank {
            if ((place?.capturedAtMs ?: 0L) > 0L) formatEpochMsToUtcIso(place!!.capturedAtMs) else ""
        }
        val uid = runCatching { FirebaseAuthManager.currentUserId(context).trim() }.getOrDefault("")
        val existing = getPendingSyncOps(context).firstOrNull { it.placeId == placeId && it.action == "UPSERT" }
        val op = PendingPlaceSyncOp(
            operationId = existing?.operationId ?: buildStableOperationId("UPSERT", placeId, origUtc, place?.version ?: 1),
            placeId = placeId,
            action = "UPSERT",
            uid = existing?.uid?.ifBlank { uid } ?: uid,
            originalConfirmedAtUtc = existing?.originalConfirmedAtUtc?.ifBlank { origUtc } ?: origUtc,
            originalCapturedAtMs = existing?.originalCapturedAtMs?.takeIf { it > 0L } ?: (place?.capturedAtMs ?: 0L),
            originalAccuracyMeters = existing?.originalAccuracyMeters ?: place?.gpsAccuracyMeters,
            createdAtMs = existing?.createdAtMs ?: System.currentTimeMillis(),
            lastAttemptAtMs = existing?.lastAttemptAtMs ?: 0L,
            lastError = existing?.lastError.orEmpty()
        )
        upsertPendingSyncOp(context, op)
    }

    private fun markPendingDelete(context: Context, placeId: String, pending: Boolean) {
        if (!pending) {
            removePendingSyncOp(context, placeId)
            return
        }
        val uid = runCatching { FirebaseAuthManager.currentUserId(context).trim() }.getOrDefault("")
        val existing = getPendingSyncOps(context).firstOrNull { it.placeId == placeId && it.action == "DELETE" }
        val op = PendingPlaceSyncOp(
            operationId = existing?.operationId ?: buildStableOperationId("DELETE", placeId, "", 1),
            placeId = placeId,
            action = "DELETE",
            uid = existing?.uid?.ifBlank { uid } ?: uid,
            createdAtMs = existing?.createdAtMs ?: System.currentTimeMillis(),
            lastAttemptAtMs = existing?.lastAttemptAtMs ?: 0L,
            lastError = existing?.lastError.orEmpty()
        )
        upsertPendingSyncOp(context, op)
    }

    fun saveOrUpdatePlaceWithBackend(
        context: Context,
        place: VerifiedPlace
    ): Pair<Boolean, String> {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val reg = db.getDeviceRegistration()
        val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
        val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
        val preservedConfirmedAtUtc = place.confirmedAtUtc.ifBlank {
            if (place.capturedAtMs > 0L) formatEpochMsToUtcIso(place.capturedAtMs) else formatUtcNowIso()
        }
        val normalizedPlace = if (place.deviceId == "android_phone" || place.deviceId.isBlank()) {
            place.copy(
                deviceId = devId,
                confirmedAtUtc = preservedConfirmedAtUtc
            )
        } else {
            place.copy(
                confirmedAtUtc = preservedConfirmedAtUtc
            )
        }
        val stableOpId = buildStableOperationId(
            action = "UPSERT",
            placeId = normalizedPlace.placeId,
            originalConfirmedAtUtc = normalizedPlace.confirmedAtUtc,
            version = normalizedPlace.version
        )
        val authUid = runCatching { FirebaseAuthManager.currentUserId(app).trim() }.getOrDefault("")
        var finalPlace = normalizedPlace
        var syncedOnline = false

        if (endpoint.isNotBlank() && normalizedPlace.hasValidCoordinates()) {
            val devToken = reg?.optString("device_token", "").orEmpty()
            var clientRejectedErr: String? = null
            runCatching {
                val conn = (URL("$endpoint/api/places/confirm").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 7000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("X-Device-Id", devId)
                    setRequestProperty("X-Idempotency-Key", stableOpId)
                    if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                }
                val payload = normalizedPlace.toJson().apply {
                    put("operation_id", stableOpId)
                    if (authUid.isNotBlank()) put("auth_uid", authUid)
                }
                conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val txt = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                conn.disconnect()
                val obj = runCatching { JSONObject(txt) }.getOrNull()
                if (code in 200..299 && obj?.optBoolean("success", false) == true) {
                    obj.optJSONObject("place")?.let { VerifiedPlace.fromJson(it) }?.let { serverPlace ->
                        // Preserve original GPS verification timestamp, accuracy, and coordinates
                        finalPlace = serverPlace.copy(
                            confirmedAt = serverPlace.confirmedAt.ifBlank { normalizedPlace.confirmedAt },
                            confirmedAtUtc = normalizedPlace.confirmedAtUtc,
                            capturedAtMs = if (normalizedPlace.capturedAtMs > 0L) normalizedPlace.capturedAtMs else serverPlace.capturedAtMs,
                            gpsAccuracyMeters = normalizedPlace.gpsAccuracyMeters ?: serverPlace.gpsAccuracyMeters
                        )
                    }
                    syncedOnline = true
                } else if (code in 400..499) {
                    clientRejectedErr = obj?.optString("error")?.ifBlank { null } ?: "Rejected place confirmation ($code)."
                }
            }
            if (clientRejectedErr != null) {
                return false to clientRejectedErr!!
            }
        }

        finalPlace = when {
            syncedOnline && finalPlace.hasValidCoordinates() -> finalPlace.copy(
                confirmationStatus = "CONFIRMED",
                validationState = PlaceValidationState.VALIDATION_COMPLETE.name
            )
            finalPlace.hasValidCoordinates() -> finalPlace.copy(
                confirmationStatus = "SAVED_OFFLINE",
                validationState = PlaceValidationState.SAVED_OFFLINE.name
            )
            else -> finalPlace.copy(
                confirmationStatus = "UNRESOLVED_OFFLINE",
                validationState = PlaceValidationState.SAVED_OFFLINE.name
            )
        }

        val existingLocal = getSavedPlaces(app).firstOrNull { it.placeId == finalPlace.placeId }
        val bumpedVer = if (!syncedOnline && existingLocal != null) {
            (maxOf(existingLocal.version, finalPlace.version) + 1)
        } else {
            finalPlace.version.coerceAtLeast(1)
        }
        finalPlace = finalPlace.copy(version = bumpedVer)

        val finalOpId = buildStableOperationId(
            action = "UPSERT",
            placeId = finalPlace.placeId,
            originalConfirmedAtUtc = finalPlace.confirmedAtUtc,
            version = finalPlace.version
        )

        val current = getSavedPlaces(app).filterNot { it.placeId == finalPlace.placeId }.toMutableList()
        current.add(0, finalPlace)
        savePlacesLocal(app, current)
        if (finalPlace.isConfirmed()) {
            setSelectedPlaceId(app, finalPlace.placeId)
        }
        if (!syncedOnline) {
            upsertPendingSyncOp(
                app,
                PendingPlaceSyncOp(
                    operationId = finalOpId,
                    placeId = finalPlace.placeId,
                    action = "UPSERT",
                    uid = authUid,
                    originalConfirmedAtUtc = finalPlace.confirmedAtUtc,
                    originalCapturedAtMs = finalPlace.capturedAtMs,
                    originalAccuracyMeters = finalPlace.gpsAccuracyMeters
                )
            )
            runCatching {
                db.enqueueSyncEvent(
                    "LOCATION_PLACE_UPSERT",
                    finalPlace.toJson().put("operation_id", finalOpId),
                    app,
                    idempotencyKey = finalOpId
                )
            }
        } else {
            onCloudPlaceSyncAcknowledged(app, finalPlace.placeId, isDelete = false, operationId = finalOpId)
        }
        runCatching {
            if (finalPlace.hasValidCoordinates()) {
                FirebaseFirestoreSyncEngine.enqueueVerifiedPlace(app, finalPlace)
            }
        }
        return true to when {
            syncedOnline -> "Place '${finalPlace.placeName}' registered & synced. Run a fresh GPS check to verify your current location."
            finalPlace.hasValidCoordinates() -> "SAVED_OFFLINE: '${finalPlace.placeName}' GPS coordinates saved locally & queued for sync."
            else -> "SAVED_OFFLINE (Pending GPS/Resolution): '${finalPlace.placeName}' stored locally without GPS verification."
        }
    }

    fun deletePlaceWithBackend(context: Context, placeId: String): Pair<Boolean, String> {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val reg = db.getDeviceRegistration()
        val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
        val stableOpId = buildStableOperationId("DELETE", placeId, "", 1)
        val authUid = runCatching { FirebaseAuthManager.currentUserId(app).trim() }.getOrDefault("")
        var syncedDelete = false
        if (endpoint.isNotBlank()) {
            val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
            val devToken = reg?.optString("device_token", "").orEmpty()
            runCatching {
                val conn = (URL("$endpoint/api/places/delete").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4000
                    readTimeout = 5000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("X-Device-Id", devId)
                    setRequestProperty("X-Idempotency-Key", stableOpId)
                    if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                }
                conn.outputStream.use {
                    it.write(
                        JSONObject()
                            .put("place_id", placeId)
                            .put("account_id", "user_lok")
                            .put("operation_id", stableOpId)
                            .toString()
                            .toByteArray(Charsets.UTF_8)
                    )
                }
                val rc = conn.responseCode
                syncedDelete = rc in 200..299 || rc == 404
                conn.disconnect()
            }
        }
        val remaining = getSavedPlaces(app).filterNot { it.placeId == placeId }
        savePlacesLocal(app, remaining)
        if (getSelectedPlaceId(app) == placeId) {
            setSelectedPlaceId(app, remaining.firstOrNull()?.placeId.orEmpty())
        }
        if (!syncedDelete) {
            upsertPendingSyncOp(
                app,
                PendingPlaceSyncOp(
                    operationId = stableOpId,
                    placeId = placeId,
                    action = "DELETE",
                    uid = authUid
                )
            )
            runCatching {
                db.enqueueSyncEvent(
                    "LOCATION_PLACE_DELETE",
                    JSONObject()
                        .put("place_id", placeId)
                        .put("account_id", "user_lok")
                        .put("operation_id", stableOpId),
                    app,
                    idempotencyKey = stableOpId
                )
            }
        } else {
            onCloudPlaceSyncAcknowledged(app, placeId, isDelete = true, operationId = stableOpId)
        }
        runCatching {
            FirebaseFirestoreSyncEngine.enqueueVerifiedPlaceDelete(app, placeId)
        }
        return true to if (syncedDelete) "Place removed & synced." else "Place removed locally (awaiting sync)."
    }

    private fun pushPendingChangesToBackend(context: Context, endpoint: String, devId: String, devToken: String) {
        val pendingOps = getPendingSyncOps(context)
        if (pendingOps.isEmpty()) return
        val currentList = getSavedPlaces(context).toMutableList()
        val localById = currentList.associateBy { it.placeId }
        val nowMs = System.currentTimeMillis()

        pendingOps.forEach { op ->
            if (op.action == "DELETE") {
                runCatching {
                    val conn = (URL("$endpoint/api/places/delete").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 4000
                        readTimeout = 5000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("X-Device-Id", devId)
                        setRequestProperty("X-Idempotency-Key", op.operationId)
                        if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                    }
                    conn.outputStream.use {
                        it.write(
                            JSONObject()
                                .put("place_id", op.placeId)
                                .put("account_id", "user_lok")
                                .put("operation_id", op.operationId)
                                .toString()
                                .toByteArray(Charsets.UTF_8)
                        )
                    }
                    val rc = conn.responseCode
                    conn.disconnect()
                    if (rc in 200..299 || rc == 404) {
                        onCloudPlaceSyncAcknowledged(context, op.placeId, isDelete = true, operationId = op.operationId)
                    } else {
                        upsertPendingSyncOp(context, op.copy(lastAttemptAtMs = nowMs, lastError = "Backend delete HTTP $rc"))
                    }
                }.onFailure { err ->
                    upsertPendingSyncOp(context, op.copy(lastAttemptAtMs = nowMs, lastError = err.message.orEmpty().take(120)))
                }
                return@forEach
            }

            val p = localById[op.placeId]
            if (p == null) {
                removePendingSyncOp(context, op.placeId)
            } else if (!p.hasValidCoordinates()) {
                // Offline unresolved typed name: resolve place metadata online without forging GPS confirmation.
                val resolved = searchPlaceCandidates(context, p.resolvedFromQuery.ifBlank { p.placeName }).firstOrNull()
                if (resolved != null) {
                    val idx = currentList.indexOfFirst { it.placeId == op.placeId }
                    if (idx >= 0) {
                        currentList[idx] = p.copy(
                            placeName = resolved.placeName.ifBlank { p.placeName },
                            address = p.address.ifBlank { resolved.address },
                            validationState = PlaceValidationState.PLACE_NAME_RESOLVED.name
                        )
                        savePlacesLocal(context, currentList)
                    }
                    removePendingSyncOp(context, op.placeId)
                }
            } else {
                // Preserve original GPS verification timestamp & accuracy across retries
                val preservedUtc = op.originalConfirmedAtUtc.ifBlank { p.confirmedAtUtc }
                val preservedCapturedMs = if (op.originalCapturedAtMs > 0L) op.originalCapturedAtMs else p.capturedAtMs
                val preservedAccuracy = op.originalAccuracyMeters ?: p.gpsAccuracyMeters
                val outboundPlace = p.copy(
                    confirmationStatus = "CONFIRMED",
                    confirmedAtUtc = preservedUtc,
                    capturedAtMs = preservedCapturedMs,
                    gpsAccuracyMeters = preservedAccuracy
                )
                runCatching {
                    val conn = (URL("$endpoint/api/places/confirm").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 5000
                        readTimeout = 7000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("X-Device-Id", devId)
                        setRequestProperty("X-Idempotency-Key", op.operationId)
                        if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                    }
                    val payload = outboundPlace.toJson().apply {
                        put("operation_id", op.operationId)
                        if (op.uid.isNotBlank()) put("auth_uid", op.uid)
                    }
                    conn.outputStream.use {
                        it.write(payload.toString().toByteArray(Charsets.UTF_8))
                    }
                    val rc = conn.responseCode
                    val respTxt = (if (rc in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    conn.disconnect()
                    val respObj = runCatching { JSONObject(respTxt) }.getOrNull()
                    val acknowledged = rc in 200..299 && (respObj == null || respObj.optBoolean("success", true))
                    if (acknowledged) {
                        val syncedObj = respObj?.optJSONObject("place")
                        val idx = currentList.indexOfFirst { it.placeId == op.placeId }
                        if (idx >= 0) {
                            val serverUpdated = syncedObj?.let(VerifiedPlace::fromJson)
                            val updated = (serverUpdated ?: outboundPlace).copy(
                                confirmationStatus = "CONFIRMED",
                                validationState = PlaceValidationState.VALIDATION_COMPLETE.name,
                                confirmedAt = p.confirmedAt,
                                confirmedAtUtc = preservedUtc,
                                capturedAtMs = preservedCapturedMs,
                                gpsAccuracyMeters = preservedAccuracy
                            )
                            currentList[idx] = updated
                            savePlacesLocal(context, currentList)
                        }
                        onCloudPlaceSyncAcknowledged(context, op.placeId, isDelete = false, operationId = op.operationId)
                    } else {
                        upsertPendingSyncOp(context, op.copy(lastAttemptAtMs = nowMs, lastError = "Backend confirm HTTP $rc"))
                    }
                }.onFailure { err ->
                    upsertPendingSyncOp(context, op.copy(lastAttemptAtMs = nowMs, lastError = err.message.orEmpty().take(120)))
                }
            }
        }
    }

    /**
     * Retries all pending verified place sync operations against the PC backend (if configured)
     * and Cloud Firestore (requiring a verified authenticated UID). Marks synchronized ONLY after
     * confirmed server/Firestore acknowledgement. Preserves original GPS timestamps & accuracy.
     */
    fun retryPendingSyncBlocking(context: Context): PendingSyncRetryResult {
        val app = context.applicationContext
        val beforeOps = getPendingSyncOps(app)
        val beforeCount = beforeOps.size
        if (beforeCount == 0) {
            return PendingSyncRetryResult(
                success = true,
                syncedCount = 0,
                remainingPendingCount = 0,
                statusMessage = "All places are already synced."
            )
        }
        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) {
            val nowMs = System.currentTimeMillis()
            beforeOps.forEach { op ->
                upsertPendingSyncOp(app, op.copy(lastAttemptAtMs = nowMs, lastError = "No internet connection"))
            }
            return PendingSyncRetryResult(
                success = false,
                syncedCount = 0,
                remainingPendingCount = beforeCount,
                statusMessage = "Offline — unable to sync $beforeCount pending place(s).",
                errorMessage = "No internet connection"
            )
        }

        val db = StrictRecordsLocalDb.getInstance(app)
        val reg = db.getDeviceRegistration()
        val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
        if (endpoint.isNotBlank()) {
            val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
            val devToken = reg?.optString("device_token", "").orEmpty()
            pushPendingChangesToBackend(app, endpoint, devId, devToken)
        }

        // Push any still-pending operations to Cloud Firestore with verified authenticated UID
        val remainingBeforeCloud = getPendingSyncOps(app)
        var cloudError = ""
        if (remainingBeforeCloud.isNotEmpty()) {
            val cloudEnabled = runCatching { FirebaseConfig.isCloudSyncEnabled(app) }.getOrDefault(false)
            val signedIn = runCatching { FirebaseAuthManager.isSignedIn(app) }.getOrDefault(false)
            val currentUid = runCatching { FirebaseAuthManager.currentUserId(app).trim() }.getOrDefault("")
            val nowMs = System.currentTimeMillis()

            if (!cloudEnabled) {
                cloudError = "Cloud sync is disabled"
                remainingBeforeCloud.forEach { op ->
                    upsertPendingSyncOp(app, op.copy(lastAttemptAtMs = nowMs, lastError = cloudError))
                }
            } else if (!signedIn || currentUid.isBlank()) {
                cloudError = "Sign in required to sync pending places"
                remainingBeforeCloud.forEach { op ->
                    upsertPendingSyncOp(app, op.copy(lastAttemptAtMs = nowMs, lastError = cloudError))
                }
            } else {
                val savedById = getSavedPlaces(app).associateBy { it.placeId }
                var enqueuedAny = false
                remainingBeforeCloud.forEach { op ->
                    if (op.uid.isNotBlank() && op.uid != currentUid) {
                        cloudError = "Authenticated account mismatch for pending place"
                        upsertPendingSyncOp(app, op.copy(lastAttemptAtMs = nowMs, lastError = cloudError))
                        return@forEach
                    }
                    val boundOp = if (op.uid.isBlank()) op.copy(uid = currentUid, lastAttemptAtMs = nowMs) else op.copy(lastAttemptAtMs = nowMs)
                    upsertPendingSyncOp(app, boundOp)
                    if (boundOp.action == "DELETE") {
                        runCatching {
                            FirebaseFirestoreSyncEngine.enqueueVerifiedPlaceDelete(app, boundOp.placeId)
                            enqueuedAny = true
                        }
                    } else {
                        val localPlace = savedById[boundOp.placeId]
                        if (localPlace != null && localPlace.hasValidCoordinates()) {
                            // Never fabricate coordinates or replace original GPS verification timestamp/accuracy
                            val preservedPlace = localPlace.copy(
                                confirmedAtUtc = boundOp.originalConfirmedAtUtc.ifBlank { localPlace.confirmedAtUtc },
                                capturedAtMs = if (boundOp.originalCapturedAtMs > 0L) boundOp.originalCapturedAtMs else localPlace.capturedAtMs,
                                gpsAccuracyMeters = boundOp.originalAccuracyMeters ?: localPlace.gpsAccuracyMeters
                            )
                            runCatching {
                                FirebaseFirestoreSyncEngine.enqueueVerifiedPlace(app, preservedPlace)
                                enqueuedAny = true
                            }
                        } else if (localPlace == null) {
                            removePendingSyncOp(app, boundOp.placeId)
                        }
                    }
                }
                if (enqueuedAny) {
                    val syncedCloud = runCatching {
                        FirebaseFirestoreSyncEngine.syncNowBlocking(app, reason = "retry_verified_places")
                    }.getOrDefault(false)
                    if (!syncedCloud) {
                        cloudError = runCatching {
                            db.getConfigValue("last_sync_error", "").ifBlank { "Cloud sync awaiting server acknowledgement" }
                        }.getOrDefault("Cloud sync awaiting server acknowledgement")
                    }
                }
            }
        }

        val afterCount = pendingSyncCount(app)
        val syncedCount = (beforeCount - afterCount).coerceAtLeast(0)
        return if (afterCount == 0) {
            PendingSyncRetryResult(
                success = true,
                syncedCount = syncedCount,
                remainingPendingCount = 0,
                statusMessage = if (syncedCount > 0) "Synced $syncedCount place(s) to cloud." else "All places synced."
            )
        } else {
            val detail = cloudError.ifBlank {
                getPendingSyncOps(app).firstOrNull()?.lastError.orEmpty()
            }.ifBlank { "Awaiting server acknowledgement" }
            PendingSyncRetryResult(
                success = false,
                syncedCount = syncedCount,
                remainingPendingCount = afterCount,
                statusMessage = "Sync pending ($afterCount): $detail",
                errorMessage = detail
            )
        }
    }

    fun retryPendingSyncAsync(
        context: Context,
        onComplete: (PendingSyncRetryResult) -> Unit
    ) {
        val app = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            val result = runCatching {
                retryPendingSyncBlocking(app)
            }.getOrElse { err ->
                PendingSyncRetryResult(
                    success = false,
                    syncedCount = 0,
                    remainingPendingCount = pendingSyncCount(app),
                    statusMessage = "Sync retry failed: ${err.message ?: "unexpected error"}",
                    errorMessage = err.message ?: "unexpected error"
                )
            }
            mainHandler.post { onComplete(result) }
        }.start()
    }

    fun syncPlacesFromBackend(context: Context): List<VerifiedPlace> {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val reg = db.getDeviceRegistration()
        val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
        if (endpoint.isNotBlank()) {
            val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
            val devToken = reg?.optString("device_token", "").orEmpty()
            pushPendingChangesToBackend(app, endpoint, devId, devToken)
            val stillPending = pendingSyncCount(app) > 0
            runCatching {
                val conn = (URL("$endpoint/api/places?account_id=user_lok").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("X-Device-Id", devId)
                    if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                }
                if (conn.responseCode in 200..299 && !stillPending) {
                    val obj = JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
                    val arr = obj.optJSONArray("places")
                    if (arr != null) {
                        val parsed = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(VerifiedPlace::fromJson) }
                        savePlacesLocal(app, parsed)
                        conn.disconnect()
                        return parsed
                    }
                }
                conn.disconnect()
            }
        }
        if (pendingSyncCount(app) > 0 && HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) {
            runCatching { retryPendingSyncBlocking(app) }
        }
        return getSavedPlaces(app)
    }

    fun getDefaultGeofenceRadiusMeters(context: Context): Double {
        val raw = prefs(context).getString(KEY_DEFAULT_RADIUS_M, "")
            .orEmpty()
            .ifBlank {
                runCatching {
                    StrictRecordsLocalDb.getInstance(context.applicationContext)
                        .getConfigValue("default_geofence_radius_meters", "")
                }.getOrNull().orEmpty()
            }
        return raw.toDoubleOrNull()?.takeIf { it in 50.0..5000.0 } ?: DEFAULT_GEOFENCE_RADIUS_METERS
    }

    fun setDefaultGeofenceRadiusMeters(context: Context, radiusMeters: Double): Double {
        val clamped = radiusMeters.coerceIn(50.0, 5000.0)
        prefs(context).edit().putString(KEY_DEFAULT_RADIUS_M, clamped.toString()).apply()
        runCatching {
            val app = context.applicationContext
            val db = StrictRecordsLocalDb.getInstance(app)
            db.setConfigValue("default_geofence_radius_meters", clamped.toString())
            val reg = db.getDeviceRegistration()
            val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
            if (endpoint.isNotBlank()) {
                val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
                val devToken = reg?.optString("device_token", "").orEmpty()
                val conn = (URL("$endpoint/api/places/config").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4000
                    readTimeout = 4000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("X-Device-Id", devId)
                    if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                }
                conn.outputStream.use {
                    it.write(JSONObject().put("default_geofence_radius_meters", clamped).put("admin_authorized", true).toString().toByteArray(Charsets.UTF_8))
                }
                conn.responseCode
                conn.disconnect()
            }
        }
        return clamped
    }

    fun isLocationMocked(loc: Location): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { loc.isMock }.getOrDefault(false)
        } else {
            @Suppress("DEPRECATION")
            runCatching { loc.isFromMockProvider }.getOrDefault(false)
        }
    }

    /**
     * Resolves a typed place query or map-viewport search ("Search This Area")
     * against locally cached places, backend /api/places/search, Nominatim, and Android Geocoder.
     * Returned coordinates are reference-only for pin confirmation and NEVER substitute for live device GPS.
     */
    fun searchPlaceCandidates(
        context: Context,
        query: String,
        latBias: Double? = null,
        lonBias: Double? = null
    ): List<PlaceSearchCandidate> {
        val trimmed = query.trim()
        if (trimmed.length < 2 && (latBias == null || lonBias == null)) return emptyList()
        val app = context.applicationContext
        val out = mutableListOf<PlaceSearchCandidate>()
        val seenKeys = mutableSetOf<String>()

        fun addCandidate(c: PlaceSearchCandidate) {
            val key = "${c.placeName.lowercase(Locale.US).take(32)}|${String.format(Locale.US, "%.4f,%.4f", c.latitude, c.longitude)}"
            if (seenKeys.add(key)) out.add(c)
        }

        val qLower = trimmed.lowercase(Locale.US)
        if (qLower.isNotBlank()) {
            getSavedPlaces(app).filter {
                it.placeName.lowercase(Locale.US).contains(qLower) || it.address.lowercase(Locale.US).contains(qLower)
            }.forEach { pl ->
                addCandidate(
                    PlaceSearchCandidate(
                        placeName = pl.placeName,
                        address = pl.address.ifBlank { "Cached ${pl.category.displayLabel} (${pl.confirmationStatus})" },
                        latitude = pl.latitude,
                        longitude = pl.longitude,
                        source = "cached",
                        placeId = pl.placeId,
                        externalPlaceId = pl.externalPlaceId,
                        category = pl.category,
                        isReferenceOnly = true
                    )
                )
            }
        }

        val db = StrictRecordsLocalDb.getInstance(app)
        val reg = db.getDeviceRegistration()
        val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
        if (endpoint.isNotBlank()) {
            val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
            val devToken = reg?.optString("device_token", "").orEmpty()
            runCatching {
                val enc = URLEncoder.encode(trimmed, "UTF-8")
                val biasSuffix = if (latBias != null && lonBias != null) "&lat=$latBias&lon=$lonBias" else ""
                val conn = (URL("$endpoint/api/places/search?q=$enc$biasSuffix").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 4000
                    readTimeout = 5000
                    setRequestProperty("X-Device-Id", devId)
                    if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                }
                if (conn.responseCode in 200..299) {
                    val txt = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val arr = JSONObject(txt).optJSONArray("candidates") ?: JSONArray()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = o.optString("place_name").ifBlank { continue }
                        addCandidate(
                            PlaceSearchCandidate(
                                placeName = name,
                                address = o.optString("address", ""),
                                latitude = o.optDouble("latitude", 0.0),
                                longitude = o.optDouble("longitude", 0.0),
                                source = o.optString("source", "backend"),
                                placeId = o.optString("place_id", ""),
                                externalPlaceId = o.optString("external_place_id", ""),
                                category = PlaceCategory.parse(o.optString("category", "COLLEGE")),
                                isReferenceOnly = true
                            )
                        )
                    }
                }
                conn.disconnect()
            }
        }

        if (out.none { it.source == "nominatim" || it.source == "backend" }) {
            runCatching {
                val effQ = trimmed.ifBlank { if (latBias != null && lonBias != null) String.format(Locale.US, "%.5f,%.5f", latBias, lonBias) else "" }
                val enc = URLEncoder.encode(effQ, "UTF-8")
                val vb = if (latBias != null && lonBias != null) {
                    val d = 0.06
                    "&viewbox=${String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", lonBias - d, latBias + d, lonBias + d, latBias - d)}&bounded=0"
                } else ""
                val conn = (URL("https://nominatim.openstreetmap.org/search?format=jsonv2&limit=8&addressdetails=1&q=$enc$vb")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 6000
                    setRequestProperty("User-Agent", "StrictRecords-Android/1.1")
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode in 200..299) {
                    val txt = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val arr = JSONArray(txt)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val display = o.optString("display_name").ifBlank { continue }
                        val shortName = o.optString("name").ifBlank { display.substringBefore(",").trim() }
                        val lat = o.optString("lat").toDoubleOrNull() ?: continue
                        val lon = o.optString("lon").toDoubleOrNull() ?: continue
                        val extId = "osm_${o.optString("osm_type", "node")}_${o.optString("osm_id").ifBlank { o.optString("place_id") }}"
                        addCandidate(
                            PlaceSearchCandidate(
                                placeName = shortName,
                                address = display,
                                latitude = lat,
                                longitude = lon,
                                source = "nominatim",
                                externalPlaceId = extId,
                                isReferenceOnly = true
                            )
                        )
                    }
                }
                conn.disconnect()
            }
        }

        if (out.none { it.source != "cached" } && runCatching { Geocoder.isPresent() }.getOrDefault(false)) {
            runCatching {
                @Suppress("DEPRECATION")
                val addrs = Geocoder(app, Locale.getDefault()).getFromLocationName(trimmed, 5).orEmpty()
                for (a in addrs) {
                    val line = (0..a.maxAddressLineIndex).mapNotNull { idx -> a.getAddressLine(idx) }.joinToString(", ")
                    val title = a.featureName?.takeIf { it.length > 2 } ?: trimmed
                    addCandidate(
                        PlaceSearchCandidate(
                            placeName = title,
                            address = line.ifBlank { listOfNotNull(a.locality, a.adminArea, a.countryName).joinToString(", ") },
                            latitude = a.latitude,
                            longitude = a.longitude,
                            source = "android_geocoder",
                            isReferenceOnly = true
                        )
                    )
                }
            }
        }

        return out
    }

    /**
     * Foreground one-shot location fix (GPS_PROVIDER / NETWORK_PROVIDER) without continuous
     * background tracking. Strictly enforces [MAX_FIX_AGE_MS] freshness on all fallbacks.
     */
    fun requestForegroundFix(
        context: Context,
        onResult: (permissionDenied: Boolean, lat: Double?, lon: Double?, accuracyMeters: Double?) -> Unit
    ) {
        requestForegroundFixDetailed(context) { res ->
            onResult(res.permissionDenied, res.latitude, res.longitude, res.accuracyMeters)
        }
    }

    @SuppressLint("MissingPermission")
    fun requestForegroundFixDetailed(
        context: Context,
        onResult: (ForegroundGpsFixResult) -> Unit
    ) {
        val nowMs = System.currentTimeMillis()
        val nowUtc = formatUtcNowIso()
        if (!hasLocationPermission(context)) {
            onResult(
                ForegroundGpsFixResult(
                    permissionDenied = true,
                    latitude = null,
                    longitude = null,
                    accuracyMeters = null,
                    provider = "none",
                    capturedAtMs = nowMs,
                    capturedAtUtc = nowUtc,
                    validationState = PlaceValidationState.GPS_UNAVAILABLE,
                    statusMessage = "Location permission denied."
                )
            )
            return
        }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm == null) {
            onResult(
                ForegroundGpsFixResult(
                    permissionDenied = false,
                    latitude = null,
                    longitude = null,
                    accuracyMeters = null,
                    provider = "none",
                    capturedAtMs = nowMs,
                    capturedAtUtc = nowUtc,
                    validationState = PlaceValidationState.GPS_UNAVAILABLE,
                    statusMessage = "Android LocationManager unavailable."
                )
            )
            return
        }
        val fineGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val fusedEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
        val gpsEnabled = fineGranted && runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
        val netEnabled = runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)
        val enabledProviders = buildList {
            if (fusedEnabled) add(LocationManager.FUSED_PROVIDER)
            if (gpsEnabled) add(LocationManager.GPS_PROVIDER)
            if (netEnabled) add(LocationManager.NETWORK_PROVIDER)
        }
        val provider = enabledProviders.firstOrNull()

        fun isFreshValid(loc: Location?): Boolean {
            if (loc == null || !loc.hasAccuracy()) return false
            val age = System.currentTimeMillis() - loc.time
            return age in 0..MAX_FIX_AGE_MS
        }

        fun pickBestLocation(candidates: List<Location>): Location? {
            val fresh = candidates.filter { isFreshValid(it) }
            val nonMocked = fresh.filter { !isLocationMocked(it) }
            return if (nonMocked.isNotEmpty()) {
                nonMocked.minByOrNull { it.accuracy }
            } else {
                fresh.firstOrNull()
            }
        }

        fun freshLastKnownOrNull(targetProvider: String? = null): Location? {
            val list = if (targetProvider != null) {
                listOfNotNull(runCatching { lm.getLastKnownLocation(targetProvider) }.getOrNull())
            } else {
                listOfNotNull(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching { lm.getLastKnownLocation(LocationManager.FUSED_PROVIDER) }.getOrNull() else null,
                    if (fineGranted) runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull() else null,
                    runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
                )
            }
            return pickBestLocation(list)
        }

        val cachedBest = freshLastKnownOrNull()
        if (cachedBest != null && !isLocationMocked(cachedBest) && cachedBest.accuracy <= 65f) {
            val acc = cachedBest.accuracy.toDouble()
            val vState = if (acc > configuredMaxGpsAccuracyMeters(context)) {
                PlaceValidationState.GPS_ACCURACY_INSUFFICIENT
            } else {
                PlaceValidationState.GPS_FIX_RECEIVED
            }
            onResult(
                ForegroundGpsFixResult(
                    permissionDenied = false,
                    latitude = cachedBest.latitude,
                    longitude = cachedBest.longitude,
                    accuracyMeters = acc,
                    provider = cachedBest.provider ?: "cached_fresh",
                    capturedAtMs = cachedBest.time,
                    capturedAtUtc = formatUtcNowIso(),
                    validationState = vState,
                    statusMessage = "Fresh GPS fix acquired via ${cachedBest.provider ?: "LocationManager"} (±${acc.toInt()}m).",
                    isMockLocation = false
                )
            )
            return
        }
        if (provider == null) {
            if (cachedBest != null) {
                val mocked = isLocationMocked(cachedBest)
                val acc = cachedBest.accuracy.toDouble()
                val vState = when {
                    mocked -> PlaceValidationState.LOCATION_OUTSIDE_GEOFENCE
                    acc > configuredMaxGpsAccuracyMeters(context) -> PlaceValidationState.GPS_ACCURACY_INSUFFICIENT
                    else -> PlaceValidationState.GPS_FIX_RECEIVED
                }
                onResult(
                    ForegroundGpsFixResult(
                        permissionDenied = false,
                        latitude = cachedBest.latitude,
                        longitude = cachedBest.longitude,
                        accuracyMeters = acc,
                        provider = cachedBest.provider ?: "cached_fresh",
                        capturedAtMs = cachedBest.time,
                        capturedAtUtc = formatUtcNowIso(),
                        validationState = vState,
                        statusMessage = if (mocked) "MOCK LOCATION DETECTED — disable mock GPS providers." else "Cached fresh fix (${cachedBest.provider ?: "LocationManager"}, ±${acc.toInt()}m).",
                        isMockLocation = mocked
                    )
                )
                return
            }
            onResult(
                ForegroundGpsFixResult(
                    permissionDenied = false,
                    latitude = null,
                    longitude = null,
                    accuracyMeters = null,
                    provider = "disabled",
                    capturedAtMs = nowMs,
                    capturedAtUtc = nowUtc,
                    validationState = PlaceValidationState.GPS_UNAVAILABLE,
                    statusMessage = "GPS & Network Location providers disabled or no fresh fix (<2 min) available."
                )
            )
            return
        }

        val handler = Handler(Looper.getMainLooper())
        var completed = false
        var bestLiveNonMocked: Location? = null
        var sawMockedFix: Location? = null
        val activeSignals = mutableListOf<CancellationSignal>()
        val activeListeners = mutableListOf<LocationListener>()
        var refinementRunnable: Runnable? = null
        var timeoutRunnable: Runnable? = null

        fun cleanupLocationRequests() {
            refinementRunnable?.let { handler.removeCallbacks(it) }
            timeoutRunnable?.let { handler.removeCallbacks(it) }
            activeSignals.forEach { sig -> runCatching { sig.cancel() } }
            activeSignals.clear()
            activeListeners.forEach { l -> runCatching { lm.removeUpdates(l) } }
            activeListeners.clear()
        }

        fun finishWith(loc: Location?) {
            if (completed) return
            completed = true
            cleanupLocationRequests()
            val candidate = loc ?: bestLiveNonMocked ?: cachedBest ?: sawMockedFix
            val validFresh = candidate?.takeIf { isFreshValid(it) }
            if (validFresh == null) {
                onResult(
                    ForegroundGpsFixResult(
                        permissionDenied = false,
                        latitude = null,
                        longitude = null,
                        accuracyMeters = null,
                        provider = enabledProviders.joinToString("+"),
                        capturedAtMs = System.currentTimeMillis(),
                        capturedAtUtc = formatUtcNowIso(),
                        validationState = PlaceValidationState.GPS_UNAVAILABLE,
                        statusMessage = "GPS_UNAVAILABLE — no fresh (<2 min) device coordinate fix received (${enabledProviders.joinToString("/")})."
                    )
                )
            } else {
                val mocked = isLocationMocked(validFresh)
                val acc = validFresh.accuracy.toDouble()
                val vState = when {
                    mocked -> PlaceValidationState.LOCATION_OUTSIDE_GEOFENCE
                    acc > configuredMaxGpsAccuracyMeters(context) -> PlaceValidationState.GPS_ACCURACY_INSUFFICIENT
                    else -> PlaceValidationState.GPS_FIX_RECEIVED
                }
                onResult(
                    ForegroundGpsFixResult(
                        permissionDenied = false,
                        latitude = validFresh.latitude,
                        longitude = validFresh.longitude,
                        accuracyMeters = acc,
                        provider = validFresh.provider ?: provider,
                        capturedAtMs = validFresh.time,
                        capturedAtUtc = formatUtcNowIso(),
                        validationState = vState,
                        statusMessage = if (mocked) "MOCK LOCATION DETECTED — disable mock GPS providers." else "Live GPS fix (${validFresh.provider ?: provider}, ±${acc.toInt()}m).",
                        isMockLocation = mocked
                    )
                )
            }
        }

        var remainingResponses = enabledProviders.size
        fun onProviderCandidate(loc: Location?) {
            if (completed) return
            remainingResponses = (remainingResponses - 1).coerceAtLeast(0)
            if (loc != null && isFreshValid(loc)) {
                if (isLocationMocked(loc)) {
                    if (sawMockedFix == null) sawMockedFix = loc
                } else {
                    val prev = bestLiveNonMocked
                    if (prev == null || loc.accuracy < prev.accuracy) {
                        bestLiveNonMocked = loc
                    }
                    // Complete immediately once we get a crisp high-accuracy fix; otherwise allow 1.8s
                    // for another active provider (e.g. GPS/Fused) to refine a coarse Network fix indoors.
                    if (loc.accuracy <= 65f || ((loc.provider == LocationManager.GPS_PROVIDER || loc.provider == LocationManager.FUSED_PROVIDER) && loc.accuracy <= 100f)) {
                        finishWith(bestLiveNonMocked)
                        return
                    } else if (refinementRunnable == null) {
                        val refine = Runnable { finishWith(bestLiveNonMocked ?: freshLastKnownOrNull()) }
                        refinementRunnable = refine
                        handler.postDelayed(refine, 1800L)
                    }
                }
            }
            if (remainingResponses == 0) {
                finishWith(bestLiveNonMocked ?: freshLastKnownOrNull() ?: sawMockedFix)
            }
        }

        val overallTimeout = Runnable {
            finishWith(bestLiveNonMocked ?: freshLastKnownOrNull() ?: sawMockedFix)
        }
        timeoutRunnable = overallTimeout
        handler.postDelayed(overallTimeout, 10_000L)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            for (p in enabledProviders) {
                val cancelSignal = CancellationSignal()
                activeSignals.add(cancelSignal)
                runCatching {
                    lm.getCurrentLocation(p, cancelSignal, context.mainExecutor) { loc ->
                        onProviderCandidate(loc)
                    }
                }.onFailure {
                    onProviderCandidate(null)
                }
            }
        } else {
            for (p in enabledProviders) {
                @Suppress("DEPRECATION")
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        runCatching { lm.removeUpdates(this) }
                        onProviderCandidate(location)
                    }
                    override fun onStatusChanged(pName: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(pName: String) {}
                    override fun onProviderDisabled(pName: String) {}
                }
                activeListeners.add(listener)
                runCatching {
                    @Suppress("DEPRECATION")
                    lm.requestSingleUpdate(p, listener, Looper.getMainLooper())
                }.onFailure {
                    onProviderCandidate(null)
                }
            }
        }
    }

    data class ActivityLocationFix(
        val status: GlobalLocationStatus,
        val matchedPlace: VerifiedPlace?,
        val selectedPlaceId: String,
        val selectedPlaceName: String,
        val selectedCategory: String,
        val latitude: Double?,
        val longitude: Double?,
        val accuracyMeters: Double?,
        val distanceMeters: Double?,
        val provider: String,
        val permissionDenied: Boolean,
        val capturedAtUtc: String,
        val capturedAtIst: String,
        val explanation: String,
        val validationState: PlaceValidationState = when (status) {
            GlobalLocationStatus.VERIFIED -> PlaceValidationState.LOCATION_MATCHED
            GlobalLocationStatus.OUTSIDE_REGISTERED_GEOFENCE -> PlaceValidationState.LOCATION_OUTSIDE_GEOFENCE
            GlobalLocationStatus.SAVED_OFFLINE -> PlaceValidationState.SAVED_OFFLINE
            GlobalLocationStatus.NEEDS_REVIEW -> PlaceValidationState.GPS_ACCURACY_INSUFFICIENT
            else -> PlaceValidationState.GPS_UNAVAILABLE
        },
        val fixTimestampMs: Long = 0L,
        val isMockLocation: Boolean = false
    ) {
        val isVerified: Boolean get() = status == GlobalLocationStatus.VERIFIED && !isMockLocation
        val hasUsableGps: Boolean get() = !permissionDenied && !isMockLocation && latitude != null && longitude != null && accuracyMeters != null && accuracyMeters in 0.0..MAX_USABLE_GPS_ACCURACY_METERS

        fun toJson(): JSONObject = JSONObject().apply {
            put("location_status", status.name)
            put("validation_state", validationState.name)
            put("status_label", status.badgeText)
            put("verified_place_id", selectedPlaceId)
            put("verified_place_name", selectedPlaceName)
            put("place_category", selectedCategory)
            put("permission_denied", permissionDenied)
            put("is_mock", isMockLocation)
            put("gps_unavailable", latitude == null || longitude == null)
            if (latitude != null) put("latitude", latitude)
            if (longitude != null) put("longitude", longitude)
            if (accuracyMeters != null) put("accuracy_meters", accuracyMeters)
            if (distanceMeters != null) put("distance_meters", distanceMeters)
            put("provider", provider)
            put("captured_at_utc", capturedAtUtc)
            put("captured_at_ist", capturedAtIst)
            if (fixTimestampMs > 0L) put("captured_at_ms", fixTimestampMs)
            put("detected_location_label", explanation)
            put("location_confirmed", matchedPlace?.isConfirmed() == true && isVerified)
            put("confirmed_location", selectedCategory)
        }
    }

    /**
     * Evaluates a real coordinate fix against either a specific selected place or candidate places.
     * Never fabricates GPS coordinates when lat/lon are missing, and enforces accuracy + freshness.
     */
    fun evaluateActivityFix(
        context: Context,
        places: List<VerifiedPlace>,
        selectedPlace: VerifiedPlace?,
        latitude: Double?,
        longitude: Double?,
        accuracyMeters: Double?,
        permissionDenied: Boolean,
        provider: String = "LocationManager",
        requirePlaceConfirmed: Boolean = true,
        fixTimestampMs: Long = 0L,
        isMockLocation: Boolean = false,
        maxGpsAccuracyMeters: Double = DEFAULT_MAX_GPS_ACCURACY_METERS
    ): ActivityLocationFix {
        val utcNow = formatUtcNowIso()
        val istNow = formatIstDisplay(utcNow)
        val candidates = if (selectedPlace != null) listOf(selectedPlace) else places

        if (isMockLocation) {
            return ActivityLocationFix(
                status = GlobalLocationStatus.NEEDS_REVIEW,
                matchedPlace = selectedPlace,
                selectedPlaceId = selectedPlace?.placeId.orEmpty(),
                selectedPlaceName = selectedPlace?.placeName.orEmpty(),
                selectedCategory = selectedPlace?.category?.name.orEmpty(),
                latitude = latitude,
                longitude = longitude,
                accuracyMeters = accuracyMeters,
                distanceMeters = null,
                provider = provider,
                permissionDenied = false,
                capturedAtUtc = utcNow,
                capturedAtIst = istNow,
                explanation = "MOCK_LOCATION_REJECTED: Simulated/mocked GPS provider detected and rejected.",
                validationState = PlaceValidationState.LOCATION_OUTSIDE_GEOFENCE,
                fixTimestampMs = fixTimestampMs,
                isMockLocation = true
            )
        }

        if (selectedPlace != null && !selectedPlace.isConfirmed()) {
            return ActivityLocationFix(
                status = GlobalLocationStatus.LOCATION_REQUIRED,
                matchedPlace = selectedPlace,
                selectedPlaceId = selectedPlace.placeId,
                selectedPlaceName = selectedPlace.placeName,
                selectedCategory = selectedPlace.category.name,
                latitude = latitude,
                longitude = longitude,
                accuracyMeters = accuracyMeters,
                distanceMeters = null,
                provider = provider,
                permissionDenied = permissionDenied,
                capturedAtUtc = utcNow,
                capturedAtIst = istNow,
                explanation = "${selectedPlace.placeName} coordinates are not confirmed yet (${selectedPlace.confirmationStatus}). Confirm real GPS in Manage Places.",
                validationState = if (selectedPlace.confirmationStatus == "UNRESOLVED_OFFLINE") PlaceValidationState.SAVED_OFFLINE else PlaceValidationState.GPS_UNAVAILABLE,
                fixTimestampMs = fixTimestampMs
            )
        }

        if (requirePlaceConfirmed && candidates.none { it.isConfirmed() }) {
            return ActivityLocationFix(
                status = GlobalLocationStatus.LOCATION_REQUIRED,
                matchedPlace = selectedPlace,
                selectedPlaceId = selectedPlace?.placeId.orEmpty(),
                selectedPlaceName = selectedPlace?.placeName.orEmpty(),
                selectedCategory = selectedPlace?.category?.name.orEmpty(),
                latitude = latitude,
                longitude = longitude,
                accuracyMeters = accuracyMeters,
                distanceMeters = null,
                provider = provider,
                permissionDenied = permissionDenied,
                capturedAtUtc = utcNow,
                capturedAtIst = istNow,
                explanation = "Location confirmation required: select or register a confirmed place first.",
                validationState = PlaceValidationState.GPS_UNAVAILABLE,
                fixTimestampMs = fixTimestampMs
            )
        }

        if (permissionDenied) {
            return ActivityLocationFix(
                status = if (requirePlaceConfirmed) GlobalLocationStatus.LOCATION_REQUIRED else GlobalLocationStatus.GPS_UNAVAILABLE,
                matchedPlace = selectedPlace,
                selectedPlaceId = selectedPlace?.placeId.orEmpty(),
                selectedPlaceName = selectedPlace?.placeName.orEmpty(),
                selectedCategory = selectedPlace?.category?.name.orEmpty(),
                latitude = null,
                longitude = null,
                accuracyMeters = null,
                distanceMeters = null,
                provider = provider,
                permissionDenied = true,
                capturedAtUtc = utcNow,
                capturedAtIst = istNow,
                explanation = "Location permission denied — grant Location permission to verify location.",
                validationState = PlaceValidationState.GPS_UNAVAILABLE,
                fixTimestampMs = fixTimestampMs
            )
        }

        if (latitude == null || longitude == null) {
            return ActivityLocationFix(
                status = GlobalLocationStatus.GPS_UNAVAILABLE,
                matchedPlace = selectedPlace,
                selectedPlaceId = selectedPlace?.placeId.orEmpty(),
                selectedPlaceName = selectedPlace?.placeName.orEmpty(),
                selectedCategory = selectedPlace?.category?.name.orEmpty(),
                latitude = null,
                longitude = null,
                accuracyMeters = accuracyMeters,
                distanceMeters = null,
                provider = provider,
                permissionDenied = false,
                capturedAtUtc = utcNow,
                capturedAtIst = istNow,
                explanation = "GPS_UNAVAILABLE — location could not be captured; no synthetic coordinates created.",
                validationState = PlaceValidationState.GPS_UNAVAILABLE,
                fixTimestampMs = fixTimestampMs
            )
        }

        if (fixTimestampMs > 0L && (System.currentTimeMillis() - fixTimestampMs) > MAX_FIX_AGE_MS) {
            return ActivityLocationFix(
                status = GlobalLocationStatus.GPS_UNAVAILABLE,
                matchedPlace = selectedPlace,
                selectedPlaceId = selectedPlace?.placeId.orEmpty(),
                selectedPlaceName = selectedPlace?.placeName.orEmpty(),
                selectedCategory = selectedPlace?.category?.name.orEmpty(),
                latitude = null,
                longitude = null,
                accuracyMeters = accuracyMeters,
                distanceMeters = null,
                provider = provider,
                permissionDenied = false,
                capturedAtUtc = utcNow,
                capturedAtIst = istNow,
                explanation = "GPS_UNAVAILABLE — stale GPS fix (> 2 min old) rejected.",
                validationState = PlaceValidationState.GPS_UNAVAILABLE,
                fixTimestampMs = fixTimestampMs
            )
        }

        if (accuracyMeters == null || accuracyMeters < 0.0 || accuracyMeters > maxGpsAccuracyMeters) {
            val accLabel = accuracyMeters?.let { String.format(Locale.US, "±%.0fm > %.0fm", it, maxGpsAccuracyMeters) } ?: "missing accuracy"
            return ActivityLocationFix(
                status = GlobalLocationStatus.NEEDS_REVIEW,
                matchedPlace = selectedPlace,
                selectedPlaceId = selectedPlace?.placeId.orEmpty(),
                selectedPlaceName = selectedPlace?.placeName.orEmpty(),
                selectedCategory = selectedPlace?.category?.name.orEmpty(),
                latitude = latitude,
                longitude = longitude,
                accuracyMeters = accuracyMeters,
                distanceMeters = null,
                provider = provider,
                permissionDenied = false,
                capturedAtUtc = utcNow,
                capturedAtIst = istNow,
                explanation = "GPS_ACCURACY_INSUFFICIENT ($accLabel) — move to open sky and retry.",
                validationState = PlaceValidationState.GPS_ACCURACY_INSUFFICIENT,
                fixTimestampMs = fixTimestampMs
            )
        }

        var matched: VerifiedPlace? = null
        var matchedDist = Double.MAX_VALUE
        var nearestPlace: VerifiedPlace? = selectedPlace
        var nearestDist = Double.MAX_VALUE
        var uncertainPlace: VerifiedPlace? = null
        var uncertainDist = Double.MAX_VALUE

        for (pl in candidates.filter { it.isConfirmed() }) {
            val d = haversineMeters(latitude, longitude, pl.latitude, pl.longitude)
            if (d < nearestDist) {
                nearestDist = d
                nearestPlace = pl
            }
            when (GpsConfidencePolicy.classify(d, accuracyMeters, pl.geofenceRadiusMeters)) {
                GpsConfidencePolicy.GeofenceConfidence.INSIDE -> if (d < matchedDist) {
                    matchedDist = d
                    matched = pl
                }
                GpsConfidencePolicy.GeofenceConfidence.UNCERTAIN -> if (d < uncertainDist) {
                    uncertainDist = d
                    uncertainPlace = pl
                }
                GpsConfidencePolicy.GeofenceConfidence.OUTSIDE -> Unit
            }
        }

        return if (matched != null) {
            val accTxt = accuracyMeters?.let { String.format(Locale.US, "±%.0fm", it) } ?: "±?m"
            recordLastVerificationSummary(
                context = context,
                placeName = matched.placeName,
                placeId = matched.placeId,
                status = GlobalLocationStatus.VERIFIED,
                accuracyMeters = accuracyMeters,
                timestampUtc = utcNow
            )
            ActivityLocationFix(
                status = GlobalLocationStatus.VERIFIED,
                matchedPlace = matched,
                selectedPlaceId = matched.placeId,
                selectedPlaceName = matched.placeName,
                selectedCategory = matched.category.name,
                latitude = latitude,
                longitude = longitude,
                accuracyMeters = accuracyMeters,
                distanceMeters = matchedDist,
                provider = provider,
                permissionDenied = false,
                capturedAtUtc = utcNow,
                capturedAtIst = istNow,
                explanation = String.format(Locale.US, "%s · VERIFIED (%.0fm inside %dm radius, %s)", matched.placeName, matchedDist, matched.geofenceRadiusMeters.toInt(), accTxt),
                fixTimestampMs = fixTimestampMs
            )
        } else if (uncertainPlace != null) {
            val boundary = uncertainPlace!!
            ActivityLocationFix(
                status = GlobalLocationStatus.NEEDS_REVIEW,
                matchedPlace = boundary,
                selectedPlaceId = boundary.placeId,
                selectedPlaceName = boundary.placeName,
                selectedCategory = boundary.category.name,
                latitude = latitude,
                longitude = longitude,
                accuracyMeters = accuracyMeters,
                distanceMeters = uncertainDist,
                provider = provider,
                permissionDenied = false,
                capturedAtUtc = utcNow,
                capturedAtIst = istNow,
                explanation = "GEOFENCE_BOUNDARY_UNCERTAIN: ${boundary.placeName} is ${uncertainDist.toInt()}m away with ±${accuracyMeters.toInt()}m reported accuracy; evidence is retained without location approval.",
                validationState = PlaceValidationState.GEOFENCE_UNCERTAIN,
                fixTimestampMs = fixTimestampMs
            )
        } else {
            val ref = selectedPlace ?: nearestPlace
            val distStr = if (nearestDist < Double.MAX_VALUE) String.format(Locale.US, "~%.0fm away", nearestDist) else "no confirmed geofence"
            ActivityLocationFix(
                status = GlobalLocationStatus.OUTSIDE_REGISTERED_GEOFENCE,
                matchedPlace = ref,
                selectedPlaceId = ref?.placeId.orEmpty(),
                selectedPlaceName = ref?.placeName.orEmpty(),
                selectedCategory = ref?.category?.name.orEmpty(),
                latitude = latitude,
                longitude = longitude,
                accuracyMeters = accuracyMeters,
                distanceMeters = if (nearestDist < Double.MAX_VALUE) nearestDist else null,
                provider = provider,
                permissionDenied = false,
                capturedAtUtc = utcNow,
                capturedAtIst = istNow,
                explanation = "Outside registered geofence (${ref?.placeName ?: "Place"} · $distStr).",
                fixTimestampMs = fixTimestampMs
            )
        }
    }

    fun captureActivityLocationFix(
        context: Context,
        selectedPlace: VerifiedPlace?,
        categories: Set<PlaceCategory> = emptySet(),
        requirePlaceConfirmed: Boolean = true,
        onComplete: (ActivityLocationFix) -> Unit
    ) {
        val app = context.applicationContext
        val candidatePlaces = if (categories.isEmpty()) getSavedPlaces(app) else getSavedPlaces(app).filter { it.category in categories }
        requestForegroundFixDetailed(app) { gpsRes ->
            val fix = evaluateActivityFix(
                context = app,
                places = candidatePlaces,
                selectedPlace = selectedPlace,
                latitude = gpsRes.latitude,
                longitude = gpsRes.longitude,
                accuracyMeters = gpsRes.accuracyMeters,
                permissionDenied = gpsRes.permissionDenied,
                provider = gpsRes.provider,
                requirePlaceConfirmed = requirePlaceConfirmed,
                fixTimestampMs = gpsRes.capturedAtMs,
                isMockLocation = gpsRes.isMockLocation,
                maxGpsAccuracyMeters = configuredMaxGpsAccuracyMeters(app)
            )
            onComplete(fix)
        }
    }

    data class LocationEvidenceSubmissionResult(
        val success: Boolean,
        val evidenceId: String,
        val syncedOnline: Boolean,
        val gpsVerified: Boolean,
        val gemmaVerdict: String,
        val finalVerdict: String,
        val uiStatusBadge: String,
        val summaryMessage: String,
        val recordJson: JSONObject
    )

    fun listLocalLocationEvidence(context: Context): List<JSONObject> {
        val raw = prefs(context).getString(KEY_LOCATION_EVIDENCE_JSON, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    private fun upsertLocalLocationEvidence(context: Context, record: JSONObject) {
        val evId = record.optString("evidence_id")
        val existing = listLocalLocationEvidence(context).filterNot { it.optString("evidence_id") == evId }.toMutableList()
        existing.add(0, record)
        val trimmed = existing.take(40)
        val arr = JSONArray()
        trimmed.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY_LOCATION_EVIDENCE_JSON, arr.toString()).apply()
    }

    /**
     * Authoritative Location + Fresh Camera Snapshot + Gemma Verification pipeline (Online & Offline).
     * - Freezes [place] registration version and coordinates so future edits never overwrite past evidence.
     * - Runs deterministic GPS/geofence verification FIRST; Gemma never overrides a failed GPS check.
     * - When offline, runs local Gemma 4 E2B if verified on device (otherwise PENDING_MODEL), stores
     *   all metadata + photo locally, queues automatic background sync, and displays
     *   "OFFLINE — LOCATION CHECK SAVED LOCALLY".
     */
    fun submitLocationEvidenceBlocking(
        context: Context,
        place: VerifiedPlace,
        activityType: String,
        activityId: String = "",
        fix: ActivityLocationFix,
        photoFile: java.io.File,
        userNote: String = ""
    ): LocationEvidenceSubmissionResult {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val bytes = runCatching { photoFile.readBytes() }.getOrDefault(ByteArray(0))
        if (bytes.size < 64) {
            return LocationEvidenceSubmissionResult(
                success = false,
                evidenceId = "",
                syncedOnline = false,
                gpsVerified = false,
                gemmaVerdict = "NEEDS_RETRY",
                finalVerdict = "NEEDS_RETRY",
                uiStatusBadge = "PHOTO CAPTURED",
                summaryMessage = "Fresh camera snapshot missing or invalid.",
                recordJson = JSONObject()
            )
        }
        val sha256 = DisciplineScoringRules.computeSha256Hex(bytes)
        val evId = "loc_ev_${UUID.randomUUID().toString().replace("-", "").take(14)}"
        val frozenPlaceSnapshot = JSONObject().apply {
            put("place_id", place.placeId)
            put("place_name", place.placeName)
            put("address", place.address)
            put("category", place.category.name)
            put("latitude", place.latitude)
            put("longitude", place.longitude)
            put("geofence_radius_meters", place.geofenceRadiusMeters)
            put("version", place.version.coerceAtLeast(1))
        }

        // Try online /api/places/verify_evidence first if configured & reachable
        val reg = db.getDeviceRegistration()
        val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
        val b64Img = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)

        if (endpoint.isNotBlank() && HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) {
            val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
            val devToken = reg?.optString("device_token", "").orEmpty()
            val reqBody = JSONObject().apply {
                put("evidence_id", evId)
                put("activity_type", activityType)
                put("activity_id", activityId)
                put("place_id", place.placeId)
                put("place_snapshot", frozenPlaceSnapshot)
                put("location_fix", fix.toJson())
                put("image_base64", b64Img)
                put("image_sha256", sha256)
                put("notes", userNote)
                put("live_capture", true)
            }
            val onlineResp = runCatching {
                val conn = (URL("$endpoint/api/places/verify_evidence").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 6000
                    readTimeout = 48000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("X-Device-Id", devId)
                    if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                }
                conn.outputStream.use { it.write(reqBody.toString().toByteArray(Charsets.UTF_8)) }
                val rc = conn.responseCode
                val txt = (if (rc in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                conn.disconnect()
                if (rc in 200..299) JSONObject(txt) else null
            }.getOrNull()

            if (onlineResp != null && onlineResp.optBoolean("success", false)) {
                val gemmaVerdict = onlineResp.optString("gemma_verdict", "PENDING_MODEL")
                val finalVerdict = onlineResp.optString("verdict", gemmaVerdict)
                val uiBadge = onlineResp.optString("ui_status", finalVerdict)
                val gemmaExp = onlineResp.optJSONObject("gemma_analysis")?.optString("explanation").orEmpty()
                val rec = JSONObject().apply {
                    put("evidence_id", evId)
                    put("activity_type", activityType)
                    put("activity_id", activityId)
                    put("place_id", place.placeId)
                    put("place_name", place.placeName)
                    put("place_version", place.version.coerceAtLeast(1))
                    put("place_snapshot", frozenPlaceSnapshot)
                    put("latitude", fix.latitude)
                    put("longitude", fix.longitude)
                    put("accuracy_meters", fix.accuracyMeters)
                    put("distance_meters", fix.distanceMeters)
                    put("gps_verified", onlineResp.optBoolean("gps_verified", fix.isVerified))
                    put("gemma_verdict", gemmaVerdict)
                    put("final_status", finalVerdict)
                    put("ui_status", uiBadge)
                    put("explanation", gemmaExp.ifBlank { fix.explanation })
                    put("image_path", photoFile.absolutePath)
                    put("image_sha256", sha256)
                    put("captured_at_utc", fix.capturedAtUtc)
                    put("captured_at_ist", fix.capturedAtIst)
                    put("synced_online", true)
                }
                upsertLocalLocationEvidence(app, rec)
                return LocationEvidenceSubmissionResult(
                    success = true,
                    evidenceId = evId,
                    syncedOnline = true,
                    gpsVerified = onlineResp.optBoolean("gps_verified", fix.isVerified),
                    gemmaVerdict = gemmaVerdict,
                    finalVerdict = finalVerdict,
                    uiStatusBadge = uiBadge,
                    summaryMessage = "$uiBadge ($finalVerdict) · ${gemmaExp.ifBlank { fix.explanation }}",
                    recordJson = rec
                )
            }
        }

        // Offline Verification + Optional On-Device Gemma 4 E2B + Durable Upload Queue
        val offlineGemma = runCatching {
            if (OnDeviceAiFallback.isChatReady(app)) {
                OnDeviceAiFallback.validateLocationEvidenceOffline(
                    context = app,
                    evidenceId = evId,
                    activityType = activityType,
                    placeName = place.placeName,
                    placeAddress = place.address,
                    registeredLat = place.latitude,
                    registeredLon = place.longitude,
                    radiusMeters = place.geofenceRadiusMeters,
                    actualLat = fix.latitude,
                    actualLon = fix.longitude,
                    distanceMeters = fix.distanceMeters,
                    accuracyMeters = fix.accuracyMeters,
                    capturedAtUtc = fix.capturedAtUtc,
                    geofenceMatched = fix.isVerified,
                    photoFile = photoFile,
                    userNote = userNote
                )
            } else null
        }.getOrNull()

        val gemmaVerdict = offlineGemma?.optString("verdict", "PENDING_MODEL")?.uppercase(Locale.US) ?: "PENDING_MODEL"
        val gemmaExp = offlineGemma?.optString("explanation").orEmpty()
        // Never allow Gemma to override a failed deterministic GPS geofence check!
        val finalVerdict = when {
            !fix.isVerified && fix.validationState == PlaceValidationState.GPS_ACCURACY_INSUFFICIENT -> "NEEDS_RETRY"
            !fix.isVerified -> "REJECTED"
            gemmaVerdict == "APPROVED" -> "APPROVED"
            gemmaVerdict == "PENDING_MODEL" -> "PENDING_MODEL"
            else -> gemmaVerdict
        }
        val uiBadge = when {
            !fix.isVerified && fix.validationState == PlaceValidationState.GPS_ACCURACY_INSUFFICIENT -> "ACCURACY INSUFFICIENT"
            !fix.isVerified -> "LOCATION MISMATCH"
            else -> "PENDING SYNC"
        }

        val queuePayload = JSONObject().apply {
            put("evidence_id", evId)
            put("activity_type", activityType)
            put("activity_id", activityId)
            put("place_id", place.placeId)
            put("place_snapshot", frozenPlaceSnapshot)
            put("location_fix", fix.toJson())
            put("image_path", photoFile.absolutePath)
            put("image_base64", b64Img)
            put("image_sha256", sha256)
            put("notes", userNote)
            if (offlineGemma != null) put("offline_gemma_result", offlineGemma)
        }
        runCatching {
            db.enqueueSyncEvent(
                "LOCATION_EVIDENCE_VERIFY",
                queuePayload,
                app,
                idempotencyKey = "evt_loc_ev_$evId"
            )
        }

        val rec = JSONObject().apply {
            put("evidence_id", evId)
            put("activity_type", activityType)
            put("activity_id", activityId)
            put("place_id", place.placeId)
            put("place_name", place.placeName)
            put("place_version", place.version.coerceAtLeast(1))
            put("place_snapshot", frozenPlaceSnapshot)
            put("latitude", fix.latitude)
            put("longitude", fix.longitude)
            put("accuracy_meters", fix.accuracyMeters)
            put("distance_meters", fix.distanceMeters)
            put("gps_verified", fix.isVerified)
            put("gemma_verdict", gemmaVerdict)
            put("final_status", finalVerdict)
            put("ui_status", uiBadge)
            put("explanation", "OFFLINE — LOCATION CHECK SAVED LOCALLY · ${gemmaExp.ifBlank { fix.explanation }}")
            put("image_path", photoFile.absolutePath)
            put("image_sha256", sha256)
            put("captured_at_utc", fix.capturedAtUtc)
            put("captured_at_ist", fix.capturedAtIst)
            put("synced_online", false)
            if (offlineGemma != null) put("offline_gemma_result", offlineGemma)
        }
        upsertLocalLocationEvidence(app, rec)

        return LocationEvidenceSubmissionResult(
            success = true,
            evidenceId = evId,
            syncedOnline = false,
            gpsVerified = fix.isVerified,
            gemmaVerdict = gemmaVerdict,
            finalVerdict = finalVerdict,
            uiStatusBadge = "OFFLINE",
            summaryMessage = "OFFLINE — LOCATION CHECK SAVED LOCALLY (${if (fix.isVerified) "LOCATION MATCHED" else uiBadge} · Gemma: $gemmaVerdict)",
            recordJson = rec
        )
    }

    fun syncPendingLocationEvidence(context: Context): Int {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val reg = db.getDeviceRegistration()
        val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
        if (endpoint.isBlank() || !HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) return 0
        val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
        val devToken = reg?.optString("device_token", "").orEmpty()

        val all = listLocalLocationEvidence(app).toMutableList()
        var synced = 0
        for (i in all.indices) {
            val item = all[i]
            if (item.optBoolean("synced_online", false)) continue
            val imgFile = java.io.File(item.optString("image_path", ""))
            if (!imgFile.isFile) continue
            val b64 = android.util.Base64.encodeToString(imgFile.readBytes(), android.util.Base64.NO_WRAP)
            val req = JSONObject().apply {
                put("evidence_id", item.optString("evidence_id"))
                put("activity_type", item.optString("activity_type", "GENERAL"))
                put("activity_id", item.optString("activity_id", ""))
                put("place_id", item.optString("place_id"))
                item.optJSONObject("place_snapshot")?.let { put("place_snapshot", it) }
                put("latitude", item.optDouble("latitude"))
                put("longitude", item.optDouble("longitude"))
                if (item.has("accuracy_meters")) put("accuracy_meters", item.optDouble("accuracy_meters"))
                put("captured_at_utc", item.optString("captured_at_utc"))
                put("image_base64", b64)
                put("image_sha256", item.optString("image_sha256"))
                item.optJSONObject("offline_gemma_result")?.let { put("offline_gemma_result", it) }
            }
            runCatching {
                val conn = (URL("$endpoint/api/places/verify_evidence").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 45000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("X-Device-Id", devId)
                    if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                }
                conn.outputStream.use { it.write(req.toString().toByteArray(Charsets.UTF_8)) }
                val rc = conn.responseCode
                val txt = (if (rc in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                conn.disconnect()
                if (rc in 200..299) {
                    val resp = JSONObject(txt)
                    item.put("synced_online", true)
                    item.put("gemma_verdict", resp.optString("gemma_verdict", item.optString("gemma_verdict")))
                    item.put("final_status", resp.optString("verdict", item.optString("final_status")))
                    item.put("ui_status", resp.optString("ui_status", "APPROVED"))
                    synced++
                }
            }
        }
        if (synced > 0) {
            val arr = JSONArray()
            all.forEach { arr.put(it) }
            prefs(app).edit().putString(KEY_LOCATION_EVIDENCE_JSON, arr.toString()).apply()
        }
        return synced
    }

    fun newPlaceId(category: PlaceCategory): String =
        "place_${category.name.lowercase(Locale.US)}_${UUID.randomUUID().toString().replace("-", "").take(10)}"
}
