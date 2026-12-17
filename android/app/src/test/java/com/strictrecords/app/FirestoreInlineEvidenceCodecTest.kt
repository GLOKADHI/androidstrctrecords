package com.strictrecords.app

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FirestoreInlineEvidenceCodecTest {

    companion object {
        const val TARGET_SUBMISSION_ID = "wk_sub_20261216_3ce369cecbd4"
        const val TARGET_EVIDENCE_ID = "wk_ev_20261216_737d72a4fb0a"
        const val TARGET_FILE_NAME = "wk_ev_20261216_737d72a4fb0a.jpg"
        const val TARGET_BYTES_LEN = 48_029
    }

    private fun buildDeterministicJpegBytes(totalBytes: Int): ByteArray {
        require(totalBytes >= 16)
        val out = ByteArray(totalBytes)
        out[0] = 0xFF.toByte()
        out[1] = 0xD8.toByte()
        out[2] = 0xFF.toByte()
        out[3] = 0xE0.toByte()
        for (i in 4 until totalBytes - 2) {
            out[i] = ((i * 37 + 19) and 0xFF).toByte()
        }
        out[totalBytes - 2] = 0xFF.toByte()
        out[totalBytes - 1] = 0xD9.toByte()
        return out
    }

    private fun buildOversizedRealJpegBytes(): ByteArray {
        val width = 1200
        val height = 1200
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height)
        var seed = 0x1234567
        for (i in pixels.indices) {
            seed = seed * 1664525 + 1013904223
            val r = (seed ushr 16) and 0xFF
            val g = (seed ushr 8) and 0xFF
            val b = seed and 0xFF
            pixels[i] = Color.rgb(r, g, b)
        }
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 100, baos)
        bmp.recycle()
        val raw = baos.toByteArray()
        if (raw.size > FirestoreInlineEvidenceCodec.MAX_INLINE_ORIGINAL_BYTES) {
            return raw
        }
        // Fallback: inject valid JPEG COM segments before EOI so BitmapFactory still decodes cleanly
        val padded = ByteArrayOutputStream()
        val bodyLen = (raw.size - 2).coerceAtLeast(2)
        padded.write(raw, 0, bodyLen)
        while (padded.size() <= FirestoreInlineEvidenceCodec.MAX_INLINE_ORIGINAL_BYTES + 20_000) {
            val payloadLen = 32_000
            val segLen = payloadLen + 2
            padded.write(0xFF)
            padded.write(0xFE)
            padded.write((segLen ushr 8) and 0xFF)
            padded.write(segLen and 0xFF)
            padded.write(ByteArray(payloadLen) { 0x41 })
        }
        padded.write(0xFF)
        padded.write(0xD9)
        return padded.toByteArray()
    }

    @Test
    fun exact48029ByteWakeUpFixture_encodesOriginalWithinBudgetAnd50KeyCap() {
        val fixtureBytes = buildDeterministicJpegBytes(TARGET_BYTES_LEN)
        val expectedSha = FirestoreInlineEvidenceCodec.sha256Hex(fixtureBytes)
        assertEquals(64, expectedSha.length)

        val encodeRes = FirestoreInlineEvidenceCodec.encodeForInlineFallback(
            originalBytes = fixtureBytes,
            mimeType = "image/jpeg",
            allowDerivativePreview = false
        )
        assertTrue(encodeRes.success)
        val payload = encodeRes.payload
        assertNotNull(payload)
        payload!!

        assertEquals(FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL, payload.syncFidelity)
        assertEquals(FirestoreInlineEvidenceCodec.STORAGE_MODE_INLINE, payload.storageMode)
        assertEquals(FirestoreInlineEvidenceCodec.PAYLOAD_FORMAT_ORIGINAL, payload.payloadFormat)
        assertEquals(TARGET_BYTES_LEN.toLong(), payload.originalByteSize)
        assertEquals(TARGET_BYTES_LEN.toLong(), payload.storedByteSize)
        assertEquals(expectedSha, payload.originalSha256)
        assertNull(payload.derivativeSha256)
        assertEquals(FirestoreInlineEvidenceCodec.TRANSFORMATION_NONE, payload.transformationType)
        assertTrue(payload.fullOriginalUploaded)
        assertNotNull(payload.inlinePayloadB64)
        assertNull(payload.inlinePreviewB64)

        val decoded = FirestoreInlineEvidenceCodec.decodeBase64(payload.inlinePayloadB64!!)
        assertNotNull(decoded)
        assertEquals(TARGET_BYTES_LEN, decoded!!.size)
        assertArrayEquals(fixtureBytes, decoded)
        assertEquals(expectedSha, FirestoreInlineEvidenceCodec.sha256Hex(decoded))

        val canonicalDoc = FirestoreInlineEvidenceCodec.buildCanonicalFirestoreDocument(
            workspaceId = "ws_user_lok",
            ownerUid = "uid_owner_1",
            deviceId = "dev_android_1",
            submissionId = TARGET_SUBMISSION_ID,
            evidenceId = TARGET_EVIDENCE_ID,
            batchId = TARGET_SUBMISSION_ID,
            activityId = "act_wakeup_2026-12-16",
            sessionId = "wake_sess_20261216",
            taskCategory = "WAKE_UP",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            direction = "LEFT",
            date = "2026-12-16",
            captureTimestampIso = "2026-12-16T10:34:50+05:30",
            timezone = "Asia/Kolkata",
            fileName = TARGET_FILE_NAME,
            mimeType = "image/jpeg",
            encoded = payload,
            nowIso = "2026-12-16T16:04:50Z",
            nowMs = 1_797_437_090_000L
        )

        assertEquals(TARGET_EVIDENCE_ID, canonicalDoc["evidence_id"])
        assertEquals(TARGET_SUBMISSION_ID, canonicalDoc["submission_id"])
        assertEquals("WAKE_UP_HEAD_POSE_CHALLENGE", canonicalDoc["task_type"])
        assertEquals("LEFT", canonicalDoc["direction"])
        assertEquals("LEFT", canonicalDoc["challenge_direction"])
        assertEquals(FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL, canonicalDoc["sync_fidelity"])
        assertEquals(FirestoreInlineEvidenceCodec.TRANSFORMATION_NONE, canonicalDoc["transformation_type"])
        assertEquals(TARGET_BYTES_LEN.toLong(), canonicalDoc["original_byte_size"])
        assertEquals(TARGET_BYTES_LEN.toLong(), canonicalDoc["stored_byte_size"])
        assertEquals(expectedSha, canonicalDoc["original_sha256"])
        assertTrue(canonicalDoc.containsKey("inline_payload_b64"))
        assertFalse(canonicalDoc.containsKey("inline_preview_b64"))

        // Key cap <= 50 (well within firestore.rules 60-key cap) and exact allowlist membership
        assertTrue("Expected <= 50 keys, got ${canonicalDoc.size}", canonicalDoc.size <= 50)
        assertTrue("Expected <= 60 keys, got ${canonicalDoc.size}", canonicalDoc.size <= 60)
        val unknownKeys = canonicalDoc.keys - FirebaseFirestoreSyncEngine.ALLOWED_EVIDENCE_FIELDS
        assertTrue("Unexpected keys outside ALLOWED_EVIDENCE_FIELDS: $unknownKeys", unknownKeys.isEmpty())

        val serializedBytes = FirestoreInlineEvidenceCodec.estimateSerializedDocumentBytes(canonicalDoc)
        assertTrue("Expected < 900,000 bytes, got $serializedBytes", serializedBytes < 900_000)
        val (budgetOk, budgetErr) = FirestoreInlineEvidenceCodec.validateFirestoreDocumentBudget(canonicalDoc)
        assertTrue("Budget validation failed: $budgetErr", budgetOk)
    }

    @Test
    fun oversizedImageWithoutDerivative_returnsOversizedDocument() {
        val oversizedBytes = buildDeterministicJpegBytes(FirestoreInlineEvidenceCodec.MAX_INLINE_ORIGINAL_BYTES + 12_000)
        val res = FirestoreInlineEvidenceCodec.encodeForInlineFallback(
            originalBytes = oversizedBytes,
            mimeType = "image/jpeg",
            allowDerivativePreview = false
        )
        assertFalse(res.success)
        assertNull(res.payload)
        assertEquals(UploadFailureKind.OVERSIZED_DOCUMENT, res.failureKind)
    }

    @Test
    fun oversizedImageWithDerivativePreview_encodesPreviewWithSeparateHashesAndFullOriginalFalse() {
        val oversizedJpeg = buildOversizedRealJpegBytes()
        assertTrue(oversizedJpeg.size > FirestoreInlineEvidenceCodec.MAX_INLINE_ORIGINAL_BYTES)
        val originalSha = FirestoreInlineEvidenceCodec.sha256Hex(oversizedJpeg)

        val res = FirestoreInlineEvidenceCodec.encodeForInlineFallback(
            originalBytes = oversizedJpeg,
            mimeType = "image/jpeg",
            allowDerivativePreview = true
        )
        assertTrue("Expected preview encoding to succeed, got ${res.failureKind}: ${res.error}", res.success)
        val payload = res.payload!!

        assertEquals(FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW, payload.syncFidelity)
        assertEquals(FirestoreInlineEvidenceCodec.PAYLOAD_FORMAT_PREVIEW, payload.payloadFormat)
        assertEquals(FirestoreInlineEvidenceCodec.TRANSFORMATION_JPEG_RESIZE_COMPRESS, payload.transformationType)
        assertFalse(payload.fullOriginalUploaded)
        assertNull(payload.inlinePayloadB64)
        assertNotNull(payload.inlinePreviewB64)
        assertNotNull(payload.derivativeSha256)
        assertEquals(originalSha, payload.originalSha256)
        assertNotEquals(payload.originalSha256, payload.derivativeSha256)
        assertEquals(oversizedJpeg.size.toLong(), payload.originalByteSize)
        assertTrue(payload.storedByteSize in 1L..FirestoreInlineEvidenceCodec.MAX_INLINE_ORIGINAL_BYTES.toLong())

        val doc = FirestoreInlineEvidenceCodec.buildCanonicalFirestoreDocument(
            workspaceId = "ws_user_lok",
            ownerUid = "uid_owner_1",
            deviceId = "dev_android_1",
            submissionId = "sub_preview_over_250kb",
            evidenceId = "ev_preview_over_250kb",
            batchId = "sub_preview_over_250kb",
            activityId = "act_hourly_1",
            sessionId = "sess_1",
            taskCategory = "STUDY",
            taskType = "HOURLY",
            direction = "",
            date = "2026-12-16",
            captureTimestampIso = "2026-12-16T16:04:50Z",
            timezone = "Asia/Kolkata",
            fileName = "large.jpg",
            mimeType = "image/jpeg",
            encoded = payload,
            nowIso = "2026-12-16T16:04:50Z",
            nowMs = 1_797_437_090_000L
        )
        assertFalse(doc.containsKey("inline_payload_b64"))
        assertTrue(doc.containsKey("inline_preview_b64"))
        assertEquals(payload.derivativeSha256, doc["derivative_sha256"])
        assertTrue(doc.size <= 50)
        assertTrue(FirestoreInlineEvidenceCodec.validateFirestoreDocumentBudget(doc).first)
    }

    @Test
    fun invalidEvidenceAndBudgetOverflow_areRejectedCleanly() {
        val emptyRes = FirestoreInlineEvidenceCodec.encodeForInlineFallback(ByteArray(0), "image/jpeg")
        assertFalse(emptyRes.success)
        assertEquals(UploadFailureKind.INVALID_EVIDENCE, emptyRes.failureKind)

        val corruptRes = FirestoreInlineEvidenceCodec.encodeForInlineFallback("not-an-image".toByteArray(), "image/jpeg")
        assertFalse(corruptRes.success)
        assertEquals(UploadFailureKind.INVALID_EVIDENCE, corruptRes.failureKind)

        val badMime = FirestoreInlineEvidenceCodec.encodeForInlineFallback(buildDeterministicJpegBytes(1024), "application/pdf")
        assertFalse(badMime.success)
        assertEquals(UploadFailureKind.INVALID_EVIDENCE, badMime.failureKind)

        val tooManyKeys = (1..51).associate { "k_$it" to "v" }
        assertFalse(FirestoreInlineEvidenceCodec.validateFirestoreDocumentBudget(tooManyKeys).first)

        val hugeDoc = mapOf("inline_payload_b64" to "A".repeat(900_000))
        assertFalse(FirestoreInlineEvidenceCodec.validateFirestoreDocumentBudget(hugeDoc).first)
    }
}
