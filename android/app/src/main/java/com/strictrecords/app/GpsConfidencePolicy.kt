package com.strictrecords.app

/** Conservative classification for a reported GPS circle and registered geofence. */
internal object GpsConfidencePolicy {
    const val DEFAULT_MAX_ACCURACY_METERS = 500.0

    enum class GeofenceConfidence { INSIDE, OUTSIDE, UNCERTAIN }

    fun classify(distanceMeters: Double, accuracyMeters: Double?, radiusMeters: Double): GeofenceConfidence {
        if (!distanceMeters.isFinite() || !radiusMeters.isFinite() || radiusMeters <= 0.0 ||
            accuracyMeters == null || !accuracyMeters.isFinite() || accuracyMeters < 0.0
        ) return GeofenceConfidence.UNCERTAIN

        return when {
            distanceMeters + accuracyMeters <= radiusMeters -> GeofenceConfidence.INSIDE
            distanceMeters - accuracyMeters > radiusMeters -> GeofenceConfidence.OUTSIDE
            else -> GeofenceConfidence.UNCERTAIN
        }
    }
}
