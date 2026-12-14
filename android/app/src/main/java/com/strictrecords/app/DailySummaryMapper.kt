@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure, unit-testable mapper transforming saved StrictRecords snapshots and records
 * into the Daily Summary Dashboard UI model without fabricating or altering backend metrics.
 */
object DailySummaryMapper {

    enum class TimelineSlotStatus(val label: String) {
        COMPLETED("Completed"),
        VERIFIED("Verified"),
        PENDING("Pending"),
        MISSED("Missed"),
        REJECTED("Rejected"),
        EXCUSED("Excused"),
        NOT_SCHEDULED("Not scheduled")
    }

    data class ProductivityHero(
        val overallPct: Int,
        val evaluationCategory: String,
        val disciplineClassification: String,
        val gate2Eligible: Boolean,
        val youtubeOverrideWindow: String?,
        val designatedTaufaChatId: String,
        val snapshotHash: String,
        val generatedAt: String,
        val aiProvider: String
    )

    data class KpiSummary(
        val totalStudyMinutes: Int,
        val studyTimeLabel: String,
        val focusSessionsCount: Int,
        val verifiedSessions: Int,
        val scheduledSessions: Int,
        val approvedProofs: Int,
        val missedCheckpoints: Int
    )

    data class StudyCategoryMetric(
        val name: String,
        val completed: Int,
        val total: Int
    ) {
        val isNotScheduled: Boolean get() = total <= 0
        val progressPct: Int get() = if (total > 0) ((completed * 100.0) / total).toInt().coerceIn(0, 100) else 0
        val displayCount: String get() = if (isNotScheduled) "Not scheduled" else "$completed/$total completed"
    }

    data class ProofVerificationSummary(
        val verified: Int,
        val pending: Int,
        val rejected: Int,
        val missed: Int,
        val totalProcessed: Int,
        val ocrCompleted: Int,
        val duplicateWarnings: Int
    )

    data class TimelineSlotItem(
        val id: String,
        val timeRange: String,
        val activityName: String,
        val status: TimelineSlotStatus,
        val hasSubmission: Boolean,
        val submittedAt: String,
        val pointsDelta: Int,
        val validationRule: String,
        val reviewDecision: String,
        val reviewNote: String,
        val evidenceId: String
    )

    data class PointsAnalytics(
        val verifiedScore: Int,
        val provisionalPoints: Int,
        val penalties: Int,
        val earnedPoints: Int,
        val deductedPoints: Int,
        val privilegeLabel: String,
        val privilegeReason: String,
        val eventCount: Int
    )

    data class CoinsAnalytics(
        val availableCoins: Int,
        val currentEligibleBalance: Int,
        val pointsToNextCoin: Int,
        val dateTransactionLines: List<String>
    )

    data class NutritionAnalytics(
        val caloriesDisplay: String,
        val proteinDisplay: String,
        val mealCount: Int,
        val analyzedDishes: Int,
        val confirmedDishes: Int
    )

    data class GymAnalytics(
        val status: String,
        val detail: String
    )

    data class HydrationAnalytics(
        val acceptedChecks: Int,
        val pendingChecks: Int,
        val rejectedChecks: Int,
        val exemptChecks: Int,
        val pointsEarned: Int
    )

    data class DeviceSyncAnalytics(
        val windowsDeviceName: String,
        val pairingStatus: String,
        val lastSyncAt: String,
        val lastSyncError: String,
        val aiStatusLabel: String,
        val isOffline: Boolean
    )

    data class AiEvalAnalytics(
        val summaryText: String,
        val observations: List<String>,
        val recommendations: List<String>,
        val ocrCompleted: Int,
        val duplicateWarnings: Int,
        val designatedTaufaChatId: String,
        val generatedAt: String
    )

    data class AdditionalAnalytics(
        val points: PointsAnalytics?,
        val coins: CoinsAnalytics?,
        val nutrition: NutritionAnalytics?,
        val gym: GymAnalytics?,
        val hydration: HydrationAnalytics?,
        val deviceSync: DeviceSyncAnalytics?,
        val aiEvaluation: AiEvalAnalytics?
    )

    data class WeeklyTrendPoint(
        val date: String,
        val shortLabel: String,
        val productivityPct: Int,
        val verifiedScore: Int,
        val verifiedTasks: Int,
        val scheduledTasks: Int
    )

    data class WeeklyTrendState(
        val points: List<WeeklyTrendPoint>,
        val hasEnoughHistory: Boolean
    )

    data class DailySummaryModel(
        val date: String,
        val formattedDate: String,
        val timezone: String,
        val snapshotVersion: Int,
        val snapshotHash: String,
        val isSavedSnapshot: Boolean,
        val isMissingHistory: Boolean,
        val isEmptyStudyDay: Boolean,
        val canNavigateNext: Boolean,
        val hero: ProductivityHero,
        val kpi: KpiSummary,
        val totalCategoryCompleted: Int,
        val totalCategoryScheduled: Int,
        val categories: List<StudyCategoryMetric>,
        val proofSummary: ProofVerificationSummary,
        val timelineSlots: List<TimelineSlotItem>,
        val analytics: AdditionalAnalytics,
        val weeklyTrend: WeeklyTrendState,
        val formattedReportText: String
    )

    val DEFAULT_HOURLY_SLOTS = listOf(
        "06:00-07:00", "07:00-08:00", "08:00-09:00", "09:00-10:00",
        "10:00-11:00", "11:00-12:00", "12:00-13:00", "13:00-14:00",
        "14:00-15:00", "15:00-16:00", "16:00-17:00", "17:00-18:00",
        "18:00-19:00", "19:00-20:00", "20:00-21:00", "21:00-22:00"
    )

    private const val DESIGNATED_TAUFA_CHAT_ID = "891a3c1e-eed2-460e-bc05-6b8ac94bec5b"

    fun formatReadableDate(dateIso: String, timezoneId: String = "Asia/Kolkata"): String {
        return try {
            val tz = TimeZone.getTimeZone(timezoneId.ifBlank { "Asia/Kolkata" })
            val inFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }
            val outFmt = SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.US).apply { timeZone = tz }
            val dt: Date = inFmt.parse(dateIso) ?: return dateIso
            outFmt.format(dt)
        } catch (_: Exception) {
            dateIso
        }
    }

    fun formatShortDateLabel(dateIso: String, timezoneId: String = "Asia/Kolkata"): String {
        return try {
            val tz = TimeZone.getTimeZone(timezoneId.ifBlank { "Asia/Kolkata" })
            val inFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }
            val outFmt = SimpleDateFormat("dd MMM", Locale.US).apply { timeZone = tz }
            val dt = inFmt.parse(dateIso) ?: return dateIso.takeLast(5)
            outFmt.format(dt)
        } catch (_: Exception) {
            dateIso.takeLast(5)
        }
    }

    fun extractHhMm(raw: String?): String {
        val clean = raw.orEmpty().trim()
        if (clean.isBlank()) return ""
        val afterT = if (clean.contains("T")) clean.substringAfter("T") else clean
        return afterT.take(5)
    }

    fun mapActivityStatus(rawStatus: String?): TimelineSlotStatus {
        val st = rawStatus.orEmpty().trim().uppercase(Locale.ROOT)
        return when {
            st == "COMPLETED" -> TimelineSlotStatus.COMPLETED
            st in setOf("VERIFIED", "APPROVED") -> TimelineSlotStatus.VERIFIED
            st in setOf(
                "PENDING", "SUBMITTED", "VALIDATING", "AI_PROVISIONAL",
                "UNDER_REVIEW", "NEEDS_REVIEW", "DUPLICATE_REVIEW", "ADMIN_REVIEW", "SCHEDULED", "UPCOMING"
            ) -> TimelineSlotStatus.PENDING
            st == "REJECTED" -> TimelineSlotStatus.REJECTED
            st in setOf("EXCUSED", "EXEMPT", "COLLEGE_EXEMPT", "GYM_EXCUSED", "TRAVEL_EXCUSED", "BATH_RESCHEDULED") ->
                TimelineSlotStatus.EXCUSED
            st in setOf("MISSED", "CLOSED") -> TimelineSlotStatus.MISSED
            st.isBlank() -> TimelineSlotStatus.NOT_SCHEDULED
            else -> TimelineSlotStatus.NOT_SCHEDULED
        }
    }

    fun build(
        date: String,
        todayDate: String,
        summaryJson: JSONObject,
        activities: List<DisciplineScoringRules.ScheduledActivityItem>,
        proofReviews: List<JSONObject>,
        scoreEvents: JSONArray,
        trendRows: List<JSONObject> = emptyList(),
        nutritionJson: JSONObject? = null,
        hydrationSummary: DailyHydrationSummary? = null,
        coinsOverview: JSONObject? = null,
        deviceSync: DeviceSyncAnalytics? = null,
        aiProviderName: String = "Taufa AI"
    ): DailySummaryModel {
        val timezone = summaryJson.optString("timezone", "Asia/Kolkata").ifBlank { "Asia/Kolkata" }
        val snapVer = summaryJson.optInt("snapshot_version", 0)
        val snapHash = summaryJson.optString("snapshot_hash", "").take(10)
        val isSavedSnapshot = summaryJson.optBoolean("has_saved_snapshot", snapVer > 0)
        val isMissingHistory = summaryJson.optBoolean("is_missing_history", false)
        val generatedAt = summaryJson.optString("generated_at", "")

        val overview = summaryJson.optJSONObject("activity_overview") ?: JSONObject()
        val prod = summaryJson.optJSONObject("productivity_breakdown") ?: JSONObject()
        val evRev = summaryJson.optJSONObject("evidence_review") ?: JSONObject()
        val scoreAndRewards = summaryJson.optJSONObject("score_and_rewards") ?: JSONObject()

        val scheduledTasks = overview.optInt("scheduled_tasks", activities.size)
        val verifiedTasks = overview.optInt("verified_tasks", 0)
        val awaitingReview = overview.optInt("pending_review", evRev.optInt("awaiting_review", 0))
        val missedTasks = overview.optInt("missed_tasks", 0)
        val adminApproved = evRev.optInt("admin_approved", 0)
        val adminRejected = evRev.optInt("admin_rejected", 0)
        val proofsSubmitted = evRev.optInt("proofs_submitted", 0)
        val ocrCompleted = evRev.optInt("ocr_completed", 0)
        val duplicateWarnings = evRev.optInt("duplicate_warnings", 0)

        val focusSessionsCount = prod.optInt("tracked_focus_sessions", 0)
        val trackedFocusMinutes = prod.optInt("tracked_focus_minutes", 0)

        // Truthful productivity percentage: use backend explicit score if saved, else compute from saved counts (0 if unscheduled).
        val productivityPct = when {
            isMissingHistory -> 0
            summaryJson.has("overall_productivity_pct") ->
                summaryJson.optInt("overall_productivity_pct", 0).coerceIn(0, 100)
            summaryJson.has("productivity_score_pct") ->
                summaryJson.optInt("productivity_score_pct", 0).coerceIn(0, 100)
            scheduledTasks > 0 ->
                ((verifiedTasks.toDouble() / scheduledTasks.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            else -> 0
        }

        val gate2Eligible = scheduledTasks > 0 && productivityPct >= 70
        val evalCategory = when {
            isMissingHistory -> "No saved snapshot for this date"
            scheduledTasks == 0 -> "No scheduled study sessions"
            gate2Eligible -> "High Academic Discipline (≥ 70%)"
            productivityPct >= 40 -> "Moderate Progress ($productivityPct%)"
            else -> "Insufficient Evidence (< 70%)"
        }
        val disciplineClass = when {
            isMissingHistory -> "Missing snapshot"
            scheduledTasks == 0 -> "Unscheduled"
            gate2Eligible -> "Eligible for Gate 2"
            missedTasks > 0 -> "Attention needed ($missedTasks missed)"
            else -> "Pending verification"
        }
        val designatedChat = summaryJson.optString("designated_taufa_chat", DESIGNATED_TAUFA_CHAT_ID)
            .ifBlank { DESIGNATED_TAUFA_CHAT_ID }

        val hrs = trackedFocusMinutes / 60
        val mins = trackedFocusMinutes % 60
        val studyTimeLabel = if (hrs > 0) "${hrs}h ${mins}m" else "${mins}m"

        val kpi = KpiSummary(
            totalStudyMinutes = trackedFocusMinutes,
            studyTimeLabel = studyTimeLabel,
            focusSessionsCount = focusSessionsCount,
            verifiedSessions = verifiedTasks,
            scheduledSessions = scheduledTasks,
            approvedProofs = if (proofReviews.isNotEmpty() || adminApproved > 0) adminApproved else verifiedTasks,
            missedCheckpoints = missedTasks
        )

        // Activity Categorization (Technical/Coding, Aptitude, Reasoning, English, Core Academic Subjects)
        var countTech = 0; var compTech = 0
        var countApt = 0; var compApt = 0
        var countReason = 0; var compReason = 0
        var countEng = 0; var compEng = 0
        var countCore = 0; var compCore = 0
        val doneStatuses = setOf("COMPLETED", "APPROVED", "VERIFIED")

        for (a in activities) {
            val t = a.title.lowercase(Locale.ROOT)
            val st = a.status.uppercase(Locale.ROOT)
            val isDone = st in doneStatuses
            when {
                t.contains("code") || t.contains("coding") || t.contains("python") || t.contains("java") ||
                    t.contains("dsa") || t.contains("project") || t.contains("tech") -> {
                    countTech++; if (isDone) compTech++
                }
                t.contains("aptitude") || t.contains("quant") || t.contains("math") -> {
                    countApt++; if (isDone) compApt++
                }
                t.contains("reason") || t.contains("logic") || t.contains("puzzle") -> {
                    countReason++; if (isDone) compReason++
                }
                t.contains("english") || t.contains("verbal") || t.contains("reading") -> {
                    countEng++; if (isDone) compEng++
                }
                else -> {
                    countCore++; if (isDone) compCore++
                }
            }
        }

        val categories = listOf(
            StudyCategoryMetric("Technical / Coding", compTech, countTech),
            StudyCategoryMetric("Aptitude", compApt, countApt),
            StudyCategoryMetric("Reasoning", compReason, countReason),
            StudyCategoryMetric("English", compEng, countEng),
            StudyCategoryMetric("Core Academic Subjects", compCore, countCore)
        )

        val proofSummary = ProofVerificationSummary(
            verified = kpi.approvedProofs,
            pending = awaitingReview,
            rejected = adminRejected,
            missed = missedTasks,
            totalProcessed = proofsSubmitted,
            ocrCompleted = ocrCompleted,
            duplicateWarnings = duplicateWarnings
        )

        // Chronological Hourly Discipline Timeline (06:00 - 22:00 + any extra non-hourly activities if present)
        val reviewByActivityId = proofReviews.associateBy { it.optString("activity_id") }
        val timelineItems = mutableListOf<TimelineSlotItem>()
        val usedActivityIds = mutableSetOf<String>()

        for (slot in DEFAULT_HOURLY_SLOTS) {
            val slotStart = slot.substringBefore("-")
            val matched = activities.firstOrNull { act ->
                act.title.contains(slot) ||
                    (act.windowStart.startsWith(slotStart) && act.type.contains("HOURLY", ignoreCase = true))
            }
            if (matched != null) {
                usedActivityIds.add(matched.activityId)
                val rev = reviewByActivityId[matched.activityId]
                val status = mapActivityStatus(matched.status)
                val subAt = matched.submittedAt.orEmpty().ifBlank { rev?.optString("submitted_at").orEmpty() }
                val pts = if (matched.points != 0) matched.points else rev?.optInt("points_awarded", 0) ?: 0
                timelineItems.add(
                    TimelineSlotItem(
                        id = matched.activityId.ifBlank { slot },
                        timeRange = slot,
                        activityName = matched.title.ifBlank { "Discipline Check" },
                        status = status,
                        hasSubmission = subAt.isNotBlank() || status in setOf(
                            TimelineSlotStatus.VERIFIED, TimelineSlotStatus.COMPLETED,
                            TimelineSlotStatus.PENDING, TimelineSlotStatus.REJECTED
                        ),
                        submittedAt = subAt,
                        pointsDelta = pts,
                        validationRule = matched.validationRule,
                        reviewDecision = rev?.optString("decision").orEmpty(),
                        reviewNote = rev?.optString("reason_note").orEmpty(),
                        evidenceId = rev?.optString("evidence_id").orEmpty()
                    )
                )
            } else {
                timelineItems.add(
                    TimelineSlotItem(
                        id = "slot_$slot",
                        timeRange = slot,
                        activityName = "Unscheduled Window",
                        status = TimelineSlotStatus.NOT_SCHEDULED,
                        hasSubmission = false,
                        submittedAt = "",
                        pointsDelta = 0,
                        validationRule = "",
                        reviewDecision = "",
                        reviewNote = "",
                        evidenceId = ""
                    )
                )
            }
        }

        // Additional scheduled items (e.g., Wake-Up, Bath, Gym, Study sessions outside hourly window format)
        for (act in activities) {
            if (act.activityId in usedActivityIds) continue
            val rev = reviewByActivityId[act.activityId]
            val status = mapActivityStatus(act.status)
            val startHhMm = extractHhMm(act.windowStart)
            val endHhMm = extractHhMm(act.windowEnd)
            val schedHhMm = extractHhMm(act.scheduledTime)
            val range = when {
                startHhMm.isNotBlank() && endHhMm.isNotBlank() -> "$startHhMm-$endHhMm"
                startHhMm.isNotBlank() -> startHhMm
                schedHhMm.isNotBlank() -> schedHhMm
                else -> "Routine"
            }
            val subAt = act.submittedAt.orEmpty().ifBlank { rev?.optString("submitted_at").orEmpty() }
            val pts = if (act.points != 0) act.points else rev?.optInt("points_awarded", 0) ?: 0
            timelineItems.add(
                TimelineSlotItem(
                    id = act.activityId,
                    timeRange = range,
                    activityName = act.title.ifBlank { act.type },
                    status = status,
                    hasSubmission = subAt.isNotBlank() || status in setOf(
                        TimelineSlotStatus.VERIFIED, TimelineSlotStatus.COMPLETED,
                        TimelineSlotStatus.PENDING, TimelineSlotStatus.REJECTED
                    ),
                    submittedAt = subAt,
                    pointsDelta = pts,
                    validationRule = act.validationRule,
                    reviewDecision = rev?.optString("decision").orEmpty(),
                    reviewNote = rev?.optString("reason_note").orEmpty(),
                    evidenceId = rev?.optString("evidence_id").orEmpty()
                )
            )
        }

        val sortedTimeline = timelineItems.sortedBy { it.timeRange }

        // Additional Analytics — strict snapshot truthfulness
        var earnedPts = 0
        var deductedPts = 0
        for (i in 0 until scoreEvents.length()) {
            val ev = scoreEvents.optJSONObject(i) ?: continue
            val p = ev.optInt("points", 0)
            if (p > 0) earnedPts += p else if (p < 0) deductedPts += kotlin.math.abs(p)
        }
        val pointsAnalytics = if (!isMissingHistory && (scoreAndRewards.length() > 0 || scoreEvents.length() > 0)) {
            PointsAnalytics(
                verifiedScore = scoreAndRewards.optInt("verified_score", 0),
                provisionalPoints = scoreAndRewards.optInt("provisional_points", 0),
                penalties = scoreAndRewards.optInt("penalties", deductedPts),
                earnedPoints = earnedPts,
                deductedPoints = deductedPts,
                privilegeLabel = scoreAndRewards.optString("current_privilege", ""),
                privilegeReason = scoreAndRewards.optString("privilege_reason", ""),
                eventCount = scoreEvents.length()
            )
        } else null

        val coinsAnalytics = coinsOverview?.let { ov ->
            val walletObj = ov.optJSONObject("wallet")
            if (walletObj != null && (ov.optBoolean("success", false) || walletObj.optInt("available_coins", 0) > 0 || walletObj.optInt("current_eligible_points_balance", 0) > 0)) {
                val txArr = ov.optJSONArray("transactions") ?: JSONArray()
                val dateLines = mutableListOf<String>()
                for (i in 0 until txArr.length()) {
                    val tx = txArr.optJSONObject(i) ?: continue
                    val ts = tx.optString("created_at", tx.optString("timestamp", ""))
                    if (ts.startsWith(date) || date == todayDate) {
                        val label = tx.optString("title", tx.optString("type", "Coin Transaction"))
                        val amt = tx.optInt("coins", tx.optInt("amount", 0))
                        dateLines.add("$label (${if (amt >= 0) "+$amt" else "$amt"} coins)")
                    }
                    if (dateLines.size >= 5) break
                }
                CoinsAnalytics(
                    availableCoins = walletObj.optInt("available_coins", 0),
                    currentEligibleBalance = walletObj.optInt("current_eligible_points_balance", 0),
                    pointsToNextCoin = walletObj.optInt("points_to_next_coin", 150),
                    dateTransactionLines = dateLines
                )
            } else null
        }

        val nutritionAnalytics = nutritionJson?.let { nj ->
            val nut = DietHealthDashboardState.computeNutritionSummary(nj)
            val mealsList = listOf(nut.breakfast, nut.lunch, nut.dinner, nut.snacks)
            if (nut.totalDishes > 0 || nut.totalCalHigh > 0.0) {
                NutritionAnalytics(
                    caloriesDisplay = nut.totalCaloriesLabel,
                    proteinDisplay = "${nut.totalProtein.toInt()} g protein",
                    mealCount = mealsList.count { it.dishCount > 0 },
                    analyzedDishes = nut.analyzedDishes,
                    confirmedDishes = mealsList.sumOf { m -> m.dishes.count { it.isConfirmed } }
                )
            } else null
        }

        val gymSt = prod.optString("exercise_gym_status", "")
        val gymAnalytics = if (!isMissingHistory && gymSt.isNotBlank()) {
            GymAnalytics(
                status = gymSt,
                detail = "Morning routine: ${prod.optString("morning_routine_status", "N/A")} · Wake-Up: ${prod.optString("wake_up_status", "N/A")}"
            )
        } else null

        val hydAnalytics = hydrationSummary?.takeIf {
            it.date == date && (it.acceptedChecks + it.pendingChecks + it.rejectedChecks + it.exemptChecks) > 0
        }?.let {
            HydrationAnalytics(
                acceptedChecks = it.acceptedChecks,
                pendingChecks = it.pendingChecks,
                rejectedChecks = it.rejectedChecks,
                exemptChecks = it.exemptChecks,
                pointsEarned = it.pointsEarnedToday
            )
        }

        val obsList = mutableListOf<String>()
        val obsArr = summaryJson.optJSONArray("observations") ?: JSONArray()
        for (i in 0 until obsArr.length()) {
            val s = obsArr.optString(i, "")
            if (s.isNotBlank()) obsList.add(s)
        }
        val recList = mutableListOf<String>()
        val recArr = summaryJson.optJSONArray("recommendations") ?: JSONArray()
        for (i in 0 until recArr.length()) {
            val s = recArr.optString(i, "")
            if (s.isNotBlank()) recList.add(s)
        }
        val summaryTxt = summaryJson.optString("strictbot_summary", "")
        val aiEval = if (summaryTxt.isNotBlank() || obsList.isNotEmpty() || recList.isNotEmpty()) {
            AiEvalAnalytics(
                summaryText = summaryTxt,
                observations = obsList,
                recommendations = recList,
                ocrCompleted = ocrCompleted,
                duplicateWarnings = duplicateWarnings,
                designatedTaufaChatId = designatedChat,
                generatedAt = generatedAt
            )
        } else null

        val trendPoints = trendRows.mapNotNull { row ->
            val d = row.optString("date", "")
            if (d.isBlank()) null
            else WeeklyTrendPoint(
                date = d,
                shortLabel = formatShortDateLabel(d, timezone),
                productivityPct = row.optInt("productivity_pct", 0).coerceIn(0, 100),
                verifiedScore = row.optInt("verified_score", 0),
                verifiedTasks = row.optInt("verified_tasks", 0),
                scheduledTasks = row.optInt("scheduled_tasks", 0)
            )
        }

        val isEmptyStudyDay = !isMissingHistory && scheduledTasks == 0 && activities.isEmpty() && proofsSubmitted == 0

        return DailySummaryModel(
            date = date,
            formattedDate = formatReadableDate(date, timezone),
            timezone = timezone,
            snapshotVersion = snapVer,
            snapshotHash = snapHash,
            isSavedSnapshot = isSavedSnapshot,
            isMissingHistory = isMissingHistory,
            isEmptyStudyDay = isEmptyStudyDay,
            canNavigateNext = date < todayDate,
            hero = ProductivityHero(
                overallPct = productivityPct,
                evaluationCategory = evalCategory,
                disciplineClassification = disciplineClass,
                gate2Eligible = gate2Eligible,
                youtubeOverrideWindow = if (gate2Eligible) "9:40 PM – 10:00 PM IST" else null,
                designatedTaufaChatId = designatedChat,
                snapshotHash = snapHash,
                generatedAt = generatedAt,
                aiProvider = aiProviderName
            ),
            kpi = kpi,
            totalCategoryCompleted = compTech + compApt + compReason + compEng + compCore,
            totalCategoryScheduled = countTech + countApt + countReason + countEng + countCore,
            categories = categories,
            proofSummary = proofSummary,
            timelineSlots = sortedTimeline,
            analytics = AdditionalAnalytics(
                points = pointsAnalytics,
                coins = coinsAnalytics,
                nutrition = nutritionAnalytics,
                gym = gymAnalytics,
                hydration = hydAnalytics,
                deviceSync = deviceSync,
                aiEvaluation = aiEval
            ),
            weeklyTrend = WeeklyTrendState(
                points = trendPoints,
                hasEnoughHistory = trendPoints.size >= 2
            ),
            formattedReportText = summaryJson.optString("formatted_text", "")
        )
    }
}
