@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

/**
 * Structured Tool-Calling & Backend Action Dispatcher for StrictRecords Gemma Assistant.
 *
 * Bridges on-device Gemma 4 E2B / E4B + conversational NLU with authoritative StrictRecords
 * backend endpoints (`/api/gemini-help/tools/execute`, `/api/gemini-help/intent`).
 *
 * Guarantees:
 * - Never fabricates approvals, points, Coins, or schedule mutations when the backend is offline.
 * - Executes backend-only operations (Travel slots, schedule changes, Gym Mode, bookings, proofs,
 *   points/coins) even when Windows PC is offline, while accurately labeling Windows sync as queued.
 * - Maintains multi-turn slot-filling memory per `conversationId`.
 */
object GemmaActionDispatcher {

    interface BackendBridge {
        fun executeTool(
            context: Context,
            toolName: String,
            arguments: JSONObject,
            accountId: String,
            userId: String,
            deviceId: String,
            requestId: String
        ): JSONObject?
    }

    @Volatile
    internal var backendBridgeOverride: BackendBridge? = null

    sealed class ParsedModelDirective {
        data class ToolCall(
            val toolName: String,
            val arguments: JSONObject,
            val reason: String = ""
        ) : ParsedModelDirective()

        data class Clarify(
            val pendingIntent: String,
            val missingSlot: String,
            val knownArgs: JSONObject,
            val question: String
        ) : ParsedModelDirective()

        data class DirectAnswer(val text: String) : ParsedModelDirective()
    }

    private val TIME_12H_PATTERN = Pattern.compile("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)\\b", Pattern.CASE_INSENSITIVE)
    private val TIME_24H_PATTERN = Pattern.compile("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b")
    private val ISO_DATE_PATTERN = Pattern.compile("\\b(20\\d{2}-\\d{2}-\\d{2})\\b")
    private val READ_ONLY_TOOLS = setOf("get_schedule", "get_points_balance", "get_coin_balance", "get_request_status")

    fun parseModelDirective(rawOutput: String): ParsedModelDirective {
        val trimmed = rawOutput.trim()
        if (trimmed.isBlank()) return ParsedModelDirective.DirectAnswer("")

        val candidateJsonStrings = mutableListOf<String>()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            candidateJsonStrings.add(trimmed)
        }
        val fenceRegex = Regex("```(?:json)?\\s*(\\{[\\s\\S]*?\\})\\s*```", RegexOption.IGNORE_CASE)
        fenceRegex.find(trimmed)?.groupValues?.getOrNull(1)?.let { candidateJsonStrings.add(it) }
        val braceStart = trimmed.indexOf('{')
        val braceEnd = trimmed.lastIndexOf('}')
        if (braceStart >= 0 && braceEnd > braceStart) {
            candidateJsonStrings.add(trimmed.substring(braceStart, braceEnd + 1))
        }

        for (rawJson in candidateJsonStrings) {
            val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: continue
            val kind = obj.optString("type").trim().lowercase(Locale.US)
            if (kind == "tool_call" || obj.has("tool")) {
                val toolName = obj.optString("tool").trim()
                if (toolName.isNotBlank()) {
                    val args = obj.optJSONObject("arguments") ?: obj.optJSONObject("params") ?: JSONObject()
                    return ParsedModelDirective.ToolCall(
                        toolName = toolName,
                        arguments = args,
                        reason = obj.optString("reason").trim()
                    )
                }
            }
            if (kind == "clarify" || (obj.has("question") && obj.has("pending_intent"))) {
                val q = obj.optString("question").trim()
                if (q.isNotBlank()) {
                    return ParsedModelDirective.Clarify(
                        pendingIntent = obj.optString("pending_intent").trim(),
                        missingSlot = obj.optString("missing_slot").trim(),
                        knownArgs = obj.optJSONObject("known_args") ?: JSONObject(),
                        question = q
                    )
                }
            }
            if (kind == "answer" && obj.has("reply")) {
                return ParsedModelDirective.DirectAnswer(obj.optString("reply").trim())
            }
        }
        return ParsedModelDirective.DirectAnswer(trimmed)
    }

    internal fun currentIstHourAndDate(nowMs: Long = System.currentTimeMillis()): Pair<Int, String> {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val cal = Calendar.getInstance(tz).apply { timeInMillis = nowMs }
        val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }.format(cal.time)
        return cal.get(Calendar.HOUR_OF_DAY) to dateStr
    }

    internal fun currentIstHhMm(nowMs: Long = System.currentTimeMillis()): String {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val cal = Calendar.getInstance(tz).apply { timeInMillis = nowMs }
        return String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    internal fun tomorrowIstDate(nowMs: Long = System.currentTimeMillis()): String {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val cal = Calendar.getInstance(tz).apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_MONTH, 1)
        }
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }.format(cal.time)
    }

    internal fun extractHourAndHhMm(text: String): Pair<Int?, String?> {
        val m12 = TIME_12H_PATTERN.matcher(text)
        if (m12.find()) {
            var hh = m12.group(1)?.toIntOrNull() ?: return null to null
            val mm = m12.group(2)?.toIntOrNull() ?: 0
            val ap = m12.group(3)?.lowercase(Locale.US).orEmpty()
            if (ap == "pm" && hh < 12) hh += 12
            if (ap == "am" && hh == 12) hh = 0
            if (hh in 0..23 && mm in 0..59) {
                return hh to String.format(Locale.US, "%02d:%02d", hh, mm)
            }
        }
        val m24 = TIME_24H_PATTERN.matcher(text)
        if (m24.find()) {
            val hh = m24.group(1)?.toIntOrNull() ?: return null to null
            val mm = m24.group(2)?.toIntOrNull() ?: 0
            if (hh in 0..23 && mm in 0..59) {
                return hh to String.format(Locale.US, "%02d:%02d", hh, mm)
            }
        }
        return null to null
    }

    internal fun resolveNaturalLanguageAction(
        context: Context?,
        conversationId: String,
        message: String,
        chatContext: GeminiHelpChatModels.ContextReferencePayload,
        pendingState: JSONObject? = context?.let { GeminiHelpChatStore.getInstance(it).getPendingSlotState(it, conversationId) },
        nowMs: Long = System.currentTimeMillis()
    ): ParsedModelDirective? {
        val raw = message.trim()
        val low = raw.lowercase(Locale.US)
        val (curHour, todayDate) = currentIstHourAndDate(nowMs)
        val tomorrowDate = tomorrowIstDate(nowMs)
        val (extractedHour, extractedHhMm) = extractHourAndHhMm(raw)
        val isoMatcher = ISO_DATE_PATTERN.matcher(raw)
        val explicitDate = when {
            isoMatcher.find() -> isoMatcher.group(1) ?: todayDate
            "tomorrow" in low || "naalaiku" in low || "kal" in low -> tomorrowDate
            else -> todayDate
        }
        val mentionsCurrentHour = listOf("this hour", "current hour", "right now", "ippothaiku", "this slot", "now").any { it in low }

        // 1. Handle multi-turn follow-up completion against PendingSlotState
        if (pendingState != null) {
            val pendingIntent = pendingState.optString("pending_intent")
            val knownArgs = pendingState.optJSONObject("known_args") ?: JSONObject()
            if (pendingIntent == "TRAVEL_SLOT_CHANGE") {
                val chosenHour = when {
                    extractedHour != null -> extractedHour
                    mentionsCurrentHour -> curHour
                    "yes" == low || "ok" == low || "mark it" in low -> knownArgs.optInt("hour", curHour).takeIf { it in 0..23 }
                    else -> null
                }
                if (chosenHour != null) {
                    context?.let { GeminiHelpChatStore.getInstance(it).clearPendingSlotState(it, conversationId) }
                    val args = JSONObject(knownArgs.toString()).apply {
                        put("date", if ("tomorrow" in low || "naalaiku" in low) tomorrowDate else optString("date", explicitDate))
                        put("hour", chosenHour)
                        put("reason", optString("reason").ifBlank { raw })
                        put("message", raw)
                    }
                    return ParsedModelDirective.ToolCall("mark_travel_slot", args, args.optString("reason"))
                }
            } else if (pendingIntent == "TEMP_SOCIAL_UNLOCK") {
                val dur = GeminiAssistantEngine.extractDurationMinutes(raw) ?: knownArgs.optInt("duration_minutes", 15)
                val target = when {
                    "youtube" in low || "yt" in low -> "YOUTUBE"
                    "instagram" in low || "insta" in low -> "INSTAGRAM"
                    "spotify" in low -> "SPOTIFY"
                    "samsung" in low -> "SAMSUNG_MUSIC"
                    else -> knownArgs.optString("target", "YOUTUBE")
                }
                context?.let { GeminiHelpChatStore.getInstance(it).clearPendingSlotState(it, conversationId) }
                val args = JSONObject(knownArgs.toString()).apply {
                    put("target", target)
                    put("duration_minutes", dur)
                    put("reason", (optString("reason") + " " + raw).trim())
                    put("message", raw)
                }
                return ParsedModelDirective.ToolCall("create_temporary_entitlement", args, args.optString("reason"))
            } else if (pendingIntent == "BATH_TIMING_CHANGE") {
                if (listOf("cancel", "never mind", "nevermind", "stop").any { it in low }) {
                    context?.let { GeminiHelpChatStore.getInstance(it).clearPendingSlotState(it, conversationId) }
                    return ParsedModelDirective.DirectAnswer("Okay, I cancelled the bath-time change. Your saved schedule is unchanged.")
                }
                val targetTime = extractedHhMm ?: if (
                    listOf("now", "right now", "currently", "ippove", "ippo").any { it in low }
                ) currentIstHhMm(nowMs) else null
                if (targetTime == null) {
                    val occurrence = knownArgs.optInt("occurrence", 1).coerceIn(1, 2)
                    return ParsedModelDirective.Clarify(
                        pendingIntent = "BATH_TIMING_CHANGE",
                        missingSlot = "new_time",
                        knownArgs = knownArgs,
                        question = "What time should I move Bath $occurrence to? Reply with a time such as 6:30 AM, or say “now.” I’ll check bath order and schedule conflicts before saving."
                    )
                }
                val occurrence = knownArgs.optInt("occurrence", 1).coerceIn(1, 2)
                val date = knownArgs.optString("date").ifBlank { explicitDate }
                val reason = knownArgs.optString("reason").ifBlank { raw }
                val requestMessage = "Move Bath $occurrence to $targetTime on $date. Reason: $reason"
                context?.let { GeminiHelpChatStore.getInstance(it).clearPendingSlotState(it, conversationId) }
                val args = JSONObject(knownArgs.toString()).apply {
                    put("occurrence", occurrence)
                    put("date", date)
                    put("new_time", targetTime)
                    put("proposed_time", targetTime)
                    put("reason", reason)
                    put("message", requestMessage)
                }
                return ParsedModelDirective.ToolCall("change_bath_schedule", args, reason)
            }
        }

        // Recognize conversational requests like “I’m going for a bath early/later”.
        // A concrete time or “now” executes through the normal policy tool; otherwise
        // ask for the missing time and retain the first message as a follow-up slot.
        val bathTimingIntent = "bath" in low && listOf(
            "move", "change", "shift", "timing", "reschedule", "early", "earlier",
            "late", "later", "now", "going for a bath", "going to bath",
            "taking a bath", "take a bath", "bathing"
        ).any { it in low }
        if (bathTimingIntent) {
            val occurrence = if (listOf("bath 2", "bath2", "second bath", "bath two", "2nd bath").any { it in low }) 2 else 1
            val targetTime = extractedHhMm ?: if (
                listOf("now", "right now", "currently", "ippove", "ippo").any { it in low }
            ) currentIstHhMm(nowMs) else null
            val known = JSONObject().apply {
                put("occurrence", occurrence)
                put("date", explicitDate)
                put("reason", raw)
            }
            if (targetTime == null) {
                return ParsedModelDirective.Clarify(
                    pendingIntent = "BATH_TIMING_CHANGE",
                    missingSlot = "new_time",
                    knownArgs = known,
                    question = "What time should I move Bath $occurrence to? Reply with a time such as 6:30 AM, or say “now.” I’ll check bath order and schedule conflicts before saving."
                )
            }
            val requestMessage = "Move Bath $occurrence to $targetTime on $explicitDate. Reason: $raw"
            val args = JSONObject().apply {
                put("occurrence", occurrence)
                put("new_time", targetTime)
                put("proposed_time", targetTime)
                put("date", explicitDate)
                put("reason", raw)
                put("message", requestMessage)
            }
            return ParsedModelDirective.ToolCall("change_bath_schedule", args, raw)
        }

        // 2. Travel Slot Change ("going for travel", "travel slot", "mark this hour as travel", typo/Tanglish tolerant)
        val isTravelSlot = listOf(
            "travel slot", "travl slot", "mark it as travel", "mark as travel",
            "mark this hour as travel", "mark this slot as travel", "going for travel",
            "going to travel", "change slot to travel", "travel podu", "mark travel"
        ).any { it in low } || (
            ("travel" in low || "travl" in low) &&
                listOf("slot", "hour", "mark", "this", "going", "excuse", "change").any { it in low } &&
                !listOf("train", "bus", "flight", "ticket", "pnr", "book my travel").any { it in low }
            )

        if (isTravelSlot) {
            val inferredHour = when {
                extractedHour != null -> extractedHour
                mentionsCurrentHour || "going for travel" in low || "mark it as travel" in low -> curHour
                else -> null
            }
            if (inferredHour == null) {
                val known = JSONObject().put("date", explicitDate).put("reason", raw)
                return ParsedModelDirective.Clarify(
                    pendingIntent = "TRAVEL_SLOT_CHANGE",
                    missingSlot = "hour",
                    knownArgs = known,
                    question = "Which hourly slot on $explicitDate should I mark as Travel (for example, 'this hour' or '4:00 PM')?"
                )
            }
            return ParsedModelDirective.ToolCall(
                toolName = "mark_travel_slot",
                arguments = JSONObject().apply {
                    put("date", explicitDate)
                    put("hour", inferredHour)
                    if (extractedHhMm != null) put("proposed_time", extractedHhMm)
                    put("reason", raw)
                    put("message", raw)
                },
                reason = raw
            )
        }

        // 3. Schedule retrieval & conflicts
        val isScheduleQuery = listOf(
            "today's schedule", "todays schedule", "tomorrow's schedule", "tomorrows schedule",
            "today schedule", "tomorrow schedule",
            "check my schedule", "show my schedule", "check schedule", "schedule conflict", "check conflicts"
        ).any { it in low } || ("schedule" in low && listOf("check", "show", "today", "tomorrow", "list", "view", "what").any { it in low })
        if (isScheduleQuery) {
            val dateMode = when {
                "today" in low && "tomorrow" in low -> "BOTH"
                "tomorrow" in low -> "TOMORROW"
                else -> explicitDate
            }
            return ParsedModelDirective.ToolCall(
                toolName = "get_schedule",
                arguments = JSONObject().apply {
                    put("date", dateMode)
                    put("message", raw)
                    if (extractedHhMm != null) put("proposed_start", extractedHhMm)
                },
                reason = raw
            )
        }

        // 4. Deterministic intent bridge via GeminiAssistantEngine
        val cls = GeminiAssistantEngine.classifyIntent(raw)
        return when (cls.category) {
            GeminiHelpChatModels.IntentCategory.GYM_MODE_REQUEST -> ParsedModelDirective.ToolCall(
                toolName = "activate_gym_mode",
                arguments = JSONObject().put("message", raw),
                reason = raw
            )
            GeminiHelpChatModels.IntentCategory.BATH_TIMING_CHANGE_REQUEST -> ParsedModelDirective.ToolCall(
                toolName = "change_bath_schedule",
                arguments = JSONObject().apply {
                    put("occurrence", if ("bath 2" in low || "second" in low) 2 else 1)
                    if (extractedHhMm != null) put("new_time", extractedHhMm)
                    put("date", explicitDate)
                    put("reason", raw)
                    put("message", raw)
                },
                reason = raw
            )
            GeminiHelpChatModels.IntentCategory.DAILY_SCHEDULE_CHANGE_REQUEST -> ParsedModelDirective.ToolCall(
                toolName = "request_schedule_change",
                arguments = JSONObject().apply {
                    put("date", explicitDate)
                    if (extractedHhMm != null) put("proposed_time", extractedHhMm)
                    put("title", raw)
                    put("reason", raw)
                    put("message", raw)
                },
                reason = raw
            )
            GeminiHelpChatModels.IntentCategory.EXAM_BOOKING_REQUEST -> ParsedModelDirective.ToolCall(
                toolName = "book_exam_slot",
                arguments = JSONObject().put("date", explicitDate).put("title", raw).put("message", raw),
                reason = raw
            )
            GeminiHelpChatModels.IntentCategory.TRAVEL_BOOKING_REQUEST -> ParsedModelDirective.ToolCall(
                toolName = "book_travel",
                arguments = JSONObject().put("date", explicitDate).put("message", raw),
                reason = raw
            )
            GeminiHelpChatModels.IntentCategory.MOVIE_BOOKING_REQUEST -> ParsedModelDirective.ToolCall(
                toolName = "book_movie",
                arguments = JSONObject().put("date", explicitDate).put("title", raw).put("message", raw),
                reason = raw
            )
            GeminiHelpChatModels.IntentCategory.PROOF_VALIDATION_AND_CLAIM_REQUEST -> ParsedModelDirective.ToolCall(
                toolName = if ("claim" in low) "claim_eligible_points" else "validate_evidence",
                arguments = JSONObject().apply {
                    put("message", raw)
                    chatContext.selectedEvidence?.submissionId?.takeIf { it.isNotBlank() }?.let { put("evidence_id", it) }
                    chatContext.selectedEvidence?.category?.takeIf { it.isNotBlank() }?.let { put("category", it) }
                },
                reason = raw
            )
            GeminiHelpChatModels.IntentCategory.POINTS_AND_COINS_QUERY -> ParsedModelDirective.ToolCall(
                toolName = if ("coin" in low) "get_coin_balance" else "get_points_balance",
                arguments = JSONObject().put("message", raw),
                reason = raw
            )
            GeminiHelpChatModels.IntentCategory.UNLOCK_STATUS_QUERY -> ParsedModelDirective.ToolCall(
                toolName = "get_request_status",
                arguments = JSONObject().put("message", raw),
                reason = raw
            )
            GeminiHelpChatModels.IntentCategory.YOUTUBE_UNLOCK_REQUEST,
            GeminiHelpChatModels.IntentCategory.INSTAGRAM_UNLOCK_REQUEST,
            GeminiHelpChatModels.IntentCategory.MUSIC_PLAYBACK_REQUEST,
            GeminiHelpChatModels.IntentCategory.TEMPORARY_PERMISSION_REQUEST -> {
                if (cls.needsClarification) {
                    ParsedModelDirective.Clarify(
                        pendingIntent = "TEMP_SOCIAL_UNLOCK",
                        missingSlot = "target",
                        knownArgs = JSONObject().put("reason", raw),
                        question = cls.clarificationPrompt
                    )
                } else {
                    val targetApp = when {
                        cls.target == "MUSIC" && "spotify" in low -> "SPOTIFY"
                        cls.target == "MUSIC" && "samsung" in low -> "SAMSUNG_MUSIC"
                        cls.target == "MUSIC" -> "SPOTIFY"
                        cls.target.isNotBlank() -> cls.target
                        else -> "YOUTUBE"
                    }
                    ParsedModelDirective.ToolCall(
                        toolName = "create_temporary_entitlement",
                        arguments = JSONObject().apply {
                            put("target", targetApp)
                            put("duration_minutes", cls.durationMinutes ?: 15)
                            put("reason", raw)
                            put("message", raw)
                        },
                        reason = raw
                    )
                }
            }
            else -> null
        }
    }

    /**
     * Full end-to-end local-Gemma + backend-tool execution coordinator.
     * Used when routing through local downloaded Gemma or offline-resilient action flows.
     */
    fun dispatchBlocking(
        context: Context,
        conversation: GeminiHelpChatModels.ChatConversation,
        userMessage: GeminiHelpChatModels.ChatMessage,
        chatContext: GeminiHelpChatModels.ContextReferencePayload,
        basePayload: JSONObject,
        attachedEvidence: GeminiHelpChatModels.EvidenceAttachmentConsent? = null,
        cancelled: AtomicBoolean = AtomicBoolean(false),
        onStreamChunk: (String) -> Unit = {}
    ): GeminiHelpChatClient.TransportOutcome {
        val app = context.applicationContext
        if (cancelled.get()) return GeminiHelpChatClient.TransportOutcome.NetworkError("Cancelled by user.")

        val startedMs = System.currentTimeMillis()
        val store = GeminiHelpChatStore.getInstance(app)
        val pendingSlot = store.getPendingSlotState(app, conversation.conversationId)

        // Attach pending slot memory and schedule/tool schema hints to Gemma prompt payload
        val enrichedPayload = JSONObject(basePayload.toString()).apply {
            if (pendingSlot != null) put("pending_slot_state", pendingSlot)
        }

        // Step A: Resolve authoritative StrictRecords NLU & multi-turn slot memory FIRST
        // so deterministic backend actions never stall 30-45s loading on-device Gemma only to discard its output.
        val rawNluDirective = resolveNaturalLanguageAction(
            context = app,
            conversationId = conversation.conversationId,
            message = userMessage.content,
            chatContext = chatContext,
            pendingState = pendingSlot,
            nowMs = startedMs
        )
        // If user attached a consented proof photo with a brief caption, route directly to proof validation
        // without stalling 70s in on-device Gemma or hallucinating placeholder evidence IDs.
        val nluDirective = rawNluDirective ?: if (attachedEvidence != null && attachedEvidence.consentGranted) {
            ParsedModelDirective.ToolCall(
                toolName = "validate_evidence",
                arguments = JSONObject().apply {
                    put("message", userMessage.content)
                    attachedEvidence.uploadedEvidenceId.takeIf { it.isNotBlank() }?.let { put("evidence_id", it) }
                },
                reason = userMessage.content
            )
        } else {
            null
        }

        var modelUsed = "nlu-tool-router"
        var providerUsed = "strictrecords_tool_router"
        var gemmaTextOutput = ""
        var modelDirective: ParsedModelDirective? = null

        // Invoke on-device Gemma 4 E2B for open-ended help / ambiguous requests where NLU did not match a deterministic tool
        if (nluDirective == null && runCatching { OnDeviceAiFallback.isChatReady(app) }.getOrDefault(false)) {
            val gemmaReply = runCatching {
                OnDeviceAiFallback.generateAssistantReply(app, enrichedPayload, onStreamChunk)
            }.getOrNull()
            if (gemmaReply != null) {
                modelUsed = gemmaReply.model
                providerUsed = gemmaReply.provider
                gemmaTextOutput = gemmaReply.replyText
                modelDirective = parseModelDirective(gemmaReply.replyText)
            }
        }

        if (cancelled.get()) return GeminiHelpChatClient.TransportOutcome.NetworkError("Cancelled by user.")

        val chosenDirective: ParsedModelDirective = when {
            nluDirective != null -> nluDirective
            modelDirective != null -> modelDirective
            attachedEvidence != null -> ParsedModelDirective.DirectAnswer(
                "PENDING_MODEL: Local or remote Gemma vision model is currently unavailable (${OnDeviceAiFallback.lastRuntimeError(app).ifBlank { "not verified / offline" }}). Your evidence image has been preserved without fabricated analysis."
            )
            else -> ParsedModelDirective.DirectAnswer(
                "PENDING_MODEL: On-device Gemma is unavailable (${OnDeviceAiFallback.lastRuntimeError(app).ifBlank { "model not verified or backend offline" }}).Deterministic commands (schedule, bookings, points, travel/gym) still work — specify the action clearly or verify Gemma in Settings."
            )
        }

        // Step C: Handle Clarify (Multi-turn Slot Filling)
        if (chosenDirective is ParsedModelDirective.Clarify) {
            val stateObj = JSONObject().apply {
                put("pending_intent", chosenDirective.pendingIntent)
                put("missing_slot", chosenDirective.missingSlot)
                put("known_args", chosenDirective.knownArgs)
            }
            store.savePendingSlotState(app, conversation.conversationId, stateObj)
            val clarifyCard = GeminiHelpChatModels.ActionCardModel(
                cardType = chosenDirective.pendingIntent.ifBlank { "CLARIFY" },
                title = "NEED MORE DETAILS",
                target = chosenDirective.missingSlot.uppercase(Locale.US),
                statusBadge = "Clarify",
                approvalStatus = GeminiHelpChatModels.ActionStatus.NEEDS_CLARIFICATION,
                policyResult = "NEEDS_CLARIFICATION",
                requestId = userMessage.requestId,
                rows = listOf(
                    GeminiHelpChatModels.ActionMetricRow("Missing detail", chosenDirective.missingSlot.ifBlank { "Time / target" })
                ),
                technicalDetailsJson = JSONObject().apply {
                    put("model", modelUsed)
                    put("pending_intent", chosenDirective.pendingIntent)
                    put("request_id", userMessage.requestId)
                }.toString()
            )
            return GeminiHelpChatClient.TransportOutcome.Success(
                replyText = chosenDirective.question,
                provider = providerUsed,
                model = modelUsed,
                responseTimestampMs = System.currentTimeMillis(),
                conversationId = conversation.conversationId,
                requestId = userMessage.requestId,
                intentCategory = mapToolToIntent(chosenDirective.pendingIntent),
                approvalStatus = GeminiHelpChatModels.ActionStatus.NEEDS_CLARIFICATION,
                actionCard = clarifyCard
            )
        }

        // Step D: Handle Direct Answer (Q&A / Explanation)
        if (chosenDirective is ParsedModelDirective.DirectAnswer) {
            return GeminiHelpChatClient.TransportOutcome.Success(
                replyText = chosenDirective.text,
                provider = providerUsed,
                model = modelUsed,
                responseTimestampMs = System.currentTimeMillis(),
                conversationId = conversation.conversationId,
                requestId = userMessage.requestId,
                intentCategory = GeminiHelpChatModels.IntentCategory.GENERAL_HELP,
                approvalStatus = GeminiHelpChatModels.ActionStatus.INFO_ONLY
            )
        }

        // Step E: Execute Tool via Authoritative Backend Bridge
        val rawToolCall = chosenDirective as ParsedModelDirective.ToolCall
        val enrichedArgs = JSONObject(rawToolCall.arguments.toString()).apply {
            // Strip hallucinated placeholder IDs like "<evidence_id_from_user>"
            val existingEv = optString("evidence_id").trim()
            if (existingEv.contains("<") || existingEv.contains(">") ||
                existingEv.lowercase(Locale.US) in setOf("none", "null", "unknown", "placeholder", "n/a", "evidence_id_from_user")
            ) {
                remove("evidence_id")
            }
            val uploadedEvId = attachedEvidence?.uploadedEvidenceId?.takeIf { it.isNotBlank() }
                ?: basePayload.optString("evidence_id").takeIf { it.isNotBlank() && !it.contains("<") && !it.contains(">") }
            if (!uploadedEvId.isNullOrBlank() && optString("evidence_id").isBlank()) {
                put("evidence_id", uploadedEvId)
            }
            if (rawToolCall.toolName in setOf("validate_evidence", "claim_eligible_points", "activate_gym_mode")) {
                val lowMsg = userMessage.content.lowercase(Locale.US)
                val inferredCat = optString("category").ifBlank {
                    when {
                        "gym" in lowMsg || "workout" in lowMsg || rawToolCall.toolName == "activate_gym_mode" -> "GYM"
                        "travel" in lowMsg -> "TRAVEL"
                        "college" in lowMsg || "attendance" in lowMsg -> "COLLEGE"
                        "exam" in lowMsg -> "EXAM"
                        "water" in lowMsg || "hydration" in lowMsg -> "HYDRATION"
                        else -> chatContext.selectedEvidence?.category.orEmpty()
                    }
                }
                if (inferredCat.isNotBlank()) put("category", inferredCat)
                if (attachedEvidence != null && attachedEvidence.consentGranted) {
                    put("local_file_path", attachedEvidence.localFilePath)
                    put("file_name", attachedEvidence.fileName)
                    put("mime_type", attachedEvidence.mimeType.ifBlank { "image/jpeg" })
                    put("sha256_checksum", attachedEvidence.sha256Checksum)
                }
            }
        }
        val toolCall = rawToolCall.copy(arguments = enrichedArgs)
        store.clearPendingSlotState(app, conversation.conversationId)

        val accountId = "user_lok"
        val reqId = userMessage.requestId.ifBlank { "act_${UUID.randomUUID().toString().take(8)}" }
        val bridge = backendBridgeOverride ?: DefaultBackendBridge
        val backendResp = bridge.executeTool(
            context = app,
            toolName = toolCall.toolName,
            arguments = toolCall.arguments,
            accountId = accountId,
            userId = chatContext.userId,
            deviceId = chatContext.deviceId,
            requestId = reqId
        )

        val latencyMs = System.currentTimeMillis() - startedMs
        val intentCat = mapToolToIntent(toolCall.toolName)

        // Backend unreachable handling (never fake success!)
        if (backendResp == null) {
            return buildBackendOfflineOutcome(
                context = app,
                conversation = conversation,
                userMessage = userMessage,
                chatContext = chatContext,
                toolCall = toolCall,
                intentCat = intentCat,
                attachedEvidence = attachedEvidence,
                modelUsed = modelUsed,
                providerUsed = providerUsed,
                latencyMs = latencyMs
            )
        }

        // Authoritative backend response received!
        val ok = backendResp.optBoolean("success", false)
        val rawApproval = backendResp.optString("approval_status")
            .ifBlank { if (ok) (if (toolCall.toolName in READ_ONLY_TOOLS) "INFO_ONLY" else "ACTIVATED") else "DENIED" }
        val status = GeminiHelpChatModels.ActionStatus.fromWire(rawApproval)
        val txId = backendResp.optString("transaction_id").ifBlank { backendResp.optString("audit_id") }
        val winSync = backendResp.optString("windows_sync_status")
        val policyRes = backendResp.optString("policy_result").ifBlank { rawApproval }

        // Synchronize local Android DB cleanly only AFTER confirmed backend Travel commit
        if (ok && (toolCall.toolName == "mark_travel_slot" || toolCall.toolName == "change_travel_slot")) {
            val savedDate = backendResp.optString("date").ifBlank { chatContext.currentDate }
            val savedHour = backendResp.optInt("hour", -1)
            val actId = backendResp.optString("activity_id")
            if (savedHour in 0..23) {
                runCatching {
                    StrictRecordsLocalDb.getInstance(app).markHourlyActivityAsTravelLocally(
                        date = savedDate,
                        hour = savedHour,
                        reason = toolCall.reason.ifBlank { userMessage.content },
                        auditId = txId,
                        activityId = actId
                    )
                }
            }
        }

        val statusBadge = when {
            status == GeminiHelpChatModels.ActionStatus.ACTIVATED || status == GeminiHelpChatModels.ActionStatus.APPROVED || status == GeminiHelpChatModels.ActionStatus.PURCHASE_SUCCESSFUL -> "Approved and Saved"
            status == GeminiHelpChatModels.ActionStatus.DENIED || status == GeminiHelpChatModels.ActionStatus.REJECTED || status == GeminiHelpChatModels.ActionStatus.PURCHASE_FAILED -> "Blocked by Policy"
            status == GeminiHelpChatModels.ActionStatus.NEEDS_CLARIFICATION -> "Clarify"
            status in setOf(
                GeminiHelpChatModels.ActionStatus.AWAITING_APPROVAL,
                GeminiHelpChatModels.ActionStatus.PENDING_REVIEW,
                GeminiHelpChatModels.ActionStatus.PENDING_VALIDATION,
                GeminiHelpChatModels.ActionStatus.PENDING_SYNC,
                GeminiHelpChatModels.ActionStatus.REQUEST_SUBMITTED
            ) -> "Pending"
            else -> status.displayLabel
        }

        val rows = buildList {
            add(GeminiHelpChatModels.ActionMetricRow("Action", humanToolTitle(toolCall.toolName)))
            backendResp.optString("date").takeIf { it.isNotBlank() }?.let {
                add(GeminiHelpChatModels.ActionMetricRow("Date", it))
            }
            backendResp.optString("time_window").takeIf { it.isNotBlank() }?.let {
                add(GeminiHelpChatModels.ActionMetricRow("Time Window", it))
            }
            if (backendResp.has("schedule_version")) {
                add(GeminiHelpChatModels.ActionMetricRow("Schedule Version", "v${backendResp.optInt("schedule_version")}"))
            }
            if (backendResp.has("current_points")) {
                add(GeminiHelpChatModels.ActionMetricRow("Points Today", "${backendResp.optInt("current_points")} pts"))
            }
            if (backendResp.has("lifetime_coins_available")) {
                add(GeminiHelpChatModels.ActionMetricRow("Available Coins", "${backendResp.optInt("lifetime_coins_available")} Coins"))
            }
            if (txId.isNotBlank()) {
                add(GeminiHelpChatModels.ActionMetricRow("Transaction / Audit", txId))
            }
            if (winSync.isNotBlank()) {
                add(
                    GeminiHelpChatModels.ActionMetricRow(
                        "Windows PC Sync",
                        if (winSync.contains("QUEUED", ignoreCase = true) || winSync.contains("PENDING", ignoreCase = true)) {
                            "Queued (Backend action complete)"
                        } else winSync
                    )
                )
            }
        }

        val techJson = JSONObject().apply {
            put("tool_name", toolCall.toolName)
            put("arguments", toolCall.arguments)
            put("intent_category", intentCat.wireKey)
            put("request_id", backendResp.optString("request_id").ifBlank { reqId })
            put("transaction_id", txId)
            put("policy_result", policyRes)
            put("backend_status", if (ok) "ONLINE_EXECUTED" else rawApproval)
            put("windows_sync_status", winSync)
            put("model", modelUsed)
            put("execution_path", "tool_dispatcher -> /api/gemini-help/tools/execute")
            put("latency_ms", latencyMs)
        }.toString()

        val card = GeminiHelpChatModels.ActionCardModel(
            cardType = toolCall.toolName.uppercase(Locale.US),
            title = humanToolTitle(toolCall.toolName).uppercase(Locale.US),
            target = toolCall.arguments.optString("target", toolCall.toolName),
            statusBadge = statusBadge,
            approvalStatus = status,
            policyResult = policyRes,
            requestId = backendResp.optString("request_id").ifBlank { reqId },
            transactionId = txId,
            backendStatus = if (ok) "ONLINE_EXECUTED" else rawApproval,
            windowsStatus = winSync,
            rows = rows,
            technicalDetailsJson = techJson
        )

        val finalReply = backendResp.optString("reply")
            .ifBlank { backendResp.optString("error") }
            .ifBlank { gemmaTextOutput }
            .ifBlank { "$statusBadge: ${humanToolTitle(toolCall.toolName)}." }

        return GeminiHelpChatClient.TransportOutcome.Success(
            replyText = finalReply,
            provider = "$providerUsed+backend_tools",
            model = modelUsed,
            responseTimestampMs = System.currentTimeMillis(),
            conversationId = conversation.conversationId,
            requestId = card.requestId,
            intentCategory = intentCat,
            approvalStatus = status,
            actionCard = card
        )
    }

    private fun buildBackendOfflineOutcome(
        context: Context,
        conversation: GeminiHelpChatModels.ChatConversation,
        userMessage: GeminiHelpChatModels.ChatMessage,
        chatContext: GeminiHelpChatModels.ContextReferencePayload,
        toolCall: ParsedModelDirective.ToolCall,
        intentCat: GeminiHelpChatModels.IntentCategory,
        attachedEvidence: GeminiHelpChatModels.EvidenceAttachmentConsent?,
        modelUsed: String,
        providerUsed: String,
        latencyMs: Long
    ): GeminiHelpChatClient.TransportOutcome.Success {
        val db = StrictRecordsLocalDb.getInstance(context)
        val reqId = userMessage.requestId

        // Read-only queries return honest local cached state
        if (toolCall.toolName in READ_ONLY_TOOLS) {
            val today = chatContext.currentDate
            val dayState = db.getDayState(today, false)
            val pts = dayState.optInt("score", 0)
            val coins = chatContext.screenSummaryJson.optInt("available_coins", 0)
            val acts = runCatching { db.getDailyActivities(today) }.getOrDefault(emptyList())
            val summary = when (toolCall.toolName) {
                "get_schedule" -> {
                    val items = acts.take(6).joinToString(", ") { "${it.windowStart.substringAfter('T').take(5)} ${it.title} (${it.status})" }
                    "Shared backend is offline — showing cached local schedule for $today (${acts.size} slots): ${items.ifBlank { "No cached slots." }}"
                }
                else -> "Shared backend is offline — showing cached local data: Daily points **$pts pts**, Coins wallet **$coins Coins**."
            }
            val card = GeminiHelpChatModels.ActionCardModel(
                cardType = toolCall.toolName.uppercase(Locale.US),
                title = "${humanToolTitle(toolCall.toolName).uppercase(Locale.US)} (CACHED)",
                target = "LOCAL_CACHE",
                statusBadge = "Cached (Backend Offline)",
                approvalStatus = GeminiHelpChatModels.ActionStatus.INFO_ONLY,
                policyResult = "LOCAL_CACHE_ONLY",
                requestId = reqId,
                backendStatus = "OFFLINE",
                rows = listOf(
                    GeminiHelpChatModels.ActionMetricRow("Source", "Local device cache"),
                    GeminiHelpChatModels.ActionMetricRow("Daily Points", "$pts pts"),
                    GeminiHelpChatModels.ActionMetricRow("Coins Wallet", "$coins Coins")
                ),
                technicalDetailsJson = JSONObject().put("backend_status", "OFFLINE").put("tool_name", toolCall.toolName).put("latency_ms", latencyMs).toString()
            )
            return GeminiHelpChatClient.TransportOutcome.Success(
                replyText = summary,
                provider = providerUsed,
                model = modelUsed,
                conversationId = conversation.conversationId,
                requestId = reqId,
                intentCategory = intentCat,
                approvalStatus = GeminiHelpChatModels.ActionStatus.INFO_ONLY,
                actionCard = card
            )
        }

        // Mutating action while Backend is offline -> Honest offline preservation (never fake approval!)
        val hasAttachedProof = attachedEvidence != null && attachedEvidence.consentGranted && attachedEvidence.localFilePath.isNotBlank()
        val offlinePayload = JSONObject(toolCall.arguments.toString()).apply {
            if (hasAttachedProof && attachedEvidence != null) {
                put("local_file_path", attachedEvidence.localFilePath)
                put("file_name", attachedEvidence.fileName)
                put("mime_type", attachedEvidence.mimeType.ifBlank { "image/jpeg" })
                put("sha256_checksum", attachedEvidence.sha256Checksum)
                if (attachedEvidence.uploadedEvidenceId.isNotBlank()) {
                    put("evidence_id", attachedEvidence.uploadedEvidenceId)
                }
            }
        }
        if (hasAttachedProof && attachedEvidence != null) {
            runCatching {
                db.enqueueSyncEvent(
                    "CHAT_PROOF_PENDING_SYNC",
                    JSONObject().apply {
                        put("request_id", reqId)
                        put("tool_name", toolCall.toolName)
                        put("category", offlinePayload.optString("category", "GENERAL"))
                        put("local_file_path", attachedEvidence.localFilePath)
                        put("file_name", attachedEvidence.fileName)
                        put("sha256_checksum", attachedEvidence.sha256Checksum)
                        put("message", userMessage.content)
                    },
                    context,
                    idempotencyKey = "chat_proof_off_$reqId"
                )
            }
        }
        val queuedRecord = GeminiHelpChatModels.AssistantRequestRecord(
            requestId = reqId,
            userId = chatContext.userId,
            intentCategory = intentCat,
            actionType = mapToolToActionType(toolCall.toolName),
            requestedTarget = toolCall.arguments.optString("target", toolCall.toolName),
            requestedDurationMinutes = toolCall.arguments.optInt("duration_minutes", 0).takeIf { it > 0 },
            packageId = "",
            explanation = userMessage.content,
            policyResult = if (hasAttachedProof) "SAVED_OFFLINE" else "BACKEND_UNAVAILABLE",
            approvalStatus = GeminiHelpChatModels.ActionStatus.PENDING_SYNC,
            decisionReason = if (hasAttachedProof) {
                "Proof image preserved offline — awaiting backend sync & validation."
            } else {
                "Backend offline — not applied to schedule/account yet."
            },
            idempotencyKey = "off_$reqId",
            transactionId = "",
            purchaseId = "",
            createdAtMs = System.currentTimeMillis(),
            updatedAtMs = System.currentTimeMillis(),
            expiresAtMs = null
        )
        GeminiAssistantEngine.upsertRequestRecord(context, queuedRecord)

        val retryAction = GeminiHelpChatModels.ActionButtonSpec(
            actionId = "retry_$reqId",
            actionType = mapToolToActionType(toolCall.toolName),
            label = if (hasAttachedProof) "Upload & Retry Now" else "Retry When Online",
            style = "PRIMARY",
            requiresConfirmation = false,
            payloadJson = offlinePayload.toString()
        )
        val offlineCard = GeminiHelpChatModels.ActionCardModel(
            cardType = toolCall.toolName.uppercase(Locale.US),
            title = humanToolTitle(toolCall.toolName).uppercase(Locale.US),
            target = toolCall.toolName,
            statusBadge = if (hasAttachedProof) "Saved Offline · Awaiting Sync" else "Backend Unavailable",
            approvalStatus = if (hasAttachedProof) {
                GeminiHelpChatModels.ActionStatus.PENDING_SYNC
            } else {
                GeminiHelpChatModels.ActionStatus.BACKEND_UNAVAILABLE
            },
            policyResult = if (hasAttachedProof) "SAVED_OFFLINE" else "BACKEND_UNAVAILABLE",
            requestId = reqId,
            backendStatus = "OFFLINE",
            windowsStatus = "OFFLINE",
            evidenceStatus = if (hasAttachedProof) "SAVED_OFFLINE" else (attachedEvidence?.pipelineStage?.wireKey ?: "NONE"),
            rows = buildList {
                add(GeminiHelpChatModels.ActionMetricRow("Understood Action", humanToolTitle(toolCall.toolName)))
                if (hasAttachedProof && attachedEvidence != null) {
                    add(GeminiHelpChatModels.ActionMetricRow("Attached Proof", attachedEvidence.fileName.ifBlank { "Saved on device" }))
                    add(GeminiHelpChatModels.ActionMetricRow("Sync Status", "Saved Offline — Awaiting Sync"))
                } else {
                    add(GeminiHelpChatModels.ActionMetricRow("Schedule / Ledger", "Not changed (Backend offline)"))
                }
                add(GeminiHelpChatModels.ActionMetricRow("Saved Request ID", reqId))
            },
            actions = listOf(retryAction),
            technicalDetailsJson = JSONObject().apply {
                put("tool_name", toolCall.toolName)
                put("arguments", offlinePayload)
                put("backend_status", "OFFLINE")
                put("model", modelUsed)
                put("request_id", reqId)
                put("latency_ms", latencyMs)
            }.toString()
        )

        val msg = if (hasAttachedProof) {
            "Your **${humanToolTitle(toolCall.toolName)}** proof photo is **saved offline (awaiting sync)** because the StrictRecords backend is currently offline. No points or approvals have been fabricated — reconnect to the backend and tap **Upload & Retry Now**."
        } else {
            "I understood your **${humanToolTitle(toolCall.toolName)}** request, but the StrictRecords backend is currently offline. I haven't changed your schedule or balances. Connect to the backend and tap Retry."
        }
        return GeminiHelpChatClient.TransportOutcome.Success(
            replyText = msg,
            provider = providerUsed,
            model = modelUsed,
            responseTimestampMs = System.currentTimeMillis(),
            conversationId = conversation.conversationId,
            requestId = reqId,
            intentCategory = intentCat,
            approvalStatus = offlineCard.approvalStatus,
            actionCard = offlineCard
        )
    }

    private fun humanToolTitle(toolName: String): String = when (toolName) {
        "mark_travel_slot", "change_travel_slot" -> "Travel Slot Update"
        "get_schedule" -> "Schedule Lookup"
        "activate_gym_mode" -> "Gym Mode Activation"
        "change_bath_schedule" -> "Bath Timing Change"
        "request_schedule_change", "adjust_schedule" -> "Schedule Adjustment"
        "book_exam_slot" -> "Exam Slot Booking"
        "book_travel" -> "Travel Booking"
        "book_movie" -> "Movie Booking"
        "validate_evidence", "claim_eligible_points" -> "Proof & Points Claim"
        "get_points_balance" -> "Points Balance"
        "get_coin_balance" -> "Coins Balance"
        "create_temporary_entitlement", "evaluate_social_unlock" -> "Temporary App Unlock"
        else -> toolName.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    private fun mapToolToIntent(toolOrIntent: String): GeminiHelpChatModels.IntentCategory = when (toolOrIntent.lowercase(Locale.US)) {
        "mark_travel_slot", "change_travel_slot", "travel_slot_change" -> GeminiHelpChatModels.IntentCategory.TRAVEL_SLOT_CHANGE_REQUEST
        "get_schedule", "schedule_query" -> GeminiHelpChatModels.IntentCategory.SCHEDULE_QUERY_REQUEST
        "activate_gym_mode" -> GeminiHelpChatModels.IntentCategory.GYM_MODE_REQUEST
        "change_bath_schedule" -> GeminiHelpChatModels.IntentCategory.BATH_TIMING_CHANGE_REQUEST
        "request_schedule_change", "adjust_schedule" -> GeminiHelpChatModels.IntentCategory.DAILY_SCHEDULE_CHANGE_REQUEST
        "book_exam_slot" -> GeminiHelpChatModels.IntentCategory.EXAM_BOOKING_REQUEST
        "book_travel" -> GeminiHelpChatModels.IntentCategory.TRAVEL_BOOKING_REQUEST
        "book_movie" -> GeminiHelpChatModels.IntentCategory.MOVIE_BOOKING_REQUEST
        "validate_evidence", "claim_eligible_points" -> GeminiHelpChatModels.IntentCategory.PROOF_VALIDATION_AND_CLAIM_REQUEST
        "get_points_balance", "get_coin_balance" -> GeminiHelpChatModels.IntentCategory.POINTS_AND_COINS_QUERY
        "create_temporary_entitlement", "evaluate_social_unlock", "temp_social_unlock" -> GeminiHelpChatModels.IntentCategory.TEMPORARY_PERMISSION_REQUEST
        "get_request_status" -> GeminiHelpChatModels.IntentCategory.UNLOCK_STATUS_QUERY
        else -> GeminiHelpChatModels.IntentCategory.GENERAL_HELP
    }

    private fun mapToolToActionType(toolName: String): String = when (toolName) {
        "mark_travel_slot", "change_travel_slot" -> "TRAVEL_SLOT_CHANGE"
        "activate_gym_mode" -> "ACTIVATE_GYM_MODE"
        "change_bath_schedule" -> "BATH_SCHEDULE_CHANGE"
        "request_schedule_change", "adjust_schedule" -> "DAILY_SCHEDULE_CHANGE"
        "book_exam_slot" -> "EXAM_BOOK"
        "book_travel" -> "TRAVEL_BOOK"
        "book_movie" -> "MOVIE_BOOK"
        "validate_evidence", "claim_eligible_points" -> "PROOF_VALIDATE_AND_CLAIM"
        "create_temporary_entitlement", "evaluate_social_unlock" -> "TEMPORARY_PERMISSION_REQUEST"
        else -> toolName.uppercase(Locale.US)
    }

    private object DefaultBackendBridge : BackendBridge {
        override fun executeTool(
            context: Context,
            toolName: String,
            arguments: JSONObject,
            accountId: String,
            userId: String,
            deviceId: String,
            requestId: String
        ): JSONObject? {
            val body = JSONObject().apply {
                put("operation", "tools_execute")
                put("tool", toolName)
                put("arguments", arguments)
                put("account_id", accountId)
                put("user_id", userId)
                put("device_id", deviceId)
                put("request_id", requestId)
            }
            return GeminiHelpChatClient.postAssistantEndpointPublic(context, "/api/gemini-help/tools/execute", body)
        }
    }
}
