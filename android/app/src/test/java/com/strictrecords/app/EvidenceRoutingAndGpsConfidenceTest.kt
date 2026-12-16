package com.strictrecords.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EvidenceRoutingAndGpsConfidenceTest {
    @Test
    fun evidenceActivityResultCodesDoNotOverlap() {
        assertTrue(EvidenceActivityRequestCodes.areDistinct())
        assertFalse(EvidenceActivityRequestCodes.HOURLY_EVIDENCE_PICK == EvidenceActivityRequestCodes.DISH_CAMERA_CAPTURE)
        assertFalse(EvidenceActivityRequestCodes.HOURLY_EVIDENCE_PICK == EvidenceActivityRequestCodes.DISH_GALLERY_PICK)
        assertFalse(EvidenceActivityRequestCodes.COLLEGE_ANNOUNCEMENT_PICK == EvidenceActivityRequestCodes.COLLEGE_RETROSPECTIVE_PHOTO_PICK)
        assertFalse(EvidenceActivityRequestCodes.DISH_GALLERY_PICK == LiveDrinkingCameraActivity.REQUEST_CODE)
    }

    @Test
    fun geofenceRequiresTheEntireAccuracyCircleToBeInside() {
        assertEquals(GpsConfidencePolicy.GeofenceConfidence.INSIDE, GpsConfidencePolicy.classify(40.0, 10.0, 50.0))
        assertEquals(GpsConfidencePolicy.GeofenceConfidence.OUTSIDE, GpsConfidencePolicy.classify(61.0, 10.0, 50.0))
        assertEquals(GpsConfidencePolicy.GeofenceConfidence.UNCERTAIN, GpsConfidencePolicy.classify(50.0, 10.0, 50.0))
        assertEquals(GpsConfidencePolicy.GeofenceConfidence.UNCERTAIN, GpsConfidencePolicy.classify(25.0, null, 50.0))
    }

    @Test
    fun attendanceSlotsRejectMalformedOrOutOfRangeTimes() {
        assertEquals(0, CollegeAttendanceManager.calculateSlots("24:00", "25:00").slotCount)
        assertEquals(0, CollegeAttendanceManager.calculateSlots("09:75", "10:30").slotCount)
        assertEquals(0, CollegeAttendanceManager.calculateSlots("9:00", "10:00").slotCount)
        assertEquals(1, CollegeAttendanceManager.calculateSlots("09:00", "10:00").slotCount)
    }
}
