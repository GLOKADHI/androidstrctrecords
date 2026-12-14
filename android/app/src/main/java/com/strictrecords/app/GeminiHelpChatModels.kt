@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Domain models for the StrictRecords Gemini AI Interactive Assistant & Live Help Chat.
 *
 * Initiates rule-checked permission, Gym Mode, Music, YouTube, Instagram, and Coins Marketplace
 * requests with explicit confirmation and authoritative backend execution. Never bypasses points,
 * Coins, schedules, tampering penalties, or Strict Session enforcement locally.
 */
object GeminiHelpChatModels {

    enum class IntentCategory(val wireKey: String) {
        GYM_MODE_REQUEST("GYM_MODE_REQUEST"),
        MUSIC_PLAYBACK_REQUEST("MUSIC_PLAYBACK_REQUEST"),
        INSTAGRAM_UNLOCK_REQUEST("INSTAGRAM_UNLOCK_REQUEST"),
        YOUTUBE_UNLOCK_REQUEST("YOUTUBE_UNLOCK_REQUEST"),
        MARKETPLACE_PACKAGE_PURCHASE("MARKETPLACE_PACKAGE_PURCHASE"),
        TEMPORARY_PERMISSION_REQUEST("TEMPORARY_PERMISSION_REQUEST"),
        EXAM_BOOKING_REQUEST("EXAM_BOOKING_REQUEST"),
        TRAVEL_BOOKING_REQUEST("TRAVEL_BOOKING_REQUEST"),
        MOVIE_BOOKING_REQUEST("MOVIE_BOOKING_REQUEST"),
        BATH_TIMING_CHANGE_REQUEST("BATH_TIMING_CHANGE_REQUEST"),
        DAILY_SCHEDULE_CHANGE_REQUEST("DAILY_SCHEDULE_CHANGE_REQUEST"),
        TRAVEL_SLOT_CHANGE_REQUEST("TRAVEL_SLOT_CHANGE_REQUEST"),
        SCHEDULE_QUERY_REQUEST("SCHEDULE_QUERY_REQUEST"),
        PROOF_VALIDATION_AND_CLAIM_REQUEST("PROOF_VALIDATION_AND_CLAIM_REQUEST"),
        UNLOCK_STATUS_QUERY("UNLOCK_STATUS_QUERY"),
        ELIGIBILITY_QUERY("ELIGIBILITY_QUERY"),
        POINTS_AND_COINS_QUERY("POINTS_AND_COINS_QUERY"),
        GENERAL_HELP("GENERAL_HELP");

        companion object {
            fun fromWire(raw: String?): IntentCategory {
                val clean = raw?.trim()?.uppercase().orEmpty()
                return entries.firstOrNull { it.wireKey == clean } ?: GENERAL_HELP
            }
        }
    }

    enum class ActionStatus(val wireKey: String, val displayLabel: String) {
        PREVIEW("PREVIEW", "Ready to Confirm"),
        AWAITING_CONFIRMATION("AWAITING_CONFIRMATION", "Confirm Action"),
        REQUEST_SUBMITTED("REQUEST_SUBMITTED", "Request submitted"),
        AWAITING_APPROVAL("AWAITING_APPROVAL", "Awaiting approval"),
        PENDING_VALIDATION("PENDING_VALIDATION", "Pending validation"),
        PENDING_SYNC("PENDING_SYNC", "Pending Sync"),
        PENDING_REVIEW("PENDING_REVIEW", "Pending review"),
        NEEDS_REVIEW("NEEDS_REVIEW", "Needs review"),
        NEEDS_INFO("NEEDS_INFO", "More info needed"),
        APPROVED("APPROVED", "Approved"),
        DENIED("DENIED", "Denied"),
        REJECTED("REJECTED", "Rejected"),
        EXPIRED("EXPIRED", "Expired"),
        ACTIVATED("ACTIVATED", "Activated"),
        PURCHASE_SUCCESSFUL("PURCHASE_SUCCESSFUL", "Purchase successful"),
        PURCHASE_FAILED("PURCHASE_FAILED", "Purchase failed"),
        CANCELLED("CANCELLED", "Cancelled"),
        BACKEND_UNAVAILABLE("BACKEND_UNAVAILABLE", "Backend Unavailable"),
        NEEDS_CLARIFICATION("NEEDS_CLARIFICATION", "Clarify"),
        INFO_ONLY("INFO_ONLY", "Info");

        companion object {
            fun fromWire(raw: String?): ActionStatus {
                val clean = raw?.trim()?.uppercase().orEmpty()
                return entries.firstOrNull { it.wireKey == clean } ?: INFO_ONLY
            }
        }
    }

    enum class ProofPipelineStage(val wireKey: String, val displayLabel: String) {
        NONE("NONE", ""),
        ATTACHMENT_SELECTED("ATTACHMENT_SELECTED", "Attachment selected"),
        IMAGE_RECEIVED("IMAGE_RECEIVED", "Image received"),
        UPLOADING("UPLOADING", "Uploading…"),
        UPLOADED("UPLOADED", "Uploaded"),
        ANALYSIS_RUNNING("ANALYSIS_RUNNING", "Analysis running…"),
        ANALYSIS_COMPLETED("ANALYSIS_COMPLETED", "Analysis completed"),
        VALIDATION_APPROVED("VALIDATION_APPROVED", "Validation approved"),
        VALIDATION_REJECTED("VALIDATION_REJECTED", "Validation rejected"),
        VALIDATION_NEEDS_REVIEW("VALIDATION_NEEDS_REVIEW", "Needs review"),
        ACTION_EXECUTED("ACTION_EXECUTED", "Action executed"),
        ACTION_PENDING("ACTION_PENDING", "Action pending"),
        ACTION_FAILED("ACTION_FAILED", "Action failed");

        companion object {
            fun fromWire(raw: String?): ProofPipelineStage {
                val clean = raw?.trim()?.uppercase().orEmpty()
                return entries.firstOrNull { it.wireKey == clean } ?: NONE
            }
        }
    }

    data class ServiceComponentHealth(
        val key: String,
        val label: String,
        val status: String,
        val online: Boolean,
        val checkedAtMs: Long,
        val freshnessTtlMs: Long = 35_000L,
        val detail: String = ""
    ) {
        fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean =
            checkedAtMs > 0L && (nowMs - checkedAtMs) <= freshnessTtlMs
    }

    data class ServiceHealthSnapshot(
        val gemmaModel: ServiceComponentHealth,
        val sharedBackend: ServiceComponentHealth,
        val evidenceUpload: ServiceComponentHealth,
        val evidenceAnalysis: ServiceComponentHealth,
        val windowsExe: ServiceComponentHealth,
        val androidConnection: ServiceComponentHealth,
        val synchronization: ServiceComponentHealth,
        val checkedAtMs: Long = System.currentTimeMillis()
    ) {
        fun allComponents(): List<ServiceComponentHealth> = listOf(
            gemmaModel, sharedBackend, evidenceUpload, evidenceAnalysis,
            windowsExe, androidConnection, synchronization
        )
    }

    data class ActionMetricRow(
        val label: String,
        val value: String
    ) {
        fun toJson(): JSONObject = JSONObject().put("label", label).put("value", value)

        companion object {
            fun fromJson(obj: JSONObject?): ActionMetricRow? {
                if (obj == null) return null
                val l = obj.optString("label").trim()
                val v = obj.optString("value").trim()
                return if (l.isNotBlank()) ActionMetricRow(l, v) else null
            }
        }
    }

    data class ActionButtonSpec(
        val actionId: String,
        val actionType: String,
        val label: String,
        val style: String = "PRIMARY",
        val requiresConfirmation: Boolean = true,
        val confirmationText: String = "",
        val targetScreen: ScreenContext? = null,
        val payloadJson: String = "{}"
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("action_id", actionId)
            put("action_type", actionType)
            put("label", label)
            put("style", style)
            put("requires_confirmation", requiresConfirmation)
            put("confirmation_text", confirmationText)
            if (targetScreen != null) put("target_screen", targetScreen.wireKey)
            put("payload", runCatching { JSONObject(payloadJson) }.getOrDefault(JSONObject()))
        }

        companion object {
            fun fromJson(obj: JSONObject?): ActionButtonSpec? {
                if (obj == null) return null
                val id = obj.optString("action_id").ifBlank { return null }
                val type = obj.optString("action_type").ifBlank { "GENERAL" }
                val label = obj.optString("label").ifBlank { id }
                val screenRaw = obj.optString("target_screen").takeIf { it.isNotBlank() }
                return ActionButtonSpec(
                    actionId = id,
                    actionType = type,
                    label = label,
                    style = obj.optString("style", "PRIMARY"),
                    requiresConfirmation = obj.optBoolean("requires_confirmation", true),
                    confirmationText = obj.optString("confirmation_text"),
                    targetScreen = screenRaw?.let { ScreenContext.fromWireKey(it) },
                    payloadJson = obj.optJSONObject("payload")?.toString() ?: "{}"
                )
            }
        }
    }

    data class ActionCardModel(
        val cardType: String,
        val title: String,
        val target: String,
        val statusBadge: String,
        val approvalStatus: ActionStatus,
        val policyResult: String,
        val requestId: String,
        val transactionId: String = "",
        val rows: List<ActionMetricRow> = emptyList(),
        val actions: List<ActionButtonSpec> = emptyList(),
        val pendingConfirmationActionId: String? = null,
        val backendStatus: String = "",
        val windowsStatus: String = "",
        val evidenceStatus: String = "",
        val balanceTimestampMs: Long = 0L,
        val technicalDetailsJson: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("card_type", cardType)
            put("title", title)
            put("target", target)
            put("status_badge", statusBadge)
            put("approval_status", approvalStatus.wireKey)
            put("policy_result", policyResult)
            put("request_id", requestId)
            put("transaction_id", transactionId)
            put("backend_status", backendStatus)
            put("windows_status", windowsStatus)
            put("evidence_status", evidenceStatus)
            put("balance_timestamp_ms", balanceTimestampMs)
            put("technical_details_json", technicalDetailsJson)
            put("pending_confirmation_action_id", pendingConfirmationActionId.orEmpty())
            put("rows", JSONArray().apply { rows.forEach { put(it.toJson()) } })
            put("actions", JSONArray().apply { actions.forEach { put(it.toJson()) } })
        }

        companion object {
            fun fromJson(obj: JSONObject?): ActionCardModel? {
                if (obj == null) return null
                val title = obj.optString("title").trim()
                if (title.isBlank()) return null
                val rowsArr = obj.optJSONArray("rows") ?: JSONArray()
                val rows = buildList {
                    for (i in 0 until rowsArr.length()) {
                        ActionMetricRow.fromJson(rowsArr.optJSONObject(i))?.let { add(it) }
                    }
                }
                val actArr = obj.optJSONArray("actions") ?: JSONArray()
                val actions = buildList {
                    for (i in 0 until actArr.length()) {
                        ActionButtonSpec.fromJson(actArr.optJSONObject(i))?.let { add(it) }
                    }
                }
                return ActionCardModel(
                    cardType = obj.optString("card_type", "ACTION_CARD"),
                    title = title,
                    target = obj.optString("target"),
                    statusBadge = obj.optString("status_badge", "Info"),
                    approvalStatus = ActionStatus.fromWire(obj.optString("approval_status")),
                    policyResult = obj.optString("policy_result"),
                    requestId = obj.optString("request_id"),
                    transactionId = obj.optString("transaction_id"),
                    rows = rows,
                    actions = actions,
                    pendingConfirmationActionId = obj.optString("pending_confirmation_action_id").takeIf { it.isNotBlank() },
                    backendStatus = obj.optString("backend_status"),
                    windowsStatus = obj.optString("windows_status"),
                    evidenceStatus = obj.optString("evidence_status"),
                    balanceTimestampMs = obj.optLong("balance_timestamp_ms", 0L),
                    technicalDetailsJson = obj.optString("technical_details_json")
                )
            }
        }
    }

    data class AssistantRequestRecord(
        val requestId: String,
        val userId: String,
        val intentCategory: IntentCategory,
        val actionType: String,
        val requestedTarget: String,
        val requestedDurationMinutes: Int?,
        val packageId: String,
        val explanation: String,
        val policyResult: String,
        val approvalStatus: ActionStatus,
        val decisionReason: String,
        val idempotencyKey: String,
        val transactionId: String,
        val purchaseId: String,
        val createdAtMs: Long,
        val updatedAtMs: Long,
        val expiresAtMs: Long?
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("request_id", requestId)
            put("user_id", userId)
            put("intent_category", intentCategory.wireKey)
            put("action_type", actionType)
            put("requested_target", requestedTarget)
            if (requestedDurationMinutes != null) put("requested_duration_minutes", requestedDurationMinutes)
            put("package_id", packageId)
            put("explanation", explanation)
            put("policy_result", policyResult)
            put("approval_status", approvalStatus.wireKey)
            put("decision_reason", decisionReason)
            put("idempotency_key", idempotencyKey)
            put("transaction_id", transactionId)
            put("purchase_id", purchaseId)
            put("created_at_ms", createdAtMs)
            put("updated_at_ms", updatedAtMs)
            if (expiresAtMs != null) put("expires_at_ms", expiresAtMs)
        }

        companion object {
            fun fromJson(obj: JSONObject?): AssistantRequestRecord? {
                if (obj == null) return null
                val reqId = obj.optString("request_id").trim()
                if (reqId.isBlank()) return null
                val durVal = if (obj.has("requested_duration_minutes") && !obj.isNull("requested_duration_minutes")) {
                    obj.optInt("requested_duration_minutes", 0).takeIf { it > 0 }
                } else null
                val expVal = if (obj.has("expires_at_ms") && !obj.isNull("expires_at_ms")) {
                    obj.optLong("expires_at_ms", 0L).takeIf { it > 0L }
                } else null
                return AssistantRequestRecord(
                    requestId = reqId,
                    userId = obj.optString("user_id"),
                    intentCategory = IntentCategory.fromWire(obj.optString("intent_category")),
                    actionType = obj.optString("action_type"),
                    requestedTarget = obj.optString("requested_target"),
                    requestedDurationMinutes = durVal,
                    packageId = obj.optString("package_id"),
                    explanation = obj.optString("explanation"),
                    policyResult = obj.optString("policy_result"),
                    approvalStatus = ActionStatus.fromWire(obj.optString("approval_status")),
                    decisionReason = obj.optString("decision_reason"),
                    idempotencyKey = obj.optString("idempotency_key"),
                    transactionId = obj.optString("transaction_id"),
                    purchaseId = obj.optString("purchase_id"),
                    createdAtMs = obj.optLong("created_at_ms", System.currentTimeMillis()),
                    updatedAtMs = obj.optLong("updated_at_ms", System.currentTimeMillis()),
                    expiresAtMs = expVal
                )
            }
        }
    }

    enum class ScreenContext(
        val wireKey: String,
        val displayTitle: String,
        val subtitle: String
    ) {
        HOME("HOME", "Home Dashboard", "Daily score, check-in countdown & discipline summary"),
        SCHEDULE_TASKS("SCHEDULE_TASKS", "Schedule & Tasks", "Daily routine windows, commitments & pending tasks"),
        EVIDENCE_SUBMISSION("EVIDENCE_SUBMISSION", "Evidence Submission", "Proof upload, attachment readiness & submission window"),
        EVIDENCE_HISTORY("EVIDENCE_HISTORY", "Evidence History", "Submitted proofs, validation results & points ledger"),
        REWARDS("REWARDS", "Rewards & Coins", "Eligible points conversion, coins marketplace & app unlocks"),
        DIET_HEALTH("DIET_HEALTH", "Diet & Health", "Meals, hydration tracking, nutrition goals & health sync"),
        GYM_MODE("GYM_MODE", "Gym Mode", "Gym schedule, streak hearts, Mi Fitness & workout verification"),
        DEVICES("DEVICES", "Devices & Pairing", "Windows PC pairing, connection health & cloud sync"),
        SETTINGS("SETTINGS", "Settings & Profile", "Permissions, alarms, theme & diagnostics"),
        STRICT_SESSION("STRICT_SESSION", "Strict Session", "Focus session phases, lock rules & usage monitoring");

        companion object {
            fun fromWireKey(raw: String?): ScreenContext {
                val normalized = raw?.trim()?.uppercase().orEmpty()
                return entries.firstOrNull { it.wireKey == normalized } ?: HOME
            }
        }
    }

    enum class MessageRole(val wireValue: String) {
        USER("user"),
        ASSISTANT("assistant"),
        SYSTEM_NOTICE("system_notice");

        companion object {
            fun fromWire(raw: String?): MessageRole =
                entries.firstOrNull { it.wireValue == raw } ?: ASSISTANT
        }
    }

    enum class SendingState(val wireValue: String) {
        SENDING("SENDING"),
        STREAMING("STREAMING"),
        SENT("SENT"),
        FAILED("FAILED");

        companion object {
            fun fromWire(raw: String?): SendingState =
                entries.firstOrNull { it.wireValue == raw } ?: SENT
        }
    }

    enum class ConnectionState(val label: String) {
        CONNECTED("Online"),
        STREAMING("Connecting"),
        SIGN_IN_REQUIRED("Offline"),
        PROVIDER_UNAVAILABLE("Offline"),
        OFFLINE("Offline")
    }

    enum class QuickActionIcon {
        PROOF_STATUS,
        REJECTED_HELP,
        PENDING_EXPLAIN,
        POINTS_TRACE,
        WINDOWS_DEVICE,
        REWARDS_COINS,
        SCHEDULE_TASKS
    }

    data class QuickActionCardModel(
        val id: String,
        val iconType: QuickActionIcon,
        val title: String,
        val description: String,
        val promptText: String,
        val targetScreen: ScreenContext? = null,
        val preferredEvidenceFilter: String? = null
    )

    data class EvidenceStageStatus(
        val stageNumber: Int,
        val stageTitle: String,
        val completed: Boolean,
        val active: Boolean,
        val detail: String
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("stage_number", stageNumber)
            put("stage_title", stageTitle)
            put("completed", completed)
            put("active", active)
            put("detail", detail)
        }
    }

    data class EvidenceContextSummary(
        val submissionId: String,
        val activityId: String,
        val category: String,
        val taskType: String,
        val date: String,
        val rawState: String,
        val aiValidationStatus: String,
        val rejectionOrPendingReason: String,
        val aiProvider: String,
        val aiScore: Int?,
        val pointsAwarded: Int,
        val pointsTransactionStatus: String,
        val createdAt: String,
        val uploadProgressPercent: Int,
        val hasLocalImageFile: Boolean,
        val localImageFileName: String,
        val localImagePath: String,
        val sha256Checksum: String,
        val nextPermittedAction: String,
        val sevenStageBreakdown: List<EvidenceStageStatus>
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("submission_id", submissionId)
            put("activity_id", activityId)
            put("category", category)
            put("task_type", taskType)
            put("date", date)
            put("raw_state", rawState)
            put("ai_validation_status", aiValidationStatus)
            put("reason", rejectionOrPendingReason)
            put("ai_provider", aiProvider)
            if (aiScore != null) put("ai_score", aiScore)
            put("points_awarded", pointsAwarded)
            put("points_transaction_status", pointsTransactionStatus)
            put("created_at", createdAt)
            put("upload_progress_percent", uploadProgressPercent)
            put("has_local_image", hasLocalImageFile)
            put("image_file_name", localImageFileName)
            put("next_permitted_action", nextPermittedAction)
            put("stages", JSONArray().apply {
                sevenStageBreakdown.forEach { put(it.toJson()) }
            })
        }
    }

    data class EvidenceAttachmentConsent(
        val submissionId: String,
        val fileName: String,
        val sha256Checksum: String,
        val localFilePath: String,
        val consentGranted: Boolean,
        val consentRecordedAtMs: Long = 0L,
        val mimeType: String = "image/jpeg",
        val byteSize: Long = 0L,
        val sourceType: String = "EXISTING_PROOF",
        val pipelineStage: ProofPipelineStage = ProofPipelineStage.ATTACHMENT_SELECTED,
        val uploadId: String = "",
        val uploadedEvidenceId: String = "",
        val analysisStatus: String = "",
        val analysisSummary: String = "",
        val lastError: String = ""
    )

    data class ContextReferencePayload(
        val screenContext: ScreenContext,
        val userId: String,
        val deviceId: String,
        val currentDate: String,
        val screenSummaryJson: JSONObject,
        val selectedEvidence: EvidenceContextSummary? = null,
        val suggestedPrompts: List<String> = emptyList(),
        val contextReferenceIds: List<String> = emptyList(),
        val strictSessionPhase: String = "IDLE",
        val strictSessionRestricted: Boolean = false
    ) {
        fun toBackendJson(): JSONObject = JSONObject().apply {
            put("screen_context", screenContext.wireKey)
            put("screen_title", screenContext.displayTitle)
            put("current_date", currentDate)
            put("screen_summary", screenSummaryJson)
            put("assistant_capabilities", JSONObject().apply {
                put("tool_calling_enabled", true)
                put("travel_slot_change", true)
                put("schedule_management", true)
                put("gym_mode", true)
                put("proof_validation", true)
                put("points_and_coins", true)
                put("bookings", true)
                put("temp_unlocks_max_19m", true)
                put("cannot_modify_points_directly", true)
                put("cannot_bypass_security_policies", true)
            })
            if (selectedEvidence != null) {
                put("selected_evidence", selectedEvidence.toJson())
            }
            if (strictSessionPhase.isNotBlank()) {
                put("strict_session_phase", strictSessionPhase)
            }
        }
    }

    data class TokenUsage(
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
        val totalTokens: Int = 0
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("prompt_tokens", promptTokens)
            put("completion_tokens", completionTokens)
            put("total_tokens", totalTokens)
        }
    }

    data class ChatConversation(
        val conversationId: String,
        val userId: String,
        val title: String,
        val screenContext: ScreenContext,
        val evidenceSubmissionId: String = "",
        val createdAtMs: Long,
        val updatedAtMs: Long,
        val unsentDraft: String = "",
        val syncStatus: String = "LOCAL_ONLY",
        val lastMessagePreview: String = "",
        val messageCount: Int = 0
    )

    data class ChatMessage(
        val messageId: String,
        val conversationId: String,
        val userId: String,
        val role: MessageRole,
        val content: String,
        val createdAtMs: Long,
        val responseAtMs: Long? = null,
        val sendingState: SendingState = SendingState.SENT,
        val errorMessage: String = "",
        val provider: String = "",
        val model: String = "",
        val tokenUsage: TokenUsage? = null,
        val hasImageAttachment: Boolean = false,
        val contextReferences: List<String> = emptyList(),
        val requestId: String = "",
        val seqOrder: Int = 0,
        val syncStatus: String = "LOCAL_ONLY",
        val feedbackVote: Int = 0,
        val actionCard: ActionCardModel? = null
    )

    data class StrictSessionChatPolicy(
        val allowed: Boolean,
        val phase: String,
        val examSuspended: Boolean,
        val serviceRunning: Boolean,
        val phoneUsageAllowed: Boolean,
        val restrictionReason: String
    )
}
