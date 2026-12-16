@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import java.util.Locale

/**
 * Pure models and deterministic byte/stage telemetry helpers for the
 * rectangular Image Upload & 7-Stage Analysis Progress Panel.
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
    SERVER_UNREACHABLE,
    AUTH_ERROR,
    MISSING_LOCAL_FILE,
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
                "UPLOADING_IMAGES", "STAGE_1_PERSIST_EVIDENCE", "PERSIST_EVIDENCE", "UPLOAD_EVIDENCE" -> UPLOADING_IMAGES
                "WAITING_FOR_SERVER_ACK", "WAITING_FOR_SERVER_ACKNOWLEDGEMENT", "VERIFY_BACKEND_RECEIPT" -> WAITING_FOR_SERVER_ACK
                "GEMMA_GEMINI_ANALYSIS", "START_AI_VALIDATION", "POLL_OR_RECEIVE_VALIDATION_RESULT" -> GEMMA_GEMINI_ANALYSIS
                "MULTI_IMAGE_CONSISTENCY_CHECKING", "MULTI_IMAGE_CONSISTENCY" -> MULTI_IMAGE_CONSISTENCY_CHECKING
                "DATABASE_SAVE", "UPDATE_LOCAL_DATABASE" -> DATABASE_SAVE
                "POINTS_LEDGER_PROCESSING", "POINTS_TRANSACTION_PENDING" -> POINTS_LEDGER_PROCESSING
                "COMPLETED", "SYNC_FINAL_STATUS" -> COMPLETED
                else -> values().firstOrNull { it.name == clean }
            }
        }
    }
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
    val isStalled: Boolean = false
) {
    val uploadPercent: Int
        get() = ImageUploadTelemetry.computeUploadPercent(uploadedBytes, totalBytes, transferState)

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
    val shortErrorDescription: String = ""
) {
    val formattedBytesSummary: String
        get() = "${ImageUploadTelemetry.formatBytes(uploadedBytes)} / ${ImageUploadTelemetry.formatBytes(totalBytes)} · $overallUploadPercent%"

    val isPausedOrFailed: Boolean
        get() = failedImages > 0 || queuedOfflineImages > 0
}

object ImageUploadTelemetry {
    const val STALL_THRESHOLD_MS = 20_000L
    const val MAX_AUTO_RETRIES_BEFORE_FAILED = 5
    const val MSG_SERVER_UNREACHABLE = "Upload paused — waiting for server connection."
    const val MSG_MISSING_LOCAL_FILE = "Local evidence file missing — reconciliation required."
    const val MSG_AUTH_FALLBACK = "Authentication failed — sign in again to upload evidence."

    fun classifyUploadError(rawError: String, httpCode: Int? = null): UploadFailureKind {
        if (httpCode == 401 || httpCode == 403) return UploadFailureKind.AUTH_ERROR
        val clean = rawError.trim()
        if (clean.isEmpty()) return UploadFailureKind.NONE
        val lower = clean.lowercase(Locale.US)

        if (lower.startsWith("connecting:")) return UploadFailureKind.NONE

        val isMissingFile = (lower.contains("missing") && (lower.contains("file") || lower.contains("evidence") || lower.contains("local") || lower.contains("reconciliation"))) ||
            lower.contains("filenotfound") ||
            lower.contains("enoent") ||
            lower.contains("no such file")
        if (isMissingFile) return UploadFailureKind.MISSING_LOCAL_FILE

        val isAuthError = lower.startsWith("auth_error:") ||
            lower.contains("auth_error:") ||
            lower.contains("unauthorized") ||
            lower.contains("unauthenticated") ||
            lower.contains("permission denied") ||
            lower.contains("permission_denied") ||
            lower.contains("forbidden") ||
            lower.contains("not_authorized") ||
            lower.contains("not_authenticated") ||
            lower.contains("sign-in required") ||
            lower.contains("sign in required") ||
            lower.contains("authentication required") ||
            lower.contains("authentication failed") ||
            lower.contains("invalid token") ||
            lower.contains("token expired") ||
            lower.contains("http 401") ||
            lower.contains("http 403") ||
            lower.contains("code 401") ||
            lower.contains("code 403")
        if (isAuthError) return UploadFailureKind.AUTH_ERROR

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
            lower.contains("timed out") ||
            lower.contains("timeout") ||
            lower.contains("sockettimeout") ||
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
            UploadFailureKind.MISSING_LOCAL_FILE -> MSG_MISSING_LOCAL_FILE
            UploadFailureKind.SERVER_UNREACHABLE -> MSG_SERVER_UNREACHABLE
            UploadFailureKind.AUTH_ERROR -> stripInternalErrorPrefixes(rawError).ifBlank { MSG_AUTH_FALLBACK }
            UploadFailureKind.TRANSFER_ERROR -> stripInternalErrorPrefixes(rawError)
        }
    }

    private val UPLOADED_QUEUE_STATES = setOf(
        PersistentUploadQueueManager.States.UPLOADED,
        PersistentUploadQueueManager.States.SERVER_PROCESSING,
        PersistentUploadQueueManager.States.AI_VALIDATION_PENDING,
        PersistentUploadQueueManager.States.AI_VALIDATING,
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
            return if (totalBytes > 0L) {
                ((uploadedBytes.coerceIn(0L, totalBytes) * 100L) / totalBytes).toInt().coerceIn(0, 100)
                    .let { if (uploadedBytes >= totalBytes) 100 else 100 }
            } else {
                100
            }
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
        if (failureKind == UploadFailureKind.MISSING_LOCAL_FILE || failureKind == UploadFailureKind.AUTH_ERROR) {
            return ImageTransferState.FAILED
        }
        if (queueState == PersistentUploadQueueManager.States.UPLOAD_PAUSED ||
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
            PersistentUploadQueueManager.States.AI_VALIDATING -> {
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
            val isUploadedState = rec.state in UPLOADED_QUEUE_STATES
            val uploadedBytes = if (isUploadedState) {
                totalBytes
            } else {
                rec.uploadOffset.coerceIn(0L, totalBytes)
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
                isStalled = transferState == ImageTransferState.STALLED_RETRYING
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
            if (item.transferState == ImageTransferState.UPLOADED) item.totalBytes else item.uploadedBytes.coerceIn(0L, item.totalBytes)
        }
        val overallPercent = computeUploadPercent(
            uploadedBytes = uploadedBytes,
            totalBytes = totalBytes,
            state = if (remainingImages == 0 && totalImages > 0) ImageTransferState.UPLOADED else null
        )

        val batchStage = when {
            remainingImages > 0 -> AnalysisStage.UPLOADING_IMAGES
            else -> items.minByOrNull { it.analysisStage.stepNumber }?.analysisStage ?: AnalysisStage.UPLOADING_IMAGES
        }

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
                    UploadFailureKind.MISSING_LOCAL_FILE -> 0
                    UploadFailureKind.AUTH_ERROR -> 1
                    UploadFailureKind.SERVER_UNREACHABLE -> 2
                    UploadFailureKind.TRANSFER_ERROR -> 3
                    UploadFailureKind.NONE -> 4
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
            primaryFailureKind == UploadFailureKind.AUTH_ERROR -> shortErrorDescription
            queuedOfflineImages > 0 -> MSG_SERVER_UNREACHABLE
            stalledImages > 0 -> "Transfer stalled — retrying $stalledImages image(s) without re-uploading completed ones"
            failedImages > 0 -> {
                if (shortErrorDescription.isNotBlank()) "$failedImages image(s) failed — $shortErrorDescription"
                else "$failedImages image(s) failed — tap Retry on failed image(s)"
            }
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
            shortErrorDescription = shortErrorDescription
        )
    }
}
