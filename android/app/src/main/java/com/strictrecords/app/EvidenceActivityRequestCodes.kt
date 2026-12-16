package com.strictrecords.app

/** Kept separate because Android dispatches activity results by request code only. */
internal object EvidenceActivityRequestCodes {
    const val HOURLY_EVIDENCE_PICK = 502
    const val DISH_CAMERA_CAPTURE = 520
    const val DISH_GALLERY_PICK = 524
    const val COLLEGE_ANNOUNCEMENT_PICK = 522
    const val COLLEGE_RETROSPECTIVE_PHOTO_PICK = 523

    fun areDistinct(): Boolean =
        setOf(
            HOURLY_EVIDENCE_PICK,
            DISH_CAMERA_CAPTURE,
            DISH_GALLERY_PICK,
            COLLEGE_ANNOUNCEMENT_PICK,
            COLLEGE_RETROSPECTIVE_PHOTO_PICK,
            LiveDrinkingCameraActivity.REQUEST_CODE
        ).size == 6
}
