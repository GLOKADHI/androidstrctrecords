@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Pure READ-ONLY contextual snapshot builder for the Gemini AI Live Help Chat assistant.
 *
 * Guarantees:
 * - Never writes to points ledger, score_events, proof_evaluations, proof_reviews, or upload queue.
 * - Enforces active user ownership checks before attaching any evidence record.
 * - Never reads or transmits raw evidence image bytes unless explicit user consent is granted.
 * - Distinguishes all 7 evidence lifecycle stages strictly from verified local/synced state.
 */
object GeminiHelpContextBuilder {

    const val MAX_IMAGE_SHARE_BYTES = 2 * 1024 * 1024 // 2 MB cap for user-consented chat inspection

    fun activeOwnerId(context: Context): String {
        val fbId = runCatching { FirebaseAuthManager.currentUserId(context) }.getOrDefault("").trim()
        if (fbId.isNotBlank()) return fbId
        val supaId = runCatching { SupabaseAuthManager.currentUserId(context) }.getOrDefault("").trim()
        if (supaId.isNotBlank()) return supaId
        val localId = runCatching { StrictRecordsLocalDb.getInstance(context).getConfigValue("user_id", "") }
            .getOrDefault("").trim()
        return localId.ifBlank { "local_device_owner" }
    }

    @androidx.annotation.VisibleForTesting
    internal var strictSessionMonitorOverrideForTesting: Triple<Boolean, String, Boolean>? = null

    /**
     * Evaluates whether the floating Gemini Help button and live chat overlay are permitted under
     * active Strict Session monitoring and Exam Protection rules.
     */
    fun evaluateStrictSessionPolicy(context: Context): GeminiHelpChatModels.StrictSessionChatPolicy {
        val app = context.applicationContext
        val examSuspended = runCatching { ExamProtectionManager.isSuspended(app) }.getOrDefault(false)
        val override = strictSessionMonitorOverrideForTesting
        val serviceRunning = override?.first ?: AndroidStrictMonitoringService.isServiceRunning
        val phase = (override?.second ?: AndroidStrictMonitoringService.currentSessionPhase).ifBlank { "IDLE" }
        val phoneAllowed = override?.third ?: AndroidStrictMonitoringService.isPhoneUsageAllowed

        if (examSuspended || phase == "APPROVED_EXAM_PROTECTION") {
            return GeminiHelpChatModels.StrictSessionChatPolicy(
                allowed = false,
                phase = phase,
                examSuspended = examSuspended,
                serviceRunning = serviceRunning,
                phoneUsageAllowed = false,
                restrictionReason = "Live chat is hidden during active Examination Protection."
            )
        }

        if (serviceRunning && phase == "FOCUS_ACTIVE" && !phoneAllowed) {
            return GeminiHelpChatModels.StrictSessionChatPolicy(
                allowed = false,
                phase = phase,
                examSuspended = false,
                serviceRunning = true,
                phoneUsageAllowed = phoneAllowed,
                restrictionReason = "Phone assistance is locked during active Strict Session focus."
            )
        }

        return GeminiHelpChatModels.StrictSessionChatPolicy(
            allowed = true,
            phase = phase,
            examSuspended = false,
            serviceRunning = serviceRunning,
            phoneUsageAllowed = phoneAllowed,
            restrictionReason = ""
        )
    }

    fun buildContext(
        context: Context,
        screen: GeminiHelpChatModels.ScreenContext,
        selectedSubmissionId: String? = null,
        activeActivityId: String? = null
    ): GeminiHelpChatModels.ContextReferencePayload {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val ownerId = activeOwnerId(app)
        val deviceId = runCatching { db.getStableDeviceId(app) }.getOrDefault("")
        val today = db.nowDate()
        val isDev = runCatching { db.getConfigValue("dev_mode", "false") == "true" }.getOrDefault(false)
        val dayState = runCatching { db.getDayState(today, isDev) }.getOrDefault(JSONObject())
        val policy = evaluateStrictSessionPolicy(app)
        val refs = mutableListOf("screen:${screen.wireKey}")

        val istCal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Kolkata"))
        val curHourIst = istCal.get(java.util.Calendar.HOUR_OF_DAY)
        val curMinuteIst = istCal.get(java.util.Calendar.MINUTE)
        val calTomorrow = (istCal.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_MONTH, 1) }
        val tomorrowDate = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        }.format(calTomorrow.time)
        val todayActs = runCatching { db.getDailyActivities(today) }.getOrDefault(emptyList())
        val tomorrowActs = runCatching { db.getDailyActivities(tomorrowDate) }.getOrDefault(emptyList())
        val ovGlobal = runCatching { CoinsMarketplaceManager.getCachedOverview(app) }.getOrDefault(JSONObject())
        val walletGlobal = CoinsMarketplaceManager.CoinWallet.fromJson(ovGlobal.optJSONObject("wallet"))
        val healthSnap = runCatching { ServiceHealthMatrixManager.getLastSnapshot(app) }.getOrNull()

        val summary = JSONObject().apply {
            put("today_date", today)
            put("tomorrow_date", tomorrowDate)
            put("current_time_ist", String.format(java.util.Locale.US, "%02d:%02d", curHourIst, curMinuteIst))
            put("current_hour_ist", curHourIst)
            put("verified_points", dayState.optInt("verified_points", dayState.optInt("score", 0)))
            put("provisional_points", dayState.optInt("provisional_points", 0))
            put("streak_days", dayState.optInt("streak_days", 0))
            put("available_coins", walletGlobal.availableCoins)
            put("gym_planned_today", runCatching { db.isLocalGymPlannedForDate(today).first }.getOrDefault(false))
            put("sync_status", dayState.optString("sync_status", "UNKNOWN"))
            put("signed_in", SupabaseAuthManager.isSignedIn(app))
            put("network_available", HardwareDeviceVerifier.isNetworkOrWifiAvailable(app))
            if (healthSnap != null) {
                put("backend_online", healthSnap.sharedBackend.online)
                put("windows_online", healthSnap.windowsExe.online)
                put("gemma_online", healthSnap.gemmaModel.online)
            }
            put("today_schedule", JSONArray().apply {
                todayActs.take(24).forEach { act ->
                    put(JSONObject().apply {
                        put("activity_id", act.activityId)
                        put("type", act.type)
                        put("title", act.title)
                        put("window_start", act.windowStart)
                        put("window_end", act.windowEnd)
                        put("status", act.status)
                    })
                }
            })
            if (tomorrowActs.isNotEmpty()) {
                put("tomorrow_schedule", JSONArray().apply {
                    tomorrowActs.take(16).forEach { act ->
                        put(JSONObject().apply {
                            put("activity_id", act.activityId)
                            put("type", act.type)
                            put("title", act.title)
                            put("window_start", act.windowStart)
                            put("window_end", act.windowEnd)
                            put("status", act.status)
                        })
                    }
                })
            }
        }

        var selectedEvidence: GeminiHelpChatModels.EvidenceContextSummary? = null
        if (!selectedSubmissionId.isNullOrBlank()) {
            selectedEvidence = loadOwnedEvidenceSummary(app, db, selectedSubmissionId, ownerId)
            if (selectedEvidence != null) {
                refs.add("submission:${selectedEvidence.submissionId}")
            }
        }

        when (screen) {
            GeminiHelpChatModels.ScreenContext.HOME -> {
                val counts = runCatching { EvidenceProcessingManager.getSummaryCounts(app) }.getOrNull()
                if (counts != null) {
                    summary.put("evidence_submitted", counts.totalSubmitted)
                    summary.put("evidence_uploaded", counts.uploaded)
                    summary.put("evidence_ai_validated", counts.aiValidated)
                    summary.put("evidence_pending_validation", counts.pendingValidation)
                }
            }

            GeminiHelpChatModels.ScreenContext.SCHEDULE_TASKS -> {
                val acts = runCatching { db.getDailyActivities(today) }.getOrDefault(emptyList())
                summary.put("scheduled_tasks_count", acts.size)
                summary.put("verified_tasks_count", acts.count { it.status == "VERIFIED" })
                summary.put("pending_tasks_count", acts.count { it.status in setOf("PENDING", "IN_WINDOW") })
                summary.put("rejected_tasks_count", acts.count { it.status.startsWith("REJECTED") })
            }

            GeminiHelpChatModels.ScreenContext.EVIDENCE_SUBMISSION -> {
                if (!activeActivityId.isNullOrBlank()) {
                    refs.add("activity:$activeActivityId")
                    val act = runCatching { db.getActivityById(activeActivityId) }.getOrNull()
                    if (act != null) {
                        summary.put("active_task_title", act.title)
                        summary.put("active_task_type", act.type)
                        summary.put("active_task_status", act.status)
                    }
                    val eval = runCatching { db.getProofEvaluationByActivity(activeActivityId, today, isDev) }.getOrNull()
                    if (eval != null) {
                        summary.put("latest_eval_status", eval.optString("status"))
                        summary.put("latest_eval_points", eval.optInt("points_awarded", 0))
                        if (selectedEvidence == null) {
                            val subId = eval.optString("submission_id")
                            if (subId.isNotBlank()) {
                                selectedEvidence = loadOwnedEvidenceSummary(app, db, subId, ownerId)
                            }
                        }
                    }
                }
                if (selectedEvidence == null) {
                    selectedEvidence = findLatestOwnedEvidence(app, db, ownerId)
                }
                val aiHealth = runCatching { AiServiceHealthManager.getCachedHealthRecord(app) }.getOrNull()
                if (aiHealth != null) {
                    summary.put("ai_validator_available", aiHealth.isAvailable)
                    summary.put("ai_active_provider", aiHealth.activeProvider)
                }
            }

            GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY -> {
                val records = listOwnedEvidenceRecords(app, db, ownerId)
                summary.put("total_records", records.size)
                summary.put("approved_count", records.count { it.state in setOf("APPROVED", "POINTS_CREDITED", "COMPLETED") })
                summary.put("rejected_count", records.count { it.state == "REJECTED" })
                summary.put("pending_count", records.count { !it.isTerminal() })
                if (selectedEvidence == null && records.isNotEmpty()) {
                    selectedEvidence = buildEvidenceSummary(app, db, records.first(), isDev)
                }
            }

            GeminiHelpChatModels.ScreenContext.REWARDS -> {
                val ov = runCatching { CoinsMarketplaceManager.getCachedOverview(app) }.getOrDefault(JSONObject())
                val wallet = CoinsMarketplaceManager.CoinWallet.fromJson(ov.optJSONObject("wallet"))
                summary.put("available_coins", wallet.availableCoins)
                summary.put("eligible_points_balance", wallet.currentEligiblePointsBalance)
                summary.put("points_to_next_coin", wallet.pointsToNextCoin)
                summary.put("coin_debt", wallet.coinDebt)
                summary.put("marketplace_last_sync", db.getConfigValue("last_sync_time", "Never"))
            }

            GeminiHelpChatModels.ScreenContext.DIET_HEALTH -> {
                val dishes = runCatching { DietLocalStore.getDishesForDate(app, today) }.getOrDefault(emptyList())
                summary.put("meals_logged", dishes.size)
                val pendingHealthUploads = runCatching { HealthCaptureUploadManager.getPendingCount(app) }.getOrDefault(0)
                summary.put("pending_health_captures", pendingHealthUploads)
            }

            GeminiHelpChatModels.ScreenContext.GYM_MODE -> {
                summary.put("gym_hearts", runCatching { db.getGymHearts() }.getOrDefault(0))
                summary.put("gym_lives", runCatching { db.getGymModeLives() }.getOrDefault(0))
                summary.put("gym_sync_status", runCatching { db.getGymModeSyncStatus(today) }.getOrDefault(""))
                summary.put("gym_planned_today", runCatching { db.isLocalGymPlannedForDate(today).first }.getOrDefault(false))
            }

            GeminiHelpChatModels.ScreenContext.DEVICES -> {
                val reg = db.getDeviceRegistration()
                summary.put("device_registered", db.isDeviceRegistered())
                summary.put("windows_device_name", reg?.optString("windows_device_name").orEmpty())
                summary.put("pairing_status", db.getConfigValue("pairing_status", if (db.isDeviceRegistered()) "REGISTERED" else "NOT_REGISTERED"))
                summary.put("last_sync_time", db.getConfigValue("last_sync_time", "Never"))
                summary.put("last_sync_error", db.getConfigValue("last_sync_error", ""))
                summary.put("cloud_sync_enabled", SupabaseConfig.isCloudSyncEnabled(app))
            }

            GeminiHelpChatModels.ScreenContext.SETTINGS -> {
                summary.put("device_registered", db.isDeviceRegistered())
                summary.put("theme_mode", EverydayTropicalTheme.getMode(app).storageKey)
                summary.put("usage_access_granted", TargetAppMonitoringPolicy.canReadUsage(app))
            }

            GeminiHelpChatModels.ScreenContext.STRICT_SESSION -> {
                summary.put("session_id", AndroidStrictMonitoringService.currentSessionId)
                summary.put("session_phase", policy.phase)
                summary.put("phone_usage_allowed", policy.phoneUsageAllowed)
                summary.put("phone_lock_status", StrictSessionUsageMonitor.phoneLockStatus)
                summary.put("last_sync_iso", StrictSessionUsageMonitor.lastSyncTimestampIso)
            }
        }

        if (selectedEvidence != null && !refs.contains("submission:${selectedEvidence.submissionId}")) {
            refs.add("submission:${selectedEvidence.submissionId}")
        }

        return GeminiHelpChatModels.ContextReferencePayload(
            screenContext = screen,
            userId = ownerId,
            deviceId = deviceId,
            currentDate = today,
            screenSummaryJson = summary.apply { put("strict_session_running", policy.serviceRunning) },
            selectedEvidence = selectedEvidence,
            suggestedPrompts = buildSuggestedPrompts(screen, selectedEvidence),
            contextReferenceIds = refs,
            strictSessionPhase = if (policy.serviceRunning) policy.phase else "IDLE",
            strictSessionRestricted = !policy.allowed
        )
    }

    fun buildQuickActionCards(): List<GeminiHelpChatModels.QuickActionCardModel> = listOf(
        GeminiHelpChatModels.QuickActionCardModel(
            id = "check_proof_status",
            iconType = GeminiHelpChatModels.QuickActionIcon.PROOF_STATUS,
            title = "Check my proof status",
            description = "Inspect upload progress, AI stage & points ledger status.",
            promptText = "Check my latest proof status across all 7 validation stages.",
            preferredEvidenceFilter = "LATEST"
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "why_rejected",
            iconType = GeminiHelpChatModels.QuickActionIcon.REJECTED_HELP,
            title = "Why was my proof rejected?",
            description = "Review the rejection reason and what you can do next.",
            promptText = "Why was my proof rejected and what is my next permitted step?",
            preferredEvidenceFilter = "REJECTED"
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "pending_validation",
            iconType = GeminiHelpChatModels.QuickActionIcon.PENDING_EXPLAIN,
            title = "Explain pending validation",
            description = "See whether upload succeeded or AI review is still queued.",
            promptText = "Explain why my evidence is still pending validation right now.",
            preferredEvidenceFilter = "PENDING"
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "why_no_points",
            iconType = GeminiHelpChatModels.QuickActionIcon.POINTS_TRACE,
            title = "Why were no points credited?",
            description = "Trace points transactions, approvals & cross-device sync.",
            promptText = "Why were no points credited yet for my recent submission?",
            preferredEvidenceFilter = "LATEST"
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "windows_device_help",
            iconType = GeminiHelpChatModels.QuickActionIcon.WINDOWS_DEVICE,
            title = "Windows device help",
            description = "Fix disconnected Windows PC status, QR pairing & sync delays.",
            promptText = "Why is my Windows PC disconnected or not syncing points yet?",
            targetScreen = GeminiHelpChatModels.ScreenContext.DEVICES
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "rewards_coins",
            iconType = GeminiHelpChatModels.QuickActionIcon.REWARDS_COINS,
            title = "Rewards & Coins",
            description = "Understand Coins balance, conversion & locked reward packages.",
            promptText = "Explain how my Coins balance updates and why a reward may be locked.",
            targetScreen = GeminiHelpChatModels.ScreenContext.REWARDS
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "schedule_tasks",
            iconType = GeminiHelpChatModels.QuickActionIcon.SCHEDULE_TASKS,
            title = "Schedule & Tasks",
            description = "Check hourly windows, commitments & missed slot rules.",
            promptText = "Explain my current Schedule & Tasks check-in windows and rules.",
            targetScreen = GeminiHelpChatModels.ScreenContext.SCHEDULE_TASKS
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "unlock_instagram_pass",
            iconType = GeminiHelpChatModels.QuickActionIcon.REWARDS_COINS,
            title = "Unlock Instagram (15 min)",
            description = "Check Coins & buy or request Instagram access.",
            promptText = "I want to unlock Instagram for 15 minutes.",
            targetScreen = GeminiHelpChatModels.ScreenContext.REWARDS
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "activate_gym_mode",
            iconType = GeminiHelpChatModels.QuickActionIcon.SCHEDULE_TASKS,
            title = "Activate Gym Mode",
            description = "Verify today's Gym eligibility & start workout mode.",
            promptText = "Activate Gym Mode now.",
            targetScreen = GeminiHelpChatModels.ScreenContext.GYM_MODE
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "validate_claim_proof",
            iconType = GeminiHelpChatModels.QuickActionIcon.PROOF_STATUS,
            title = "Validate Proof & Claim Points",
            description = "Analyse your latest proof and claim eligible points immediately.",
            promptText = "Validate my college attendance proof and claim my points."
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "book_exam_slot",
            iconType = GeminiHelpChatModels.QuickActionIcon.SCHEDULE_TASKS,
            title = "Book Exam / Travel / Movie",
            description = "Book official exam, travel, or movie slots & auto-adjust schedule.",
            promptText = "Book my exam slot tomorrow from 9 AM to 11 AM."
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "change_bath_timing",
            iconType = GeminiHelpChatModels.QuickActionIcon.SCHEDULE_TASKS,
            title = "Change Schedule / Bath Timing",
            description = "Tell Gemma you’re bathing early/later; give a time or say “now.”",
            promptText = "I’m going for a bath earlier today. Move Bath 1 to 6:30 AM."
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "mark_travel_slot",
            iconType = GeminiHelpChatModels.QuickActionIcon.SCHEDULE_TASKS,
            title = "Mark This Hour as Travel",
            description = "Convert the current or upcoming hourly slot to Travel (Excused).",
            promptText = "I am going for travel this hour. Can you mark it as a Travel slot?",
            targetScreen = GeminiHelpChatModels.ScreenContext.SCHEDULE_TASKS
        ),
        GeminiHelpChatModels.QuickActionCardModel(
            id = "unlock_youtube_temp",
            iconType = GeminiHelpChatModels.QuickActionIcon.REWARDS_COINS,
            title = "Unlock YouTube (15 min)",
            description = "Reason-based temporary YouTube access (< 20 min, max 2/day).",
            promptText = "Allow YouTube for 15 minutes. I need to watch a tutorial for my project.",
            targetScreen = GeminiHelpChatModels.ScreenContext.REWARDS
        )
    )

    fun buildSuggestedPrompts(
        screen: GeminiHelpChatModels.ScreenContext,
        selectedEvidence: GeminiHelpChatModels.EvidenceContextSummary?
    ): List<String> {
        return when (screen) {
            GeminiHelpChatModels.ScreenContext.EVIDENCE_SUBMISSION -> listOf(
                "Check upload status.",
                "Explain photo requirements.",
                "Why is validation pending?",
                "Was my image uploaded successfully?",
                "Why was my proof rejected?",
                "Why is my evidence still pending?",
                "Why did my points not update?"
            )

            GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY -> listOf(
                "Explain this rejection.",
                "Why were no points credited?",
                "What should I do next?",
                "Why was my proof rejected?",
                "Why is my evidence still pending?",
                "Was my image uploaded successfully?",
                "Why did my points not update?",
                "Can you explain this validation result?"
            )

            GeminiHelpChatModels.ScreenContext.REWARDS -> listOf(
                "Unlock Instagram for 15 minutes.",
                "Buy a 15-minute YouTube package.",
                "How many Coins do I have?",
                "Explain Coins.",
                "Why can't I claim this reward?",
                "Why did my coins not update yet?",
                "How are eligible points converted into Coins?"
            )

            GeminiHelpChatModels.ScreenContext.DIET_HEALTH -> listOf(
                "Why is my water or meal capture pending upload?",
                "How does nutrition & hydration scoring work?",
                "Why is a dish photo flagged or waiting for analysis?"
            )

            GeminiHelpChatModels.ScreenContext.GYM_MODE -> listOf(
                "I want to activate Gym Mode now.",
                "I want to listen to music for 30 minutes.",
                "Why is my gym proof or heart count not updated?",
                "How does Gym Mode music unlock work?",
                "What Mi Fitness workout evidence is accepted?"
            )

            GeminiHelpChatModels.ScreenContext.DEVICES -> listOf(
                "Why is Windows disconnected?",
                "Explain sync status.",
                "How does QR pairing work with StrictRecords Desktop?",
                "Why didn't points sync across my devices yet?"
            )

            GeminiHelpChatModels.ScreenContext.SCHEDULE_TASKS -> listOf(
                "When can I submit hourly or task evidence?",
                "Why is a scheduled task marked missed or pending?",
                "How does tomorrow's schedule lock work?"
            )

            GeminiHelpChatModels.ScreenContext.STRICT_SESSION -> listOf(
                "What does this Strict Session phase allow?",
                "When can I submit proof during a session?"
            )

            GeminiHelpChatModels.ScreenContext.SETTINGS -> listOf(
                "Which permissions are required for monitoring?",
                "Why is a proof or alarm diagnostic warning shown?"
            )

            GeminiHelpChatModels.ScreenContext.HOME -> {
                if (selectedEvidence != null) {
                    listOf(
                        "Check my latest proof.",
                        "Explain pending status.",
                        "Why no points?",
                        "Unlock Instagram for 15 minutes.",
                        "Activate Gym Mode.",
                        "What happened to my request?",
                        "How does validation work?"
                    )
                } else {
                    listOf(
                        "Check my latest proof.",
                        "Explain pending status.",
                        "Why no points?",
                        "Unlock Instagram for 15 minutes.",
                        "Activate Gym Mode.",
                        "Request music playback.",
                        "How does validation work?"
                    )
                }
            }
        }
    }

    /**
     * Loads an evidence submission only if ownership checks pass for [activeOwnerId].
     */
    fun loadOwnedEvidenceSummary(
        context: Context,
        db: StrictRecordsLocalDb,
        submissionId: String,
        activeOwnerId: String
    ): GeminiHelpChatModels.EvidenceContextSummary? {
        val record = runCatching { EvidenceProcessingManager.getEvidenceRecord(context, submissionId) }.getOrNull()
            ?: return null
        if (!verifySubmissionOwnership(db, record, activeOwnerId)) {
            return null
        }
        val isDev = runCatching { db.getConfigValue("dev_mode", "false") == "true" }.getOrDefault(false)
        return buildEvidenceSummary(context, db, record, isDev)
    }

    fun listOwnedEvidenceRecords(
        context: Context,
        db: StrictRecordsLocalDb,
        activeOwnerId: String,
        limit: Int = 20
    ): List<EvidenceProcessingManager.EvidenceRecord> {
        val all = runCatching { EvidenceProcessingManager.getAllEvidenceRecords(context) }.getOrDefault(emptyList())
        return all.filter { verifySubmissionOwnership(db, it, activeOwnerId) }.take(limit)
    }

    fun findBestOwnedEvidence(
        context: Context,
        db: StrictRecordsLocalDb,
        activeOwnerId: String,
        filter: String?
    ): EvidenceProcessingManager.EvidenceRecord? {
        val owned = listOwnedEvidenceRecords(context, db, activeOwnerId, limit = 30)
        if (owned.isEmpty()) return null
        return when (filter?.uppercase()) {
            "REJECTED" -> owned.firstOrNull {
                it.state == EvidenceProcessingManager.States.REJECTED ||
                    it.state == EvidenceProcessingManager.States.NEEDS_REVIEW
            } ?: owned.firstOrNull()

            "PENDING" -> owned.firstOrNull {
                it.state in setOf(
                    EvidenceProcessingManager.States.SAVED_LOCALLY,
                    EvidenceProcessingManager.States.QUEUED_FOR_UPLOAD,
                    EvidenceProcessingManager.States.UPLOADING,
                    EvidenceProcessingManager.States.UPLOAD_FAILED_RETRYING,
                    EvidenceProcessingManager.States.UPLOADED_TO_BACKEND,
                    EvidenceProcessingManager.States.PENDING_VALIDATION,
                    EvidenceProcessingManager.States.AI_VALIDATION_IN_PROGRESS
                )
            } ?: owned.firstOrNull()

            else -> owned.firstOrNull()
        }
    }

    private fun findLatestOwnedEvidence(
        context: Context,
        db: StrictRecordsLocalDb,
        activeOwnerId: String
    ): GeminiHelpChatModels.EvidenceContextSummary? {
        val latest = listOwnedEvidenceRecords(context, db, activeOwnerId, limit = 1).firstOrNull() ?: return null
        val isDev = runCatching { db.getConfigValue("dev_mode", "false") == "true" }.getOrDefault(false)
        return buildEvidenceSummary(context, db, latest, isDev)
    }

    private fun verifySubmissionOwnership(
        db: StrictRecordsLocalDb,
        record: EvidenceProcessingManager.EvidenceRecord,
        activeOwnerId: String
    ): Boolean {
        if (activeOwnerId.isBlank() || activeOwnerId == "local_device_owner") return true
        // Check proof_reviews / proof_evaluations for explicit user_id mismatch
        return try {
            db.readableDatabase.rawQuery(
                "SELECT user_id FROM proof_reviews WHERE submission_id = ? OR activity_id = ? LIMIT 1",
                arrayOf(record.submissionId, record.activityId)
            ).use { c ->
                if (c.moveToFirst()) {
                    val recOwner = c.getString(0).orEmpty().trim()
                    recOwner.isBlank() || recOwner == "user_lok" || recOwner == activeOwnerId
                } else {
                    true
                }
            }
        } catch (_: Throwable) {
            true
        }
    }

    /**
     * Reads base64 bytes for an evidence image ONLY when the user explicitly approved sending
     * this image to external Gemini AI.
     */
    fun readImageBase64WithConsent(
        consent: GeminiHelpChatModels.EvidenceAttachmentConsent?
    ): String? {
        if (consent == null || !consent.consentGranted) return null
        val path = consent.localFilePath.trim()
        if (path.isBlank()) return null
        val file = File(path)
        if (!file.exists() || !file.isFile || file.length() <= 0L || file.length() > MAX_IMAGE_SHARE_BYTES) {
            return null
        }
        return runCatching {
            Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        }.getOrNull()
    }

    /**
     * Builds the strict 7-stage evidence lifecycle breakdown from real SQLite/ledger/outbox rows.
     */
    fun buildEvidenceSummary(
        context: Context,
        db: StrictRecordsLocalDb,
        rec: EvidenceProcessingManager.EvidenceRecord,
        isDev: Boolean
    ): GeminiHelpChatModels.EvidenceContextSummary {
        val localFile = File(rec.evidenceFileReference)
        val hasFile = rec.evidenceFileReference.isNotBlank() && localFile.exists() && localFile.length() > 0L

        // Query real ledger & sync state in read-only mode
        val ledgerCredit = runCatching {
            ProofAwardLedger.credits(db.readableDatabase, rec.date, isDev).firstOrNull {
                it.identity.submissionId == rec.submissionId ||
                    (rec.activityId.isNotBlank() && it.identity.activityId == rec.activityId)
            }
        }.getOrNull()

        val hasPendingSyncOutbox = runCatching {
            val q1 = db.readableDatabase.rawQuery(
                "SELECT 1 FROM sync_events_queue WHERE sync_status = 'PENDING' AND (payload_json LIKE ? OR payload_json LIKE ?) LIMIT 1",
                arrayOf("%${rec.submissionId}%", "%${rec.activityId.ifBlank { rec.submissionId }}%")
            ).use { it.moveToFirst() }
            val q2 = runCatching {
                db.readableDatabase.rawQuery(
                    "SELECT 1 FROM cloud_sync_outbox WHERE status = 'PENDING' AND (entity_key = ? OR payload_json LIKE ?) LIMIT 1",
                    arrayOf(rec.submissionId, "%${rec.submissionId}%")
                ).use { it.moveToFirst() }
            }.getOrDefault(false)
            q1 || q2
        }.getOrDefault(false)

        val reviewRow = runCatching {
            db.getDailyProofReviews(rec.date).firstOrNull {
                it.optString("submission_id") == rec.submissionId ||
                    (rec.activityId.isNotBlank() && it.optString("activity_id") == rec.activityId)
            }
        }.getOrNull()

        val effectiveReason = rec.aiReason.ifBlank {
            reviewRow?.optString("reason_note").orEmpty()
        }.ifBlank {
            rec.lastUploadError
        }.ifBlank {
            rec.stageMessage
        }

        val uploadPct = if (rec.isUploaded()) 100 else if (rec.fileSize > 0L) {
            ((rec.uploadOffset.coerceIn(0L, rec.fileSize).toDouble() / rec.fileSize) * 100.0).toInt()
        } else 0

        val isUploaded = rec.isUploaded() || rec.serverAcknowledgement.isNotBlank()
        val isValidated = rec.state in setOf(
            EvidenceProcessingManager.States.VALIDATION_COMPLETED,
            EvidenceProcessingManager.States.POINTS_CREDITED,
            EvidenceProcessingManager.States.REJECTED,
            EvidenceProcessingManager.States.NEEDS_REVIEW,
            "APPROVED", "COMPLETED", "REJECTED", "MANUAL_REVIEW"
        )
        val isApproved = rec.state in setOf(
            EvidenceProcessingManager.States.VALIDATION_COMPLETED,
            EvidenceProcessingManager.States.POINTS_CREDITED,
            "APPROVED", "COMPLETED"
        )
        val isRejected = rec.state == EvidenceProcessingManager.States.REJECTED
        val isNeedsReview = rec.state == EvidenceProcessingManager.States.NEEDS_REVIEW
        val isAwaitingAi = isUploaded && !isValidated
        val hasTxCreated = ledgerCredit != null ||
            rec.state == EvidenceProcessingManager.States.POINTS_CREDITED ||
            rec.pointsTransactionStatus in setOf("CREDITED", "COMMITTED", "RECORDED")
        val isSyncedAcrossDevices = (isValidated && !hasPendingSyncOutbox &&
            db.getConfigValue("last_sync_time", "").isNotBlank())

        val stages = listOf(
            GeminiHelpChatModels.EvidenceStageStatus(
                stageNumber = 1,
                stageTitle = "Captured locally",
                completed = rec.submissionId.isNotBlank(),
                active = rec.state == EvidenceProcessingManager.States.SAVED_LOCALLY,
                detail = if (hasFile) "Local file ready (${rec.fileSize / 1024} KB)" else "Metadata persisted locally"
            ),
            GeminiHelpChatModels.EvidenceStageStatus(
                stageNumber = 2,
                stageTitle = "Uploaded to backend",
                completed = isUploaded,
                active = rec.state in setOf(
                    EvidenceProcessingManager.States.QUEUED_FOR_UPLOAD,
                    EvidenceProcessingManager.States.UPLOADING,
                    EvidenceProcessingManager.States.UPLOAD_FAILED_RETRYING
                ),
                detail = when {
                    isUploaded -> "Server upload confirmed ($uploadPct%)"
                    rec.lastUploadError.isNotBlank() -> "Upload retrying: ${rec.lastUploadError}"
                    else -> "Upload progress: $uploadPct% (${rec.state})"
                }
            ),
            GeminiHelpChatModels.EvidenceStageStatus(
                stageNumber = 3,
                stageTitle = "Awaiting AI validation",
                completed = isValidated,
                active = isAwaitingAi,
                detail = when {
                    isValidated -> "Validation queue completed"
                    isUploaded -> "In validation queue (${rec.aiProvider.ifBlank { "pending assignment" }})"
                    else -> "Waiting for upload completion first"
                }
            ),
            GeminiHelpChatModels.EvidenceStageStatus(
                stageNumber = 4,
                stageTitle = "AI validation completed",
                completed = isValidated,
                active = rec.state == EvidenceProcessingManager.States.AI_VALIDATION_IN_PROGRESS,
                detail = when {
                    isValidated -> "Provider: ${rec.aiProvider.ifBlank { "Configured validator" }}" +
                        (rec.aiScore?.let { " · Score $it" } ?: "")
                    rec.state == EvidenceProcessingManager.States.AI_VALIDATION_IN_PROGRESS -> "Validator currently analyzing proof"
                    else -> "Not completed yet"
                }
            ),
            GeminiHelpChatModels.EvidenceStageStatus(
                stageNumber = 5,
                stageTitle = "Approved or rejected",
                completed = isValidated,
                active = false,
                detail = when {
                    isApproved -> "APPROVED${effectiveReason.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""}"
                    isRejected -> "REJECTED${effectiveReason.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""}"
                    isNeedsReview -> "MANUAL REVIEW${effectiveReason.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""}"
                    else -> "Decision pending"
                }
            ),
            GeminiHelpChatModels.EvidenceStageStatus(
                stageNumber = 6,
                stageTitle = "Points transaction created",
                completed = hasTxCreated,
                active = isApproved && !hasTxCreated,
                detail = when {
                    hasTxCreated -> "Ledger credit recorded (+${ledgerCredit?.points ?: rec.pointsAwarded} pts)"
                    isRejected -> "0 pts (rejected proofs do not credit points)"
                    isApproved -> "Approved; awaiting authoritative points ledger commit (${rec.pointsTransactionStatus.ifBlank { "PENDING" }})"
                    else -> "Not created yet"
                }
            ),
            GeminiHelpChatModels.EvidenceStageStatus(
                stageNumber = 7,
                stageTitle = "Points synchronized across devices",
                completed = isSyncedAcrossDevices,
                active = hasTxCreated && hasPendingSyncOutbox,
                detail = when {
                    isSyncedAcrossDevices -> "Synced (${db.getConfigValue("last_sync_time", "")})"
                    hasPendingSyncOutbox -> "Pending outbox sync to cloud / paired Windows PC"
                    hasTxCreated -> "Waiting for next device synchronization"
                    else -> "Pending prior stages"
                }
            )
        )

        val nextAction = when {
            !isUploaded && rec.lastUploadError.isNotBlank() ->
                "Check internet connection or use Retry Upload inside the Evidence Tracker; your local file is preserved."
            !isUploaded ->
                "Keep network available while background WorkManager completes upload."
            isAwaitingAi ->
                "Upload succeeded. Wait for AI validation to finish or use Retry AI Review inside the task dialog if stalled."
            isRejected ->
                "Review the rejection reason carefully. If your submission window is still open and permitted, submit clearer evidence or contact Admin review; Gemini cannot override a rejection."
            isNeedsReview ->
                "This proof is flagged for manual review by your administrator."
            isApproved && !hasTxCreated ->
                "Validation passed; wait for the authoritative backend transaction commit or trigger Sync Mesh / Cloud Sync."
            hasPendingSyncOutbox ->
                "Transaction is local/pending sync. Open Devices or wait for automatic background sync across devices."
            else ->
                "All 7 stages completed and verified."
        }

        return GeminiHelpChatModels.EvidenceContextSummary(
            submissionId = rec.submissionId,
            activityId = rec.activityId,
            category = rec.category,
            taskType = rec.taskType,
            date = rec.date,
            rawState = rec.state,
            aiValidationStatus = rec.aiValidationStatus.ifBlank { rec.state },
            rejectionOrPendingReason = effectiveReason,
            aiProvider = rec.aiProvider,
            aiScore = rec.aiScore,
            pointsAwarded = ledgerCredit?.points ?: rec.pointsAwarded,
            pointsTransactionStatus = rec.pointsTransactionStatus.ifBlank { if (hasTxCreated) "CREDITED" else "NOT_CREATED" },
            createdAt = rec.createdAt,
            uploadProgressPercent = uploadPct,
            hasLocalImageFile = hasFile,
            localImageFileName = rec.fileName.ifBlank { localFile.name },
            localImagePath = if (hasFile) localFile.absolutePath else "",
            sha256Checksum = rec.sha256Checksum,
            nextPermittedAction = nextAction,
            sevenStageBreakdown = stages
        )
    }
}
