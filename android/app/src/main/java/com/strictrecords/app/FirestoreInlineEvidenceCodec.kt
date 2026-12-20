@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Pure codec and Firestore serialized-size validator for Firestore inline evidence payloads (R2).
 *
 * Guarantees:
 * - Files <= 250 KB (256,000 bytes) preserve exact original bytes (`ORIGINAL_EVIDENCE_SYNCED`,
 *   `inline_payload_b64` populated, `inline_preview_b64` omitted, `transformation_type = "NONE"`).
 * - Files > 250 KB are rejected with `OVERSIZED_DOCUMENT` unless `allowDerivativePreview == true`,
 *   in which case a compact JPEG derivative (`INLINE_PREVIEW_SYNCED`, `inline_preview_b64` populated,
 *   `fullOriginalUploaded = false`) is produced while keeping original vs derivative SHA-256 separate.
 * - Enforces serialized Firestore document size < 900,000 bytes and <= 50 keys (within 60-key rule cap).
 */
object FirestoreInlineEvidenceCodec {
    const val MAX_INLINE_ORIGINAL_BYTES = 250 * 1024 // 256,000 bytes
    const val MAX_FIRESTORE_SERIALIZED_BYTES = 900_000
    const val MAX_EVIDENCE_DOC_KEYS = 50

    const val STORAGE_MODE_INLINE = "firestore_inline"
    const val SYNC_FIDELITY_ORIGINAL = "ORIGINAL_EVIDENCE_SYNCED"
    const val SYNC_FIDELITY_PREVIEW = "INLINE_PREVIEW_SYNCED"
    const val PAYLOAD_FORMAT_ORIGINAL = "BASE64_ORIGINAL"
    const val PAYLOAD_FORMAT_PREVIEW = "BASE64_PREVIEW"
    const val TRANSFORMATION_NONE = "NONE"
    const val TRANSFORMATION_JPEG_RESIZE_COMPRESS = "JPEG_RESIZE_COMPRESS"

    data class EncodedInlinePayload(
        val syncFidelity: String,
        val storageMode: String,
        val payloadFormat: String,
        val inlinePayloadB64: String?,
        val inlinePreviewB64: String?,
        val originalByteSize: Long,
        val storedByteSize: Long,
        val originalSha256: String,
        val derivativeSha256: String?,
        val transformationType: String,
        val fullOriginalUploaded: Boolean
    )

    data class EncodeResult(
        val success: Boolean,
        val payload: EncodedInlinePayload? = null,
        val failureKind: UploadFailureKind = UploadFailureKind.NONE,
        val error: String = ""
    )

    private val B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val B64_DECODE = IntArray(256) { -1 }.apply {
        for (i in B64_CHARS.indices) this[B64_CHARS[i].code] = i
    }

    fun encodeBase64NoWrap(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val has1 = i + 1 < bytes.size
            val has2 = i + 2 < bytes.size
            val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
            out.append(B64_CHARS[b0 ushr 2])
            out.append(B64_CHARS[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            out.append(if (has1) B64_CHARS[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
            out.append(if (has2) B64_CHARS[b2 and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    fun decodeBase64(b64: String): ByteArray? {
        val clean = b64.filterNot { it.isWhitespace() }
        if (clean.isEmpty()) return ByteArray(0)
        if (clean.length % 4 != 0) return null
        val out = ByteArrayOutputStream((clean.length / 4) * 3)
        var i = 0
        while (i < clean.length) {
            val c0 = clean[i]
            val c1 = clean[i + 1]
            val c2 = clean[i + 2]
            val c3 = clean[i + 3]
            val v0 = if (c0.code < 256) B64_DECODE[c0.code] else -1
            val v1 = if (c1.code < 256) B64_DECODE[c1.code] else -1
            if (v0 < 0 || v1 < 0) return null
            val v2 = if (c2 == '=') -2 else if (c2.code < 256) B64_DECODE[c2.code] else -1
            val v3 = if (c3 == '=') -2 else if (c3.code < 256) B64_DECODE[c3.code] else -1
            if (v2 == -1 || v3 == -1) return null
            out.write((v0 shl 2) or (v1 ushr 4))
            if (v2 >= 0) {
                out.write(((v1 and 0x0F) shl 4) or (v2 ushr 2))
                if (v3 >= 0) {
                    out.write(((v2 and 0x03) shl 6) or v3)
                }
            }
            i += 4
        }
        return out.toByteArray()
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun md5Base64(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        return encodeBase64NoWrap(digest)
    }

    fun isValidImageHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val isJpeg = bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        val isPng = bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
        val isWebp = bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        val isGif = bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte()
        return isJpeg || isPng || isWebp || isGif
    }

    fun isSupportedMimeType(mimeType: String): Boolean {
        val clean = mimeType.trim().lowercase(Locale.US)
        return clean.isBlank() || clean in setOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/gif")
    }

    fun encodeForInlineFallback(
        originalBytes: ByteArray,
        mimeType: String = "image/jpeg",
        allowDerivativePreview: Boolean = false
    ): EncodeResult {
        if (originalBytes.isEmpty()) {
            return EncodeResult(
                success = false,
                failureKind = UploadFailureKind.INVALID_EVIDENCE,
                error = ImageUploadTelemetry.MSG_INVALID_EVIDENCE
            )
        }
        if (!isSupportedMimeType(mimeType) || !isValidImageHeader(originalBytes)) {
            return EncodeResult(
                success = false,
                failureKind = UploadFailureKind.INVALID_EVIDENCE,
                error = ImageUploadTelemetry.MSG_INVALID_EVIDENCE
            )
        }

        val originalSha = sha256Hex(originalBytes)
        if (originalBytes.size <= MAX_INLINE_ORIGINAL_BYTES) {
            val b64 = encodeBase64NoWrap(originalBytes)
            return EncodeResult(
                success = true,
                payload = EncodedInlinePayload(
                    syncFidelity = SYNC_FIDELITY_ORIGINAL,
                    storageMode = STORAGE_MODE_INLINE,
                    payloadFormat = PAYLOAD_FORMAT_ORIGINAL,
                    inlinePayloadB64 = b64,
                    inlinePreviewB64 = null,
                    originalByteSize = originalBytes.size.toLong(),
                    storedByteSize = originalBytes.size.toLong(),
                    originalSha256 = originalSha,
                    derivativeSha256 = null,
                    transformationType = TRANSFORMATION_NONE,
                    fullOriginalUploaded = true
                )
            )
        }

        if (!allowDerivativePreview) {
            return EncodeResult(
                success = false,
                failureKind = UploadFailureKind.OVERSIZED_DOCUMENT,
                error = ImageUploadTelemetry.MSG_OVERSIZED_DOCUMENT
            )
        }

        val previewBytes = buildCompactPreviewJpeg(originalBytes, MAX_INLINE_ORIGINAL_BYTES)
        if (previewBytes == null || previewBytes.isEmpty() || previewBytes.size > MAX_INLINE_ORIGINAL_BYTES) {
            return EncodeResult(
                success = false,
                failureKind = UploadFailureKind.OVERSIZED_DOCUMENT,
                error = ImageUploadTelemetry.MSG_OVERSIZED_DOCUMENT
            )
        }
        val previewSha = sha256Hex(previewBytes)
        val previewB64 = encodeBase64NoWrap(previewBytes)
        return EncodeResult(
            success = true,
            payload = EncodedInlinePayload(
                syncFidelity = SYNC_FIDELITY_PREVIEW,
                storageMode = STORAGE_MODE_INLINE,
                payloadFormat = PAYLOAD_FORMAT_PREVIEW,
                inlinePayloadB64 = null,
                inlinePreviewB64 = previewB64,
                originalByteSize = originalBytes.size.toLong(),
                storedByteSize = previewBytes.size.toLong(),
                originalSha256 = originalSha,
                derivativeSha256 = previewSha,
                transformationType = TRANSFORMATION_JPEG_RESIZE_COMPRESS,
                fullOriginalUploaded = false
            )
        )
    }

    private fun buildCompactPreviewJpeg(originalBytes: ByteArray, maxBytes: Int): ByteArray? {
        return ResourceAwareTaskCoordinator.runWithCpuHeavyPermit(
            priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED,
            timeoutMs = 30_000L
        ) {
            buildCompactPreviewJpegInternal(originalBytes, maxBytes)
        }
    }

    private fun buildCompactPreviewJpegInternal(originalBytes: ByteArray, maxBytes: Int): ByteArray? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(originalBytes, 0, originalBytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sampleSize = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sampleSize > 1024) sampleSize *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bmp = BitmapFactory.decodeByteArray(originalBytes, 0, originalBytes.size, decodeOpts)
                ?: return@runCatching null
            try {
                val baos = ByteArrayOutputStream()
                var quality = 78
                while (quality >= 28) {
                    baos.reset()
                    bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                    if (baos.size() <= maxBytes) {
                        return@runCatching baos.toByteArray()
                    }
                    quality -= 12
                }
                val scaled = Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width / 2).coerceAtLeast(160),
                    (bmp.height / 2).coerceAtLeast(160),
                    true
                )
                try {
                    baos.reset()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 55, baos)
                    if (baos.size() <= maxBytes) baos.toByteArray() else null
                } finally {
                    scaled.recycle()
                }
            } finally {
                bmp.recycle()
            }
        }.getOrNull()
    }

    fun buildCanonicalFirestoreDocument(
        workspaceId: String,
        ownerUid: String,
        deviceId: String,
        submissionId: String,
        evidenceId: String,
        batchId: String,
        activityId: String,
        sessionId: String,
        taskCategory: String,
        taskType: String,
        direction: String,
        date: String,
        captureTimestampIso: String,
        timezone: String,
        fileName: String,
        mimeType: String,
        encoded: EncodedInlinePayload,
        nowIso: String,
        nowMs: Long,
        operationId: String = UUID.randomUUID().toString(),
        validationStatus: String = "SUBMITTED_PENDING_EVALUATION",
        aiValidationStatus: String = "AI_VALIDATION_PENDING"
    ): LinkedHashMap<String, Any?> {
        val docId = FirebaseFirestoreSyncEngine.sanitizeDocumentId(submissionId)
        val cleanDate = date.ifBlank { "undated" }
        val storagePath = "firestore_inline/$cleanDate/$evidenceId"
        val doc = linkedMapOf<String, Any?>(
            "entity_table" to "evidence",
            "entity_key" to docId,
            "operation_id" to operationId,
            "source_device_id" to deviceId.ifBlank { "android_local" },
            "owner_uid" to ownerUid,
            "user_id" to workspaceId,
            "workspace_id" to workspaceId,
            "is_deleted" to false,
            "server_version_ms" to nowMs,
            "updated_at" to nowIso,
            "created_at" to nowIso,
            "evidence_id" to evidenceId,
            "submission_id" to submissionId,
            "batch_id" to batchId.ifBlank { submissionId },
            "task_category" to taskCategory.ifBlank { taskType },
            "task_type" to taskType,
            "evidence_type" to taskType,
            "evidence_date" to cleanDate,
            "date" to cleanDate,
            "capture_timestamp" to captureTimestampIso.ifBlank { nowIso },
            "timezone" to timezone.ifBlank { "Asia/Kolkata" },
            "upload_provider" to UploadProvider.FIRESTORE_INLINE.name,
            "storage_mode" to encoded.storageMode,
            "sync_fidelity" to encoded.syncFidelity,
            "payload_format" to encoded.payloadFormat,
            "storage_path" to storagePath,
            "file_name" to fileName.ifBlank { "$evidenceId.jpg" },
            "mime_type" to mimeType.ifBlank { "image/jpeg" },
            "original_byte_size" to encoded.originalByteSize,
            "stored_byte_size" to encoded.storedByteSize,
            "file_size_bytes" to encoded.originalByteSize,
            "original_sha256" to encoded.originalSha256,
            "sha256_checksum" to encoded.originalSha256,
            "sha256_hash" to encoded.originalSha256,
            "transformation_type" to encoded.transformationType,
            "validation_status" to validationStatus,
            "ai_validation_status" to aiValidationStatus
        )
        if (activityId.isNotBlank()) doc["activity_id"] = activityId
        if (sessionId.isNotBlank()) {
            doc["session_id"] = sessionId
            doc["verification_session_id"] = sessionId
        }
        if (direction.isNotBlank()) {
            doc["direction"] = direction
            doc["challenge_direction"] = direction
        }
        if (encoded.syncFidelity == SYNC_FIDELITY_ORIGINAL && !encoded.inlinePayloadB64.isNullOrBlank()) {
            doc["inline_payload_b64"] = encoded.inlinePayloadB64
        } else if (encoded.syncFidelity == SYNC_FIDELITY_PREVIEW && !encoded.inlinePreviewB64.isNullOrBlank()) {
            doc["inline_preview_b64"] = encoded.inlinePreviewB64
            encoded.derivativeSha256?.let { doc["derivative_sha256"] = it }
        }
        return doc
    }

    /**
     * Estimates Firestore serialized document bytes (including document name overhead,
     * UTF-8 field keys, string values, numbers, booleans, nested maps/lists).
     * Reference: https://firebase.google.com/docs/firestore/storage-size
     */
    fun estimateSerializedDocumentBytes(doc: Map<String, Any?>, documentPathOverheadBytes: Int = 128): Int {
        var total = 32 + documentPathOverheadBytes
        for ((k, v) in doc) {
            total += k.toByteArray(Charsets.UTF_8).size + 1
            total += estimateFieldValueBytes(v)
        }
        return total
    }

    private fun estimateFieldValueBytes(value: Any?): Int = when (value) {
        null -> 1
        is Boolean -> 1
        is Int, is Long, is Float, is Double -> 8
        is String -> value.toByteArray(Charsets.UTF_8).size + 1
        is Map<*, *> -> {
            var sum = 0
            for ((mk, mv) in value) {
                if (mk != null) {
                    sum += mk.toString().toByteArray(Charsets.UTF_8).size + 1
                    sum += estimateFieldValueBytes(mv)
                }
            }
            sum + 1
        }
        is List<*> -> value.sumOf { estimateFieldValueBytes(it) } + 1
        else -> value.toString().toByteArray(Charsets.UTF_8).size + 1
    }

    fun validateFirestoreDocumentBudget(doc: Map<String, Any?>): Pair<Boolean, String> {
        if (doc.size > MAX_EVIDENCE_DOC_KEYS) {
            return false to "OVERSIZED_DOCUMENT: Evidence document has ${doc.size} keys (max $MAX_EVIDENCE_DOC_KEYS)"
        }
        val estimated = estimateSerializedDocumentBytes(doc)
        if (estimated >= MAX_FIRESTORE_SERIALIZED_BYTES) {
            return false to "OVERSIZED_DOCUMENT: Estimated Firestore document size $estimated bytes exceeds safe budget ($MAX_FIRESTORE_SERIALIZED_BYTES bytes)"
        }
        return true to ""
    }
}
