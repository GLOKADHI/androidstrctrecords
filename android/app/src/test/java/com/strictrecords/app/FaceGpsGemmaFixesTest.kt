package com.strictrecords.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class FaceGpsGemmaFixesTest {

    @Test
    fun diagnosticStagesContainAllTenRequiredStates() {
        val names = FaceBiometricEngine.VerificationDiagnosticStage.values().map { it.name }.toSet()
        val expected = setOf(
            "CAMERA_READY",
            "FACE_DETECTED",
            "SINGLE_FACE_CONFIRMED",
            "IMAGE_QUALITY_PASSED",
            "REGISTERED_TEMPLATE_LOADED",
            "IDENTITY_MATCHING",
            "IDENTITY_MATCHED",
            "IDENTITY_MISMATCH",
            "GEMMA_ANALYSIS_PENDING",
            "VERIFICATION_COMPLETE"
        )
        assertEquals(expected, names)
    }

    @Test
    fun placeValidationStatesContainAllTenRequiredStates() {
        val names = VerifiedPlacesManager.PlaceValidationState.values().map { it.name }.toSet()
        val expected = setOf(
            "PLACE_NAME_RESOLVED",
            "GPS_FIX_RECEIVED",
            "LOCATION_MATCHED",
            "LOCATION_OUTSIDE_GEOFENCE",
            "GEOFENCE_UNCERTAIN",
            "GPS_ACCURACY_INSUFFICIENT",
            "GPS_UNAVAILABLE",
            "SAVED_OFFLINE",
            "AWAITING_GEMMA_ANALYSIS",
            "VALIDATION_COMPLETE"
        )
        assertEquals(expected, names)
    }

    @Test
    fun unresolvedOfflineTypedPlaceWithoutCoordsNeverCountsAsConfirmed() {
        val unresolved = VerifiedPlacesManager.VerifiedPlace(
            placeId = "pl_unresolved",
            placeName = "Sathyabama Institute of Science and Technology",
            category = VerifiedPlacesManager.PlaceCategory.COLLEGE,
            latitude = 0.0,
            longitude = 0.0,
            confirmationStatus = "UNRESOLVED_OFFLINE",
            confirmedAt = "2026-12-10T10:00:00Z"
        )
        assertFalse(unresolved.hasValidCoordinates())
        assertFalse(unresolved.isConfirmed())

        val offlineWithGps = unresolved.copy(
            latitude = 12.8730,
            longitude = 80.2219,
            gpsAccuracyMeters = 15.0,
            confirmationStatus = "SAVED_OFFLINE"
        )
        assertTrue(offlineWithGps.hasValidCoordinates())
        assertTrue(offlineWithGps.isConfirmed())
    }

    @Test
    fun evaluateLocationRejectsMissingAccuracyAndHighAccuracy() {
        val college = VerifiedPlacesManager.VerifiedPlace(
            placeId = "pl_sath",
            placeName = "Sathyabama Institute of Science and Technology",
            category = VerifiedPlacesManager.PlaceCategory.COLLEGE,
            latitude = 12.8730,
            longitude = 80.2219,
            geofenceRadiusMeters = 400.0,
            gpsAccuracyMeters = 12.0,
            confirmedAt = "2026-12-10T09:00:00Z",
            confirmationStatus = "CONFIRMED"
        )

        val missingAcc = VerifiedPlacesManager.evaluateLocation(
            places = listOf(college),
            latitude = 12.8730,
            longitude = 80.2219,
            accuracyMeters = null,
            permissionDenied = false,
            istHour = 11
        )
        assertEquals(VerifiedPlacesManager.LocationState.GPS_INACCURATE, missingAcc.state)

        val highAcc = VerifiedPlacesManager.evaluateLocation(
            places = listOf(college),
            latitude = 12.8730,
            longitude = 80.2219,
            accuracyMeters = 750.0,
            permissionDenied = false,
            istHour = 11
        )
        assertEquals(VerifiedPlacesManager.LocationState.GPS_INACCURATE, highAcc.state)

        val matched = VerifiedPlacesManager.evaluateLocation(
            places = listOf(college),
            latitude = 12.8731,
            longitude = 80.2220,
            accuracyMeters = 14.0,
            permissionDenied = false,
            istHour = 11
        )
        assertEquals(VerifiedPlacesManager.LocationState.LOCATION_VERIFIED, matched.state)
    }

    @Test
    fun onDeviceGemmaRejectsInvalidImageInputsBeforeNativeEngine() {
        assertFalse(OnDeviceAiFallback.hasValidImageHeader(byteArrayOf()))
        assertFalse(OnDeviceAiFallback.hasValidImageHeader(byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)))
        assertTrue(OnDeviceAiFallback.hasValidImageHeader(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0, 0, 0)))

        var rejected = false
        try {
            OnDeviceAiFallback.validateAndPrepareImages(listOf(byteArrayOf(1, 2, 3)))
        } catch (e: IllegalArgumentException) {
            rejected = e.message.orEmpty().contains("INVALID_IMAGE_INPUT")
        }
        assertTrue("Invalid image input must fail loudly with INVALID_IMAGE_INPUT", rejected)
    }

    @Test
    fun faceDescriptorComparisonRejectsDifferentVectorsAndPreservesNormalizedIdentity() {
        val a = FaceDescriptorRules.l2Normalize(FloatArray(128) { i -> if (i % 2 == 0) 1f else 0.1f })
        val b = FaceDescriptorRules.l2Normalize(FloatArray(128) { i -> if (i % 2 == 1) 1f else -0.5f })
        assertTrue(abs(FaceDescriptorRules.cosineSimilarity(a, a) - 1.0f) < 0.001f)
        assertFalse(FaceDescriptorRules.matchesTemplate(a, listOf(b)).first)
        assertTrue(FaceDescriptorRules.matchesTemplate(a, listOf(a)).first)
    }

    @Test
    fun demoFaceVerificationStateShowsExplicitValidatedOrNotValidatedMessages() {
        val demo = WakeUpVerificationState(isDemoMode = true)
        demo.onVerificationCommitted(passed = true, reason = "")
        assertTrue(demo.headerSubtitle().contains("Demo proof validated"))

        val demoFail = WakeUpVerificationState(isDemoMode = true)
        demoFail.onVerificationCommitted(passed = false, reason = "IDENTITY_MISMATCH")
        assertTrue(demoFail.headerSubtitle().contains("NOT validated"))
    }

    @Test
    fun defaultGeofenceIs150mAndVerifiedPlacePreservesVersionAndExternalPlaceId() {
        assertEquals(150.0, VerifiedPlacesManager.DEFAULT_GEOFENCE_RADIUS_METERS, 0.001)
        val placeV2 = VerifiedPlacesManager.VerifiedPlace(
            placeId = "place_college_sath",
            placeName = VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME,
            category = VerifiedPlacesManager.PlaceCategory.COLLEGE,
            latitude = 12.87292,
            longitude = 80.22215,
            geofenceRadiusMeters = 150.0,
            gpsAccuracyMeters = 11.0,
            confirmedAt = "2026-12-10 16:30:00",
            address = VerifiedPlacesManager.SUGGESTED_COLLEGE_ADDRESS,
            version = 2,
            externalPlaceId = "osm_way_884120"
        )
        val decoded = VerifiedPlacesManager.VerifiedPlace.fromJson(placeV2.toJson())
        assertNotNull(decoded)
        assertEquals(2, decoded!!.version)
        assertEquals("osm_way_884120", decoded.externalPlaceId)
        assertEquals(150.0, decoded.geofenceRadiusMeters, 0.001)

        // Also accepts sync_version from Firestore payloads
        val firestoreJson = placeV2.toJson().apply {
            remove("version")
            put("sync_version", 3)
        }
        val fromFirestore = VerifiedPlacesManager.VerifiedPlace.fromJson(firestoreJson)
        assertEquals(3, fromFirestore!!.version)
    }

    @Test
    fun haversineDistanceAccuratelySeparatesInsideAndOutside150mGeofence() {
        val insideDist = VerifiedPlacesManager.haversineMeters(12.87290, 80.22210, 12.87320, 80.22230)
        assertTrue("Expected < 150m inside campus geofence, got $insideDist", insideDist < 150.0)

        val outsideDist = VerifiedPlacesManager.haversineMeters(12.87290, 80.22210, 12.88000, 80.22210)
        assertTrue("Expected > 150m outside campus geofence, got $outsideDist", outsideDist > 150.0)
    }
}
