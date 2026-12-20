@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Durable end-to-end coordinator for Wake-Up Verification evidence & points reconciliation:
 *   Camera capture -> durable image persistence (filesDir/wakeup_evidence/) ->
 *   upload queue -> explicit backend acknowledgement -> Gemini/Gemma analysis ->
 *   validation result -> approval -> verified points ledger transaction.
 *
 * Guarantees:
 * - Every captured photo is persisted atomically in `filesDir/wakeup_evidence/` with a
 *   unique `wk_ev_<date>_<uuid12>` ID and SHA-256 digest before any network upload.
 * - Navigating away or restarting the app never loses captured images or pending state.
 * - Upload failures remain `RETRY_PENDING` (never marked uploaded without explicit ack).
 * - Approved verifications require a verified ledger transaction ID under idempotency key
 *   `wakeup_award_<account_id>_<date>`, or surface `POINTS_CREDIT_RECONCILIATION_ERROR`
 *   with a `Retry Points Credit` recovery action.
 */
object WakeUpSubmissionCoordinator {

    const val EVIDENCE_FOLDER_NAME = "wakeup_evidence"
    const val RECOVERY_ACTION_RETRY_POINTS = "Retry Points Credit"
    private const val RECONCILE_DEDUP_WINDOW_MS = 5_000L
    private val lastStartupReconcileMs = AtomicLong(0L)
    private val retryUploadsLock = Any()

    fun compressBitmapToJpegBytes(bitmap: Bitmap, quality: Int = 88): ByteArray {
        return ByteArrayOutputStream().use { baos ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 98), baos)
            baos.toByteArray()
        }
    }

    data class DurableWakeUpSubmission(
        val evidenceId: String,
        val submissionId: String,
        val sessionId: String,
        val date: String,
        val accountId: String,
        val direction: String,
        val filePath: String,
        val sha256: String,
        val fileSizeBytes: Long,
        val state: WakeUpVerificationState.SubmissionPipelineState,
        val acknowledged: Boolean = false,
        val retryCount: Int = 0,
        val validationStatus: String = "PENDING",
        val pointsAwarded: Int = 0,
        val transactionId: String = "",
        val idempotencyKey: String = ProofAwardLedger.wakeUpIdempotencyKey(accountId, date),
        val lastError: String = "",
        val isDemoMode: Boolean = false,
        val createdAtMs: Long = System.currentTimeMillis(),
        val updatedAtMs: Long = System.currentTimeMillis()
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("evidence_id", evidenceId)
            put("submission_id", submissionId)
            put("session_id", sessionId)
            put("date", date)
            put("account_id", accountId)
            put("direction", direction)
            put("file_path", filePath)
            put("sha256", sha256)
            put("file_size_bytes", fileSizeBytes)
            put("state", state.name)
            put("acknowledged", acknowledged)
            put("retry_count", retryCount)
            put("validation_status", validationStatus)
            put("points_awarded", pointsAwarded)
            put("transaction_id", transactionId)
            put("idempotency_key", idempotencyKey)
            put("last_error", lastError)
            put("is_demo_mode", isDemoMode)
            put("created_at_ms", createdAtMs)
            put("updated_at_ms", updatedAtMs)
        }

        companion object {
            fun fromJson(json: JSONObject): DurableWakeUpSubmission {
                val stateName = json.optString("state", WakeUpVerificationState.SubmissionPipelineState.SAVED_LOCALLY.name)
                val parsedState = runCatching {
                    WakeUpVerificationState.SubmissionPipelineState.valueOf(stateName)
                }.getOrDefault(WakeUpVerificationState.SubmissionPipelineState.SAVED_LOCALLY)
                val acc = json.optString("account_id", "user_lok").ifBlank { "user_lok" }
                val dt = json.optString("date", "")
                return DurableWakeUpSubmission(
                    evidenceId = json.optString("evidence_id"),
                    submissionId = json.optString("submission_id"),
                    sessionId = json.optString("session_id"),
                    date = dt,
                    accountId = acc,
                    direction = json.optString("direction", "REFERENCE"),
                    filePath = json.optString("file_path"),
                    sha256 = json.optString("sha256"),
                    fileSizeBytes = json.optLong("file_size_bytes", 0L),
                    state = parsedState,
                    acknowledged = json.optBoolean("acknowledged", false),
                    retryCount = json.optInt("retry_count", 0),
                    validationStatus = json.optString("validation_status", "PENDING"),
                    pointsAwarded = json.optInt("points_awarded", 0),
                    transactionId = json.optString("transaction_id"),
                    idempotencyKey = json.optString(
                        "idempotency_key",
                        ProofAwardLedger.wakeUpIdempotencyKey(acc, dt)
                    ),
                    lastError = json.optString("last_error"),
                    isDemoMode = json.optBoolean("is_demo_mode", false),
                    createdAtMs = json.optLong("created_at_ms", 0L),
                    updatedAtMs = json.optLong("updated_at_ms", 0L)
                )
            }
        }
    }

    fun evidenceDir(filesDir: File): File =
        File(filesDir, EVIDENCE_FOLDER_NAME).apply { mkdirs() }

    fun generateEvidenceId(date: String, deterministicSeed: String? = null): String {
        val dateCompact = date.replace("-", "").ifBlank { "00000000" }
        val uuid = if (!deterministicSeed.isNullOrBlank()) {
            UUID.nameUUIDFromBytes(deterministicSeed.toByteArray(Charsets.UTF_8))
        } else {
            UUID.randomUUID()
        }
        val hex12 = uuid.toString().replace("-", "").take(12)
        return "wk_ev_${dateCompact}_$hex12"
    }

    fun generateSubmissionId(date: String, deterministicSeed: String? = null): String {
        val dateCompact = date.replace("-", "").ifBlank { "00000000" }
        val uuid = if (!deterministicSeed.isNullOrBlank()) {
            UUID.nameUUIDFromBytes(deterministicSeed.toByteArray(Charsets.UTF_8))
        } else {
            UUID.randomUUID()
        }
        val hex12 = uuid.toString().replace("-", "").take(12)
        return "wk_sub_${dateCompact}_$hex12"
    }

    fun computeSha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun metaFileFor(baseDir: File, evidenceId: String): File =
        File(baseDir, "$evidenceId.meta.json")

    private fun writeBytesAtomically(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    /**
     * Step 1: Durably persist captured photo in `filesDir/wakeup_evidence/` with unique
     * `evidence_id`, SHA-256 digest, and `SAVED_LOCALLY` metadata BEFORE any network call.
     */
    @Synchronized
    fun preserveCapturedPhoto(
        filesDir: File,
        date: String,
        accountId: String,
        sessionId: String,
        direction: String,
        imageBytes: ByteArray,
        isDemoMode: Boolean = false,
        evidenceIdOverride: String? = null,
        submissionIdOverride: String? = null
    ): DurableWakeUpSubmission {
        require(imageBytes.isNotEmpty()) { "Captured wake-up image bytes must not be empty" }
        val dir = evidenceDir(filesDir)
        val cleanAcc = accountId.trim().ifBlank { "user_lok" }
        val evidenceId = evidenceIdOverride?.takeIf { it.isNotBlank() } ?: generateEvidenceId(date)
        val submissionId = submissionIdOverride?.takeIf { it.isNotBlank() } ?: generateSubmissionId(date)
        val sha256 = computeSha256Hex(imageBytes)
        val photoFile = File(dir, "$evidenceId.jpg")
        writeBytesAtomically(photoFile, imageBytes)
        check(photoFile.exists() && photoFile.length() > 0L && sha256.isNotBlank()) {
            "Failed to durably persist wake-up evidence file ${photoFile.name}"
        }

        val nowMs = System.currentTimeMillis()
        val record = DurableWakeUpSubmission(
            evidenceId = evidenceId,
            submissionId = submissionId,
            sessionId = sessionId,
            date = date,
            accountId = cleanAcc,
            direction = direction,
            filePath = photoFile.absolutePath,
            sha256 = sha256,
            fileSizeBytes = photoFile.length(),
            state = WakeUpVerificationState.SubmissionPipelineState.SAVED_LOCALLY,
            acknowledged = false,
            retryCount = 0,
            validationStatus = "PENDING",
            pointsAwarded = 0,
            transactionId = "",
            idempotencyKey = ProofAwardLedger.wakeUpIdempotencyKey(cleanAcc, date),
            lastError = "",
            isDemoMode = isDemoMode,
            createdAtMs = nowMs,
            updatedAtMs = nowMs
        )
        saveRecord(filesDir, record)
        return record
    }

    @Synchronized
    fun saveRecord(filesDir: File, record: DurableWakeUpSubmission) {
        val dir = evidenceDir(filesDir)
        val metaFile = metaFileFor(dir, record.evidenceId)
        writeBytesAtomically(metaFile, record.toJson().toString(2).toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    fun loadRecord(filesDir: File, evidenceId: String): DurableWakeUpSubmission? {
        if (evidenceId.isBlank()) return null
        val metaFile = metaFileFor(evidenceDir(filesDir), evidenceId)
        if (!metaFile.isFile) return null
        return runCatching {
            DurableWakeUpSubmission.fromJson(JSONObject(metaFile.readText(Charsets.UTF_8)))
        }.getOrNull()
    }

    @Synchronized
    fun listAllRecords(filesDir: File): List<DurableWakeUpSubmission> {
        val dir = evidenceDir(filesDir)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".meta.json") } ?: return emptyList()
        return files.mapNotNull { f ->
            runCatching {
                DurableWakeUpSubmission.fromJson(JSONObject(f.readText(Charsets.UTF_8)))
            }.getOrNull()
        }.sortedByDescending { it.updatedAtMs }
    }

    @Synchronized
    fun listPendingOrRecoverableRecords(filesDir: File): List<DurableWakeUpSubmission> =
        listAllRecords(filesDir).filter {
            !it.isDemoMode &&
                !it.direction.equals("REFERENCE", ignoreCase = true) &&
                it.state != WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED &&
                it.state != WakeUpVerificationState.SubmissionPipelineState.REJECTED
        }

    @Synchronized
    fun latestRecordForDate(filesDir: File, date: String, accountId: String = "user_lok"): DurableWakeUpSubmission? {
        val cleanAcc = accountId.trim().ifBlank { "user_lok" }
        return listAllRecords(filesDir).firstOrNull {
            it.date == date && (it.accountId == cleanAcc || it.accountId.isBlank())
        }
    }

    /**
     * Step 2: Upload preserved photo and require explicit server acknowledgement
     * (`acknowledged = true`, non-blank `evidenceId` and `submissionId`).
     * Never marks failed uploads as successful; keeps them in `RETRY_PENDING`.
     */
    fun uploadWithAcknowledgement(
        filesDir: File,
        record: DurableWakeUpSubmission,
        uploader: (DurableWakeUpSubmission) -> WakeUpGeminiVisionClient.EvidenceUploadResult
    ): DurableWakeUpSubmission {
        val file = File(record.filePath)
        if (!file.isFile || file.length() <= 0L) {
            val failed = record.copy(
                state = WakeUpVerificationState.SubmissionPipelineState.RETRY_PENDING,
                acknowledged = false,
                retryCount = record.retryCount + 1,
                lastError = "Local evidence file missing on disk at ${record.filePath}",
                updatedAtMs = System.currentTimeMillis()
            )
            saveRecord(filesDir, failed)
            return failed
        }

        val uploading = record.copy(
            state = WakeUpVerificationState.SubmissionPipelineState.UPLOADING,
            updatedAtMs = System.currentTimeMillis()
        )
        saveRecord(filesDir, uploading)

        val awaiting = uploading.copy(
            state = WakeUpVerificationState.SubmissionPipelineState.AWAITING_ACK,
            updatedAtMs = System.currentTimeMillis()
        )
        saveRecord(filesDir, awaiting)

        val res = runCatching { uploader(awaiting) }.getOrElse { err ->
            WakeUpGeminiVisionClient.EvidenceUploadResult(
                uploaded = false,
                acknowledged = false,
                retryPending = true,
                error = err.message ?: "Upload exception"
            )
        }

        val ackValid = res.uploaded &&
            res.acknowledged &&
            res.evidenceId.isNotBlank() &&
            res.submissionId.isNotBlank()

        val next = if (ackValid) {
            awaiting.copy(
                evidenceId = res.evidenceId,
                submissionId = res.submissionId,
                state = WakeUpVerificationState.SubmissionPipelineState.ANALYZING_AI,
                acknowledged = true,
                lastError = "",
                updatedAtMs = System.currentTimeMillis()
            )
        } else {
            awaiting.copy(
                state = WakeUpVerificationState.SubmissionPipelineState.RETRY_PENDING,
                acknowledged = false,
                retryCount = awaiting.retryCount + 1,
                lastError = res.error.ifBlank { "Backend acknowledgement missing" },
                updatedAtMs = System.currentTimeMillis()
            )
        }
        saveRecord(filesDir, next)
        return next
    }

    /**
     * Step 3: Apply AI/validation outcome and reconcile authoritative points ledger transaction.
     * If validation is APPROVED but the points ledger credit fails or cannot be verified,
     * transitions to `POINTS_CREDIT_RECONCILIATION_ERROR` (recoverable via Retry Points Credit).
     */
    internal fun applyValidationAndReconcilePoints(
        filesDir: File,
        record: DurableWakeUpSubmission,
        validationStatus: String,
        rejectionReason: String = "",
        reconcilePointsFn: (DurableWakeUpSubmission) -> ProofAwardLedger.WakeUpCreditReconciliationResult
    ): DurableWakeUpSubmission {
        val norm = validationStatus.trim().uppercase()
        if (norm == "REJECTED" || norm == "NEEDS_RETRY") {
            val rejected = record.copy(
                state = WakeUpVerificationState.SubmissionPipelineState.REJECTED,
                validationStatus = norm,
                pointsAwarded = 0,
                transactionId = "",
                lastError = rejectionReason.ifBlank { "Wake-up verification rejected" },
                updatedAtMs = System.currentTimeMillis()
            )
            saveRecord(filesDir, rejected)
            return rejected
        }

        if (norm != "APPROVED") {
            val pending = record.copy(
                state = WakeUpVerificationState.SubmissionPipelineState.RETRY_PENDING,
                validationStatus = norm.ifBlank { "PENDING" },
                lastError = rejectionReason,
                updatedAtMs = System.currentTimeMillis()
            )
            saveRecord(filesDir, pending)
            return pending
        }

        if (record.isDemoMode) {
            val demoDone = record.copy(
                state = WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED,
                validationStatus = "APPROVED",
                pointsAwarded = 0,
                transactionId = "",
                lastError = "",
                updatedAtMs = System.currentTimeMillis()
            )
            saveRecord(filesDir, demoDone)
            return demoDone
        }

        val creditRes = runCatching { reconcilePointsFn(record) }.getOrElse { err ->
            ProofAwardLedger.WakeUpCreditReconciliationResult(
                success = false,
                status = "POINTS_CREDIT_RECONCILIATION_ERROR",
                transactionVerified = false,
                transactionId = null,
                idempotencyKey = record.idempotencyKey,
                pointsAwarded = 0,
                recoverable = true,
                recoveryAction = RECOVERY_ACTION_RETRY_POINTS,
                errorMessage = err.message ?: "Points ledger credit exception"
            )
        }

        val verified = creditRes.success &&
            creditRes.transactionVerified &&
            !creditRes.transactionId.isNullOrBlank()

        val updated = if (verified) {
            record.copy(
                state = WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED,
                validationStatus = "APPROVED",
                pointsAwarded = creditRes.pointsAwarded,
                transactionId = creditRes.transactionId.orEmpty(),
                idempotencyKey = creditRes.idempotencyKey.ifBlank { record.idempotencyKey },
                lastError = "",
                updatedAtMs = System.currentTimeMillis()
            )
        } else {
            record.copy(
                state = WakeUpVerificationState.SubmissionPipelineState.POINTS_CREDIT_RECONCILIATION_ERROR,
                validationStatus = "APPROVED",
                pointsAwarded = 0,
                transactionId = "",
                idempotencyKey = creditRes.idempotencyKey.ifBlank { record.idempotencyKey },
                lastError = creditRes.errorMessage.ifBlank { "Points credit could not be verified in ledger" },
                updatedAtMs = System.currentTimeMillis()
            )
        }
        saveRecord(filesDir, updated)
        return updated
    }

    /**
     * Explicit recovery action for `POINTS_CREDIT_RECONCILIATION_ERROR` / `APPROVED_POINTS_CREDIT_ERROR`.
     */
    internal fun retryPointsCredit(
        filesDir: File,
        evidenceId: String,
        reconcilePointsFn: (DurableWakeUpSubmission) -> ProofAwardLedger.WakeUpCreditReconciliationResult
    ): DurableWakeUpSubmission? {
        val current = loadRecord(filesDir, evidenceId) ?: return null
        if (current.validationStatus.uppercase() != "APPROVED") return current
        return applyValidationAndReconcilePoints(
            filesDir = filesDir,
            record = current,
            validationStatus = "APPROVED",
            reconcilePointsFn = reconcilePointsFn
        )
    }

    /**
     * Android Context-backed convenience reconciliation:
     * 1. Attempts authoritative backend `/api/wakeup/points/reconcile` if reachable.
     * 2. Credits and verifies the local `ProofAwardLedger` under `wakeup_award_<account_id>_<date>`
     *    only when backend confirmed or local policy is approved, and verifies transaction ID exists
     *    in `score_events` before returning `APPROVED_POINTS_CREDITED`.
     */
    private fun parseCompletedAtEpochMs(completedAtIso: String?, fallbackMs: Long): Long {
        if (!completedAtIso.isNullOrBlank()) {
            val trimmed = completedAtIso.trim()
            val patterns = listOf(
                "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd'T'HH:mm:ss",
                "yyyy-MM-dd HH:mm:ss"
            )
            for (pat in patterns) {
                runCatching {
                    val sdf = java.text.SimpleDateFormat(pat, java.util.Locale.US)
                    if (pat.endsWith("'Z'")) {
                        sdf.timeZone = java.util.TimeZone.getTimeZone("UTC")
                    } else if (!pat.contains("XXX")) {
                        sdf.timeZone = WakeUpRewardPolicy.DEFAULT_TIMEZONE
                    }
                    sdf.parse(trimmed)?.time
                }.getOrNull()?.let { return it }
            }
        }
        return fallbackMs
    }

    fun reconcileApprovedWakeUpWithContext(
        context: Context,
        record: DurableWakeUpSubmission,
        points: Int = 15,
        completedAtIso: String? = null
    ): DurableWakeUpSubmission {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val verifiedEpochMs = parseCompletedAtEpochMs(
            completedAtIso,
            record.updatedAtMs.takeIf { it > 0L } ?: db.authoritativeNowMs()
        )
        val tz = runCatching { java.util.TimeZone.getTimeZone(db.scheduleTimezone(record.date)) }
            .getOrDefault(WakeUpRewardPolicy.DEFAULT_TIMEZONE)
        val policyEval = WakeUpRewardPolicy.evaluateForVerifiedTimestamp(
            verifiedCompletionEpochMs = verifiedEpochMs,
            accountId = record.accountId,
            timeZone = tz
        )
        // Enforce tiered 15/10/5/0 until 11:00 AM (0 after 11:00 AM), strictly positive-only (>= 0).
        val authoritativeLocalPoints = minOf(points.coerceAtLeast(0), policyEval.pointsAwarded.coerceAtLeast(0))
        return applyValidationAndReconcilePoints(
            filesDir = app.filesDir,
            record = record,
            validationStatus = "APPROVED"
        ) { rec ->
            val backend = WakeUpGeminiVisionClient.reconcileWakeUpPointsWithBackend(
                context = app,
                date = rec.date,
                accountId = rec.accountId,
                evidenceId = rec.evidenceId,
                submissionId = rec.submissionId,
                validationStatus = "APPROVED",
                isDevMode = rec.isDemoMode,
                completedAt = completedAtIso
            )
            if (backend.reachable && !backend.transactionVerified) {
                return@applyValidationAndReconcilePoints ProofAwardLedger.WakeUpCreditReconciliationResult(
                    success = false,
                    status = "POINTS_CREDIT_RECONCILIATION_ERROR",
                    transactionVerified = false,
                    transactionId = null,
                    idempotencyKey = backend.idempotencyKey.ifBlank { rec.idempotencyKey },
                    pointsAwarded = 0,
                    recoverable = true,
                    recoveryAction = RECOVERY_ACTION_RETRY_POINTS,
                    errorMessage = backend.error.ifBlank { "Backend points ledger verification failed" }
                )
            }
            if (!backend.reachable) {
                // Offline/Gemma path: credit PROVISIONAL points locally (15/10/5/0) and push to Firestore when > 0
                val localProvisionalRes = ProofAwardLedger.reconcileAndCreditWakeUp(
                    store = db.writableDatabase,
                    accountId = rec.accountId,
                    date = rec.date,
                    evidenceId = rec.evidenceId,
                    submissionId = rec.submissionId,
                    points = authoritativeLocalPoints,
                    validationStatus = "APPROVED",
                    dev = rec.isDemoMode,
                    timestamp = completedAtIso.orEmpty(),
                    ledgerState = "PROVISIONAL"
                )
                if (!localProvisionalRes.transactionVerified) {
                    return@applyValidationAndReconcilePoints localProvisionalRes
                }
                val txId = localProvisionalRes.transactionId.orEmpty()
                runCatching {
                    if (localProvisionalRes.pointsAwarded > 0) {
                        FirebaseFirestoreSyncEngine.enqueuePointsTransaction(
                            context = app,
                            idempotencyKey = txId,
                            txPayload = org.json.JSONObject().apply {
                                put("event_id", txId)
                                put("tx_date", rec.date)
                                put("date", rec.date)
                                put("event_type", "PROOF_APPROVED")
                                put("description", "Wake-up verification AI/biometric approved (Provisional +${localProvisionalRes.pointsAwarded} pts)")
                                put("points", localProvisionalRes.pointsAwarded)
                                put("ledger_state", "PROVISIONAL")
                                put("created_at", completedAtIso ?: db.nowIso())
                                put("audit", org.json.JSONObject().apply {
                                    put("idempotency_key", localProvisionalRes.idempotencyKey)
                                    put("evidence_id", rec.evidenceId)
                                    put("submission_id", rec.submissionId)
                                    put("ledger_state", "PROVISIONAL")
                                    put("source", "ANDROID_ON_DEVICE_GEMMA")
                                })
                            }
                        )
                    }
                    FirebaseFirestoreSyncEngine.enqueueProfileSummary(app)
                }
                return@applyValidationAndReconcilePoints localProvisionalRes.copy(
                    status = "APPROVED_POINTS_CREDITED"
                )
            }
            val ptsToRecord = if (backend.pointsAwarded in 0..15 && (backend.pointsAwarded > 0 || authoritativeLocalPoints == 0)) {
                backend.pointsAwarded
            } else {
                authoritativeLocalPoints
            }
            val localLedgerRes = ProofAwardLedger.reconcileAndCreditWakeUp(
                store = db.writableDatabase,
                accountId = rec.accountId,
                date = rec.date,
                evidenceId = rec.evidenceId,
                submissionId = rec.submissionId,
                points = ptsToRecord,
                validationStatus = "APPROVED",
                dev = rec.isDemoMode,
                timestamp = completedAtIso.orEmpty(),
                ledgerState = "CONFIRMED"
            )
            if (!localLedgerRes.transactionVerified) {
                return@applyValidationAndReconcilePoints localLedgerRes
            }
            localLedgerRes.copy(
                transactionId = backend.transactionId ?: localLedgerRes.transactionId,
                pointsAwarded = ptsToRecord
            )
        }
    }

    /**
     * Reconciles Wake-Up points once ALL directional records of [sessionId] have been
     * backend-acknowledged and AI-approved (e.g., after background [EvidenceUploadWorker]
     * completion). Enforces [WakeUpRewardPolicy] (15/10/5/0 until 11:00 AM) and
     * [ProofAwardLedger] idempotency without awarding unverified points prematurely.
     */
    fun reconcileCompletedSessionPointsIfReady(
        context: Context,
        sessionId: String,
        date: String
    ): DurableWakeUpSubmission? {
        val app = context.applicationContext
        val sessionRecords = listAllRecords(app.filesDir).filter {
            !it.isDemoMode &&
                !it.direction.equals("REFERENCE", ignoreCase = true) &&
                ((sessionId.isNotBlank() && it.sessionId == sessionId) || (sessionId.isBlank() && it.date == date))
        }
        if (sessionRecords.isEmpty()) return null

        val queueBySub = sessionRecords.associate { rec ->
            rec.submissionId to PersistentUploadQueueManager.getSubmissionRecord(app, rec.submissionId)
        }

        // If any directional capture was explicitly rejected, mark session rejected with zero points
        val rejectedQueueRec = queueBySub.values.firstOrNull {
            it?.state == PersistentUploadQueueManager.States.REJECTED
        }
        if (rejectedQueueRec != null) {
            var latestRejected: DurableWakeUpSubmission? = null
            for (rec in sessionRecords) {
                latestRejected = applyValidationAndReconcilePoints(
                    filesDir = app.filesDir,
                    record = rec,
                    validationStatus = "REJECTED",
                    rejectionReason = rejectedQueueRec.lastUploadError.ifBlank { "Wake-up validation rejected" }
                ) {
                    ProofAwardLedger.WakeUpCreditReconciliationResult(
                        success = false,
                        status = "REJECTED",
                        transactionVerified = false
                    )
                }
            }
            val db = StrictRecordsLocalDb.getInstance(app)
            db.setWakeConfig("camera_proof_verdict", date, false, "NOT_VALIDATED")
            db.setWakeConfig(
                "camera_proof_reason",
                date,
                false,
                rejectedQueueRec.lastUploadError.ifBlank { "Wake-up validation rejected" }
            )
            return latestRejected
        }

        val existingCredited = sessionRecords.firstOrNull {
            it.state == WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED &&
                it.transactionId.isNotBlank()
        }
        if (existingCredited != null) return existingCredited

        val allApprovedInQueue = sessionRecords.all { rec ->
            val q = queueBySub[rec.submissionId]
            q != null &&
                PersistentUploadQueueManager.isUploadConfirmed(q) &&
                q.state in setOf(
                    PersistentUploadQueueManager.States.APPROVED,
                    PersistentUploadQueueManager.States.COMPLETED
                )
        }
        if (!allApprovedInQueue) return null

        val db = StrictRecordsLocalDb.getInstance(app)
        val primary = sessionRecords.first()
        val tz = runCatching { java.util.TimeZone.getTimeZone(db.scheduleTimezone(primary.date)) }
            .getOrDefault(WakeUpRewardPolicy.DEFAULT_TIMEZONE)
        val evalEpochMs = primary.createdAtMs.takeIf { it > 0L } ?: db.authoritativeNowMs()
        val wakeRewardPts = WakeUpRewardPolicy.evaluateForVerifiedTimestamp(
            verifiedCompletionEpochMs = evalEpochMs,
            accountId = primary.accountId,
            timeZone = tz
        ).pointsAwarded

        val settled = reconcileApprovedWakeUpWithContext(
            context = app,
            record = primary,
            points = wakeRewardPts,
            completedAtIso = db.nowIso()
        )
        if (settled.state == WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED &&
            settled.transactionId.isNotBlank()
        ) {
            for (rec in sessionRecords) {
                if (rec.evidenceId != settled.evidenceId) {
                    saveRecord(
                        app.filesDir,
                        rec.copy(
                            state = WakeUpVerificationState.SubmissionPipelineState.APPROVED_POINTS_CREDITED,
                            acknowledged = true,
                            validationStatus = "APPROVED",
                            pointsAwarded = settled.pointsAwarded,
                            transactionId = settled.transactionId,
                            lastError = "",
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                }
            }
            runCatching { db.finalizeWakeUpVerification(primary.date, false) }
            db.setWakeConfig("camera_proof_verdict", primary.date, false, "VALIDATED")
            db.setWakeConfig(
                "camera_proof_reason",
                primary.date,
                false,
                "Background AI & upload verified · +${settled.pointsAwarded} pts (tx=${settled.transactionId})"
            )
        } else if (settled.state == WakeUpVerificationState.SubmissionPipelineState.POINTS_CREDIT_RECONCILIATION_ERROR) {
            db.setWakeConfig("camera_proof_verdict", primary.date, false, "POINTS_CREDIT_RECONCILIATION_ERROR")
            db.setWakeConfig(
                "camera_proof_reason",
                primary.date,
                false,
                settled.lastError.ifBlank { "Points ledger credit failed" }
            )
        }
        return settled
    }

    /**
     * Reconciles and retries any pending `SAVED_LOCALLY` / `RETRY_PENDING` / `AWAITING_ACK` / `ANALYZING_AI`
     * wake-up records preserved in `filesDir/wakeup_evidence/` via [EvidencePipelineRepository].
     * Deduplicates back-to-back startup reconciliation calls and settles points once post-ack AI completes.
     */
    fun retryPendingEvidenceUploads(context: Context): List<DurableWakeUpSubmission> = synchronized(retryUploadsLock) {
        val app = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val prevReconcile = lastStartupReconcileMs.get()
        if (nowMs - prevReconcile >= RECONCILE_DEDUP_WINDOW_MS) {
            lastStartupReconcileMs.set(nowMs)
            EvidencePipelineRepository.reconcileOnStartup(app)
        }
        val pendingAll = listPendingOrRecoverableRecords(app.filesDir).filter {
            !it.direction.equals("REFERENCE", ignoreCase = true)
        }
        val settledSessions = mutableSetOf<String>()
        for (rec in pendingAll) {
            val sKey = rec.sessionId.ifBlank { rec.date }
            if (rec.state == WakeUpVerificationState.SubmissionPipelineState.ANALYZING_AI && settledSessions.add(sKey)) {
                runCatching { reconcileCompletedSessionPointsIfReady(app, rec.sessionId, rec.date) }
            }
        }
        val pending = pendingAll.filter {
            !it.direction.equals("REFERENCE", ignoreCase = true) && (
                it.state == WakeUpVerificationState.SubmissionPipelineState.SAVED_LOCALLY ||
                    it.state == WakeUpVerificationState.SubmissionPipelineState.RETRY_PENDING ||
                    it.state == WakeUpVerificationState.SubmissionPipelineState.AWAITING_ACK
                )
        }
        val results = mutableListOf<DurableWakeUpSubmission>()
        val hasNetwork = HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)
        for (rec in pending) {
            val photoFile = File(rec.filePath)
            if (!photoFile.isFile || photoFile.length() <= 0L) continue
            val existingQ = PersistentUploadQueueManager.getSubmissionRecord(app, rec.submissionId)
            if (existingQ != null) {
                if (PersistentUploadQueueManager.isUploadConfirmed(existingQ)) {
                    val reconciledMeta = rec.copy(
                        state = WakeUpVerificationState.SubmissionPipelineState.ANALYZING_AI,
                        acknowledged = true,
                        lastError = "",
                        updatedAtMs = System.currentTimeMillis()
                    )
                    saveRecord(app.filesDir, reconciledMeta)
                    val settled = runCatching {
                        reconcileCompletedSessionPointsIfReady(app, rec.sessionId, rec.date)
                    }.getOrNull()
                    results.add(settled ?: reconciledMeta)
                    if (existingQ.state !in PersistentUploadQueueManager.States.ALL_TERMINAL_STATES) {
                        EvidenceProcessingManager.enqueueWorkManagerJob(app, rec.submissionId, replaceExisting = false)
                    }
                    continue
                }
                if (!PersistentUploadQueueManager.shouldAutoRetryInBackground(existingQ) ||
                    existingQ.nextRetryAtMs > nowMs
                ) {
                    results.add(rec)
                    continue
                }
            } else {
                PersistentUploadQueueManager.enqueueSubmission(
                    context = app,
                    submissionId = rec.submissionId,
                    activityId = "act_wakeup_${rec.date}",
                    taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
                    date = rec.date,
                    category = "WAKE_UP",
                    description = "Wake-Up Head-Pose Challenge ${rec.direction}",
                    fileBytes = ByteArray(0),
                    fileName = photoFile.name,
                    existingFilePath = photoFile.absolutePath,
                    batchId = rec.sessionId.ifBlank { rec.submissionId },
                    evidenceId = rec.evidenceId,
                    direction = rec.direction,
                    allowDerivativePreview = true,
                    scheduleNow = true
                )
            }
            if (!hasNetwork) {
                EvidenceProcessingManager.enqueueWorkManagerJob(app, rec.submissionId, replaceExisting = false)
                results.add(rec)
                continue
            }
            val req = WakeUpGeminiVisionClient.ChallengeAnalysisRequest(
                verificationSessionId = rec.sessionId,
                challengeId = rec.direction.lowercase(),
                requestedDirection = runCatching {
                    WakeUpEyeScanAnalyzer.Direction.valueOf(rec.direction)
                }.getOrDefault(WakeUpEyeScanAnalyzer.Direction.LEFT),
                captureTimestampIso = rec.createdAtMs.toString(),
                frameId = rec.createdAtMs,
                imageChecksum = rec.sha256,
                localHeadPoseResult = JSONObject().put("resumed_retry", true),
                challengeFile = photoFile,
                referenceFile = photoFile,
                referenceChecksum = rec.sha256,
                date = rec.date,
                evidenceId = rec.evidenceId,
                submissionId = rec.submissionId
            )
            val updated = uploadWithAcknowledgement(app.filesDir, rec) {
                WakeUpGeminiVisionClient.uploadChallengeEvidence(app, req)
            }
            results.add(updated)
        }
        return results
    }
}
