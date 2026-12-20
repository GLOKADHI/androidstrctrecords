@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Backend client for the StrictRecords Gemini AI Live Help Chat assistant.
 *
 * Security & architecture guarantees:
 * - Zero embedded API keys in the APK. Reuses the configured authenticated Supabase Edge Function
 *   proxy (`/functions/v1/gemini-help-chat` and `/functions/v1/gemini-help-history`) or paired PC proxy.
 * - Supports SSE chunked streaming when backend responds with `text/event-stream`.
 * - Never fabricates an AI answer when offline, unauthenticated, or when the provider fails.
 * - Never modifies evidence approvals, rejections, timestamps, or points ledger state.
 */
object GeminiHelpChatClient {

    private const val TAG = "GeminiHelpChatClient"
    private const val EDGE_CHAT_PATH = "/functions/v1/gemma-assistant-ops"
    private const val EDGE_HISTORY_PATH = "/functions/v1/gemini-help-history"
    private const val EDGE_OPS_PATH = "/functions/v1/gemma-assistant-ops"
    private const val SECURE_PREFS = "strictrecords_secure_config"
    private const val KEY_CHAT_ENDPOINT = "gemini_help_chat_endpoint"

    private val taskSeq = AtomicLong(0L)
    private val inFlightRequests = ConcurrentHashMap<String, AtomicBoolean>()

    sealed class TransportOutcome {
        data class Success(
            val replyText: String,
            val provider: String = "gemini",
            val model: String = "",
            val responseTimestampMs: Long = System.currentTimeMillis(),
            val tokenUsage: GeminiHelpChatModels.TokenUsage? = null,
            val conversationId: String = "",
            val requestId: String = "",
            val intentCategory: GeminiHelpChatModels.IntentCategory = GeminiHelpChatModels.IntentCategory.GENERAL_HELP,
            val approvalStatus: GeminiHelpChatModels.ActionStatus = GeminiHelpChatModels.ActionStatus.INFO_ONLY,
            val actionCard: GeminiHelpChatModels.ActionCardModel? = null
        ) : TransportOutcome()

        data class ProviderUnavailable(
            val message: String,
            val httpStatus: Int = 503
        ) : TransportOutcome()

        data class NetworkError(
            val message: String
        ) : TransportOutcome()

        data class AuthError(
            val message: String
        ) : TransportOutcome()
    }

    interface ChatTransport {
        fun sendMessage(
            context: Context,
            endpointUrl: String,
            headers: Map<String, String>,
            payload: JSONObject,
            cancelled: AtomicBoolean,
            onStreamDelta: (String) -> Unit
        ): TransportOutcome

        fun syncHistory(
            context: Context,
            endpointUrl: String,
            headers: Map<String, String>,
            payload: JSONObject
        ): JSONObject?
    }

    @Volatile
    internal var transportOverride: ChatTransport? = null

    fun resolveConnectionState(context: Context): GeminiHelpChatModels.ConnectionState {
        val app = context.applicationContext
        val snap = ServiceHealthMatrixManager.getLastSnapshot(app)
        if (snap.sharedBackend.online) {
            return GeminiHelpChatModels.ConnectionState.CONNECTED
        }
        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) {
            return GeminiHelpChatModels.ConnectionState.OFFLINE
        }
        val cloudReady = (FirebaseConfig.isConfigured(app) && FirebaseAuthManager.isSignedIn(app)) ||
            (SupabaseConfig.isConfigured(app) && SupabaseAuthManager.isSignedIn(app))
        val cloudConfigured = FirebaseConfig.isConfigured(app) || SupabaseConfig.isConfigured(app)
        if (cloudConfigured && !cloudReady) {
            return GeminiHelpChatModels.ConnectionState.SIGN_IN_REQUIRED
        }
        return GeminiHelpChatModels.ConnectionState.PROVIDER_UNAVAILABLE
    }

    fun sendChatMessageAsync(
        context: Context,
        conversation: GeminiHelpChatModels.ChatConversation,
        userMessage: GeminiHelpChatModels.ChatMessage,
        recentHistory: List<GeminiHelpChatModels.ChatMessage>,
        chatContext: GeminiHelpChatModels.ContextReferencePayload,
        imageConsent: GeminiHelpChatModels.EvidenceAttachmentConsent?,
        onPipelineStage: (GeminiHelpChatModels.ProofPipelineStage, String, GeminiHelpChatModels.EvidenceAttachmentConsent?) -> Unit = { _, _, _ -> },
        onStreamChunk: (accumulatedText: String) -> Unit,
        onComplete: (TransportOutcome) -> Unit
    ): String {
        val app = context.applicationContext
        val reqId = userMessage.requestId.ifBlank { userMessage.messageId }

        // Deduplicate concurrent sends of the exact same request
        val cancelFlag = AtomicBoolean(false)
        val prev = inFlightRequests.putIfAbsent(reqId, cancelFlag)
        if (prev != null) {
            return reqId
        }

        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "gemini_chat_$reqId",
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            try {
                val outcome = executeSendBlocking(
                    context = app,
                    conversation = conversation,
                    userMessage = userMessage,
                    recentHistory = recentHistory,
                    chatContext = chatContext,
                    imageConsent = imageConsent,
                    cancelled = cancelFlag,
                    onPipelineStage = onPipelineStage,
                    onStreamChunk = onStreamChunk
                )
                onComplete(outcome)
            } catch (t: Throwable) {
                Log.w(TAG, "Unexpected chat execution error: ${t.message}")
                onComplete(TransportOutcome.NetworkError("Connection interrupted while reaching StrictRecords Assistant. Your message is saved — tap Retry."))
            } finally {
                inFlightRequests.remove(reqId)
            }
        }
        return reqId
    }

    fun cancelRequest(requestId: String) {
        inFlightRequests[requestId]?.set(true)
    }

    fun executeSendBlocking(
        context: Context,
        conversation: GeminiHelpChatModels.ChatConversation,
        userMessage: GeminiHelpChatModels.ChatMessage,
        recentHistory: List<GeminiHelpChatModels.ChatMessage>,
        chatContext: GeminiHelpChatModels.ContextReferencePayload,
        imageConsent: GeminiHelpChatModels.EvidenceAttachmentConsent?,
        cancelled: AtomicBoolean = AtomicBoolean(false),
        onPipelineStage: (GeminiHelpChatModels.ProofPipelineStage, String, GeminiHelpChatModels.EvidenceAttachmentConsent?) -> Unit = { _, _, _ -> },
        onStreamChunk: (String) -> Unit = {}
    ): TransportOutcome {
        val app = context.applicationContext
        var activeAttachment = imageConsent

        // Step 1: If consented image attachment exists, persist -> upload -> track stage before action/model dispatch!
        if (activeAttachment != null && activeAttachment.consentGranted) {
            onPipelineStage(GeminiHelpChatModels.ProofPipelineStage.IMAGE_RECEIVED, "Reading attached image…", activeAttachment)
            val b64Check = GeminiHelpContextBuilder.readImageBase64WithConsent(activeAttachment)
            if (b64Check.isNullOrBlank()) {
                val errMsg = "Attached image file could not be read on device."
                val failed = activeAttachment.copy(pipelineStage = GeminiHelpChatModels.ProofPipelineStage.ACTION_FAILED, lastError = errMsg)
                onPipelineStage(GeminiHelpChatModels.ProofPipelineStage.ACTION_FAILED, errMsg, failed)
                return TransportOutcome.ProviderUnavailable(errMsg, 422)
            }
            if (activeAttachment.uploadedEvidenceId.isBlank()) {
                onPipelineStage(GeminiHelpChatModels.ProofPipelineStage.UPLOADING, "Uploading proof image to shared backend…", activeAttachment)
                val upRes = uploadAttachmentBlocking(app, activeAttachment, b64Check, categoryForMessage(userMessage.content, chatContext.screenContext), userMessage.content)
                if (upRes.success) {
                    val nextStage = GeminiHelpChatModels.ProofPipelineStage.fromWire(upRes.stage).takeIf {
                        it != GeminiHelpChatModels.ProofPipelineStage.NONE
                    } ?: GeminiHelpChatModels.ProofPipelineStage.UPLOADED
                    activeAttachment = activeAttachment.copy(
                        uploadId = upRes.uploadId,
                        uploadedEvidenceId = upRes.evidenceId,
                        analysisStatus = upRes.analysisStatus,
                        analysisSummary = upRes.analysisSummary,
                        pipelineStage = nextStage
                    )
                    onPipelineStage(nextStage, upRes.analysisSummary.ifBlank { "Image uploaded (${upRes.evidenceId})" }, activeAttachment)
                } else {
                    val failStage = GeminiHelpChatModels.ProofPipelineStage.ACTION_PENDING
                    activeAttachment = activeAttachment.copy(
                        pipelineStage = failStage,
                        lastError = upRes.error
                    )
                    onPipelineStage(failStage, upRes.error.ifBlank { "Upload unreachable — continuing with local evaluation" }, activeAttachment)
                }
            }
        }

        val payload = buildChatPayload(
            context = app,
            conversation = conversation,
            userMessage = userMessage,
            recentHistory = recentHistory,
            chatContext = chatContext,
            imageConsent = activeAttachment
        )
        if (!activeAttachment?.uploadedEvidenceId.isNullOrBlank()) {
            payload.put("evidence_id", activeAttachment?.uploadedEvidenceId)
        }

        val override = transportOverride
        if (override != null) {
            if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) {
                return TransportOutcome.NetworkError(
                    "No internet connection detected. Your message is preserved — tap Retry once back online."
                )
            }
            val authTarget = resolveChatTarget(app)
            if (authTarget == null) {
                return if (SupabaseConfig.isConfigured(app) && !SupabaseAuthManager.isSignedIn(app)) {
                    TransportOutcome.AuthError(
                        "Sign in to your StrictRecords account to use StrictRecords Assistant."
                    )
                } else {
                    TransportOutcome.ProviderUnavailable(
                        "StrictRecords Assistant backend is not configured on this device yet.",
                        httpStatus = 503
                    )
                }
            }
            return override.sendMessage(
                context = app,
                endpointUrl = authTarget.first,
                headers = authTarget.second,
                payload = payload,
                cancelled = cancelled,
                onStreamDelta = onStreamChunk
            )
        }

        if (activeAttachment != null && activeAttachment.consentGranted) {
            onPipelineStage(GeminiHelpChatModels.ProofPipelineStage.ANALYSIS_RUNNING, "Evaluating policy & evidence…", activeAttachment)
        }

        // Priority: Local Shared Backend Gemma 4B HTTP (never silently replace an explicit 503/502 Gemma error with remote cloud Gemini).
        val targets = resolveCandidateTargets(app, "/api/gemini-help/chat", acceptSse = true)
        val httpTargets = targets.filterNot { it.first.contains("/functions/v1/") }
        val fastLocalTargets = filterFastReachableLocalTargets(httpTargets)

        var lastOutcome: TransportOutcome? = null
        for ((url, headers) in fastLocalTargets) {
            if (cancelled.get()) return TransportOutcome.NetworkError("Request cancelled.")
            val outcome = DefaultHttpChatTransport.sendMessage(
                context = app,
                endpointUrl = url,
                headers = headers,
                payload = payload,
                cancelled = cancelled,
                onStreamDelta = onStreamChunk
            )
            if (outcome is TransportOutcome.Success || outcome is TransportOutcome.AuthError) {
                if (outcome is TransportOutcome.Success && activeAttachment != null && activeAttachment.consentGranted) {
                    val doneStage = when (outcome.approvalStatus) {
                        GeminiHelpChatModels.ActionStatus.ACTIVATED,
                        GeminiHelpChatModels.ActionStatus.APPROVED -> GeminiHelpChatModels.ProofPipelineStage.ACTION_EXECUTED
                        GeminiHelpChatModels.ActionStatus.DENIED,
                        GeminiHelpChatModels.ActionStatus.REJECTED -> GeminiHelpChatModels.ProofPipelineStage.VALIDATION_REJECTED
                        else -> GeminiHelpChatModels.ProofPipelineStage.ANALYSIS_COMPLETED
                    }
                    onPipelineStage(doneStage, outcome.replyText.take(90), activeAttachment)
                }
                return outcome
            }
            if (outcome is TransportOutcome.ProviderUnavailable) {
                if (runCatching { OnDeviceAiFallback.isChatReady(app) }.getOrDefault(false)) {
                    lastOutcome = outcome
                    continue
                }
                return outcome
            }
            lastOutcome = outcome
        }

        // On-device Local Gemma 4 E2B + Structured Tool Dispatcher
        return GemmaActionDispatcher.dispatchBlocking(
            context = app,
            conversation = conversation,
            userMessage = userMessage,
            chatContext = chatContext,
            basePayload = payload,
            attachedEvidence = activeAttachment,
            cancelled = cancelled,
            onStreamChunk = onStreamChunk
        )
    }

    /**
     * Filters local HTTP targets with a quick 800ms TCP socket check so offline phones
     * don't stall for 20+ seconds on stale LAN/Tailscale IPs before invoking local Gemma.
     */
    private fun filterFastReachableLocalTargets(
        targets: List<Pair<String, Map<String, String>>>
    ): List<Pair<String, Map<String, String>>> {
        if (targets.isEmpty()) return emptyList()
        val localPairs = mutableListOf<Pair<Int, Pair<String, Map<String, String>>>>()
        val results = BooleanArray(targets.size)
        for ((idx, pair) in targets.withIndex()) {
            if (pair.first.contains("/functions/v1/")) {
                results[idx] = true
            } else {
                localPairs.add(idx to pair)
            }
        }
        if (localPairs.isNotEmpty()) {
            for ((idx, pair) in localPairs) {
                val parsed = runCatching { URL(pair.first) }.getOrNull() ?: continue
                val host = parsed.host
                val port = if (parsed.port > 0) parsed.port else parsed.defaultPort
                val ok = runCatching {
                    java.net.Socket().use { sock ->
                        sock.connect(java.net.InetSocketAddress(host, port), 350)
                        true
                    }
                }.getOrDefault(false)
                results[idx] = ok
            }
        }
        return targets.filterIndexed { idx, _ -> results[idx] }
    }

    fun syncConversationAsync(
        context: Context,
        conversation: GeminiHelpChatModels.ChatConversation,
        messages: List<GeminiHelpChatModels.ChatMessage>,
        onFinished: (Boolean) -> Unit = {}
    ) {
        val app = context.applicationContext
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "gemini_sync_conv_${conversation.conversationId}_${taskSeq.incrementAndGet()}",
            ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
        ) {
            val ok = syncConversationBlocking(app, conversation, messages)
            onFinished(ok)
        }
    }

    fun syncConversationBlocking(
        context: Context,
        conversation: GeminiHelpChatModels.ChatConversation,
        messages: List<GeminiHelpChatModels.ChatMessage>
    ): Boolean {
        val app = context.applicationContext
        val target = resolveHistoryTarget(app) ?: return false
        if (!target.first.contains("127.0.0.1") && !HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) {
            if (!target.first.startsWith("http://192.168.") && !target.first.startsWith("http://10.") && !target.first.startsWith("http://100.")) return false
        }

        val payload = JSONObject().apply {
            put("action", "UPSERT_CONVERSATION")
            put("conversation_id", conversation.conversationId)
            put("user_id", conversation.userId)
            put("title", conversation.title)
            put("screen_context", conversation.screenContext.wireKey)
            put("evidence_submission_id", conversation.evidenceSubmissionId)
            put("updated_at_ms", conversation.updatedAtMs)
            put("messages", JSONArray().apply {
                messages.filter { it.sendingState == GeminiHelpChatModels.SendingState.SENT }.takeLast(50).forEach { m ->
                    put(JSONObject().apply {
                        put("message_id", m.messageId)
                        put("role", m.role.wireValue)
                        put("content", m.content)
                        put("created_at_ms", m.createdAtMs)
                        if (m.responseAtMs != null) put("response_at_ms", m.responseAtMs)
                        put("provider", m.provider)
                        put("model", m.model)
                        put("request_id", m.requestId)
                        put("context_references", JSONArray(m.contextReferences))
                    })
                }
            })
        }

        val transport = transportOverride ?: DefaultHttpChatTransport
        val resp = transport.syncHistory(app, target.first, target.second, payload) ?: return false
        val ok = resp.optBoolean("success", true)
        if (ok) {
            // Pull any server-side messages added from another synced surface if returned
            val serverMsgs = resp.optJSONArray("messages")
            val store = GeminiHelpChatStore.getInstance(app)
            if (serverMsgs != null) {
                for (i in 0 until serverMsgs.length()) {
                    val row = serverMsgs.optJSONObject(i) ?: continue
                    val id = row.optString("message_id")
                    val content = row.optString("content")
                    if (id.isNotBlank() && content.isNotBlank()) {
                        store.upsertSyncedMessage(
                            GeminiHelpChatModels.ChatMessage(
                                messageId = id,
                                conversationId = conversation.conversationId,
                                userId = conversation.userId,
                                role = GeminiHelpChatModels.MessageRole.fromWire(row.optString("role")),
                                content = GeminiHelpChatStore.sanitizeAssistantOutput(content),
                                createdAtMs = row.optLong("created_at_ms", System.currentTimeMillis()),
                                responseAtMs = row.optLong("response_at_ms", 0L).takeIf { it > 0L },
                                sendingState = GeminiHelpChatModels.SendingState.SENT,
                                provider = row.optString("provider"),
                                model = row.optString("model"),
                                requestId = row.optString("request_id"),
                                syncStatus = "SYNCED"
                            )
                        )
                    }
                }
            }
            store.markConversationSynced(conversation.userId, conversation.conversationId)
        }
        return ok
    }

    fun pullHistoryAsync(
        context: Context,
        userId: String,
        onFinished: (Boolean) -> Unit = {}
    ) {
        val app = context.applicationContext
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "gemini_pull_hist_${userId}_${taskSeq.incrementAndGet()}",
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            val ok = pullHistoryBlocking(app, userId)
            onFinished(ok)
        }
    }

    fun pullHistoryBlocking(context: Context, userId: String): Boolean {
        val app = context.applicationContext
        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) return false
        val target = resolveHistoryTarget(app) ?: return false

        val payload = JSONObject().apply {
            put("action", "LIST_CONVERSATIONS")
            put("user_id", userId)
            put("limit", 40)
        }

        val transport = transportOverride ?: DefaultHttpChatTransport
        val resp = transport.syncHistory(app, target.first, target.second, payload) ?: return false
        if (!resp.optBoolean("success", true)) return false

        val store = GeminiHelpChatStore.getInstance(app)
        val convArr = resp.optJSONArray("conversations")
        if (convArr != null) {
            for (i in 0 until convArr.length()) {
                val c = convArr.optJSONObject(i) ?: continue
                val convId = c.optString("conversation_id")
                val owner = c.optString("user_id").ifBlank { userId }
                if (convId.isBlank() || owner != userId) continue
                val conv = GeminiHelpChatModels.ChatConversation(
                    conversationId = convId,
                    userId = owner,
                    title = c.optString("title").ifBlank { "StrictRecords Help" },
                    screenContext = GeminiHelpChatModels.ScreenContext.fromWireKey(c.optString("screen_context")),
                    evidenceSubmissionId = c.optString("evidence_submission_id"),
                    createdAtMs = c.optLong("created_at_ms", System.currentTimeMillis()),
                    updatedAtMs = c.optLong("updated_at_ms", System.currentTimeMillis()),
                    unsentDraft = "",
                    syncStatus = "SYNCED"
                )
                store.upsertSyncedConversation(conv)

                val msgArr = c.optJSONArray("messages")
                if (msgArr != null) {
                    for (j in 0 until msgArr.length()) {
                        val row = msgArr.optJSONObject(j) ?: continue
                        val mId = row.optString("message_id")
                        val content = row.optString("content")
                        if (mId.isNotBlank() && content.isNotBlank()) {
                            store.upsertSyncedMessage(
                                GeminiHelpChatModels.ChatMessage(
                                    messageId = mId,
                                    conversationId = convId,
                                    userId = owner,
                                    role = GeminiHelpChatModels.MessageRole.fromWire(row.optString("role")),
                                    content = GeminiHelpChatStore.sanitizeAssistantOutput(content),
                                    createdAtMs = row.optLong("created_at_ms", System.currentTimeMillis()),
                                    responseAtMs = row.optLong("response_at_ms", 0L).takeIf { it > 0L },
                                    sendingState = GeminiHelpChatModels.SendingState.SENT,
                                    provider = row.optString("provider"),
                                    model = row.optString("model"),
                                    requestId = row.optString("request_id"),
                                    seqOrder = row.optInt("seq_order", j + 1),
                                    syncStatus = "SYNCED"
                                )
                            )
                        }
                    }
                }
            }
        }
        return true
    }

    fun deleteConversationRemoteAsync(
        context: Context,
        userId: String,
        conversationId: String,
        onFinished: (Boolean) -> Unit = {}
    ) {
        val app = context.applicationContext
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "gemini_del_conv_${conversationId}_${taskSeq.incrementAndGet()}",
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            val ok = deleteConversationRemoteBlocking(app, userId, conversationId)
            onFinished(ok)
        }
    }

    fun deleteConversationRemoteBlocking(
        context: Context,
        userId: String,
        conversationId: String
    ): Boolean {
        val app = context.applicationContext
        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)) return false
        val target = resolveHistoryTarget(app) ?: return false

        val payload = JSONObject().apply {
            put("action", "DELETE_CONVERSATION")
            put("user_id", userId)
            put("conversation_id", conversationId)
        }
        val transport = transportOverride ?: DefaultHttpChatTransport
        val resp = transport.syncHistory(app, target.first, target.second, payload) ?: return false
        return resp.optBoolean("success", true)
    }

    internal fun buildChatPayload(
        context: Context,
        conversation: GeminiHelpChatModels.ChatConversation,
        userMessage: GeminiHelpChatModels.ChatMessage,
        recentHistory: List<GeminiHelpChatModels.ChatMessage>,
        chatContext: GeminiHelpChatModels.ContextReferencePayload,
        imageConsent: GeminiHelpChatModels.EvidenceAttachmentConsent?
    ): JSONObject {
        val db = StrictRecordsLocalDb.getInstance(context)
        val nowMs = System.currentTimeMillis()
        val systemInstruction = """
            You are StrictRecords Assistant, a helpful, clear, rule-verified StrictRecords routine coach and live help assistant.
            RESPONSE STYLE:
            - Give direct, step-by-step, actionable answers using exact screen paths (e.g., Settings -> Wake-Up & Verification -> Face Registration).
            - Never dump raw JSON keys or vague boilerplate. Keep answers concise (2-4 sentences or short bullets) with a clear next step.
            AUTHORITATIVE STRICTRECORDS RULES:
            - Positive-Only Points: Every new point transaction is >= 0. Never mention or apply negative point penalties.
            - Wake-Up Verification: 07:00 AM - 11:00 AM inclusive (<= 9:00 AM: +15 pts, 9:01-10:00 AM: +10 pts, 10:01-11:00 AM: +5 pts, after 11:00 AM: 0 pts Closed).
            - Face Registration: Managed in Settings -> Wake-Up & Verification -> Face Registration (encrypted AES-256-GCM; Admin Portal controls preserved).
            - College Music Pass: 120 minutes/day shared across Spotify, YouTube Music, and configured music apps (playback-only, resets at 00:00 midnight).
            - Gym Mode: Weekly hearts reset Monday 00:00 local time.
            STRICT SAFEGUARDS:
            1. You CANNOT fabricate approvals, grant points, add Coins, bypass YouTube alternate-day/tampering rules, or override Strict Session, Family Mode, or Exam Protection.
            2. Every Gym Mode activation, Marketplace Coin purchase, YouTube reward claim, or temporary permission request must be validated by the authoritative StrictRecords backend and explicitly confirmed by the user before execution.
            3. Clearly distinguish the 7 evidence stages when explaining proofs:
               (1) Captured locally, (2) Uploaded to backend, (3) Awaiting AI validation, (4) AI validation completed, (5) Approved or rejected, (6) Points transaction created, (7) Points synchronized across devices.
            4. Ground all answers strictly in real balances, package prices, schedules, and request records.
        """.trimIndent()

        val historyJson = JSONArray().apply {
            recentHistory
                .filter { it.sendingState == GeminiHelpChatModels.SendingState.SENT && it.messageId != userMessage.messageId }
                .takeLast(10)
                .forEach { msg ->
                    put(JSONObject().apply {
                        put("role", msg.role.wireValue)
                        put("content", msg.content)
                        put("created_at_ms", msg.createdAtMs)
                    })
                }
        }

        val imageBase64 = GeminiHelpContextBuilder.readImageBase64WithConsent(imageConsent)
        return JSONObject().apply {
            put("conversation_id", conversation.conversationId)
            put("user_id", chatContext.userId)
            put("device_id", chatContext.deviceId.ifBlank { db.getStableDeviceId(context) })
            put("message_id", userMessage.messageId)
            put("request_id", userMessage.requestId)
            put("request_timestamp_ms", nowMs)
            put("message", userMessage.content)
            put("privileged_mode", true)
            put("stream", true)
            put("system_instruction", systemInstruction)
            put("context_references", JSONArray(chatContext.contextReferenceIds))
            put("context", chatContext.toBackendJson())
            put("history", historyJson)
            if (imageConsent != null && imageConsent.consentGranted && !imageBase64.isNullOrBlank()) {
                put("user_image_consent_granted", true)
                put("image_attachment", JSONObject().apply {
                    put("submission_id", imageConsent.submissionId)
                    put("file_name", imageConsent.fileName)
                    put("sha256_checksum", imageConsent.sha256Checksum)
                    put("mime_type", imageConsent.mimeType.ifBlank { "image/jpeg" })
                    put("image_base64", imageBase64)
                    put("consent_recorded_at_ms", imageConsent.consentRecordedAtMs)
                })
            } else {
                put("user_image_consent_granted", false)
            }
        }
    }

    private fun localProxyHeaders(context: Context, acceptSse: Boolean): Map<String, String> {
        val reg = StrictRecordsLocalDb.getInstance(context).getDeviceRegistration()
        val devId = reg?.optString("device_id").orEmpty()
        val devToken = reg?.optString("device_token").orEmpty()
        return buildMap {
            put("Content-Type", "application/json; charset=UTF-8")
            if (acceptSse) put("Accept", "text/event-stream, application/json")
            if (devId.isNotBlank()) put("X-Device-Id", devId)
            if (devToken.isNotBlank()) put("X-Device-Token", devToken)
        }
    }

    private fun resolveCandidateTargets(
        context: Context,
        suffixPath: String,
        acceptSse: Boolean
    ): List<Pair<String, Map<String, String>>> {
        val list = mutableListOf<Pair<String, Map<String, String>>>()
        val seen = linkedSetOf<String>()
        val db = StrictRecordsLocalDb.getInstance(context)
        val proxyHeaders = localProxyHeaders(context, acceptSse)

        fun addLocalBase(rawBase: String?) {
            val clean = rawBase.orEmpty().trim().trimEnd('/')
            if (clean.startsWith("http://") || clean.startsWith("https://")) {
                val full = "$clean$suffixPath"
                if (seen.add(full)) list.add(full to proxyHeaders)
            }
        }

        val custom = context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CHAT_ENDPOINT, "").orEmpty().trim()
        if (custom.startsWith("https://") || custom.startsWith("http://")) {
            val customUrl = if (custom.contains("/api/gemini-help/")) {
                custom.substringBefore("/api/gemini-help/") + suffixPath
            } else custom
            if (seen.add(customUrl)) list.add(customUrl to proxyHeaders)
        }

        addLocalBase("http://127.0.0.1:8765")
        addLocalBase(db.getDeviceRegistration()?.optString("server_endpoint", ""))
        addLocalBase(db.getConfigValue("server_endpoint", ""))
        if (android.os.Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
            android.os.Build.MODEL.contains("Emulator", ignoreCase = true) ||
            android.os.Build.MODEL.contains("sdk_gphone", ignoreCase = true)
        ) {
            addLocalBase("http://10.0.2.2:8765")
        }

        val baseEdge = EDGE_OPS_PATH
        val supabaseReady = HardwareDeviceVerifier.isNetworkOrWifiAvailable(context) &&
            SupabaseConfig.isConfigured(context) && SupabaseAuthManager.isSignedIn(context)
        if (supabaseReady) {
            val token = SupabaseAuthManager.ensureValidAccessToken(context)
            if (!token.isNullOrBlank()) {
                val baseUrl = SupabaseConfig.getSupabaseUrl(context)
                val edgePath = if (suffixPath == "/api/gemini-help/history") EDGE_HISTORY_PATH else baseEdge
                val headers = buildMap {
                    put("Authorization", "Bearer $token")
                    put("apikey", SupabaseConfig.getPublishableKey(context))
                    put("Content-Type", "application/json; charset=UTF-8")
                    if (acceptSse) put("Accept", "text/event-stream, application/json")
                }
                val edgeUrl = "$baseUrl$edgePath"
                if (seen.add(edgeUrl)) list.add(edgeUrl to headers)
            }
        }
        return list
    }

    data class EvidenceUploadResult(
        val success: Boolean,
        val uploadId: String = "",
        val evidenceId: String = "",
        val stage: String = "",
        val analysisStatus: String = "",
        val analysisSummary: String = "",
        val error: String = ""
    )

    private fun categoryForMessage(msg: String, screen: GeminiHelpChatModels.ScreenContext): String {
        val low = msg.lowercase()
        return when {
            "gym" in low || "workout" in low -> "GYM"
            "travel" in low || "flight" in low || "train" in low -> "TRAVEL"
            "movie" in low || "ticket" in low -> "MOVIE"
            "exam" in low -> "EXAM"
            "meal" in low || "food" in low -> "MEAL"
            screen == GeminiHelpChatModels.ScreenContext.GYM_MODE -> "GYM"
            else -> "GENERAL"
        }
    }

    fun probeSharedHttpHealthBlocking(context: Context): JSONObject? {
        val targets = resolveCandidateTargets(context, "/api/gemini-help/health", acceptSse = false)
            .filterNot { it.first.contains("/functions/v1/") }
        val fast = filterFastReachableLocalTargets(targets)
        for ((url, headers) in fast) {
            val res = ServiceHealthMatrixManager.httpGetJson(url, headers, timeoutMs = 4_500)
            if (res != null && res.optBoolean("success", false)) return res
        }
        return null
    }

    fun probeSupabaseHealthBlocking(context: Context): JSONObject? {
        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(context) ||
            !SupabaseConfig.isConfigured(context) || !SupabaseAuthManager.isSignedIn(context)
        ) return null
        val token = SupabaseAuthManager.ensureValidAccessToken(context) ?: return null
        val url = "${SupabaseConfig.getSupabaseUrl(context)}$EDGE_OPS_PATH"
        val headers = mapOf(
            "Authorization" to "Bearer $token",
            "apikey" to SupabaseConfig.getPublishableKey(context)
        )
        return ServiceHealthMatrixManager.httpGetJson(url, headers, timeoutMs = 3_000)
    }

    fun uploadAttachmentBlocking(
        context: Context,
        attachment: GeminiHelpChatModels.EvidenceAttachmentConsent,
        imageBase64: String,
        category: String,
        userMessage: String
    ): EvidenceUploadResult {
        val app = context.applicationContext
        val body = JSONObject().apply {
            put("operation", "evidence_upload")
            put("account_id", "user_lok")
            put("user_id", GeminiHelpContextBuilder.activeOwnerId(app))
            put("device_id", StrictRecordsLocalDb.getInstance(app).getStableDeviceId(app))
            put("category", category)
            put("file_name", attachment.fileName)
            put("mime_type", attachment.mimeType.ifBlank { "image/jpeg" })
            put("sha256_checksum", attachment.sha256Checksum)
            put("image_base64", imageBase64)
            put("user_message", userMessage)
            put("run_analysis", true)
        }
        val resp = postAssistantEndpoint(app, "/api/gemini-help/evidence/upload", body)
            ?: return EvidenceUploadResult(success = false, error = "Evidence upload endpoint unreachable.")
        val ok = resp.optBoolean("success", false)
        val analysis = resp.optJSONObject("analysis")
        val summary = analysis?.optString("summary").orEmpty()
            .ifBlank { analysis?.optString("reason").orEmpty() }
            .ifBlank { resp.optString("error").orEmpty() }
        return EvidenceUploadResult(
            success = ok,
            uploadId = resp.optString("upload_id"),
            evidenceId = resp.optString("evidence_id"),
            stage = resp.optString("stage"),
            analysisStatus = resp.optString("analysis_status"),
            analysisSummary = summary,
            error = resp.optString("error")
        )
    }

    fun replayPendingOfflineRequestsAsync(context: Context, onReplayed: (Int) -> Unit = {}) {
        val app = context.applicationContext
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "gemini_replay_offline_${taskSeq.incrementAndGet()}",
            ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
        ) {
            val pending = GeminiAssistantEngine.listPendingSyncRequests(app)
            if (pending.isEmpty()) {
                onReplayed(0)
                return@executeNetworkOrUpload
            }
            var syncedCount = 0
            for (req in pending) {
                val actionType = when (req.intentCategory) {
                    GeminiHelpChatModels.IntentCategory.GYM_MODE_REQUEST -> "ACTIVATE_GYM_MODE"
                    GeminiHelpChatModels.IntentCategory.BATH_TIMING_CHANGE_REQUEST -> "BATH_SCHEDULE_CHANGE"
                    GeminiHelpChatModels.IntentCategory.DAILY_SCHEDULE_CHANGE_REQUEST -> "DAILY_SCHEDULE_CHANGE"
                    GeminiHelpChatModels.IntentCategory.TRAVEL_SLOT_CHANGE_REQUEST -> "TRAVEL_SLOT_CHANGE"
                    GeminiHelpChatModels.IntentCategory.EXAM_BOOKING_REQUEST -> "EXAM_BOOK"
                    GeminiHelpChatModels.IntentCategory.TRAVEL_BOOKING_REQUEST -> "TRAVEL_BOOK"
                    GeminiHelpChatModels.IntentCategory.MOVIE_BOOKING_REQUEST -> "MOVIE_BOOK"
                    GeminiHelpChatModels.IntentCategory.PROOF_VALIDATION_AND_CLAIM_REQUEST -> "PROOF_VALIDATE_AND_CLAIM"
                    else -> req.actionType
                }
                val body = JSONObject().apply {
                    put("operation", if (actionType == "ACTIVATE_GYM_MODE") "activate_gym_mode" else "action_execute")
                    put("confirmed", true)
                    put("request_id", req.requestId)
                    put("action_type", actionType)
                    put("user_id", req.userId)
                    put("account_id", "user_lok")
                    put("idempotency_key", req.idempotencyKey.ifBlank { "replay_${req.requestId}" })
                    put("action_payload", JSONObject().apply {
                        put("message", req.explanation)
                        if (req.requestedTarget.isNotBlank()) put("target", req.requestedTarget)
                        if (req.requestedDurationMinutes != null) put("duration_minutes", req.requestedDurationMinutes)
                    })
                }
                val resp = postAssistantEndpoint(app, "/api/gemini-help/action/execute", body) ?: continue
                if (resp.optBoolean("success", false) || resp.has("approval_status")) {
                    val newStatus = GeminiHelpChatModels.ActionStatus.fromWire(resp.optString("approval_status", "REQUEST_SUBMITTED"))
                    GeminiAssistantEngine.upsertRequestRecord(
                        app,
                        req.copy(
                            approvalStatus = newStatus,
                            policyResult = resp.optString("policy_result").ifBlank { newStatus.wireKey },
                            decisionReason = resp.optString("reply").ifBlank { req.decisionReason },
                            transactionId = resp.optString("transaction_id").ifBlank { req.transactionId },
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                    syncedCount++
                }
            }
            onReplayed(syncedCount)
        }
    }

    private fun resolveChatTarget(context: Context): Pair<String, Map<String, String>>? {
        val proxy = resolveProxyEndpoint(context, "/api/gemini-help/chat")
        if (proxy.isNotBlank()) {
            return proxy to localProxyHeaders(context, acceptSse = true)
        }
        if (SupabaseConfig.isConfigured(context) && SupabaseAuthManager.isSignedIn(context)) {
            val token = SupabaseAuthManager.ensureValidAccessToken(context)
            if (!token.isNullOrBlank()) {
                val baseUrl = SupabaseConfig.getSupabaseUrl(context)
                val headers = mapOf(
                    "Authorization" to "Bearer $token",
                    "apikey" to SupabaseConfig.getPublishableKey(context),
                    "Content-Type" to "application/json; charset=UTF-8",
                    "Accept" to "text/event-stream, application/json"
                )
                return "$baseUrl$EDGE_CHAT_PATH" to headers
            }
        }
        return null
    }

    private fun resolveHistoryTarget(context: Context): Pair<String, Map<String, String>>? {
        val proxy = resolveProxyEndpoint(context, "/api/gemini-help/history")
        if (proxy.isNotBlank()) {
            return proxy to localProxyHeaders(context, acceptSse = false)
        }
        if (SupabaseConfig.isConfigured(context) && SupabaseAuthManager.isSignedIn(context)) {
            val token = SupabaseAuthManager.ensureValidAccessToken(context)
            if (!token.isNullOrBlank()) {
                val baseUrl = SupabaseConfig.getSupabaseUrl(context)
                val headers = mapOf(
                    "Authorization" to "Bearer $token",
                    "apikey" to SupabaseConfig.getPublishableKey(context),
                    "Content-Type" to "application/json; charset=UTF-8"
                )
                return "$baseUrl$EDGE_HISTORY_PATH" to headers
            }
        }
        return null
    }

    private fun resolveProxyEndpoint(context: Context, suffixPath: String): String {
        val custom = context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CHAT_ENDPOINT, "").orEmpty().trim()
        if (custom.startsWith("https://") || custom.startsWith("http://")) {
            return if (custom.contains("/api/gemini-help/")) {
                custom.substringBefore("/api/gemini-help/") + suffixPath
            } else custom
        }
        val db = StrictRecordsLocalDb.getInstance(context)
        val ep = db.getDeviceRegistration()?.optString("server_endpoint", "").orEmpty().trimEnd('/')
        if (ep.isNotBlank()) return "$ep$suffixPath"
        val cfgEp = db.getConfigValue("server_endpoint", "").trim().trimEnd('/')
        if (cfgEp.isNotBlank()) return "$cfgEp$suffixPath"
        return ""
    }

    private object DefaultHttpChatTransport : ChatTransport {
        override fun sendMessage(
            context: Context,
            endpointUrl: String,
            headers: Map<String, String>,
            payload: JSONObject,
            cancelled: AtomicBoolean,
            onStreamDelta: (String) -> Unit
        ): TransportOutcome {
            var conn: HttpURLConnection? = null
            return try {
                conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5_000
                    readTimeout = 75_000
                    instanceFollowRedirects = false
                    doOutput = true
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                    it.write(payload.toString())
                }
                val code = conn.responseCode
                if (code == 401 || code == 403) {
                    return TransportOutcome.AuthError("Session expired or unauthorized ($code). Please sign in again.")
                }
                if (code !in 200..299) {
                    val errText = runCatching {
                        conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    }.getOrDefault("")
                    val parsedErr = runCatching { JSONObject(errText).optString("error") }.getOrDefault("")
                    val reason = parsedErr.ifBlank { "Gemini Live Help is temporarily unavailable (HTTP $code)." }
                    return TransportOutcome.ProviderUnavailable(reason, httpStatus = code)
                }

                val contentType = conn.contentType.orEmpty().lowercase()
                if (contentType.contains("text/event-stream")) {
                    return readSseResponse(conn, cancelled, onStreamDelta)
                }

                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                if (text.isBlank()) {
                    return TransportOutcome.ProviderUnavailable("Gemini provider returned an empty response.", 502)
                }
                parseJsonReply(JSONObject(text))
            } catch (_: SocketTimeoutException) {
                TransportOutcome.NetworkError("Request timed out while waiting for Gemini. Your message is saved — tap Retry.")
            } catch (_: UnknownHostException) {
                TransportOutcome.NetworkError("Unable to reach Gemini backend. Check your connection and tap Retry.")
            } catch (e: Exception) {
                if (cancelled.get()) {
                    TransportOutcome.NetworkError("Request cancelled.")
                } else {
                    Log.w(TAG, "Chat transport exception: ${e.message}")
                    TransportOutcome.NetworkError("Connection interrupted. Your message is preserved — tap Retry.")
                }
            } finally {
                conn?.disconnect()
            }
        }

        private fun readSseResponse(
            conn: HttpURLConnection,
            cancelled: AtomicBoolean,
            onStreamDelta: (String) -> Unit
        ): TransportOutcome {
            val acc = StringBuilder()
            var provider = "gemini"
            var model = ""
            var convId = ""
            var usage: GeminiHelpChatModels.TokenUsage? = null
            var respTs = System.currentTimeMillis()

            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    if (cancelled.get()) {
                        return TransportOutcome.NetworkError("Request cancelled.")
                    }
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val data = trimmed.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val obj = runCatching { JSONObject(data) }.getOrNull() ?: continue
                    val err = obj.optString("error")
                    if (err.isNotBlank()) {
                        return TransportOutcome.ProviderUnavailable(err, 503)
                    }
                    val chunk = obj.optString("delta")
                        .ifBlank { obj.optString("text") }
                        .ifBlank { obj.optString("reply") }
                    if (chunk.isNotEmpty()) {
                        acc.append(chunk)
                        onStreamDelta(acc.toString())
                    }
                    obj.optString("provider").takeIf { it.isNotBlank() }?.let { provider = it }
                    obj.optString("model").takeIf { it.isNotBlank() }?.let { model = it }
                    obj.optString("conversation_id").takeIf { it.isNotBlank() }?.let { convId = it }
                    val ts = obj.optLong("response_timestamp_ms", 0L)
                    if (ts > 0L) respTs = ts
                    obj.optJSONObject("token_usage")?.let { u ->
                        usage = GeminiHelpChatModels.TokenUsage(
                            promptTokens = u.optInt("prompt_tokens", 0),
                            completionTokens = u.optInt("completion_tokens", 0),
                            totalTokens = u.optInt("total_tokens", 0)
                        )
                    }
                }
            }

            val finalText = acc.toString().trim()
            if (finalText.isBlank()) {
                return TransportOutcome.ProviderUnavailable("Gemini stream ended without content.", 502)
            }
            return TransportOutcome.Success(
                replyText = finalText,
                provider = provider,
                model = model,
                responseTimestampMs = respTs,
                tokenUsage = usage,
                conversationId = convId
            )
        }

        private fun parseJsonReply(json: JSONObject): TransportOutcome {
            val err = json.optString("error")
            if (err.isNotBlank()) {
                val hint = json.optString("recovery_hint")
                val combined = if (hint.isNotBlank()) "$err\nRecovery: $hint" else err
                return TransportOutcome.ProviderUnavailable(combined, json.optInt("status", 503))
            }
            val reply = json.optString("reply")
                .ifBlank { json.optString("answer") }
                .ifBlank { json.optString("message") }
                .ifBlank { json.optString("text") }
            if (reply.isBlank()) {
                return TransportOutcome.ProviderUnavailable("Gemini returned an empty answer.", 502)
            }
            val usageObj = json.optJSONObject("token_usage")
            val usage = usageObj?.let {
                GeminiHelpChatModels.TokenUsage(
                    promptTokens = it.optInt("prompt_tokens", 0),
                    completionTokens = it.optInt("completion_tokens", 0),
                    totalTokens = it.optInt("total_tokens", 0)
                )
            }
            val parsedCard = GeminiHelpChatModels.ActionCardModel.fromJson(json.optJSONObject("action_card"))
            return TransportOutcome.Success(
                replyText = reply,
                provider = json.optString("provider", "gemini"),
                model = json.optString("model"),
                responseTimestampMs = json.optLong("response_timestamp_ms", System.currentTimeMillis()),
                tokenUsage = usage,
                conversationId = json.optString("conversation_id"),
                requestId = json.optString("request_id"),
                intentCategory = GeminiHelpChatModels.IntentCategory.fromWire(json.optString("intent_category")),
                approvalStatus = GeminiHelpChatModels.ActionStatus.fromWire(json.optString("approval_status")),
                actionCard = parsedCard
            )
        }

        override fun syncHistory(
            context: Context,
            endpointUrl: String,
            headers: Map<String, String>,
            payload: JSONObject
        ): JSONObject? {
            var conn: HttpURLConnection? = null
            return try {
                conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 12_000
                    instanceFollowRedirects = false
                    doOutput = true
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                    it.write(payload.toString())
                }
                if (conn.responseCode !in 200..299) return null
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                if (body.isBlank()) JSONObject().put("success", true) else JSONObject(body)
            } catch (_: Exception) {
                null
            } finally {
                conn?.disconnect()
            }
        }
    }

    // ── Interactive Permission, Marketplace Purchase & Request History RPCs ──

    interface ActionTransport {
        fun postJson(url: String, headers: Map<String, String>, payload: JSONObject): JSONObject?
    }

    @Volatile
    internal var actionTransportOverride: ActionTransport? = null

    internal fun postAssistantEndpointPublic(
        context: Context,
        suffixPath: String,
        payload: JSONObject
    ): JSONObject? = postAssistantEndpoint(context, suffixPath, payload)

    private fun postAssistantEndpoint(
        context: Context,
        suffixPath: String,
        payload: JSONObject
    ): JSONObject? {
        val allTargets = resolveCandidateTargets(context, suffixPath, acceptSse = false)
        val httpTargets = filterFastReachableLocalTargets(allTargets.filterNot { it.first.contains("/functions/v1/") })
        val supaTargets = allTargets.filter { it.first.contains("/functions/v1/") }
        val targets = httpTargets + supaTargets

        val customTransport = actionTransportOverride
        if (customTransport != null) {
            val first = targets.firstOrNull()
                ?: ("http://127.0.0.1:8765$suffixPath" to localProxyHeaders(context, false))
            return customTransport.postJson(first.first, first.second, payload)
        }
        for ((url, headers) in targets) {
            val outgoingPayload = if (url.contains("/functions/v1/")) {
                JSONObject(payload.toString()).apply {
                    if (!has("operation")) {
                        val op = when {
                            suffixPath.endsWith("/evidence/upload") -> "evidence_upload"
                            suffixPath.endsWith("/windows/sync") -> "windows_sync"
                            optString("action_type").equals("ACTIVATE_GYM_MODE", ignoreCase = true) -> "activate_gym_mode"
                            else -> suffixPath.substringAfterLast('/')
                        }
                        put("operation", op)
                    }
                }
            } else payload
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4_000
                    readTimeout = 20_000
                    instanceFollowRedirects = false
                    doOutput = true
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(outgoingPayload.toString()) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (body.isNotBlank()) return JSONObject(body)
                if (code in 200..299) return JSONObject().put("success", true)
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    fun executeConfirmedActionAsync(
        context: Context,
        userId: String,
        requestId: String,
        actionType: String,
        actionPayload: JSONObject,
        idempotencyKey: String,
        chatContext: GeminiHelpChatModels.ContextReferencePayload,
        onComplete: (Boolean, String, JSONObject?) -> Unit
    ) {
        val app = context.applicationContext
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "gemini_exec_action_${requestId}_${taskSeq.incrementAndGet()}",
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            val outgoingActionPayload = JSONObject(actionPayload.toString())
            val localPath = outgoingActionPayload.optString("local_file_path").trim()
            if (localPath.isNotBlank() && outgoingActionPayload.optString("evidence_id").isBlank()) {
                val tempConsent = GeminiHelpChatModels.EvidenceAttachmentConsent(
                    submissionId = requestId,
                    fileName = outgoingActionPayload.optString("file_name", "chat_proof.jpg"),
                    sha256Checksum = outgoingActionPayload.optString("sha256_checksum"),
                    localFilePath = localPath,
                    consentGranted = true,
                    mimeType = outgoingActionPayload.optString("mime_type", "image/jpeg")
                )
                val b64 = GeminiHelpContextBuilder.readImageBase64WithConsent(tempConsent)
                if (!b64.isNullOrBlank()) {
                    val cat = outgoingActionPayload.optString("category")
                        .ifBlank { categoryForMessage(outgoingActionPayload.optString("message"), chatContext.screenContext) }
                    val upRes = uploadAttachmentBlocking(
                        app,
                        tempConsent,
                        b64,
                        cat,
                        outgoingActionPayload.optString("message")
                    )
                    if (!upRes.success || upRes.evidenceId.isBlank()) {
                        onComplete(
                            false,
                            upRes.error.ifBlank { "Shared StrictRecords backend is unreachable — proof stays saved offline until connection returns." },
                            null
                        )
                        return@executeNetworkOrUpload
                    }
                    outgoingActionPayload.put("evidence_id", upRes.evidenceId)
                    outgoingActionPayload.put("upload_id", upRes.uploadId)
                }
            }
            val body = JSONObject().apply {
                put("confirmed", true)
                put("request_id", requestId)
                put("action_type", actionType)
                put("user_id", userId)
                put("account_id", "user_lok")
                put("device_id", chatContext.deviceId)
                put("session_id", AndroidStrictMonitoringService.currentSessionId)
                put("idempotency_key", idempotencyKey)
                put("action_payload", outgoingActionPayload)
                put("context", chatContext.toBackendJson())
            }
            val resp = postAssistantEndpoint(app, "/api/gemini-help/action/execute", body)
            if (resp == null) {
                onComplete(false, "Saved locally — waiting for StrictRecords backend. Retry uses the same request ID without duplicating.", null)
                return@executeNetworkOrUpload
            }
            GeminiHelpChatModels.AssistantRequestRecord.fromJson(resp.optJSONObject("request"))?.let {
                GeminiAssistantEngine.upsertRequestRecord(app, it)
            }
            if (resp.optBoolean("success", false)) {
                CoinsMarketplaceManager.fetchOverviewAsync(app) { }
            }
            val ok = resp.optBoolean("success", false)
            val msg = resp.optString("reply")
                .ifBlank { resp.optString("error") }
                .ifBlank { if (ok) "Completed." else "Action rejected by policy." }
            onComplete(ok, msg, resp)
        }
    }

    fun cancelActionAsync(
        context: Context,
        requestId: String,
        onComplete: (Boolean, String) -> Unit
    ) {
        val app = context.applicationContext
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "gemini_cancel_action_${requestId}_${taskSeq.incrementAndGet()}",
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            val resp = postAssistantEndpoint(
                app,
                "/api/gemini-help/action/cancel",
                JSONObject().put("request_id", requestId)
            )
            val ok = resp?.optBoolean("success", true) ?: true
            val msg = resp?.optString("reply")?.ifBlank { "Request cancelled." } ?: "Request cancelled."
            onComplete(ok, msg)
        }
    }

    fun pullRequestsAsync(
        context: Context,
        onComplete: (Boolean, List<GeminiHelpChatModels.AssistantRequestRecord>) -> Unit
    ) {
        val app = context.applicationContext
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "gemini_pull_reqs_${taskSeq.incrementAndGet()}",
            ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
        ) {
            val resp = postAssistantEndpoint(
                app,
                "/api/gemini-help/requests",
                JSONObject().put("account_id", "user_lok").put("limit", 50)
            )
            if (resp == null || !resp.optBoolean("success", false)) {
                onComplete(false, GeminiAssistantEngine.listCachedRequests(app))
                return@executeNetworkOrUpload
            }
            val arr = resp.optJSONArray("requests") ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    GeminiHelpChatModels.AssistantRequestRecord.fromJson(arr.optJSONObject(i))?.let { add(it) }
                }
            }
            GeminiAssistantEngine.replaceSyncedRequests(app, list)
            onComplete(true, GeminiAssistantEngine.listCachedRequests(app))
        }
    }

    fun decidePermissionRequestAsync(
        context: Context,
        requestId: String,
        decision: String,
        adminPin: String,
        reason: String,
        onComplete: (Boolean, String) -> Unit
    ) {
        val app = context.applicationContext
        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "gemini_decide_req_${requestId}_${taskSeq.incrementAndGet()}",
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            val resp = postAssistantEndpoint(
                app,
                "/api/gemini-help/requests/decide",
                JSONObject().apply {
                    put("request_id", requestId)
                    put("decision", decision)
                    put("admin_pin", adminPin)
                    put("reason", reason)
                }
            )
            if (resp == null) {
                onComplete(false, "Backend unreachable. Connect to Windows PC server.")
                return@executeNetworkOrUpload
            }
            GeminiHelpChatModels.AssistantRequestRecord.fromJson(resp.optJSONObject("request"))?.let {
                GeminiAssistantEngine.upsertRequestRecord(app, it)
            }
            val ok = resp.optBoolean("success", false)
            val msg = if (ok) "Request updated: $decision" else resp.optString("error", "Decision failed")
            onComplete(ok, msg)
        }
    }
}
