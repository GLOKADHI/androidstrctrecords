@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.regex.Pattern

/**
 * Interactive Intent & Request Controller for the upgraded StrictRecords Gemini Assistant.
 *
 * Bridges natural-language user requests cleanly to authoritative backend validation and
 * execution endpoints. Never simulates purchases, unlocks, or self-approvals when offline.
 */
object GeminiAssistantEngine {

    private const val PREFS_REQUESTS = "strictrecords_assistant_requests_v1"
    private const val KEY_REQUESTS_JSON = "requests_json"
    private const val MAX_CACHED_REQUESTS = 80
    private val DURATION_PATTERN = Pattern.compile("\\b(\\d{1,3})\\s*(?:min|mins|minute|minutes|m)\\b", Pattern.CASE_INSENSITIVE)

    data class IntentClassification(
        val category: GeminiHelpChatModels.IntentCategory,
        val target: String = "",
        val durationMinutes: Int? = null,
        val needsClarification: Boolean = false,
        val clarificationPrompt: String = ""
    )

    fun extractDurationMinutes(message: String): Int? {
        val m = DURATION_PATTERN.matcher(message)
        if (!m.find()) return null
        val v = m.group(1)?.toIntOrNull() ?: return null
        return if (v in 1..240) v else null
    }

    fun classifyIntent(message: String): IntentClassification {
        val raw = message.trim()
        val low = raw.lowercase()
        val dur = extractDurationMinutes(raw)

        val mentionsGym = listOf("gym", "workout", "fitness mode", "exercise mode").any { it in low }
        val mentionsMusic = listOf("music", "spotify", "song", "songs", "audio playback", "jiosaavn", "gaana").any { it in low }
        val mentionsIg = listOf("instagram", "insta", "ig ").any { it in low } || low.endsWith(" ig")
        val mentionsYt = listOf("youtube", "yt ").any { it in low } || low.endsWith(" yt")
        val mentionsCombo = "combo" in low || (mentionsIg && mentionsYt)
        val mentionsCoinsPkg = listOf("coin", "coins", "package", "marketplace", "buy", "purchase", "pass", "spend").any { it in low }

        val mentionsExam = "exam" in low && listOf("book", "slot", "schedule", "tomorrow", "today", "am", "pm", "hall ticket", "announcement").any { it in low }
        val mentionsTravelSlot = listOf(
            "travel slot", "travl slot", "mark it as travel", "mark as travel",
            "mark this hour as travel", "mark this slot as travel", "going for travel",
            "going to travel", "change slot to travel", "mark travel"
        ).any { it in low } || (
            ("travel" in low || "travl" in low) &&
                listOf("slot", "hour", "mark", "this", "going", "excuse", "change").any { it in low } &&
                !listOf("train", "bus", "flight", "pnr", "ticket", "book my travel").any { it in low }
            )
        val mentionsTravel = !mentionsTravelSlot &&
            listOf("train", "bus", "flight", "travel").any { it in low } &&
            listOf("book", "ticket", "pnr", "schedule", "tomorrow", "today", "adjust", "confirm").any { it in low }
        val mentionsMovie = listOf("movie", "cinema", "showtime", "theatre", "theater").any { it in low } && listOf("book", "ticket", "adjust", "schedule", "pm", "am", "show").any { it in low }
        val mentionsBath = "bath" in low && listOf(
            "move", "change", "shift", "timing", "am", "pm", "reschedule",
            "early", "earlier", "late", "later", "now", "going for a bath",
            "going to bath", "taking a bath", "take a bath", "bathing"
        ).any { it in low }
        val mentionsProofClaim = listOf(
            "validate my", "claim my points", "claim points", "check my hydration",
            "analyse my workout", "analyze my workout", "update my points", "validate proof", "validate attendance",
            "submitting proof", "submit proof", "uploading proof", "upload proof",
            "gym proof", "workout proof", "proof for gym", "proof for travel",
            "proof for hydration", "proof for college", "proof for study",
            "check my latest proof", "check latest proof", "validate this photo",
            "validate attached", "analyze this attached proof", "analyse this attached proof"
        ).any { it in low }
        val mentionsSchedChange = listOf(
            "move my", "shift my", "change today's schedule", "change my schedule", "adjust my schedule", "reschedule my", "change slot", "change my slot"
        ).any { it in low } && !mentionsBath && !mentionsExam && !mentionsMovie && !mentionsTravel && !mentionsTravelSlot
        val mentionsSchedQuery = listOf(
            "today's schedule", "todays schedule", "tomorrow's schedule", "tomorrows schedule",
            "check schedule", "show my schedule", "check my schedule", "schedule conflicts", "check conflicts"
        ).any { it in low } && !mentionsSchedChange && !mentionsTravelSlot && !mentionsBath

        if (mentionsExam) return IntentClassification(GeminiHelpChatModels.IntentCategory.EXAM_BOOKING_REQUEST, "EXAM", dur)
        if (mentionsTravelSlot) return IntentClassification(GeminiHelpChatModels.IntentCategory.TRAVEL_SLOT_CHANGE_REQUEST, "TRAVEL_SLOT", dur)
        if (mentionsTravel) return IntentClassification(GeminiHelpChatModels.IntentCategory.TRAVEL_BOOKING_REQUEST, "TRAVEL", dur)
        if (mentionsMovie) return IntentClassification(GeminiHelpChatModels.IntentCategory.MOVIE_BOOKING_REQUEST, "MOVIE", dur)
        if (mentionsBath) return IntentClassification(GeminiHelpChatModels.IntentCategory.BATH_TIMING_CHANGE_REQUEST, "BATH", dur)
        if (mentionsProofClaim) return IntentClassification(GeminiHelpChatModels.IntentCategory.PROOF_VALIDATION_AND_CLAIM_REQUEST, "PROOF_CLAIM", dur)
        if (mentionsSchedChange) return IntentClassification(GeminiHelpChatModels.IntentCategory.DAILY_SCHEDULE_CHANGE_REQUEST, "SCHEDULE", dur)
        if (mentionsSchedQuery) return IntentClassification(GeminiHelpChatModels.IntentCategory.SCHEDULE_QUERY_REQUEST, "SCHEDULE", dur)

        val isEvidenceHelp = listOf("proof", "evidence", "submission", "upload", "streak", "mi fitness", "qr pairing").any { it in low } &&
            !(mentionsGym || mentionsMusic || mentionsIg || mentionsYt || "coin" in low || "permission" in low || "unlock" in low)
        if (isEvidenceHelp) {
            return IntentClassification(GeminiHelpChatModels.IntentCategory.GENERAL_HELP, "", dur)
        }
        val mentionsStatus = listOf(
            "what happened", "did my", "was my gym", "was my request", "was my purchase",
            "was my permission", "pending request", "request status", "request history",
            "my request", "still locked", "why is my", "why can't", "why cant", "status of"
        ).any { it in low }
        val mentionsTempReason = listOf(
            "temporary", "exception", "urgent", "educational", "study video",
            "lecture", "tutorial", "because", "reason:", "request temporary",
            "need to respond", "need to watch", "need to contact", "college message", "project", "travel group"
        ).any { it in low }
        val mentionsEligibility = listOf("eligible", "eligibility", "qualify", "when can i", "how can i unlock", "why unavailable").any { it in low }
        val mentionsVerb = listOf("unlock", "open", "access", "watch", "play", "listen", "allow", "activate", "start", "turn on", "enable", "request").any { it in low }

        val target = when {
            mentionsCombo -> "SOCIAL_COMBO"
            mentionsIg -> "INSTAGRAM"
            mentionsYt -> "YOUTUBE"
            mentionsMusic -> "MUSIC"
            mentionsGym -> "GYM_MODE"
            else -> ""
        }

        if (listOf("what happened to my", "did my", "was my", "pending request", "request history", "check my request").any { it in low }) {
            return IntentClassification(GeminiHelpChatModels.IntentCategory.UNLOCK_STATUS_QUERY, target, dur)
        }

        if (listOf(
                "how many coins", "coin balance", "coins do i have", "coins do i need",
                "coins are available", "points balance", "convert points", "my coins",
                "my points", "check points", "check coins", "check my points", "check my coins",
                "points and coins", "coins and points", "why no points", "no points",
                "my balance", "my score", "current score", "today's points", "todays points",
                "how many points", "points do i have", "points history", "lose points",
                "lost points", "earn today", "earned today", "show my points"
            ).any { it in low } &&
            !mentionsIg && !mentionsYt && "buy" !in low && "purchase" !in low
        ) {
            return IntentClassification(GeminiHelpChatModels.IntentCategory.POINTS_AND_COINS_QUERY, target.ifBlank { "COINS" }, dur)
        }

        if ((listOf("why is my", "still locked", "why can't", "why cant").any { it in low } || mentionsEligibility) &&
            !listOf("buy", "purchase", "activate").any { it in low }
        ) {
            return if (mentionsStatus && target.isBlank()) {
                IntentClassification(GeminiHelpChatModels.IntentCategory.UNLOCK_STATUS_QUERY, target, dur)
            } else {
                IntentClassification(GeminiHelpChatModels.IntentCategory.ELIGIBILITY_QUERY, target, dur)
            }
        }

        if (mentionsCoinsPkg && (mentionsIg || mentionsYt || mentionsCombo || "marketplace" in low || "package" in low)) {
            if (target.isBlank() && ("buy" in low || "purchase" in low)) {
                return IntentClassification(
                    category = GeminiHelpChatModels.IntentCategory.MARKETPLACE_PACKAGE_PURCHASE,
                    durationMinutes = dur,
                    needsClarification = true,
                    clarificationPrompt = "Which Marketplace pass would you like to inspect or purchase: YouTube (15m), Instagram (15m), or Social Combo (15m each)?"
                )
            }
            return IntentClassification(GeminiHelpChatModels.IntentCategory.MARKETPLACE_PACKAGE_PURCHASE, target, dur)
        }

        if (mentionsTempReason && (mentionsIg || mentionsYt || mentionsMusic || "access" in low || "permission" in low)) {
            if (target.isBlank()) {
                return IntentClassification(
                    category = GeminiHelpChatModels.IntentCategory.TEMPORARY_PERMISSION_REQUEST,
                    durationMinutes = dur,
                    needsClarification = true,
                    clarificationPrompt = "Which application are you requesting temporary access for (Instagram, YouTube, or Music)?"
                )
            }
            return IntentClassification(GeminiHelpChatModels.IntentCategory.TEMPORARY_PERMISSION_REQUEST, target, dur)
        }

        if (mentionsGym && (mentionsVerb || "workout" in low || "gym mode" in low || "go to the gym" in low || "session" in low || "need" in low || "today" in low)) {
            return IntentClassification(GeminiHelpChatModels.IntentCategory.GYM_MODE_REQUEST, "GYM_MODE", dur)
        }
        if (mentionsMusic) {
            return IntentClassification(GeminiHelpChatModels.IntentCategory.MUSIC_PLAYBACK_REQUEST, "MUSIC", dur)
        }
        if (mentionsIg) {
            return IntentClassification(GeminiHelpChatModels.IntentCategory.INSTAGRAM_UNLOCK_REQUEST, "INSTAGRAM", dur)
        }
        if (mentionsYt) {
            return IntentClassification(GeminiHelpChatModels.IntentCategory.YOUTUBE_UNLOCK_REQUEST, "YOUTUBE", dur)
        }

        if (listOf("unlock", "activate", "permission", "exception").any { it in low } &&
            !listOf("proof", "evidence", "upload", "sync", "streak", "badge").any { it in low }
        ) {
            return IntentClassification(
                category = GeminiHelpChatModels.IntentCategory.ELIGIBILITY_QUERY,
                durationMinutes = dur,
                needsClarification = true,
                clarificationPrompt = "What would you like to request or unlock (Gym Mode, Music playback, Instagram, or YouTube)?"
            )
        }

        return IntentClassification(GeminiHelpChatModels.IntentCategory.GENERAL_HELP, target, dur)
    }

    private fun formatSyncTimestamp(ms: Long): String {
        if (ms <= 0L) return "Not yet synchronized"
        val fmt = java.text.SimpleDateFormat("MMM d, hh:mm a", java.util.Locale.US)
        return "Last synchronized balance (${fmt.format(java.util.Date(ms))})"
    }

    /**
     * Authoritative offline handler when Shared Backend cannot be reached.
     * Displays truthful last-synchronized balances (no hardcoded thresholds or durations),
     * preserves Gym/Unlock/Booking requests locally as PENDING_SYNC / PENDING_VALIDATION
     * for automatic idempotent execution upon reconnect, and never fakes completion.
     */
    fun buildOfflineFallbackEvaluation(
        context: Context,
        message: String,
        chatContext: GeminiHelpChatModels.ContextReferencePayload,
        attachedEvidence: GeminiHelpChatModels.EvidenceAttachmentConsent? = null
    ): Pair<String, GeminiHelpChatModels.ActionCardModel?> {
        val cls = classifyIntent(message)
        if (cls.needsClarification) {
            return cls.clarificationPrompt to null
        }

        val db = StrictRecordsLocalDb.getInstance(context)
        val today = db.nowDate()
        val score = db.getScore(today, false)
        val ov = CoinsMarketplaceManager.getCachedOverview(context)
        val wallet = CoinsMarketplaceManager.CoinWallet.fromJson(ov.optJSONObject("wallet"))
        val reqId = "act_req_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val balTimeMs = ov.optLong("fetched_at_ms", 0L).takeIf { it > 0L } ?: ov.optLong("cached_at_ms", 0L)
        val coinBalanceLabel = if (balTimeMs > 0L) {
            "${wallet.availableCoins} Coins"
        } else {
            "Not yet synchronized"
        }
        val balanceMetaRow = GeminiHelpChatModels.ActionMetricRow(
            "Last synchronized balance",
            if (balTimeMs > 0L) "$coinBalanceLabel · Today's score: $score pts (${formatSyncTimestamp(balTimeMs)})"
            else "Not yet synchronized · Local score: $score pts"
        )

        if (cls.category == GeminiHelpChatModels.IntentCategory.GENERAL_HELP) {
            return "" to null
        }

        if (chatContext.strictSessionRestricted) {
            val card = GeminiHelpChatModels.ActionCardModel(
                cardType = "STRICT_SESSION_BLOCK",
                title = "STRICT SESSION POLICY",
                target = cls.target.ifBlank { "RESTRICTED" },
                statusBadge = "Blocked",
                approvalStatus = GeminiHelpChatModels.ActionStatus.DENIED,
                policyResult = "BLOCKED_BY_STRICT_SESSION",
                requestId = reqId,
                rows = listOf(
                    GeminiHelpChatModels.ActionMetricRow("Session phase", chatContext.strictSessionPhase),
                    GeminiHelpChatModels.ActionMetricRow("Policy", "Strict Session blocks mode changes, entertainment unlocks, and purchases.")
                )
            )
            return "Blocked: Strict Session (${chatContext.strictSessionPhase}) does not allow unlocks or mode changes from chat." to card
        }

        if (cls.category == GeminiHelpChatModels.IntentCategory.UNLOCK_STATUS_QUERY) {
            val cached = listCachedRequests(context)
            val match = cached.firstOrNull {
                cls.target.isBlank() || it.requestedTarget.equals(cls.target, ignoreCase = true)
            } ?: cached.firstOrNull()
            if (match == null) {
                return "No prior permission, Gym Mode, or Coin purchase requests are recorded on this device yet." to null
            }
            val rows = buildList {
                add(GeminiHelpChatModels.ActionMetricRow("Request", "${match.actionType} (${match.requestedTarget.ifBlank { "General" }})"))
                add(GeminiHelpChatModels.ActionMetricRow("Status", match.approvalStatus.displayLabel))
                match.requestedDurationMinutes?.let {
                    add(GeminiHelpChatModels.ActionMetricRow("Duration", "$it minutes"))
                }
                if (match.decisionReason.isNotBlank()) {
                    add(GeminiHelpChatModels.ActionMetricRow("Detail", match.decisionReason))
                }
                if (match.transactionId.isNotBlank()) {
                    add(GeminiHelpChatModels.ActionMetricRow("Transaction ID", match.transactionId))
                }
            }
            val card = GeminiHelpChatModels.ActionCardModel(
                cardType = "REQUEST_STATUS",
                title = "REQUEST STATUS",
                target = match.requestedTarget,
                statusBadge = match.approvalStatus.displayLabel,
                approvalStatus = match.approvalStatus,
                policyResult = match.policyResult,
                requestId = match.requestId,
                transactionId = match.transactionId,
                rows = rows
            )
            return "Latest ${match.requestedTarget.ifBlank { "StrictRecords" }} request (${match.requestId}) is **${match.approvalStatus.displayLabel}**: ${match.decisionReason}" to card
        }

        if (cls.category == GeminiHelpChatModels.IntentCategory.POINTS_AND_COINS_QUERY ||
            cls.category == GeminiHelpChatModels.IntentCategory.ELIGIBILITY_QUERY
        ) {
            val card = GeminiHelpChatModels.ActionCardModel(
                cardType = "COINS_AND_ELIGIBILITY",
                title = "POINTS & COINS BALANCE",
                target = cls.target.ifBlank { "COINS" },
                statusBadge = if (balTimeMs > 0L) "$coinBalanceLabel (Synced)" else "Offline Cache",
                approvalStatus = GeminiHelpChatModels.ActionStatus.INFO_ONLY,
                policyResult = if (wallet.availableCoins > 0) "ELIGIBLE" else "INFO_ONLY",
                requestId = reqId,
                balanceTimestampMs = balTimeMs,
                rows = listOf(
                    GeminiHelpChatModels.ActionMetricRow("Today's points", "$score pts"),
                    GeminiHelpChatModels.ActionMetricRow("Available Coins", coinBalanceLabel),
                    balanceMetaRow,
                    GeminiHelpChatModels.ActionMetricRow("Conversion rate", "1 Coin per ${wallet.conversionThresholdPoints} eligible points")
                ),
                actions = listOf(
                    GeminiHelpChatModels.ActionButtonSpec(
                        actionId = "open_marketplace",
                        actionType = "NAVIGATE",
                        label = "View Marketplace",
                        style = "SECONDARY",
                        requiresConfirmation = false,
                        targetScreen = GeminiHelpChatModels.ScreenContext.REWARDS
                    )
                )
            )
            return "Last synchronized balance: **$coinBalanceLabel**, **$score pts** today. Refresh when Shared Backend is online for live ledger verification." to card
        }

        // Shared backend unreachable -> Queue request deterministically with idempotency key (NEVER fake completion)
        val needsProofValidation = attachedEvidence != null && attachedEvidence.uploadedEvidenceId.isBlank()
        val queuedStatus = if (needsProofValidation) {
            GeminiHelpChatModels.ActionStatus.PENDING_VALIDATION
        } else {
            GeminiHelpChatModels.ActionStatus.PENDING_SYNC
        }
        val statusBadge = if (needsProofValidation) "Pending Proof Sync" else "Pending Sync"
        val nowMs = System.currentTimeMillis()
        upsertRequestRecord(
            context,
            GeminiHelpChatModels.AssistantRequestRecord(
                requestId = reqId,
                userId = chatContext.userId,
                intentCategory = cls.category,
                actionType = cls.category.wireKey,
                requestedTarget = cls.target,
                requestedDurationMinutes = cls.durationMinutes,
                packageId = "",
                explanation = message,
                policyResult = queuedStatus.wireKey,
                approvalStatus = queuedStatus,
                decisionReason = "Queued offline ($statusBadge); waiting for Shared Authoritative Backend reconnect.",
                idempotencyKey = "off_$reqId",
                transactionId = "",
                purchaseId = "",
                createdAtMs = nowMs,
                updatedAtMs = nowMs,
                expiresAtMs = null
            )
        )

        if (cls.category == GeminiHelpChatModels.IntentCategory.GYM_MODE_REQUEST) {
            val evLabel = if (attachedEvidence != null) {
                "${attachedEvidence.fileName} (${attachedEvidence.pipelineStage.displayLabel})"
            } else {
                "Workout proof due before 8:30 PM cutoff"
            }
            val offlineGymMsg = "Shared StrictRecords backend is currently offline, so Gym Mode could not be verified remotely yet. Your request ($reqId) is saved as **$statusBadge** and will auto-submit when connection returns (Windows PC does not need to be online)."
            val card = GeminiHelpChatModels.ActionCardModel(
                cardType = "GYM_MODE_REQUEST",
                title = "GYM MODE ACTIVATION",
                target = "GYM_MODE",
                statusBadge = statusBadge,
                approvalStatus = queuedStatus,
                policyResult = queuedStatus.wireKey,
                backendStatus = "OFFLINE_QUEUED",
                windowsStatus = "OFFLINE",
                evidenceStatus = attachedEvidence?.pipelineStage?.wireKey ?: "NONE",
                balanceTimestampMs = balTimeMs,
                requestId = reqId,
                rows = listOf(
                    GeminiHelpChatModels.ActionMetricRow("Eligibility", "Queued for Shared Backend policy check"),
                    GeminiHelpChatModels.ActionMetricRow("Evidence", evLabel),
                    GeminiHelpChatModels.ActionMetricRow("Backend Status", "Offline — saved as $statusBadge"),
                    GeminiHelpChatModels.ActionMetricRow("Windows Sync", "Optional (queued when backend executes)"),
                    GeminiHelpChatModels.ActionMetricRow("Gym Policy", "5:00 PM – 8:30 PM cutoff · Spotify & Samsung Music"),
                    balanceMetaRow
                )
            )
            return offlineGymMsg to card
        }

        val offlineMsg = "Shared StrictRecords backend is currently offline. Your request ($reqId) is saved as **$statusBadge** and will sync cleanly once backend connectivity is restored."
        val rows = buildList {
            add(GeminiHelpChatModels.ActionMetricRow("Action", cls.category.wireKey.replace('_', ' ')))
            if (cls.durationMinutes != null) {
                add(GeminiHelpChatModels.ActionMetricRow("Requested duration", "${cls.durationMinutes} minutes"))
            }
            add(GeminiHelpChatModels.ActionMetricRow("Sync Status", "$statusBadge ($reqId)"))
            if (attachedEvidence != null) {
                add(GeminiHelpChatModels.ActionMetricRow("Attached Proof", "${attachedEvidence.fileName} (${attachedEvidence.pipelineStage.displayLabel})"))
            }
            add(balanceMetaRow)
        }
        val card = GeminiHelpChatModels.ActionCardModel(
            cardType = cls.category.wireKey,
            title = cls.target.ifBlank { cls.category.wireKey }.replace('_', ' '),
            target = cls.target,
            statusBadge = statusBadge,
            approvalStatus = queuedStatus,
            policyResult = queuedStatus.wireKey,
            backendStatus = "OFFLINE_QUEUED",
            balanceTimestampMs = balTimeMs,
            requestId = reqId,
            rows = rows
        )
        return offlineMsg to card
    }

    fun listPendingSyncRequests(context: Context): List<GeminiHelpChatModels.AssistantRequestRecord> =
        listCachedRequests(context).filter {
            it.approvalStatus == GeminiHelpChatModels.ActionStatus.PENDING_SYNC ||
                it.approvalStatus == GeminiHelpChatModels.ActionStatus.PENDING_VALIDATION
        }

    // ── Local Request History & Approved Permission Cache ────────────────────

    @Synchronized
    fun listCachedRequests(context: Context): List<GeminiHelpChatModels.AssistantRequestRecord> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_REQUESTS, Context.MODE_PRIVATE)
            .getString(KEY_REQUESTS_JSON, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val nowMs = System.currentTimeMillis()
        return buildList {
            for (i in 0 until arr.length()) {
                val rec = GeminiHelpChatModels.AssistantRequestRecord.fromJson(arr.optJSONObject(i)) ?: continue
                val expired = rec.approvalStatus == GeminiHelpChatModels.ActionStatus.APPROVED &&
                    rec.expiresAtMs != null && rec.expiresAtMs > 0L && nowMs >= rec.expiresAtMs
                add(if (expired) rec.copy(approvalStatus = GeminiHelpChatModels.ActionStatus.EXPIRED) else rec)
            }
        }.sortedByDescending { it.createdAtMs }
    }

    @Synchronized
    fun upsertRequestRecord(context: Context, record: GeminiHelpChatModels.AssistantRequestRecord) {
        val existing = listCachedRequests(context).toMutableList()
        val idx = existing.indexOfFirst { it.requestId == record.requestId }
        if (idx >= 0) existing[idx] = record else existing.add(0, record)
        val trimmed = existing.sortedByDescending { it.createdAtMs }.take(MAX_CACHED_REQUESTS)
        val arr = JSONArray().apply { trimmed.forEach { put(it.toJson()) } }
        context.applicationContext
            .getSharedPreferences(PREFS_REQUESTS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_REQUESTS_JSON, arr.toString())
            .apply()
    }

    @Synchronized
    fun replaceSyncedRequests(context: Context, records: List<GeminiHelpChatModels.AssistantRequestRecord>) {
        val merged = linkedMapOf<String, GeminiHelpChatModels.AssistantRequestRecord>()
        records.forEach { merged[it.requestId] = it }
        listCachedRequests(context).forEach { local ->
            if (!merged.containsKey(local.requestId)) merged[local.requestId] = local
        }
        val sorted = merged.values.sortedByDescending { it.createdAtMs }.take(MAX_CACHED_REQUESTS)
        val arr = JSONArray().apply { sorted.forEach { put(it.toJson()) } }
        context.applicationContext
            .getSharedPreferences(PREFS_REQUESTS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_REQUESTS_JSON, arr.toString())
            .apply()
    }

    /**
     * Checks whether a backend-approved temporary permission for [appKeyOrPackage] is currently
     * unexpired in the synced request ledger.
     */
    fun isTemporaryPermissionActiveLocal(context: Context?, appKeyOrPackage: String): Pair<Boolean, String> {
        if (context == null) return false to ""
        val low = appKeyOrPackage.lowercase()
        val key = when {
            "youtube" in low -> "YOUTUBE"
            "instagram" in low -> "INSTAGRAM"
            listOf("music", "spotify", "gaana", "jiosaavn", "samsung_music").any { it in low } -> "MUSIC"
            else -> return false to ""
        }
        val nowMs = System.currentTimeMillis()
        val match = listCachedRequests(context).firstOrNull { rec ->
            rec.actionType == "TEMPORARY_PERMISSION_REQUEST" &&
                rec.approvalStatus == GeminiHelpChatModels.ActionStatus.APPROVED &&
                rec.requestedTarget.equals(key, ignoreCase = true) &&
                (rec.expiresAtMs == null || rec.expiresAtMs <= 0L || rec.expiresAtMs > nowMs)
        } ?: return false to ""
        val remMin = match.expiresAtMs?.let { ((it - nowMs) / 60_000L).coerceAtLeast(1L) }
        val detail = if (remMin != null) "Approved temporary ${key.lowercase()} access ($remMin min remaining)" else match.decisionReason
        return true to detail
    }
}
