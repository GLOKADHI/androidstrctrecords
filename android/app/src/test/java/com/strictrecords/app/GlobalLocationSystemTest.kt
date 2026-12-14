package com.strictrecords.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class GlobalLocationSystemTest {

    @Test
    fun placeCategoriesIncludeAllSixAndMapLegacyOtherToCustom() {
        val cats = VerifiedPlacesManager.PlaceCategory.values().toSet()
        assertEquals(
            setOf(
                VerifiedPlacesManager.PlaceCategory.COLLEGE,
                VerifiedPlacesManager.PlaceCategory.OFFICE,
                VerifiedPlacesManager.PlaceCategory.GYM,
                VerifiedPlacesManager.PlaceCategory.HOME,
                VerifiedPlacesManager.PlaceCategory.TRAVEL,
                VerifiedPlacesManager.PlaceCategory.CUSTOM
            ),
            cats
        )
        assertEquals(VerifiedPlacesManager.PlaceCategory.CUSTOM, VerifiedPlacesManager.PlaceCategory.parse("OTHER"))
        assertEquals(VerifiedPlacesManager.PlaceCategory.GYM, VerifiedPlacesManager.PlaceCategory.parse("gym"))
        assertEquals(VerifiedPlacesManager.PlaceCategory.TRAVEL, VerifiedPlacesManager.PlaceCategory.parse("TRAVEL_DESTINATION"))
    }

    @Test
    fun verifiedPlaceJsonRoundTripPreservesAddressNotesAndConfirmationStatus() {
        val original = VerifiedPlacesManager.VerifiedPlace(
            placeId = "place_college_test",
            accountId = "user_lok",
            placeName = VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME,
            category = VerifiedPlacesManager.PlaceCategory.COLLEGE,
            latitude = 12.8718,
            longitude = 80.2209,
            geofenceRadiusMeters = 450.0,
            gpsAccuracyMeters = 10.5,
            confirmedAt = "2026-12-09 18:10:00",
            lastVerifiedAt = "2026-12-09 18:10:00",
            userId = "user_lok",
            deviceId = "android_a55",
            address = "OMR, Chennai",
            notes = "Main campus",
            confirmationStatus = "CONFIRMED",
            confirmedAtUtc = "2026-12-09T12:40:00Z",
            lastVerifiedAtUtc = "2026-12-09T12:40:00Z"
        )
        val decoded = VerifiedPlacesManager.VerifiedPlace.fromJson(original.toJson())
        assertNotNull(decoded)
        assertEquals(original.placeId, decoded!!.placeId)
        assertEquals("OMR, Chennai", decoded.address)
        assertEquals("Main campus", decoded.notes)
        assertEquals("CONFIRMED", decoded.confirmationStatus)
        assertTrue(decoded.isConfirmed())
    }

    @Test
    fun hydrationEvaluationAllows9AmTo3PmAtVerifiedMobileSitesAndRequiresAfter4Pm() {
        val college = VerifiedPlacesManager.VerifiedPlace(
            placeId = "pl_col",
            placeName = VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME,
            category = VerifiedPlacesManager.PlaceCategory.COLLEGE,
            latitude = 12.8718,
            longitude = 80.2209,
            geofenceRadiusMeters = 500.0,
            confirmedAt = "2026-12-09T09:00:00Z"
        )
        val morningEval = VerifiedPlacesManager.evaluateLocation(
            places = listOf(college),
            latitude = 12.8719,
            longitude = 80.2210,
            accuracyMeters = 12.0,
            permissionDenied = false,
            istHour = 11,
            confirmedByUser = false
        )
        assertEquals(VerifiedPlacesManager.LocationState.LOCATION_VERIFIED, morningEval.state)
        assertTrue(morningEval.allowLiveDrinkingWithoutTransparentBottle)
        assertFalse(morningEval.requiresLocationConfirmationAfter4Pm)

        val eveningUnconfirmed = VerifiedPlacesManager.evaluateLocation(
            places = listOf(college),
            latitude = 12.8719,
            longitude = 80.2210,
            accuracyMeters = 12.0,
            permissionDenied = false,
            istHour = 17,
            confirmedByUser = false
        )
        assertTrue(eveningUnconfirmed.after4PmIst)
        assertTrue(eveningUnconfirmed.requiresLocationConfirmationAfter4Pm)
    }

    @Test
    fun dietAndHealthUiDoesNotOwnVerifiedPlacesCardAndPreservesHydrationWorkflows() {
        val dietFile = File("src/main/java/com/strictrecords/app/DietAndHealthUi.kt")
        val src = if (dietFile.exists()) dietFile.readText() else File("android/app/src/main/java/com/strictrecords/app/DietAndHealthUi.kt").readText()
        assertFalse("MY VERIFIED PLACES & POLICY card must be removed from Diet", src.contains("MY VERIFIED PLACES & POLICY"))
        assertFalse("renderVerifiedPlacesHydrationPanel must be removed from Diet", src.contains("fun renderVerifiedPlacesHydrationPanel"))
        assertTrue("Transparent bottle / Two-photo capture must remain intact", src.contains("TWO_PHOTO"))
        assertTrue("Live Drinking Capture must remain intact", src.contains("LIVE_DRINKING"))
    }

    @Test
    fun istTimestampFormattingConvertsUtcIsoCleanly() {
        val formatted = VerifiedPlacesManager.formatIstDisplay("2026-12-09T12:30:00Z")
        assertTrue("Expected IST formatted timestamp, got: $formatted", formatted.contains("IST"))
        assertTrue(formatted.contains("06:00 PM"))
    }
}
