@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * Pure models and deterministic byte/stage telemetry helpers for the
 * rectangular Image Upload & 7-Stage Analysis Progress Panel and
 * persistent [EvidencePipelineRepository].
 */
enum class ImageTransferState(val label: String) {
    WAITING("Waiting to upload"),
    UPLOADING("Uploading"),
    STALLED_RETRYING("Stalled · Retrying"),
    UPLOADED("Uploaded"),
    FAILED("Failed"),
    QUEUED_OFFLINE("Queued offline");

    val isDoneUploading: Boolean
        get() = this == UPLOADED

    val isRetryable: Boolean
        get() = this == FAILED || this == STALLED_RETRYING || this == QUEUED_OFFLINE
}

enum class UploadFailureKind {
    NONE,
    INVALID_EVIDENCE,
    MISSING_LOCAL_FILE,
    CHECKSUM_MISMATCH,
    AUTH_ERROR,
    FIRESTORE_PERMISSION_DENIED,
    OVERSIZED_DOCUMENT,
    STORAGE_BUCKET_UNAVAILABLE,
    NETWORK_UNAVAILABLE,
    SERVER_UNREACHABLE,
    BACKEND_TIMEOUT,
    TRANSFER_ERROR
}

enum class AnalysisStage(val stepNumber: Int, val title: String) {
    UPLOADING_IMAGES(1, "Uploading images"),
    WAITING_FOR_SERVER_ACK(2, "Waiting for server acknowledgement"),
    GEMMA_GEMINI_ANALYSIS(3, "Gemma/Gemini analysis"),
    MULTI_IMAGE_CONSISTENCY_CHECKING(4, "Multi-image consistency checking"),
    DATABASE_SAVE(5, "Database save"),
    POINTS_LEDGER_PROCESSING(6, "Points ledger processing"),
    COMPLETED(7, "Completed");

    companion object {
        val ORDERED_STAGES: List<AnalysisStage> = values().sortedBy { it.stepNumber }

        fun fromWireName(raw: String?): AnalysisStage? {
            val clean = raw?.trim()?.uppercase(Locale.US).orEmpty()
            if (clean.isEmpty()) return null
            return when (clean) {
                "UPLOADING_IMAGES",
                "STAGE_1_PERSIST_EVIDENCE",
                "PERSIST_EVIDENCE",
                "UPLOAD_EVIDENCE",
                "PREPARING_EVIDENCE",
                "UPLOADING_WRITING_EVIDENCE" -> UPLOADING_IMAGES

                "WAITING_FOR_SERVER_ACK",
                "WAITING_FOR_SERVER_ACKNOWLEDGEMENT",
                "VERIFY_BACKEND_RECEIPT",
                "WAITING_FOR_BACKEND_ACK",
                "VERIFYING_EVIDENCE_INTEGRITY" -> WAITING_FOR_SERVER_ACK

                "GEMMA_GEMINI_ANALYSIS",
                "START_AI_VALIDATION",
                "POLL_OR_RECEIVE_VALIDATION_RESULT",
                "QUEUEING_AI_ANALYSIS",
                "RUNNING_AI_ANALYSIS" -> GEMMA_GEMINI_ANALYSIS

                "MULTI_IMAGE_CONSISTENCY_CHECKING",
                "MULTI_IMAGE_CONSISTENCY" -> MULTI_IMAGE_CONSISTENCY_CHECKING

                "DATABASE_SAVE",
                "UPDATE_LOCAL_DATABASE" -> DATABASE_SAVE

                "POINTS_LEDGER_PROCESSING",
                "POINTS_TRANSACTION_PENDING" -> POINTS_LEDGER_PROCESSING

                "COMPLETED",
                "SYNC_FINAL_STATUS",
                "SAVING_RESULTS_AND_SYNCING" -> COMPLETED

                else -> values().firstOrNull { it.name == clean }
            }
        }
    }
}

/**
 * Canonical 7-stage persistent pipeline enum (R3).
 */
enum class PipelineStage(val stepNumber: Int, val displayName: String) {
    PREPARING_EVIDENCE(1, "Preparing Evidence"),
    UPLOADING_WRITING_EVIDENCE(2, "Uploading / Writing Evidence"),
    WAITING_FOR_BACKEND_ACK(3, "Waiting for Backend Acknowledgement"),
    VERIFYING_EVIDENCE_INTEGRITY(4, "Verifying Evidence Integrity"),
    QUEUEING_AI_ANALYSIS(5, "Queueing AI Analysis"),
    RUNNING_AI_ANALYSIS(6, "Running AI Analysis"),
    SAVING_RESULTS_AND_SYNCING(7, "Saving Results and Synchronizing");

    fun toLegacyAnalysisStage(): AnalysisStage = when (this) {
        PREPARING_EVIDENCE,
        UPLOADING_WRITING_EVIDENCE -> AnalysisStage.UPLOADING_IMAGES
        WAITING_FOR_BACKEND_ACK,
        VERIFYING_EVIDENCE_INTEGRITY -> AnalysisStage.WAITING_FOR_SERVER_ACK
        QUEUEING_AI_ANALYSIS,
        RUNNING_AI_ANALYSIS -> AnalysisStage.GEMMA_GEMINI_ANALYSIS
        SAVING_RESULTS_AND_SYNCING -> AnalysisStage.COMPLETED
    }

    companion object {
        val ORDERED_STAGES: List<PipelineStage> = values().sortedBy { it.stepNumber }

        fun fromWireName(raw: String?): PipelineStage? {
            val clean = raw?.trim()?.uppercase(Locale.US).orEmpty()
            if (clean.isEmpty()) return null
            return values().firstOrNull { it.name == clean }
                ?: AnalysisStage.fromWireName(clean)?.let { fromLegacyAnalysisStage(it) }
        }

        fun fromLegacyAnalysisStage(stage: AnalysisStage): PipelineStage = when (stage) {
            AnalysisStage.UPLOADING_IMAGES -> UPLOADING_WRITING_EVIDENCE
            AnalysisStage.WAITING_FOR_SERVER_ACK -> WAITING_FOR_BACKEND_ACK
            AnalysisStage.GEMMA_GEMINI_ANALYSIS -> RUNNING_AI_ANALYSIS
            AnalysisStage.MULTI_IMAGE_CONSISTENCY_CHECKING -> RUNNING_AI_ANALYSIS
            AnalysisStage.DATABASE_SAVE -> SAVING_RESULTS_AND_SYNCING
            AnalysisStage.POINTS_LEDGER_PROCESSING -> SAVING_RESULTS_AND_SYNCING
            AnalysisStage.COMPLETED -> SAVING_RESULTS_AND_SYNCING
        }
    }
}

enum class StageStatus {
    PENDING,
    IN_PROGRESS,
    COMPLETED,
    FAILED,
    RETRY_REQUIRED,
    SKIPPED
}

data class StageProgressRecord(
    val submissionId: String,
    val stageId: PipelineStage,
    val stepNumber: Int = stageId.stepNumber,
    val displayName: String = stageId.displayName,
    val status: StageStatus = StageStatus.PENDING,
    val startedAtMs: Long = 0L,
    val completedAtMs: Long = 0L,
    val error: String = "",
    val retryCount: Int = 0
)

enum class UploadProvider {
    NONE,
    CLOUD_STORAGE,
    FIRESTORE_INLINE,
    LOCAL_PROXY
}

enum class FirestoreWriteOpState(val label: String) {
    IDLE("Idle"),
    WRITING_EVIDENCE("Writing evidence"),
    WAITING_FOR_COMMIT("Waiting for commit"),
    COMMIT_ACKNOWLEDGED("Commit acknowledged"),
    FAILED("Write failed");

    companion object {
        fun fromWireName(raw: String?): FirestoreWriteOpState {
            val clean = raw?.trim()?.uppercase(Locale.US).orEmpty()
            return values().firstOrNull { it.name == clean } ?: IDLE
        }
    }
}

data class TransportProgressState(
    val provider: UploadProvider = UploadProvider.NONE,
    val isDeterminateBytes: Boolean = false,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val transferPercent: Int? = null,
    val transferState: ImageTransferState = ImageTransferState.WAITING,
    val firestoreOpState: FirestoreWriteOpState = FirestoreWriteOpState.IDLE,
    val syncFidelity: String = ""
)

data class AiAnalysisJobRecord(
    val jobId: String,
    val submissionId: String,
    val evidenceId: String,
    val modelProvider: String = "",
    val requestTimestampMs: Long = 0L,
    val responseTimestampMs: Long = 0L,
    val processingState: String = STATE_QUEUED,
    val resultRef: String = "",
    val errorMessage: String = "",
    val retryCount: Int = 0,
    val updatedAtMs: Long = 0L
) {
    companion object {
        const val STATE_QUEUED = "Analysis Queued"
        const val STATE_RUNNING = "Analysis Running"
        const val STATE_COMPLETED = "Analysis Completed"
        const val STATE_FAILED = "Analysis Failed"
        const val STATE_RETRY_AVAILABLE = "Retry Available"
    }
}

data class EvidencePipelineRecord(
    val submissionId: String,
    val evidenceId: String,
    val batchId: String,
    val activityId: String,
    val taskType: String,
    val category: String,
    val direction: String,
    val date: String,
    val fileName: String,
    val localFilePath: String,
    val mimeType: String,
    val originalByteSize: Long,
    val storedByteSize: Long,
    val originalSha256: String,
    val derivativeSha256: String,
    val transformationType: String,
    val fullOriginalUploaded: Boolean,
    val storageMode: String,
    val payloadFormat: String,
    val queueState: String,
    val currentStage: PipelineStage,
    val stages: List<StageProgressRecord>,
    val transport: TransportProgressState,
    val retryCount: Int,
    val maxAutoRetries: Int = ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED,
    val nextRetryAtMs: Long,
    val retryRequired: Boolean,
    val failureKind: UploadFailureKind,
    val lastError: String,
    val serverAcknowledgement: String,
    val acknowledgedAtIso: String,
    val acknowledgedAtMs: Long,
    val lastRequestAtMs: Long,
    val updatedAtMs: Long,
    val firestoreDocRef: String,
    val aiJob: AiAnalysisJobRecord?,
    val pointsAwarded: Int,
    val pointsTransactionStatus: String
) {
    val isTerminal: Boolean
        get() = queueState in PersistentUploadQueueManager.States.ALL_TERMINAL_STATES &&
            stages.lastOrNull { it.stageId == PipelineStage.SAVING_RESULTS_AND_SYNCING }?.status == StageStatus.COMPLETED

    val hasActiveWork: Boolean
        get() = !isTerminal

    val isReceiptConfirmed: Boolean
        get() = acknowledgedAtMs > 0L && serverAcknowledgement.isNotBlank()
}

data class ImageUploadItemProgress(
    val submissionId: String,
    val evidenceId: String,
    val batchId: String,
    val imageIndex: Int,
    val displayName: String,
    val localFilePath: String,
    val totalBytes: Long,
    val uploadedBytes: Long,
    val transferState: ImageTransferState,
    val retryCount: Int = 0,
    val lastError: String = "",
    val lastProgressAtMs: Long = 0L,
    val serverAcknowledgement: String = "",
    val analysisStage: AnalysisStage = AnalysisStage.UPLOADING_IMAGES,
    val aiProvider: String = "",
    val aiScore: Int? = null,
    val aiReason: String = "",
    val pointsAwarded: Int = 0,
    val pointsTransactionStatus: String = "PENDING",
    val queueState: String = PersistentUploadQueueManager.States.QUEUED,
    val isStalled: Boolean = false,
    val uploadProvider: UploadProvider = UploadProvider.NONE,
    val firestoreOpState: FirestoreWriteOpState = FirestoreWriteOpState.IDLE,
    val syncFidelity: String = "",
    val fullOriginalUploaded: Boolean = false,
    val pipelineStage: PipelineStage = PipelineStage.fromLegacyAnalysisStage(analysisStage)
) {
    val uploadPercent: Int
        get() = if (syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW) {
            ImageUploadTelemetry.computeUploadPercent(uploadedBytes, totalBytes, null)
        } else {
            ImageUploadTelemetry.computeUploadPercent(uploadedBytes, totalBytes, transferState)
        }

    val formattedProgressLine: String
        get() = ImageUploadTelemetry.formatItemProgressLine(this)

    val canRetryIndividually: Boolean
        get() = transferState.isRetryable
}

data class BatchUploadProgressSnapshot(
    val batchId: String,
    val primarySubmissionId: String,
    val activityId: String,
    val taskType: String,
    val items: List<ImageUploadItemProgress>,
    val totalImages: Int,
    val uploadedImages: Int,
    val remainingImages: Int,
    val failedImages: Int,
    val stalledImages: Int,
    val queuedOfflineImages: Int,
    val totalBytes: Long,
    val uploadedBytes: Long,
    val overallUploadPercent: Int,
    val analysisStage: AnalysisStage,
    val analysisStageDetail: String,
    val isNetworkAvailable: Boolean,
    val hasActiveWork: Boolean,
    val isTerminal: Boolean,
    val pointsAwarded: Int,
    val pointsTransactionStatus: String,
    val aiProvider: String,
    val aiReason: String,
    val verdictState: String,
    val primaryFailureKind: UploadFailureKind = UploadFailureKind.NONE,
    val shortErrorDescription: String = "",
    val pipelineStage: PipelineStage = PipelineStage.fromLegacyAnalysisStage(analysisStage)
) {
    val formattedBytesSummary: String
        get() = "${ImageUploadTelemetry.formatBytes(uploadedBytes)} / ${ImageUploadTelemetry.formatBytes(totalBytes)} · $overallUploadPercent%"

    val isPausedOrFailed: Boolean
        get() = failedImages > 0 || queuedOfflineImages > 0
}

object ImageUploadTelemetry {
    const val STALL_THRESHOLD_MS = 20_000L
    const val MAX_AUTO_RETRIES_BEFORE_FAILED = 5

    const val MSG_INVALID_EVIDENCE = "Local evidence file is missing or invalid — reconciliation required."
    const val MSG_MISSING_LOCAL_FILE = "Local evidence file missing — reconciliation required."
    const val MSG_CHECKSUM_MISMATCH = "Evidence checksum verification failed — original file preserved for manual retry."
    const val MSG_AUTH_FALLBACK = "Authentication expired or required — sign in again to continue upload."
    const val MSG_FIRESTORE_PERMISSION_DENIED = "Cloud permission denied by security rules — check account workspace ownership."
    const val MSG_OVERSIZED_DOCUMENT = "Evidence exceeds Firestore inline document limit (1 MiB) — local original preserved."
    const val MSG_STORAGE_BUCKET_UNAVAILABLE = "Cloud Storage unavailable — switching to Firestore inline evidence."
    const val MSG_NETWORK_UNAVAILABLE = "Network unavailable — evidence saved locally and queued for reconnect."
    const val MSG_SERVER_UNREACHABLE = "Upload paused — waiting for server connection."
    const val MSG_BACKEND_TIMEOUT = "Backend request timed out — evidence preserved for retry."

    fun isRetryableAutomatically(kind: UploadFailureKind): Boolean = when (kind) {
        UploadFailureKind.NETWORK_UNAVAILABLE,
        UploadFailureKind.SERVER_UNREACHABLE,
        UploadFailureKind.BACKEND_TIMEOUT,
        UploadFailureKind.TRANSFER_ERROR -> true
        else -> false
    }

    fun isPermanentFailure(kind: UploadFailureKind): Boolean = when (kind) {
        UploadFailureKind.INVALID_EVIDENCE,
        UploadFailureKind.MISSING_LOCAL_FILE,
        UploadFailureKind.CHECKSUM_MISMATCH,
        UploadFailureKind.AUTH_ERROR,
        UploadFailureKind.FIRESTORE_PERMISSION_DENIED,
        UploadFailureKind.OVERSIZED_DOCUMENT -> true
        else -> false
    }

    fun computeBackoffWithJitterMs(retryCount: Int, seed: String = ""): Long {
        val safeRetry = retryCount.coerceIn(0, 10)
        val exp = 15_000L * (1L shl safeRetry.coerceAtMost(4))
        val bounded = min(300_000L, exp)
        val rawHash = if (seed.isNotBlank()) seed.hashCode() else (System.nanoTime().toInt())
        val jitterMs = abs(rawHash % 4_001).toLong()
        return bounded + jitterMs
    }

    fun classifyUploadError(rawError: String, httpCode: Int? = null): UploadFailureKind {
        val clean = rawError.trim()
        val lower = clean.lowercase(Locale.US)

        if (clean.isEmpty() && httpCode == null) return UploadFailureKind.NONE
        if (lower.startsWith("connecting:")) return UploadFailureKind.NONE

        if (lower.contains("checksum_mismatch") ||
            (lower.contains("checksum") && (lower.contains("mismatch") || lower.contains("verification failed") || lower.contains("differ")))
        ) {
            return UploadFailureKind.CHECKSUM_MISMATCH
        }

        if (lower.contains("firestore_permission_denied") ||
            lower.contains("permission_denied") ||
            lower.contains("permission denied") ||
            lower.contains("security rules")
        ) {
            return UploadFailureKind.FIRESTORE_PERMISSION_DENIED
        }

        if (httpCode == 401 || httpCode == 403 ||
            lower.startsWith("auth_error:") ||
            lower.contains("auth_error:") ||
            lower.contains("unauthorized") ||
            lower.contains("unauthenticated") ||
            lower.contains("not_authorized") ||
            lower.contains("not_authenticated") ||
            lower.contains("sign-in required") ||
            lower.contains("sign in required") ||
            lower.contains("authentication required") ||
            lower.contains("authentication failed") ||
            lower.contains("authentication expired") ||
            lower.contains("invalid token") ||
            lower.contains("token expired") ||
            lower.contains("http 401") ||
            lower.contains("http 403") ||
            lower.contains("code 401") ||
            lower.contains("code 403")
        ) {
            return UploadFailureKind.AUTH_ERROR
        }

        if (lower.contains("oversized_document") ||
            lower.contains("exceeds firestore") ||
            lower.contains("1 mib") ||
            (lower.contains("invalid_argument") && lower.contains("size"))
        ) {
            return UploadFailureKind.OVERSIZED_DOCUMENT
        }

        if (lower.contains("storage_bucket_unavailable") ||
            lower.contains("error_bucket_not_found") ||
            lower.contains("bucket not found") ||
            lower.contains("bucket unavailable") ||
            lower.contains("firebase storage not configured") ||
            lower.contains("storage bucket missing") ||
            (httpCode == 404 && lower.contains("bucket"))
        ) {
            return UploadFailureKind.STORAGE_BUCKET_UNAVAILABLE
        }

        val isMissingFile = (lower.contains("missing") && (lower.contains("file") || lower.contains("evidence") || lower.contains("local") || lower.contains("reconciliation"))) ||
            lower.contains("missing_local_file") ||
            lower.contains("filenotfound") ||
            lower.contains("enoent") ||
            lower.contains("no such file")
        if (isMissingFile) return UploadFailureKind.MISSING_LOCAL_FILE

        if (lower.contains("invalid_evidence") ||
            lower.contains("invalid image") ||
            lower.contains("unsupported mime") ||
            lower.contains("corrupt image") ||
            lower.contains("0-byte") ||
            lower.contains("file is empty")
        ) {
            return UploadFailureKind.INVALID_EVIDENCE
        }

        if (lower.contains("network_unavailable") ||
            lower.contains("network unavailable") ||
            lower.contains("no internet")
        ) {
            return UploadFailureKind.NETWORK_UNAVAILABLE
        }

        if (lower.contains("backend_timeout") ||
            lower.contains("deadline_exceeded") ||
            lower.contains("sockettimeout") ||
            lower.contains("timeoutexception") ||
            lower.contains("timed out") ||
            lower.contains("timeout")
        ) {
            return UploadFailureKind.BACKEND_TIMEOUT
        }

        val isUnreachable = lower.startsWith("server_unreachable:") ||
            lower.contains("server_unreachable:") ||
            lower.contains("queued_offline") ||
            lower.contains("waiting for server connection") ||
            lower.contains("waiting for network") ||
            lower.contains("waiting for background network") ||
            lower.contains("unreachable") ||
            lower.contains("unable to resolve host") ||
            lower.contains("unknownhost") ||
            lower.contains("connectexception") ||
            lower.contains("failed to connect") ||
            lower.contains("connection refused") ||
            lower.contains("econnrefused") ||
            lower.contains("enetunreach") ||
            lower.contains("no route to host") ||
            lower.contains("offline")
        if (isUnreachable) return UploadFailureKind.SERVER_UNREACHABLE

        return UploadFailureKind.TRANSFER_ERROR
    }

    fun stripInternalErrorPrefixes(rawError: String): String {
        var current = rawError.trim()
        val prefixes = listOf(
            "FAILED:",
            "STALLED_RETRYING:",
            "QUEUED_OFFLINE:",
            "SERVER_UNREACHABLE:",
            "NETWORK_UNAVAILABLE:",
            "BACKEND_TIMEOUT:",
            "STORAGE_BUCKET_UNAVAILABLE:",
            "FIRESTORE_PERMISSION_DENIED:",
            "OVERSIZED_DOCUMENT:",
            "CHECKSUM_MISMATCH:",
            "INVALID_EVIDENCE:",
            "MISSING_LOCAL_FILE:",
            "AUTH_ERROR:",
            "CONNECTING:"
        )
        var changed = true
        while (changed && current.isNotEmpty()) {
            changed = false
            for (p in prefixes) {
                if (current.startsWith(p, ignoreCase = true)) {
                    current = current.substring(p.length).trim()
                    changed = true
                }
            }
        }
        return current
    }

    fun formatUserFacingError(rawError: String, httpCode: Int? = null): String {
        return when (classifyUploadError(rawError, httpCode)) {
            UploadFailureKind.NONE -> ""
            UploadFailureKind.INVALID_EVIDENCE -> MSG_INVALID_EVIDENCE
            UploadFailureKind.MISSING_LOCAL_FILE -> MSG_MISSING_LOCAL_FILE
            UploadFailureKind.CHECKSUM_MISMATCH -> MSG_CHECKSUM_MISMATCH
            UploadFailureKind.AUTH_ERROR -> stripInternalErrorPrefixes(rawError).ifBlank { MSG_AUTH_FALLBACK }
            UploadFailureKind.FIRESTORE_PERMISSION_DENIED -> MSG_FIRESTORE_PERMISSION_DENIED
            UploadFailureKind.OVERSIZED_DOCUMENT -> MSG_OVERSIZED_DOCUMENT
            UploadFailureKind.STORAGE_BUCKET_UNAVAILABLE -> MSG_STORAGE_BUCKET_UNAVAILABLE
            UploadFailureKind.NETWORK_UNAVAILABLE -> MSG_NETWORK_UNAVAILABLE
            UploadFailureKind.SERVER_UNREACHABLE -> MSG_SERVER_UNREACHABLE
            UploadFailureKind.BACKEND_TIMEOUT -> MSG_BACKEND_TIMEOUT
            UploadFailureKind.TRANSFER_ERROR -> stripInternalErrorPrefixes(rawError)
        }
    }

    private val UPLOADED_QUEUE_STATES = setOf(
        PersistentUploadQueueManager.States.UPLOADED,
        PersistentUploadQueueManager.States.SERVER_PROCESSING,
        PersistentUploadQueueManager.States.AI_VALIDATION_PENDING,
        PersistentUploadQueueManager.States.AI_VALIDATING,
        "ANALYZING_AI",
        PersistentUploadQueueManager.States.APPROVED,
        PersistentUploadQueueManager.States.REJECTED,
        PersistentUploadQueueManager.States.MANUAL_REVIEW,
        PersistentUploadQueueManager.States.COMPLETED,
        EvidenceProcessingManager.States.POINTS_TRANSACTION_PENDING,
        EvidenceProcessingManager.States.POINTS_CREDITED
    )

    private val TERMINAL_QUEUE_STATES = setOf(
        PersistentUploadQueueManager.States.APPROVED,
        PersistentUploadQueueManager.States.REJECTED,
        PersistentUploadQueueManager.States.MANUAL_REVIEW,
        PersistentUploadQueueManager.States.COMPLETED,
        EvidenceProcessingManager.States.POINTS_CREDITED
    )

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe == 0L -> "0 KB"
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> "${safe / 1024L} KB"
            else -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        }
    }

    fun computeUploadPercent(
        uploadedBytes: Long,
        totalBytes: Long,
        state: ImageTransferState? = null
    ): Int {
        if (state == ImageTransferState.UPLOADED) {
            return if (totalBytes > 0L) 100 else 100
        }
        if (totalBytes <= 0L) return 0
        val clamped = uploadedBytes.coerceIn(0L, totalBytes)
        return ((clamped * 100L) / totalBytes).toInt().coerceIn(0, 100)
    }

    fun isTransferStalled(
        state: String,
        lastProgressAtMs: Long,
        nowMs: Long,
        stallThresholdMs: Long = STALL_THRESHOLD_MS
    ): Boolean {
        if (lastProgressAtMs <= 0L || nowMs <= lastProgressAtMs) return false
        val activeTransfer = state == PersistentUploadQueueManager.States.UPLOADING ||
            state == PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING
        if (!activeTransfer) return false
        return (nowMs - lastProgressAtMs) >= stallThresholdMs
    }

    fun resolveTransferState(
        queueState: String,
        uploadedBytes: Long,
        totalBytes: Long,
        lastError: String,
        retryCount: Int,
        lastProgressAtMs: Long,
        nowMs: Long,
        isNetworkAvailable: Boolean,
        stallThresholdMs: Long = STALL_THRESHOLD_MS
    ): ImageTransferState {
        if (queueState in UPLOADED_QUEUE_STATES) {
            return ImageTransferState.UPLOADED
        }
        val failureKind = classifyUploadError(lastError)
        if (isPermanentFailure(failureKind)) {
            return ImageTransferState.FAILED
        }
        if (queueState == PersistentUploadQueueManager.States.UPLOAD_PAUSED ||
            failureKind == UploadFailureKind.NETWORK_UNAVAILABLE ||
            lastError.contains("QUEUED_OFFLINE", ignoreCase = true) ||
            lastError.startsWith("SERVER_UNREACHABLE:", ignoreCase = true) ||
            (!isNetworkAvailable && queueState in setOf(
                PersistentUploadQueueManager.States.CREATED,
                PersistentUploadQueueManager.States.QUEUED,
                PersistentUploadQueueManager.States.UPLOAD_PAUSED,
                PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING
            ))
        ) {
            return ImageTransferState.QUEUED_OFFLINE
        }
        if (lastError.startsWith("FAILED:", ignoreCase = true) ||
            (queueState == PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING &&
                retryCount >= MAX_AUTO_RETRIES_BEFORE_FAILED)
        ) {
            return ImageTransferState.FAILED
        }
        if (failureKind == UploadFailureKind.SERVER_UNREACHABLE) {
            return ImageTransferState.QUEUED_OFFLINE
        }
        if (lastError.contains("STALLED", ignoreCase = true) ||
            isTransferStalled(queueState, lastProgressAtMs, nowMs, stallThresholdMs)
        ) {
            return ImageTransferState.STALLED_RETRYING
        }
        if (queueState == PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING) {
            return if (lastError.isNotBlank() && retryCount > 0) ImageTransferState.FAILED else ImageTransferState.STALLED_RETRYING
        }
        if (queueState == PersistentUploadQueueManager.States.UPLOADING) {
            return ImageTransferState.UPLOADING
        }
        if (queueState in setOf(
                PersistentUploadQueueManager.States.CREATED,
                PersistentUploadQueueManager.States.QUEUED
            )
        ) {
            return if (uploadedBytes > 0L && totalBytes > 0L && uploadedBytes < totalBytes) {
                ImageTransferState.UPLOADING
            } else {
                ImageTransferState.WAITING
            }
        }
        return ImageTransferState.WAITING
    }

    fun formatItemProgressLine(item: ImageUploadItemProgress): String {
        val label = item.displayName.ifBlank {
            item.evidenceId.ifBlank { "Image ${item.imageIndex}" }
        }
        val up = formatBytes(item.uploadedBytes)
        val total = formatBytes(item.totalBytes)
        if (item.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW &&
            (item.firestoreOpState == FirestoreWriteOpState.COMMIT_ACKNOWLEDGED ||
                item.transferState == ImageTransferState.UPLOADED)
        ) {
            return "$label — Preview Synced (Original Retained Locally)"
        }
        if (item.uploadProvider == UploadProvider.FIRESTORE_INLINE) {
            return when {
                item.transferState == ImageTransferState.FAILED -> "$label — $total — Failed"
                item.transferState == ImageTransferState.QUEUED_OFFLINE -> "$label — $total — Queued offline"
                item.firestoreOpState == FirestoreWriteOpState.COMMIT_ACKNOWLEDGED ->
                    "$label — Committed ($total)"
                item.firestoreOpState != FirestoreWriteOpState.IDLE ->
                    "$label — ${item.firestoreOpState.label} ($total)"
                else -> "$label — Waiting to upload ($total)"
            }
        }
        return when (item.transferState) {
            ImageTransferState.WAITING -> "$label — Waiting to upload"
            ImageTransferState.QUEUED_OFFLINE -> {
                if (item.uploadedBytes > 0L && item.totalBytes > 0L) {
                    "$label — $up / $total — Queued offline"
                } else {
                    "$label — Queued offline ($total)"
                }
            }
            ImageTransferState.STALLED_RETRYING -> "$label — $up / $total — ${item.uploadPercent}% — Stalled · Retrying"
            ImageTransferState.FAILED -> "$label — $up / $total — Failed"
            ImageTransferState.UPLOADING,
            ImageTransferState.UPLOADED -> "$label — $up / $total — ${item.uploadPercent}%"
        }
    }

    fun resolveItemAnalysisStage(
        queueState: String,
        serverAck: String,
        explicitStage: String,
        pointsTransactionStatus: String,
        evidenceStage: String = "",
        hasMultiImageBatch: Boolean = false
    ): AnalysisStage {
        val ptsTx = pointsTransactionStatus.trim().uppercase(Locale.US)
        if (queueState == PersistentUploadQueueManager.States.COMPLETED ||
            queueState == EvidenceProcessingManager.States.POINTS_CREDITED ||
            ptsTx in setOf("CREDITED", "COMMITTED", "ZERO_POINTS_COMMITTED")
        ) {
            return AnalysisStage.COMPLETED
        }
        if (queueState in setOf(
                PersistentUploadQueueManager.States.REJECTED,
                PersistentUploadQueueManager.States.MANUAL_REVIEW
            )
        ) {
            return AnalysisStage.COMPLETED
        }
        if (queueState == PersistentUploadQueueManager.States.APPROVED) {
            return if (ptsTx == "PENDING_LEDGER_COMMIT" || ptsTx == "PENDING") {
                AnalysisStage.POINTS_LEDGER_PROCESSING
            } else {
                AnalysisStage.COMPLETED
            }
        }
        if (queueState == EvidenceProcessingManager.States.POINTS_TRANSACTION_PENDING) {
            return AnalysisStage.POINTS_LEDGER_PROCESSING
        }
        AnalysisStage.fromWireName(explicitStage)?.let { wire ->
            if (wire != AnalysisStage.UPLOADING_IMAGES || queueState in PersistentUploadQueueManager.States.NEEDS_UPLOAD_STATES) {
                return wire
            }
        }
        AnalysisStage.fromWireName(evidenceStage)?.let { ev ->
            if (ev != AnalysisStage.UPLOADING_IMAGES) {
                return ev
            }
        }
        return when (queueState) {
            PersistentUploadQueueManager.States.CREATED,
            PersistentUploadQueueManager.States.QUEUED,
            PersistentUploadQueueManager.States.UPLOADING,
            PersistentUploadQueueManager.States.UPLOAD_PAUSED,
            PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING -> AnalysisStage.UPLOADING_IMAGES
            PersistentUploadQueueManager.States.UPLOADED,
            PersistentUploadQueueManager.States.SERVER_PROCESSING -> {
                if (serverAck.isBlank()) AnalysisStage.WAITING_FOR_SERVER_ACK else AnalysisStage.GEMMA_GEMINI_ANALYSIS
            }
            PersistentUploadQueueManager.States.AI_VALIDATION_PENDING -> {
                if (serverAck.isBlank()) AnalysisStage.WAITING_FOR_SERVER_ACK else AnalysisStage.GEMMA_GEMINI_ANALYSIS
            }
            PersistentUploadQueueManager.States.AI_VALIDATING,
            "ANALYZING_AI" -> {
                if (hasMultiImageBatch && evidenceStage == EvidenceProcessingManager.Stages.STAGE_5_POLL_OR_RECEIVE_VALIDATION_RESULT) {
                    AnalysisStage.MULTI_IMAGE_CONSISTENCY_CHECKING
                } else {
                    AnalysisStage.GEMMA_GEMINI_ANALYSIS
                }
            }
            else -> AnalysisStage.UPLOADING_IMAGES
        }
    }

    fun buildBatchSnapshot(
        records: List<PersistentUploadQueueManager.QueuedUploadRecord>,
        evidenceRecordsById: Map<String, EvidenceProcessingManager.EvidenceRecord> = emptyMap(),
        isNetworkAvailable: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        stallThresholdMs: Long = STALL_THRESHOLD_MS
    ): BatchUploadProgressSnapshot? {
        if (records.isEmpty()) return null
        val sorted = records.sortedWith(compareBy<PersistentUploadQueueManager.QueuedUploadRecord> { it.imageIndex }.thenBy { it.createdAt })
        val isMultiImage = sorted.size > 1
        val items = sorted.mapIndexed { idx, rec ->
            val ev = evidenceRecordsById[rec.submissionId]
            val totalBytes = rec.fileSize.coerceAtLeast(0L)
            val isPreviewSynced = rec.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW
            val isUploadedState = rec.state in UPLOADED_QUEUE_STATES
            val uploadedBytes = when {
                isPreviewSynced -> rec.storedByteSize.takeIf { it > 0L }?.coerceAtMost(totalBytes)
                    ?: rec.uploadOffset.coerceIn(0L, totalBytes)
                isUploadedState -> totalBytes
                else -> rec.uploadOffset.coerceIn(0L, totalBytes)
            }
            val transferState = resolveTransferState(
                queueState = rec.state,
                uploadedBytes = uploadedBytes,
                totalBytes = totalBytes,
                lastError = rec.lastUploadError,
                retryCount = rec.retryCount,
                lastProgressAtMs = rec.lastProgressAtMs,
                nowMs = nowMs,
                isNetworkAvailable = isNetworkAvailable,
                stallThresholdMs = stallThresholdMs
            )
            val displayIdx = if (rec.imageIndex > 0) rec.imageIndex else idx + 1
            val friendlyName = rec.fileName.ifBlank { "Image $displayIdx" }
            val stage = resolveItemAnalysisStage(
                queueState = rec.state,
                serverAck = rec.serverAcknowledgement,
                explicitStage = rec.analysisStage,
                pointsTransactionStatus = rec.pointsTransactionStatus,
                evidenceStage = ev?.currentStage.orEmpty(),
                hasMultiImageBatch = isMultiImage
            )
            val provider = runCatching {
                if (rec.uploadProvider.isNotBlank()) UploadProvider.valueOf(rec.uploadProvider) else UploadProvider.NONE
            }.getOrDefault(UploadProvider.NONE)
            val opState = FirestoreWriteOpState.fromWireName(rec.firestoreOpState)
            val pipeStage = PipelineStage.fromWireName(rec.pipelineStage)
                ?: PipelineStage.fromLegacyAnalysisStage(stage)
            ImageUploadItemProgress(
                submissionId = rec.submissionId,
                evidenceId = rec.evidenceId.ifBlank { rec.submissionId },
                batchId = rec.batchId.ifBlank { sorted.first().submissionId },
                imageIndex = displayIdx,
                displayName = friendlyName,
                localFilePath = rec.evidenceFileReference,
                totalBytes = totalBytes,
                uploadedBytes = uploadedBytes,
                transferState = transferState,
                retryCount = rec.retryCount,
                lastError = rec.lastUploadError,
                lastProgressAtMs = rec.lastProgressAtMs,
                serverAcknowledgement = rec.serverAcknowledgement,
                analysisStage = stage,
                aiProvider = ev?.aiProvider.orEmpty(),
                aiScore = ev?.aiScore,
                aiReason = ev?.aiReason.orEmpty(),
                pointsAwarded = rec.pointsAwarded,
                pointsTransactionStatus = rec.pointsTransactionStatus,
                queueState = rec.state,
                isStalled = transferState == ImageTransferState.STALLED_RETRYING,
                uploadProvider = provider,
                firestoreOpState = opState,
                syncFidelity = rec.syncFidelity,
                fullOriginalUploaded = rec.fullOriginalUploaded,
                pipelineStage = pipeStage
            )
        }

        val totalImages = items.size
        val uploadedImages = items.count { it.transferState == ImageTransferState.UPLOADED }
        val remainingImages = (totalImages - uploadedImages).coerceAtLeast(0)
        val failedImages = items.count { it.transferState == ImageTransferState.FAILED }
        val stalledImages = items.count { it.transferState == ImageTransferState.STALLED_RETRYING }
        val queuedOfflineImages = items.count { it.transferState == ImageTransferState.QUEUED_OFFLINE }

        val totalBytes = items.sumOf { it.totalBytes.coerceAtLeast(0L) }
        val uploadedBytes = items.sumOf { item ->
            if (item.transferState == ImageTransferState.UPLOADED &&
                item.syncFidelity != FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW
            ) {
                item.totalBytes
            } else {
                item.uploadedBytes.coerceIn(0L, item.totalBytes)
            }
        }
        val allFullOriginalsUploaded = remainingImages == 0 &&
            totalImages > 0 &&
            items.none { it.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW }
        val overallPercent = computeUploadPercent(
            uploadedBytes = uploadedBytes,
            totalBytes = totalBytes,
            state = if (allFullOriginalsUploaded) ImageTransferState.UPLOADED else null
        )

        val batchStage = when {
            remainingImages > 0 -> AnalysisStage.UPLOADING_IMAGES
            else -> items.minByOrNull { it.analysisStage.stepNumber }?.analysisStage ?: AnalysisStage.UPLOADING_IMAGES
        }
        val batchPipelineStage = items.minByOrNull { it.pipelineStage.stepNumber }?.pipelineStage
            ?: PipelineStage.fromLegacyAnalysisStage(batchStage)

        val primaryItem = items.first()
        val primaryRec = sorted.first()
        val primaryEv = evidenceRecordsById[primaryRec.submissionId]
        val isTerminal = items.all { item ->
            item.queueState in TERMINAL_QUEUE_STATES && item.analysisStage == AnalysisStage.COMPLETED
        }
        val hasActiveWork = !isTerminal && items.any { item ->
            item.queueState !in TERMINAL_QUEUE_STATES || item.analysisStage != AnalysisStage.COMPLETED
        }

        val primaryFailureItem = items
            .filter { it.transferState != ImageTransferState.UPLOADED && it.lastError.isNotBlank() }
            .minByOrNull { item ->
                when (classifyUploadError(item.lastError)) {
                    UploadFailureKind.INVALID_EVIDENCE,
                    UploadFailureKind.MISSING_LOCAL_FILE -> 0
                    UploadFailureKind.CHECKSUM_MISMATCH -> 1
                    UploadFailureKind.FIRESTORE_PERMISSION_DENIED,
                    UploadFailureKind.AUTH_ERROR -> 2
                    UploadFailureKind.OVERSIZED_DOCUMENT -> 3
                    UploadFailureKind.NETWORK_UNAVAILABLE,
                    UploadFailureKind.SERVER_UNREACHABLE -> 4
                    UploadFailureKind.BACKEND_TIMEOUT -> 5
                    UploadFailureKind.STORAGE_BUCKET_UNAVAILABLE,
                    UploadFailureKind.TRANSFER_ERROR -> 6
                    UploadFailureKind.NONE -> 7
                }
            }
        val primaryFailureKind = when {
            primaryFailureItem != null -> classifyUploadError(primaryFailureItem.lastError)
            queuedOfflineImages > 0 -> UploadFailureKind.SERVER_UNREACHABLE
            else -> UploadFailureKind.NONE
        }
        val shortErrorDescription = when {
            primaryFailureItem != null -> formatUserFacingError(primaryFailureItem.lastError)
            queuedOfflineImages > 0 -> MSG_SERVER_UNREACHABLE
            else -> ""
        }

        val stageDetail = when {
            primaryFailureKind == UploadFailureKind.MISSING_LOCAL_FILE -> MSG_MISSING_LOCAL_FILE
            primaryFailureKind == UploadFailureKind.INVALID_EVIDENCE -> MSG_INVALID_EVIDENCE
            primaryFailureKind == UploadFailureKind.CHECKSUM_MISMATCH -> MSG_CHECKSUM_MISMATCH
            primaryFailureKind == UploadFailureKind.FIRESTORE_PERMISSION_DENIED -> MSG_FIRESTORE_PERMISSION_DENIED
            primaryFailureKind == UploadFailureKind.OVERSIZED_DOCUMENT -> MSG_OVERSIZED_DOCUMENT
            primaryFailureKind == UploadFailureKind.AUTH_ERROR -> shortErrorDescription
            primaryFailureKind == UploadFailureKind.NETWORK_UNAVAILABLE -> MSG_NETWORK_UNAVAILABLE
            queuedOfflineImages > 0 -> MSG_SERVER_UNREACHABLE
            stalledImages > 0 -> "Transfer stalled — retrying $stalledImages image(s) without re-uploading completed ones"
            failedImages > 0 -> {
                if (shortErrorDescription.isNotBlank()) "$failedImages image(s) failed — $shortErrorDescription"
                else "$failedImages image(s) failed — tap Retry on failed image(s)"
            }
            primaryItem.uploadProvider == UploadProvider.FIRESTORE_INLINE &&
                primaryItem.firestoreOpState != FirestoreWriteOpState.IDLE &&
                remainingImages > 0 -> primaryItem.firestoreOpState.label
            remainingImages > 0 -> "Uploading $uploadedImages of $totalImages images (${formatBytes(uploadedBytes)} / ${formatBytes(totalBytes)})"
            batchStage == AnalysisStage.WAITING_FOR_SERVER_ACK -> "All bytes uploaded — waiting for server receipt acknowledgement"
            batchStage == AnalysisStage.GEMMA_GEMINI_ANALYSIS -> {
                val provider = items.firstOrNull { it.aiProvider.isNotBlank() }?.aiProvider ?: "Gemma/Gemini"
                "Running $provider evidence analysis…"
            }
            batchStage == AnalysisStage.MULTI_IMAGE_CONSISTENCY_CHECKING -> "Verifying consistency across $totalImages evidence images…"
            batchStage == AnalysisStage.DATABASE_SAVE -> "Saving verification results to database…"
            batchStage == AnalysisStage.POINTS_LEDGER_PROCESSING -> "Reconciling authoritative points ledger transaction…"
            batchStage == AnalysisStage.COMPLETED -> {
                val pts = items.maxOfOrNull { it.pointsAwarded } ?: 0
                if (pts > 0) "Completed · +$pts pts credited" else "Completed"
            }
            else -> primaryEv?.stageMessage.orEmpty()
        }

        val verdictState = when {
            items.any { it.queueState == PersistentUploadQueueManager.States.REJECTED } -> PersistentUploadQueueManager.States.REJECTED
            items.any { it.queueState == PersistentUploadQueueManager.States.MANUAL_REVIEW } -> PersistentUploadQueueManager.States.MANUAL_REVIEW
            items.all { it.queueState in setOf(PersistentUploadQueueManager.States.APPROVED, PersistentUploadQueueManager.States.COMPLETED, EvidenceProcessingManager.States.POINTS_CREDITED) } -> {
                if (batchStage == AnalysisStage.COMPLETED) PersistentUploadQueueManager.States.COMPLETED else PersistentUploadQueueManager.States.APPROVED
            }
            else -> primaryRec.state
        }

        return BatchUploadProgressSnapshot(
            batchId = primaryItem.batchId,
            primarySubmissionId = primaryItem.submissionId,
            activityId = primaryRec.activityId,
            taskType = primaryRec.taskType,
            items = items,
            totalImages = totalImages,
            uploadedImages = uploadedImages,
            remainingImages = remainingImages,
            failedImages = failedImages,
            stalledImages = stalledImages,
            queuedOfflineImages = queuedOfflineImages,
            totalBytes = totalBytes,
            uploadedBytes = uploadedBytes,
            overallUploadPercent = overallPercent,
            analysisStage = batchStage,
            analysisStageDetail = stageDetail,
            isNetworkAvailable = isNetworkAvailable,
            hasActiveWork = hasActiveWork,
            isTerminal = isTerminal,
            pointsAwarded = items.maxOfOrNull { it.pointsAwarded } ?: 0,
            pointsTransactionStatus = items.firstOrNull { it.pointsTransactionStatus != "PENDING" }?.pointsTransactionStatus ?: primaryRec.pointsTransactionStatus,
            aiProvider = items.firstOrNull { it.aiProvider.isNotBlank() }?.aiProvider.orEmpty(),
            aiReason = items.firstOrNull { it.aiReason.isNotBlank() }?.aiReason.orEmpty(),
            verdictState = verdictState,
            primaryFailureKind = primaryFailureKind,
            shortErrorDescription = shortErrorDescription,
            pipelineStage = batchPipelineStage
        )
    }
}
