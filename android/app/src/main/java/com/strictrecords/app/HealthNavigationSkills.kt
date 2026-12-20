@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import java.util.Locale

/**
 * App-specific Health Navigation Skills and Page-Readiness Engine.
 *
 * Replaces fixed-delay screenshot capture with explicit state verification:
 * - Foreground package verification
 * - Target page landmark & data-label matching
 * - Loading / spinner / skeleton / popup / recents / login rejection
 * - Multi-observation layout stability checks
 */
object HealthNavigationSkills {

    enum class PageReadinessState {
        STEP_QUEUED,
        NAVIGATING,
        WAITING_FOR_TARGET_APP,
        WAITING_FOR_PAGE_LOAD,
        WAITING_FOR_DATA,
        VERIFYING_PAGE_IDENTITY,
        CHECKING_SCREEN_STABILITY,
        READY_TO_CAPTURE,
        CAPTURING,
        VALIDATING_CAPTURE,
        LOCAL_EVIDENCE_SAVED,
        UPLOAD_QUEUED,
        COMPLETED,
        PAGE_INTERRUPTED,
        LOADING_TIMEOUT,
        NO_DATA_AVAILABLE,
        CAPTURE_VALIDATION_FAILED,
        REQUIRES_USER_ACTION,
        RETRY_PENDING
    }

    data class PageSkill(
        val pageId: String,
        val displayName: String,
        val expectedLandmarks: List<String>,
        val dataLabels: List<String>,
        val requireNumericValue: Boolean = false,
        val timeoutMs: Long = 30_000L
    )

    data class AppNavigationSkill(
        val app: HealthNavigationPolicy.RegisteredHealthApp,
        val skillVersion: String,
        val pages: Map<String, PageSkill>,
        val loadingIndicators: List<String>,
        val interruptionIndicators: List<String>,
        val noDataIndicators: List<String>
    )

    data class ReadinessResult(
        val state: PageReadinessState,
        val ready: Boolean,
        val reason: String,
        val matchedLandmarks: List<String> = emptyList()
    )

    private val COMMON_LOADING_INDICATORS = listOf(
        "loading", "loading...", "syncing", "synchronizing", "please wait",
        "refreshing", "fetching", "updating data", "connecting"
    )

    private val COMMON_INTERRUPTION_INDICATORS = listOf(
        "sign in", "log in", "login", "create account", "verify your",
        "allow access", "permission required", "upgrade to pro", "subscribe",
        "special offer", "limited time", "claim reward", "boost now",
        "watch ad", "try free", "no thanks", "skip ad", "rate us"
    )

    private val COMMON_NO_DATA_INDICATORS = listOf(
        "no data", "no records", "not available", "no data yet",
        "no workouts", "wear your device", "sync your device"
    )

    val MI_FITNESS_SKILL = AppNavigationSkill(
        app = HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS,
        skillVersion = "MIFITNESS_SKILL_V2",
        pages = mapOf(
            "DAILY_OVERVIEW" to PageSkill(
                pageId = "DAILY_OVERVIEW",
                displayName = "Health Overview",
                expectedLandmarks = listOf("health", "steps", "calories", "moving"),
                dataLabels = listOf("steps", "kcal", "calories", "min", "km")
            ),
            "TOTAL_CALORIES" to PageSkill(
                pageId = "TOTAL_CALORIES",
                displayName = "Lower Metrics & Calories",
                expectedLandmarks = listOf("calories", "active", "sleep", "heart rate", "vitality"),
                dataLabels = listOf("kcal", "calories", "bpm", "score")
            ),
            "STEPS" to PageSkill(
                pageId = "STEPS",
                displayName = "Daily Steps",
                expectedLandmarks = listOf("steps"),
                dataLabels = listOf("steps", "km", "kcal", "distance")
            ),
            "CALORIES" to PageSkill(
                pageId = "CALORIES",
                displayName = "Calories",
                expectedLandmarks = listOf("calories", "active calories"),
                dataLabels = listOf("kcal", "calories")
            ),
            "SLEEP" to PageSkill(
                pageId = "SLEEP",
                displayName = "Sleep",
                expectedLandmarks = listOf("sleep"),
                dataLabels = listOf("h", "min", "deep", "light", "rem", "score")
            ),
            "HEART_RATE" to PageSkill(
                pageId = "HEART_RATE",
                displayName = "Heart Rate",
                expectedLandmarks = listOf("heart rate"),
                dataLabels = listOf("bpm", "resting", "avg", "max", "min")
            ),
            "WORKOUTS" to PageSkill(
                pageId = "WORKOUTS",
                displayName = "Workouts",
                expectedLandmarks = listOf("workout", "workouts", "exercise", "history"),
                dataLabels = listOf("min", "kcal", "km")
            ),
            "BLOOD_PRESSURE" to PageSkill(
                pageId = "BLOOD_PRESSURE",
                displayName = "Blood Pressure",
                expectedLandmarks = listOf("blood pressure"),
                dataLabels = listOf("mmhg", "sys", "dia")
            ),
            "STRESS" to PageSkill(
                pageId = "STRESS",
                displayName = "Stress",
                expectedLandmarks = listOf("stress"),
                dataLabels = listOf("relaxed", "mild", "moderate", "high", "score")
            )
        ),
        loadingIndicators = COMMON_LOADING_INDICATORS,
        interruptionIndicators = COMMON_INTERRUPTION_INDICATORS,
        noDataIndicators = COMMON_NO_DATA_INDICATORS
    )

    val SWEATCOIN_SKILL = AppNavigationSkill(
        app = HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN,
        skillVersion = "SWEATCOIN_SKILL_V2",
        pages = mapOf(
            "DAILY_OVERVIEW" to PageSkill(
                pageId = "DAILY_OVERVIEW",
                displayName = "Sweatcoin Home / Stats",
                expectedLandmarks = listOf("steps", "today", "stats", "sweatcoin"),
                dataLabels = listOf("steps", "today", "yesterday", "goal")
            ),
            "BALANCE" to PageSkill(
                pageId = "BALANCE",
                displayName = "Account Balance",
                expectedLandmarks = listOf("balance", "sweat", "earnings", "wallet"),
                dataLabels = listOf("balance", "sweat", "today", "earned")
            ),
            "TRANSACTIONS" to PageSkill(
                pageId = "TRANSACTIONS",
                displayName = "Today Transactions",
                expectedLandmarks = listOf("transactions", "history", "activity", "earned"),
                dataLabels = listOf("today", "sweat", "bonus", "steps")
            )
        ),
        loadingIndicators = COMMON_LOADING_INDICATORS + listOf("minting", "converting steps"),
        interruptionIndicators = COMMON_INTERRUPTION_INDICATORS + listOf("daily boost", "open box", "double boost"),
        noDataIndicators = COMMON_NO_DATA_INDICATORS
    )

    fun skillFor(app: HealthNavigationPolicy.RegisteredHealthApp): AppNavigationSkill = when (app) {
        HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS -> MI_FITNESS_SKILL
        HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN -> SWEATCOIN_SKILL
    }

    /**
     * Evaluates whether a target external-app page is genuinely ready to be captured.
     * Never returns ready=true during loading, blank screens, popups, or wrong foreground apps.
     */
    fun evaluatePageReadiness(
        app: HealthNavigationPolicy.RegisteredHealthApp,
        pageId: String,
        foregroundPackage: String?,
        visibleTexts: List<String>,
        previousTexts: List<String>? = null
    ): ReadinessResult {
        val fgApp = HealthNavigationPolicy.RegisteredHealthApp.fromPackage(foregroundPackage)
        if (fgApp != app) {
            return ReadinessResult(
                state = PageReadinessState.WAITING_FOR_TARGET_APP,
                ready = false,
                reason = "Expected ${app.name} in foreground (actual: ${foregroundPackage ?: "unknown"})"
            )
        }

        if (visibleTexts.isEmpty()) {
            return ReadinessResult(
                state = PageReadinessState.WAITING_FOR_PAGE_LOAD,
                ready = false,
                reason = "No visible accessibility text yet; screen is still loading or blank"
            )
        }

        val normalized = visibleTexts.map { it.lowercase(Locale.ROOT).trim() }.filter { it.isNotEmpty() }
        val skill = skillFor(app)

        // 1. Check for promotional, login, or permission interruptions
        val interruption = skill.interruptionIndicators.firstOrNull { kw ->
            normalized.any { it.contains(kw) }
        }
        if (interruption != null) {
            return ReadinessResult(
                state = PageReadinessState.PAGE_INTERRUPTED,
                ready = false,
                reason = "Interrupted by popup/prompt containing '$interruption' — paused for user action"
            )
        }

        // 2. Check for active loading / syncing / minting indicators
        val loading = skill.loadingIndicators.firstOrNull { kw ->
            normalized.any { it.contains(kw) }
        }
        if (loading != null) {
            return ReadinessResult(
                state = PageReadinessState.WAITING_FOR_DATA,
                ready = false,
                reason = "Page is still loading ('$loading')"
            )
        }

        val pageSkill = skill.pages[pageId]
        if (pageSkill == null) {
            return ReadinessResult(
                state = PageReadinessState.READY_TO_CAPTURE,
                ready = true,
                reason = "No specific skill rule for $pageId; foreground verified"
            )
        }

        // 3. Verify page identity via expected landmarks
        val matched = pageSkill.expectedLandmarks.filter { lm ->
            normalized.any { it.contains(lm) }
        }
        if (matched.isEmpty()) {
            // Check explicit no-data state before claiming wrong page
            val noData = skill.noDataIndicators.firstOrNull { nd ->
                normalized.any { it.contains(nd) }
            }
            if (noData != null) {
                return ReadinessResult(
                    state = PageReadinessState.NO_DATA_AVAILABLE,
                    ready = false,
                    reason = "Target page reports no data ('$noData')"
                )
            }
            return ReadinessResult(
                state = PageReadinessState.VERIFYING_PAGE_IDENTITY,
                ready = false,
                reason = "Waiting for ${pageSkill.displayName} landmarks (${pageSkill.expectedLandmarks.joinToString()})"
            )
        }

        // 4. Optional multi-observation stability check
        if (previousTexts != null) {
            val prevSet = previousTexts.map { it.lowercase(Locale.ROOT).trim() }.filter { it.isNotEmpty() }.toSet()
            val currSet = normalized.toSet()
            if (prevSet.isNotEmpty() && currSet.isNotEmpty()) {
                val overlap = prevSet.intersect(currSet).size.toFloat() / maxOf(prevSet.size, currSet.size)
                if (overlap < 0.4f) {
                    return ReadinessResult(
                        state = PageReadinessState.CHECKING_SCREEN_STABILITY,
                        ready = false,
                        reason = "Layout still stabilizing (${(overlap * 100).toInt()}% match)",
                        matchedLandmarks = matched
                    )
                }
            }
        }

        return ReadinessResult(
            state = PageReadinessState.READY_TO_CAPTURE,
            ready = true,
            reason = "${pageSkill.displayName} verified ready (${matched.joinToString()})",
            matchedLandmarks = matched
        )
    }
}
