@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Stage 3: Evidence upload + Gemini Vision head-pose directional challenge evaluator.
 * - Never embeds API keys in the APK; calls Supabase Edge Function `wakeup-gemini-vision`
 *   or runtime-configured backend proxy.
 * - Separates evidence upload acknowledgement from Gemini analysis so Gemini never runs
 *   until required evidence is uploaded and explicitly acknowledged by the backend
 *   (`acknowledged: true`, `evidence_id`, `submission_id`).
 * - Never treats HTTP 404 or offline fallback as `uploaded = true`.
 * - Deduplicates analysis requests per (sessionId, challengeId, imageChecksum).
 */
object WakeUpGeminiVisionClient {
    private const val TAG = "WakeUpGeminiVision"
    private const val SECURE_PREFS = "strictrecords_secure_config"
    private const val KEY_GEMINI_ENDPOINT = "wakeup_gemini_endpoint"

    enum class Verdict {
        APPROVED,
        REJECTED,
        NEEDS_RETRY,
        NEEDS_REVIEW,
        PENDING_OFFLINE
    }

    data class ChallengeAnalysisRequest(
        val verificationSessionId: String,
        val challengeId: String,
        val requestedDirection: WakeUpEyeScanAnalyzer.Direction,
        val captureTimestampIso: String,
        val frameId: Long,
        val imageChecksum: String,
        val localHeadPoseResult: JSONObject,
        val challengeFile: File,
        val referenceFile: File,
        val referenceChecksum: String,
        val date: String,
        val evidenceId: String = "",
        val submissionId: String = ""
    )

    data class EvidenceUploadResult(
        val uploaded: Boolean,
        val acknowledged: Boolean = false,
        val evidenceId: String = "",
        val submissionId: String = "",
        val sha256: String = "",
        val storagePath: String = "",
        val targetChannel: String = "NONE", // LOCAL_PROXY | FIREBASE_STORAGE | NONE
        val proxyBaseUrl: String = "",
        val retryPending: Boolean = false,
        val error: String = ""
    )

    data class ChallengeAnalysisResult(
        val verdict: Verdict,
        val confidence: Double,
        val explanation: String,
        val storagePath: String = "",
        val uploaded: Boolean = false,
        val challengeDirection: String = "",
        val faceDetected: Boolean = true,
        val bothEyesVisible: Boolean = true,
        val imageQuality: String = "MEDIUM",
        val eyeRegionVisibility: String = "CLEAR",
        val directionalVisualConsistency: Boolean = false,
        val duplicateFrame: Boolean = false
    )

    data class BackendPointsReconciliationResponse(
        val reachable: Boolean,
        val success: Boolean,
        val status: String,
        val transactionVerified: Boolean,
        val transactionId: String? = null,
        val idempotencyKey: String = "",
        val pointsAwarded: Int = 0,
        val pointsCreditError: Boolean = false,
        val recoverable: Boolean = false,
        val error: String = ""
    )

    private val dedupCache = ConcurrentHashMap<String, ChallengeAnalysisResult>()
    @Volatile private var lastLocalProxyUnreachableMs = 0L

    /**
     * Parses a backend upload acknowledgement response and strictly requires
     * `acknowledged == true`, `uploaded == true`, non-blank `evidence_id`,
     * and non-blank `submission_id`.
     */
    internal fun parseUploadAckResponse(
        code: Int,
        resp: JSONObject?,
        baseUrl: String
    ): EvidenceUploadResult {
        if (code !in 200..299 || resp == null) {
            return EvidenceUploadResult(
                uploaded = false,
                acknowledged = false,
                retryPending = true,
                error = "Backend upload returned HTTP $code"
            )
        }
        val uploadedFlag = resp.optBoolean("uploaded", false)
        val ackFlag = resp.optBoolean("acknowledged", false)
        val evId = resp.optString("evidence_id", "").trim()
        val subId = resp.optString("submission_id", "").trim()
        val sha = resp.optString("sha256", "").trim()
        val storagePath = resp.optString("storage_path", "").trim()
        if (!uploadedFlag || !ackFlag || evId.isBlank() || subId.isBlank()) {
            return EvidenceUploadResult(
                uploaded = false,
                acknowledged = false,
                evidenceId = evId,
                submissionId = subId,
                retryPending = true,
                error = resp.optString("error", "Missing explicit backend acknowledgement (acknowledged/evidence_id/submission_id)")
            )
        }
        return EvidenceUploadResult(
            uploaded = true,
            acknowledged = true,
            evidenceId = evId,
            submissionId = subId,
            sha256 = sha,
            storagePath = storagePath,
            targetChannel = "LOCAL_PROXY",
            proxyBaseUrl = baseUrl,
            retryPending = false
        )
    }

    /**
     * Step 3A: Upload and acknowledge evidence frame (and enqueue locally for durability).
     * Never reports uploaded=true unless explicitly acknowledged (`acknowledged: true`,
     * `evidence_id`, `submission_id`) by backend proxy or cloud storage.
     */
    fun uploadChallengeEvidence(context: Context, req: ChallengeAnalysisRequest): EvidenceUploadResult {
        val app = context.applicationContext
        if (!req.challengeFile.exists() || !req.referenceFile.exists()) {
            return EvidenceUploadResult(
                uploaded = false,
                acknowledged = false,
                retryPending = true,
                error = "Challenge or reference frame missing on disk"
            )
        }

        val fileBytes = req.challengeFile.readBytes()
        if (fileBytes.isEmpty()) {
            return EvidenceUploadResult(
                uploaded = false,
                acknowledged = false,
                retryPending = false,
                error = "Challenge frame is empty on disk"
            )
        }

        val sha256 = req.imageChecksum.ifBlank { DisciplineScoringRules.computeSha256Hex(fileBytes) }
        val resolvedSubId = req.submissionId.ifBlank { "${req.verificationSessionId}_${req.challengeId}" }
        val resolvedEvId = req.evidenceId.ifBlank {
            "wk_ev_${req.date.replace("-", "")}_${sha256.take(12)}"
        }

        PersistentUploadQueueManager.enqueueSubmission(
            context = app,
            submissionId = resolvedSubId,
            activityId = "act_wakeup_${req.date}",
            taskType = "WAKE_UP_HEAD_POSE_CHALLENGE",
            date = req.date,
            category = "WAKE_UP",
            description = "Wake-Up Head-Pose Challenge ${req.requestedDirection.name}",
            fileBytes = fileBytes,
            fileName = req.challengeFile.name,
            existingFilePath = req.challengeFile.absolutePath
        )

        val accountId = runCatching {
            FirebaseAuthManager.currentUserId(app).ifBlank {
                StrictRecordsLocalDb.getInstance(app).getDeviceRegistration()?.optString("account_id").orEmpty()
            }
        }.getOrNull().orEmpty().ifBlank { FirebaseConfig.getWorkspaceId(app) }.ifBlank { "user_lok" }

        val uploadPayload = JSONObject().apply {
            put("verification_session_id", req.verificationSessionId)
            put("challenge_id", req.challengeId)
            put("evidence_id", resolvedEvId)
            put("submission_id", resolvedSubId)
            put("date", req.date)
            put("account_id", accountId)
            put("requested_direction", req.requestedDirection.name)
            put("capture_timestamp", req.captureTimestampIso)
            put("frame_id", req.frameId)
            put("image_checksum", sha256)
            put("reference_checksum", req.referenceChecksum)
            put("local_head_pose_result", req.localHeadPoseResult)
            put("challenge_image_base64", Base64.encodeToString(fileBytes, Base64.NO_WRAP))
            put("reference_image_base64", Base64.encodeToString(req.referenceFile.readBytes(), Base64.NO_WRAP))
        }

        // 1. Try local/paired backend upload endpoint
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastLocalProxyUnreachableMs > 20_000L) {
            var anyCandidateReached = false
            for (base in resolveServerBaseCandidates(app)) {
                val uploadEndpoint = "$base/api/wakeup/vision/upload"
                val (code, resp) = postProxyJsonWithCode(app, uploadEndpoint, uploadPayload)
                if (code > 0) anyCandidateReached = true
                val parsedAck = parseUploadAckResponse(code, resp, base)
                if (parsedAck.uploaded && parsedAck.acknowledged) {
                    lastLocalProxyUnreachableMs = 0L
                    return parsedAck
                }
            }
            if (!anyCandidateReached) {
                lastLocalProxyUnreachableMs = System.currentTimeMillis()
            }
        }

        // 2. Try Firebase Storage + Firestore when signed in and network is available
        if (HardwareDeviceVerifier.isNetworkOrWifiAvailable(app) &&
            FirebaseConfig.isCloudSyncEnabled(app) &&
            FirebaseAuthManager.isSignedIn(app)
        ) {
            val uploadRes = FirebaseStorageClient.uploadEvidenceFile(
                context = app,
                localFile = req.challengeFile,
                date = req.date,
                submissionId = resolvedSubId,
                mimeType = "image/jpeg"
            )
            if (uploadRes.success && uploadRes.storagePath.isNotBlank()) {
                FirebaseStorageClient.uploadEvidenceFile(
                    context = app,
                    localFile = req.referenceFile,
                    date = req.date,
                    submissionId = "${req.verificationSessionId}_reference",
                    mimeType = "image/jpeg"
                )
                val evidenceMeta = JSONObject().apply {
                    put("evidence_id", resolvedEvId)
                    put("submission_id", resolvedSubId)
                    put("activity_id", "act_wakeup_${req.date}")
                    put("session_id", req.verificationSessionId)
                    put("task_category", "WAKE_UP_${req.requestedDirection.name}")
                    put("evidence_date", req.date)
                    put("storage_path", uploadRes.storagePath)
                    if (uploadRes.downloadUrl.isNotBlank()) put("download_url", uploadRes.downloadUrl)
                    put("file_name", req.challengeFile.name)
                    put("mime_type", "image/jpeg")
                    put("file_size_bytes", req.challengeFile.length())
                    put("sha256_checksum", sha256)
                    put("validation_status", "SUBMITTED_PENDING_EVALUATION")
                    put("evaluator_output", req.localHeadPoseResult)
                }
                FirebaseFirestoreSyncEngine.enqueueEvidenceMetadata(
                    app,
                    resolvedEvId,
                    evidenceMeta
                )
                return EvidenceUploadResult(
                    uploaded = true,
                    acknowledged = true,
                    evidenceId = resolvedEvId,
                    submissionId = resolvedSubId,
                    sha256 = sha256,
                    storagePath = uploadRes.storagePath,
                    targetChannel = "FIREBASE_STORAGE",
                    retryPending = false
                )
            }
        }

        return EvidenceUploadResult(
            uploaded = false,
            acknowledged = false,
            evidenceId = resolvedEvId,
            submissionId = resolvedSubId,
            sha256 = sha256,
            retryPending = true,
            error = "Evidence preserved locally in durable queue; awaiting backend acknowledgement"
        )
    }

    /**
     * Step 3B: Run Gemini Vision analysis ONLY after evidence upload has been explicitly acknowledged.
     */
    fun analyzeUploadedChallenge(
        context: Context,
        req: ChallengeAnalysisRequest,
        uploadResult: EvidenceUploadResult
    ): ChallengeAnalysisResult {
        if (!uploadResult.uploaded || !uploadResult.acknowledged) {
            return ChallengeAnalysisResult(
                verdict = Verdict.PENDING_OFFLINE,
                confidence = 0.0,
                explanation = uploadResult.error.ifBlank { "Cannot analyze before evidence upload is acknowledged by backend" },
                uploaded = false
            )
        }

        val dedupKey = "${req.verificationSessionId}:${req.challengeId}:${req.imageChecksum}"
        dedupCache[dedupKey]?.let { return it }

        val app = context.applicationContext
        val fileBytes = req.challengeFile.readBytes()
        val resolvedEvId = uploadResult.evidenceId.ifBlank { req.evidenceId.ifBlank { "${req.verificationSessionId}_${req.challengeId}" } }
        val resolvedSubId = uploadResult.submissionId.ifBlank { req.submissionId.ifBlank { "${req.verificationSessionId}_${req.challengeId}" } }
        val payload = JSONObject().apply {
            put("verification_session_id", req.verificationSessionId)
            put("challenge_id", req.challengeId)
            put("evidence_id", resolvedEvId)
            put("submission_id", resolvedSubId)
            put("requested_direction", req.requestedDirection.name)
            put("capture_timestamp", req.captureTimestampIso)
            put("frame_id", req.frameId)
            put("image_checksum", req.imageChecksum)
            put("reference_checksum", req.referenceChecksum)
            put("storage_path", uploadResult.storagePath)
            put("local_eye_tracking_result", req.localHeadPoseResult)
            put("local_head_pose_result", req.localHeadPoseResult)
            put("challenge_image_base64", Base64.encodeToString(fileBytes, Base64.NO_WRAP))
            put("reference_image_base64", Base64.encodeToString(req.referenceFile.readBytes(), Base64.NO_WRAP))
        }

        if (uploadResult.targetChannel == "LOCAL_PROXY" && uploadResult.proxyBaseUrl.isNotBlank()) {
            val analyzeEndpoint = "${uploadResult.proxyBaseUrl}/api/wakeup/vision/analyze"
            val (_, resp) = postProxyJsonWithCode(app, analyzeEndpoint, payload)
            if (resp != null) {
                val parsed = parseResponse(
                    resp,
                    resp.optString("storage_path", uploadResult.storagePath),
                    uploaded = true
                )
                if (parsed.verdict != Verdict.PENDING_OFFLINE) {
                    dedupCache[dedupKey] = parsed
                    return parsed
                }
            }
        }

        // Try on-device Gemma 4 E2B Vision (primary zero-cost offline validator)
        val onDeviceResult = runCatching {
            OnDeviceAiFallback.validateWakeUpChallenge(app, req, uploadResult.storagePath)
        }.getOrNull()
        if (onDeviceResult != null && onDeviceResult.verdict != Verdict.PENDING_OFFLINE) {
            dedupCache[dedupKey] = onDeviceResult
            return onDeviceResult
        }

        // Cloud Gemini fallback only if authenticated with Firebase & reachable (never legacy Supabase)
        if (HardwareDeviceVerifier.isNetworkOrWifiAvailable(app) &&
            FirebaseConfig.isCloudSyncEnabled(app) &&
            FirebaseAuthManager.isSignedIn(app)
        ) {
            runCatching {
                FirebaseFirestoreSyncEngine.uploadProofAndSync(
                    context = app,
                    submissionId = resolvedSubId,
                    evidenceId = resolvedEvId,
                    date = req.date,
                    taskCode = "WAKE_UP",
                    validationStatus = "AI_PROVISIONAL",
                    pointsAwarded = 0,
                    category = "WAKE_UP",
                    description = "Wake-Up Eye/Gaze Challenge ${req.requestedDirection.name}",
                    reviewedBy = "WakeUpVision",
                    reasonNote = "Uploaded to Firebase Storage; awaiting audit verification",
                    localFiles = listOf(req.challengeFile).filter { it.exists() },
                    extraFields = JSONObject()
                        .put("verification_session_id", req.verificationSessionId)
                        .put("direction", req.requestedDirection.name)
                )
            }
        }

        return ChallengeAnalysisResult(
            verdict = Verdict.PENDING_OFFLINE,
            confidence = 0.0,
            explanation = "Gemini vision service unavailable; uploaded evidence preserved for retry",
            storagePath = uploadResult.storagePath,
            uploaded = true
        )
    }

    fun analyzeChallenge(context: Context, req: ChallengeAnalysisRequest): ChallengeAnalysisResult {
        val uploadResult = uploadChallengeEvidence(context, req)
        return analyzeUploadedChallenge(context, req, uploadResult)
    }

    /**
     * Calls `/api/wakeup/points/reconcile` to atomically credit and verify the authoritative
     * wake-up points transaction on the backend ledger.
     */
    fun reconcileWakeUpPointsWithBackend(
        context: Context,
        date: String,
        accountId: String,
        evidenceId: String,
        submissionId: String,
        validationStatus: String,
        isDevMode: Boolean,
        completedAt: String? = null
    ): BackendPointsReconciliationResponse {
        val app = context.applicationContext
        val payload = JSONObject().apply {
            put("date", date)
            put("account_id", accountId)
            put("evidence_id", evidenceId)
            put("submission_id", submissionId)
            put("validation_status", validationStatus)
            put("is_dev_mode", isDevMode)
            if (!completedAt.isNullOrBlank()) put("completed_at", completedAt)
        }
        for (base in resolveServerBaseCandidates(app)) {
            val (code, resp) = postProxyJsonWithCode(app, "$base/api/wakeup/points/reconcile", payload)
            if (code in 200..599 && resp != null) {
                val txId = resp.optString("transaction_id", "").takeIf { it.isNotBlank() && it != "null" }
                return BackendPointsReconciliationResponse(
                    reachable = true,
                    success = resp.optBoolean("success", false),
                    status = resp.optString("status", "UNKNOWN"),
                    transactionVerified = resp.optBoolean("transaction_verified", false),
                    transactionId = txId,
                    idempotencyKey = resp.optString("idempotency_key", ""),
                    pointsAwarded = resp.optInt("points_awarded", 0),
                    pointsCreditError = resp.optBoolean("points_credit_error", false),
                    recoverable = resp.optBoolean("recoverable", false),
                    error = resp.optString("error", resp.optString("message", ""))
                )
            }
        }
        return BackendPointsReconciliationResponse(
            reachable = false,
            success = false,
            status = "RETRY_PENDING",
            transactionVerified = false,
            error = "Backend points reconciler unreachable"
        )
    }

    fun fetchSubmissionStatus(
        context: Context,
        date: String,
        accountId: String,
        evidenceId: String,
        submissionId: String
    ): JSONObject? {
        val app = context.applicationContext
        for (base in resolveServerBaseCandidates(app)) {
            var conn: HttpURLConnection? = null
            try {
                val url = "$base/api/wakeup/submission/status" +
                    "?date=${URLEncoder.encode(date, "UTF-8")}" +
                    "&account_id=${URLEncoder.encode(accountId, "UTF-8")}" +
                    "&evidence_id=${URLEncoder.encode(evidenceId, "UTF-8")}" +
                    "&submission_id=${URLEncoder.encode(submissionId, "UTF-8")}"
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2_500
                    readTimeout = 10_000
                }
                if (conn.responseCode in 200..299) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    if (body.isNotBlank()) return JSONObject(body)
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    internal fun parseResponse(json: JSONObject, storagePath: String, uploaded: Boolean): ChallengeAnalysisResult {
        val dupFrame = json.optBoolean("duplicate_frame", false)
        val rawVerdict = if (dupFrame) "REJECTED" else json.optString("verdict", json.optString("status", "NEEDS_REVIEW")).uppercase()
        val verdict = when (rawVerdict) {
            "APPROVED" -> Verdict.APPROVED
            "REJECTED" -> Verdict.REJECTED
            "NEEDS_RETRY" -> Verdict.NEEDS_RETRY
            "NEEDS_REVIEW" -> Verdict.NEEDS_REVIEW
            else -> Verdict.NEEDS_REVIEW
        }
        val confidence = json.optDouble("confidence", 0.0).coerceIn(0.0, 1.0)
        val explanation = json.optString("explanation", json.optString("reason", "Gemini vision evaluation returned $rawVerdict"))
        return ChallengeAnalysisResult(
            verdict = verdict,
            confidence = confidence,
            explanation = explanation,
            storagePath = storagePath,
            uploaded = uploaded,
            challengeDirection = json.optString("challenge_direction", ""),
            faceDetected = json.optBoolean("face_detected", true),
            bothEyesVisible = json.optBoolean("both_eyes_visible", true),
            imageQuality = json.optString("image_quality", "MEDIUM"),
            eyeRegionVisibility = json.optString("eye_region_visibility", "CLEAR"),
            directionalVisualConsistency = json.optBoolean("directional_visual_consistency", verdict == Verdict.APPROVED),
            duplicateFrame = dupFrame
        )
    }

    private fun resolveServerBaseCandidates(context: Context): List<String> {
        val list = linkedSetOf<String>()
        val custom = context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_GEMINI_ENDPOINT, "").orEmpty().trim()
        if (custom.startsWith("https://") || custom.startsWith("http://")) {
            list.add(custom.removeSuffix("/api/wakeup/vision/analyze").trimEnd('/'))
        }
        val db = StrictRecordsLocalDb.getInstance(context)
        runCatching { TaufaPcBridge.getCandidateEndpoints(context) }.getOrNull()?.forEach { ep ->
            val clean = ep.trim().trimEnd('/')
            if (clean.startsWith("http://") || clean.startsWith("https://")) list.add(clean)
        }
        listOf(
            db.getDeviceRegistration()?.optString("server_endpoint", ""),
            db.getConfigValue("server_endpoint", ""),
            runCatching { db.discoverServerEndpoint(context, scanLan = false) }.getOrNull(),
            "http://127.0.0.1:8765"
        ).forEach { base ->
            val clean = base.orEmpty().trim().trimEnd('/')
            if (clean.startsWith("http://") || clean.startsWith("https://")) {
                list.add(clean)
            }
        }
        return list.toList()
    }

    private fun postProxyJsonWithCode(context: Context, endpoint: String, body: JSONObject): Pair<Int, JSONObject?> {
        var conn: HttpURLConnection? = null
        return try {
            val reg = StrictRecordsLocalDb.getInstance(context).getDeviceRegistration()
            val devId = reg?.optString("device_id").orEmpty()
            val devToken = reg?.optString("device_token").orEmpty()
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2_500
                readTimeout = 45_000
                instanceFollowRedirects = false
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                if (devId.isNotBlank()) setRequestProperty("X-Device-Id", devId)
                if (devToken.isNotBlank()) setRequestProperty("X-Device-Token", devToken)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = if (text.isNotBlank()) runCatching { JSONObject(text) }.getOrNull() else null
            code to json
        } catch (e: Exception) {
            Log.w(TAG, "Proxy request failed ($endpoint): ${e.message}")
            -1 to null
        } finally {
            conn?.disconnect()
        }
    }
}
